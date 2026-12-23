"""The gateway client of the steps SQL cannot do."""
import base64
import hashlib
import hmac
import os
import struct
import time
import urllib.parse

import requests


class Api:
    def __init__(self, base: str):
        self.base, self.token = base.rstrip("/"), None
        self.http = requests.Session()
        self.tokens = {}  # email -> (token, time): the gateway rate-limits sign-ins, so a token is reused for 10 minutes

    def call(self, method: str, path: str, json=None, params=None, headers=None, ok=(200, 201, 202)):
        h = dict(headers or {})
        if self.token:
            h["Authorization"] = f"Bearer {self.token}"
        r = self.http.request(method, self.base + path, json=json, params=params, headers=h, timeout=60)
        if r.status_code not in ok:
            raise RuntimeError(f"{method} {path} -> {r.status_code}: {r.text[:400]}")
        body = r.json() if r.content else {}
        return body.get("data", body) if isinstance(body, dict) else body

    def login(self, email: str, password: str, client: str, totp=None):
        cached = self.tokens.get(email)
        if cached and time.time() - cached[1] < 600:
            self.token = cached[0]
            return
        self.token = None
        out = self.call("POST", "/api/v1/auth/login", {"email": email, "password": password, "client": client,
                                                       "deviceName": "seed"})
        if out.get("status") == "MFA_REQUIRED":
            code = totp() if totp else None
            if not code:
                raise RuntimeError(f"{email} needs a TOTP code")
            out = self.call("POST", "/api/v1/auth/login/mfa", {"challengeToken": out["challengeToken"], "code": code})
        if out.get("status") != "AUTHENTICATED":
            raise RuntimeError(f"{email}: sign-in ended in {out.get('status')} (staff without TOTP must enrol in the admin console first)")
        self.token = out["accessToken"]
        self.tokens[email] = (self.token, time.time())

    def upload(self, name: str, content_type: str, data: bytes, area="courses") -> str:
        slot = self.call("GET", f"/api/v1/{area}/upload/presigned-url", params={"fileName": name, "contentType": content_type})
        # the URL is signed with this ACL header, the same one cinx-web sends
        headers = {"Content-Type": content_type, "x-amz-acl": "public-read"}
        url, connect_to = slot["presignedUrl"], os.environ.get("SEED_UPLOAD_CONNECT_TO")
        if connect_to:  # local stack: the signed host is only known inside docker; connect elsewhere, keep it as the Host header
            parts = urllib.parse.urlsplit(url)
            headers["Host"] = parts.netloc
            url = urllib.parse.urlunsplit(parts._replace(netloc=connect_to))
        r = requests.put(url, data=data, timeout=120, headers=headers)
        if r.status_code not in (200, 201, 204):
            raise RuntimeError(f"upload of {name} -> {r.status_code}")
        return slot["fileKey"]


def rows_of(data):
    if isinstance(data, list):
        return data
    for key in ("content", "items", "data"):
        if isinstance(data, dict) and isinstance(data.get(key), list):
            return data[key]
    return []


def totp_prompt():
    """The admin's current code: computed from SEED_TOTP_SECRET on a throwaway local stack, asked for otherwise."""
    secret = os.environ.get("SEED_TOTP_SECRET")
    if not secret:
        return input("Admin TOTP code: ").strip()
    pad = "=" * (-len(secret) % 8)
    digest = hmac.new(base64.b32decode(secret.replace(" ", "").upper() + pad), struct.pack(">Q", int(time.time()) // 30),
                      hashlib.sha1).digest()
    offset = digest[-1] & 15
    return f"{(struct.unpack('>I', digest[offset:offset + 4])[0] & 0x7FFFFFFF) % 10 ** 6:06d}"
