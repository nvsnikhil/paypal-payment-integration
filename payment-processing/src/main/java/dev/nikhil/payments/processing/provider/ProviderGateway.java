package dev.nikhil.payments.processing.provider;

import java.math.BigDecimal;
import java.net.URI;
import java.util.List;
import java.util.UUID;

/** Contract for the trusted, separate PayPal provider service. */
public interface ProviderGateway {
    record Capture(String captureId, String status, String currency, BigDecimal amount,
                   Boolean finalCapture) {}

    record Order(String orderId, String orderStatus, String approvalUrl, List<Capture> captures) {}

    Order create(BigDecimal amount, String currency, URI returnUrl, URI cancelUrl, UUID key);
    Order retrieve(String orderId);
    Order capture(String orderId, UUID key);
}
