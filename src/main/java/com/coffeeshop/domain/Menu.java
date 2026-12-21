package com.coffeeshop.domain;

import java.util.List;

public record Menu(
        String currency,
        List<Category> categories,
        List<MenuItem> items,
        List<ComboOffer> comboOffers
) {
}
