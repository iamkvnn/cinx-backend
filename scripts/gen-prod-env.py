#!/usr/bin/env python3
"""Fill env/prod/*.env from the committed templates.

Random values (passwords, client secrets, TOTP key, ticket secret) are generated here and shared where services must
agree; known values (domain URLs) are set; everything else becomes FILL_ME for the operator. Also creates the auth
signing key. Prints only the names left to fill, never a value. Refuses to overwrite an existing file.
Usage: python scripts/gen-prod-env.py [domain]   (default shiny.id.vn)
"""
import base64
import os
import re
import secrets
import subprocess
import sys

DOMAIN = sys.argv[1] if len(sys.argv) > 1 else "shiny.id.vn"
API = f"https://api.{DOMAIN}"
ROOT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "env", "prod")
FILES = ["mysql", "rabbitmq", "common", "gateway", "auth", "user", "commerce", "learning"]
SERVICES = ["GATEWAY", "USER", "COMMERCE", "LEARNING", "NOTIFICATION", "REPORTING",
            "RECOMMENDATION", "CAMPUS", "RUNNER", "ASSISTANT"]


def tok(n=24):
    return secrets.token_urlsafe(n)


mysql_pw, rabbit_pw = tok(), tok()
values = {
    "MYSQL_ROOT_PASSWORD": mysql_pw,
    "SPRING_DATASOURCE_PASSWORD": mysql_pw,
    "MYSQLD_EXPORTER_PASSWORD": tok(),
    "RABBITMQ_DEFAULT_PASS": rabbit_pw,
    "RABBITMQ_PASSWORD": rabbit_pw,
    "AUTH_ISSUER_URI": API,
    "GATEWAY_URL": API,
    "CORS_ALLOWED_ORIGINS": f"https://{DOMAIN},https://www.{DOMAIN},https://admin.{DOMAIN}",
    "GATEWAY_RATE_LIMIT_KEY": tok(32),
    "GATEWAY_TRUST_FORWARDED_FOR": "true",
    "AUTH_TOTP_KEY": base64.b64encode(secrets.token_bytes(32)).decode(),
    "LAB_SESSION_TICKET_SECRET": tok(32),
    "CINX_PAYMENT_FRONTEND_BASE_URL": f"https://{DOMAIN}",
    "CINX_PAYMENT_PUBLIC_BASE_URL": API,
    "CINX_ASSISTANT_CLIENT_SECRET": tok(32),
}
for name in SERVICES:
    values[f"CINX_{name}_SERVICE_CLIENT_SECRET"] = tok(32)

todo = {}
for base in FILES:
    target = os.path.join(ROOT, f"{base}.env")
    if os.path.exists(target):
        print(f"skip {base}: already exists")
        continue
    lines = []
    with open(os.path.join(ROOT, f"{base}.env.example"), encoding="utf-8") as src:
        for line in src:
            m = re.match(r"^([A-Z0-9_]+)=(.*)$", line.rstrip("\n"))
            if m and m.group(1) in values:
                line = f"{m.group(1)}={values[m.group(1)]}\n"
            elif m and m.group(2).startswith("replace-me"):
                line = f"{m.group(1)}=FILL_ME\n"
                todo.setdefault(base, []).append(m.group(1))
            lines.append(line)
    with open(target, "w", encoding="utf-8", newline="\n") as out:
        out.writelines(lines)

keys = os.path.join(ROOT, "keys")
os.makedirs(keys, exist_ok=True)
pem = os.path.join(keys, "auth-signing.pem")
if not os.path.exists(pem):
    subprocess.run(["openssl", "genpkey", "-algorithm", "RSA", "-pkeyopt", "rsa_keygen_bits:2048", "-out", pem], check=True)

for base, names in todo.items():
    print(f"{base}: {', '.join(names)}")
