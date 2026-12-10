#!/usr/bin/env bash
# Points local uploads at the cinx-minio container: bucket, anonymous download, a readwrite key, and the AWS_* lines in env/local.env.
# Safe to re-run; secret values never reach the terminal. Needs the container running (docker start cinx-minio).
set -euo pipefail
cd "$(dirname "$0")/.."

container="${MINIO_CONTAINER:-cinx-minio}"
bucket="${LOCAL_S3_BUCKET_NAME:-cinx-uploads}"
envfile="env/local.env"
touch "$envfile"

docker ps --format '{{.Names}}' | grep -qx "$container" || { echo "$container is not running: docker start $container"; exit 1; }

# value NAME...: the first of the names that is set in the env file.
value() { local n; for n in "$@"; do sed -n "s/^$n=//p" "$envfile" | head -1 | grep . && return 0; done; return 1; }

# Reuse the MinIO key already in env/local.env (its own AWS_* pair when the endpoint is local, or the old LOCAL_S3_* pair)
# so a re-run keeps the services working. A real-Spaces key in AWS_* is never reused.
S3_KEY=""; S3_SECRET=""
if [ "$(value AWS_S3_ENDPOINT || true)" = "http://localhost:9000" ]; then
  S3_KEY="$(value AWS_ACCESS_KEY || true)"; S3_SECRET="$(value AWS_SECRET_KEY || true)"
fi
if [ -z "$S3_KEY" ] || [ "$S3_KEY" = "replace-me" ]; then
  S3_KEY="$(value LOCAL_S3_ACCESS_KEY || true)"; S3_SECRET="$(value LOCAL_S3_SECRET_KEY || true)"
fi
if [ -z "$S3_KEY" ] || [ "$S3_KEY" = "replace-me" ]; then
  S3_KEY="cinx$(openssl rand -hex 8)"
  S3_SECRET="$(openssl rand -hex 20)"
fi
export S3_KEY S3_SECRET

docker exec -e S3_KEY -e S3_SECRET -e BUCKET="$bucket" "$container" sh -c '
  mc alias set local http://localhost:9000 "$MINIO_ROOT_USER" "$MINIO_ROOT_PASSWORD" >/dev/null &&
  mc mb --ignore-existing "local/$BUCKET" >/dev/null &&
  mc anonymous set download "local/$BUCKET" >/dev/null &&
  mc admin user add local "$S3_KEY" "$S3_SECRET" >/dev/null &&
  { mc admin policy attach local readwrite --user "$S3_KEY" >/dev/null 2>&1 || true; }
'

# Replace the line when the name exists, append it otherwise; the old LOCAL_S3_* lines are dropped.
set_var() {
  grep -v "^$1=" "$envfile" > "$envfile.tmp" || true
  printf '%s=%s\n' "$1" "$2" >> "$envfile.tmp"
  mv "$envfile.tmp" "$envfile"
}
set_var AWS_ACCESS_KEY "$S3_KEY"
set_var AWS_SECRET_KEY "$S3_SECRET"
set_var AWS_S3_ENDPOINT "http://localhost:9000"
set_var AWS_S3_BUCKET "$bucket"
set_var AWS_S3_CDN_URL "http://localhost:9000/$bucket"
set_var AWS_S3_PATH_STYLE "true"
grep -v '^LOCAL_S3_' "$envfile" > "$envfile.tmp" || true
mv "$envfile.tmp" "$envfile"

echo "bucket $bucket ready on $container; AWS_* in $envfile now point at it"
echo "restart user and learning to pick them up; for the Android emulator: adb reverse tcp:9000 tcp:9000"
