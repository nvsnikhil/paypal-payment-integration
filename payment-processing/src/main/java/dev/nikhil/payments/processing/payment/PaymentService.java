package dev.nikhil.payments.processing.payment;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

/** Local transaction creation and lookup. Provider calls belong in an orchestrator. */
@Service
public class PaymentService {
    private static final Set<String> CURRENCIES = Set.of("USD", "EUR", "GBP", "CAD", "AUD");
    private static final BigDecimal MAX_AMOUNT = new BigDecimal("99999999.99");
    private final PaymentStore store;

    public PaymentService(PaymentStore store) {
        this.store = store;
    }

    public record CreationResult(Payment payment, boolean created) {
    }

    /**
     * The normalized merchant reference is a local idempotency key.
     * Reusing it with identical money details returns the existing transaction;
     * reusing it for different money details is a conflict.
     */
    public CreationResult create(String merchantReference, BigDecimal amount, String currency) {
        String reference = normalizeReference(merchantReference);
        String normalizedCurrency = normalizeCurrency(currency);
        BigDecimal normalizedAmount = normalizeAmount(amount);
        Payment proposed = Payment.create(reference, normalizedAmount, normalizedCurrency, Instant.now());

        try {
            store.insert(proposed);
            return new CreationResult(proposed, true);
        } catch (DuplicateKeyException duplicate) {
            Payment existing = store.findByReference(reference).orElseThrow(() -> duplicate);
            if (existing.amount().compareTo(normalizedAmount) != 0
                    || !existing.currency().equals(normalizedCurrency)) {
                throw new PaymentException(PaymentException.Code.REFERENCE_CONFLICT,
                        "Merchant reference already exists with different payment details.");
            }
            return new CreationResult(existing, false);
        }
    }

    public Payment get(UUID id) {
        if (id == null) {
            throw invalid("Payment ID is required.");
        }
        return store.findById(id).orElseThrow(() -> new PaymentException(
                PaymentException.Code.NOT_FOUND, "Payment was not found."));
    }

    private static String normalizeReference(String reference) {
        if (reference == null) {
            throw invalid("Merchant reference is required.");
        }
        String normalized = reference.trim().toUpperCase(Locale.ROOT);
        if (!normalized.matches("[A-Z0-9][A-Z0-9_-]{0,79}")) {
            throw invalid("Merchant reference must contain 1 to 80 alphanumeric, hyphen or underscore characters.");
        }
        return normalized;
    }

    private static String normalizeCurrency(String currency) {
        if (currency == null) {
            throw invalid("Currency is required.");
        }
        String normalized = currency.trim().toUpperCase(Locale.ROOT);
        if (!CURRENCIES.contains(normalized)) {
            throw invalid("Unsupported currency.");
        }
        return normalized;
    }

    private static BigDecimal normalizeAmount(BigDecimal amount) {
        if (amount == null || amount.signum() <= 0 || amount.compareTo(MAX_AMOUNT) > 0) {
            throw invalid("Payment amount must be positive and within the supported range.");
        }
        try {
            return amount.setScale(2, RoundingMode.UNNECESSARY);
        } catch (ArithmeticException ex) {
            throw invalid("Payment amount must have a maximum of two decimal places.");
        }
    }

    private static PaymentException invalid(String message) {
        return new PaymentException(PaymentException.Code.INVALID_REQUEST, message);
    }
}
