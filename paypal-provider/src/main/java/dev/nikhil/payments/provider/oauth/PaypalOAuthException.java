package dev.nikhil.payments.provider.oauth;

/**
 * An intentionally sanitized integration error. Neither credentials nor raw
 * PayPal response bodies should appear in application error messages.
 */
public final class PaypalOAuthException extends RuntimeException {
    public PaypalOAuthException(String message) {
        super(message);
    }
}
