package com.coffeeshop.domain;

public record PaymentResult(PaymentResultOutcome outcome, Order order) {
}
