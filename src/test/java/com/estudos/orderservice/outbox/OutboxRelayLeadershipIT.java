package com.estudos.orderservice.outbox;

import com.estudos.orderservice.support.AbstractIntegrationTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/** Com várias instâncias, só uma publica por vez: é o que preserva a ordem dos eventos de um pedido. */
class OutboxRelayLeadershipIT extends AbstractIntegrationTest {

    @Autowired
    private OutboxEventRepository repository;

    @Autowired
    private OutboxRelay outboxRelay;

    @Autowired
    private TransactionTemplate transactionTemplate;

    @Autowired
    private JdbcClient jdbcClient;

    @BeforeEach
    void cleanOutbox() {
        jdbcClient.sql("DELETE FROM outbox_events").update();
    }

    @Test
    void otherInstancePublishesNothingWhileLeaderHoldsTheLock() {
        saveEvent();
        saveEvent();

        transactionTemplate.executeWithoutResult(status -> {
            // "instância A": líder, com o primeiro evento travado e ainda não publicado
            assertThat(repository.tryAcquireRelayLock()).isPresent();
            assertThat(repository.lockPendingBatch(1)).hasSize(1);

            // "instância B": sem a liderança, pularia o primeiro evento e publicaria o segundo antes
            CompletableFuture.runAsync(outboxRelay::relayPending)
                    .orTimeout(20, TimeUnit.SECONDS)
                    .join();

            assertThat(pendingCount()).isEqualTo(2);
        });

        // a liderança é liberada no fim da transação e outra instância assume
        outboxRelay.relayPending();
        assertThat(pendingCount()).isZero();
    }

    @Test
    void lockIsReleasedOnRollback() {
        transactionTemplate.executeWithoutResult(status -> {
            assertThat(repository.tryAcquireRelayLock()).isPresent();
            status.setRollbackOnly();
        });

        transactionTemplate.executeWithoutResult(status ->
                assertThat(repository.tryAcquireRelayLock()).isPresent());
    }

    private int pendingCount() {
        return jdbcClient.sql("SELECT COUNT(*) FROM outbox_events WHERE published_at IS NULL")
                .query(Integer.class).single();
    }

    private void saveEvent() {
        // tópico existente: o tipo e o agregado fictícios não colidem com pedidos reais
        repository.save(new OutboxEvent(UUID.randomUUID().toString(), "OutboxTest", "leadership-it",
                "TEST_EVENT", "order-events", "{}"));
    }
}
