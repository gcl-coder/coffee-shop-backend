package com.coffeeshop.repository;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class IdempotencyRepository {

    private final JdbcTemplate jdbc;

    public IdempotencyRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<IdempotencyRecord> find(String scope, String key) {
        List<IdempotencyRecord> rows = jdbc.query("""
                        SELECT request_hash, response_status, response_body
                        FROM idempotency_keys
                        WHERE scope = ? AND idempotency_key = ?
                        """,
                (rs, rowNum) -> new IdempotencyRecord(
                        rs.getString("request_hash"),
                        rs.getInt("response_status"),
                        rs.getString("response_body")),
                scope, key);
        return rows.stream().findFirst();
    }

    /**
     * Inserts a placeholder row inside the caller's transaction. The primary key on
     * (scope, idempotency_key) makes concurrent duplicate requests fail fast with a
     * duplicate-key error and forces the loser to re-read the winner's committed result.
     */
    public void claim(String scope, String key, String requestHash, Instant createdAt) {
        jdbc.update("""
                        INSERT INTO idempotency_keys
                            (scope, idempotency_key, request_hash, response_status, response_body, created_at)
                        VALUES (?, ?, ?, 0, '', ?)
                        """,
                scope, key, requestHash, OffsetDateTime.ofInstant(createdAt, ZoneOffset.UTC));
    }

    public void complete(String scope, String key, int responseStatus, String responseBody) {
        jdbc.update("""
                        UPDATE idempotency_keys
                        SET response_status = ?, response_body = ?
                        WHERE scope = ? AND idempotency_key = ?
                        """,
                responseStatus, responseBody, scope, key);
    }

    public record IdempotencyRecord(
            String requestHash,
            int responseStatus,
            String responseBody
    ) {
    }
}
