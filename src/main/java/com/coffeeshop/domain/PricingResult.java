package com.coffeeshop.domain;

import java.util.List;

public record PricingResult(
        List<OrderLine> lines,
        List<AppliedDiscount> discounts,
        long subtotalMinor,
        long discountMinor,
        long totalMinor
) {
}
