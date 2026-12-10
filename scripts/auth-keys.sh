#!/usr/bin/env bash
# Creates what the auth service needs to run locally and adds it to the ignored env files. Safe to run again:
# it only creates what is missing, never overwrites a value, and prints names, never values.
#   - env/dev/keys/auth-signing.pem   the RS256 key that signs access tokens (PKCS#8, 3072-bit)
#   - AUTH_SIGNING_KEY_PATH, AUTH_TOTP_KEY   in env/local.env (host) and env/dev/auth.env (compose)
#   - the service-client secrets auth checks, so auth and each service hold the same value
set -euo pipefail
cd "$(dirname "$0")/.."

KEY_DIR=env/dev/keys
KEY=$KEY_DIR/auth-signing.pem
LOCAL=env/local.env
AUTH=env/dev/auth.env

has() { [ -f "$1" ] && grep -q "^$2=" "$1"; }
value_of() { [ -f "$1" ] && grep -m1 "^$2=" "$1" | cut -d= -f2- || true; }

# add FILE NAME VALUE: appends NAME=VALUE unless FILE already defines NAME
add() {
  local file=$1 name=$2 value=$3
  [ -f "$file" ] || return 0
  has "$file" "$name" && return 0
  [ -z "$(tail -c1 "$file")" ] || echo >> "$file"
  printf '%s=%s\n' "$name" "$value" >> "$file"
  echo "added $name to $file"
}

if [ ! -f "$KEY" ]; then
  mkdir -p "$KEY_DIR"
  (umask 077 && openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:3072 -out "$KEY")
  chmod 600 "$KEY"
  echo "created $KEY"
fi

# the same key in both files, so a service run on the host and one in compose accept each other's tokens
totp=$(value_of "$LOCAL" AUTH_TOTP_KEY)
[ -n "$totp" ] || totp=$(value_of "$AUTH" AUTH_TOTP_KEY)
[ -n "$totp" ] || totp=$(openssl rand -base64 32)
add "$LOCAL" AUTH_TOTP_KEY "$totp"
add "$AUTH" AUTH_TOTP_KEY "$totp"

# pwd -W: Git Bash on Windows would otherwise write /d/..., which the JVM cannot open
add "$LOCAL" AUTH_SIGNING_KEY_PATH "$(pwd -W 2>/dev/null || pwd)/$KEY"
add "$AUTH" AUTH_SIGNING_KEY_PATH /run/secrets/auth-signing.pem

# NAME:owner env file. Gateway and recommendation have no file of their own: only auth reads their secret.
secrets=(
  CINX_GATEWAY_SERVICE_CLIENT_SECRET:
  CINX_RECOMMENDATION_SERVICE_CLIENT_SECRET:
  CINX_USER_SERVICE_CLIENT_SECRET:env/dev/user.env
  CINX_COMMERCE_SERVICE_CLIENT_SECRET:env/dev/commerce.env
  CINX_LEARNING_SERVICE_CLIENT_SECRET:env/dev/learning.env
  CINX_NOTIFICATION_SERVICE_CLIENT_SECRET:env/dev/notification.env
  CINX_REPORTING_SERVICE_CLIENT_SECRET:env/dev/reporting.env
  CINX_CAMPUS_SERVICE_CLIENT_SECRET:env/dev/campus.env
  CINX_RUNNER_SERVICE_CLIENT_SECRET:env/dev/runner.env
  CINX_ASSISTANT_SERVICE_CLIENT_SECRET:env/dev/assistant.env
  CINX_ASSISTANT_CLIENT_SECRET:env/dev/assistant.env
)
for entry in "${secrets[@]}"; do
  name=${entry%%:*}
  owner=${entry#*:}
  # the owner's own value wins for auth's compose copy: it is what that service sends
  value=$(value_of "$owner" "$name")
  [ -n "$value" ] || value=$(value_of "$LOCAL" "$name")
  # legacy file of the Keycloak stack, read only so an existing secret carries over
  [ -n "$value" ] || value=$(value_of env/dev/keycloak.env "$name")
  [ -n "$value" ] || value=$(openssl rand -hex 24)
  add "$LOCAL" "$name" "$value"
  add "$AUTH" "$name" "$value"
  [ -z "$owner" ] || add "$owner" "$name" "$value"
done
