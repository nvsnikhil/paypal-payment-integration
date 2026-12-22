package dev.nikhil.payments.processing.payment;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

@Repository
public class PaymentStore {
    private final JdbcTemplate jdbc;

    private static final RowMapper<Payment> MAPPER = (rs, rowNum) -> new Payment(
            UUID.fromString(rs.getString("id")),
            rs.getString("merchant_reference"),
            rs.getBigDecimal("amount"),
            rs.getString("currency"),
            PaymentStatus.valueOf(rs.getString("status")),
            UUID.fromString(rs.getString("create_request_id")),
            UUID.fromString(rs.getString("capture_request_id")),
            rs.getString("paypal_order_id"),
            rs.getString("approval_url"),
            rs.getString("capture_id"),
            rs.getString("last_error_code"),
            instant(rs, "create_first_attempt_ms"),
            instant(rs, "capture_first_attempt_ms"),
            instant(rs, "created_at_ms"),
            instant(rs, "updated_at_ms"),
            rs.getLong("version"));

    public PaymentStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void insert(Payment payment) {
        jdbc.update("""
                INSERT INTO payments (
                    id, merchant_reference, amount, currency, status,
                    create_request_id, capture_request_id, paypal_order_id,
                    approval_url, capture_id, last_error_code, create_first_attempt_ms,
                    capture_first_attempt_ms, created_at_ms, updated_at_ms, version
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, payment.id().toString(), payment.merchantReference(), payment.amount(),
                payment.currency(), payment.status().name(), payment.createRequestId().toString(),
                payment.captureRequestId().toString(), payment.paypalOrderId(),
                payment.approvalUrl(), payment.captureId(), payment.lastErrorCode(),
                millis(payment.createFirstAttemptAt()), millis(payment.captureFirstAttemptAt()),
                millis(payment.createdAt()), millis(payment.updatedAt()), payment.version());
    }

    public Optional<Payment> findById(UUID id) {
        return jdbc.query("SELECT * FROM payments WHERE id = ?", MAPPER, id.toString())
                .stream().findFirst();
    }

    public Optional<Payment> findByReference(String reference) {
        return jdbc.query("SELECT * FROM payments WHERE merchant_reference = ?", MAPPER, reference)
                .stream().findFirst();
    }

    /**
     * Compare and update atomically. Do not hold a SQL transaction open during
     * external network calls. Competing writers must reread the current record.
     */
    public Payment update(Payment before, Payment after) {
        if (!before.id().equals(after.id())
                || after.version() != before.version() + 1
                || !before.status().allows(after.status())) {
            throw new PaymentException(PaymentException.Code.INVALID_TRANSITION,
                    "Invalid payment update.");
        }

        int changed = jdbc.update("""
                UPDATE payments SET status = ?, paypal_order_id = ?, approval_url = ?,
                    capture_id = ?, last_error_code = ?, create_first_attempt_ms = ?,
                    capture_first_attempt_ms = ?, updated_at_ms = ?, version = ?
                WHERE id = ? AND version = ? AND status = ?
                """, after.status().name(), after.paypalOrderId(), after.approvalUrl(),
                after.captureId(), after.lastErrorCode(), millis(after.createFirstAttemptAt()),
                millis(after.captureFirstAttemptAt()), millis(after.updatedAt()), after.version(),
                before.id().toString(), before.version(), before.status().name());

        if (changed != 1) {
            throw new PaymentException(PaymentException.Code.CONCURRENT_UPDATE,
                    "Payment changed; reload its current state.");
        }
        return after;
    }

    private static Long millis(Instant instant) {
        return instant == null ? null : instant.toEpochMilli();
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        long value = rs.getLong(column);
        return rs.wasNull() ? null : Instant.ofEpochMilli(value);
    }
}
