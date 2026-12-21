package com.coffeeshop.api.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;

public record CreateOrderRequest(
        @NotBlank(message = "customerName must not be blank")
        @Size(max = 80, message = "customerName must be at most 80 characters")
        String customerName,

        @NotNull(message = "items must be present")
        @Size(min = 1, message = "items must contain at least one line")
        @Valid
        List<OrderItemRequest> items
) {

    public record OrderItemRequest(
            @NotBlank(message = "itemId must not be blank")
            String itemId,

            @NotNull(message = "quantity must be present")
            @Min(value = 1, message = "quantity must be at least 1")
            @Max(value = 20, message = "quantity must be at most 20")
            Integer quantity
    ) {
    }
}
