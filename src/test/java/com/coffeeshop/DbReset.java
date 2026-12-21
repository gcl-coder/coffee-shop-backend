package com.coffeeshop;

import org.springframework.jdbc.core.JdbcTemplate;

final class DbReset {

    private DbReset() {
    }

    static void reset(JdbcTemplate jdbc) {
        jdbc.execute("DELETE FROM receipts");
        jdbc.execute("DELETE FROM payment_attempts");
        jdbc.execute("DELETE FROM idempotency_keys");
        jdbc.execute("DELETE FROM order_discounts");
        jdbc.execute("DELETE FROM order_lines");
        jdbc.execute("DELETE FROM orders");
        jdbc.execute("UPDATE order_sequence SET next_value = 1001 WHERE id = 1");
        jdbc.execute("UPDATE products SET stock = 10, price_minor = 450, active = TRUE WHERE id = 'cappuccino'");
        jdbc.execute("UPDATE products SET stock = 8, price_minor = 350, active = TRUE WHERE id = 'croissant'");
        jdbc.execute("UPDATE products SET stock = 12, price_minor = 250, active = TRUE WHERE id = 'cookie'");
        jdbc.execute("UPDATE combo_offers SET bundle_price_minor = 700, active = TRUE WHERE id = 'coffee-pastry'");
    }
}
