package com.coffeeshop.repository;

import com.coffeeshop.domain.AppliedDiscount;
import com.coffeeshop.domain.Order;
import com.coffeeshop.domain.OrderLine;
import com.coffeeshop.domain.OrderStatus;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class OrderRepository {

    private static final String ORDER_COLUMNS = """
            id, order_number, customer_name, status, currency,
            subtotal_minor, discount_minor, total_minor, created_at, paid_at
            """;

    private final JdbcTemplate jdbc;

    public OrderRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<Order> findById(UUID id) {
        return queryOrder(id, false);
    }

    public Optional<Order> findByIdForUpdate(UUID id) {
        return queryOrder(id, true);
    }

    private Optional<Order> queryOrder(UUID id, boolean forUpdate) {
        String sql = "SELECT " + ORDER_COLUMNS + " FROM orders WHERE id = ?"
                + (forUpdate ? " FOR UPDATE" : "");
        List<OrderRow> rows = jdbc.query(sql, (rs, rowNum) -> mapOrderRow(rs), id);
        if (rows.isEmpty()) {
            return Optional.empty();
        }
        OrderRow row = rows.get(0);
        return Optional.of(toOrder(row, loadLines(row.id())));
    }

    /**
     * Paid queue: paidAt ascending, ties broken by orderNumber so identical
     * timestamps still yield a deterministic order.
     */
    public List<Order> findPaidOrders() {
        List<OrderRow> rows = jdbc.query(
                "SELECT " + ORDER_COLUMNS
                        + " FROM orders WHERE status = 'PAID' ORDER BY paid_at ASC, order_number ASC",
                (rs, rowNum) -> mapOrderRow(rs));
        return rows.stream().map(row -> toOrder(row, loadLines(row.id()))).toList();
    }

    public long nextOrderSequence() {
        Long value = jdbc.queryForObject(
                "SELECT next_value FROM order_sequence WHERE id = 1 FOR UPDATE", Long.class);
        if (value == null) {
            throw new IllegalStateException("Order sequence is not initialised");
        }
        jdbc.update("UPDATE order_sequence SET next_value = next_value + 1 WHERE id = 1");
        return value;
    }

    public void insertOrder(Order order, long orderSequence) {
        jdbc.update("""
                        INSERT INTO orders
                            (id, order_number, order_seq, customer_name, status, currency,
                             subtotal_minor, discount_minor, total_minor, created_at, paid_at)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                        """,
                order.id(),
                order.orderNumber(),
                orderSequence,
                order.customerName(),
                order.status().name(),
                order.currency(),
                order.subtotalMinor(),
                order.discountMinor(),
                order.totalMinor(),
                toOffsetDateTime(order.createdAt()),
                order.paidAt() == null ? null : toOffsetDateTime(order.paidAt()));
    }

    public void insertLines(UUID orderId, List<OrderLine> lines) {
        for (int i = 0; i < lines.size(); i++) {
            OrderLine line = lines.get(i);
            jdbc.update("""
                            INSERT INTO order_lines
                                (order_id, line_index, item_id, name, unit_price_minor, quantity, line_total_minor)
                            VALUES (?, ?, ?, ?, ?, ?, ?)
                            """,
                    orderId, i, line.itemId(), line.name(), line.unitPriceMinor(),
                    line.quantity(), line.lineTotalMinor());
        }
    }

    public void insertDiscounts(UUID orderId, List<AppliedDiscount> discounts) {
        for (AppliedDiscount discount : discounts) {
            jdbc.update("""
                            INSERT INTO order_discounts
                                (order_id, offer_id, offer_name, bundles,
                                 discount_per_bundle_minor, discount_minor)
                            VALUES (?, ?, ?, ?, ?, ?)
                            """,
                    orderId, discount.offerId(), discount.offerName(), discount.bundles(),
                    discount.discountPerBundleMinor(), discount.discountMinor());
        }
    }

    public int markPaid(UUID orderId, Instant paidAt) {
        return jdbc.update("""
                        UPDATE orders
                        SET status = 'PAID', paid_at = ?
                        WHERE id = ? AND status = 'PENDING_PAYMENT'
                        """,
                toOffsetDateTime(paidAt), orderId);
    }

    private List<OrderLine> loadLines(UUID orderId) {
        return jdbc.query("""
                        SELECT item_id, name, unit_price_minor, quantity, line_total_minor
                        FROM order_lines
                        WHERE order_id = ?
                        ORDER BY line_index
                        """,
                (rs, rowNum) -> new OrderLine(
                        rs.getString("item_id"),
                        rs.getString("name"),
                        rs.getLong("unit_price_minor"),
                        rs.getInt("quantity"),
                        rs.getLong("line_total_minor")),
                orderId);
    }

    private OrderRow mapOrderRow(ResultSet rs) throws SQLException {
        OffsetDateTime createdAt = rs.getObject("created_at", OffsetDateTime.class);
        OffsetDateTime paidAt = rs.getObject("paid_at", OffsetDateTime.class);
        return new OrderRow(
                rs.getObject("id", UUID.class),
                rs.getString("order_number"),
                rs.getString("customer_name"),
                OrderStatus.valueOf(rs.getString("status")),
                rs.getString("currency"),
                rs.getLong("subtotal_minor"),
                rs.getLong("discount_minor"),
                rs.getLong("total_minor"),
                createdAt.toInstant(),
                paidAt == null ? null : paidAt.toInstant());
    }

    private Order toOrder(OrderRow row, List<OrderLine> lines) {
        return new Order(row.id(), row.orderNumber(), row.customerName(), row.status(),
                row.currency(), lines, row.subtotalMinor(), row.discountMinor(),
                row.totalMinor(), row.createdAt(), row.paidAt());
    }

    private static OffsetDateTime toOffsetDateTime(Instant instant) {
        return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    private record OrderRow(
            UUID id,
            String orderNumber,
            String customerName,
            OrderStatus status,
            String currency,
            long subtotalMinor,
            long discountMinor,
            long totalMinor,
            Instant createdAt,
            Instant paidAt
    ) {
    }
}
