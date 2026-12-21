INSERT INTO shop_settings (setting_key, setting_value) VALUES ('currency', 'USD');

INSERT INTO categories (id, name, sort_order) VALUES
    ('beverages', 'Beverages', 1),
    ('bakery', 'Bakery', 2);

INSERT INTO products (id, category_id, name, price_minor, currency, stock, sort_order) VALUES
    ('cappuccino', 'beverages', 'Cappuccino', 450, 'USD', 10, 1),
    ('croissant', 'bakery', 'Croissant', 350, 'USD', 8, 2),
    ('cookie', 'bakery', 'Cookie', 250, 'USD', 12, 3);

INSERT INTO combo_offers (id, name, first_item_id, second_item_id, bundle_price_minor, active) VALUES
    ('coffee-pastry', 'Coffee and pastry', 'cappuccino', 'croissant', 700, TRUE);

INSERT INTO order_sequence (id, next_value) VALUES (1, 1001);
