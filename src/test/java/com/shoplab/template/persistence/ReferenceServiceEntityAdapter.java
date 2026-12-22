package com.shoplab.template.persistence;

import com.shoplab.template.shared.exception.BusinessException;
import com.shoplab.template.shared.exception.ResponseCodeEnum;
import com.shoplab.template.shared.exception.TechnicalException;
import io.r2dbc.spi.R2dbcException;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.transaction.reactive.TransactionalOperator;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;

/**
 * Reference of an R2DBC adapter, only for tests: the mould that the adapters of a service follow. It reads and writes
 * {@code service_entity}, translates database failures to typed exceptions by {@code SQLState} and never knows HTTP.
 */
public class ReferenceServiceEntityAdapter {

    private static final String DUPLICATE_KEY_STATE = "23505";

    private final DatabaseClient databaseClient;
    private final TransactionalOperator transactionalOperator;

    public ReferenceServiceEntityAdapter(DatabaseClient databaseClient, TransactionalOperator transactionalOperator) {
        this.databaseClient = databaseClient;
        this.transactionalOperator = transactionalOperator;
    }

    /** A row of {@code service_entity} without its audit columns. */
    public record ServiceEntityRow(String id, String name, String status) {
    }

    public Mono<Void> insert(String id, String name, String status) {
        return insertRow(new ServiceEntityRow(id, name, status))
                .onErrorMap(ReferenceServiceEntityAdapter::translateError);
    }

    public Mono<ServiceEntityRow> findById(String id) {
        return databaseClient.sql("SELECT id, name, status FROM service_entity WHERE id = :id")
                .bind("id", id)
                .map(row -> toRow(row.get("id", String.class), row.get("name", String.class),
                        row.get("status", String.class)))
                .one()
                .onErrorMap(ReferenceServiceEntityAdapter::translateError);
    }

    public Flux<ServiceEntityRow> findByStatus(String status) {
        return databaseClient.sql("SELECT id, name, status FROM service_entity WHERE status = :status ORDER BY id")
                .bind("status", status)
                .map(row -> toRow(row.get("id", String.class), row.get("name", String.class),
                        row.get("status", String.class)))
                .all()
                .onErrorMap(ReferenceServiceEntityAdapter::translateError);
    }

    /** Deletes the rows whose id starts with the prefix and tells how many were deleted. */
    public Mono<Long> deleteByPrefix(String prefix) {
        return databaseClient.sql("DELETE FROM service_entity WHERE starts_with(id, :prefix)")
                .bind("prefix", prefix)
                .fetch()
                .rowsUpdated()
                .onErrorMap(ReferenceServiceEntityAdapter::translateError);
    }

    /** A technical failure of the database (a relation that does not exist), through the same translation. */
    public Mono<Void> executeTechnicalFailureProbe() {
        return databaseClient.sql("SELECT 1 FROM missing_relation")
                .map(row -> 1)
                .all()
                .then()
                .onErrorMap(ReferenceServiceEntityAdapter::translateError);
    }

    /**
     * Writes all the rows or none. The whole chain is inside one transaction: the first write, then
     * {@code afterFirstWrite} (which runs only once that write has completed, and may fail), then the other writes.
     * Any error rolls the transaction back and is translated after that.
     */
    public Mono<Void> insertAllAtomically(List<ServiceEntityRow> rows, Supplier<Mono<Void>> afterFirstWrite) {
        Mono<Void> writes = insertRow(rows.get(0))
                .then(Mono.defer(afterFirstWrite))
                .thenMany(Flux.fromIterable(rows.subList(1, rows.size())).concatMap(this::insertRow))
                .then();
        return transactionalOperator.transactional(writes).onErrorMap(ReferenceServiceEntityAdapter::translateError);
    }

    private Mono<Void> insertRow(ServiceEntityRow row) {
        DatabaseClient.GenericExecuteSpec spec = databaseClient
                .sql("INSERT INTO service_entity (id, name, status) VALUES (:id, :name, :status)")
                .bind("id", row.id())
                .bind("status", row.status());
        // bind with a null value throws at once: a null has to be bound with its type.
        spec = row.name() == null ? spec.bindNull("name", String.class) : spec.bind("name", row.name());
        return spec.then();
    }

    private static ServiceEntityRow toRow(String id, String name, String status) {
        return new ServiceEntityRow(id, name, status);
    }

    /**
     * Only a duplicate key becomes a business error. Any other violation (a NOT NULL, a CHECK, a foreign key) and any
     * other database failure is technical. What is not a database failure is left as it is.
     */
    private static Throwable translateError(Throwable error) {
        if (error instanceof DuplicateKeyException || hasSqlState(error, DUPLICATE_KEY_STATE)) {
            return new BusinessException(ResponseCodeEnum.DUPLICATE_ENTITY, error);
        }
        if (error instanceof DataAccessException || error instanceof R2dbcException) {
            return new TechnicalException(ResponseCodeEnum.DATABASE_ERROR, error);
        }
        return error;
    }

    private static boolean hasSqlState(Throwable error, String sqlState) {
        Set<Throwable> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Throwable cause = error; cause != null && visited.add(cause); cause = cause.getCause()) {
            if (cause instanceof R2dbcException r2dbcException && sqlState.equals(r2dbcException.getSqlState())) {
                return true;
            }
        }
        return false;
    }
}
