# ENVIRONMENT lab sessions: ticket, socket and preview

The browser reaches a learner's machine in two ways, both served by the runner and both authorised by a ticket that
learning signs. Learning and the runner share one secret, `LAB_SESSION_TICKET_SECRET`; nothing else is shared.

## Ticket

`POST /api/v1/assessments/lab-sessions/{id}/ticket` (learning, the session's owner, status `READY`) answers
`{socketUrl, previews: [{port, label, url}], previewUrl, expiresAt}`. `previews` holds one entry per port the lab names
(at most `preview.maxPorts`, in the lab's order); `previewUrl` is the first entry's `url`, kept for older pages, and null
when the lab names no port.

`POST /api/v1/assessments/lab-sessions/{id}/archive-ticket` (same rules) answers `{archiveUrl, expiresAt}`, where
`archiveUrl` is `<gateway base>/lab-sessions/{sessionId}/archive?ticket=<archive ticket>`.

A ticket is `<payload>.<signature>`:

- `payload` is base64url (no padding) of the UTF-8 JSON `{"sid": "<sessionId>", "uid": "<userId>", "p": "socket" | "preview" | "archive", "exp": <epoch seconds>, "n": "<nonce>", "port": <port>}`,
  where `n` is 16 random bytes in base64url and `port` is present on a `preview` ticket only (a ticket without it, from
  an older learning, means the lab's first port);
- `signature` is base64url (no padding) of HMAC-SHA256(secret, the `payload` string as sent).

| Kind | Lifetime | Use |
|---|---|---|
| `socket` | 60 s | once: the runner keeps the nonces it has accepted until they expire and refuses a second use |
| `preview` | until the session's `expiresAt` | many times: every request of the preview page carries it; it reaches only its own `port` |
| `archive` | 60 s | once, like `socket` |

The runner refuses a ticket whose signature, kind, session or expiry does not match, with HTTP 401 (socket: before the
upgrade) and nothing else in the body.

## Socket

`socketUrl` is `<gateway ws base>/lab-sessions/{sessionId}/socket?ticket=<socket ticket>`. The gateway forwards the path
unchanged to the runner (`runner.base-url`). One socket carries the terminals and the file operations as JSON text frames.

A socket holds up to `machine.maxTerminals` shells, each a `bash -l` of its own, numbered by `term` (1 to that limit).
Shell 1 opens with the socket; the others are opened and closed by the page. A frame without `term` means shell 1, so a
page that knows one shell keeps working.

Browser → runner:

| Frame | Meaning |
|---|---|
| `{"t":"in","term":1,"d":"<text>"}` | keys typed in a shell |
| `{"t":"resize","term":1,"cols":120,"rows":32}` | a shell's size |
| `{"t":"term.open","term":2,"cols":120,"rows":32}` | start shell 2 (or 3) |
| `{"t":"term.close","term":2}` | end that shell and its processes; shell 1 may be closed too while another is open |
| `{"t":"fs","id":"<request id>","op":"list","path":"/home/learner/lab"}` | one directory level |
| `{"t":"fs","id":"…","op":"read","path":"…"}` | a text file, at most 1 MB |
| `{"t":"fs","id":"…","op":"write","path":"…","content":"…"}` | create or replace a text file, at most 1 MB |
| `{"t":"fs","id":"…","op":"mkdir","path":"…"}` | a directory, parents included |
| `{"t":"fs","id":"…","op":"rename","path":"…","to":"…"}` | move a file or directory |
| `{"t":"fs","id":"…","op":"delete","path":"…"}` | a file, or a directory with its content |
| `{"t":"ping"}` | keep-alive; also counts as activity |
| `{"t":"exec","id":"<request id>","script":"<bash>","label":"Script kiểm · 1. Cài nginx"}` | an instructor's test machine only (`AUTHOR` session): run the script as root, its output streamed to the terminal under a header line with the label |

Runner → browser:

| Frame | Meaning |
|---|---|
| `{"t":"out","term":1,"d":"<text>"}` | a shell's output |
| `{"t":"exit","term":1}` | that shell ended (`exit` typed or `term.close`); with no shell left the page may open a new socket |
| `{"t":"term.open","term":2,"ok":true}` | the shell started; `{"t":"term.open","term":2,"ok":false,"error":"LIMIT" \| "OPEN" \| "FAILED"}` when the limit is reached, that number is already open, or it could not start |
| `{"t":"fs","id":"…","ok":true,"entries":[{"name":"server.js","dir":false,"size":812,"writable":true}]}` | `list` |
| `{"t":"fs","id":"…","ok":true,"content":"…","writable":true}` | `read` |
| `{"t":"fs","id":"…","ok":true}` | `write`, `mkdir`, `rename`, `delete` |
| `{"t":"fs","id":"…","ok":false,"error":"NOT_FOUND" \| "DENIED" \| "TOO_LARGE" \| "BINARY" \| "OUTSIDE" \| "FAILED"}` | any failure |
| `{"t":"exec","id":"…","exitCode":1,"timeMs":412,"output":"<output, first 500 characters>"}` | the script finished; `output` is stdout and stderr together, and the terminal got the same text as `out` frames while the script ran (streamed, only the first 256 KB; the reply comes after the footer line). `exitCode` is null when the script was killed. On failure `{"t":"exec","id":"…","error":…}`: `FORBIDDEN` (a learner's session), `TOO_LARGE` (over 32 KB), `BUSY` (one already running on this socket), `TIMEOUT` (the catalog's solve timeout), `FAILED` (the runner could not run it) |
| `{"t":"session","status":"READY" \| "ENDED","expiresAt":"…","endReason":"STOPPED" \| "EXPIRED" \| "IDLE" \| null}` | sent on connect and when the machine ends; the socket closes after `ENDED` |

Rules the runner applies:

- The shell is `bash -l` as `learner` in the lab's work directory, with `TERM=xterm-256color`.
- File operations run as `learner`, so the machine's own permissions apply (`DENIED`); paths must be absolute, normalised and
  under `/home/learner` (`OUTSIDE`). A file with a NUL byte in its first 8 KB is `BINARY`.
- Typing, a file write, an `exec` and an open socket all count as activity for the idle limit.
- `exec` runs at most one script at a time per socket; scripts are at most 32 KB. Its output goes to shell 1, or to the
  `term` the frame names.

## Preview

`previewUrl` is `<runner preview base>/preview/{sessionId}/{preview ticket}/`. It is served from the runner's own origin,
never through the gateway, so a learner's page never shares an origin with cinx; the page shows it in an iframe sandboxed
without `allow-same-origin`. The runner forwards the request to the port its ticket names, which must be one of the
lab's preview ports. HTML answers carry
`Referrer-Policy: unsafe-url`, and a request for a root-relative path (`/app.js`) whose `Referer` names a preview URL is
forwarded to that same session, so pages that use absolute paths still load. WebSocket upgrades (dev servers' hot reload)
are not forwarded in v1.

## Archive

`GET /lab-sessions/{sessionId}/archive?ticket=<archive ticket>` (through the gateway, like the socket) answers the lab's
work directory as `<workDir name>.tar.gz` with `Content-Disposition: attachment`. The runner builds it as `learner`, so
it holds what the learner can read; unreadable files are skipped. Over 50 MB compressed it stops and answers 413 with
nothing else in the body; a session that is not `READY` answers 409. Building it counts as activity.
