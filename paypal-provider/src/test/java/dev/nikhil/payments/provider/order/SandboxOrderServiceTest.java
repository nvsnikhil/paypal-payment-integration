package dev.nikhil.payments.provider.order;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import java.math.BigDecimal;
import java.net.URI;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

class SandboxOrderServiceTest {
    private static final String ORDERS = SandboxOrderService.BASE_URL + "/v2/checkout/orders";
    private static final String ID = "ORDER123";
    private static final UUID CREATE_KEY = UUID.fromString("11111111-1111-4111-8111-111111111111");
    private static final UUID CAPTURE_KEY = UUID.fromString("22222222-2222-4222-8222-222222222222");
    private static final URI RETURN = URI.create("https://example.test/return");
    private static final URI CANCEL = URI.create("https://example.test/cancel");
    private static final String APPROVAL = "https://www.sandbox.paypal.com/checkoutnow?token=ORDER123";

    private MockRestServiceServer server;
    private SandboxOrderService service;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder().baseUrl(SandboxOrderService.BASE_URL);
        server = MockRestServiceServer.bindTo(builder).build();
        service = new SandboxOrderService(builder.build(), () -> "mock-oauth-token");
    }

    @Test
    void createsOrderWithStableRequestIdAndApprovalUrl() {
        server.expect(requestTo(ORDERS))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer mock-oauth-token"))
                .andExpect(header("PayPal-Request-Id", CREATE_KEY.toString()))
                .andExpect(header("Prefer", "return=representation"))
                .andExpect(content().json("""
                        {"intent":"CAPTURE",
                         "purchase_units":[{"reference_id":"11111111-1111-4111-8111-111111111111",
                                            "amount":{"currency_code":"USD","value":"12.50"}}],
                         "payment_source":{"paypal":{"experience_context":{
                              "shipping_preference":"NO_SHIPPING","user_action":"PAY_NOW",
                              "return_url":"https://example.test/return",
                              "cancel_url":"https://example.test/cancel"}}}}
                        """))
                .andRespond(withSuccess("""
                        {"id":"ORDER123","status":"PAYER_ACTION_REQUIRED",
                         "links":[{"rel":"payer-action",
                         "href":"https://www.sandbox.paypal.com/checkoutnow?token=ORDER123"}]}
                        """, MediaType.APPLICATION_JSON));

        OrderSnapshot result = service.createOrder(new BigDecimal("12.5"), "USD", RETURN, CANCEL, CREATE_KEY);
        assertEquals(ID, result.orderId());
        assertEquals("PAYER_ACTION_REQUIRED", result.orderStatus());
        assertEquals(APPROVAL, result.approvalUrl());
        assertEquals(0, result.captures().size());
        server.verify();
    }

    @Test
    void capturesOrderWithSeparateKeyAndReadsCaptureDetails() {
        server.expect(requestTo(ORDERS + "/" + ID + "/capture"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header("PayPal-Request-Id", CAPTURE_KEY.toString()))
                .andExpect(content().json("{}"))
                .andRespond(withSuccess(orderWithCapture("COMPLETED"), MediaType.APPLICATION_JSON));

        OrderSnapshot result = service.captureOrder(ID, CAPTURE_KEY);
        assertEquals("COMPLETED", result.orderStatus());
        CaptureSnapshot capture = result.captures().get(0);
        assertEquals("CAPTURE123", capture.captureId());
        assertEquals("COMPLETED", capture.status());
        assertEquals(new BigDecimal("12.50"), capture.amount());
        assertEquals("USD", capture.currency());
        assertEquals(Boolean.TRUE, capture.finalCapture());
        server.verify();
    }

    @Test
    void preservesPendingCaptureEvenWhenOrderStatusIsCompleted() {
        server.expect(requestTo(ORDERS + "/" + ID))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(orderWithCapture("PENDING"), MediaType.APPLICATION_JSON));

        OrderSnapshot result = service.getOrder(ID);
        assertEquals("COMPLETED", result.orderStatus());
        assertEquals("PENDING", result.captures().get(0).status());
        server.verify();
    }

    @Test
    void rejectsCompletedOrderWithoutCaptureDetails() {
        server.expect(requestTo(ORDERS + "/" + ID + "/capture"))
                .andRespond(withSuccess("""
                        {"id":"ORDER123","status":"COMPLETED"}
                        """, MediaType.APPLICATION_JSON));

        var error = assertThrows(PaypalOrderException.class, () -> service.captureOrder(ID, CAPTURE_KEY));
        assertEquals(PaypalOrderException.Kind.INVALID_RESPONSE, error.kind());
        server.verify();
    }

    @Test
    void treatsUpstreamServerFailureAsUncertainNotDeclined() {
        server.expect(requestTo(ORDERS + "/" + ID + "/capture"))
                .andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE)
                        .body("private-provider-diagnostic").contentType(MediaType.TEXT_PLAIN));

        var error = assertThrows(PaypalOrderException.class, () -> service.captureOrder(ID, CAPTURE_KEY));
        assertEquals(PaypalOrderException.Kind.OUTCOME_UNCERTAIN, error.kind());
        assertEquals(Integer.valueOf(503), error.upstreamStatus());
        assertFalse(error.getMessage().contains("private-provider-diagnostic"));
        server.verify();
    }

    @Test
    void preservesHttpErrorWithoutClaimingFinalPaymentFailure() {
        server.expect(requestTo(ORDERS + "/" + ID + "/capture"))
                .andRespond(withStatus(org.springframework.http.HttpStatusCode.valueOf(422)));

        var error = assertThrows(PaypalOrderException.class, () -> service.captureOrder(ID, CAPTURE_KEY));
        assertEquals(PaypalOrderException.Kind.UPSTREAM_HTTP_ERROR, error.kind());
        assertEquals(Integer.valueOf(422), error.upstreamStatus());
        server.verify();
    }

    @Test
    void refusesInvalidInputsWithoutNetworkCalls() {
        assertThrows(IllegalArgumentException.class,
                () -> service.createOrder(new BigDecimal("1.234"), "USD", RETURN, CANCEL, CREATE_KEY));
        assertThrows(IllegalArgumentException.class,
                () -> service.createOrder(BigDecimal.ONE, "JPY", RETURN, CANCEL, CREATE_KEY));
        assertThrows(IllegalArgumentException.class,
                () -> service.createOrder(BigDecimal.ONE, "USD", URI.create("ftp://example.test"), CANCEL, CREATE_KEY));
        assertThrows(IllegalArgumentException.class, () -> service.captureOrder("../invalid", CAPTURE_KEY));
        assertThrows(IllegalArgumentException.class, () -> service.captureOrder(ID, null));
        server.verify();
    }

    @Test
    void rejectsApprovalLinksOutsideSandboxPayPal() {
        server.expect(requestTo(ORDERS))
                .andRespond(withSuccess("""
                        {"id":"ORDER123","status":"PAYER_ACTION_REQUIRED",
                         "links":[{"rel":"payer-action","href":"https://example.test/checkout"}]}
                        """, MediaType.APPLICATION_JSON));
        var error = assertThrows(PaypalOrderException.class,
                () -> service.createOrder(BigDecimal.ONE, "USD", RETURN, CANCEL, CREATE_KEY));
        assertEquals(PaypalOrderException.Kind.INVALID_RESPONSE, error.kind());
        server.verify();
    }

    @Test
    void rejectsOrderIdMismatchDuringReconciliation() {
        server.expect(requestTo(ORDERS + "/" + ID))
                .andRespond(withSuccess("""
                        {"id":"OTHERORDER","status":"APPROVED"}
                        """, MediaType.APPLICATION_JSON));
        var error = assertThrows(PaypalOrderException.class, () -> service.getOrder(ID));
        assertEquals(PaypalOrderException.Kind.INVALID_RESPONSE, error.kind());
        assertNull(error.upstreamStatus());
        server.verify();
    }

    private static String orderWithCapture(String status) {
        return """
                {"id":"ORDER123","status":"COMPLETED",
                 "purchase_units":[{"payments":{"captures":[{
                    "id":"CAPTURE123","status":"%s",
                    "amount":{"currency_code":"USD","value":"12.50"},
                    "final_capture":true}]}}]}
                """.formatted(status);
    }
}
