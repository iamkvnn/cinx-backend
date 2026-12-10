"""What a provider's refusal means when the call ran on the user's own key."""

from pydantic_ai.exceptions import ModelAPIError

from app.ops.redact import redact

KEY_INVALID, KEY_LIMIT = "MODEL_KEY_INVALID", "MODEL_KEY_LIMIT"
# the providers' error codes for an account that is out of funds or over a limit, whatever status carries them
_FUNDS = ("billing", "credit_balance", "credit balance", "insufficient_quota", "spend_limit", "usage_limit",
          "payment_required", "quota_exceeded", "rate_limit", "resource_exhausted")
_BAD_KEY = ("authentication", "api_key_invalid", "api key not valid", "invalid x-api-key", "invalid_api_key", "incorrect api key")


def key_failure(exc: ModelAPIError) -> tuple[str, str] | None:
    """(code, what to tell the user) when the provider refused the key or the account behind it; None for anything else."""
    status = getattr(exc, "status_code", None)
    said = provider_said(exc)
    text = said.lower()
    limited = status in (402, 429) or (status in (400, 403) and any(word in text for word in _FUNDS))
    if limited:
        return KEY_LIMIT, f"The provider turned the request down for your account: out of funds or over its rate limit. ({said})"
    if status in (401, 403) or (status == 400 and any(word in text for word in _BAD_KEY)):
        return KEY_INVALID, f"The provider refused your API key. Replace it, or pick another model. ({said})"
    return None


def provider_said(exc: BaseException) -> str:
    """The provider's own words, cut short and with anything key-shaped removed, safe to log and to show."""
    body = getattr(exc, "body", None)
    return redact(str(body if body else exc))[:300]
