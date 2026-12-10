# runner

Grades the code of LAB lessons (kind `CODE`) and the projects of kind `PROJECT` in sandboxed Docker containers, and runs the machines of
`ENVIRONMENT` labs (a learner's private Linux box with a terminal, a file editor and a web preview; see [ENVIRONMENT labs](#environment-labs)).
Node 22+, TypeScript, `amqplib`, `dockerode`, `ws`, `@prometheus-io/client`. It has no database: learning owns the attempts and sessions, the runner only turns a job into a result
(a session's state lives in its container's labels).

```
learning ──LabRunRequested──▶ runner.lab-run.queue ──▶ runner ──LabRunCompleted──▶ cinx.domain.events ──▶ learning
                                                         │ GET /internal/labs/releases/{id}/bundle (service token)
                                                         └ one container per attempt (Docker socket)
```

| | |
|---|---|
| Consumes | `LabRunRequested` v1: exchange `learning.events.exchange`, key `learning.lab.run.requested`, queue `runner.lab-run.queue`, DLQ `runner.lab-run.dlq` through `dlx.exchange`. A `PROJECT` run (same schema, `kind`, `files`) arrives on key `learning.lab.project-run.requested`, queue `runner.lab-project.queue`, DLQ `runner.lab-project.dlq`, with its own prefetch `RUNNER_MAX_PARALLEL_PROJECT` (default 1) |
| Publishes | `LabRunCompleted` v1: exchange `cinx.domain.events`, key `runner.lab.run.completed`, persistent JSON, headers `eventId` (also the AMQP `messageId`), `eventType`, `eventVersion`, `aggregateType: LabAttempt`, `aggregateId: <attemptId>`, `occurredAt` |
| Calls | learning `GET /internal/labs/releases/{releaseId}/bundle` with a client-credentials token of `cinx-runner-service` issued by auth (`AUTH_TOKEN_URI`) (audience `cinx-learning-internal`); bundles are cached in memory by `contentHash` |
| HTTP | `GET /health` on `RUNNER_PORT` (8094): 200 `{"status":"UP"}` while the three consumers are connected, else 503 `DOWN`. `GET /metrics`: Prometheus text (see [Metrics and logs](#metrics-and-logs)). Also the session socket `/lab-sessions/{id}/socket` and the preview `/preview/…` (ENVIRONMENT labs) |
| Scale | **One runner per broker.** ENVIRONMENT sessions live in this process's memory and its host's containers, and the socket and preview of a session must reach the runner that holds it, so a second runner would take START messages for machines it cannot serve. Running several needs session routing first |
| Contracts | `contracts/asyncapi/cinx-events.yaml`, `contracts/openapi/cinx-internal.yaml`, `contracts/labs/cinx-lab-runtimes.yaml`, `contracts/labs/cinx-lab-stacks.yaml`, `contracts/labs/cinx-lab-environments.yaml`, `contracts/labs/cinx-lab-session-socket.md` |

## Run it

```bash
cd runner
pnpm install
images/build.sh                  # the sandbox images: five for CODE labs (node-22-js and node-22-ts share one) and eight stack images; the first run is long
cp .env.example .env             # fill the secret names; nothing secret is committed
pnpm dev                         # tsx watch; reads ../env/local.env and .env if present
```

Production image: from the repository root, `docker build -f runner/Dockerfile -t cinx-runner-service .` (the context
carries the runtime and stack catalogs). The container needs the Docker socket and the runner images on the same Docker host.

The runtime catalog is read from `RUNNER_RUNTIMES_FILE`, else `./contracts/cinx-lab-runtimes.yaml` (the image's copy), else
`../contracts/labs/cinx-lab-runtimes.yaml`. At startup its runtime ids and value types are compared with the runner's own
driver table; any difference stops the service. The stack catalog is read from `RUNNER_STACKS_FILE`, else
`./contracts/cinx-lab-stacks.yaml`, else `../contracts/labs/cinx-lab-stacks.yaml`; a stack the runner could not run (no
image, no `{report}` or `{reportDir}` in its test command, `stackFiles` that differ from the template) stops the service.

## One job

1. Parse and check the message against `LabRunRequestedPayload`. A malformed message is nacked **without** requeue (DLQ).
2. Fetch the bundle (two retries on network errors and 5xx). Grade it. A failure of the runner itself (image missing,
   Docker error, bundle not fetchable) becomes outcome `INTERNAL_ERROR` with no cases.
3. Publish the result on a confirm channel (`mandatory`, so an unroutable result fails). Ack only after the confirm.
   If the broker never confirms, the delivery is requeued after a pause; learning dedups on `eventId`.

Consumption uses manual ack with `prefetch = RUNNER_MAX_PARALLEL`. On SIGTERM the consumer is cancelled and jobs in flight finish.

**Purposes.** `RUN`: the listed (visible) cases, or once on `customInput` (then `customOutput`, `cases: []`).
`SUBMIT`, `VALIDATE_STARTER`, `VALIDATE_SOLUTION`: every listed case compared with its `expected`. `EXPECTED`: the reference
solution runs, nothing is compared, a clean case is `PASSED` and its stdout is the output learning stores as `expected`.

**Case status**, in this order: wall-clock limit passed (`TIME_LIMIT`) · stdout over `outputLimitBytes`, or a stderr flood
(`OUTPUT_LIMIT`; the output is cut) · exit 137 or an out-of-memory message (`MEMORY_LIMIT`) · non-zero exit (`RUNTIME_ERROR`)
· comparator (`PASSED` / `WRONG_ANSWER`). Outcome `COMPILE_ERROR` carries the compiler output (8 KB at most) and no cases.
`limits.timeLimitMs` is already multiplied by the runtime's time factor and is applied per case. `RUNNER_ATTEMPT_TIMEOUT_MS`
caps the whole attempt: later steps get `TIME_LIMIT` without running. stdout is cut at `min(outputLimitBytes, 64 KB)`, stderr at 4 KB (the contract's size).

**Comparators** run in this process, so learner code never sees `expected`: `VALUE` (parse both as JSON, compare
structurally; numbers that are not both integers match within `floatTolerance`), `EXACT` (byte-equal after CRLF → LF),
`TOKENS`, `FLOAT` (tokens; numeric tokens within the tolerance). A PROGRAM lab that arrives with `VALUE` is compared as `EXACT`.

## Sandbox

One container per attempt, from the runtime's image, removed afterwards: `RUNNER_CONTAINER_RUNTIME` (`runc` or `runsc`),
no network, read-only root, tmpfs `/work` (exec) and `/tmp`, user 10001, `CapDrop: ALL`, `no-new-privileges`, memory
(swap off), pids and CPU limits, label `cinx.runner=1`, no host mounts. The program is compiled once, then each case runs
as an exec with its stdin. `sleep` is pid 1, so a timeout can `kill -9 -1` the learner's processes without stopping the
container. Learner processes make themselves the OOM victim. A sweep at startup and every 5 minutes removes labelled
containers older than twice the attempt cap.

Known limits: the container's memory is the lab limit raised to what the runtime's compiler needs (`sandbox.ts`
`PROFILES`: 384 MB for TypeScript, 256 MB for Java and PostgreSQL); `memoryKb` is the container's memory high-water mark so
far (cgroup `memory.peak`), not a per-case figure; `char` is one byte in C++ and one UTF-16 unit in Java.

## FUNCTION mode

The learner writes only the function (`class Solution` in Python, Java and C++; `var fn = function` in JS; `function fn` in
TS, as the catalog's stubs show). The runner appends or writes a generated driver from `bundle.signature` that reads one
JSON literal per parameter per line from stdin, converts it (int, long, double, bool, string, char, their 1-D arrays,
`int[][]`, `string[][]`, `char[][]`, `ListNode` from an array, `TreeNode` from a LeetCode level-order array with `null`), calls the
function and prints the return value as one compact JSON literal (`ListNode` → array, `TreeNode` → level order with trailing
`null` trimmed). The learner's own prints are redirected to stderr during the call.

| Runtime | Files | Prelude / driver |
|---|---|---|
| python-3.12 | `solution.py` | `from typing import *`, `ListNode`, `TreeNode` before the code; driver after |
| node-22-js | `solution.js` | classes before the code; driver after |
| node-22-ts | `solution.ts` | the same, annotated for `tsc --strict` (the image has `@types/node` in `/node_modules`) |
| java-21 | `Solution.java` (the learner's), `Main.java` (driver, JSON parser, `ListNode`, `TreeNode`) | types from the catalog's map |
| cpp-gcc14 | `solution.cpp` | `bits/stdc++.h`, `using namespace std;`, structs, `#line 1` before the code; driver after. Vector and string parameters are named variables, so `byReference` signatures bind |

Line numbers in compiler and runtime messages are shifted back past the prelude (C++ uses `#line`).

## PostgreSQL (PROGRAM only)

A fresh server per attempt inside the container (data directory on tmpfs, unix socket only). `bundle.sqlSetup` runs as the
superuser; then the learner's query runs as a `SELECT`-only role with `default_transaction_read_only = on`,
`statement_timeout = limits.timeLimitMs`, no temp tables. A query starting with a backslash (psql meta-command) is refused. The
setup script failing is reported as `COMPILE_ERROR` (so an author sees the message). The query runs once; each case is
compared with it, so cases of an SQL lab differ only in `expected`. `customInput` is ignored.

Output format (stable): psql unaligned, one header line, one row per line, fields separated by a tab, `NULL` written as
`NULL`, no footer, trailing newline:

```
id	title	price
1	Dune	9.5
2	Emma	NULL
```

## Images

`images/build.sh [image-dir ...]` builds `cinx-runner/python:3.12`, `node:22`, `java:21`, `gcc:14`, `postgres:16` from
`python:3.12-slim`, `node:22-slim` (+ `typescript@5.9.3`, `@types/node@22`), `eclipse-temurin:21-jdk`, `gcc:14`,
`postgres:16`; each adds user `runner` (10001). A test checks that the script tags every image the catalogs name.

## PROJECT labs

A `PROJECT` run is a unit-test run, not a case comparison: the stack's test framework grades a tree of files and the runner
reports every test it parsed (`tests`, with `buildLog`). Learning scores them against the release's test ids and redacts a submit;
the runner decides nothing about points. Outcomes: `OK` (a report with tests, whatever the exit code), `BUILD_ERROR` (no report,
no test, a pytest collection failure, every Vitest file failing to load, or a refused file path; the log says why), `TIME_LIMIT`
(the whole run passed `limits.timeLimitMs`; tests that reported before still count), `INTERNAL_ERROR` (the runner's own failure).

**Stack images** (`images/stack-*/`, tags from `contracts/labs/cinx-lab-stacks.yaml`) bake the libraries in; the grading
container has no network. Node stacks keep `node_modules` in `/opt/stack` (Vitest on `PATH`), Python stacks use pip packages,
the Java stacks a Maven repository at `/opt/m2` warmed by a real `mvn test` of the catalog's template at build time
(`images/template.mjs` writes it into the build context; `mvn -o test` then proves it is complete), and `sql-postgres` PostgreSQL 16
with `cinx-pg-test`, which starts a throwaway server as the sandbox user, loads `schema.sql` then `seed.sql` as role `lab` (no
superuser) and runs pytest with the image's conftest (fixtures `db` and `query`). What the image owns beyond the catalog is copied from
`/opt/stack/overlay` over the work dir: the real `pom.xml` of both Java stacks (the catalog holds a placeholder comment; the pom
puts Maven's build directory under `/tmp`, so the work dir holds nothing a test can write) and the sql stack's `conftest.py`.

**Layout of one attempt** (`project.ts`): one container, work dir a 512 MB tmpfs, `/tmp` 256 MB, memory from the job (at least 256 MB),
no network, the phase A limits, plus `CHOWN`, `DAC_OVERRIDE` and `FOWNER`, which only the root execs use (a non-root exec gets no
effective capability). Then, in order:

1. The attempt's `files` are extracted as the sandbox user (one `tar -x` exec, built in memory by `tar.ts`).
2. As root (`docker exec --user 0`): the fixed files (bundle files of role `READ_ONLY` and `VISIBLE_TEST`, plus `HIDDEN_TEST` unless the purpose
   is `RUN`, plus the stack's own files taken from the runner's catalog, never from the bundle) as `0444` files in `0555` root-owned
   directories; the overlay; `node_modules` (root-owned, one link per package, plus the `.vite` and `.vite-temp` cache directories
   Vite writes to); the report directory `/work/.cinx-report` (mode `0733`: writable, not listable); and `/work` itself root-owned `0555`.
3. The stack's test command runs as the sandbox user with a random per-attempt `{report}` or `{reportDir}` inside that directory, output to
   `/tmp/.cinx-run.log`, under `limits.timeLimitMs` for the whole run. The 90 s allowance on top of it covers only the layout steps.
4. As root, the report is read back (one file, or every `TEST-*.xml` of the directory) and the last 16 KB of the log is taken, with the
   report path scrubbed out of it.

An attempt file is refused (`BUILD_ERROR`, a one-line log, no container) when its path is absolute, has an empty, `.` or `..`
segment, a backslash or a control character, begins with `node_modules` or `.cinx`, does not fit ustar's 255-byte split, or is, contains
or sits under a path the lab owns (every bundle file, hidden tests included, whether or not this purpose writes it; every stack file).

**Test ids.** `<file>::<name path>`: the file is the repository path (Vitest names it in `classname`; pytest's dotted module and Surefire's class
are matched against the project's real paths); the name path is `describe > it` for Vitest, `Class > test` for pytest and `Inner > method`
for a nested Java class. A repeated id gets ` #2`. Status: `<failure>` FAILED, `<error>` ERROR, `<skipped>` SKIPPED, else PASSED. `message` is
the failure's message plus its body (at most five stack frames), 4 KB at most. At most 500 tests are returned.

**Residual risk, stated plainly.** The bar is "reasonable", not a wall. A learner's code cannot edit a test or a stack file, add a file to a
root-owned directory, list the report directory or see hidden tests on a run (they are never in that sandbox). But the code runs in the same
process as the framework: it can read the report path from `process.argv` or the environment of its own process, or patch the framework, and
write a forged report. Learning's scoring by the release's test ids, the redaction of a submit, and keeping every submission's files for the
instructor are the other half of the answer. gVisor (`runsc`) was not exercised.

## ENVIRONMENT labs

A third queue, `runner.lab-session.queue` (DLQ `runner.lab-session.dlq`), is bound to `learning.lab.session.requested` (`LabSessionRequested`: START, STOP) and
`learning.lab.session-run.requested` (`LabRunRequested` kind `ENVIRONMENT`). Its prefetch is `RUNNER_MAX_PARALLEL_SESSION` (default 4) and deliveries run
concurrently, so a long instructor check never blocks a START or STOP. The runner answers with `LabSessionUpdated` (`runner.lab.session.updated`) and
`LabRunCompleted` (with `steps` or `environmentCheck`, outcome `SESSION_GONE` when the machine is gone).

**Images** (`images/env-ubuntu-{base,node,python,java,postgres}`, tags `cinx-lab-env-<id>:1` from the catalog; `images/build.sh env` builds them and the proxy).
Ubuntu 24.04, user `learner` (uid 1000; `sudo` is installed but no rule is baked, a ROOT machine gets its rule when it starts), `socat`, `git curl wget vim nano build-essential`; Node 22 (copied from
`node:22-slim`) + pnpm, Python 3.12 + pip (`break-system-packages`) + venv, JDK 21 + Maven 3.8 (Ubuntu's), PostgreSQL 16. There is no systemd: `lab-entrypoint` starts the services in
`/etc/lab-services` (postgresql), touches `/run/lab-booted` and sleeps; Docker's `Init` is pid 1, and `service nginx start` works. The proxy `http://lab-proxy:3128` is baked into apt, git, pip,
npm and Maven settings and the login profile; the runner also sets it in the container environment. Work dir `/home/learner/lab`.

**Network and proxy.** Every machine, and every throwaway check machine, gets a network of its own: internal (no route out), labelled `cinx.runner.lab.machine=<container name>`, named `cinx-labnet-<id>`,
with an explicit IPAM subnet (a /28) cut from one dedicated pool (`RUNNER_LAB_POOL`, default `10.213.0.0/16`; pick a range the host, VPNs and compose do not use). The runner picks a /28 that no existing network
overlaps, one allocation at a time, and retries when Docker or the host's routes refuse it. Machines therefore cannot reach each other: they share no network, and the proxy refuses the pool on 3128.
`createMachine` creates the network, connects the container `lab-proxy` to it with alias `lab-proxy`, then starts the machine; `remove` removes the machine, disconnects the proxy and removes the network.
At start-up (and on the first START) the runner ensures a normal bridge `cinx-lab-egress` (the proxy's way out) and the container `lab-proxy` (`cinx-lab-proxy:1`, Squid) on it, 3129 published on 127.0.0.1 only.
The proxy is recreated when stopped, built from another image, or given another pool, and is then joined again to the networks of the machines that still run. The old shared `cinx-lab-net` is removed if found.
Squid's config is generated from the catalog's `egress` list (`images/squid-conf.mjs`): port 3128 allows HTTP to 80 and CONNECT to 443 for those hosts only, and refuses private,
loopback, link-local (metadata), CGNAT and the whole pool whatever name resolves there. Port 3129 is the runner's way in to a machine for the preview: it allows only destinations in the pool,
and never a request that comes from it.
**Preview path.** The runner never joins a machine's network (that would put its socket and preview ports in reach of the learner). It always goes through the proxy's 3129: `RUNNER_LAB_PROXY_HOST` and `RUNNER_LAB_PROXY_PORT`
default to `127.0.0.1` and `RUNNER_LAB_PROXY_HOST_PORT` (a runner on the host). In compose the runner joins `cinx-lab-egress` and sets `RUNNER_LAB_PROXY_HOST=lab-proxy`, `RUNNER_LAB_PROXY_PORT=3129`; nothing a machine can reach is on that network.
`RUNNER_PREVIEW_VIA` and `RUNNER_LAB_NETWORK` no longer exist. Compose declares `cinx-lab-egress` and the runner adopts it by name (or creates it when it comes first; if a host runner created it before `docker compose up` complains about labels,
`docker network rm cinx-lab-egress` once, with no machines running).

**A session.** START: bundle, then (the image, capabilities and users of each profile are in [Machine profiles and recipes](#machine-profiles-and-recipes-d2); the next lines describe a ROOT machine) a machine named `cinx-lab-<id>` (hostname `lab-<short id>`, labels `cinx.runner.session`, `.expires`, `.idle`, `.workdir`, `.preview`), 1 CPU, 1 GB RAM and swap, 512 pids, a 2 GB
disk limit where the storage driver takes one (retried without, and logged, where it does not, as on Docker Desktop), `CapDrop ALL` plus the ten capabilities that `sudo`, apt and `service` need
(listed and justified in `labdocker.ts`), no `no-new-privileges` (sudo is setuid), a writable root, its own network only. STARTING (PULLING while a recipe image builds, BOOTING, SETUP), the sudo rule written as root, the setup script as root (timeout from the catalog;
the last 2 KB of its output are the FAILED detail), then READY with `expiresAt = now + minutes`. A repeated START makes no second machine and re-reports. STOP, the length (EXPIRED) and 15 idle minutes
(IDLE; 30 for an instructor's machine) remove the machine and publish ENDED; typing, a file write, a ping and an open socket count as activity. After a restart the runner rebuilds the sessions
from the labels and a `/run/cinx-lab-ready` marker, removes expired and half-built machines and every throwaway one, and ends (ENDED, FAILED) a machine still on the old shared network. Orphan machine networks (no machine of that name) are removed after recovery and by a 5-minute sweep. `RUNNER_MAX_SESSIONS` (6) caps live machines (over it: FAILED). The 5-minute sweep never touches session machines.

**Socket** (`/lab-sessions/{id}/socket?ticket=`). Learning signs a ticket (HMAC-SHA256 with `LAB_SESSION_TICKET_SECRET`); the runner checks signature, kind, session and expiry before the upgrade (bare 401), and a socket
ticket's nonce only once. One socket carries a `bash -l` pty as `learner` (exec with a TTY, resize) and the file operations (shell tools as `learner`: `list read write mkdir rename delete`, 1 MB, paths normalised and under
`/home/learner`, errors `NOT_FOUND DENIED TOO_LARGE BINARY OUTSIDE FAILED`). The root of `/home/learner` itself cannot be deleted or renamed. Dead sockets are dropped by a 30 s ping.
An instructor's test machine (session purpose `AUTHOR`, kept in the container label `cinx.runner.purpose` and read back after a restart; a machine without it counts as `LEARN`) also accepts `{"t":"exec","id","script","label"}`:
the script runs as root in the work directory (same helper as setup and solve, under `timeout` with the catalog's `scripts.solveTimeoutSec`), one at a time per socket, at most 32 KB. The terminal of that socket gets a bold magenta `▶ label`
line, then the output as `out` frames while the script runs (stdout and stderr in arrival order, CRLF; only the first 256 KB, then a yellow note), and a green or red exit-code and time line; nothing is typed into the shell. The reply is `{"t":"exec","id","exitCode","timeMs","output"}` with the first 500 characters,
or `error` `FORBIDDEN` (a `LEARN` session), `BUSY`, `TOO_LARGE`, `TIMEOUT`, `FAILED`. An exec counts as activity for the idle limit.

**Preview** (`/preview/{session}/{previewTicket}/…`). Served from the runner's own origin, never through the gateway, so the page never shares an origin with cinx; learning builds the URL from `RUNNER_PREVIEW_BASE_URL`
(local `http://localhost:8094`; with separate machines that origin must be public, `https://<runner host>`). Every response carries `Content-Security-Policy: sandbox …` (an opaque origin even when opened in a tab) and
`Access-Control-Allow-Origin: *`, the app's `X-Frame-Options` is dropped, HTML gets `Referrer-Policy: unsafe-url`, and a root-relative request (`/app.js`) whose `Referer` names a preview page is forwarded to that session.
Any method is forwarded; WebSocket upgrades are not.

**Grading.** SUBMIT (`sessionId`): every step's check script runs in the live machine as the profile's check user (`checker` on STANDARD, root on ROOT), one at a time, 30 s each, stdout cut to 500 characters, in `LabRunCompleted.steps`; no machine: outcome `SESSION_GONE`.
VALIDATE_ENVIRONMENT: a throwaway machine (bounded by `RUNNER_MAX_VALIDATIONS`, not counted in the session cap, always removed): setup (ROOT only), every check (before), every solve in order (as `learner` with `labctl` on STANDARD, root on ROOT), every check (after), as `environmentCheck`; a machine that cannot be made (bad recipe, failed build, ROOT on runc) is `setupOk: false` with the reason in `setupLog`;
the job's `timeLimitMs` bounds the whole run (`TIME_LIMIT` with what ran).

**Residual risks (ROOT).** The learner is root in effect (sudo) inside a container on `runc`: a kernel or runtime bug is a host escape, so same-host mode is for demos and production needs gVisor (`RUNNER_CONTAINER_RUNTIME=runsc`) on a
separate machine (`runsc` was not exercised). A learner can reach the proxy's two ports on their own network but nothing else of the lab, and the proxy refuses the pool and every private range. Docker Desktop cannot cap a container's disk; a learner can fill its VM, and the session length and
idle limit are the bound. The file checks are lexical: a symlink under `/home/learner` is followed by the machine's own permissions. Preview cookies live on the runner's origin, shared by every session's preview.

## Machine profiles and recipes (D.2)

A lab's `environment.profile` is `STANDARD` (default) or `ROOT` (`contracts/labs/cinx-lab-environments.yaml` `profiles`); `planMachine` (`src/recipe.ts`) decides everything from it.

| | STANDARD | ROOT |
|---|---|---|
| Learner | `learner`, no sudo rule anywhere in the image, `no-new-privileges`, `CapDrop ALL` plus only the union of the chosen services' `capabilities` (none with no services) | `learner` with sudo, the ten `MACHINE_CAPS`, no `no-new-privileges` |
| Image | always a recipe image (even with an empty recipe) | the base image as it is; a recipe image when the recipe is not empty |
| Preparation | the recipe, built into the image; a non-blank `setupScript` is refused (FAILED) | the setup script as root, after the sudo rule is written |
| Check / solve / test machine `exec` | `checker` (no caps, cannot write the learner's files) / `learner` with `labctl` / `learner` | root |
| Runtime | `runc` or `runsc` | `runsc`; on another runtime FAILED "needs the runsc runtime" unless `RUNNER_ALLOW_ROOT_ON_RUNC=true` (dev; logged as a warning) |

**The recipe** (`packages`, `services`, `files`, `learnerScript`) is validated again against the catalog (`normalizeRecipe`): allow-listed packages, services offered on the image, clean relative paths, size limits;
the image's own boot daemons (ubuntu-postgres: `postgresql`) are added as services the supervisor starts. Learning's `recipeHash` is not the cache key: the runner uses `sha256(its scripts, the base image's content id, work dir, recipe, services' definitions)`,
so a rebuilt base or a changed script rebuilds. The image is `cinx-lab-recipe:<key>`.

**Build** (once per key; concurrent starts of one key wait for the same build, at most `RUNNER_MAX_RECIPE_BUILDS` at a time, `RUNNER_RECIPE_BUILD_TIMEOUT_SEC` in all): a container `cinx-lab-build-<key>-<id>` from the base image on its own
network with the proxy, entrypoint `sleep infinity`, `CapDrop ALL` plus the nine capabilities apt needs, `no-new-privileges`. The recipe's files go in as a tar owned by `learner` and the trusted inputs as a root tar under `/tmp/lab-build` (nothing instructor-written is ever
interpreted as root: package names, paths and service commands are files the runner's script reads). Then three execs: **prepare** (root: `apt-get install` of the packages and the services' packages, the supervisor and `labctl`, the services' scripts, `chown` of the learner-editable
paths, user `checker`, no sudo), the **learner script** (as `learner` in the work dir, with the proxy), **finish** (root: clean-up); `docker commit` with `ENTRYPOINT` the supervisor, then the container is removed. A failure is FAILED with the step and the log's tail (2 KB); nothing is committed and the next start tries again.
Unused images: each use re-tags the image `cinx-lab-recipe-used:<key>-<epoch day>`; a sweep at start-up and every six hours removes images unused for `RUNNER_RECIPE_IMAGE_GC_DAYS` (14) days and used by no container. Build containers are recognised by name (no session label) and removed by the start-up recovery.

**Supervisor and `labctl`** (`src/labscripts.ts`, plain bash, `socat` from the base image). The image's entrypoint is the supervisor, Docker's `Init` child and the machine's only root process: it starts each service (`start` from the catalog, run through a root-owned script)
at boot, listens on `/run/lab/labctl.sock` (a root-owned socket in a `root:learner 0750` directory, so only root and the learner reach it), and touches `/run/lab-booted`. `labctl reload|restart|status <service>` sends one line; the handler (root, one per connection) accepts exactly those three verbs and a service id listed in
`/etc/lab/services`, takes a per-service lock, **runs the service's `test` first** (`nginx -t`) and answers `exit code` plus the output: a failing test is refused with the test's output and the service keeps running as it was (restart tests first too, so a broken
config never takes a service down); `status` tries the service's first port. The service commands run with an empty environment, 30 s each, output cut at 8 KB. The runner's `exec` of root commands needs no capability on STANDARD: the work dir comes from the image and is not `chown`ed at start.

**Read-only rootfs: not done.** The learner needs a writable home (clones, `node_modules`) and the editable service paths, and apt-installed files are already in the image, so a read-only root would need volumes for `/home/learner` and every editable path. Residual risk below.

**No root process reads a learner-writable file.** Each service runs as its own user (`SERVICE_RUNTIME` in `src/envcatalog.ts`: nginx `www-data`, redis `redis`, postgresql `postgres`). The supervisor starts it, and runs its start, reload, stop and test, through `setpriv` (`src/labscripts.ts` `lib.sh`): drop to the user and group, pass on only the service's ambient capabilities (nginx: `NET_BIND_SERVICE`), empty environment.
The container's capabilities are therefore only SETUID and SETGID (the supervisor's, to drop) plus those ambient ones; CHOWN, DAC_OVERRIDE and FOWNER are never kept (the runner strips them from a catalog service's list). Everything a service writes (pid, log, cache directories) is made its user's at build time, as root. The supervisor's files are root-owned and not writable by any service user or the learner (Docker regression: nginx `access_log`/`error_log` pointed at the supervisor's scripts, `nginx.conf` or `/etc/passwd` fails the test, nothing changes).
Editable paths are made learner-owned and world-readable (and their parent directory traversable) so the service's user can read what the learner edits.

**Residual risks (STANDARD).** A learner-edited config runs as the service's user: it can make that service misbehave and write what that user may write (`/var/log/nginx`, `/var/lib/redis`, PostgreSQL's data), never root's files. Single-file editable paths (redis.conf) cannot be edited with `sed -i` (no write access to the directory); use `>>` or an editor that writes in place. `checker` reads the learner's tree (`/home/learner` is 0755), so a check cannot assume the learner's files are private from it. Recipe images are shared by key across lessons and instructors.

## Metrics and logs

`GET /metrics` serves the series in `src/metrics.ts`; the stack's Prometheus scrapes it as job `lab-runner`
(`observability/prometheus/prometheus.yml`) and Grafana shows them on the "CINX - Labs runner" dashboard. Labels are fixed
sets in code, never ids.

| Series | What |
|---|---|
| `cinx_lab_sessions{state,purpose}` | machines held now (starting, ready, ending; LEARN or AUTHOR); queued sessions are learning's |
| `cinx_lab_session_start_seconds{result}` | START to READY, or to FAILED |
| `cinx_lab_recipe_build_seconds{result}`, `cinx_lab_recipe_cache_total{result}` | recipe image builds, and lookups that hit the cache or built |
| `cinx_lab_check_seconds{purpose,outcome}` | an ENVIRONMENT submission (`SUBMIT`) or the instructor's check (`CHECK`) |
| `cinx_lab_run_seconds{kind,outcome}` | a CODE or PROJECT attempt |
| `cinx_lab_failures_total{reason}` | `session_boot`, `session_limit`, `recipe_build`, `run_internal`, `check_internal` |
| `cinx_runner_*` | Node's default process metrics |

Logs are one JSON object per line on stdout (`src/log.ts`): `ts`, `level`, `msg`, and `sessionId` or `attemptId` when the line
is about one (read from the message when the caller gives no field), for promtail and Loki.

## Tests

```bash
pnpm typecheck && pnpm test                    # unit tests, no Docker needed
RUNNER_DOCKER_TESTS=1 pnpm test:docker         # real Docker, after images/build.sh and images/build.sh env (about 10 minutes)
```

Unit tests use a fake Docker client (`test/fixtures.ts`): container limits, timeouts, output cut, compile errors,
comparators, the payload checked with Ajv against `LabRunCompletedPayload` in the AsyncAPI file, ack only after the confirm,
nack without requeue, `INTERNAL_ERROR`. The generated Python and JavaScript drivers also run on the host for every value type.
The Docker test grades, per runtime, a PROGRAM "hello", a FUNCTION lab with `int[][]` and one with `TreeNode`, a round trip of
every value type, plus sandbox behaviour (time, output, memory, network, read-only root, non-root) and the PostgreSQL lockdown.

The project tests follow the same split. Unit tests (fake Docker): report parsing for pytest, Vitest and Surefire against real XML
(`test/reports/`), id stability, path refusal, the root-owned layout read from the tar the runner pipes in, hidden tests absent from a run, the
outcome mapping, the log cut, the second queue's declaration, job parsing and the contract's schemas. The Docker suite (`test/project-docker.test.ts`)
runs, for each of the eight stacks, the catalog's template: the solution passes every test, the starter (markers replaced by learning's TODO rule)
fails, and a file that overwrites a test is refused; plus a tamper probe (a test cannot edit a fixed file, create one in the work dir or list the
report directory), hidden tests absent on a run and present on a submit, `TIME_LIMIT`, and `BUILD_ERROR` for a syntax error, a broken import and a Maven
compile error.

The ENVIRONMENT tests follow the same split. Unit tests (fake machines, fake timers): ticket verification (good, bad signature, wrong kind or session, expired, a reused socket nonce), path normalisation and file error codes,
the session lifecycle (START, duplicate START, FAILED setup, the cap, STOP, expiry and idle timers, recovery from labels), the Docker options, message validation, check output cutting, the instructor's check phases, the contract's schemas,
the socket (a real `ws` client against a fake session), the preview (against a local HTTP server) and the generated Squid config. `test/env-docker.test.ts` (in `pnpm test:docker`) uses the built images and the proxy: a ubuntu-base session
with setup as root, a check failing then passing, file operations as `learner`, a pty, `curl https://example.com` failing, `curl -I https://registry.npmjs.org` succeeding through the proxy, metadata refused, apt through the proxy,
limits, STOP removing the machine; two machines unable to reach each other (directly, through 3128 or through 3129) while both reach the registry, their networks removed with them; a streamed script arriving while it runs; the instructor's check on a throwaway machine; a failing setup; a preview through the proxy's runner port; and each image's tools.
