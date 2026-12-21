package com.coffeeshop.service;

import com.coffeeshop.api.error.ApiException;
import com.coffeeshop.domain.Order;
import com.coffeeshop.domain.OrderStatus;
import com.coffeeshop.domain.Receipt;
import com.coffeeshop.repository.OrderRepository;
import com.coffeeshop.repository.ReceiptRepository;
import com.coffeeshop.repository.ReceiptRepository.ReceiptHeader;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
public class ReceiptService {

    private final OrderRepository orderRepository;
    private final ReceiptRepository receiptRepository;

    public ReceiptService(OrderRepository orderRepository, ReceiptRepository receiptRepository) {
        this.orderRepository = orderRepository;
        this.receiptRepository = receiptRepository;
    }

    public Receipt getReceipt(UUID orderId) {
        Order order = orderRepository.findById(orderId).orElseThrow(() ->
                new ApiException(HttpStatus.NOT_FOUND, "ORDER_NOT_FOUND", "Order was not found."));
        if (order.status() != OrderStatus.PAID) {
            throw new ApiException(HttpStatus.CONFLICT, "ORDER_NOT_PAID",
                    "Receipt is available only after confirmed payment.");
        }
        ReceiptHeader header = receiptRepository.findByOrderId(orderId).orElseThrow(() ->
                new IllegalStateException("Paid order has no receipt: " + orderId));
        return new Receipt(header.orderNumber(), header.customerName(), header.currency(),
                header.subtotalMinor(), header.discountMinor(), header.totalMinor(),
                header.paidAt(), order.lines());
    }
}
