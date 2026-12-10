/**
 * The runner's own trusted scripts for a STANDARD machine, written into the recipe build and the image it commits.
 * Plain bash (the base images carry no other interpreter). None uses a braced parameter expansion, so `String.raw` keeps
 * them as written; `test/recipe.test.ts` runs `bash -n` over each. Instructor text never reaches these scripts as code:
 * packages, paths and service commands travel as files that these scripts only read.
 */

/** Where the build's inputs are put inside the build container. */
export const BUILD_DIR = "/tmp/lab-build";

/** Sourced by the entrypoint and the handler (both root): runs one of a service's scripts as the service's own user, never as root. */
export const LIB_SCRIPT = String.raw`#!/bin/bash
# svcrun <service> <script>: setpriv drops to the service's user and group, passes on only the service's ambient
# capabilities (a service that needs none gets none), under timeout, with an empty environment. Output is the caller's.
LABLIB=/usr/local/lib/lab
svcrun() {
  local dir=$LABLIB/svc/$1 user amb
  user=$(cat "$dir/user") || return 1
  amb=$(cat "$dir/ambient")
  if [ -n "$amb" ]; then
    env -i PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin HOME=/tmp LANG=C.UTF-8 setpriv --reuid="$user" --regid="$user" --init-groups --inh-caps="$amb" --ambient-caps="$amb" timeout -k 2 30 bash "$dir/$2"
  else
    env -i PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin HOME=/tmp LANG=C.UTF-8 setpriv --reuid="$user" --regid="$user" --init-groups --inh-caps=-all timeout -k 2 30 bash "$dir/$2"
  fi
}
`;

/** The supervisor, started by the image's entrypoint as the only root process of a STANDARD machine. */
export const ENTRYPOINT_SCRIPT = String.raw`#!/bin/bash
# The machine's supervisor: starts the recipe's services as root at boot, serves labctl on a root-owned socket, then waits.
export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin
export LANG=C.UTF-8
LIB=/usr/local/lib/lab
. $LIB/lib.sh
# only the services the lab starts at boot; the others wait for the learner's labctl restart
for s in $(cat /etc/lab/boot 2>/dev/null); do
  # as the service's user: no root process reads a file the learner can write
  if ! svcrun "$s" start </dev/null >"/var/log/lab-service-$s.log" 2>&1; then
    echo "service $s did not start, see /var/log/lab-service-$s.log" >&2
  fi
done
if [ -s /etc/lab/services ]; then
  # /run/lab is root:learner 0750, so only root and the learner can reach the socket
  ( while true; do
      # -t: socat's default 0.5 s after the client's end of input would cut a slow reload off before it answers
      socat -t 120 UNIX-LISTEN:/run/lab/labctl.sock,fork,mode=0666,unlink-early EXEC:$LIB/handler 2>/dev/null
      sleep 1
    done ) &
  for i in $(seq 1 50); do [ -S /run/lab/labctl.sock ] && break; sleep 0.1; done
fi
touch /run/lab-booted
exec sleep infinity
`;

/** One labctl call, run as root per connection: three verbs, catalog service ids only, the service's test before a reload or restart. */
export const HANDLER_SCRIPT = String.raw`#!/bin/bash
# stdin is one request line, stdout the answer: the exit code on the first line, then the output.
export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin
LIB=/usr/local/lib/lab
. $LIB/lib.sh
answer() { printf '%s\n' "$1"; shift; if [ $# -gt 0 ]; then printf '%s\n' "$*"; fi; exit 0; }
IFS= read -r -t 5 -n 80 line || answer 2 "labctl: no request"
read -r verb svc extra <<< "$line"
case "$verb" in reload|restart|status) ;; *) answer 2 "labctl: refused. Use: labctl reload|restart|status <service>" ;; esac
[ -z "$extra" ] || answer 2 "labctl: refused. Use: labctl reload|restart|status <service>"
[[ $svc =~ ^[a-z][a-z0-9-]{0,31}$ ]] || answer 2 "labctl: refused: not a service name"
grep -qxF -- "$svc" /etc/lab/services || answer 2 "labctl: no service $svc on this machine. Services: $(tr '\n' ' ' </etc/lab/services)"
dir=$LIB/svc/$svc
if [ "$verb" != status ] && ! grep -qxF -- "$svc" /etc/lab/restartable 2>/dev/null; then
  answer 2 "labctl: this lab keeps $svc as it is; you can see its status (labctl status $svc)"
fi
if [ "$verb" = status ]; then
  port=$(head -n 1 "$dir/ports" 2>/dev/null)
  if [ -n "$port" ] && (exec 3<>"/dev/tcp/127.0.0.1/$port") 2>/dev/null; then
    answer 0 "$svc: running (port $port accepts connections)"
  fi
  answer 3 "$svc: not running (nothing accepts connections on port $port)"
fi
exec 9>"/run/lab/$svc.lock"
flock -w 40 9 || answer 1 "labctl: $svc is busy, try again"
out=$(mktemp /run/lab/out.XXXXXX)
trap 'rm -f "$out"' EXIT
runcmd() { ( ulimit -f 8192; svcrun "$svc" "$1" </dev/null >>"$out" 2>&1 ); }
runcmd test; rc=$?
if [ "$rc" -ne 0 ]; then
  answer 1 "labctl: $verb $svc refused: the configuration test failed (exit $rc), $svc keeps running as it was."$'\n'"$(head -c 8192 "$out")"
fi
if [ "$verb" = reload ]; then
  runcmd reload; rc=$?
  # a reload is only a signal: give the new workers a moment, so the learner's next request sees the new configuration
  sleep 0.5
else
  runcmd stop
  sleep 0.3
  runcmd start; rc=$?
fi
if [ "$rc" -eq 0 ]; then done_msg="labctl: $verb $svc done"; else done_msg="labctl: $verb $svc failed (exit $rc)"; fi
answer "$rc" "$(head -c 8192 "$out")"$'\n'"$done_msg"
`;

