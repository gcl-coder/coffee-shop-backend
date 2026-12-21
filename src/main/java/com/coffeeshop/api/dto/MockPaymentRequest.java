package com.coffeeshop.api.dto;

import com.coffeeshop.domain.PaymentOutcome;
import jakarta.validation.constraints.NotNull;

public record MockPaymentRequest(
        @NotNull(message = "outcome must be present")
        PaymentOutcome outcome
) {
}
