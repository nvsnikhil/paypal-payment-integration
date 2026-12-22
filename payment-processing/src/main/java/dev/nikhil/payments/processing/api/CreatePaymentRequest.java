package dev.nikhil.payments.processing.api;

import java.math.BigDecimal;

/** Domain service centrally validates and normalizes these fields. */
public record CreatePaymentRequest(String merchantReference, BigDecimal amount, String currency) {}