/** The learner's side of the same call. */
export const LABCTL_SCRIPT = String.raw`#!/bin/bash
# labctl reload|restart|status <service>: asks the machine's supervisor, which tests the service's configuration first.
usage() { echo "usage: labctl reload|restart|status <service>" >&2; exit 2; }
[ $# -eq 2 ] || usage
case "$1" in reload|restart|status) ;; *) usage ;; esac
[[ $2 =~ ^[a-z][a-z0-9-]{0,31}$ ]] || usage
SOCK=/run/lab/labctl.sock
[ -S "$SOCK" ] || { echo "labctl: this machine runs no services" >&2; exit 1; }
resp=$(printf '%s %s\n' "$1" "$2" | socat -t 120 - "UNIX-CONNECT:$SOCK") || { echo "labctl: the supervisor did not answer" >&2; exit 1; }
code=$(printf '%s\n' "$resp" | head -n 1)
body=$(printf '%s\n' "$resp" | tail -n +2)
[ -z "$body" ] || printf '%s\n' "$body"
[[ $code =~ ^[0-9]+$ ]] || exit 1
exit "$code"
`;

/** Build step 1, as root: packages, the supervisor and labctl, the service files, the editable paths, the checker user, no sudo. */
export const PREPARE_SCRIPT = String.raw`set -euo pipefail
export DEBIAN_FRONTEND=noninteractive
B=/tmp/lab-build
if [ -s "$B/packages" ]; then
  apt-get update
  xargs -a "$B/packages" apt-get install -y --no-install-recommends
  rm -rf /var/lib/apt/lists/*
fi
if ! command -v socat >/dev/null; then
  apt-get update
  apt-get install -y --no-install-recommends socat
  rm -rf /var/lib/apt/lists/*
fi
install -d -m 0755 /usr/local/lib/lab /etc/lab
install -m 0755 "$B/assets/entrypoint" /usr/local/lib/lab/entrypoint
install -m 0755 "$B/assets/handler" /usr/local/lib/lab/handler
install -m 0755 "$B/assets/lib.sh" /usr/local/lib/lab/lib.sh
install -m 0755 "$B/assets/labctl" /usr/local/bin/labctl
rm -rf /usr/local/lib/lab/svc
cp -r "$B/assets/svc" /usr/local/lib/lab/svc
chown -R root:root /usr/local/lib/lab
chmod -R go-w /usr/local/lib/lab
install -m 0644 "$B/services" /etc/lab/services
install -m 0644 "$B/boot" /etc/lab/boot
install -m 0644 "$B/restartable" /etc/lab/restartable
install -d -m 0750 -o root -g learner /run/lab
while IFS= read -r p; do
  [ -n "$p" ] || continue
  if [ -e "$p" ]; then chown -R -h learner:learner "$p"; chmod -R go+rX "$p"; chmod go+rx "$(dirname "$p")"; fi
done < "$B/editable"
# what each service writes belongs to the service's user, made here as root so the supervisor needs no CHOWN or DAC_OVERRIDE
for id in $(cat "$B/services"); do
  if [ -f "$B/assets/svc/$id/prepare" ]; then bash "$B/assets/svc/$id/prepare"; fi
done
while read -r u kind p; do
  [ -n "$p" ] || continue
  if [ "$kind" = d ]; then mkdir -p "$p"; else mkdir -p "$(dirname "$p")"; touch "$p"; fi
  chown -R -h "$u:$u" "$p"
done < "$B/owned"
id checker >/dev/null 2>&1 || useradd --uid 1001 --create-home --home-dir /home/checker --shell /bin/bash checker
chmod 0700 /home/checker
chmod 0755 /home/learner
rm -f /etc/sudoers.d/learner
gpasswd -d learner sudo >/dev/null 2>&1 || true
`;

/** Build step 3, as root: what must not travel into the image. */
export const FINALIZE_SCRIPT = String.raw`rm -rf /tmp/lab-build /run/lab-booted /run/cinx-lab-ready /var/lib/apt/lists/* /var/cache/apt/archives/*.deb /root/.bash_history
chmod 0750 /run/lab
`;

export const ALL_SCRIPTS = { LIB_SCRIPT, ENTRYPOINT_SCRIPT, HANDLER_SCRIPT, LABCTL_SCRIPT, PREPARE_SCRIPT, FINALIZE_SCRIPT };
