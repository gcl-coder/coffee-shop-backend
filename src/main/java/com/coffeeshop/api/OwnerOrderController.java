package com.coffeeshop.api;

import com.coffeeshop.domain.PaidOrdersResponse;
import com.coffeeshop.service.OwnerOrderService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class OwnerOrderController {

    private final OwnerOrderService ownerOrderService;

    public OwnerOrderController(OwnerOrderService ownerOrderService) {
        this.ownerOrderService = ownerOrderService;
    }

    @GetMapping("/api/v1/owner/orders")
    public PaidOrdersResponse getPaidOrders(
            @RequestParam(name = "status", required = false, defaultValue = "PAID") String status) {
        return ownerOrderService.getPaidOrders(status);
    }
}
