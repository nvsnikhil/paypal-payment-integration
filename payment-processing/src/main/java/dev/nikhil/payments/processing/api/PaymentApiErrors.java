package dev.nikhil.payments.processing.api;

import dev.nikhil.payments.processing.payment.PaymentException;
import dev.nikhil.payments.processing.provider.ProviderGatewayException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

/** Converts known failures to stable, non-sensitive API errors. */
@RestControllerAdvice(assignableTypes = PaymentController.class)
public class PaymentApiErrors {
    public record ApiError(String code, String message) {}

    @ExceptionHandler(PaymentException.class)
    public ResponseEntity<ApiError> payment(PaymentException error) {
        HttpStatus status = switch (error.code()) {
            case INVALID_REQUEST -> HttpStatus.BAD_REQUEST;
            case NOT_FOUND -> HttpStatus.NOT_FOUND;
            case REFERENCE_CONFLICT, CONCURRENT_UPDATE, INVALID_TRANSITION, RECOVERY_REQUIRED -> HttpStatus.CONFLICT;
        };
        return ResponseEntity.status(status).body(new ApiError(error.code().name(), error.getMessage()));
    }

    @ExceptionHandler({HttpMessageNotReadableException.class, MethodArgumentTypeMismatchException.class})
    public ResponseEntity<ApiError> invalidRequest(Exception ignored) {
        return ResponseEntity.badRequest().body(new ApiError("INVALID_REQUEST",
                "Invalid JSON body or payment identifier."));
    }

    @ExceptionHandler(ProviderGatewayException.class)
    public ResponseEntity<ApiError> provider(ProviderGatewayException error) {
        if (error.kind() == ProviderGatewayException.Kind.NOT_SENT) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .body(new ApiError("PROVIDER_NOT_CONFIGURED", "Payment provider is unavailable."));
        }
        return ResponseEntity.status(HttpStatus.BAD_GATEWAY)
                .body(new ApiError("PROVIDER_UNAVAILABLE", "Provider response could not be verified. Check payment status."));
    }
}
