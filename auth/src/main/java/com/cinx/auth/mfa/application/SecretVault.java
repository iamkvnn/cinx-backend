package com.cinx.auth.mfa.application;

/** Port: protects TOTP secrets at rest and hashes recovery codes, under a key separate from the signing key. */
public interface SecretVault {
    String encrypt(byte[] secret);

    byte[] decrypt(String ciphertext);

    /** Keyed hash for a recovery code, so a leaked table cannot be brute-forced offline. */
    String hash(String accountId, String value);
}
