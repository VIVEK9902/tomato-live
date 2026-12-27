package com.tomato.live.payment.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.util.UUID;

@Repository
public class PaymentRepository {

    private final JdbcTemplate jdbcTemplate;

    public PaymentRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public boolean existsByProviderEventId(String providerEventId) {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM payment_events WHERE provider_event_id = ?",
                Integer.class,
                providerEventId
        );
        return count != null && count > 0;
    }

    /**
     * Inserts a verified payment.succeeded event safely without aborting the transaction
     * if a concurrent request inserted the same provider_event_id first.
     */
    public int insertPaymentEventIfAbsent(
            UUID id,
            String providerEventId,
            UUID orderId,
            BigDecimal amount,
            String payloadHash
    ) {
        return jdbcTemplate.update(
                """
                INSERT INTO payment_events (id, provider_event_id, order_id, event_type, amount, payload_hash)
                VALUES (?, ?, ?, 'payment.succeeded', ?, ?)
                ON CONFLICT (provider_event_id) DO NOTHING
                """,
                id,
                providerEventId,
                orderId,
                amount,
                payloadHash
        );
    }

    public int markOrderPaid(UUID orderId) {
        return jdbcTemplate.update(
                """
                UPDATE orders
                SET paid_at = CURRENT_TIMESTAMP,
                    updated_at = CURRENT_TIMESTAMP,
                    version = version + 1
                WHERE id = ? AND paid_at IS NULL AND status <> 'CANCELLED'
                """,
                orderId
        );
    }
}
