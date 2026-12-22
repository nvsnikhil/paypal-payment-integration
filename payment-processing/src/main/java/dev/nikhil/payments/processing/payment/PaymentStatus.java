package dev.nikhil.payments.processing.payment;

/** Our local transaction state, not a direct copy of a PayPal order status. */
public enum PaymentStatus {
    CREATED,
    ORDER_CREATING,
    ORDER_CREATE_UNKNOWN,
    AWAITING_APPROVAL,
    APPROVED,
    CAPTURE_IN_PROGRESS,
    CAPTURE_UNKNOWN,
    CAPTURE_PENDING,
    SUCCEEDED,
    FAILED,
    CANCELLED;

    public boolean terminal() {
        return this == SUCCEEDED || this == FAILED || this == CANCELLED;
    }

    public boolean allows(PaymentStatus next) {
        if (next == null || terminal()) {
            return false;
        }

        return switch (this) {
            case CREATED -> next == ORDER_CREATING || next == CANCELLED;
            case ORDER_CREATING -> next == AWAITING_APPROVAL
                    || next == APPROVED || next == ORDER_CREATE_UNKNOWN
                    || next == CREATED || next == FAILED || next == CAPTURE_UNKNOWN
                    || next == CAPTURE_PENDING || next == SUCCEEDED;
            case ORDER_CREATE_UNKNOWN -> next == ORDER_CREATE_UNKNOWN || next == ORDER_CREATING
                    || next == AWAITING_APPROVAL || next == APPROVED || next == FAILED
                    || next == CAPTURE_UNKNOWN || next == CAPTURE_PENDING || next == SUCCEEDED;
            case AWAITING_APPROVAL -> next == AWAITING_APPROVAL || next == APPROVED || next == CANCELLED
                    || next == CAPTURE_UNKNOWN
                    || next == CAPTURE_PENDING || next == SUCCEEDED || next == FAILED;
            case APPROVED -> next == CAPTURE_IN_PROGRESS || next == CAPTURE_PENDING
                    || next == CAPTURE_UNKNOWN
                    || next == SUCCEEDED || next == FAILED || next == CANCELLED;
            case CAPTURE_IN_PROGRESS -> next == CAPTURE_PENDING || next == CAPTURE_UNKNOWN
                    || next == SUCCEEDED || next == FAILED || next == APPROVED;
            case CAPTURE_UNKNOWN -> next == CAPTURE_UNKNOWN || next == CAPTURE_IN_PROGRESS || next == CAPTURE_PENDING
                    || next == SUCCEEDED || next == FAILED || next == APPROVED;
            case CAPTURE_PENDING -> next == SUCCEEDED || next == FAILED || next == CAPTURE_PENDING;
            case SUCCEEDED, FAILED, CANCELLED -> false;
        };
    }
}
