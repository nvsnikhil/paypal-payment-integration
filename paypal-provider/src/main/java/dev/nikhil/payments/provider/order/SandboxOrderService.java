package dev.nikhil.payments.provider.order;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

import dev.nikhil.payments.provider.oauth.SandboxTokenService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

@Service
public class SandboxOrderService {
    static final String BASE_URL = "https://api-m.sandbox.paypal.com";
    private static final String ORDERS = "/v2/checkout/orders";
    private static final Set<String> CURRENCIES = Set.of("USD", "EUR", "GBP", "CAD", "AUD");
    private static final ParameterizedTypeReference<Map<String, Object>> RESPONSE =
            new ParameterizedTypeReference<>() {};

    private final RestClient client;
    private final Supplier<String> accessToken;

    @Autowired
    public SandboxOrderService(SandboxTokenService tokens) {
        this(sandboxClient(), tokens::accessToken);
    }

    SandboxOrderService(RestClient client, Supplier<String> accessToken) {
        this.client = client;
        this.accessToken = accessToken;
    }

    private static RestClient sandboxClient() {
        var httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
        var factory = new JdkClientHttpRequestFactory(httpClient);
        factory.setReadTimeout(Duration.ofSeconds(15));
        return RestClient.builder().baseUrl(BASE_URL).requestFactory(factory).build();
    }

    /**
     * Creates one purchase unit with CAPTURE intent. The caller owns the
     * request ID and must persist/reuse it for retries of this operation.
     */
    public OrderSnapshot createOrder(BigDecimal amount, String currency,
                                     URI returnUrl, URI cancelUrl, UUID requestId) {
        requireRequestId(requestId);
        BigDecimal normalized = validateMoney(amount, currency);
        validateCallback(returnUrl);
        validateCallback(cancelUrl);

        var payload = Map.of(
                "intent", "CAPTURE",
                "purchase_units", List.of(Map.of(
                        "reference_id", requestId.toString(),
                        "amount", Map.of("currency_code", currency,
                                "value", normalized.toPlainString()))),
                "payment_source", Map.of("paypal", Map.of(
                        "experience_context", Map.of(
                                "shipping_preference", "NO_SHIPPING",
                                "user_action", "PAY_NOW",
                                "return_url", returnUrl.toString(),
                                "cancel_url", cancelUrl.toString()))));

        String token = accessToken.get();
        Map<String, Object> result = invoke(() -> client.post()
                .uri(ORDERS)
                .headers(h -> h.setBearerAuth(token))
                .header("PayPal-Request-Id", requestId.toString())
                .header("Prefer", "return=representation")
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.APPLICATION_JSON)
                .body(payload)
                .retrieve()
                .body(RESPONSE));

