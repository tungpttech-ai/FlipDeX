# FlipDeX Local Sandbox Billing & Entitlement Service

`server/billing.py` implements a self-contained **local sandbox billing provider and entitlement service** backed by SQLite (Python 3.11+).

> **Sandbox only:** No HTTP server, no network calls, no real payment gateways, and no real transactions. No secrets or signing keys are committed to the repository.

## Required Interface

- `billing.initialize(db_path)` — Idempotently creates the SQLite schema (`entitlements`, `webhook_events`, `devices`, `licenses`) and indexes.
- `billing.summary(db_path) -> dict[str, int]` — Returns aggregate integer counts only (`entitlements`, `active_entitlements`, `refunded_entitlements`, `revoked_entitlements`, `expired_entitlements`, `devices`, `active_devices`, `revoked_devices`, `webhook_events`, `licenses_issued`). No PII, identifiers, or secrets are included.

## Webhook Simulation & Security

- **HMAC-SHA256 over raw body + timestamp:** `sign_webhook(raw_body, secret, timestamp)` signs `f"{timestamp}.".encode("utf-8") + raw_body` and outputs `v1=<hex>`.
- **Replay & skew protection:** `verify_webhook_signature(...)` rejects timestamps outside `max_skew_seconds` (default `300` seconds) and compares digests in constant time (`hmac.compare_digest`).
- **Sandbox enforcement:** Payloads must originate from `provider == "local_sandbox"` with `sandbox == True`.
- **Idempotency:** Duplicate deliveries with the same `event_id` and identical SHA-256 raw payload hash return `duplicate=True, applied=False, reason="duplicate_event"` without mutating state. Reusing an `event_id` with a different payload raises `WebhookConflictError`.
- **Refund is terminal:** A `purchase.refunded` event transitions the entitlement to `refunded`, revokes all active devices, and marks issued licenses revoked. No subsequent event (`purchase.completed`, `purchase.renewed`, `entitlement.revoked`) can reactivate a refunded entitlement (`reason="refund_terminal"`).
- **Stale events:** Events with `occurred_at < last_event_ts` are recorded as `ignored_stale` and do not regress entitlement state or expiration (`reason="stale_event"`).

## Entitlements, Restore & Device Limits

- **Device limits:** `register_device(db_path, purchase_id, device_id, ...)` enforces `max_devices` (default `3`) active devices per purchase. Re-registering an already active device is idempotent; exceeding the limit raises `DeviceLimitExceededError`.
- **Device revocation:** `revoke_device(db_path, purchase_id, device_id)` revokes the device and its issued licenses, freeing a device slot for another device.
- **Restore purchase:** `restore_purchase(db_path, account_id, sku=..., device_id=...)` returns active, non-expired entitlements for an account (never refunded, revoked, or expired ones) and optionally activates a device within the device limit.

## Ed25519 Offline License Checks

- **Key generation:** `generate_ed25519_keypair()` generates ephemeral PEM-encoded Ed25519 keys at runtime using `cryptography`.
- **Issuance:** `issue_offline_license(db_path, purchase_id, device_id, private_key, ttl_seconds=..., grace_seconds=...)` signs a canonical JSON payload containing `license_id`, `purchase_id`, `account_id`, `sku`, `device_id`, `issued_at`, `not_before`, `expires_at`, and `grace_until`, formatted as `<base64url(payload)>.<base64url(signature)>`.
- **Offline verification:** `verify_offline_license(token, public_key, device_id=..., now=..., last_seen_ts=..., max_clock_rollback_seconds=300, expected_sku=...)` validates without DB or network access:
  - `valid` (`valid=True, in_grace=False`): signature valid, device/SKU match, no clock rollback, `now <= expires_at`.
  - `grace` (`valid=True, in_grace=True`): `expires_at < now <= grace_until`.
  - `expired` (`valid=False`): `now > grace_until`.
  - `clock_rollback` (`valid=False`): `now < last_seen_ts - max_clock_rollback_seconds` or `now < max(issued_at, not_before) - max_clock_rollback_seconds`.
  - `invalid_signature`, `malformed_token`, `device_mismatch`, `sku_mismatch` (`valid=False`).

## Local CLI Usage

All CLI operations are local simulations against a SQLite file. If `--secret` and `BILLING_WEBHOOK_SECRET` are omitted, an ephemeral per-command secret is generated at runtime.

```bash
# Initialize database
python3 server/billing.py --db /tmp/sandbox_billing.sqlite3 init

# Simulate a signed sandbox purchase (optionally registering a device)
python3 server/billing.py --db /tmp/sandbox_billing.sqlite3 purchase \
  --account-id acct_demo --sku flipdex_pro --purchase-id pur_demo_1 --device-id flip5_1

# Check status and aggregate counts
python3 server/billing.py --db /tmp/sandbox_billing.sqlite3 status --purchase-id pur_demo_1

# Restore active purchases onto another device
python3 server/billing.py --db /tmp/sandbox_billing.sqlite3 restore \
  --account-id acct_demo --device-id flip5_2

# Revoke a single device
python3 server/billing.py --db /tmp/sandbox_billing.sqlite3 revoke-device \
  --purchase-id pur_demo_1 --device-id flip5_1

# Simulate a signed sandbox refund (terminal)
python3 server/billing.py --db /tmp/sandbox_billing.sqlite3 refund --purchase-id pur_demo_1
```

## Running Tests

```bash
python3 -m unittest discover -s server -v
```
