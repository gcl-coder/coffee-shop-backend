package com.coffeeshop.repository;

import com.coffeeshop.domain.CatalogItem;
import com.coffeeshop.domain.Category;
import com.coffeeshop.domain.ComboOffer;
import com.coffeeshop.domain.MenuItem;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class MenuRepository {

    private final JdbcTemplate jdbc;

    public MenuRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public List<Category> findCategories() {
        return jdbc.query("SELECT id, name FROM categories ORDER BY sort_order, id",
                (rs, rowNum) -> new Category(rs.getString("id"), rs.getString("name")));
    }

    public List<MenuItem> findSellableItems() {
        return jdbc.query("""
                        SELECT id, category_id, name, price_minor, currency, stock
                        FROM products
                        WHERE active = TRUE
                        ORDER BY sort_order, id
                        """,
                (rs, rowNum) -> {
                    int stock = rs.getInt("stock");
                    return new MenuItem(
                            rs.getString("id"),
                            rs.getString("category_id"),
                            rs.getString("name"),
                            rs.getLong("price_minor"),
                            rs.getString("currency"),
                            stock,
                            stock > 0);
                });
    }

    public List<CatalogItem> findCatalogItems(Collection<String> ids) {
        if (ids.isEmpty()) {
            return List.of();
        }
        String placeholders = ids.stream().map(id -> "?").collect(Collectors.joining(", "));
        return jdbc.query("""
                        SELECT id, category_id, name, price_minor, currency, stock, active
                        FROM products
                        WHERE id IN (%s)
                        """.formatted(placeholders),
                (rs, rowNum) -> mapCatalogItem(rs),
                ids.toArray());
    }

    public Optional<CatalogItem> findCatalogItemForUpdate(String id) {
        List<CatalogItem> rows = jdbc.query("""
                        SELECT id, category_id, name, price_minor, currency, stock, active
                        FROM products
                        WHERE id = ?
                        FOR UPDATE
                        """,
                (rs, rowNum) -> mapCatalogItem(rs),
                id);
        return rows.stream().findFirst();
    }

    private CatalogItem mapCatalogItem(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new CatalogItem(
                rs.getString("id"),
                rs.getString("category_id"),
                rs.getString("name"),
                rs.getLong("price_minor"),
                rs.getString("currency"),
                rs.getInt("stock"),
                rs.getBoolean("active"));
    }

    public List<ComboOffer> findActiveOffers() {
        return jdbc.query("""
                        SELECT id, name, first_item_id, second_item_id, bundle_price_minor, active
                        FROM combo_offers
                        WHERE active = TRUE
                        ORDER BY id
                        """,
                (rs, rowNum) -> new ComboOffer(
                        rs.getString("id"),
                        rs.getString("name"),
                        rs.getString("first_item_id"),
                        rs.getString("second_item_id"),
                        rs.getLong("bundle_price_minor"),
                        rs.getBoolean("active")));
    }

    public int decrementStock(String itemId, int quantity) {
        return jdbc.update("""
                        UPDATE products
                        SET stock = stock - ?
                        WHERE id = ? AND stock >= ?
                        """,
                quantity, itemId, quantity);
    }
}
