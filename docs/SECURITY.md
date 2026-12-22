# Security notes and operational boundaries

This repository is intended for local PayPal **Sandbox** testing only. Both servers bind to loopback by default. Never expose the demo to an untrusted network or enable live payment credentials.

## Credentials and data

- Supply a sandbox app's client ID/secret through environment variables, with different random keys for merchant and internal authentication.
- Use a dedicated database account, with privileges restricted to the demo schema, rather than root.
- Local MySQL `sslMode=REQUIRED` requires encryption but does not validate the server certificate identity. For non-local deployments, use trusted CA and hostname verification; do not use this demo's HTTP or static-key design.
- Never commit environment files, database dumps, private keys, screenshots with credentials, or raw PayPal payloads. Sanitized logging uses local payment IDs, state transitions and error codes/HTTP statuses, not secrets or raw provider bodies.
- Do not enable verbose HTTP wire logging in a payment environment.
- Any old credentials committed to a separate training repository should be rotated/revoked if still active, independently of this fresh repository.

## Payment safety

The processing service records separate create/capture keys before external writes and claims updates using a database version check. It deliberately does not hold a database transaction during a remote call. A timeout does not prove that a write failed. Uncertain/pending outcomes should be reconciled against PayPal, and a pending capture is never resubmitted.

The local retry policy uses a five-hour cutoff from the first operation attempt and a two-minute stale-operation lease. These are demo-specific bounds, not a guarantee of PayPal idempotency retention or a general production retry policy. If recovery is required after the cutoff, verify the original order/operation manually; do not generate a new key to bypass the cutoff. A network failure may require re-reading the same order later. Terminal states are not updated by this demo, and refunds/reversals are out of scope.

## Not production-ready

Production would require authenticated multi-tenant merchant authorization, tenant-bound transaction ownership, secure inter-service TLS/identity, managed secrets and key rotation, abuse controls, signed webhook verification or a durable reconciliation worker, deployed monitoring/alerting, audited idempotency policy, database backup/recovery, dependency and infrastructure scans, and relevant compliance review. None of those production assurances are claimed.

The local H2 test run showed a Flyway warning about a newer H2 release than its verified compatibility range. The tested migrations passed on H2 and MySQL. Use the dependency graph and vulnerability alerts after publishing; do not infer CVE-free status from automated tests or a version update configuration.
