package com.shoplab.template.blockhound;

import reactor.blockhound.BlockHound;
import reactor.blockhound.integration.BlockHoundIntegration;

import java.util.Map;

/**
 * What BlockHound lets block in this service: nothing from JDBC and no wildcard, because the application has no JDBC
 * (ADR-0041). Flyway migrates before the pool opens, outside every non-blocking thread.
 *
 * <p>The only permission is not JDBC: on Linux, {@code ScramFunctions.nonce} of the SCRAM client that
 * {@code r2dbc-postgresql} uses to authenticate draws its random bytes from {@code /dev/urandom}
 * ({@code NativePRNG}, a {@code FileInputStream#readBytes}) on the event loop that opens the connection. It is one
 * short read of the operating system, it cannot be moved out of the driver, and Windows does not even do it.
 *
 * <p>Any other permission has to be added the same way: one exact class and method, with the reason next to it. Never
 * a package, a wildcard or anything under {@code java.sql}, {@code javax.sql} or the PostgreSQL JDBC driver.
 */
public class TemplateBlockHoundIntegration implements BlockHoundIntegration {

    /** Exact class to exact method that may block; the reason is in the class comment. */
    static final Map<String, String> ALLOWED_BLOCKING_CALLS = Map.of("com.ongres.scram.common.ScramFunctions", "nonce");

    @Override
    public void applyTo(BlockHound.Builder builder) {
        ALLOWED_BLOCKING_CALLS.forEach(builder::allowBlockingCallsInside);
    }
}
