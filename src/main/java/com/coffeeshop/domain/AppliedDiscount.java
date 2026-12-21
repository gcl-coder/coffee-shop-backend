package com.coffeeshop.domain;

public record AppliedDiscount(
        String offerId,
        String offerName,
        int bundles,
        long discountPerBundleMinor,
        long discountMinor
) {
}
