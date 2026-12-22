# PayPal Payment Integration — Java Backend

A two-service Spring Boot backend for a **single-merchant PayPal Sandbox checkout**. It separates merchant payment lifecycle management from PayPal-specific API calls, persists payment state and operation keys, and protects against duplicate requests.

This is a portfolio implementation of concepts practiced during HulkHire Java training, rebuilt for this repository with AI-assisted development. Instructor-provided source code, account credentials, and course materials are not included.

## Architecture

```mermaid
flowchart LR
    Merchant["Merchant client (REST / PowerShell)"]
    Processing["Payment Processing\n:8082"]
    Provider["PayPal Provider\n:8083"]
    DB[("MySQL / H2")]
    Sandbox["PayPal Sandbox\nOAuth 2 + Orders API"]
    Buyer["Sandbox buyer browser"]
    Merchant -->|"Merchant API key"| Processing
    Processing -->|"Internal API key + stable operation keys"| Provider
    Processing --> DB
    Provider -->|"OAuth bearer token"| Sandbox
    Merchant -->|"Open approval URL"| Buyer
    Buyer -->|"Approve"| Sandbox
    Sandbox -.->|"Informational browser redirect"| Buyer
    Buyer -.->|"Return / cancel callback"| Processing
```

| Module | Responsibility |
| --- | --- |
| `payment-processing` | Merchant API, idempotent local payment creation, persisted payment lifecycle, JDBC, Flyway, checkout orchestration, capture and reconciliation |
| `paypal-provider` | Sandbox-only OAuth token cache, PayPal Orders v2 create/retrieve/capture, response normalization and sanitized errors |

Java 17, Spring Boot 4.2.1, Maven Wrapper, Spring MVC/RestClient, JDBC, Flyway, H2, MySQL Connector/J, JUnit and Mockito.

## What makes this project interesting

- A client-generated merchant reference identifies one payment; replaying a reference with different money details is a conflict.
- Separate persistent UUID request IDs are reused for PayPal order creation and capture.
- Atomic database compare-and-set updates prevent competing writes; a database transaction does not span a remote network call.
- Unconfirmed network outcomes remain uncertain rather than being marked failed. A later PayPal read can reconcile them.
- Capture confirmation checks the capture status, ID, currency and amount; order approval alone is not successful payment.
- Merchant and internal service keys are separated, secrets are supplied through process environment variables, and callbacks cannot change payment state.
- MySQL storage survives a processing-service restart; H2 supports fast local development and tests.

## Quick start (Windows PowerShell)

