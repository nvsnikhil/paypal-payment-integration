package dev.nikhil.payments.processing.api;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import com.jayway.jsonpath.JsonPath;
import dev.nikhil.payments.processing.payment.PaymentService;
import dev.nikhil.payments.processing.payment.PaymentOrchestrator;
import dev.nikhil.payments.processing.provider.ProviderGateway;
import dev.nikhil.payments.processing.provider.ProviderGatewayException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:phase3c;MODE=MySQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "merchant.api-key=merchant-test-key-0123456789-abcdefgh"
})
class PaymentApiTest {
    private static final String ROOT = "/api/v1/payments";
    private static final String HEADER = "X-Merchant-Api-Key";
    private static final String KEY = "merchant-test-key-0123456789-abcdefgh";
    private static final String ORDER = "ORDER123";
    private static final String URL = "https://www.sandbox.paypal.com/checkoutnow?token=ORDER123";
    private static final BigDecimal AMOUNT = new BigDecimal("12.50");
    private static final String BODY = """
            {"merchantReference":"ORDER-001","amount":12.50,"currency":"USD"}
            """;

    @Autowired WebApplicationContext context;
    @Autowired JdbcTemplate jdbc;
    @Autowired PaymentService payments;
    @Autowired PaymentOrchestrator orchestrator;
    @MockitoBean ProviderGateway provider;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        jdbc.update("DELETE FROM payments");
        reset(provider);
        mvc = MockMvcBuilders.webAppContextSetup(context).build();
    }

    private String create() throws Exception {
        String body = mvc.perform(post(ROOT).header(HEADER, KEY)
                        .contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return JsonPath.read(body, "$.paymentId");
    }

    private String checkout() throws Exception {
        String id = create();
        when(provider.create(eq(AMOUNT), eq("USD"), any(), any(), any()))
                .thenReturn(new ProviderGateway.Order(ORDER, "PAYER_ACTION_REQUIRED", URL, List.of()));
        mvc.perform(post(ROOT + "/" + id + "/checkout").header(HEADER, KEY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("AWAITING_APPROVAL"))
                .andExpect(jsonPath("$.approvalUrl").value(URL));
        return id;
    }

    @Test
    void allMerchantOperationsRequireAuthentication() throws Exception {
        String path = ROOT + "/" + UUID.randomUUID();
        mvc.perform(post(ROOT).contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
        mvc.perform(get(path)).andExpect(status().isUnauthorized());
        for (String action : List.of("/checkout", "/capture", "/reconcile")) {
            mvc.perform(post(path + action)).andExpect(status().isUnauthorized());
        }
        verifyNoInteractions(provider);
    }

    @Test
    void wrongOrAmbiguousKeysAreRejected() throws Exception {
        mvc.perform(post(ROOT).header(HEADER, "wrong-key-0123456789-abcdefghhhhhhh")
                        .contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isUnauthorized());
        mvc.perform(post(ROOT).header(HEADER, KEY, KEY)
                        .contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void unconfiguredMerchantKeyFailsClosed() throws Exception {
        MockMvc disabled = MockMvcBuilders.standaloneSetup(new PaymentController(payments, orchestrator))
                .addInterceptors(new MerchantApiInterceptor("")).build();
        disabled.perform(get(ROOT + "/" + UUID.randomUUID()).header(HEADER, KEY))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("MERCHANT_API_UNCONFIGURED"));
        verifyNoInteractions(provider);
    }

    @Test
    void localCreateReturnsLocationAndHidesInternalFields() throws Exception {
        mvc.perform(post(ROOT).header(HEADER, KEY).contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isCreated())
                .andExpect(header().string("Location", containsString(ROOT + "/")))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.paymentId").isString())
                .andExpect(jsonPath("$.merchantReference").value("ORDER-001"))
                .andExpect(jsonPath("$.status").value("CREATED"))
                .andExpect(jsonPath("$.amount").value(12.5))
                .andExpect(jsonPath("$.createRequestId").doesNotExist())
                .andExpect(jsonPath("$.captureRequestId").doesNotExist());
        verifyNoInteractions(provider);
    }

    @Test
    void idempotentCreateReturnsOriginalPayment() throws Exception {
        String id = create();
        mvc.perform(post(ROOT).header(HEADER, KEY).contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.paymentId").value(id));
        verifyNoInteractions(provider);
    }

    @Test
    void changedAmountForExistingReferenceIsConflict() throws Exception {
        create();
        mvc.perform(post(ROOT).header(HEADER, KEY).contentType(MediaType.APPLICATION_JSON)
                        .content(BODY.replace("12.50", "15.00")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("REFERENCE_CONFLICT"));
    }

    @Test
    void invalidInputReturnsSafeClientError() throws Exception {
        mvc.perform(post(ROOT).header(HEADER, KEY).contentType(MediaType.APPLICATION_JSON)
                        .content(BODY.replace("12.50", "-1.00")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        mvc.perform(post(ROOT).header(HEADER, KEY).contentType(MediaType.APPLICATION_JSON)
                        .content("{not-json"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        verifyNoInteractions(provider);
    }

    @Test
    void authenticatedGetReturnsPaymentWithoutCallingProvider() throws Exception {
        String id = create();
        mvc.perform(get(ROOT + "/" + id).header(HEADER, KEY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.paymentId").value(id))
                .andExpect(jsonPath("$.status").value("CREATED"));
        verifyNoInteractions(provider);
    }

    @Test
    void malformedAndUnknownPaymentIdsHaveDifferentErrors() throws Exception {
        mvc.perform(get(ROOT + "/bad-uuid").header(HEADER, KEY))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        mvc.perform(get(ROOT + "/" + UUID.randomUUID()).header(HEADER, KEY))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));
    }

    @Test
    void checkoutReturnsApprovalUrlAndIsIdempotent() throws Exception {
        String id = checkout();
        mvc.perform(post(ROOT + "/" + id + "/checkout").header(HEADER, KEY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.paypalOrderId").value(ORDER))
                .andExpect(jsonPath("$.approvalUrl").value(URL));
        verify(provider, times(1)).create(eq(AMOUNT), eq("USD"), any(), any(), any());
    }

    @Test
    void captureWithoutCheckoutReturnsConflict() throws Exception {
        String id = create();
        mvc.perform(post(ROOT + "/" + id + "/capture").header(HEADER, KEY))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("INVALID_TRANSITION"));
        verifyNoInteractions(provider);
    }

    @Test
    void completedCaptureReturnsSuccessAndHidesOldApprovalUrl() throws Exception {
        String id = checkout();
        when(provider.retrieve(ORDER)).thenReturn(new ProviderGateway.Order(ORDER, "APPROVED", null, List.of()));
        when(provider.capture(eq(ORDER), any())).thenReturn(new ProviderGateway.Order(ORDER, "COMPLETED", null,
                List.of(new ProviderGateway.Capture("CAP123", "COMPLETED", "USD", AMOUNT, true))));
        mvc.perform(post(ROOT + "/" + id + "/capture").header(HEADER, KEY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUCCEEDED"))
                .andExpect(jsonPath("$.captureId").value("CAP123"))
                .andExpect(jsonPath("$.approvalUrl").doesNotExist());
        mvc.perform(post(ROOT + "/" + id + "/capture").header(HEADER, KEY))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("SUCCEEDED"));
        verify(provider, times(1)).capture(eq(ORDER), any());
    }

    @Test
    void uncertainCaptureReturnsAcceptedAndCanBeReconciledWithoutRecapture() throws Exception {
        String id = checkout();
        when(provider.retrieve(ORDER)).thenReturn(new ProviderGateway.Order(ORDER, "APPROVED", null, List.of()));
        when(provider.capture(eq(ORDER), any())).thenThrow(ProviderGatewayException.uncertain());
        mvc.perform(post(ROOT + "/" + id + "/capture").header(HEADER, KEY))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.status").value("CAPTURE_UNKNOWN"));
        when(provider.retrieve(ORDER)).thenReturn(new ProviderGateway.Order(ORDER, "COMPLETED", null,
                List.of(new ProviderGateway.Capture("CAP123", "COMPLETED", "USD", AMOUNT, true))));
        mvc.perform(post(ROOT + "/" + id + "/reconcile").header(HEADER, KEY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUCCEEDED"));
        verify(provider, times(1)).capture(eq(ORDER), any());
    }

    @Test
    void missingProviderConfigurationReturnsUnavailableWithPaymentSnapshot() throws Exception {
        String id = create();
        when(provider.create(any(), any(), any(), any(), any())).thenThrow(
                new ProviderGatewayException(ProviderGatewayException.Kind.NOT_SENT, null, "internal secret detail"));
        mvc.perform(post(ROOT + "/" + id + "/checkout").header(HEADER, KEY))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.status").value("CREATED"))
                .andExpect(jsonPath("$.lastErrorCode").value("PROVIDER_NOT_CONFIGURED"))
                .andExpect(content().string(not(containsString("internal secret detail"))));
    }

    @Test
    void upstreamReadFailureDoesNotLeakDetailsOrChangeState() throws Exception {
        String id = checkout();
        when(provider.retrieve(ORDER)).thenThrow(
                new ProviderGatewayException(ProviderGatewayException.Kind.UNCERTAIN, 502, "internal secret detail"));
        mvc.perform(post(ROOT + "/" + id + "/reconcile").header(HEADER, KEY))
                .andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.code").value("PROVIDER_UNAVAILABLE"))
                .andExpect(content().string(not(containsString("internal secret detail"))));
        mvc.perform(get(ROOT + "/" + id).header(HEADER, KEY))
                .andExpect(jsonPath("$.status").value("AWAITING_APPROVAL"));
    }

    @Test
    void publicCallbacksAreInformationalAndCannotMutatePayment() throws Exception {
        String id = checkout();
        clearInvocations(provider);
        mvc.perform(get("/checkout/return").param("token", ORDER).param("PayerID", "PAYER123"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(content().string(containsString("does not confirm payment")))
                .andExpect(content().string(not(containsString(ORDER))));
        mvc.perform(get("/checkout/cancel").param("token", ORDER))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("does not confirm cancellation")));
        mvc.perform(get(ROOT + "/" + id).header(HEADER, KEY))
                .andExpect(jsonPath("$.status").value("AWAITING_APPROVAL"));
        verifyNoInteractions(provider);
    }
}
