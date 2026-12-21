package com.coffeeshop.service;

import com.coffeeshop.api.error.ApiException;
import com.coffeeshop.domain.PaidOrdersResponse;
import com.coffeeshop.repository.OrderRepository;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
public class OwnerOrderService {

    private final OrderRepository orderRepository;

    public OwnerOrderService(OrderRepository orderRepository) {
        this.orderRepository = orderRepository;
    }

    public PaidOrdersResponse getPaidOrders(String status) {
        if (!"PAID".equals(status)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "UNSUPPORTED_ORDER_STATUS",
                    "Only status=PAID is supported in this assessment slice.");
        }
        return new PaidOrdersResponse(orderRepository.findPaidOrders());
    }
}
