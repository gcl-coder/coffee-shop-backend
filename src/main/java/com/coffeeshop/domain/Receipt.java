package com.coffeeshop.domain;

import java.time.Instant;
import java.util.List;

public record Receipt(
        String orderNumber,
        String customerName,
        String currency,
        long subtotalMinor,
        long discountMinor,
        long totalMinor,
        Instant paidAt,
        List<OrderLine> lines
) {
}
