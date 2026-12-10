package com.cinx.auth.token.application;

import com.nimbusds.jose.jwk.RSAKey;

import java.util.List;

/** The RSA key that signs access tokens, and the public keys the JWKS publishes (current, then previous). */
public interface SigningKeys {
    /** The current key pair; the private half never leaves auth. */
    RSAKey current();

    /** Public keys to publish and to verify with: the current key and, during a rotation, the previous one. */
    List<RSAKey> publicKeys();

    /** A stable secret for a purpose (for example hashing email codes), derived from the private key. */
    byte[] derive(String purpose);
}
