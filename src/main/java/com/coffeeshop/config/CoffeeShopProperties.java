package com.coffeeshop.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "coffee-shop")
public class CoffeeShopProperties {

    private String currency = "USD";
    private final OrderNumber orderNumber = new OrderNumber();
    private final Owner owner = new Owner();

    public String getCurrency() {
        return currency;
    }

    public void setCurrency(String currency) {
        this.currency = currency;
    }

    public OrderNumber getOrderNumber() {
        return orderNumber;
    }

    public Owner getOwner() {
        return owner;
    }

    public static class OrderNumber {
        private String prefix = "C-";

        public String getPrefix() {
            return prefix;
        }

        public void setPrefix(String prefix) {
            this.prefix = prefix;
        }
    }

    public static class Owner {
        private String username = "owner";
        private String passwordHash = "";

        public String getUsername() {
            return username;
        }

        public void setUsername(String username) {
            this.username = username;
        }

        public String getPasswordHash() {
            return passwordHash;
        }

        public void setPasswordHash(String passwordHash) {
            this.passwordHash = passwordHash;
        }
    }
}
