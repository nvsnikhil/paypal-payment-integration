package dev.nikhil.payments.provider.order;

import java.util.List;

/** Minimal provider-owned representation; no raw PayPal payload or payer PII. */
public record OrderSnapshot(
        String orderId,
        String orderStatus,
        String approvalUrl,
        List<CaptureSnapshot> captures) {

    public OrderSnapshot {
        captures = List.copyOf(captures);
    }
}
