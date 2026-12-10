"""Check auth's token exchange and service tokens against a running auth service.

Needs an existing account to sign in with (a seed learner works). Reads VERIFY_EMAIL, VERIFY_PASSWORD,
CINX_ASSISTANT_CLIENT_SECRET and CINX_ASSISTANT_SERVICE_CLIENT_SECRET from the environment, and AUTH_URL
(default http://localhost:8888). Never prints a secret or a token.
"""

import base64
import json
import os
import sys

import httpx


AUTH = os.environ.get("AUTH_URL", "http://localhost:8888")
TOKEN_URL = f"{AUTH}/oauth/token"
failures: list[str] = []


def claims(token: str) -> dict:
    body = token.split(".")[1]
    return json.loads(base64.urlsafe_b64decode(body + "=" * (-len(body) % 4)))


def check(label: str, ok: bool, detail: str = "") -> None:
    # Detail only on failure: a passing response body holds a token.
    print(f"{'PASS' if ok else 'FAIL'}  {label}" + (f": {detail}" if detail and not ok else ""))
    if not ok:
        failures.append(label)


def audiences(token: dict) -> list[str]:
    return token["aud"] if isinstance(token["aud"], list) else [token["aud"]]


def main() -> int:
    login = httpx.post(f"{AUTH}/api/v1/auth/login", json={
        "email": os.environ["VERIFY_EMAIL"], "password": os.environ["VERIFY_PASSWORD"],
        "client": "web", "deviceName": "verify_token_exchange",
    })
    body = login.json().get("data", {}) if login.status_code == 200 else {}
    check("user signs in as the web client", login.status_code == 200 and body.get("status") == "AUTHENTICATED",
          f"HTTP {login.status_code} {login.text[:200]}")
    if body.get("status") != "AUTHENTICATED":
        return 1
    user_token = body["accessToken"]
    user = claims(user_token)
    check("user token has the new claims", all(k in user for k in ("sid", "client_id", "entitlements", "aud")), str(sorted(user)))
    check("user token client_id is web", user.get("client_id") == "web", str(user.get("client_id")))
    check("user token audience has cinx-api and cinx-assistant", {"cinx-api", "cinx-assistant"} <= set(audiences(user)),
          str(audiences(user)))
    check("old claims are gone", not {"token_kind", "azp", "permissions", "realm_access"} & set(user), str(sorted(user)))

    exchange = {
        "grant_type": "urn:ietf:params:oauth:grant-type:token-exchange",
        "subject_token": user_token,
        "subject_token_type": "urn:ietf:params:oauth:token-type:access_token",
        "requested_token_type": "urn:ietf:params:oauth:token-type:access_token",
        "audience": "cinx-api",
    }
    exchanged = httpx.post(TOKEN_URL, data={**exchange, "client_id": "cinx-assistant",
                                            "client_secret": os.environ["CINX_ASSISTANT_CLIENT_SECRET"]})
    check("cinx-assistant exchanges the user token for cinx-api", exchanged.status_code == 200,
          f"HTTP {exchanged.status_code} {exchanged.text[:300]}")
    if exchanged.status_code == 200:
        token = claims(exchanged.json()["access_token"])
        check("exchanged audience is exactly cinx-api", audiences(token) == ["cinx-api"], str(audiences(token)))
        check("exchanged token keeps the user (sub) and session (sid)",
              token.get("sub") == user.get("sub") and token.get("sid") == user.get("sid"))
        check("exchanged token has the new claims", all(k in token for k in ("client_id", "entitlements", "jti", "exp")))
        check("exchanged client_id is cinx-assistant", token.get("client_id") == "cinx-assistant", str(token.get("client_id")))
        check("exchanged roles carried", sorted(token.get("roles", [])) == sorted(user.get("roles", [])))
        check("exchanged entitlements equal the user's", sorted(token.get("entitlements", [])) == sorted(user.get("entitlements", [])))
        check("issuer unchanged", token.get("iss") == user.get("iss"))

    denied = httpx.post(TOKEN_URL, data={**exchange, "client_id": "cinx-assistant-service",
                                         "client_secret": os.environ["CINX_ASSISTANT_SERVICE_CLIENT_SECRET"]})
    check("service account client cannot exchange user tokens", denied.status_code >= 400, f"HTTP {denied.status_code}")

    service = httpx.post(TOKEN_URL, data={"grant_type": "client_credentials", "client_id": "cinx-assistant-service",
                                          "client_secret": os.environ["CINX_ASSISTANT_SERVICE_CLIENT_SECRET"],
                                          "audience": "cinx-auth-internal"})
    check("service account gets a client-credentials token", service.status_code == 200, f"HTTP {service.status_code}")
    if service.status_code == 200:
        token = claims(service.json()["access_token"])
        check("service token is a service token (sub == client_id, no sid)",
              token.get("sub") == token.get("client_id") == "cinx-assistant-service" and "sid" not in token)
        check("service token audience is cinx-auth-internal", audiences(token) == ["cinx-auth-internal"], str(audiences(token)))
        check("service token may read authorization state",
              "auth.internal.authorization-state.read" in token.get("entitlements", []), str(token.get("entitlements")))

    no_mint = httpx.post(TOKEN_URL, data={"grant_type": "client_credentials", "client_id": "cinx-assistant",
                                          "client_secret": os.environ["CINX_ASSISTANT_CLIENT_SECRET"],
                                          "audience": "cinx-api"})
    check("exchange client cannot mint tokens of its own", no_mint.status_code >= 400, f"HTTP {no_mint.status_code}")

    print(f"\n{len(failures)} failure(s)" if failures else "\nall checks passed")
    return 1 if failures else 0


if __name__ == "__main__":
    sys.exit(main())
