package com.shoplab.template.support;

import org.springframework.boot.flyway.autoconfigure.FlywayConnectionDetails;
import org.springframework.boot.r2dbc.autoconfigure.R2dbcConnectionDetails;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Import;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * Base of the integration tests that need the database: the application queries it over R2DBC and Flyway migrates it
 * over JDBC, both wired to the one PostgreSQL of the test JVM. Tests that need other URLs (an empty or an unreachable
 * database) do not extend it and use {@link TestDatabase#register}.
 *
 * <p>The container is a static field, not a bean, so closing a context never stops it.
 */
@SpringBootTest
@Import(TestDatabaseConfiguration.class)
public abstract class ReactivePersistenceIntegrationTestBase {

    @ServiceConnection(type = {R2dbcConnectionDetails.class, FlywayConnectionDetails.class})
    static final PostgreSQLContainer POSTGRES = TestDatabase.instance();
}
