package dev.nikhil.payments.processing.payment;

import static org.junit.jupiter.api.Assertions.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:phase3a;MODE=MySQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.username=sa",
        "spring.datasource.password="
})
class PaymentPersistenceTest {
    private static final String CHECKOUT = "https://www.sandbox.paypal.com/checkoutnow?token=ORDER123";

    @Autowired PaymentService service;
    @Autowired PaymentStore store;
    @Autowired JdbcTemplate jdbc;

    @BeforeEach
    void clearTransactions() {
        jdbc.update("DELETE FROM payments");
    }

    @Test
    void createsAndReloadsPaymentWithSeparateOperationKeys() {
        var result = service.create("merchant-01", new BigDecimal("12.5"), "usd");
        Payment payment = result.payment();
        assertTrue(result.created());
        assertEquals("MERCHANT-01", payment.merchantReference());
        assertEquals(new BigDecimal("12.50"), payment.amount());
        assertEquals("USD", payment.currency());
        assertEquals(PaymentStatus.CREATED, payment.status());
        assertNotEquals(payment.createRequestId(), payment.captureRequestId());
        assertEquals(payment, service.get(payment.id()));
    }

    @Test
    void duplicateReferenceReturnsSamePersistedPaymentAndRequestKeys() {
        var first = service.create("INVOICE-1", BigDecimal.TEN, "USD");
        var retry = service.create("invoice-1", new BigDecimal("10.00"), "USD");

        assertTrue(first.created());
        assertFalse(retry.created());
        assertEquals(first.payment(), retry.payment());
        assertEquals(1L, jdbc.queryForObject("SELECT COUNT(*) FROM payments", Long.class));
    }

    @Test
    void reusedReferenceWithDifferentAmountIsRejected() {
        service.create("INVOICE-2", BigDecimal.TEN, "USD");
        var error = assertThrows(PaymentException.class,
                () -> service.create("INVOICE-2", new BigDecimal("11.00"), "USD"));
        assertEquals(PaymentException.Code.REFERENCE_CONFLICT, error.code());
    }

    @Test
    void reusedReferenceWithDifferentCurrencyIsRejected() {
        service.create("INVOICE-3", BigDecimal.TEN, "USD");
        var error = assertThrows(PaymentException.class,
                () -> service.create("INVOICE-3", BigDecimal.TEN, "EUR"));
        assertEquals(PaymentException.Code.REFERENCE_CONFLICT, error.code());
    }

    @Test
    void validatesTransactionInputs() {
        assertThrows(PaymentException.class, () -> service.create("", BigDecimal.ONE, "USD"));
        assertThrows(PaymentException.class, () -> service.create("REF", BigDecimal.ZERO, "USD"));
        assertThrows(PaymentException.class, () -> service.create("REF", new BigDecimal("1.234"), "USD"));
        assertThrows(PaymentException.class, () -> service.create("REF", BigDecimal.ONE, "JPY"));
        assertEquals(0L, jdbc.queryForObject("SELECT COUNT(*) FROM payments", Long.class));
    }

    @Test
    void missingTransactionReturnsNotFound() {
        var error = assertThrows(PaymentException.class, () -> service.get(UUID.randomUUID()));
        assertEquals(PaymentException.Code.NOT_FOUND, error.code());
    }

    @Test
    void persistsTransitionsAndNeverReplacesAttemptIdentifiers() {
        Payment initial = service.create("RETRY-1", BigDecimal.TEN, "USD").payment();
        Payment creating = update(initial, PaymentStatus.ORDER_CREATING, null, null, null, null);
        Payment uncertain = update(creating, PaymentStatus.ORDER_CREATE_UNKNOWN, null, null, null, "TIMEOUT");
        Payment retry = update(uncertain, PaymentStatus.ORDER_CREATING, null, null, null, null);

        assertNotNull(retry.createFirstAttemptAt());
        assertEquals(creating.createFirstAttemptAt(), retry.createFirstAttemptAt());
        assertEquals(initial.createRequestId(), retry.createRequestId());
        assertEquals(initial.captureRequestId(), retry.captureRequestId());
        assertEquals(3L, retry.version());
        assertEquals(retry, service.get(retry.id()));
    }

    @Test
    void successfulLifecycleRetainsOrderAndCaptureIds() {
        Payment initial = service.create("LIFECYCLE-1", BigDecimal.TEN, "USD").payment();
        Payment creating = update(initial, PaymentStatus.ORDER_CREATING, null, null, null, null);
        Payment waiting = update(creating, PaymentStatus.AWAITING_APPROVAL, "ORDER123", CHECKOUT, null, null);
        Payment approved = update(waiting, PaymentStatus.APPROVED, null, null, null, null);
        Payment capturing = update(approved, PaymentStatus.CAPTURE_IN_PROGRESS, null, null, null, null);
        Payment pending = update(capturing, PaymentStatus.CAPTURE_PENDING, null, null, "CAPTURE123", null);
        Payment succeeded = update(pending, PaymentStatus.SUCCEEDED, null, null, "CAPTURE123", null);

        assertEquals("ORDER123", succeeded.paypalOrderId());
        assertEquals("CAPTURE123", succeeded.captureId());
        assertNotNull(succeeded.captureFirstAttemptAt());
        assertTrue(succeeded.status().terminal());
        assertEquals(succeeded, service.get(succeeded.id()));
        assertThrows(PaymentException.class, () -> succeeded.advance(
                PaymentStatus.FAILED, null, null, null, null, Instant.now()));
    }

    @Test
    void rejectsStaleConcurrentUpdate() {
        Payment initial = service.create("CONCURRENT-1", BigDecimal.TEN, "USD").payment();
        Payment current = update(initial, PaymentStatus.ORDER_CREATING, null, null, null, null);
        Payment staleProposal = initial.advance(PaymentStatus.CANCELLED, null, null, null, null, Instant.now());

        var error = assertThrows(PaymentException.class, () -> store.update(initial, staleProposal));
        assertEquals(PaymentException.Code.CONCURRENT_UPDATE, error.code());
        assertEquals(current, service.get(initial.id()));
    }

    @Test
    void doesNotAllowSkippingDirectlyToSuccessOrReplacingProviderOrder() {
        Payment initial = service.create("INVALID-STATE", BigDecimal.ONE, "USD").payment();
        assertThrows(PaymentException.class, () -> initial.advance(
                PaymentStatus.SUCCEEDED, "ORDER123", null, "CAPTURE123", null, Instant.now()));

        Payment creating = update(initial, PaymentStatus.ORDER_CREATING, null, null, null, null);
        Payment waiting = update(creating, PaymentStatus.AWAITING_APPROVAL, "ORDER123", CHECKOUT, null, null);
        assertThrows(PaymentException.class, () -> waiting.advance(
                PaymentStatus.APPROVED, "OTHERORDER", null, null, null, Instant.now()));
    }

    private Payment update(Payment before, PaymentStatus state, String orderId,
                           String approval, String captureId, String error) {
        return store.update(before, before.advance(state, orderId, approval, captureId, error, Instant.now()));
    }
}
