"""Sign and verify round trip for attest.py: a valid status verifies, any tampering does not."""
import importlib.util
import sys
import unittest
from pathlib import Path

try:
    from cryptography.hazmat.primitives import serialization
    from cryptography.hazmat.primitives.asymmetric.ed25519 import Ed25519PrivateKey
except ImportError:  # pragma: no cover
    print("SKIP: cryptography is not installed")
    sys.exit(0)

spec = importlib.util.spec_from_file_location("attest", Path(__file__).with_name("attest.py"))
attest = importlib.util.module_from_spec(spec)
spec.loader.exec_module(attest)

SHA = "4e64c7d" + "0" * 33


class SignVerify(unittest.TestCase):
    def setUp(self):
        self.key = Ed25519PrivateKey.generate()
        self.pub = self.key.public_key().public_bytes(serialization.Encoding.Raw,
                                                      serialization.PublicFormat.Raw)
        self.desc = attest.sign(self.key, SHA, "success", "353 passed, 0 failed, 5 skipped")

    def test_fits_github_limit(self):
        self.assertLessEqual(len(self.desc), 140)

    def test_valid_status_verifies(self):
        self.assertTrue(attest.verify(self.pub, SHA, "success", self.desc))

    def test_state_flip_rejected(self):
        bad = attest.sign(self.key, SHA, "failure", "353 passed, 1 failed, 5 skipped")
        self.assertFalse(attest.verify(self.pub, SHA, "success", bad))

    def test_other_commit_rejected(self):
        self.assertFalse(attest.verify(self.pub, "f" * 40, "success", self.desc))

    def test_edited_summary_rejected(self):
        self.assertFalse(attest.verify(self.pub, SHA, "success", self.desc.replace("0 failed", "0 failed ")))

    def test_other_key_rejected(self):
        other = Ed25519PrivateKey.generate().public_key().public_bytes(
            serialization.Encoding.Raw, serialization.PublicFormat.Raw)
        self.assertFalse(attest.verify(other, SHA, "success", self.desc))

    def test_unsigned_rejected(self):
        self.assertFalse(attest.verify(self.pub, SHA, "success", "353 passed, 0 failed, 5 skipped"))


if __name__ == "__main__":
    unittest.main()
