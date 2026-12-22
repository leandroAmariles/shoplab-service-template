package com.shoplab.template.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.shoplab.template.persistence.ReferenceServiceEntityAdapter.ServiceEntityRow;
import com.shoplab.template.shared.exception.BusinessException;
import com.shoplab.template.shared.exception.ResponseCodeEnum;
import com.shoplab.template.shared.exception.TechnicalException;
import com.shoplab.template.support.ReactivePersistenceIntegrationTestBase;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.transaction.reactive.TransactionalOperator;
import reactor.core.publisher.Flux;
import reactor.test.StepVerifier;

import java.lang.reflect.Method;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.IntStream;

/**
 * The contract of an R2DBC adapter, with the reference adapter as the example: what a service has to prove about each
 * one of its own. Every test owns its rows, because the database is shared with the rest of the suite.
 */
class ReactiveAdapterReferenceIntegrationTest extends ReactivePersistenceIntegrationTestBase {

    private static final Duration TIMEOUT = Duration.ofSeconds(10);
    private static final int ROWS = 6;
    private static final int CANCELLATIONS = 15;

    @Autowired
    private DatabaseClient databaseClient;

    @Autowired
    private TransactionalOperator transactionalOperator;

    @Autowired
    private MeterRegistry meterRegistry;

    private ReferenceServiceEntityAdapter adapter;
    private String prefix;

    @BeforeEach
    void ownTheRows() {
        adapter = new ReferenceServiceEntityAdapter(databaseClient, transactionalOperator);
        prefix = "ref-" + UUID.randomUUID().toString().substring(0, 8);
    }

    @AfterEach
    void releaseTheRows() {
        StepVerifier.create(adapter.deleteByPrefix(prefix)).expectNextCount(1).expectComplete().verify(TIMEOUT);
    }

    @Test
    void writesAndReadsARowAndAListOfRows() {
        StepVerifier.create(adapter.insert(prefix + "-1", "first", prefix)
                        .then(adapter.insert(prefix + "-2", "second", prefix))
                        .then(adapter.findById(prefix + "-1")))
                .expectNext(new ServiceEntityRow(prefix + "-1", "first", prefix))
                .expectComplete()
                .verify(TIMEOUT);

        StepVerifier.create(adapter.findByStatus(prefix))
                .expectNext(new ServiceEntityRow(prefix + "-1", "first", prefix))
                .expectNext(new ServiceEntityRow(prefix + "-2", "second", prefix))
                .expectComplete()
                .verify(TIMEOUT);
    }

    @Test
    void completesWithoutEmittingWhenThereIsNothingToFind() {
        StepVerifier.create(adapter.findById(prefix + "-missing")).expectComplete().verify(TIMEOUT);
        StepVerifier.create(adapter.findByStatus(prefix)).expectComplete().verify(TIMEOUT);
    }

    @Test
    void translatesADuplicateKeyToABusinessError() {
        StepVerifier.create(adapter.insert(prefix + "-1", "first", prefix)
                        .then(adapter.insert(prefix + "-1", "again", prefix)))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(BusinessException.class, business -> assertThat(business.getErrorCode())
                                .isEqualTo(ResponseCodeEnum.DUPLICATE_ENTITY))
                        .hasMessage(ResponseCodeEnum.DUPLICATE_ENTITY.getDescription()))
                .verify(TIMEOUT);

        assertThat(ResponseCodeEnum.DUPLICATE_ENTITY.getCode()).isEqualTo("TMPL_DB_00002");
    }

    @Test
    void doesNotTakeAMissingRequiredValueForADuplicate() {
        StepVerifier.create(adapter.insert(prefix + "-1", null, prefix))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(TechnicalException.class, technical ->
                                assertThat(technical.getErrorCode()).isEqualTo(ResponseCodeEnum.DATABASE_ERROR))
                        .isNotInstanceOf(BusinessException.class))
                .verify(TIMEOUT);

        assertThat(ResponseCodeEnum.DATABASE_ERROR.getCode()).isEqualTo("TMPL_DB_00001");
    }

    @Test
    void translatesATechnicalFailureOfTheDatabaseToATechnicalError() {
        StepVerifier.create(adapter.executeTechnicalFailureProbe())
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(TechnicalException.class, technical ->
                                assertThat(technical.getErrorCode()).isEqualTo(ResponseCodeEnum.DATABASE_ERROR)))
                .verify(TIMEOUT);
    }

    @Test
    void neverReturnsAnHttpResponse() {
        for (Method method : ReferenceServiceEntityAdapter.class.getDeclaredMethods()) {
            assertThat(method.getReturnType()).as(method.toString()).isNotEqualTo(ResponseEntity.class);
            assertThat(method.getGenericReturnType().getTypeName()).as(method.toString())
                    .doesNotContain(ResponseEntity.class.getSimpleName());
        }
    }

    @Test
    void releasesItsConnectionWhenAFluxIsCancelledHalfWay() {
        StepVerifier.create(Flux.fromStream(IntStream.rangeClosed(1, ROWS).boxed())
                        .concatMap(number -> adapter.insert(prefix + "-" + number, "row " + number, prefix))
                        .then(adapter.findById(prefix + "-1")))
                .expectNextCount(1)
                .expectComplete()
                .verify(TIMEOUT);

        // More cancellations than connections in the pool: a leaked connection would leave the next one waiting.
        for (int attempt = 0; attempt < CANCELLATIONS; attempt++) {
            AtomicBoolean cancelled = new AtomicBoolean();
            AtomicBoolean completed = new AtomicBoolean();

            StepVerifier.create(adapter.findByStatus(prefix)
                            .doOnCancel(() -> cancelled.set(true))
                            .doOnComplete(() -> completed.set(true)))
                    .expectNextCount(2)
                    .thenCancel()
                    .verify(TIMEOUT);

            assertThat(cancelled).isTrue();
            assertThat(completed).isFalse();
        }

        await().atMost(TIMEOUT).untilAsserted(() -> assertThat(acquiredConnections()).isZero());
        StepVerifier.create(adapter.findByStatus(prefix)).expectNextCount(ROWS).expectComplete().verify(TIMEOUT);
    }

    private double acquiredConnections() {
        assertThat(meterRegistry.find("r2dbc.pool.acquired").gauges()).as("pool gauges").isNotEmpty();
        return meterRegistry.find("r2dbc.pool.acquired").gauges().stream().mapToDouble(Gauge::value).sum();
    }
}
