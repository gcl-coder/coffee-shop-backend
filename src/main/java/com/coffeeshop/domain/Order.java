package com.coffeeshop.domain;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record Order(
        UUID id,
        String orderNumber,
        String customerName,
        OrderStatus status,
        String currency,
        List<OrderLine> lines,
        long subtotalMinor,
        long discountMinor,
        long totalMinor,
        Instant createdAt,
        Instant paidAt
) {

    public Order markPaid(Instant paidAt) {
        return new Order(id, orderNumber, customerName, OrderStatus.PAID, currency, lines,
                subtotalMinor, discountMinor, totalMinor, createdAt, paidAt);
    }
}
