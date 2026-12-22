package dev.nikhil.payments.processing.payment;

import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import dev.nikhil.payments.processing.provider.ProviderGateway;
import dev.nikhil.payments.processing.provider.ProviderGatewayException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * Owns the local payment lifecycle. A database compare-and-set claims writes
 * before remote calls. No database transaction spans a network request.
 */
@Service
public class PaymentOrchestrator {
    private static final Logger LOGGER = LoggerFactory.getLogger(PaymentOrchestrator.class);
    // Fixed localhost callbacks keep the sandbox create payload stable on replay.
    // Neither callback is considered proof of approval or payment.
    private static final URI RETURN_URL = URI.create("http://127.0.0.1:8082/checkout/return");
    private static final URI CANCEL_URL = URI.create("http://127.0.0.1:8082/checkout/cancel");
    private static final Duration IN_FLIGHT_LEASE = Duration.ofMinutes(2);
    private static final Duration RETRY_WINDOW = Duration.ofHours(5);

    private final PaymentService payments;
    private final PaymentStore store;
    private final ProviderGateway provider;
    private final Clock clock;

    @Autowired
    public PaymentOrchestrator(PaymentService payments, PaymentStore store, ProviderGateway provider) {
        this(payments, store, provider, Clock.systemUTC());
    }

    PaymentOrchestrator(PaymentService payments, PaymentStore store, ProviderGateway provider, Clock clock) {
        this.payments = payments;
        this.store = store;
        this.provider = provider;
        this.clock = clock;
    }

    public Payment checkout(UUID id) {
        Payment current = recoverStale(payments.get(id));
        if (current.status() == PaymentStatus.ORDER_CREATE_UNKNOWN && current.paypalOrderId() != null) {
            return reconcile(id);
        }
        if (current.status() != PaymentStatus.CREATED
                && current.status() != PaymentStatus.ORDER_CREATE_UNKNOWN) {
            return current; // An existing checkout or an active operation is not duplicated.
        }

        requireRetryWindow(current.createFirstAttemptAt());
        boolean previouslyUncertain = current.status() == PaymentStatus.ORDER_CREATE_UNKNOWN;
        Payment claimed = move(current, PaymentStatus.ORDER_CREATING, null, null, null, null);

        ProviderGateway.Order remote;
        try {
            remote = provider.create(claimed.amount(), claimed.currency(), RETURN_URL, CANCEL_URL,
                    claimed.createRequestId());
        } catch (ProviderGatewayException error) {
            boolean notSent = error.kind() == ProviderGatewayException.Kind.NOT_SENT;
            return move(claimed, notSent && !previouslyUncertain
                            ? PaymentStatus.CREATED : PaymentStatus.ORDER_CREATE_UNKNOWN,
                    null, null, null, notSent ? "PROVIDER_NOT_CONFIGURED" : "CREATE_OUTCOME_UNCERTAIN");
        }
        if (!validOrder(claimed, remote)) {
            return move(claimed, PaymentStatus.ORDER_CREATE_UNKNOWN, null, null, null, "INVALID_ORDER_RESPONSE");
        }
        return observe(claimed, remote, false);
    }

