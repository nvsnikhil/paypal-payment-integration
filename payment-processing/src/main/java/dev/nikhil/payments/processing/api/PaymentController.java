package dev.nikhil.payments.processing.api;

import java.net.URI;
import java.util.UUID;

import dev.nikhil.payments.processing.payment.Payment;
import dev.nikhil.payments.processing.payment.PaymentException;
import dev.nikhil.payments.processing.payment.PaymentOrchestrator;
import dev.nikhil.payments.processing.payment.PaymentService;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping(path = "/api/v1/payments", produces = MediaType.APPLICATION_JSON_VALUE)
public class PaymentController {
    private final PaymentService payments;
    private final PaymentOrchestrator orchestrator;

    public PaymentController(PaymentService payments, PaymentOrchestrator orchestrator) {
        this.payments = payments;
        this.orchestrator = orchestrator;
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<PaymentResponse> create(@RequestBody CreatePaymentRequest request) {
        if (request == null) {
            throw new PaymentException(PaymentException.Code.INVALID_REQUEST, "Payment request is required.");
        }
        var result = payments.create(request.merchantReference(), request.amount(), request.currency());
        PaymentResponse body = PaymentResponse.from(result.payment());
        if (result.created()) {
            return ResponseEntity.created(URI.create("/api/v1/payments/" + result.payment().id())).body(body);
        }
        return ResponseEntity.ok(body);
    }

    @GetMapping("/{paymentId}")
    public PaymentResponse get(@PathVariable("paymentId") UUID id) {
        return PaymentResponse.from(payments.get(id));
    }

    @PostMapping("/{paymentId}/checkout")
    public ResponseEntity<PaymentResponse> checkout(@PathVariable("paymentId") UUID id) {
        return operation(orchestrator.checkout(id));
    }

    @PostMapping("/{paymentId}/capture")
    public ResponseEntity<PaymentResponse> capture(@PathVariable("paymentId") UUID id) {
        return operation(orchestrator.capture(id));
    }

    @PostMapping("/{paymentId}/reconcile")
    public ResponseEntity<PaymentResponse> reconcile(@PathVariable("paymentId") UUID id) {
        return operation(orchestrator.reconcile(id));
    }

    private ResponseEntity<PaymentResponse> operation(Payment payment) {
        PaymentResponse body = PaymentResponse.from(payment);
        if ("PROVIDER_NOT_CONFIGURED".equals(payment.lastErrorCode())) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(body);
        }
        return switch (payment.status()) {
            case ORDER_CREATING, ORDER_CREATE_UNKNOWN, CAPTURE_IN_PROGRESS,
                    CAPTURE_UNKNOWN, CAPTURE_PENDING -> ResponseEntity.accepted().body(body);
            default -> ResponseEntity.ok(body);
        };
    }
}
