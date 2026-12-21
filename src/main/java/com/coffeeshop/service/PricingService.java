package com.coffeeshop.service;

import com.coffeeshop.domain.AppliedDiscount;
import com.coffeeshop.domain.CatalogItem;
import com.coffeeshop.domain.ComboOffer;
import com.coffeeshop.domain.OrderLine;
import com.coffeeshop.domain.PricingResult;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;

@Service
public class PricingService {

    public PricingResult price(Map<String, Integer> quantities, Map<String, CatalogItem> catalog,
                               List<ComboOffer> offers) {
        List<OrderLine> lines = new ArrayList<>();
        long subtotal = 0;
        for (Map.Entry<String, Integer> entry : quantities.entrySet()) {
            CatalogItem item = catalog.get(entry.getKey());
            int quantity = entry.getValue();
            long lineTotal = Math.multiplyExact(item.priceMinor(), (long) quantity);
            subtotal = Math.addExact(subtotal, lineTotal);
            lines.add(new OrderLine(item.id(), item.name(), item.priceMinor(), quantity, lineTotal));
        }

        Map<String, Integer> remaining = new HashMap<>(quantities);
        List<AppliedDiscount> applied = new ArrayList<>();
        long discount = 0;
        List<ComboOffer> sortedOffers = offers.stream()
                .sorted(Comparator.comparing(ComboOffer::id))
                .toList();
        for (ComboOffer offer : sortedOffers) {
            int eligible = Math.min(
                    remaining.getOrDefault(offer.firstItemId(), 0),
                    remaining.getOrDefault(offer.secondItemId(), 0));
            if (eligible <= 0) {
                continue;
            }
            CatalogItem first = catalog.get(offer.firstItemId());
            CatalogItem second = catalog.get(offer.secondItemId());
            if (first == null || second == null) {
                continue;
            }
            long savings = first.priceMinor() + second.priceMinor() - offer.bundlePriceMinor();
            if (savings <= 0) {
                continue;
            }
            long offerDiscount = Math.multiplyExact(savings, (long) eligible);
            discount = Math.addExact(discount, offerDiscount);
            remaining.computeIfPresent(offer.firstItemId(), (id, qty) -> qty - eligible);
            remaining.computeIfPresent(offer.secondItemId(), (id, qty) -> qty - eligible);
            applied.add(new AppliedDiscount(offer.id(), offer.name(), eligible, savings, offerDiscount));
        }

        discount = Math.min(discount, subtotal);
        long total = subtotal - discount;
        return new PricingResult(List.copyOf(lines), List.copyOf(applied),
                subtotal, discount, total);
    }
}
