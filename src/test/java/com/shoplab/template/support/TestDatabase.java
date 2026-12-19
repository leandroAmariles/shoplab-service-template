package com.shoplab.template.support;

import org.springframework.test.context.DynamicPropertyRegistry;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/** One throwaway PostgreSQL for the whole test JVM, same image as the local compose and dev. */
public final class TestDatabase {

    private static final DockerImageName IMAGE = DockerImageName.parse("pgvector/pgvector:0.8.7-pg16")
            .asCompatibleSubstituteFor("postgres");

    private static PostgreSQLContainer container;

    private TestDatabase() {
    }

    public static synchronized PostgreSQLContainer instance() {
        if (container == null) {
            container = new PostgreSQLContainer(IMAGE);
            container.start();
        }
        return container;
    }

    /** Points the application (R2DBC) and Flyway (JDBC) to the throwaway database. */
    public static void register(DynamicPropertyRegistry registry) {
        registry.add("spring.r2dbc.url", () -> r2dbcUrl(instance().getDatabaseName()));
        registry.add("spring.r2dbc.username", () -> instance().getUsername());
        registry.add("spring.r2dbc.password", () -> instance().getPassword());
        registry.add("spring.flyway.url", () -> instance().getJdbcUrl());
        registry.add("spring.flyway.user", () -> instance().getUsername());
        registry.add("spring.flyway.password", () -> instance().getPassword());
    }

    public static String r2dbcUrl(String database) {
        return "r2dbc:postgresql://%s:%d/%s".formatted(
                instance().getHost(), instance().getMappedPort(PostgreSQLContainer.POSTGRESQL_PORT), database);
    }
}
