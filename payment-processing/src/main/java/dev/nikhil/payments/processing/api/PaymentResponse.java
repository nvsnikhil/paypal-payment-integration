package dev.nikhil.payments.processing.api;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import dev.nikhil.payments.processing.payment.Payment;
import dev.nikhil.payments.processing.payment.PaymentStatus;

/** Public sandbox API projection; excludes internal operation request IDs and credentials. */
public record PaymentResponse(
        UUID paymentId, String merchantReference, BigDecimal amount, String currency,
        PaymentStatus status, String paypalOrderId, String approvalUrl, String captureId,
        String lastErrorCode, Instant createdAt, Instant updatedAt) {

    static PaymentResponse from(Payment payment) {
        // A historical approval URL is not an invitation to reapprove a captured payment.
        String approval = payment.status() == PaymentStatus.AWAITING_APPROVAL ? payment.approvalUrl() : null;
        return new PaymentResponse(payment.id(), payment.merchantReference(), payment.amount(),
                payment.currency(), payment.status(), payment.paypalOrderId(), approval,
                payment.captureId(), payment.lastErrorCode(), payment.createdAt(), payment.updatedAt());
    }
}
