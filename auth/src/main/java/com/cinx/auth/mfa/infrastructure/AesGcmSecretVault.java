package com.cinx.auth.mfa.infrastructure;

import com.cinx.auth.mfa.application.SecretVault;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;

/** AES-256-GCM for secrets (random 12-byte IV prepended), HMAC-SHA256 for recovery codes, one key for both. */
public final class AesGcmSecretVault implements SecretVault {
    private static final SecureRandom RANDOM = new SecureRandom();

    private final byte[] key;

    public AesGcmSecretVault(byte[] key) {
        if (key == null || key.length != 32) throw new IllegalArgumentException("AUTH_TOTP_KEY must be 32 bytes, base64 encoded");
        this.key = key.clone();
    }

    public static AesGcmSecretVault fromBase64(String base64) {
        try {
            return new AesGcmSecretVault(Base64.getDecoder().decode(base64.strip()));
        } catch (IllegalArgumentException failure) {
            throw new IllegalStateException("AUTH_TOTP_KEY must be 32 bytes, base64 encoded", failure);
        }
    }

    public static AesGcmSecretVault random() {
        byte[] key = new byte[32];
        RANDOM.nextBytes(key);
        return new AesGcmSecretVault(key);
    }

    @Override
    public String encrypt(byte[] secret) {
        try {
            byte[] iv = new byte[12];
            RANDOM.nextBytes(iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, iv));
            byte[] encrypted = cipher.doFinal(secret);
            byte[] out = new byte[iv.length + encrypted.length];
            System.arraycopy(iv, 0, out, 0, iv.length);
            System.arraycopy(encrypted, 0, out, iv.length, encrypted.length);
            return Base64.getEncoder().encodeToString(out);
        } catch (GeneralSecurityException failure) {
            throw new IllegalStateException(failure);
        }
    }

    @Override
    public byte[] decrypt(String ciphertext) {
        try {
            byte[] in = Base64.getDecoder().decode(ciphertext);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, in, 0, 12));
            return cipher.doFinal(in, 12, in.length - 12);
        } catch (GeneralSecurityException | IllegalArgumentException failure) {
            throw new IllegalStateException("Cannot decrypt the TOTP secret; is AUTH_TOTP_KEY the key it was stored with?", failure);
        }
    }

    @Override
    public String hash(String accountId, String value) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(("recovery|" + accountId + "|" + value).getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException failure) {
            throw new IllegalStateException(failure);
        }
    }
}
