# Merchant REST API

Base URL: `http://127.0.0.1:8082/api/v1/payments`

All merchant operations require `X-Merchant-Api-Key`. The local key represents a single merchant in this demo; never put it in browser JavaScript or publish it.

## Operations

| Method | Path (relative to base) | Description |
| --- | --- | --- |
| POST | / | Create a local payment |
| GET | /{paymentId} | Read the stored state without a PayPal call |
| POST | /{paymentId}/checkout | Create or recover PayPal order |
| POST | /{paymentId}/capture | Verify approval and capture if eligible |
| POST | /{paymentId}/reconcile | Read PayPal and update the local state; never starts a capture |

Create body (JSON, Content-Type: application/json):

```json
{
  "merchantReference": "ORDER-001",
  "amount": 1.00,
  "currency": "USD"
}
```

References are normalized to uppercase and must be 1–80 characters, beginning with an alphanumeric character; subsequent characters may also include underscore or hyphen. Amounts must be greater than zero, at most 99,999,999.99, and expressible to two decimal places. Supported currencies: USD, EUR, GBP, CAD and AUD. Seller account/currency capabilities are determined by PayPal. Same normalized reference and money details return the original payment; different details return HTTP 409.

Responses contain `paymentId`, `merchantReference`, `amount`, `currency`, `status`, `paypalOrderId`, `approvalUrl`, `captureId`, `lastErrorCode`, `createdAt`, `updatedAt`. Provider identifiers and error details may be null. Approval URLs are returned only while awaiting approval.

### Lifecycle

| Local status | Meaning |
| --- | --- |
| CREATED | Local payment exists, no confirmed PayPal order |
| ORDER_CREATING | Order creation is in progress |
| ORDER_CREATE_UNKNOWN | Create result needs verification; retry same payment within local retry rules |
| AWAITING_APPROVAL | Open the Sandbox approval URL |
| APPROVED | PayPal has approved the order; not captured |
| CAPTURE_IN_PROGRESS | A capture attempt was claimed |
| CAPTURE_UNKNOWN | Capture outcome cannot be confirmed; reconcile |
| CAPTURE_PENDING | A capture exists but is still pending; reconcile, do not resubmit |
| SUCCEEDED | A verified completed capture for the expected amount/currency |
| FAILED | A confirmed failure recognized by the lifecycle |
| CANCELLED | A confirmed void/cancel outcome recognized by the lifecycle |

The read-only browser endpoints `GET /checkout/return` and `GET /checkout/cancel` do not mutate state. A cancelled browser flow is not proof that the provider cancelled the order.

### HTTP behavior

- 201: new local payment, with a relative Location header.
- 200: existing or retrieved payment snapshot; always examine its status.
- 202: an operation is still in progress, uncertain or pending.
- 400: invalid request/ID. 401: merchant key absent/invalid. 404: payment not found.
- 409: reference conflict, concurrent update, invalid transition or expired retry window.
- 502: upstream response could not be verified; read the current stored status and reconcile.
- 503: merchant/provider configuration unavailable. For a locally known operation, the response may be a payment snapshot instead of an error object.

Examples of stable error codes include `INVALID_REQUEST`, `NOT_FOUND`, `REFERENCE_CONFLICT`, `CONCURRENT_UPDATE`, `INVALID_TRANSITION`, `RECOVERY_REQUIRED`, `PROVIDER_UNAVAILABLE` and `PROVIDER_NOT_CONFIGURED`. Errors never authorize a replacement charge. Do not retry in an unbounded loop.

## Internal provider API

The provider listens on `127.0.0.1:8083`, protected by `X-Internal-Api-Key`. Only the processing service should call these operations:

| Method | Path | Purpose |
| --- | --- | --- |
| POST | /internal/v1/paypal/orders | Create with amount, currency, returnUrl, cancelUrl and an Idempotency-Key UUID |
| GET | /internal/v1/paypal/orders/{orderId} | Retrieve current provider order state |
| POST | /internal/v1/paypal/orders/{orderId}/capture | Capture with a separate Idempotency-Key UUID |

The provider returns a minimal order/capture projection, rather than forwarding raw PayPal responses. Operation IDs must remain stable on retries. Neither the OAuth access token nor client secret is returned to clients.
