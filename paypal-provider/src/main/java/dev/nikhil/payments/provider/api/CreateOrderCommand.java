package dev.nikhil.payments.provider.api;

import java.math.BigDecimal;
import java.net.URI;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

public record CreateOrderCommand(
        @NotNull @DecimalMin("0.01") @Digits(integer = 8, fraction = 2) BigDecimal amount,
        @NotNull @Pattern(regexp = "USD|EUR|GBP|CAD|AUD") String currency,
        @NotNull URI returnUrl,
        @NotNull URI cancelUrl) {
}