        OrderSnapshot order = parse(result, null);
        if (("CREATED".equals(order.orderStatus())
                || "PAYER_ACTION_REQUIRED".equals(order.orderStatus()))
                && order.approvalUrl() == null) {
            throw invalid("PayPal did not supply an approval URL.");
        }
        return order;
    }

    /**
     * Captures an order. No automatic retries are attempted here. The caller
     * must retain the capture request ID separately from the create request ID.
     */
    public OrderSnapshot captureOrder(String orderId, UUID requestId) {
        validateOrderId(orderId);
        requireRequestId(requestId);
        String token = accessToken.get();
        Map<String, Object> result = invoke(() -> client.post()
                .uri(ORDERS + "/{orderId}/capture", orderId)
                .headers(h -> h.setBearerAuth(token))
                .header("PayPal-Request-Id", requestId.toString())
                .header("Prefer", "return=representation")
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.APPLICATION_JSON)
                .body(Map.of())
                .retrieve()
                .body(RESPONSE));
        return parse(result, orderId);
    }

    /** Reads the recorded PayPal state for reconciliation. */
    public OrderSnapshot getOrder(String orderId) {
        validateOrderId(orderId);
        String token = accessToken.get();
        Map<String, Object> result = invoke(() -> client.get()
                .uri(ORDERS + "/{orderId}", orderId)
                .headers(h -> h.setBearerAuth(token))
                .accept(MediaType.APPLICATION_JSON)
                .retrieve()
                .body(RESPONSE));
        return parse(result, orderId);
    }

    private static Map<String, Object> invoke(Supplier<Map<String, Object>> request) {
        try {
            Map<String, Object> response = request.get();
            if (response == null) {
                throw invalid("PayPal returned an empty order response.");
            }
            return response;
        } catch (RestClientResponseException ex) {
            int status = ex.getStatusCode().value();
            boolean uncertain = status >= 500 || status == 408 || status == 409 || status == 429;
            throw new PaypalOrderException(
                    uncertain ? PaypalOrderException.Kind.OUTCOME_UNCERTAIN
                            : PaypalOrderException.Kind.UPSTREAM_HTTP_ERROR,
                    status,
                    "PayPal order request did not return a successful response.");
        } catch (RestClientException ex) {
            // Network or decoding errors may follow a successful remote write.
            // Preserve the distinction from a confirmed decline.
            throw new PaypalOrderException(PaypalOrderException.Kind.OUTCOME_UNCERTAIN,
                    null, "PayPal order result could not be confirmed.");
        }
    }

    private static OrderSnapshot parse(Map<String, Object> response, String expectedOrderId) {
        String id = text(response.get("id"), "order ID");
        if (!id.matches("[A-Za-z0-9]{1,64}") || (expectedOrderId != null && !expectedOrderId.equals(id))) {
            throw invalid("PayPal returned an unexpected order ID.");
        }
        String status = text(response.get("status"), "order status");
        List<CaptureSnapshot> captures = new ArrayList<>();

        for (Object unitValue : optionalList(response.get("purchase_units"))) {
            Map<?, ?> unit = object(unitValue, "purchase unit");
            if (unit.get("payments") == null) {
                continue;
            }
            Map<?, ?> payments = object(unit.get("payments"), "payments");
            for (Object captureValue : optionalList(payments.get("captures"))) {
                Map<?, ?> capture = object(captureValue, "capture");
                Map<?, ?> money = object(capture.get("amount"), "capture amount");
                BigDecimal amount;
                try {
                    amount = new BigDecimal(text(money.get("value"), "capture value"));
                } catch (NumberFormatException ex) {
                    throw invalid("PayPal returned a malformed capture amount.");
                }
                if (amount.signum() <= 0) {
                    throw invalid("PayPal returned a non-positive capture amount.");
                }
                Object finalValue = capture.get("final_capture");
                if (finalValue != null && !(finalValue instanceof Boolean)) {
                    throw invalid("PayPal returned an invalid final capture flag.");
                }
                captures.add(new CaptureSnapshot(
                        text(capture.get("id"), "capture ID"),
                        text(capture.get("status"), "capture status"),
                        text(money.get("currency_code"), "capture currency"),
                        amount,
                        (Boolean) finalValue));
            }
        }

        if ("COMPLETED".equals(status) && captures.isEmpty()) {
            throw invalid("Completed PayPal order contains no capture details.");
        }
        return new OrderSnapshot(id, status, approvalLink(response), captures);
    }

    private static String approvalLink(Map<String, Object> response) {
        for (Object linkValue : optionalList(response.get("links"))) {
            Map<?, ?> link = object(linkValue, "order link");
            if ("payer-action".equals(link.get("rel")) || "approve".equals(link.get("rel"))) {
                String href = text(link.get("href"), "approval URL");
                try {
                    URI uri = URI.create(href);
                    String host = uri.getHost();
                    if ("https".equalsIgnoreCase(uri.getScheme())
                            && ("www.sandbox.paypal.com".equalsIgnoreCase(host)
                                || "sandbox.paypal.com".equalsIgnoreCase(host))
                            && uri.getRawUserInfo() == null
                            && (uri.getPort() == -1 || uri.getPort() == 443)) {
                        return href;
                    }
                } catch (IllegalArgumentException ignored) {
                    // Report a sanitized error below.
                }
                throw invalid("PayPal returned an unexpected approval URL.");
            }
        }
        return null;
    }

    private static Map<?, ?> object(Object value, String field) {
        if (value instanceof Map<?, ?> map) {
            return map;
        }
        throw invalid("PayPal response is missing or has malformed " + field + ".");
    }

    private static List<?> optionalList(Object value) {
        if (value == null) {
            return List.of();
        }
        if (value instanceof List<?> list) {
            return list;
        }
        throw invalid("PayPal returned an invalid response collection.");
    }

    private static String text(Object value, String field) {
        if (value instanceof String str && !str.isBlank()) {
            return str;
        }
        throw invalid("PayPal response is missing or has malformed " + field + ".");
    }

    private static BigDecimal validateMoney(BigDecimal amount, String currency) {
        if (currency == null || !CURRENCIES.contains(currency)) {
            throw new IllegalArgumentException("Unsupported currency. Use USD, EUR, GBP, CAD or AUD.");
        }
        if (amount == null || amount.signum() <= 0
                || amount.compareTo(new BigDecimal("99999999.99")) > 0) {
            throw new IllegalArgumentException("Amount must be positive and at most 99999999.99.");
        }
        try {
            return amount.setScale(2, RoundingMode.UNNECESSARY);
        } catch (ArithmeticException ex) {
            throw new IllegalArgumentException("Amount must not have more than two decimal places.");
        }
    }

    private static void validateCallback(URI uri) {
        if (uri == null || uri.getHost() == null || uri.getRawUserInfo() != null || uri.getFragment() != null) {
            throw new IllegalArgumentException("A valid checkout callback URL is required.");
        }
        String host = uri.getHost().toLowerCase(Locale.ROOT);
        boolean loopback = "localhost".equals(host) || "127.0.0.1".equals(host);
        if (!"https".equalsIgnoreCase(uri.getScheme())
                && !("http".equalsIgnoreCase(uri.getScheme()) && loopback)) {
            throw new IllegalArgumentException("Checkout callbacks must use HTTPS or local HTTP.");
        }
    }

    private static void requireRequestId(UUID requestId) {
        if (requestId == null) {
            throw new IllegalArgumentException("A stable request ID is required.");
        }
    }

    private static void validateOrderId(String orderId) {
        if (orderId == null || !orderId.matches("[A-Za-z0-9]{1,64}")) {
            throw new IllegalArgumentException("Invalid PayPal order ID.");
        }
    }

    private static PaypalOrderException invalid(String message) {
        return new PaypalOrderException(PaypalOrderException.Kind.INVALID_RESPONSE, null, message);
    }
}
