package com.shoplab.template.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import com.shoplab.template.persistence.ReferenceServiceEntityAdapter.ServiceEntityRow;
import com.shoplab.template.shared.exception.BusinessException;
import com.shoplab.template.shared.exception.ResponseCodeEnum;
import com.shoplab.template.support.ReactivePersistenceIntegrationTestBase;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.transaction.reactive.TransactionalOperator;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.IntStream;

/** A reactive transaction writes everything or nothing, and a test of it has to prove that a write happened first. */
class ReactiveTransactionRollbackIntegrationTest extends ReactivePersistenceIntegrationTestBase {

    private static final Duration TIMEOUT = Duration.ofSeconds(10);

    @Autowired
    private DatabaseClient databaseClient;

    @Autowired
    private TransactionalOperator transactionalOperator;

    private ReferenceServiceEntityAdapter adapter;
    private String prefix;

    @BeforeEach
    void ownTheRows() {
        adapter = new ReferenceServiceEntityAdapter(databaseClient, transactionalOperator);
        prefix = "tx-" + UUID.randomUUID().toString().substring(0, 8);
    }

    @AfterEach
    void releaseTheRows() {
        StepVerifier.create(adapter.deleteByPrefix(prefix)).expectNextCount(1).expectComplete().verify(TIMEOUT);
    }

    @Test
    void rollsBackTheFirstWriteWhenAFailureComesAfterIt() {
        List<ServiceEntityRow> rows = rows(2);
        AtomicReference<ServiceEntityRow> seenInsideTheTransaction = new AtomicReference<>();
        IllegalStateException injected = new IllegalStateException("injected after the first write");

        StepVerifier.create(adapter.insertAllAtomically(rows, () -> adapter.findById(rows.get(0).id())
                        .doOnNext(seenInsideTheTransaction::set)
                        .then(Mono.error(injected))))
                .expectErrorSatisfies(error -> assertThat(error).isSameAs(injected))
                .verify(TIMEOUT);

        // The first write really ran inside the transaction before the failure...
        assertThat(seenInsideTheTransaction.get()).isEqualTo(rows.get(0));
        // ...and it is gone once the transaction is rolled back.
        StepVerifier.create(adapter.findByStatus(prefix)).expectComplete().verify(TIMEOUT);
    }

    @Test
    void rollsBackTheFirstWriteWhenTheSecondOneIsADuplicate() {
        List<ServiceEntityRow> rows = List.of(
                new ServiceEntityRow(prefix + "-1", "first", prefix),
                new ServiceEntityRow(prefix + "-1", "same id", prefix));
        AtomicReference<ServiceEntityRow> seenInsideTheTransaction = new AtomicReference<>();

        StepVerifier.create(adapter.insertAllAtomically(rows, () -> adapter.findById(rows.get(0).id())
                        .doOnNext(seenInsideTheTransaction::set)
                        .then()))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(BusinessException.class, business -> assertThat(business.getErrorCode())
                                .isEqualTo(ResponseCodeEnum.DUPLICATE_ENTITY)))
                .verify(TIMEOUT);

        assertThat(seenInsideTheTransaction.get()).isEqualTo(rows.get(0));
        StepVerifier.create(adapter.findByStatus(prefix)).expectComplete().verify(TIMEOUT);
    }

    @Test
    void commitsEveryWriteWhenAllOfThemSucceed() {
        List<ServiceEntityRow> rows = rows(3);

        StepVerifier.create(adapter.insertAllAtomically(rows, Mono::empty)).expectComplete().verify(TIMEOUT);

        StepVerifier.create(adapter.findByStatus(prefix))
                .expectNextSequence(rows)
                .expectComplete()
                .verify(TIMEOUT);
    }

    private List<ServiceEntityRow> rows(int count) {
        return IntStream.rangeClosed(1, count)
                .mapToObj(number -> new ServiceEntityRow(prefix + "-" + number, "row " + number, prefix))
                .toList();
    }
}
