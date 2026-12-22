package dev.nikhil.payments.provider.api;

import dev.nikhil.payments.provider.oauth.PaypalOAuthException;
import dev.nikhil.payments.provider.order.PaypalOrderException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@RestControllerAdvice(assignableTypes = ProviderOrderController.class)
public class ProviderExceptionAdvice {
    private static final Logger LOGGER = LoggerFactory.getLogger(ProviderExceptionAdvice.class);
    @ExceptionHandler({
            IllegalArgumentException.class,
            MethodArgumentNotValidException.class,
            HttpMessageNotReadableException.class,
            MissingRequestHeaderException.class,
            MethodArgumentTypeMismatchException.class
    })
    public ResponseEntity<ProviderError> invalidRequest(Exception ignored) {
        return ResponseEntity.badRequest().body(new ProviderError(
                "INVALID_REQUEST", "Order request is invalid.", null, false));
    }

    @ExceptionHandler(PaypalOAuthException.class)
    public ResponseEntity<ProviderError> oauthUnavailable(PaypalOAuthException ignored) {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(new ProviderError(
                "PAYPAL_AUTH_UNAVAILABLE", "PayPal authentication is unavailable.", null, false));
    }

    @ExceptionHandler(PaypalOrderException.class)
    public ResponseEntity<ProviderError> upstream(PaypalOrderException error) {
        LOGGER.warn("PayPal order operation requires verification: kind={}, upstreamStatus={}",
                error.kind(), error.upstreamStatus());
        HttpStatus status = error.kind() == PaypalOrderException.Kind.OUTCOME_UNCERTAIN
                ? HttpStatus.SERVICE_UNAVAILABLE : HttpStatus.BAD_GATEWAY;
        return ResponseEntity.status(status).body(new ProviderError(
                "PAYPAL_" + error.kind().name(), "PayPal order result requires verification.",
                error.upstreamStatus(), true));
    }
}
