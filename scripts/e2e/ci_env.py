#!/usr/bin/env python3
"""Writes throwaway env files, the auth signing key and an empty Firebase file for the E2E stack on a clean checkout.

    python3 scripts/e2e/ci_env.py [checkout]

Every `replace-me` in an example becomes a random value, the same wherever the same secret is used. It refuses to
touch a checkout that already has any of these files, so a developer's own settings are never overwritten.
"""
import base64
import pathlib
import secrets
import subprocess
import sys

# names that must carry one value
ALIASES = {"SPRING_DATASOURCE_PASSWORD": "MYSQL_ROOT_PASSWORD", "RABBITMQ_DEFAULT_PASS": "RABBITMQ_PASSWORD"}
FIREBASE = "cinx-d9301-72bfc680e59c.json"


def main():
    root = pathlib.Path(sys.argv[1] if len(sys.argv) > 1 else pathlib.Path(__file__).resolve().parents[2])
    env = root / "env" / "dev"
    # compose wants the env file of every service it declares, started or not
    examples = sorted(env.glob("*.example"))
    targets = [e.with_suffix("") for e in examples] + [env / "keys" / "auth-signing.pem", root / FIREBASE]
    if existing := [str(t) for t in targets if t.exists()]:
        raise SystemExit("refusing to overwrite: " + ", ".join(existing))

    values: dict[str, str] = {}
    for example in examples:
        lines = []
        for line in example.read_text(encoding="utf-8").splitlines():
            name, sep, value = line.partition("=")
            if sep and not line.startswith("#") and "replace-me" in value:
                key = ALIASES.get(name, name)
                if key not in values:
                    values[key] = (base64.b64encode(secrets.token_bytes(32)).decode() if key == "AUTH_TOTP_KEY"
                                   else secrets.token_hex(24))
                line = f"{name}={values[key]}"
            lines.append(line)
        example.with_suffix("").write_text("\n".join(lines) + "\n", encoding="utf-8", newline="\n")

    key_file = env / "keys" / "auth-signing.pem"
    key_file.parent.mkdir(exist_ok=True)
    subprocess.run(["openssl", "genpkey", "-algorithm", "RSA", "-pkeyopt", "rsa_keygen_bits:3072", "-out", str(key_file)],
                   check=True, capture_output=True)
    key_file.chmod(0o644)  # the auth container runs as another user and reads it through a mount
    (root / FIREBASE).write_text("{}\n", encoding="utf-8")
    print(f"wrote {len(examples)} env files, the signing key and an empty Firebase file under {root}")


if __name__ == "__main__":
    main()
