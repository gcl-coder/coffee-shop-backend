package com.coffeeshop.repository;

import com.coffeeshop.domain.PaymentResultOutcome;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class PaymentAttemptRepository {

    private final JdbcTemplate jdbc;

    public PaymentAttemptRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void insert(UUID orderId, String requestKey, PaymentResultOutcome outcome, Instant createdAt) {
        jdbc.update("""
                        INSERT INTO payment_attempts (id, order_id, request_key, outcome, created_at)
                        VALUES (?, ?, ?, ?, ?)
                        """,
                UUID.randomUUID(), orderId, requestKey, outcome.name(),
                OffsetDateTime.ofInstant(createdAt, ZoneOffset.UTC));
    }
}
