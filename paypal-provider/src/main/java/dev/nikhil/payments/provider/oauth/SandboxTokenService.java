package dev.nikhil.payments.provider.oauth;

import java.net.http.HttpClient;
import java.time.Clock;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

/**
 * Exchanges sandbox credentials for an OAuth token. The token stays inside
 * the provider service; it is never returned to API callers.
 */
@Service
public class SandboxTokenService {
    private static final Logger LOGGER = LoggerFactory.getLogger(SandboxTokenService.class);
    static final String SANDBOX_BASE_URL = "https://api-m.sandbox.paypal.com";
    private static final String TOKEN_PATH = "/v1/oauth2/token";
    private static final long RENEWAL_MARGIN_SECONDS = 60;

    private final RestClient client;
    private final String clientId;
    private final String clientSecret;
    private final Clock clock;

    // Guarded by the synchronized accessToken method.
    private String cachedToken;
    private Instant renewAfter = Instant.MIN;

    @Autowired
    public SandboxTokenService(
            @Value("${paypal.client-id:${PAYPAL_CLIENT_ID:}}") String clientId,
            @Value("${paypal.client-secret:${PAYPAL_CLIENT_SECRET:}}") String clientSecret) {
        this(sandboxClient(), clientId, clientSecret, Clock.systemUTC());
    }

    // Package-private constructor: tests can supply an isolated mock client.
    SandboxTokenService(RestClient client, String clientId, String clientSecret, Clock clock) {
        this.client = client;
        this.clientId = clientId;
        this.clientSecret = clientSecret;
        this.clock = clock;
    }

    private static RestClient sandboxClient() {
        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(Duration.ofSeconds(10));
        return RestClient.builder()
                .baseUrl(SANDBOX_BASE_URL)
                .requestFactory(requestFactory)
                .build();
    }

    /**
     * Refresh at most once for concurrent requests within this JVM.
     * A failed refresh is never treated as a successful authentication.
     */
    public synchronized String accessToken() {
        Instant now = clock.instant();
        if (cachedToken != null && now.isBefore(renewAfter)) {
            return cachedToken;
        }

        if (clientId == null || clientId.isBlank()
                || clientSecret == null || clientSecret.isBlank()) {
            LOGGER.warn("PayPal OAuth unavailable: credentials are not configured");
            throw new PaypalOAuthException("PayPal sandbox credentials are not configured.");
        }

        var form = new LinkedMultiValueMap<String, String>();
        form.add("grant_type", "client_credentials");

        Map<String, Object> response;
        try {
            response = client.post()
                    .uri(TOKEN_PATH)
                    .headers(headers -> headers.setBasicAuth(clientId, clientSecret))
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .accept(MediaType.APPLICATION_JSON)
                    .body(form)
                    .retrieve()
                    .body(new ParameterizedTypeReference<Map<String, Object>>() {});
        } catch (RestClientResponseException ex) {
            LOGGER.warn("PayPal OAuth rejected: HTTP {}", ex.getStatusCode().value());
            throw new PaypalOAuthException("PayPal sandbox authentication request failed.");
        } catch (RestClientException ex) {
            LOGGER.warn("PayPal OAuth transport or decoding failure: {}", ex.getClass().getSimpleName());
            // Do not include raw upstream responses or Authorization headers.
            throw new PaypalOAuthException("PayPal sandbox authentication request failed.");
        }

        if (response == null
                || !(response.get("access_token") instanceof String token)
                || token.isBlank()
                || !(response.get("token_type") instanceof String type)
                || !"Bearer".equalsIgnoreCase(type)
                || !(response.get("expires_in") instanceof Number expiry)
                || expiry.longValue() <= 0) {
            LOGGER.warn("PayPal OAuth response failed validation");
            throw new PaypalOAuthException("PayPal returned an invalid OAuth response.");
        }

        // Measure from the start of the network request, conservatively.
        long secondsUntilRenewal = Math.max(0, expiry.longValue() - RENEWAL_MARGIN_SECONDS);
        Instant nextRenewal;
        try {
            nextRenewal = now.plusSeconds(secondsUntilRenewal);
        } catch (DateTimeException | ArithmeticException ex) {
            throw new PaypalOAuthException("PayPal returned an invalid OAuth expiry.");
        }
        cachedToken = token;
        renewAfter = nextRenewal;
        return cachedToken;
    }
}
