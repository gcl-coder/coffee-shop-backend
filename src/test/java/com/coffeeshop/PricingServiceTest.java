package com.coffeeshop;

import static org.assertj.core.api.Assertions.assertThat;

import com.coffeeshop.domain.AppliedDiscount;
import com.coffeeshop.domain.CatalogItem;
import com.coffeeshop.domain.ComboOffer;
import com.coffeeshop.domain.PricingResult;
import com.coffeeshop.service.PricingService;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class PricingServiceTest {

    private final PricingService pricingService = new PricingService();

    private final Map<String, CatalogItem> catalog = Map.of(
            "cappuccino", new CatalogItem("cappuccino", "beverages", "Cappuccino", 450, "USD", 10, true),
            "croissant", new CatalogItem("croissant", "bakery", "Croissant", 350, "USD", 8, true),
            "cookie", new CatalogItem("cookie", "bakery", "Cookie", 250, "USD", 12, true));

    private final List<ComboOffer> offers = List.of(
            new ComboOffer("coffee-pastry", "Coffee and pastry", "cappuccino", "croissant", 700, true));

    @Test
    void referenceCartTwoCappuccinosOneCroissant() {
        PricingResult result = pricingService.price(ordered("cappuccino", 2, "croissant", 1), catalog, offers);

        assertThat(result.subtotalMinor()).isEqualTo(1250);
        assertThat(result.discountMinor()).isEqualTo(100);
        assertThat(result.totalMinor()).isEqualTo(1150);
        assertThat(result.lines()).hasSize(2);
        assertThat(result.lines().get(0).lineTotalMinor()).isEqualTo(900);
        assertThat(result.lines().get(1).lineTotalMinor()).isEqualTo(350);
        assertThat(result.discounts()).containsExactly(
                new AppliedDiscount("coffee-pastry", "Coffee and pastry", 1, 100, 100));
    }

    @Test
    void twoAndTwoCreatesTwoEligibleBundles() {
        PricingResult result = pricingService.price(ordered("cappuccino", 2, "croissant", 2), catalog, offers);

        assertThat(result.subtotalMinor()).isEqualTo(1600);
        assertThat(result.discountMinor()).isEqualTo(200);
        assertThat(result.totalMinor()).isEqualTo(1400);
        assertThat(result.discounts()).singleElement()
                .satisfies(d -> assertThat(d.bundles()).isEqualTo(2));
    }

    @Test
    void extraUnitsBeyondThePairAreChargedAtFullPrice() {
        PricingResult result = pricingService.price(ordered("cappuccino", 3, "croissant", 1), catalog, offers);

        assertThat(result.subtotalMinor()).isEqualTo(1700);
        assertThat(result.discountMinor()).isEqualTo(100);
        assertThat(result.totalMinor()).isEqualTo(1600);
    }

    @Test
    void eachUnitIsDiscountedAtMostOnce() {
        // 3 pairs would be possible by count, but min(3,3)=3; verify no double dipping of a unit.
        PricingResult result = pricingService.price(ordered("cappuccino", 3, "croissant", 3), catalog, offers);

        assertThat(result.discounts()).singleElement()
                .satisfies(d -> assertThat(d.bundles()).isEqualTo(3));
        assertThat(result.discountMinor()).isEqualTo(300);
    }

    @Test
    void itemWithoutPartnerGetsNoDiscount() {
        PricingResult result = pricingService.price(ordered("cookie", 4), catalog, offers);

        assertThat(result.subtotalMinor()).isEqualTo(1000);
        assertThat(result.discountMinor()).isZero();
        assertThat(result.totalMinor()).isEqualTo(1000);
        assertThat(result.discounts()).isEmpty();
    }

    @Test
    void offerWithNoSavingsIsIgnored() {
        List<ComboOffer> unprofitable = List.of(
                new ComboOffer("coffee-pastry", "Coffee and pastry", "cappuccino", "croissant", 900, true));
        PricingResult result = pricingService.price(ordered("cappuccino", 2, "croissant", 1), catalog, unprofitable);

        assertThat(result.discountMinor()).isZero();
        assertThat(result.totalMinor()).isEqualTo(1250);
        assertThat(result.discounts()).isEmpty();
    }

    private Map<String, Integer> ordered(Object... pairs) {
        Map<String, Integer> quantities = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            quantities.put((String) pairs[i], (Integer) pairs[i + 1]);
        }
        return quantities;
    }
}
