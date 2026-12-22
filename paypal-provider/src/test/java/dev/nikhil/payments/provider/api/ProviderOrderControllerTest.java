package dev.nikhil.payments.provider.api;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import dev.nikhil.payments.provider.oauth.PaypalOAuthException;
import dev.nikhil.payments.provider.order.CaptureSnapshot;
import dev.nikhil.payments.provider.order.OrderSnapshot;
import dev.nikhil.payments.provider.order.PaypalOrderException;
import dev.nikhil.payments.provider.order.SandboxOrderService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

class ProviderOrderControllerTest {
    private static final String BASE = "/internal/v1/paypal/orders";
    private static final String AUTH_KEY = "test-only-internal-key-not-a-real-secret-12345";
    private static final UUID REQUEST_ID = UUID.fromString("33333333-3333-4333-8333-333333333333");
    private static final String ORDER_ID = "ORDER123";
    private static final String BODY = """
            {"amount":12.50,"currency":"USD",
             "returnUrl":"https://example.test/return",
             "cancelUrl":"https://example.test/cancel"}
            """;

    private SandboxOrderService service;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        service = mock(SandboxOrderService.class);
        mvc = mvcWithKey(AUTH_KEY);
    }

    private MockMvc mvcWithKey(String key) {
        return MockMvcBuilders.standaloneSetup(new ProviderOrderController(service), new HealthStub())
                .setControllerAdvice(new ProviderExceptionAdvice())
                .addFilters(new InternalApiKeyFilter(key))
                .build();
    }

    @Test
    void rejectsMissingAuthenticationBeforeCallingProvider() throws Exception {
        mvc.perform(post(BASE).header("Idempotency-Key", REQUEST_ID.toString())
                        .contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED_INTERNAL_CALL"))
                .andExpect(header().string("Cache-Control", "no-store"));
        verifyNoInteractions(service);
    }

    @Test
    void rejectsWrongAuthentication() throws Exception {
        mvc.perform(get(BASE + "/" + ORDER_ID).header(InternalApiKeyFilter.HEADER, "wrong-key"))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(service);
    }

    @Test
    void failsClosedWhenKeyIsNotConfigured() throws Exception {
        mvcWithKey("").perform(get(BASE + "/" + ORDER_ID)
                        .header(InternalApiKeyFilter.HEADER, AUTH_KEY))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("INTERNAL_AUTH_UNAVAILABLE"));
        verifyNoInteractions(service);
    }

    @Test
    void rejectsDuplicateAuthenticationHeaders() throws Exception {
        mvc.perform(get(BASE + "/" + ORDER_ID)
                        .header(InternalApiKeyFilter.HEADER, AUTH_KEY, "another-key"))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(service);
    }

    @Test
    void authenticatedCreateReturnsOnlyProviderSnapshot() throws Exception {
        String approval = "https://www.sandbox.paypal.com/checkoutnow?token=ORDER123";
        when(service.createOrder(any(BigDecimal.class), eq("USD"),
                eq(URI.create("https://example.test/return")),
                eq(URI.create("https://example.test/cancel")), eq(REQUEST_ID)))
                .thenReturn(new OrderSnapshot(ORDER_ID, "PAYER_ACTION_REQUIRED", approval, List.of()));

        mvc.perform(post(BASE).header(InternalApiKeyFilter.HEADER, AUTH_KEY)
                        .header("Idempotency-Key", REQUEST_ID.toString())
                        .contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.orderId").value(ORDER_ID))
                .andExpect(jsonPath("$.orderStatus").value("PAYER_ACTION_REQUIRED"))
                .andExpect(jsonPath("$.approvalUrl").value(approval))
                .andExpect(jsonPath("$.captures").isArray())
                .andExpect(jsonPath("$.accessToken").doesNotExist());
    }

    @Test
    void authenticatedCapturePreservesCaptureInformation() throws Exception {
        when(service.captureOrder(ORDER_ID, REQUEST_ID)).thenReturn(new OrderSnapshot(
                ORDER_ID, "COMPLETED", null, List.of(new CaptureSnapshot(
                "CAPTURE123", "PENDING", "USD", new BigDecimal("12.50"), true))));

        mvc.perform(post(BASE + "/" + ORDER_ID + "/capture")
                        .header(InternalApiKeyFilter.HEADER, AUTH_KEY)
                        .header("Idempotency-Key", REQUEST_ID.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.orderStatus").value("COMPLETED"))
                .andExpect(jsonPath("$.captures[0].status").value("PENDING"))
                .andExpect(jsonPath("$.captures[0].currency").value("USD"));
        verify(service).captureOrder(ORDER_ID, REQUEST_ID);
    }

    @Test
    void authenticatedRetrieveReturnsOrderStatus() throws Exception {
        when(service.getOrder(ORDER_ID))
                .thenReturn(new OrderSnapshot(ORDER_ID, "APPROVED", null, List.of()));

        mvc.perform(get(BASE + "/" + ORDER_ID).header(InternalApiKeyFilter.HEADER, AUTH_KEY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.orderId").value(ORDER_ID))
                .andExpect(jsonPath("$.orderStatus").value("APPROVED"));
    }

    @Test
    void invalidAmountIsRejectedBeforeCallingProvider() throws Exception {
        mvc.perform(post(BASE).header(InternalApiKeyFilter.HEADER, AUTH_KEY)
                        .header("Idempotency-Key", REQUEST_ID.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(BODY.replace("12.50", "-1.00")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        verifyNoInteractions(service);
    }

    @Test
    void missingRequestIdIsRejected() throws Exception {
        mvc.perform(post(BASE + "/" + ORDER_ID + "/capture")
                        .header(InternalApiKeyFilter.HEADER, AUTH_KEY))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        verifyNoInteractions(service);
    }

    @Test
    void malformedRequestIdIsRejected() throws Exception {
        mvc.perform(post(BASE + "/" + ORDER_ID + "/capture")
                        .header(InternalApiKeyFilter.HEADER, AUTH_KEY)
                        .header("Idempotency-Key", "not-a-uuid"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        verifyNoInteractions(service);
    }

    @Test
    void uncertainOutcomeIsNotPresentedAsFinalPaymentFailure() throws Exception {
        when(service.captureOrder(ORDER_ID, REQUEST_ID)).thenThrow(new PaypalOrderException(
                PaypalOrderException.Kind.OUTCOME_UNCERTAIN, 503, "private upstream details"));

        mvc.perform(post(BASE + "/" + ORDER_ID + "/capture")
                        .header(InternalApiKeyFilter.HEADER, AUTH_KEY)
                        .header("Idempotency-Key", REQUEST_ID.toString()))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("PAYPAL_OUTCOME_UNCERTAIN"))
                .andExpect(jsonPath("$.upstreamStatus").value(503))
                .andExpect(jsonPath("$.reconciliationRequired").value(true))
                .andExpect(jsonPath("$.message").value("PayPal order result requires verification."));
    }

    @Test
    void authenticationFailureDoesNotLeakCredentialsOrTokens() throws Exception {
        when(service.getOrder(ORDER_ID)).thenThrow(new PaypalOAuthException("private-auth-diagnostic"));
        mvc.perform(get(BASE + "/" + ORDER_ID).header(InternalApiKeyFilter.HEADER, AUTH_KEY))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("PAYPAL_AUTH_UNAVAILABLE"))
                .andExpect(jsonPath("$.message").value("PayPal authentication is unavailable."))
                .andExpect(jsonPath("$.reconciliationRequired").value(false));
    }

    @Test
    void healthProbeRemainsAccessibleWithoutKey() throws Exception {
        mvc.perform(get("/actuator/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"));
        verifyNoInteractions(service);
    }

    @RestController
    static class HealthStub {
        @GetMapping("/actuator/health")
        Map<String, String> health() {
            return Map.of("status", "UP");
        }
    }
}
