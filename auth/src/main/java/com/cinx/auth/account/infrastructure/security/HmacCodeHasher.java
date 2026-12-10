package com.cinx.auth.account.infrastructure.security;

import com.cinx.auth.account.application.port.CodeHasher;
import com.cinx.auth.account.domain.EmailCodePurpose;
import com.cinx.auth.token.application.SigningKeys;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.HexFormat;

/** HMAC-SHA256 keyed from the signing key, so codes pending during a key change simply expire. */
@Component
class HmacCodeHasher implements CodeHasher {
    private final byte[] key;

    HmacCodeHasher(SigningKeys keys) {
        this.key = keys.derive("email-code");
    }

    @Override
    public String hash(String accountId, EmailCodePurpose purpose, String code) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(
                    (accountId + "|" + purpose.name() + "|" + code).getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException failure) {
            throw new IllegalStateException(failure);
        }
    }
}
