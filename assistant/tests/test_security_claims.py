import unittest


NOW = 1_800_000_000.0


def mfa_payload(**overrides):
    payload = {"acr": "urn:cinx:loa:2", "amr": ["pwd", "otp"], "auth_time": NOW - 60}
    payload.update(overrides)
    return payload


class MfaSatisfiedTest(unittest.TestCase):
    """Same rules as CinxMfaVerifier: ACR urn:cinx:loa:2, an otp/hwk/webauthn method, sign-in within 900 s."""

    def test_accepts_step_up_token_signed_in_recently(self):
        from cinx_auth.claims import mfa_satisfied

        self.assertTrue(mfa_satisfied(mfa_payload(), NOW))

    def test_rejects_wrong_acr(self):
        from cinx_auth.claims import mfa_satisfied

        self.assertFalse(mfa_satisfied(mfa_payload(acr="1"), NOW))

    def test_rejects_password_only_methods(self):
        from cinx_auth.claims import mfa_satisfied

        self.assertFalse(mfa_satisfied(mfa_payload(amr=["pwd"]), NOW))
        # "mfa" is not in the Java verifier's approved set either.
        self.assertFalse(mfa_satisfied(mfa_payload(amr=["mfa"]), NOW))

    def test_sign_in_age_boundary_is_900_seconds_inclusive(self):
        from cinx_auth.claims import mfa_satisfied

        # NOW - 900 is exactly MAX_AGE old: still accepted, as !authTime.isBefore(now - 15 min) in Java.
        self.assertTrue(mfa_satisfied(mfa_payload(auth_time=NOW - 900), NOW))
        self.assertFalse(mfa_satisfied(mfa_payload(auth_time=NOW - 901), NOW))

    def test_rejects_sign_in_in_the_future_or_missing(self):
        from cinx_auth.claims import mfa_satisfied

        self.assertFalse(mfa_satisfied(mfa_payload(auth_time=NOW + 1), NOW))
        payload = mfa_payload()
        del payload["auth_time"]
        self.assertFalse(mfa_satisfied(payload, NOW))

    def test_single_string_amr_counts(self):
        from cinx_auth.claims import mfa_satisfied

        self.assertTrue(mfa_satisfied(mfa_payload(amr="webauthn"), NOW))


USER = {"sub": "u1", "client_id": "web", "sid": "s1", "iat": NOW}
SERVICE = {"sub": "cinx-learning-service", "client_id": "cinx-learning-service", "iat": NOW}


class TokenKindTest(unittest.TestCase):
    """A user token carries ``sid``; a service token has ``sub == client_id`` and no ``sid``."""

    def test_user_and_service_are_told_apart(self):
        from cinx_auth.claims import is_service_token, is_user_token

        self.assertTrue(is_user_token(USER))
        self.assertFalse(is_service_token(USER))
        self.assertTrue(is_service_token(SERVICE))
        self.assertFalse(is_user_token(SERVICE))
        self.assertFalse(is_service_token({**SERVICE, "sub": "someone-else"}))

    def test_rejects_service_token_and_bad_issued_at(self):
        from cinx_auth.claims import AuthorizationClaimError, validate_authorization_claims

        for payload in (SERVICE, {**USER, "iat": "x"}, {"sub": "u1", "client_id": "web", "sid": "s1"}):
            with self.subTest(payload=payload), self.assertRaises(AuthorizationClaimError):
                validate_authorization_claims(payload)
        validate_authorization_claims(USER)

    def test_user_from_payload_uses_sub_and_reads_roles(self):
        from app.security.auth import user_from_payload

        caller = user_from_payload("t", {"sub": "s1", "roles": ["LEARNER"], "entitlements": ["a", " ", 3]})
        self.assertEqual(caller.user_id, "s1")
        self.assertEqual(caller.roles, frozenset({"LEARNER"}))
        self.assertEqual(caller.permissions, frozenset({"a"}))
        self.assertFalse(caller.mfa)


class AccessTokenTypeTest(unittest.TestCase):
    def token(self, typ):
        import jwt

        return jwt.encode({"sub": "u1"}, "k" * 32, algorithm="HS256", headers={"typ": typ})

    def test_accepts_at_jwt(self):
        from cinx_auth.claims import require_access_token_type

        require_access_token_type(self.token("at+jwt"))
        require_access_token_type(self.token("AT+JWT"))

    def test_rejects_other_types(self):
        import jwt

        from cinx_auth.claims import require_access_token_type

        for typ in ("JWT", "id+jwt", ""):
            with self.subTest(typ=typ), self.assertRaises(jwt.InvalidTokenError):
                require_access_token_type(self.token(typ))

    def test_decode_user_token_rejects_wrong_typ_before_fetching_keys(self):
        import jwt

        from app.security.auth import decode_user_token

        with self.assertRaises(jwt.InvalidTokenError):
            decode_user_token(self.token("JWT"))


if __name__ == "__main__":
    unittest.main()
