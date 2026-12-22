package com.shoplab.template.blockhound;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;

import com.shoplab.template.support.ReactivePersistenceIntegrationTestBase;
import com.shoplab.template.support.TestDatabase;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.r2dbc.core.DatabaseClient;
import org.testcontainers.postgresql.PostgreSQLContainer;
import reactor.blockhound.BlockHound;
import reactor.blockhound.BlockingOperationError;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import reactor.test.StepVerifier;

import java.sql.Connection;
import java.sql.DriverManager;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * BlockHound watches the whole suite and has no permission for JDBC: a JDBC call on a non-blocking thread fails the
 * test that makes it, while R2DBC passes untouched.
 */
class BlockHoundJdbcDetectionTest extends ReactivePersistenceIntegrationTestBase {

    private static final Duration TIMEOUT = Duration.ofSeconds(10);

    @Autowired
    private DatabaseClient databaseClient;

    @Test
    void allowsNoJdbcAndNoWildcard() {
        BlockHound.Builder builder = mock(BlockHound.Builder.class);

        new TemplateBlockHoundIntegration().applyTo(builder);

        // Only what the integration declares, class and method exact, and nothing that is JDBC or a wildcard.
        TemplateBlockHoundIntegration.ALLOWED_BLOCKING_CALLS.forEach((className, methodName) -> {
            verify(builder).allowBlockingCallsInside(className, methodName);
            assertThat(className + "." + methodName).doesNotContain("*")
                    .doesNotStartWith("java.sql").doesNotStartWith("javax.sql")
                    .doesNotStartWith("org.postgresql").doesNotStartWith("org.springframework.jdbc");
            assertThat(methodName).isNotBlank();
        });
        verifyNoMoreInteractions(builder);
    }

    @Test
    void failsAJdbcCallMadeOnANonBlockingThread() {
        PostgreSQLContainer postgres = TestDatabase.instance();

        StepVerifier.create(Mono.fromCallable(() -> {
                    try (Connection connection = DriverManager.getConnection(
                            postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())) {
                        return connection.isValid(1);
                    }
                }).subscribeOn(Schedulers.parallel()))
                .expectErrorSatisfies(error -> assertThat(causesOf(error))
                        .anyMatch(BlockingOperationError.class::isInstance))
                .verify(TIMEOUT);
    }

    @Test
    void letsAnR2dbcQueryThroughUnderBlockHound() {
        StepVerifier.create(databaseClient.sql("SELECT 1 AS one")
                        .map(row -> Objects.requireNonNull(row.get("one", Integer.class)))
                        .one()
                        .subscribeOn(Schedulers.parallel()))
                .expectNext(1)
                .expectComplete()
                .verify(TIMEOUT);
    }

    private static Iterable<Throwable> causesOf(Throwable error) {
        List<Throwable> causes = new ArrayList<>();
        for (Throwable cause = error; cause != null && !causes.contains(cause); cause = cause.getCause()) {
            causes.add(cause);
        }
        return causes;
    }
}
