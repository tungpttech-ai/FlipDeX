import contextlib
import copy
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

    def test_staged_rollout_determinism_monotonicity_and_allowlist(self):
        halted = self._make_signed_manifest(
            rollout_percentage=0,
            allowlisted_install_ids=["qa-flip5-01"],
        )
        d_allow = releases.evaluate_rollout(halted, "qa-flip5-01")
        self.assertTrue(d_allow.eligible)
        self.assertEqual(d_allow.reason, "allowlisted")

        d_other = releases.evaluate_rollout(halted, "device-regular-1")
        self.assertFalse(d_other.eligible)
        self.assertEqual(d_other.reason, "halted")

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
            "--rollout-percent", "0",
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
        self.assertTrue(json.loads(out)["verified"])

        # Re-verifying same version without --allow-same-version fails rollback check
        code, _, err = self._run_cli([
            "verify",
            "--public-key", str(cli_pub),
            "--manifest", str(manifest_path),
            "--state", str(state_path),
        ])
        self.assertEqual(code, 1)
        self.assertIn("replay rejected", err)

        # Evaluate allowlisted install ID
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
