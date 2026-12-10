"""Sealing of API keys at rest: AES-256-GCM under a key kept outside the database.

The stored text is `v1:` + base64(IV || ciphertext || tag). The owner and the provider are bound in as associated
data, so a ciphertext copied onto another row does not open. `v1` names the key, so a later key can be added
without losing what the old one sealed.
"""

import base64
import os

from cryptography.exceptions import InvalidTag
from cryptography.hazmat.primitives.ciphers.aead import AESGCM

from app.core.config import settings
from app.core.problem import ProblemDetailException

_VERSION = "v1"
_IV_BYTES = 12


class VaultError(Exception):
    """The stored key cannot be opened: the vault key changed, or the row was tampered with."""


class Vault:
    def __init__(self, key_b64: str | None = None):
        self._key_b64 = settings.ASSISTANT_VAULT_KEY if key_b64 is None else key_b64

    @property
    def configured(self) -> bool:
        return bool(self._key_b64)

    def _cipher(self) -> AESGCM:
        if not self._key_b64:
            raise ProblemDetailException(503, "MODEL_KEYS_UNAVAILABLE", "Storing API keys is not set up on this server")
        key = base64.b64decode(self._key_b64)
        if len(key) != 32:
            raise ProblemDetailException(503, "MODEL_KEYS_UNAVAILABLE", "The vault key must be 32 bytes")
        return AESGCM(key)

    def seal(self, secret: str, owner: str, provider: str) -> str:
        iv = os.urandom(_IV_BYTES)
        sealed = self._cipher().encrypt(iv, secret.encode(), _aad(owner, provider))
        return f"{_VERSION}:{base64.b64encode(iv + sealed).decode()}"

    def open(self, stored: str, owner: str, provider: str) -> str:
        version, _, body = stored.partition(":")
        if version != _VERSION or not body:
            raise VaultError("unknown vault version")
        raw = base64.b64decode(body)
        try:
            return self._cipher().decrypt(raw[:_IV_BYTES], raw[_IV_BYTES:], _aad(owner, provider)).decode()
        except InvalidTag as exc:
            raise VaultError("the stored key does not open") from exc


def _aad(owner: str, provider: str) -> bytes:
    return f"{owner}|{provider}".encode()


def last4(secret: str) -> str:
    return secret[-4:]
