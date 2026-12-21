package com.coffeeshop.domain;

public record ComboOffer(
        String id,
        String name,
        String firstItemId,
        String secondItemId,
        long bundlePriceMinor,
        boolean active
) {
}
