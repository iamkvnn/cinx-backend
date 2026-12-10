import unittest

from tests import support


class VaultTest(unittest.TestCase):
    def vault(self, key=support.VAULT_KEY):
        from app.models.vault import Vault

        return Vault(key)

    def test_a_sealed_key_opens_for_its_owner_and_provider_only(self):
        from app.models.vault import VaultError

        vault = self.vault()
        sealed = vault.seal("sk-ant-secret-1234", "u1", "anthropic")
        self.assertNotIn("sk-ant-secret-1234", sealed)
        self.assertTrue(sealed.startswith("v1:"))
        self.assertEqual(vault.open(sealed, "u1", "anthropic"), "sk-ant-secret-1234")
        # copied onto another user's row, or another provider's, it does not open
        with self.assertRaises(VaultError):
            vault.open(sealed, "u2", "anthropic")
        with self.assertRaises(VaultError):
            vault.open(sealed, "u1", "openai")

    def test_the_same_key_seals_differently_each_time(self):
        vault = self.vault()
        self.assertNotEqual(vault.seal("k-12345678", "u1", "openai"), vault.seal("k-12345678", "u1", "openai"))

    def test_another_vault_key_does_not_open_it(self):
        import base64

        from app.models.vault import VaultError

        sealed = self.vault().seal("k-12345678", "u1", "openai")
        other = self.vault(base64.b64encode(b"x" * 32).decode())
        with self.assertRaises(VaultError):
            other.open(sealed, "u1", "openai")

    def test_without_a_vault_key_nothing_is_stored(self):
        from app.core.problem import ProblemDetailException

        vault = self.vault("")
        self.assertFalse(vault.configured)
        with self.assertRaises(ProblemDetailException) as raised:
            vault.seal("k-12345678", "u1", "openai")
        self.assertEqual((raised.exception.status, raised.exception.code), (503, "MODEL_KEYS_UNAVAILABLE"))
