package com.coffeeshop.domain;

import java.util.List;

public record PaidOrdersResponse(List<Order> orders) {
}
