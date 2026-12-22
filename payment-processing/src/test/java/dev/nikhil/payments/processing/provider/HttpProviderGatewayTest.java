package dev.nikhil.payments.processing.provider;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

import java.math.BigDecimal;
import java.net.URI;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

class HttpProviderGatewayTest {
    private static final String BASE = "http://127.0.0.1:8083/internal/v1/paypal/orders";
    private static final String KEY = "test-only-provider-key-not-a-real-credential";
    private static final UUID REQUEST = UUID.fromString("11111111-1111-4111-8111-111111111111");
    private static final String JSON = """
            {"orderId":"ORDER123","orderStatus":"APPROVED","approvalUrl":null,"captures":[]}
            """;
    private MockRestServiceServer server;
    private RestClient client;
    private HttpProviderGateway gateway;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder().baseUrl("http://127.0.0.1:8083");
        server = MockRestServiceServer.bindTo(builder).build();
        client = builder.build();
        gateway = new HttpProviderGateway(client, KEY);
    }

    @Test
    void forwardsCreateRequestWithPersistentKeyAndInternalAuthentication() {
        server.expect(requestTo(BASE)).andExpect(method(HttpMethod.POST))
                .andExpect(header("X-Internal-Api-Key", KEY))
                .andExpect(header("Idempotency-Key", REQUEST.toString()))
                .andExpect(content().json("""
                        {"amount":12.50,"currency":"USD","returnUrl":"http://127.0.0.1:8082/checkout/return",
                         "cancelUrl":"http://127.0.0.1:8082/checkout/cancel"}
                        """))
                .andRespond(withSuccess(JSON, MediaType.APPLICATION_JSON));

        var result = gateway.create(new BigDecimal("12.50"), "USD",
                URI.create("http://127.0.0.1:8082/checkout/return"),
                URI.create("http://127.0.0.1:8082/checkout/cancel"), REQUEST);
        assertEquals("ORDER123", result.orderId());
        server.verify();
    }

    @Test
    void retrievesOrderUsingReadOnlyRequest() {
        server.expect(requestTo(BASE + "/ORDER123")).andExpect(method(HttpMethod.GET))
                .andExpect(header("X-Internal-Api-Key", KEY))
                .andRespond(withSuccess(JSON, MediaType.APPLICATION_JSON));
        assertEquals("APPROVED", gateway.retrieve("ORDER123").orderStatus());
        server.verify();
    }

    @Test
    void forwardsCaptureKeyAndParsesIndividualCapture() {
        server.expect(requestTo(BASE + "/ORDER123/capture")).andExpect(method(HttpMethod.POST))
                .andExpect(header("Idempotency-Key", REQUEST.toString()))
                .andRespond(withSuccess("""
                        {"orderId":"ORDER123","orderStatus":"COMPLETED","approvalUrl":null,
                         "captures":[{"captureId":"CAP123","status":"PENDING","currency":"USD",
                         "amount":12.50,"finalCapture":true}]}
                        """, MediaType.APPLICATION_JSON));
        var result = gateway.capture("ORDER123", REQUEST);
        assertEquals("PENDING", result.captures().get(0).status());
        assertEquals(0, new BigDecimal("12.50").compareTo(result.captures().get(0).amount()));
        server.verify();
    }

    @Test
    void reportsMissingKeyBeforeNetworkCall() {
        var unconfigured = new HttpProviderGateway(client, "");
        var error = assertThrows(ProviderGatewayException.class, () -> unconfigured.retrieve("ORDER123"));
        assertEquals(ProviderGatewayException.Kind.NOT_SENT, error.kind());
        server.verify();
    }

    @Test
    void upstreamErrorIsUncertainAndResponseBodyIsNotLeaked() {
        server.expect(requestTo(BASE + "/ORDER123/capture"))
                .andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE).body("private diagnostic"));
        var error = assertThrows(ProviderGatewayException.class, () -> gateway.capture("ORDER123", REQUEST));
        assertEquals(ProviderGatewayException.Kind.UNCERTAIN, error.kind());
        assertEquals(Integer.valueOf(503), error.httpStatus());
        assertFalse(error.getMessage().contains("private diagnostic"));
        server.verify();
    }
}
