package dev.nikhil.payments.provider.order;

import java.math.BigDecimal;

/** A single PayPal capture, distinct from its parent order. */
public record CaptureSnapshot(
        String captureId,
        String status,
        String currency,
        BigDecimal amount,
        Boolean finalCapture) {
}
