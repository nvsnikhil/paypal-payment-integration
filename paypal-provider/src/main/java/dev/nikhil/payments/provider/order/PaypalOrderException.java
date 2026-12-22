package dev.nikhil.payments.provider.order;

/**
 * Represents an integration failure, not a final payment decision.
 * A caller must reconcile uncertain payment outcomes with PayPal.
 */
public final class PaypalOrderException extends RuntimeException {
    public enum Kind {
        UPSTREAM_HTTP_ERROR,
        OUTCOME_UNCERTAIN,
        INVALID_RESPONSE
    }

    private final Kind kind;
    private final Integer upstreamStatus;

    public PaypalOrderException(Kind kind, Integer upstreamStatus, String message) {
        super(message);
        this.kind = kind;
        this.upstreamStatus = upstreamStatus;
    }

    public Kind kind() {
        return kind;
    }

    public Integer upstreamStatus() {
        return upstreamStatus;
    }
}
