package com.shoplab.template.observability;

import com.shoplab.template.support.TestDatabase;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;

import java.time.Duration;

/** With the database out of reach the service stays alive but stops being ready for traffic. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class DatabaseUnavailableReadinessTest {

    @Value("${local.server.port}")
    private int port;

    @DynamicPropertySource
    static void unreachableReactiveDatabase(DynamicPropertyRegistry registry) {
        TestDatabase.register(registry);
        // Flyway still migrates; only the application cannot connect.
        registry.add("spring.r2dbc.url", () -> "r2dbc:postgresql://localhost:1/shoplab");
    }

    private WebTestClient client() {
        return WebTestClient.bindToServer()
                .baseUrl("http://localhost:" + port)
                .responseTimeout(Duration.ofSeconds(20))
                .build();
    }

    @Test
    void isNotReadyButStaysAlive() {
        client().get().uri("/actuator/health/readiness").exchange().expectStatus().isEqualTo(503);
        client().get().uri("/actuator/health/liveness").exchange().expectStatus().isOk();
    }
}
