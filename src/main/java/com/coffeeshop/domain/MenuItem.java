package com.coffeeshop.domain;

public record MenuItem(
        String id,
        String categoryId,
        String name,
        long priceMinor,
        String currency,
        int availableStock,
        boolean available
) {
}