    /**
     * Reads the current remote order before any capture. A pending capture is
     * never resubmitted. An uncertain capture may be retried only with the
     * previously persisted key and within the conservative retry window.
     */
    public Payment capture(UUID id) {
        Payment current = recoverStale(payments.get(id));
        if (current.status().terminal() || inFlight(current)) return current;
        if (current.paypalOrderId() == null) {
            throw new PaymentException(PaymentException.Code.INVALID_TRANSITION,
                    "Create a PayPal checkout before capturing.");
        }
        ProviderGateway.Order snapshot = provider.retrieve(current.paypalOrderId());
        if (!validOrder(current, snapshot)) throw ProviderGatewayException.uncertain();
        Payment observed = observe(current, snapshot, false);

        boolean approvedWithoutCapture = "APPROVED".equals(snapshot.orderStatus()) && snapshot.captures().isEmpty();
        boolean retry = observed.status() == PaymentStatus.CAPTURE_UNKNOWN
                && observed.captureFirstAttemptAt() != null;
        if (!approvedWithoutCapture || !(observed.status() == PaymentStatus.APPROVED || retry)) {
            return observed;
        }

        requireRetryWindow(observed.captureFirstAttemptAt());
        Payment claimed = move(observed, PaymentStatus.CAPTURE_IN_PROGRESS, null, null, null, null);
        ProviderGateway.Order result;
        try {
            result = provider.capture(claimed.paypalOrderId(), claimed.captureRequestId());
        } catch (ProviderGatewayException error) {
            boolean notSent = error.kind() == ProviderGatewayException.Kind.NOT_SENT;
            return move(claimed, notSent && !retry ? PaymentStatus.APPROVED : PaymentStatus.CAPTURE_UNKNOWN,
                    null, null, null, notSent ? "PROVIDER_NOT_CONFIGURED" : "CAPTURE_OUTCOME_UNCERTAIN");
        }
        if (!validOrder(claimed, result)) {
            return captureUnknown(claimed, null, "INVALID_CAPTURE_RESPONSE");
        }
        return observe(claimed, result, true);
    }

    /** Reconciliation is a read of PayPal, never a new charge. */
    public Payment reconcile(UUID id) {
        Payment current = recoverStale(payments.get(id));
        if (current.status().terminal() || inFlight(current) || current.paypalOrderId() == null) {
            return current;
        }
        ProviderGateway.Order snapshot = provider.retrieve(current.paypalOrderId());
        if (!validOrder(current, snapshot)) throw ProviderGatewayException.uncertain();
        return observe(current, snapshot, false);
    }

    private Payment observe(Payment current, ProviderGateway.Order remote, boolean captureResponse) {
        if (!remote.captures().isEmpty()) {
            if (remote.captures().size() != 1) {
                return captureUnknown(current, remote.orderId(), "UNEXPECTED_CAPTURE_COUNT");
            }
            ProviderGateway.Capture capture = remote.captures().get(0);
            if (!validCapture(current, capture)) {
                return captureUnknown(current, remote.orderId(), "CAPTURE_DETAILS_MISMATCH");
            }
            return switch (capture.status()) {
                case "COMPLETED" -> Boolean.FALSE.equals(capture.finalCapture())
                        ? captureUnknown(current, remote.orderId(), "NON_FINAL_CAPTURE")
                        : move(current, PaymentStatus.SUCCEEDED, remote.orderId(), null, capture.captureId(), null);
                case "PENDING" -> move(current, PaymentStatus.CAPTURE_PENDING,
                        remote.orderId(), null, capture.captureId(), null);
                case "DECLINED", "FAILED" -> move(current, PaymentStatus.FAILED,
                        remote.orderId(), null, capture.captureId(), "PAYPAL_CAPTURE_DECLINED");
                default -> captureUnknown(current, remote.orderId(), "UNSUPPORTED_CAPTURE_STATUS");
            };
        }

        if (captureResponse || "COMPLETED".equals(remote.orderStatus())) {
            return captureUnknown(current, remote.orderId(), "MISSING_CAPTURE_CONFIRMATION");
        }

        return switch (remote.orderStatus()) {
            case "APPROVED" -> {
                // APPROVED without a capture does not erase an uncertain/pending write.
                if (current.status() == PaymentStatus.CAPTURE_UNKNOWN
                        || current.status() == PaymentStatus.CAPTURE_PENDING
                        || current.status() == PaymentStatus.APPROVED) yield current;
                yield move(current, PaymentStatus.APPROVED, remote.orderId(), null, null, null);
            }
            case "CREATED", "PAYER_ACTION_REQUIRED" -> {
                if (current.status() != PaymentStatus.ORDER_CREATING
                        && current.status() != PaymentStatus.ORDER_CREATE_UNKNOWN
                        && current.status() != PaymentStatus.AWAITING_APPROVAL) yield current;
                if (!validApprovalUrl(remote.approvalUrl())) {
                    if (current.status() == PaymentStatus.AWAITING_APPROVAL) yield current;
                    yield move(current, PaymentStatus.ORDER_CREATE_UNKNOWN, remote.orderId(),
                            null, null, "INVALID_APPROVAL_URL");
                }
                yield move(current, PaymentStatus.AWAITING_APPROVAL, remote.orderId(),
                        remote.approvalUrl(), null, null);
            }
            case "VOIDED" -> {
                if (current.status() == PaymentStatus.CAPTURE_PENDING) yield current;
                PaymentStatus next = current.status().allows(PaymentStatus.CANCELLED)
                        ? PaymentStatus.CANCELLED : PaymentStatus.FAILED;
                yield move(current, next, remote.orderId(), null, null, "PAYPAL_ORDER_VOIDED");
            }
            default -> {
                if (current.status() == PaymentStatus.ORDER_CREATING
                        || current.status() == PaymentStatus.ORDER_CREATE_UNKNOWN) {
                    yield move(current, PaymentStatus.ORDER_CREATE_UNKNOWN, remote.orderId(),
                            null, null, "UNKNOWN_ORDER_STATUS");
                }
                yield current;
            }
        };
    }

