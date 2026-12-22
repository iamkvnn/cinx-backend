#!/usr/bin/env python3
"""The E2E stack: `reset` brings it up and puts it back to the fixed data set, `down` removes it.

    py -3.12 scripts/e2e/stack.py reset
    py -3.12 scripts/e2e/stack.py down

The first `reset` (and the first after an image or CINX_ENV_HOME changes) recreates the volumes and saves the empty, migrated databases.
Later runs restore that snapshot, flush Redis and seed, with no restart. CINX_ENV_HOME names the checkout that holds
env/dev when it is not this one (a git worktree).
"""
import json
import os
import pathlib
import subprocess
import sys
import time
import urllib.error
import urllib.request

HERE = pathlib.Path(__file__).resolve().parent
ROOT = HERE.parents[1]
ENV_HOME = pathlib.Path(os.environ.get("CINX_ENV_HOME", ROOT))
PROJECT = "thesis-e2e"
SERVICES = ["mysql", "rabbitmq", "redis", "mailpit", "eureka-server", "gateway", "auth", "user", "commerce", "learning",
            "notification", "reporting", "runner", "s3"]
DATABASES = ["userdb", "authdb", "learningdb", "commercedb", "notificationdb", "reportingdb"]
BASELINE = HERE / ".cache" / "baseline.sql"
STAMP = HERE / ".cache" / "baseline.images"
MYSQL = f"{PROJECT}-mysql-1"
API = "http://localhost:9090/api/v1"


def compose(*args: str, capture: bool = False):
    cmd = ["docker", "compose", "-p", PROJECT, "--profile", "runner", "--project-directory", str(ENV_HOME),
           "-f", str(ENV_HOME / "docker-compose.yml"), "-f", str(ROOT / "docker-compose.e2e.yml"), *args]
    return subprocess.run(cmd, check=True, capture_output=capture, text=capture)


def mysql(command: str, stdin: bytes | None = None) -> bytes:
    cmd = ["docker", "exec", "-i", MYSQL, "sh", "-c", f'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" exec {command}']
    return subprocess.run(cmd, input=stdin, check=True, capture_output=True).stdout


def image_ids() -> str:
    names = json.loads(compose("config", "--format", "json", capture=True).stdout)["services"]
    # only our own images: the public ones may not be pulled yet on a clean machine
    images = sorted(names[s]["image"] for s in SERVICES if names[s]["image"].startswith("cinx-"))
    out = subprocess.run(["docker", "image", "inspect", "--format", "{{.Id}}", *images], check=True,
                         capture_output=True, text=True)
    # a volume keeps the database password it was created with, so another env home needs new volumes too
    return f"{ENV_HOME.resolve()}\n{out.stdout}"


def up():
    compose("up", "-d", "--no-build", "--wait", "--wait-timeout", "400", *SERVICES)


def wait_routes():
    """The gateway finds a service only after Eureka lists it, which trails the health check by some seconds."""
    paths = ["/courses?size=1", "/profiles/me", "/cart", "/notifications/unread-count", "/plans"]
    deadline = time.time() + 180
    while paths and time.time() < deadline:
        try:
            urllib.request.urlopen(API + paths[0], timeout=5)
            paths.pop(0)
        except urllib.error.HTTPError as e:
            if e.code < 500:
                paths.pop(0)
            else:
                time.sleep(3)
        except OSError:
            time.sleep(3)
    if paths:
        raise SystemExit(f"the gateway does not route {paths[0]}")


def reset():
    ids = image_ids()
    fresh = not BASELINE.exists() or STAMP.read_text() != ids
    if fresh:
        compose("down", "-v")
    up()
    wait_routes()
    if fresh:
        BASELINE.parent.mkdir(exist_ok=True)
        BASELINE.write_bytes(mysql(f"mysqldump -uroot --single-transaction --set-gtid-purged=OFF --databases {' '.join(DATABASES)}"))
        STAMP.write_text(ids)
    else:
        mysql("mysql -uroot", BASELINE.read_bytes())
    subprocess.run(["docker", "exec", f"{PROJECT}-redis-1", "redis-cli", "FLUSHALL"], check=True, capture_output=True)
    sys.path.insert(0, str(HERE))
    import e2e_seed
    e2e_seed.apply(MYSQL)
    print("E2E stack is ready: " + API)


if __name__ == "__main__":
    command = sys.argv[1] if len(sys.argv) > 1 else ""
    if command == "reset":
        reset()
    elif command == "down":
        compose("down", "-v")
        BASELINE.unlink(missing_ok=True)
    else:
        raise SystemExit(__doc__)
