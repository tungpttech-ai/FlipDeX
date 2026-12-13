import contextlib
import copy
from datetime import datetime, timezone
import io
import json
import os
from pathlib import Path
import stat
import tempfile
import unittest

try:
    import releases
except ImportError:
    from server import releases


class ReleasesTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name)
        self.priv_path = self.root / "keys" / "ed25519_private.pem"
        self.pub_path = self.root / "keys" / "ed25519_public.pem"
        self.key_info = releases.generate_keypair(self.priv_path, self.pub_path)
        self.private_key = releases.load_private_key(self.priv_path)
        self.public_key = releases.load_public_key(self.pub_path)

        self.artifact_path = self.root / "flipdex-0.3.0-internal.apk"
        self.artifact_path.write_bytes(b"fake-local-internal-apk-bytes-v3")
        self.artifact_meta = releases.compute_artifact_metadata(self.artifact_path)

    def _make_signed_manifest(self, **overrides):
        params = dict(
            version_code=3,
            version_name="0.3.0-internal.1",
            artifact=self.artifact_meta,
            channel="internal",
            rollout_percentage=50,
            rollout_salt="internal-v3",
            allowlisted_install_ids=["qa-flip5-01"],
            features={"hdmi_play_billing_handoff": True},
            notes="Internal test build",
        )
        params.update(overrides)
        payload = releases.build_payload(**params)
        return releases.sign_manifest(payload, self.private_key)

    def test_keygen_permissions_and_force(self):
        priv_mode = stat.S_IMODE(os.stat(self.priv_path).st_mode)
        self.assertEqual(priv_mode, 0o600)
        self.assertEqual(len(self.key_info["key_id"]), 16)

        with self.assertRaises(FileExistsError):
            releases.generate_keypair(self.priv_path, self.pub_path)

        regenerated = releases.generate_keypair(self.priv_path, self.pub_path, force=True)
        self.assertNotEqual(regenerated["key_id"], self.key_info["key_id"])

    def test_sign_and_verify_with_artifact(self):
        manifest = self._make_signed_manifest()
        verified = releases.verify_manifest(
            manifest,
            self.public_key,
            artifact_path=self.artifact_path,
        )
        self.assertEqual(verified["version_code"], 3)
        self.assertEqual(verified["revision"], 3)
        self.assertIn("expires_at", verified)
        self.assertEqual(verified["artifact"]["sha256"], self.artifact_meta["sha256"])

    def test_verify_rejects_tampered_payload_signature_wrong_key_and_artifact(self):
        manifest = self._make_signed_manifest()

        # Tampered payload field
        tampered = copy.deepcopy(manifest)
        tampered["payload"]["version_code"] = 99
        with self.assertRaises(releases.SignatureVerificationError):
            releases.verify_manifest(tampered, self.public_key)

        # Tampered signature bytes
        bad_sig = copy.deepcopy(manifest)
        bad_sig["signature"]["value"] = "A" * 86 + "=="
        with self.assertRaises(releases.SignatureVerificationError):
            releases.verify_manifest(bad_sig, self.public_key)

        # Wrong public key
        other_priv = self.root / "other_priv.pem"
        other_pub = self.root / "other_pub.pem"
        releases.generate_keypair(other_priv, other_pub)
        with self.assertRaises(releases.SignatureVerificationError):
            releases.verify_manifest(manifest, releases.load_public_key(other_pub))

        # Tampered artifact file
        self.artifact_path.write_bytes(b"corrupted-bytes")
        with self.assertRaises(releases.ArtifactMismatchError):
            releases.verify_manifest(manifest, self.public_key, artifact_path=self.artifact_path)

    def test_rollback_prevention_and_state_file(self):
        v3 = self._make_signed_manifest(version_code=3, version_name="0.3.0")
        v4 = self._make_signed_manifest(version_code=4, version_name="0.4.0")

        releases.check_rollback(v3, current_version_code=2)
        with self.assertRaises(releases.RollbackError):
            releases.check_rollback(v3, current_version_code=4)
        with self.assertRaises(releases.RollbackError):
            releases.check_rollback(v3, current_version_code=3)
        releases.check_rollback(v3, current_version_code=3, allow_same=True)

        state_file = self.root / "state" / "rollback.json"
        self.assertEqual(
            releases.check_and_update_rollback_state(v4, state_file, update=True),
            4,
        )
        with self.assertRaises(releases.RollbackError):
            releases.check_and_update_rollback_state(v3, state_file, update=True)
        with self.assertRaises(releases.RollbackError):
            releases.check_and_update_rollback_state(v4, state_file, update=False)
        self.assertEqual(
            releases.check_and_update_rollback_state(v4, state_file, allow_same=True, update=False),
            4,
        )

    def test_signed_expires_at_and_injectable_clock(self):
        old_manifest = self._make_signed_manifest(
            released_at="2025-01-01T00:00:00Z",
        )
        self.assertEqual(old_manifest["payload"]["expires_at"], "2025-01-31T00:00:00Z")

        # Expired against real clock
        with self.assertRaises(releases.ManifestExpiredError):
            releases.verify_manifest(old_manifest, self.public_key)

        # Valid with injectable clock (datetime, ISO string, callable)
        valid_dt = datetime(2025, 1, 15, 12, 0, 0, tzinfo=timezone.utc)
        verified = releases.verify_manifest(old_manifest, self.public_key, now=valid_dt)
        self.assertEqual(verified["expires_at"], "2025-01-31T00:00:00Z")
        releases.verify_manifest(old_manifest, self.public_key, now="2025-01-30T23:59:59Z")
        releases.verify_manifest(old_manifest, self.public_key, now=lambda: valid_dt)

        # Expired at exact boundary and after
        with self.assertRaises(releases.ManifestExpiredError):
            releases.verify_manifest(old_manifest, self.public_key, now="2025-01-31T00:00:00Z")

        # Tampered expires_at breaks Ed25519 signature
        tampered = copy.deepcopy(old_manifest)
        tampered["payload"]["expires_at"] = "2099-01-01T00:00:00Z"
        with self.assertRaises(releases.SignatureVerificationError):
            releases.verify_manifest(tampered, self.public_key, now=valid_dt)

        # expires_at must be strictly after released_at
        with self.assertRaises(releases.ManifestValidationError):
            self._make_signed_manifest(
                released_at="2026-01-10T00:00:00Z",
                expires_at="2026-01-10T00:00:00Z",
            )

    def test_signed_revision_validation_and_tampering(self):
        default_rev = self._make_signed_manifest(version_code=7)
        self.assertEqual(default_rev["payload"]["revision"], 7)

        explicit_rev = self._make_signed_manifest(version_code=7, revision=12)
        verified = releases.verify_manifest(explicit_rev, self.public_key)
        self.assertEqual(verified["revision"], 12)

        for bad_rev in (0, -1, True):
            with self.assertRaises(releases.ManifestValidationError):
                self._make_signed_manifest(version_code=7, revision=bad_rev)

        tampered = copy.deepcopy(explicit_rev)
        tampered["payload"]["revision"] = 13
        with self.assertRaises(releases.SignatureVerificationError):
            releases.verify_manifest(tampered, self.public_key)

    def test_state_revision_monotonicity_payload_digest_and_same_version_rollout(self):
        state_file = self.root / "state" / "rollout_state.json"

        v4_r4 = self._make_signed_manifest(
            version_code=4,
            version_name="0.4.0",
            revision=4,
            rollout_percentage=10,
            notes="10% canary",
        )
        self.assertEqual(
            releases.check_and_update_rollback_state(v4_r4, state_file, update=True),
            4,
        )

        # Same version staged rollout progression via higher revision (allowed without allow_same)
        v4_r5 = self._make_signed_manifest(
            version_code=4,
            version_name="0.4.0",
            revision=5,
            rollout_percentage=50,
            notes="50% rollout",
        )
        self.assertEqual(
            releases.check_and_update_rollback_state(v4_r5, state_file, update=True),
            4,
        )

        # Same version emergency halt via higher revision
        v4_r6_halted = self._make_signed_manifest(
            version_code=4,
            version_name="0.4.0",
            revision=6,
            rollout_percentage=0,
            allowlisted_install_ids=["qa-flip5-01"],
            notes="halted",
        )
        self.assertEqual(
            releases.check_and_update_rollback_state(v4_r6_halted, state_file, update=True),
            4,
        )

        # Stale revision rejected even with higher version_code and allow_same=True
        v5_stale = self._make_signed_manifest(
            version_code=5,
            version_name="0.5.0",
            revision=5,
        )
        with self.assertRaises(releases.RollbackError):
            releases.check_and_update_rollback_state(
                v5_stale, state_file, allow_same=True, update=True
            )

        # Same revision with different payload rejected even with allow_same=True
        v4_r6_different = self._make_signed_manifest(
            version_code=4,
            version_name="0.4.0",
            revision=6,
            rollout_percentage=100,
            notes="mutated same revision",
        )
        with self.assertRaises(releases.RollbackError):
            releases.check_and_update_rollback_state(
                v4_r6_different, state_file, allow_same=True, update=False
            )

        # Exact same revision + identical payload allowed only with allow_same=True
        with self.assertRaises(releases.RollbackError):
            releases.check_and_update_rollback_state(
                v4_r6_halted, state_file, allow_same=False, update=False
            )
        self.assertEqual(
            releases.check_and_update_rollback_state(
                v4_r6_halted, state_file, allow_same=True, update=False
            ),
            4,
        )

        # Legacy state file format (plain integer version_code) remains readable
        legacy_state = self.root / "state" / "legacy.json"
        legacy_state.parent.mkdir(parents=True, exist_ok=True)
        legacy_state.write_text(json.dumps({"versions": {"dev.flipdex:internal": 4}}), encoding="utf-8")
        self.assertEqual(
            releases.check_and_update_rollback_state(v4_r5, legacy_state, update=True),
            4,
        )

    def test_staged_rollout_determinism_monotonicity_and_allowlist(self):
        halted = self._make_signed_manifest(
            rollout_percentage=0,
            allowlisted_install_ids=["qa-flip5-01"],
        )
        # 0% rollout halts everyone, including allowlisted devices
        d_allow_halted = releases.evaluate_rollout(halted, "qa-flip5-01")
        self.assertFalse(d_allow_halted.eligible)
        self.assertEqual(d_allow_halted.reason, "halted")
        self.assertEqual(
            releases.resolve_features(halted, eligible=d_allow_halted.eligible),
            releases.OFFLINE_FEATURE_DEFAULTS,
        )

        d_other = releases.evaluate_rollout(halted, "device-regular-1")
        self.assertFalse(d_other.eligible)
        self.assertEqual(d_other.reason, "halted")

        # Allowlist applies when rollout percentage > 0
        partial = self._make_signed_manifest(
            rollout_percentage=1,
            allowlisted_install_ids=["qa-flip5-01"],
        )
        d_allow = releases.evaluate_rollout(partial, "qa-flip5-01")
        self.assertTrue(d_allow.eligible)
        self.assertEqual(d_allow.reason, "allowlisted")

        full = self._make_signed_manifest(rollout_percentage=100, allowlisted_install_ids=[])
        self.assertTrue(releases.evaluate_rollout(full, "device-regular-1").eligible)

        # Deterministic and monotonic as percentage increases
        m10 = self._make_signed_manifest(rollout_percentage=10, rollout_salt="s1", allowlisted_install_ids=[])
        m50 = self._make_signed_manifest(rollout_percentage=50, rollout_salt="s1", allowlisted_install_ids=[])
        m100 = self._make_signed_manifest(rollout_percentage=100, rollout_salt="s1", allowlisted_install_ids=[])

        eligible_at_50 = 0
        for idx in range(200):
            install_id = f"install-{idx:04d}"
            r10_a = releases.evaluate_rollout(m10, install_id)
            r10_b = releases.evaluate_rollout(m10, install_id)
            self.assertEqual(r10_a, r10_b)

            r50 = releases.evaluate_rollout(m50, install_id)
            r100 = releases.evaluate_rollout(m100, install_id)
            self.assertEqual(r10_a.bucket, r50.bucket)
            if r10_a.eligible:
                self.assertTrue(r50.eligible)
            if r50.eligible:
                eligible_at_50 += 1
                self.assertTrue(r100.eligible)
            self.assertTrue(r100.eligible)

        self.assertGreater(eligible_at_50, 60)
        self.assertLess(eligible_at_50, 140)

    def test_feature_allowlist_and_offline_defaults(self):
        offline = releases.resolve_features(None)
        self.assertEqual(offline, releases.OFFLINE_FEATURE_DEFAULTS)
        self.assertTrue(offline["dex_virtual_display"])
        self.assertFalse(offline["crash_reporting"])

        manifest = self._make_signed_manifest(
            features={"hdmi_play_billing_handoff": True, "cover_launcher": False}
        )
        # Ineligible device falls back to offline defaults
        self.assertEqual(
            releases.resolve_features(manifest, eligible=False),
            releases.OFFLINE_FEATURE_DEFAULTS,
        )
        # Eligible device gets allowlisted overrides
        effective = releases.resolve_features(manifest, eligible=True)
        self.assertTrue(effective["hdmi_play_billing_handoff"])
        self.assertFalse(effective["cover_launcher"])
        self.assertTrue(effective["dex_virtual_display"])

        # Unknown feature rejected
        with self.assertRaises(releases.ManifestValidationError):
            self._make_signed_manifest(features={"unknown_feature": True})

        # Non-boolean feature value rejected
        with self.assertRaises(releases.ManifestValidationError):
            self._make_signed_manifest(features={"crash_reporting": 1})

    def _run_cli(self, argv):
        out = io.StringIO()
        err = io.StringIO()
        with contextlib.redirect_stdout(out), contextlib.redirect_stderr(err):
            code = releases.main(argv)
        return code, out.getvalue(), err.getvalue()

    def test_cli_end_to_end(self):
        cli_priv = self.root / "cli_keys" / "priv.pem"
        cli_pub = self.root / "cli_keys" / "pub.pem"
        manifest_path = self.root / "manifest.json"
        state_path = self.root / "state.json"

        code, out, err = self._run_cli([
            "keygen",
            "--private-key", str(cli_priv),
            "--public-key", str(cli_pub),
        ])
        self.assertEqual(code, 0, err)
        self.assertIn("key_id", json.loads(out))

        code, out, err = self._run_cli([
            "sign",
            "--private-key", str(cli_priv),
            "--output", str(manifest_path),
            "--version-code", "10",
            "--version-name", "0.3.0-internal.2",
            "--artifact", str(self.artifact_path),
            "--rollout-percent", "1",
            "--allow-install", "qa-1",
            "--feature", "hdmi_play_billing_handoff=true",
        ])
        self.assertEqual(code, 0, err)
        self.assertTrue(manifest_path.is_file())

        code, out, err = self._run_cli([
            "verify",
            "--public-key", str(cli_pub),
            "--manifest", str(manifest_path),
            "--artifact", str(self.artifact_path),
            "--state", str(state_path),
            "--update-state",
        ])
        self.assertEqual(code, 0, err)
        verify_data = json.loads(out)
        self.assertTrue(verify_data["verified"])
        self.assertEqual(verify_data["revision"], 10)
        self.assertIn("expires_at", verify_data)

        # Re-verifying same version without --allow-same-version fails rollback check
        code, _, err = self._run_cli([
            "verify",
            "--public-key", str(cli_pub),
            "--manifest", str(manifest_path),
            "--state", str(state_path),
        ])
        self.assertEqual(code, 1)
        self.assertIn("replay rejected", err)

        # Evaluate allowlisted install ID when rollout > 0
        code, out, err = self._run_cli([
            "evaluate",
            "--public-key", str(cli_pub),
            "--manifest", str(manifest_path),
            "--install-id", "qa-1",
            "--current-version-code", "9",
        ])
        self.assertEqual(code, 0, err)
        data = json.loads(out)
        self.assertTrue(data["rollout"]["eligible"])
        self.assertTrue(data["features"]["hdmi_play_billing_handoff"])

        # Same-version halt via higher revision (11) halts even allowlisted qa-1
        halted_manifest_path = self.root / "manifest_halted.json"
        code, _, err = self._run_cli([
            "sign",
            "--private-key", str(cli_priv),
            "--output", str(halted_manifest_path),
            "--version-code", "10",
            "--revision", "11",
            "--version-name", "0.3.0-internal.2",
            "--artifact", str(self.artifact_path),
            "--rollout-percent", "0",
            "--allow-install", "qa-1",
            "--feature", "hdmi_play_billing_handoff=true",
        ])
        self.assertEqual(code, 0, err)

        code, out, err = self._run_cli([
            "verify",
            "--public-key", str(cli_pub),
            "--manifest", str(halted_manifest_path),
            "--state", str(state_path),
            "--update-state",
        ])
        self.assertEqual(code, 0, err)
        self.assertEqual(json.loads(out)["revision"], 11)

        code, out, err = self._run_cli([
            "evaluate",
            "--public-key", str(cli_pub),
            "--manifest", str(halted_manifest_path),
            "--install-id", "qa-1",
        ])
        self.assertEqual(code, 0, err)
        halted_data = json.loads(out)
        self.assertFalse(halted_data["rollout"]["eligible"])
        self.assertEqual(halted_data["rollout"]["reason"], "halted")
        self.assertEqual(halted_data["features"], releases.OFFLINE_FEATURE_DEFAULTS)

        # CLI expiry check with --now
        old_manifest_path = self.root / "manifest_old.json"
        code, _, err = self._run_cli([
            "sign",
            "--private-key", str(cli_priv),
            "--output", str(old_manifest_path),
            "--version-code", "12",
            "--version-name", "0.3.0-internal.3",
            "--released-at", "2025-01-01T00:00:00Z",
            "--artifact", str(self.artifact_path),
        ])
        self.assertEqual(code, 0, err)
        code, _, err = self._run_cli([
            "verify",
            "--public-key", str(cli_pub),
            "--manifest", str(old_manifest_path),
        ])
        self.assertEqual(code, 1)
        self.assertIn("expired", err)
        code, _, err = self._run_cli([
            "verify",
            "--public-key", str(cli_pub),
            "--manifest", str(old_manifest_path),
            "--now", "2025-01-15T00:00:00Z",
        ])
        self.assertEqual(code, 0, err)

        # Evaluate offline mode
        code, out, err = self._run_cli(["evaluate", "--offline"])
        self.assertEqual(code, 0, err)
        offline_data = json.loads(out)
        self.assertEqual(offline_data["mode"], "offline")
        self.assertEqual(offline_data["features"], releases.OFFLINE_FEATURE_DEFAULTS)

        # Print offline defaults
        code, out, err = self._run_cli(["offline-defaults"])
        self.assertEqual(code, 0, err)
        self.assertEqual(json.loads(out), releases.OFFLINE_FEATURE_DEFAULTS)


if __name__ == "__main__":
    unittest.main()
