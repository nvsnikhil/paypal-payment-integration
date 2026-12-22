package dev.nikhil.payments.provider.api;

import java.util.UUID;
import dev.nikhil.payments.provider.order.OrderSnapshot;
import dev.nikhil.payments.provider.order.SandboxOrderService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Private API consumed by the payment processing service. */
@RestController
@RequestMapping(value = "/internal/v1/paypal/orders", produces = MediaType.APPLICATION_JSON_VALUE)
public class ProviderOrderController {
    private final SandboxOrderService orders;

    public ProviderOrderController(SandboxOrderService orders) {
        this.orders = orders;
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<OrderSnapshot> create(
            @Valid @RequestBody CreateOrderCommand command,
            @RequestHeader("Idempotency-Key") UUID requestId) {
        OrderSnapshot result = orders.createOrder(command.amount(), command.currency(),
                command.returnUrl(), command.cancelUrl(), requestId);
        return ResponseEntity.status(HttpStatus.CREATED).body(result);
    }

    @GetMapping("/{orderId}")
    public OrderSnapshot retrieve(@PathVariable String orderId) {
        return orders.getOrder(orderId);
    }

    @PostMapping("/{orderId}/capture")
    public OrderSnapshot capture(
            @PathVariable String orderId,
            @RequestHeader("Idempotency-Key") UUID requestId) {
        return orders.captureOrder(orderId, requestId);
    }
}
