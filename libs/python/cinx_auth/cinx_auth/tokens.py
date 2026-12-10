"""Decoding a CINX access token against auth's signing keys."""

import jwt

from cinx_auth.claims import AuthorizationClaimError, require_access_token_type, validate_authorization_claims

USER_TOKEN_REQUIRED = ("exp", "iat", "iss", "aud", "sub", "client_id")
SERVICE_TOKEN_REQUIRED = ("exp", "iss", "aud", "sub", "client_id")


def decode_access_token(token: str, jwks: jwt.PyJWKClient, issuer: str, audience: str,
                        required: tuple[str, ...] = USER_TOKEN_REQUIRED) -> dict:
    """Checks the token type, signature, issuer, audience and required claims; says nothing about who holds it."""
    require_access_token_type(token)
    signing_key = jwks.get_signing_key_from_jwt(token)
    return jwt.decode(
        token,
        signing_key.key,
        algorithms=["RS256"],
        issuer=issuer,
        audience=audience,
        options={"require": list(required)},
    )


def decode_user_token(token: str, jwks: jwt.PyJWKClient, issuer: str, audience: str) -> dict:
    """A verified user token; a service token (no ``sid``) is refused as an invalid token."""
    payload = decode_access_token(token, jwks, issuer, audience)
    try:
        validate_authorization_claims(payload)
    except AuthorizationClaimError as exc:
        raise jwt.InvalidTokenError(str(exc)) from exc
    return payload
