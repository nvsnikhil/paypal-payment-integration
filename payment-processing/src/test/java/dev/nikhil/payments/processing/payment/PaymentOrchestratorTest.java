package dev.nikhil.payments.processing.payment;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.util.List;

import dev.nikhil.payments.processing.provider.ProviderGateway;
import dev.nikhil.payments.processing.provider.ProviderGatewayException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:phase3b;MODE=MySQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.username=sa",
        "spring.datasource.password="
})
class PaymentOrchestratorTest {
    private static final String ORDER = "ORDER123";
    private static final String CAPTURE = "CAP123";
    private static final String URL = "https://www.sandbox.paypal.com/checkoutnow?token=ORDER123";
    private static final BigDecimal AMOUNT = new BigDecimal("12.50");

    @Autowired PaymentService payments;
    @Autowired PaymentStore store;
    @Autowired JdbcTemplate jdbc;

    private ProviderGateway provider;
    private PaymentOrchestrator orchestrator;
    private Payment initial;

    @BeforeEach
    void setUp() {
        jdbc.update("DELETE FROM payments");
        provider = mock(ProviderGateway.class);
        orchestrator = new PaymentOrchestrator(payments, store, provider, Clock.systemUTC());
        initial = payments.create("MERCHANT-TEST", AMOUNT, "USD").payment();
    }

    private ProviderGateway.Order waiting() {
        return new ProviderGateway.Order(ORDER, "PAYER_ACTION_REQUIRED", URL, List.of());
    }

    private ProviderGateway.Order approved() {
        return new ProviderGateway.Order(ORDER, "APPROVED", null, List.of());
    }

    private ProviderGateway.Order captured(String status, BigDecimal amount) {
        return new ProviderGateway.Order(ORDER, "COMPLETED", null,
                List.of(new ProviderGateway.Capture(CAPTURE, status, "USD", amount, true)));
    }

    private void prepareCheckout() {
        when(provider.create(eq(AMOUNT), eq("USD"), any(), any(), eq(initial.createRequestId())))
                .thenReturn(waiting());
        assertEquals(PaymentStatus.AWAITING_APPROVAL, orchestrator.checkout(initial.id()).status());
    }

    @Test
    void checkoutCreatesOnceAndPersistsApprovalLink() {
        prepareCheckout();
        Payment again = orchestrator.checkout(initial.id());
        assertEquals(ORDER, again.paypalOrderId());
        assertEquals(URL, again.approvalUrl());
        verify(provider, times(1)).create(eq(AMOUNT), eq("USD"), any(), any(), eq(initial.createRequestId()));
    }

    @Test
    void createTimeoutRetainsAndReusesSameRequestId() {
        when(provider.create(eq(AMOUNT), eq("USD"), any(), any(), eq(initial.createRequestId())))
                .thenThrow(ProviderGatewayException.uncertain()).thenReturn(waiting());
        Payment unknown = orchestrator.checkout(initial.id());
        assertEquals(PaymentStatus.ORDER_CREATE_UNKNOWN, unknown.status());
        Payment recovered = orchestrator.checkout(initial.id());
        assertEquals(PaymentStatus.AWAITING_APPROVAL, recovered.status());
        assertEquals(unknown.createFirstAttemptAt(), recovered.createFirstAttemptAt());
        verify(provider, times(2)).create(eq(AMOUNT), eq("USD"), any(), any(), eq(initial.createRequestId()));
    }

    @Test
    void missingLocalKeyRetainsCreatedStateWhenNoWriteWasSent() {
        when(provider.create(any(), any(), any(), any(), any())).thenThrow(
                new ProviderGatewayException(ProviderGatewayException.Kind.NOT_SENT, null, "not configured"));
        Payment result = orchestrator.checkout(initial.id());
        assertEquals(PaymentStatus.CREATED, result.status());
        assertEquals("PROVIDER_NOT_CONFIGURED", result.lastErrorCode());
    }

    @Test
    void unapprovedOrderCannotBeCaptured() {
        prepareCheckout();
        when(provider.retrieve(ORDER)).thenReturn(waiting());
        assertEquals(PaymentStatus.AWAITING_APPROVAL, orchestrator.capture(initial.id()).status());
        verify(provider, never()).capture(any(), any());
    }

