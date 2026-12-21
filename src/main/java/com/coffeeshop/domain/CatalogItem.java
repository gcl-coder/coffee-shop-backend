package com.coffeeshop.domain;

public record CatalogItem(
        String id,
        String categoryId,
        String name,
        long priceMinor,
        String currency,
        int stock,
        boolean active
) {
}
