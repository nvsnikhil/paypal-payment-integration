package dev.nikhil.payments.processing.payment;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import java.util.UUID;

/**
 * Immutable persisted transaction. A new copy is produced for every transition.
 * The processing service owns both operation IDs and the lifecycle state.
 */
public record Payment(
        UUID id,
        String merchantReference,
        BigDecimal amount,
        String currency,
        PaymentStatus status,
        UUID createRequestId,
        UUID captureRequestId,
        String paypalOrderId,
        String approvalUrl,
        String captureId,
        String lastErrorCode,
        Instant createFirstAttemptAt,
        Instant captureFirstAttemptAt,
        Instant createdAt,
        Instant updatedAt,
        long version) {

    static Payment create(String reference, BigDecimal amount, String currency, Instant now) {
        Instant timestamp = now.truncatedTo(ChronoUnit.MILLIS);
        return new Payment(UUID.randomUUID(), reference, amount, currency, PaymentStatus.CREATED,
                UUID.randomUUID(), UUID.randomUUID(), null, null, null, null,
                null, null, timestamp, timestamp, 0L);
    }

    /**
     * Apply a permitted transition. Null provider fields preserve stored values.
     * A null error code clears the previous error. First-attempt times never reset.
     */
    public Payment advance(PaymentStatus next, String orderId, String approval,
                           String capturedId, String errorCode, Instant now) {
        if (!status.allows(next)) {
            throw invalid("Payment state transition is not permitted.");
        }
        Objects.requireNonNull(now, "transition time");

        String resultingOrder = retainIdentity(paypalOrderId, orderId, "order");
        String resultingCapture = retainIdentity(captureId, capturedId, "capture");
        String resultingApproval = approval != null ? approval : approvalUrl;

        if (resultingApproval != null && resultingApproval.length() > 2048) {
            throw invalid("Approval URL exceeds the storage limit.");
        }
        if (errorCode != null && !errorCode.matches("[A-Z0-9_]{1,64}")) {
            throw invalid("Invalid payment error code.");
        }

        boolean requiresOrder = switch (next) {
            case AWAITING_APPROVAL, APPROVED, CAPTURE_IN_PROGRESS,
                    CAPTURE_UNKNOWN, CAPTURE_PENDING, SUCCEEDED -> true;
            default -> false;
        };
        if (requiresOrder && resultingOrder == null) {
            throw invalid("Payment state requires a PayPal order ID.");
        }
        if (next == PaymentStatus.AWAITING_APPROVAL
                && (resultingApproval == null || resultingApproval.isBlank())) {
            throw invalid("Awaiting approval requires a checkout URL.");
        }
        if (next == PaymentStatus.SUCCEEDED && resultingCapture == null) {
            throw invalid("Successful payment requires a capture ID.");
        }

        Instant timestamp = now.truncatedTo(ChronoUnit.MILLIS);
        if (timestamp.isBefore(updatedAt)) {
            // A backward wall-clock adjustment must not move stored time backward.
            timestamp = updatedAt;
        }
        Instant createAttempt = createFirstAttemptAt;
        if (next == PaymentStatus.ORDER_CREATING && createAttempt == null) {
            createAttempt = timestamp;
        }
        Instant captureAttempt = captureFirstAttemptAt;
        if (next == PaymentStatus.CAPTURE_IN_PROGRESS && captureAttempt == null) {
            captureAttempt = timestamp;
        }

        return new Payment(id, merchantReference, amount, currency, next,
                createRequestId, captureRequestId, resultingOrder, resultingApproval,
                resultingCapture, errorCode, createAttempt, captureAttempt,
                createdAt, timestamp, version + 1);
    }

    private static String retainIdentity(String existing, String incoming, String label) {
        if (incoming != null && !incoming.matches("[A-Za-z0-9]{1,64}")) {
            throw invalid("Invalid PayPal " + label + " ID.");
        }
        if (existing != null && incoming != null && !existing.equals(incoming)) {
            throw invalid("A recorded PayPal " + label + " ID cannot be replaced.");
        }
        return incoming != null ? incoming : existing;
    }

    private static PaymentException invalid(String message) {
        return new PaymentException(PaymentException.Code.INVALID_TRANSITION, message);
    }
}
