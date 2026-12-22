package com.shoplab.template.blockhound;

import reactor.blockhound.BlockHound;
import reactor.blockhound.integration.BlockHoundIntegration;

/**
 * What BlockHound lets block in this service: nothing. There is no JDBC permission and no wildcard, because the
 * application has no JDBC (ADR-0041). Flyway migrates before the pool opens, outside every non-blocking thread.
 *
 * <p>If an infrastructure library ever blocks a non-blocking thread for good reason, allow that one method by exact
 * class and method name, with the reason next to it. Never a package, a wildcard or anything under {@code java.sql}.
 */
public class TemplateBlockHoundIntegration implements BlockHoundIntegration {

    @Override
    public void applyTo(BlockHound.Builder builder) {
        // Deliberately empty: see the class comment.
    }
}