    private Payment captureUnknown(Payment current, String orderId, String code) {
        PaymentStatus next = current.status() == PaymentStatus.CAPTURE_PENDING
                ? PaymentStatus.CAPTURE_PENDING : PaymentStatus.CAPTURE_UNKNOWN;
        return move(current, next, orderId, null, null, code);
    }

    private Payment recoverStale(Payment payment) {
        if (!inFlight(payment) || clock.instant().isBefore(payment.updatedAt().plus(IN_FLIGHT_LEASE))) {
            return payment;
        }
        PaymentStatus unknown = payment.status() == PaymentStatus.ORDER_CREATING
                ? PaymentStatus.ORDER_CREATE_UNKNOWN : PaymentStatus.CAPTURE_UNKNOWN;
        return move(payment, unknown, null, null, null, "STALE_ATTEMPT_UNCERTAIN");
    }

    private static boolean inFlight(Payment payment) {
        return payment.status() == PaymentStatus.ORDER_CREATING
                || payment.status() == PaymentStatus.CAPTURE_IN_PROGRESS;
    }

    private void requireRetryWindow(Instant firstAttempt) {
        if (firstAttempt != null && !clock.instant().isBefore(firstAttempt.plus(RETRY_WINDOW))) {
            throw new PaymentException(PaymentException.Code.RECOVERY_REQUIRED,
                    "Automatic retry window expired; verify the original operation manually.");
        }
    }

    private Payment move(Payment before, PaymentStatus next, String orderId,
                         String approval, String captureId, String error) {
        // Repeated observations do not overwrite immutable provider identifiers.
        Payment after = before.advance(next, orderId, approval, captureId, error, clock.instant());
        Payment saved = store.update(before, after);
        LOGGER.info("Payment state changed: id={}, from={}, to={}, errorCode={}",
                saved.id(), before.status(), saved.status(), saved.lastErrorCode());
        return saved;
    }

    private static boolean validOrder(Payment payment, ProviderGateway.Order remote) {
        return remote != null && remote.orderId() != null
                && remote.orderId().matches("[A-Za-z0-9]{1,64}")
                && (payment.paypalOrderId() == null || payment.paypalOrderId().equals(remote.orderId()))
                && remote.orderStatus() != null && !remote.orderStatus().isBlank()
                && remote.captures() != null;
    }

    private static boolean validCapture(Payment payment, ProviderGateway.Capture capture) {
        return capture != null && capture.captureId() != null
                && capture.captureId().matches("[A-Za-z0-9]{1,64}")
                && (payment.captureId() == null || payment.captureId().equals(capture.captureId()))
                && capture.status() != null && capture.amount() != null
                && payment.amount().compareTo(capture.amount()) == 0
                && payment.currency().equals(capture.currency());
    }

    private static boolean validApprovalUrl(String url) {
        if (url == null || url.length() > 2048) return false;
        try {
            URI uri = URI.create(url);
            return "https".equalsIgnoreCase(uri.getScheme())
                    && ("www.sandbox.paypal.com".equalsIgnoreCase(uri.getHost())
                    || "sandbox.paypal.com".equalsIgnoreCase(uri.getHost()))
                    && uri.getUserInfo() == null && (uri.getPort() == -1 || uri.getPort() == 443);
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }
}
