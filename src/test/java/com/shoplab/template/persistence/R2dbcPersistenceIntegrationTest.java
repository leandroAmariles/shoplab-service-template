package com.shoplab.template.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import com.shoplab.template.support.TestDatabase;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.r2dbc.autoconfigure.R2dbcProperties;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import javax.sql.DataSource;

import java.time.Duration;

/** The persistence a generated service starts with: Flyway migrates over JDBC, the application queries over R2DBC. */
@SpringBootTest
class R2dbcPersistenceIntegrationTest {

    @Autowired
    private DatabaseClient databaseClient;

    @Autowired
    private ApplicationContext context;

    @Autowired
    private R2dbcProperties properties;

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        TestDatabase.register(registry);
    }

    @Test
    void migratesTheSchemaOfTheServiceAndRecordsItInItsOwnHistory() {
        Boolean success = databaseClient
                .sql("SELECT success FROM template.flyway_schema_history WHERE version = '1'")
                .map(row -> row.get("success", Boolean.class))
                .one()
                .block();

        assertThat(success).isTrue();
    }

    @Test
    void searchesTheSchemaOfTheServiceAndPublic() {
        String searchPath = databaseClient.sql("SHOW search_path")
                .map(row -> row.get(0, String.class))
                .one()
                .block();

        assertThat(searchPath).contains("template", "public");
    }

    @Test
    void writesAndReadsATableOfTheServiceWithoutNamingTheSchema() {
        databaseClient.sql("INSERT INTO service_entity (id, name, status) VALUES (:id, :name, :status)")
                .bind("id", "r2dbc-check")
                .bind("name", "reactive row")
                .bind("status", "ACTIVE")
                .then()
                .block();

        String name = databaseClient.sql("SELECT name FROM service_entity WHERE id = :id")
                .bind("id", "r2dbc-check")
                .map(row -> row.get("name", String.class))
                .one()
                .block();

        assertThat(name).isEqualTo("reactive row");
    }

    @Test
    void offersNoJdbcDataSourceToTheApplication() {
        assertThat(context.getBeansOfType(DataSource.class)).isEmpty();
    }

    @Test
    void boundsThePool() {
        R2dbcProperties.Pool pool = properties.getPool();

        assertThat(pool.getInitialSize()).isEqualTo(2);
        assertThat(pool.getMaxSize()).isEqualTo(10);
        assertThat(pool.getMaxIdleTime()).isEqualTo(Duration.ofMinutes(10));
        assertThat(pool.getMaxAcquireTime()).isEqualTo(Duration.ofSeconds(5));
        assertThat(pool.getValidationQuery()).isEqualTo("SELECT 1");
    }
}
