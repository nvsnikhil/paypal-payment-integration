package dev.nikhil.payments.processing.payment;

public final class PaymentException extends RuntimeException {
    public enum Code {
        INVALID_REQUEST,
        NOT_FOUND,
        REFERENCE_CONFLICT,
        CONCURRENT_UPDATE,
        INVALID_TRANSITION,
        RECOVERY_REQUIRED
    }

    private final Code code;

    public PaymentException(Code code, String message) {
        super(message);
        this.code = code;
    }

    public Code code() {
        return code;
    }
}