Requirements: **JDK 17**, Git, internet access to Maven Central and the PayPal Sandbox. Maven is supplied by the wrappers. MySQL is optional for the H2 demo. Create your own Sandbox app and personal buyer and business seller accounts using the [PayPal developer dashboard](https://developer.paypal.com/dashboard/).

From the root of the repository, with ports 8082 and 8083 free:

```powershell
.\scripts\Start-Local.ps1 -Database H2
```

The script prompts for your Sandbox credentials without echoing them, generates separate local API keys, starts both services, and removes the PayPal credentials from the calling process after the provider is launched. Keep the calling PowerShell session open for its merchant/internal API keys. If PowerShell policy prevents local scripts, use an approved process-scoped policy for local scripts or follow the environment variable instructions below.

For MySQL, create a **new** sandbox database and dedicated account from an administrator connection:

```sql
CREATE DATABASE paypal_portfolio CHARACTER SET utf8mb4;
CREATE USER 'paypal_portfolio_app'@'127.0.0.1'
    IDENTIFIED BY RANDOM PASSWORD REQUIRE SSL;
GRANT SELECT, INSERT, UPDATE, DELETE, CREATE, ALTER, INDEX, DROP, REFERENCES
    ON paypal_portfolio.* TO 'paypal_portfolio_app'@'127.0.0.1';
```

Save the generated password privately. This example assumes MySQL 8.0.18+ and a local TLS-enabled server. Then:

```powershell
.\scripts\Start-Local.ps1 -Database MySQL
```

Flyway creates the schema on startup. MySQL is the persistent option; H2 is an in-memory demonstration and loses data when the processing process exits.

### Environment variables

For manual startup, set these in the relevant service's process environment. Generate independent random 32–128-character keys from the allowed ASCII letters, digits, underscore and hyphen. Do not add actual values to version control.

| Variable | Used by | Local default / purpose |
| --- | --- | --- |
| `PAYPAL_CLIENT_ID` | Provider | Required for Sandbox API calls |
| `PAYPAL_CLIENT_SECRET` | Provider | Required for Sandbox API calls |
| `PAYMENT_INTERNAL_API_KEY` | Both | Same secret in each service; no default credential |
| `PAYMENT_MERCHANT_API_KEY` | Processing + merchant client | Separate secret; no default credential |
| `PAYPAL_PROVIDER_URL` | Processing | `http://127.0.0.1:8083` |
| `PAYMENT_DB_URL` | Processing | In-memory H2; MySQL example: `jdbc:mysql://127.0.0.1:3306/paypal_portfolio?sslMode=REQUIRED` |
| `PAYMENT_DB_USER` | Processing | `sa` for H2; dedicated user for MySQL |
| `PAYMENT_DB_PASSWORD` | Processing | Empty for H2; required for the MySQL user |
| `PROVIDER_BIND_ADDRESS`, `PROVIDER_PORT` | Provider | `127.0.0.1`, `8083` |
| `PROCESSING_BIND_ADDRESS`, `PROCESSING_PORT` | Processing | `127.0.0.1`, `8082` |

Run `./mvnw spring-boot:run` (Unix) or `.\mvnw.cmd spring-boot:run` (Windows) from each module directory after configuring its environment. Keep the processing service on port 8082 for the built-in localhost checkout callbacks.

## Try a Sandbox payment

After both services have started:

```powershell
Invoke-RestMethod http://127.0.0.1:8083/actuator/health
Invoke-RestMethod http://127.0.0.1:8082/actuator/health

$base = 'http://127.0.0.1:8082/api/v1/payments'
$headers = @{ 'X-Merchant-Api-Key' = $env:PAYMENT_MERCHANT_API_KEY }
$body = @{
    merchantReference = 'DEMO-' + [Guid]::NewGuid().ToString('N')
    amount = 1.00
    currency = 'USD'
} | ConvertTo-Json
$payment = Invoke-RestMethod -Uri $base -Method Post -Headers $headers `
    -ContentType 'application/json' -Body $body -ErrorAction Stop
$id = $payment.paymentId
$checkout = Invoke-RestMethod -Uri "$base/$id/checkout" -Method Post -Headers $headers -ErrorAction Stop
if ($checkout.status -eq 'AWAITING_APPROVAL') {
    Start-Process $checkout.approvalUrl
} else {
    $checkout | Select-Object status, lastErrorCode
}
```

Approve the payment in the browser using a **personal Sandbox buyer** and a test funding source, never a real payment account. The browser return is informational. After approval, verify against PayPal and capture from the backend:

```powershell
$verified = Invoke-RestMethod -Uri "$base/$id/reconcile" -Method Post -Headers $headers -ErrorAction Stop
if ($verified.status -eq 'APPROVED') {
    $captured = Invoke-RestMethod -Uri "$base/$id/capture" -Method Post -Headers $headers -ErrorAction Stop
    $captured | Select-Object status, amount, currency, captureId, lastErrorCode
} else {
    $verified | Select-Object status, lastErrorCode
}
```

For a successful capture, retrieve the payment again; clicking the return URL does not itself authorize or capture a payment. Use the existing payment ID for retries and reconciliation. Never create a replacement order merely because a response was uncertain. See the [API reference](docs/API.md) for states and status codes.

## Automated tests

From the repository root on Windows:

```powershell
.\scripts\Verify.ps1
```

On Unix, in a clean environment without application credentials or database overrides:

```sh
(cd paypal-provider && ./mvnw -B -ntp clean verify)
(cd payment-processing && ./mvnw -B -ntp clean verify)
```

The suites use mocked PayPal/HTTP responses, MVC tests and isolated H2 persistence. They do not require PayPal credentials or a live MySQL server. The GitHub Actions workflow builds both modules; Dependabot is configured for Maven and Actions version updates. A CI workflow definition is not evidence of a successful CI run until GitHub actually executes it.

### Verified development results

| Check | Result |
| --- | --- |
| Provider automated tests | 28 passed |
| Processing automated tests | 42 passed |
| Actual Sandbox checkout, approval and capture ($10 USD, H2) | Succeeded |
| Repeat local creation and capture after success | Same payment and capture IDs returned |
| Flyway migration on MySQL 8.0.43 and Sandbox capture ($1 USD) | Succeeded |
| Stop/restart processing service with MySQL | Existing successful payment and capture IDs recovered |

The live checks were performed in Sandbox during development, not in a real-money production environment. Automated tests are not a substitute for deployment-specific security review.

## Scope and limitations

This is a **local sandbox portfolio demo**, not a production payment processor. It uses one merchant key rather than multi-tenant authorization; no refunds, webhooks, disputes, chargeback handling, background reconciliation scheduler, production deployment, or real-money operations are implemented. Use explicit merchant reconciliation calls for uncertain results; never treat a browser return as proof of payment. See [security notes](docs/SECURITY.md) for credential handling, local TLS and retry boundaries.

## References

- [PayPal REST API authentication](https://developer.paypal.com/api/rest/authentication)
- [PayPal Orders v2 API](https://developer.paypal.com/docs/api/orders/v2/)
- [PayPal idempotency](https://developer.paypal.com/api/rest/reference/idempotency/)
- [MySQL Connector/J security properties](https://dev.mysql.com/doc/connector-j/en/connector-j-connp-props-security.html)
