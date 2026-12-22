package dev.nikhil.payments.provider.api;

/** A reconciliation-required error is not evidence that payment failed. */
public record ProviderError(
        String code,
        String message,
        Integer upstreamStatus,
        boolean reconciliationRequired) {
}
