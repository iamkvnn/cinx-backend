package com.cinx.auth.token.infrastructure;

import com.cinx.auth.token.application.SigningKeys;
import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.jwk.KeyUse;
import com.nimbusds.jose.jwk.RSAKey;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.interfaces.RSAPrivateCrtKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.RSAPublicKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;
import java.util.List;
import java.util.UUID;

/** Loads the signing key from a PKCS#8 PEM file, or generates a throwaway one where the caller allows it. */
public final class FileSigningKeys implements SigningKeys {
    private static final Logger LOG = LoggerFactory.getLogger(FileSigningKeys.class);

    private final RSAKey current;
    private final RSAKey previous;

    private FileSigningKeys(RSAKey current, RSAKey previous) {
        this.current = current;
        this.previous = previous;
    }

    /**
     * @param keyPath          PKCS#8 PEM private key; blank means generate one in memory when {@code allowGenerated}
     * @param keyId            the kid; blank derives the RFC 7638 thumbprint
     * @param previousPublicPath optional X.509 PEM public key still published during a rotation
     * @param previousKeyId    the kid of the previous key; blank derives its thumbprint
     */
    public static FileSigningKeys load(String keyPath, String keyId, String previousPublicPath, String previousKeyId,
                                       boolean allowGenerated) {
        try {
            RSAKey current;
            if (keyPath == null || keyPath.isBlank()) {
                if (!allowGenerated) {
                    throw new IllegalStateException("AUTH_SIGNING_KEY_PATH is required outside the local and test profiles");
                }
                LOG.warn("No signing key configured: generated an in-memory RSA key. Tokens stop verifying on restart.");
                KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
                generator.initialize(2048);
                var pair = generator.generateKeyPair();
                current = build((RSAPublicKey) pair.getPublic(), (RSAPrivateCrtKey) pair.getPrivate(),
                        blank(keyId) ? "local-" + UUID.randomUUID() : keyId);
            } else {
                RSAPrivateCrtKey privateKey = (RSAPrivateCrtKey) KeyFactory.getInstance("RSA")
                        .generatePrivate(new PKCS8EncodedKeySpec(pem(Path.of(keyPath))));
                RSAPublicKey publicKey = (RSAPublicKey) KeyFactory.getInstance("RSA")
                        .generatePublic(new RSAPublicKeySpec(privateKey.getModulus(), privateKey.getPublicExponent()));
                current = build(publicKey, privateKey, keyId);
            }
            RSAKey previous = null;
            if (!blank(previousPublicPath)) {
                RSAPublicKey publicKey = (RSAPublicKey) KeyFactory.getInstance("RSA")
                        .generatePublic(new X509EncodedKeySpec(pem(Path.of(previousPublicPath))));
                previous = build(publicKey, null, previousKeyId).toPublicJWK();
            }
            return new FileSigningKeys(current, previous);
        } catch (IOException | GeneralSecurityException | JOSEException failure) {
            throw new IllegalStateException("Cannot load the auth signing key", failure);
        }
    }

    private static RSAKey build(RSAPublicKey publicKey, RSAPrivateCrtKey privateKey, String keyId) throws JOSEException {
        RSAKey.Builder builder = new RSAKey.Builder(publicKey).keyUse(KeyUse.SIGNATURE).algorithm(JWSAlgorithm.RS256);
        if (privateKey != null) builder.privateKey(privateKey);
        if (blank(keyId)) {
            builder.keyID(new RSAKey.Builder(publicKey).build().computeThumbprint().toString());
        } else {
            builder.keyID(keyId);
        }
        return builder.build();
    }

    private static byte[] pem(Path path) throws IOException {
        String text = Files.readString(path, StandardCharsets.US_ASCII);
        return Base64.getMimeDecoder().decode(text.replaceAll("-----[A-Z ]+-----", "").replaceAll("\\s", ""));
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }

    @Override
    public RSAKey current() {
        return current;
    }

    @Override
    public List<RSAKey> publicKeys() {
        RSAKey currentPublic = current.toPublicJWK();
        return previous == null ? List.of(currentPublic) : List.of(currentPublic, previous);
    }

    @Override
    public byte[] derive(String purpose) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            digest.update(purpose.getBytes(StandardCharsets.UTF_8));
            digest.update((byte) 0);
            digest.update(current.toRSAPrivateKey().getEncoded());
            return digest.digest();
        } catch (GeneralSecurityException | JOSEException failure) {
            throw new IllegalStateException(failure);
        }
    }
}
