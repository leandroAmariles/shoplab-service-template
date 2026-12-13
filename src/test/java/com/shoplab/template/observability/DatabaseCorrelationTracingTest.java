package com.shoplab.template.observability;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.web.reactive.function.server.RequestPredicates.GET;
import static org.springframework.web.reactive.function.server.RouterFunctions.route;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.AppenderBase;
import com.shoplab.template.support.TestDatabase;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.SpanProcessor;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.server.RouterFunction;
import org.springframework.web.reactive.function.server.ServerResponse;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/**
 * A request can be followed down to the database: its logs carry its {@code requestId} and trace id on any thread and
 * every query is a span of its trace. The spans are not exported anywhere, so this test is where they can be seen.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "management.tracing.sampling.probability=1.0")
class DatabaseCorrelationTracingTest {

    private static final String LOGGER = "com.shoplab.template.observability.QueryEndpoint";
    private static final String BOUND_VALUE = "bound-value-that-must-not-be-traced";
    private static final String TRACE_ID = "4bf92f3577b34da6a3ce929d0e0e4736";
    private static final String TRACEPARENT = "00-" + TRACE_ID + "-00f067aa0ba902b7-01";

    private final CapturingAppender logs = new CapturingAppender();

    @Value("${local.server.port}")
    private int port;

    @Autowired
    private InMemorySpanExporter spans;

    @Autowired
    private DatabaseClient databaseClient;

    @TestConfiguration
    static class QueryEndpoint {

        @Bean
        RouterFunction<ServerResponse> queryRoute(DatabaseClient databaseClient) {
            return route(GET("/test/query"), request -> query(databaseClient)
                    .doOnNext(value -> LoggerFactory.getLogger(LOGGER)
                            .info("queried for {}", request.headers().firstHeader("X-Request-Id")))
                    .flatMap(value -> ServerResponse.ok().bodyValue(value)));
        }

        @Bean
        InMemorySpanExporter inMemorySpanExporter() {
            return InMemorySpanExporter.create();
        }

        @Bean
        SpanProcessor inMemorySpanProcessor(InMemorySpanExporter exporter) {
            return SimpleSpanProcessor.create(exporter);
        }
    }

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        TestDatabase.register(registry);
    }

    @BeforeEach
    void captureLogs() {
        logs.start();
        ((Logger) LoggerFactory.getLogger(LOGGER)).addAppender(logs);
        spans.reset();
    }

    @AfterEach
    void releaseLogs() {
        ((Logger) LoggerFactory.getLogger(LOGGER)).detachAppender(logs);
        logs.stop();
    }

    @Test
    void logsOfTheDatabaseChainCarryTheRequestIdAndTheTraceOfTheRequest() {
        call("request-one").block(Duration.ofSeconds(10));

        assertThat(logs.events).singleElement().satisfies(event -> assertThat(event.getMDCPropertyMap())
                .containsEntry("requestId", "request-one")
                .containsEntry("traceId", TRACE_ID));
    }

    @Test
    void tracesTheQueryUnderTheRequestWithoutItsBoundValues() {
        call("request-traced").block(Duration.ofSeconds(10));

        await().atMost(Duration.ofSeconds(5)).untilAsserted(() ->
                assertThat(spans.getFinishedSpanItems()).anyMatch(span -> span.getKind() == SpanKind.SERVER));
        List<SpanData> finished = spans.getFinishedSpanItems();
        Map<String, SpanData> byId = finished.stream()
                .collect(Collectors.toMap(SpanData::getSpanId, Function.identity()));

        SpanData query = finished.stream()
                .filter(span -> span.getAttributes().asMap().values().stream()
                        .anyMatch(value -> value.toString().contains("SELECT CAST")))
                .findFirst()
                .orElseThrow(() -> new AssertionError("No span for the query in " + finished));

        assertThat(query.getTraceId()).isEqualTo(TRACE_ID);
        assertThat(ancestorsOf(query, byId)).anyMatch(span -> span.getKind() == SpanKind.SERVER);
        assertThat(finished).allSatisfy(span -> assertThat(span.getAttributes().asMap().values())
                .noneMatch(value -> value.toString().contains(BOUND_VALUE)));
    }

    @Test
    void concurrentRequestsNeverShareARequestId() {
        Flux.fromStream(IntStream.range(0, 50).mapToObj(number -> "concurrent-" + number))
                .flatMap(this::call, 50)
                .then()
                .block(Duration.ofSeconds(30));

        assertThat(logs.events).hasSize(50).allSatisfy(event -> assertThat(event.getMDCPropertyMap())
                .containsEntry("requestId", String.valueOf(event.getArgumentArray()[0])));
    }

    @Test
    void logsOutsideARequestHaveNoRequestId() {
        Flux.range(0, 20)
                .flatMap(number -> call("earlier-" + number), 20)
                .then()
                .block(Duration.ofSeconds(30));
        logs.events.clear();

        LoggerFactory.getLogger(LOGGER).info("on the test thread");
        // Same driver threads that served the requests above.
        Flux.range(0, 20)
                .flatMap(number -> query(databaseClient)
                        .doOnNext(value -> LoggerFactory.getLogger(LOGGER).info("on a driver thread")), 20)
                .then()
                .block(Duration.ofSeconds(30));

        assertThat(logs.events).hasSize(21)
                .allSatisfy(event -> assertThat(event.getMDCPropertyMap()).doesNotContainKey("requestId"));
    }

    private static Mono<String> query(DatabaseClient databaseClient) {
        return databaseClient.sql("SELECT CAST(:v AS text) AS v")
                .bind("v", BOUND_VALUE)
                .map(row -> row.get("v", String.class))
                .one();
    }

    private Mono<String> call(String requestId) {
        return WebClient.create("http://localhost:" + port)
                .get().uri("/test/query")
                .header("X-Request-Id", requestId)
                .header("traceparent", TRACEPARENT)
                .retrieve()
                .bodyToMono(String.class);
    }

    private static List<SpanData> ancestorsOf(SpanData span, Map<String, SpanData> byId) {
        Map<String, SpanData> ancestors = new HashMap<>();
        SpanData parent = byId.get(span.getParentSpanId());
        while (parent != null && ancestors.put(parent.getSpanId(), parent) == null) {
            parent = byId.get(parent.getParentSpanId());
        }
        return List.copyOf(ancestors.values());
    }

    /** Keeps each event with the MDC that its thread had when it was logged. */
    private static final class CapturingAppender extends AppenderBase<ILoggingEvent> {

        private final List<ILoggingEvent> events = new CopyOnWriteArrayList<>();

        @Override
        protected void append(ILoggingEvent event) {
            event.prepareForDeferredProcessing();
            events.add(event);
        }
    }
}
