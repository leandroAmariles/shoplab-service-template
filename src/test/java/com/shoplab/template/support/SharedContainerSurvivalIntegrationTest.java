package com.shoplab.template.support;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.MethodOrderer.OrderAnnotation;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.annotation.DirtiesContext.MethodMode;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** The database of the tests is the image that runs in compose, and it outlives any Spring context. */
@TestMethodOrder(OrderAnnotation.class)
class SharedContainerSurvivalIntegrationTest extends ReactivePersistenceIntegrationTestBase {

    private static final String IMAGE = "pgvector/pgvector:0.8.7-pg16";
    private static final Pattern COMPOSE_IMAGE = Pattern.compile("^\\s*image:\\s*(pgvector/pgvector:\\S+)\\s*$");
    private static final Duration TIMEOUT = Duration.ofSeconds(10);

    private static String containerIdBeforeClosingTheContext;

    @Autowired
    private DatabaseClient databaseClient;

    @Test
    void runsTheSameImageAsTheLocalCompose() throws IOException {
        assertThat(TestDatabase.instance().getDockerImageName()).isEqualTo(IMAGE);
        assertThat(imageOfCompose()).as("image of the postgres service in compose.yaml").isEqualTo(IMAGE);
    }

    @Test
    @Order(1)
    @DirtiesContext(methodMode = MethodMode.AFTER_METHOD)
    void queriesTheDatabaseAndThenClosesItsContext() {
        containerIdBeforeClosingTheContext = TestDatabase.instance().getContainerId();

        StepVerifier.create(selectOne()).expectNext(1).expectComplete().verify(TIMEOUT);
    }

    @Test
    @Order(2)
    void keepsTheContainerRunningAfterTheContextWasClosed() {
        assertThat(containerIdBeforeClosingTheContext).isNotNull();
        assertThat(TestDatabase.instance().isRunning()).isTrue();
        assertThat(TestDatabase.instance().getContainerId()).isEqualTo(containerIdBeforeClosingTheContext);

        StepVerifier.create(selectOne()).expectNext(1).expectComplete().verify(TIMEOUT);
    }

    private Mono<Integer> selectOne() {
        return databaseClient.sql("SELECT 1 AS one").map(row -> row.get("one", Integer.class)).one();
    }

    private static String imageOfCompose() throws IOException {
        for (String line : Files.readAllLines(Path.of("compose.yaml"))) {
            Matcher matcher = COMPOSE_IMAGE.matcher(line);
            if (matcher.matches()) {
                return matcher.group(1);
            }
        }
        throw new IllegalStateException("compose.yaml declares no pgvector image");
    }
}
