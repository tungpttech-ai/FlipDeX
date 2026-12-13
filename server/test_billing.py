"""Unit tests for the local sandbox billing and entitlement service."""

from __future__ import annotations

import base64
import io
import json
import os
import secrets
import tempfile
import unittest
from contextlib import redirect_stdout

try:
    import billing
except ImportError:  # pragma: no cover - supports running from repo root
    from server import billing


class BillingServiceTest(unittest.TestCase):
    def setUp(self) -> None:
        self._tmpdir = tempfile.TemporaryDirectory()
        self.addCleanup(self._tmpdir.cleanup)
        self.db_path = os.path.join(self._tmpdir.name, "billing.sqlite3")
        self.secret = secrets.token_hex(32)
        self.priv_pem, self.pub_pem = billing.generate_ed25519_keypair()
        billing.initialize(self.db_path)

    def _deliver(
        self,
        *,
        event_type: str,
        purchase_id: str,
        account_id: str = "acct_1",
        sku: str = "flipdex_pro",
        event_id: str | None = None,
        occurred_at: int = 1_700_000_000,
        timestamp: int | None = None,
        now: int | None = None,
        expires_at: int | None = None,
        max_devices: int = 3,
    ) -> billing.WebhookResult:
        signed = billing.build_sandbox_webhook(
            event_type=event_type,
            purchase_id=purchase_id,
            account_id=account_id,
            sku=sku,
            secret=self.secret,
            event_id=event_id,
            occurred_at=occurred_at,
            timestamp=timestamp if timestamp is not None else occurred_at,
            expires_at=expires_at,
            max_devices=max_devices,
        )
        return billing.process_webhook(
            self.db_path,
            signed.raw_body,
            signed.signature,
            signed.timestamp,
            self.secret,
            now=occurred_at if now is None else now,
        )

    def test_initialize_and_summary_counts_only(self) -> None:
        billing.initialize(self.db_path)  # idempotent
        counts = billing.summary(self.db_path)
        self.assertIsInstance(counts, dict)
        self.assertTrue(counts)
        for key, value in counts.items():
            self.assertIsInstance(key, str)
            self.assertIs(type(value), int)
            self.assertEqual(value, 0)

        self._deliver(
            event_type="purchase.completed",
            purchase_id="pur_1",
            occurred_at=10_000,
        )
        billing.register_device(self.db_path, "pur_1", "dev_1", now=10_001)
        billing.issue_offline_license(
            self.db_path, "pur_1", "dev_1", self.priv_pem, now=10_002
        )

        counts = billing.summary(self.db_path)
        self.assertEqual(counts["entitlements"], 1)
        self.assertEqual(counts["active_entitlements"], 1)
        self.assertEqual(counts["refunded_entitlements"], 0)
        self.assertEqual(counts["devices"], 1)
        self.assertEqual(counts["active_devices"], 1)
        self.assertEqual(counts["revoked_devices"], 0)
        self.assertEqual(counts["webhook_events"], 1)
        self.assertEqual(counts["licenses_issued"], 1)
        for value in counts.values():
            self.assertIs(type(value), int)

    def test_webhook_hmac_raw_body_and_timestamp_verification(self) -> None:
        signed = billing.build_sandbox_webhook(
            event_type="purchase.completed",
            purchase_id="pur_sig",
            account_id="acct_sig",
            sku="flipdex_pro",
            secret=self.secret,
            event_id="evt_sig_1",
            occurred_at=20_000,
            timestamp=20_000,
        )

        # Tampered raw body (even a single whitespace byte) must fail.
        with self.assertRaises(billing.WebhookSignatureError):
            billing.process_webhook(
                self.db_path,
                signed.raw_body + b" ",
                signed.signature,
                signed.timestamp,
                self.secret,
                now=20_000,
            )

        # Tampered timestamp must fail signature verification.
        with self.assertRaises(billing.WebhookSignatureError):
            billing.process_webhook(
                self.db_path,
                signed.raw_body,
                signed.signature,
                signed.timestamp + 1,
                self.secret,
                now=20_001,
            )

        # Wrong secret must fail.
        with self.assertRaises(billing.WebhookSignatureError):
            billing.process_webhook(
                self.db_path,
                signed.raw_body,
                signed.signature,
                signed.timestamp,
                secrets.token_hex(32),
                now=20_000,
            )

        # Timestamp outside allowed skew window (expired or far future) must fail.
        with self.assertRaises(billing.WebhookSignatureError):
            billing.process_webhook(
                self.db_path,
                signed.raw_body,
                signed.signature,
                signed.timestamp,
                self.secret,
                now=20_000 + 301,
                max_skew_seconds=300,
            )
        with self.assertRaises(billing.WebhookSignatureError):
            billing.process_webhook(
                self.db_path,
                signed.raw_body,
                signed.signature,
                signed.timestamp,
                self.secret,
                now=20_000 - 301,
                max_skew_seconds=300,
            )

        # Non-sandbox provider payloads must be rejected.
        real_payload = json.dumps(
            {
                "provider": "real_gateway",
                "sandbox": False,
                "event_id": "evt_real",
                "event_type": "purchase.completed",
                "occurred_at": 20_000,
                "purchase_id": "pur_real",
                "account_id": "acct_1",
                "sku": "flipdex_pro",
            }
        ).encode("utf-8")
        real_sig = billing.sign_webhook(real_payload, self.secret, 20_000)
        with self.assertRaises(billing.WebhookPayloadError):
            billing.process_webhook(
                self.db_path, real_payload, real_sig, 20_000, self.secret, now=20_000
            )

        # Original unmodified webhook succeeds.
        res = billing.process_webhook(
            self.db_path,
            signed.raw_body,
            signed.signature,
            signed.timestamp,
            self.secret,
            now=20_050,
        )
        self.assertTrue(res.accepted)
        self.assertTrue(res.applied)
        self.assertFalse(res.duplicate)
        self.assertEqual(res.entitlement_status, "active")

    def test_webhook_idempotency_and_conflict(self) -> None:
        signed = billing.build_sandbox_webhook(
            event_type="purchase.completed",
            purchase_id="pur_idem",
            account_id="acct_idem",
            sku="flipdex_pro",
            secret=self.secret,
            event_id="evt_idem_1",
            occurred_at=30_000,
            timestamp=30_000,
        )
        first = billing.process_webhook(
            self.db_path,
            signed.raw_body,
            signed.signature,
            signed.timestamp,
            self.secret,
            now=30_000,
        )
        second = billing.process_webhook(
            self.db_path,
            signed.raw_body,
            signed.signature,
            signed.timestamp,
            self.secret,
            now=30_010,
        )
        self.assertTrue(first.applied)
        self.assertFalse(first.duplicate)
        self.assertTrue(second.accepted)
        self.assertFalse(second.applied)
        self.assertTrue(second.duplicate)
        self.assertEqual(second.reason, "duplicate_event")
        self.assertEqual(billing.summary(self.db_path)["webhook_events"], 1)

        # Reusing the same event_id with a different payload must raise conflict.
        conflicting = billing.build_sandbox_webhook(
            event_type="purchase.refunded",
            purchase_id="pur_idem",
            account_id="acct_idem",
            sku="flipdex_pro",
            secret=self.secret,
            event_id="evt_idem_1",
            occurred_at=30_020,
            timestamp=30_020,
        )
        with self.assertRaises(billing.WebhookConflictError):
            billing.process_webhook(
                self.db_path,
                conflicting.raw_body,
                conflicting.signature,
                conflicting.timestamp,
                self.secret,
                now=30_020,
            )

    def test_refund_is_terminal(self) -> None:
        self._deliver(
            event_type="purchase.completed",
            purchase_id="pur_ref",
            occurred_at=40_000,
            event_id="evt_ref_1",
        )
        billing.register_device(self.db_path, "pur_ref", "dev_a", now=40_010)
        billing.issue_offline_license(
            self.db_path, "pur_ref", "dev_a", self.priv_pem, now=40_020
        )

        ref_res = self._deliver(
            event_type="purchase.refunded",
            purchase_id="pur_ref",
            occurred_at=40_100,
            event_id="evt_ref_2",
        )
        self.assertTrue(ref_res.applied)
        self.assertEqual(ref_res.entitlement_status, "refunded")

        # Active devices are automatically revoked on refund.
        devices = billing.list_devices(self.db_path, "pur_ref")
        self.assertEqual(len(devices), 1)
        self.assertEqual(devices[0]["status"], "revoked")

        # Subsequent newer events cannot reactivate a refunded entitlement.
        for idx, ev_type in enumerate(
            ("purchase.completed", "purchase.renewed", "entitlement.revoked"), start=3
        ):
            later = self._deliver(
                event_type=ev_type,
                purchase_id="pur_ref",
                occurred_at=40_100 + idx * 100,
                event_id=f"evt_ref_{idx}",
            )
            self.assertFalse(later.applied)
            self.assertEqual(later.reason, "refund_terminal")
            self.assertEqual(later.entitlement_status, "refunded")

        with self.assertRaises(billing.EntitlementInactiveError):
            billing.register_device(self.db_path, "pur_ref", "dev_b", now=41_000)
        with self.assertRaises(billing.EntitlementInactiveError):
            billing.issue_offline_license(
                self.db_path, "pur_ref", "dev_a", self.priv_pem, now=41_000
            )

        # Out-of-order refund arriving before purchase.completed stays terminal.
        early_ref = self._deliver(
            event_type="purchase.refunded",
            purchase_id="pur_ref_early",
            occurred_at=42_000,
            event_id="evt_early_ref",
        )
        self.assertTrue(early_ref.applied)
        self.assertEqual(early_ref.entitlement_status, "refunded")
        late_buy = self._deliver(
            event_type="purchase.completed",
            purchase_id="pur_ref_early",
            occurred_at=42_500,
            event_id="evt_late_buy",
        )
        self.assertFalse(late_buy.applied)
        self.assertEqual(late_buy.reason, "refund_terminal")

    def test_stale_events_ignored(self) -> None:
        self._deliver(
            event_type="purchase.completed",
            purchase_id="pur_stale",
            occurred_at=50_000,
            expires_at=60_000,
            event_id="evt_s1",
        )
        self._deliver(
            event_type="purchase.renewed",
            purchase_id="pur_stale",
            occurred_at=55_000,
            expires_at=90_000,
            event_id="evt_s2",
        )

        # Older renewal and older revocation must both be ignored as stale.
        stale_renew = self._deliver(
            event_type="purchase.renewed",
            purchase_id="pur_stale",
            occurred_at=52_000,
            expires_at=65_000,
            event_id="evt_s3",
        )
        self.assertFalse(stale_renew.applied)
        self.assertEqual(stale_renew.reason, "stale_event")
        self.assertEqual(stale_renew.entitlement_status, "active")

        stale_revoke = self._deliver(
            event_type="entitlement.revoked",
            purchase_id="pur_stale",
            occurred_at=54_999,
            event_id="evt_s4",
        )
        self.assertFalse(stale_revoke.applied)
        self.assertEqual(stale_revoke.reason, "stale_event")
        self.assertEqual(stale_revoke.entitlement_status, "active")

        ent = billing.get_entitlement(self.db_path, "pur_stale", now=56_000)
        self.assertIsNotNone(ent)
        self.assertEqual(ent["status"], "active")
        self.assertEqual(ent["expires_at"], 90_000)

    def test_restore_purchase(self) -> None:
        # Active entitlement
        self._deliver(
            event_type="purchase.completed",
            purchase_id="pur_ok",
            account_id="acct_restore",
            sku="flipdex_pro",
            occurred_at=60_000,
            expires_at=70_000,
            max_devices=2,
            event_id="evt_r1",
        )
        # Refunded entitlement
        self._deliver(
            event_type="purchase.completed",
            purchase_id="pur_refunded",
            account_id="acct_restore",
            sku="flipdex_pro",
            occurred_at=60_000,
            event_id="evt_r2",
        )
        self._deliver(
            event_type="purchase.refunded",
            purchase_id="pur_refunded",
            account_id="acct_restore",
            sku="flipdex_pro",
            occurred_at=60_100,
            event_id="evt_r3",
        )
        # Expired entitlement
        self._deliver(
            event_type="purchase.completed",
            purchase_id="pur_expired",
            account_id="acct_restore",
            sku="flipdex_pro",
            occurred_at=60_000,
            expires_at=61_000,
            event_id="evt_r4",
        )

        restored = billing.restore_purchase(
            self.db_path,
            "acct_restore",
            sku="flipdex_pro",
            device_id="dev_new",
            device_name="Flip5",
            now=62_000,
        )
        self.assertTrue(restored["restored"])
        self.assertEqual(
            [e["purchase_id"] for e in restored["entitlements"]], ["pur_ok"]
        )
        self.assertEqual(len(restored["activated_devices"]), 1)
        self.assertEqual(restored["activated_devices"][0]["device_id"], "dev_new")

        # After pur_ok expires, nothing is restorable.
        none_left = billing.restore_purchase(
            self.db_path, "acct_restore", sku="flipdex_pro", now=70_001
        )
        self.assertFalse(none_left["restored"])
        self.assertEqual(none_left["entitlements"], [])

    def test_device_limits_and_revoke(self) -> None:
        self._deliver(
            event_type="purchase.completed",
            purchase_id="pur_dev",
            occurred_at=70_000,
            max_devices=2,
            event_id="evt_d1",
        )

        d1 = billing.register_device(self.db_path, "pur_dev", "dev_1", now=70_001)
        d2 = billing.register_device(self.db_path, "pur_dev", "dev_2", now=70_002)
        self.assertEqual(d1["status"], "active")
        self.assertEqual(d2["status"], "active")

        # Re-registering an already active device is idempotent.
        d1_again = billing.register_device(self.db_path, "pur_dev", "dev_1", now=70_003)
        self.assertEqual(d1_again["device_id"], "dev_1")

        # Third distinct device exceeds max_devices=2.
        with self.assertRaises(billing.DeviceLimitExceededError):
            billing.register_device(self.db_path, "pur_dev", "dev_3", now=70_004)

        # Revoking dev_1 frees a slot and prevents new license issuance for dev_1.
        rev = billing.revoke_device(self.db_path, "pur_dev", "dev_1", now=70_005)
        self.assertEqual(rev["status"], "revoked")
        with self.assertRaises(billing.DeviceNotActiveError):
            billing.issue_offline_license(
                self.db_path, "pur_dev", "dev_1", self.priv_pem, now=70_006
            )

        # Now dev_3 can register.
        d3 = billing.register_device(self.db_path, "pur_dev", "dev_3", now=70_007)
        self.assertEqual(d3["status"], "active")

        counts = billing.summary(self.db_path)
        self.assertEqual(counts["devices"], 3)
        self.assertEqual(counts["active_devices"], 2)
        self.assertEqual(counts["revoked_devices"], 1)

        with self.assertRaises(billing.DeviceNotFoundError):
            billing.revoke_device(self.db_path, "pur_dev", "dev_unknown", now=70_008)

    def test_ed25519_offline_license_valid_grace_expired_and_rollback(self) -> None:
        self._deliver(
            event_type="purchase.completed",
            purchase_id="pur_lic",
            account_id="acct_lic",
            sku="flipdex_pro",
            occurred_at=80_000,
            event_id="evt_l1",
        )
        billing.register_device(self.db_path, "pur_lic", "dev_flip5", now=80_000)

        token = billing.issue_offline_license(
            self.db_path,
            "pur_lic",
            "dev_flip5",
            self.priv_pem,
            ttl_seconds=3600,
            grace_seconds=1800,
            now=80_000,
        )

        # 1. Valid within TTL (80_000 .. 83_600)
        ok = billing.verify_offline_license(
            token,
            self.pub_pem,
            device_id="dev_flip5",
            expected_sku="flipdex_pro",
            now=82_000,
            last_seen_ts=81_000,
        )
        self.assertTrue(ok.valid)
        self.assertEqual(ok.status, "valid")
        self.assertFalse(ok.in_grace)
        self.assertEqual(ok.recommended_last_seen_ts, 82_000)

        # 2. Grace window (83_601 .. 85_400)
        grace = billing.verify_offline_license(
            token,
            self.pub_pem,
            device_id="dev_flip5",
            now=84_500,
            last_seen_ts=82_000,
        )
        self.assertTrue(grace.valid)
        self.assertEqual(grace.status, "grace")
        self.assertTrue(grace.in_grace)

        # 3. Expired after grace (> 85_400)
        expired = billing.verify_offline_license(
            token,
            self.pub_pem,
            device_id="dev_flip5",
            now=85_401,
            last_seen_ts=84_500,
        )
        self.assertFalse(expired.valid)
        self.assertEqual(expired.status, "expired")
        self.assertFalse(expired.in_grace)

        # 4. Clock rollback against last_seen_ts beyond tolerance
        rollback_seen = billing.verify_offline_license(
            token,
            self.pub_pem,
            device_id="dev_flip5",
            now=81_000,
            last_seen_ts=82_000,
            max_clock_rollback_seconds=300,
        )
        self.assertFalse(rollback_seen.valid)
        self.assertEqual(rollback_seen.status, "clock_rollback")

        # Minor NTP jitter within tolerance is permitted
        jitter = billing.verify_offline_license(
            token,
            self.pub_pem,
            device_id="dev_flip5",
            now=81_800,
            last_seen_ts=82_000,
            max_clock_rollback_seconds=300,
        )
        self.assertTrue(jitter.valid)
        self.assertEqual(jitter.status, "valid")
        self.assertEqual(jitter.recommended_last_seen_ts, 82_000)

        # 5. Clock rolled back before issued_at/not_before
        rollback_issued = billing.verify_offline_license(
            token,
            self.pub_pem,
            device_id="dev_flip5",
            now=79_000,
            last_seen_ts=None,
            max_clock_rollback_seconds=300,
        )
        self.assertFalse(rollback_issued.valid)
        self.assertEqual(rollback_issued.status, "clock_rollback")

        # 6. Wrong device_id / wrong SKU
        wrong_dev = billing.verify_offline_license(
            token, self.pub_pem, device_id="other_dev", now=82_000
        )
        self.assertFalse(wrong_dev.valid)
        self.assertEqual(wrong_dev.status, "device_mismatch")

        wrong_sku = billing.verify_offline_license(
            token,
            self.pub_pem,
            device_id="dev_flip5",
            expected_sku="other_sku",
            now=82_000,
        )
        self.assertFalse(wrong_sku.valid)
        self.assertEqual(wrong_sku.status, "sku_mismatch")

        # 7. Wrong public key or tampered payload fails signature verification
        _, other_pub = billing.generate_ed25519_keypair()
        wrong_key = billing.verify_offline_license(
            token, other_pub, device_id="dev_flip5", now=82_000
        )
        self.assertFalse(wrong_key.valid)
        self.assertEqual(wrong_key.status, "invalid_signature")

        payload_b64, sig_b64 = token.split(".", 1)
        raw_payload = base64.urlsafe_b64decode(
            payload_b64 + "=" * (-len(payload_b64) % 4)
        )
        tampered = json.loads(raw_payload.decode("utf-8"))
        tampered["expires_at"] = 999_999_999
        tampered_b64 = (
            base64.urlsafe_b64encode(
                json.dumps(tampered, sort_keys=True, separators=(",", ":")).encode(
                    "utf-8"
                )
            )
            .rstrip(b"=")
            .decode("ascii")
        )
        tampered_check = billing.verify_offline_license(
            f"{tampered_b64}.{sig_b64}",
            self.pub_pem,
            device_id="dev_flip5",
            now=82_000,
        )
        self.assertFalse(tampered_check.valid)
        self.assertEqual(tampered_check.status, "invalid_signature")

    def test_cli_purchase_refund_status(self) -> None:
        cli_db = os.path.join(self._tmpdir.name, "cli_billing.sqlite3")

        def run_cli(*args: str) -> dict:
            buf = io.StringIO()
            with redirect_stdout(buf):
                rc = billing.main(["--db", cli_db, *args])
            self.assertEqual(rc, 0)
            return json.loads(buf.getvalue())

        init_out = run_cli("init")
        self.assertTrue(init_out["initialized"])
        self.assertEqual(init_out["summary"]["entitlements"], 0)

        buy_out = run_cli(
            "purchase",
            "--account-id",
            "acct_cli",
            "--sku",
            "flipdex_pro",
            "--purchase-id",
            "pur_cli_1",
            "--device-id",
            "dev_cli_1",
        )
        self.assertTrue(buy_out["webhook"]["applied"])
        self.assertEqual(buy_out["webhook"]["entitlement_status"], "active")
        self.assertEqual(buy_out["summary"]["active_entitlements"], 1)
        self.assertEqual(buy_out["summary"]["active_devices"], 1)

        status_active = run_cli("status", "--purchase-id", "pur_cli_1")
        self.assertEqual(status_active["entitlement"]["status"], "active")
        self.assertEqual(status_active["summary"]["active_entitlements"], 1)

        ref_out = run_cli("refund", "--purchase-id", "pur_cli_1")
        self.assertTrue(ref_out["webhook"]["applied"])
        self.assertEqual(ref_out["webhook"]["entitlement_status"], "refunded")
        self.assertEqual(ref_out["summary"]["refunded_entitlements"], 1)
        self.assertEqual(ref_out["summary"]["active_devices"], 0)
        self.assertEqual(ref_out["summary"]["revoked_devices"], 1)

        status_ref = run_cli("status", "--purchase-id", "pur_cli_1")
        self.assertEqual(status_ref["entitlement"]["status"], "refunded")


if __name__ == "__main__":
    unittest.main()
