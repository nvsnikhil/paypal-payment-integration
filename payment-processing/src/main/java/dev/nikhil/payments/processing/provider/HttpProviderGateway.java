package dev.nikhil.payments.processing.provider;

import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

@Component
public class HttpProviderGateway implements ProviderGateway {
    private static final Logger LOGGER = LoggerFactory.getLogger(HttpProviderGateway.class);
    private static final String ORDERS = "/internal/v1/paypal/orders";
    private final RestClient client;
    private final String internalKey;

    @Autowired
    public HttpProviderGateway(
            @Value("${provider.base-url:${PAYPAL_PROVIDER_URL:http://127.0.0.1:8083}}") String baseUrl,
            @Value("${internal.api-key:${PAYMENT_INTERNAL_API_KEY:}}") String key) {
        this(createClient(baseUrl), key);
    }

    HttpProviderGateway(RestClient client, String key) {
        this.client = client;
        this.internalKey = key;
    }

    private static RestClient createClient(String baseUrl) {
        URI uri = URI.create(baseUrl);
        String host = uri.getHost();
        boolean local = "localhost".equalsIgnoreCase(host) || "127.0.0.1".equals(host)
                || "paypal-provider".equalsIgnoreCase(host);
        if (host == null || uri.getUserInfo() != null || uri.getQuery() != null
                || uri.getFragment() != null
                || !(uri.getPath().isEmpty() || "/".equals(uri.getPath()))
                || !("https".equalsIgnoreCase(uri.getScheme())
                || ("http".equalsIgnoreCase(uri.getScheme()) && local))) {
            throw new IllegalArgumentException("Invalid trusted provider base URL.");
        }
        var http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(4))
                .followRedirects(HttpClient.Redirect.NEVER).build();
        var factory = new JdkClientHttpRequestFactory(http);
        factory.setReadTimeout(Duration.ofSeconds(45));
        return RestClient.builder().baseUrl(baseUrl).requestFactory(factory).build();
    }

    @Override
    public Order create(BigDecimal amount, String currency, URI returnUrl, URI cancelUrl, UUID key) {
        requireConfiguredKey();
        if (key == null) throw new IllegalArgumentException("Create request ID is required.");
        return invoke(() -> client.post().uri(ORDERS)
                .header("X-Internal-Api-Key", internalKey)
                .header("Idempotency-Key", key.toString())
                .contentType(MediaType.APPLICATION_JSON).accept(MediaType.APPLICATION_JSON)
                .body(Map.of("amount", amount, "currency", currency,
                        "returnUrl", returnUrl.toString(), "cancelUrl", cancelUrl.toString()))
                .retrieve().body(Order.class));
    }

    @Override
    public Order retrieve(String orderId) {
        requireConfiguredKey();
        requireOrderId(orderId);
        return invoke(() -> client.get().uri(ORDERS + "/{id}", orderId)
                .header("X-Internal-Api-Key", internalKey).accept(MediaType.APPLICATION_JSON)
                .retrieve().body(Order.class));
    }

    @Override
    public Order capture(String orderId, UUID key) {
        requireConfiguredKey();
        requireOrderId(orderId);
        if (key == null) throw new IllegalArgumentException("Capture request ID is required.");
        return invoke(() -> client.post().uri(ORDERS + "/{id}/capture", orderId)
                .header("X-Internal-Api-Key", internalKey)
                .header("Idempotency-Key", key.toString()).accept(MediaType.APPLICATION_JSON)
                .retrieve().body(Order.class));
    }

    private void requireConfiguredKey() {
        if (internalKey == null || !internalKey.matches("[A-Za-z0-9_-]{32,128}")) {
            throw new ProviderGatewayException(ProviderGatewayException.Kind.NOT_SENT, null,
                    "Internal provider authentication is not configured.");
        }
    }

    private static void requireOrderId(String orderId) {
        if (orderId == null || !orderId.matches("[A-Za-z0-9]{1,64}")) {
            throw new IllegalArgumentException("Invalid provider order ID.");
        }
    }

    private static Order invoke(Supplier<Order> request) {
        try {
            Order result = request.get();
            if (result == null) throw ProviderGatewayException.uncertain();
            return result;
        } catch (RestClientResponseException ex) {
            // Even a non-2xx write response is not evidence of a failed payment.
            LOGGER.warn("Provider operation did not return success: HTTP {}", ex.getStatusCode().value());
            throw new ProviderGatewayException(ProviderGatewayException.Kind.UNCERTAIN,
                    ex.getStatusCode().value(), "Provider result could not be confirmed.");
        } catch (RestClientException ex) {
            LOGGER.warn("Provider transport or decoding failure: {}", ex.getClass().getSimpleName());
            throw ProviderGatewayException.uncertain();
        }
    }
}
