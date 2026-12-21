package com.coffeeshop.repository;

import com.coffeeshop.domain.Order;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class ReceiptRepository {

    private final JdbcTemplate jdbc;

    public ReceiptRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void insert(Order paidOrder) {
        jdbc.update("""
                        INSERT INTO receipts
                            (order_id, order_number, customer_name, currency,
                             subtotal_minor, discount_minor, total_minor, paid_at)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                        """,
                paidOrder.id(), paidOrder.orderNumber(), paidOrder.customerName(),
                paidOrder.currency(), paidOrder.subtotalMinor(), paidOrder.discountMinor(),
                paidOrder.totalMinor(),
                OffsetDateTime.ofInstant(paidOrder.paidAt(), java.time.ZoneOffset.UTC));
    }

    public Optional<ReceiptHeader> findByOrderId(UUID orderId) {
        List<ReceiptHeader> rows = jdbc.query("""
                        SELECT order_number, customer_name, currency,
                               subtotal_minor, discount_minor, total_minor, paid_at
                        FROM receipts
                        WHERE order_id = ?
                        """,
                (rs, rowNum) -> new ReceiptHeader(
                        rs.getString("order_number"),
                        rs.getString("customer_name"),
                        rs.getString("currency"),
                        rs.getLong("subtotal_minor"),
                        rs.getLong("discount_minor"),
                        rs.getLong("total_minor"),
                        rs.getObject("paid_at", OffsetDateTime.class).toInstant()),
                orderId);
        return rows.stream().findFirst();
    }

    public record ReceiptHeader(
            String orderNumber,
            String customerName,
            String currency,
            long subtotalMinor,
            long discountMinor,
            long totalMinor,
            java.time.Instant paidAt
    ) {
    }
}
