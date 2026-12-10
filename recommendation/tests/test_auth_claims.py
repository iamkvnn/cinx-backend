import unittest

import jwt

from cinx_auth.claims import (
    AuthorizationClaimError,
    is_user_token,
    require_access_token_type,
    validate_authorization_claims,
)

USER = {"sub": "u1", "client_id": "web", "sid": "s1", "iat": 100}
SERVICE = {"sub": "cinx-learning-service", "client_id": "cinx-learning-service", "iat": 100}


def token_with_typ(typ):
    return jwt.encode({"sub": "u1"}, "k" * 32, algorithm="HS256", headers={"typ": typ})


class AuthorizationClaimValidationTest(unittest.TestCase):
    def test_rejects_service_token_and_bad_issued_at(self):
        for payload in (SERVICE, {**USER, "iat": "bad"}, {"sub": "u1", "client_id": "web", "sid": "s1"}):
            with self.subTest(payload=payload), self.assertRaises(AuthorizationClaimError):
                validate_authorization_claims(payload)

    def test_accepts_user_token(self):
        validate_authorization_claims(USER)

    def test_user_token_is_the_one_with_sid(self):
        self.assertTrue(is_user_token(USER))
        self.assertFalse(is_user_token(SERVICE))


class AccessTokenTypeTest(unittest.TestCase):
    def test_accepts_at_jwt(self):
        require_access_token_type(token_with_typ("at+jwt"))

    def test_rejects_other_types(self):
        for typ in ("JWT", "id+jwt"):
            with self.subTest(typ=typ), self.assertRaises(jwt.InvalidTokenError):
                require_access_token_type(token_with_typ(typ))


if __name__ == "__main__":
    unittest.main()
