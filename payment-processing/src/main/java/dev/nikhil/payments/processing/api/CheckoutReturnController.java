package dev.nikhil.payments.processing.api;

import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Browser redirects are informational only. No unauthenticated GET can capture,
 * cancel, change a stored payment, or expose payment details.
 */
@RestController
public class CheckoutReturnController {
    @GetMapping(path = "/checkout/return", produces = MediaType.TEXT_PLAIN_VALUE)
    public ResponseEntity<String> returned() {
        return message("PayPal checkout returned. This does not confirm payment. "
                + "Return to the merchant to verify and capture the payment.");
    }

    @GetMapping(path = "/checkout/cancel", produces = MediaType.TEXT_PLAIN_VALUE)
    public ResponseEntity<String> cancelled() {
        return message("PayPal checkout was interrupted. This does not confirm cancellation. "
                + "Return to the merchant to check the current payment status.");
    }

    private ResponseEntity<String> message(String body) {
        return ResponseEntity.ok().contentType(MediaType.TEXT_PLAIN)
                .header("Cache-Control", "no-store")
                .header("Referrer-Policy", "no-referrer")
                .header("X-Content-Type-Options", "nosniff")
                .body(body);
    }
}
