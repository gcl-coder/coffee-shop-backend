package com.coffeeshop.domain;

public record OrderLine(
        String itemId,
        String name,
        long unitPriceMinor,
        int quantity,
        long lineTotalMinor
) {
}
