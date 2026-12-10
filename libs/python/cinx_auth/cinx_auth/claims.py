import jwt


class AuthorizationClaimError(ValueError):
    pass


ACCESS_TOKEN_TYP = "at+jwt"


def require_access_token_type(token: str) -> None:
    """RFC 9068: only a token whose header says ``typ: at+jwt`` is an access token."""
    typ = jwt.get_unverified_header(token).get("typ")
    if not isinstance(typ, str) or typ.lower() != ACCESS_TOKEN_TYP:
        raise jwt.InvalidTokenError("Unexpected token type")


def is_user_token(payload: dict) -> bool:
    return bool(payload.get("sid"))


def is_service_token(payload: dict) -> bool:
    client_id = payload.get("client_id")
    return bool(client_id) and payload.get("sub") == client_id and not payload.get("sid")


def validate_authorization_claims(payload: dict) -> None:
    """The CINX claims every user token carries; same rules as the Java resource servers."""
    if not is_user_token(payload) or not payload.get("client_id"):
        raise AuthorizationClaimError("Not a user token")
    try:
        int(payload["iat"])
    except (KeyError, TypeError, ValueError) as exc:
        raise AuthorizationClaimError("Invalid issued-at") from exc


REQUIRED_ACR = "urn:cinx:loa:2"
MFA_MAX_AGE_SECONDS = 15 * 60
APPROVED_MFA_METHODS = frozenset({"otp", "hwk", "webauthn"})


def mfa_satisfied(payload: dict, now_epoch: float) -> bool:
    """Mirrors ``CinxMfaVerifier``: step-up ACR, an approved method, and a recent sign-in."""
    if payload.get("acr") != REQUIRED_ACR:
        return False
    try:
        if not string_set_claim(payload, "amr") & APPROVED_MFA_METHODS:
            return False
        auth_time = float(payload.get("auth_time"))
    except (AuthorizationClaimError, TypeError, ValueError):
        return False
    return now_epoch - MFA_MAX_AGE_SECONDS <= auth_time <= now_epoch


def string_set_claim(payload: dict, name: str) -> frozenset[str]:
    raw = payload.get(name) or []
    if isinstance(raw, str):
        raw = [raw]
    if not isinstance(raw, (list, tuple, set)):
        raise AuthorizationClaimError(f"Invalid {name} claim")
    return frozenset(value.strip() for value in raw if isinstance(value, str) and value.strip())
