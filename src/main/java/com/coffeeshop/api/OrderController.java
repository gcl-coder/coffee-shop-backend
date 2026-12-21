package com.coffeeshop.api;

import com.coffeeshop.api.dto.CreateOrderRequest;
import com.coffeeshop.api.dto.MockPaymentRequest;
import com.coffeeshop.domain.Order;
import com.coffeeshop.domain.Receipt;
import com.coffeeshop.service.ApiResponse;
import com.coffeeshop.service.OrderService;
import com.coffeeshop.service.PaymentService;
import com.coffeeshop.service.ReceiptService;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/orders")
public class OrderController {

    private final OrderService orderService;
    private final PaymentService paymentService;
    private final ReceiptService receiptService;

    public OrderController(OrderService orderService, PaymentService paymentService,
                           ReceiptService receiptService) {
        this.orderService = orderService;
        this.paymentService = paymentService;
        this.receiptService = receiptService;
    }

    @PostMapping
    public ResponseEntity<String> create(
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @Valid @RequestBody CreateOrderRequest request) {
        ApiResponse response = orderService.createOrder(idempotencyKey, request);
        return ResponseEntity.status(response.status())
                .contentType(MediaType.APPLICATION_JSON)
                .body(response.body());
    }

    @GetMapping("/{orderId}")
    public Order getOrder(@PathVariable UUID orderId) {
        return orderService.getOrder(orderId);
    }

    @PostMapping("/{orderId}/payments/mock")
    public ResponseEntity<String> pay(
            @PathVariable UUID orderId,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @Valid @RequestBody MockPaymentRequest request) {
        ApiResponse response = paymentService.pay(orderId, idempotencyKey, request.outcome());
        return ResponseEntity.status(response.status())
                .contentType(MediaType.APPLICATION_JSON)
                .body(response.body());
    }

    @GetMapping("/{orderId}/receipt")
    public Receipt getReceipt(@PathVariable UUID orderId) {
        return receiptService.getReceipt(orderId);
    }
}