    @Test
    void capturesApprovedOrderOnceAndConfirmsExactAmount() {
        prepareCheckout();
        when(provider.retrieve(ORDER)).thenReturn(approved());
        when(provider.capture(ORDER, initial.captureRequestId())).thenReturn(captured("COMPLETED", AMOUNT));
        Payment result = orchestrator.capture(initial.id());
        assertEquals(PaymentStatus.SUCCEEDED, result.status());
        assertEquals(CAPTURE, result.captureId());
        assertEquals(result, orchestrator.capture(initial.id()));
        verify(provider, times(1)).capture(ORDER, initial.captureRequestId());
    }

    @Test
    void pendingCaptureIsReconciledWithoutSecondCapture() {
        prepareCheckout();
        when(provider.retrieve(ORDER)).thenReturn(approved(), captured("PENDING", AMOUNT),
                captured("COMPLETED", AMOUNT));
        when(provider.capture(ORDER, initial.captureRequestId())).thenReturn(captured("PENDING", AMOUNT));
        assertEquals(PaymentStatus.CAPTURE_PENDING, orchestrator.capture(initial.id()).status());
        assertEquals(PaymentStatus.CAPTURE_PENDING, orchestrator.capture(initial.id()).status());
        assertEquals(PaymentStatus.SUCCEEDED, orchestrator.reconcile(initial.id()).status());
        verify(provider, times(1)).capture(ORDER, initial.captureRequestId());
    }

    @Test
    void mismatchedCaptureAmountCannotMarkPaymentSuccessful() {
        prepareCheckout();
        when(provider.retrieve(ORDER)).thenReturn(approved());
        when(provider.capture(ORDER, initial.captureRequestId()))
                .thenReturn(captured("COMPLETED", new BigDecimal("2.00")));
        Payment result = orchestrator.capture(initial.id());
        assertEquals(PaymentStatus.CAPTURE_UNKNOWN, result.status());
        assertEquals("CAPTURE_DETAILS_MISMATCH", result.lastErrorCode());
    }

    @Test
    void timedOutCaptureCanRetryOnlyUsingOriginalCaptureKey() {
        prepareCheckout();
        when(provider.retrieve(ORDER)).thenReturn(approved());
        when(provider.capture(ORDER, initial.captureRequestId()))
                .thenThrow(ProviderGatewayException.uncertain()).thenReturn(captured("COMPLETED", AMOUNT));
        Payment unknown = orchestrator.capture(initial.id());
        assertEquals(PaymentStatus.CAPTURE_UNKNOWN, unknown.status());
        Payment verified = orchestrator.capture(initial.id());
        assertEquals(PaymentStatus.SUCCEEDED, verified.status());
        assertEquals(unknown.captureFirstAttemptAt(), verified.captureFirstAttemptAt());
        verify(provider, times(2)).capture(ORDER, initial.captureRequestId());
    }

    @Test
    void existingSuccessfulRemoteCaptureIsReconciledWithoutNewWrite() {
        prepareCheckout();
        when(provider.retrieve(ORDER)).thenReturn(captured("COMPLETED", AMOUNT));
        assertEquals(PaymentStatus.SUCCEEDED, orchestrator.capture(initial.id()).status());
        verify(provider, never()).capture(any(), any());
    }

    @Test
    void refusesToReplayCreateAfterConservativeRetryWindow() {
        when(provider.create(any(), any(), any(), any(), any())).thenThrow(ProviderGatewayException.uncertain());
        assertEquals(PaymentStatus.ORDER_CREATE_UNKNOWN, orchestrator.checkout(initial.id()).status());

        var future = new PaymentOrchestrator(payments, store, provider,
                Clock.offset(Clock.systemUTC(), Duration.ofHours(6)));
        var error = assertThrows(PaymentException.class, () -> future.checkout(initial.id()));
        assertEquals(PaymentException.Code.RECOVERY_REQUIRED, error.code());
        verify(provider, times(1)).create(any(), any(), any(), any(), any());
    }
}
