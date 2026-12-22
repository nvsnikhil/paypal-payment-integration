package dev.nikhil.payments.processing.provider;

public final class ProviderGatewayException extends RuntimeException {
    public enum Kind { NOT_SENT, UNCERTAIN }
    private final Kind kind;
    private final Integer httpStatus;

    public ProviderGatewayException(Kind kind, Integer httpStatus, String message) {
        super(message);
        this.kind = kind;
        this.httpStatus = httpStatus;
    }

    public Kind kind() { return kind; }
    public Integer httpStatus() { return httpStatus; }

    public static ProviderGatewayException uncertain() {
        return new ProviderGatewayException(Kind.UNCERTAIN, null,
                "Provider response could not be verified.");
    }
}
