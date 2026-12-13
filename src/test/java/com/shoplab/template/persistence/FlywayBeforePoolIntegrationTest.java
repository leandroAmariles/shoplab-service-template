package com.shoplab.template.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import com.shoplab.template.support.TestDatabase;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.UUID;

/**
 * Flyway finishes before the pool opens its first connection. It starts from an empty database: a connection opened
 * before the {@code vector} extension exists cannot encode vectors (ADR-0041).
 */
@SpringBootTest(properties = {
        "spring.flyway.locations=classpath:db/migration/template,classpath:db/vector-check",
        "spring.r2dbc.pool.initial-size=2"
})
class FlywayBeforePoolIntegrationTest {

    @Autowired
    private DatabaseClient databaseClient;

    @DynamicPropertySource
    static void emptyDatabase(DynamicPropertyRegistry registry) {
        String database = createDatabase();
        String jdbcUrl = TestDatabase.instance().getJdbcUrl()
                .replace("/" + TestDatabase.instance().getDatabaseName(), "/" + database);

        TestDatabase.register(registry);
        registry.add("spring.r2dbc.url", () -> TestDatabase.r2dbcUrl(database));
        registry.add("spring.flyway.url", () -> jdbcUrl);
    }

    private static String createDatabase() {
        var postgres = TestDatabase.instance();
        String name = "flyway_first_" + UUID.randomUUID().toString().replace("-", "");
        try (Connection connection = DriverManager.getConnection(
                postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
                Statement statement = connection.createStatement()) {
            statement.execute("CREATE DATABASE " + name);
        } catch (SQLException e) {
            throw new IllegalStateException("Cannot create the empty test database", e);
        }
        return name;
    }

    @Test
    void writesAndReadsAVectorThroughAPooledConnection() {
        float[] sent = {1.0f, 2.5f, -3.0f};

        float[] read = databaseClient.sql("SELECT CAST(:v AS public.vector) AS v")
                .bind("v", sent)
                .map(row -> row.get("v", float[].class))
                .one()
                .block();

        assertThat(read).containsExactly(sent);
    }
}
