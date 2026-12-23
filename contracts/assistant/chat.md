# CozX chat contract

All routes use `/api/v1/assistant`. Only one frame format is served. The route version is independent of the SSE payload version.

## Start a turn

Send `POST /chat` with an `Idempotency-Key` equal to `clientRequestId`. The authenticated account owns the key across sessions. The first message may omit `sessionId`. Reuse the exact request after a network failure. A changed body with a used key returns HTTP 409.

```json
{"placement":"lesson_player","message":"Tóm tắt bài này","clientRequestId":"ask-001","scopeCourseId":"c1","context":{"platform":"web","courseId":"c1","lessonId":"l1"},"attachments":[{"version":1,"kind":"lesson","id":"l1"}]}
```

At most two references accompany a page. The session scope remains when the page chip is removed. Lab, submission, question and review scopes also use an object ID. Retrieve the most recent accessible conversation with `GET /sessions?placement=lesson_player&courseId=c1&limit=1`. Object-specific panels add `scopeId`. A previously selected session takes precedence when it is still accessible.

## Read or resume

```text
id: 0
event: session
data: {"v":2,"turnId":"t1","seq":0,"data":{"sessionId":"s1","turnId":"t1","persona":"learner"}}

id: 1
event: text_delta
data: {"v":2,"turnId":"t1","seq":1,"data":{"delta":"Chào bạn"}}

id: 2
event: done
data: {"v":2,"turnId":"t1","seq":2,"data":{"answer":"Chào bạn","credits":1,"context":{"tokens":320,"limit":32768,"warnAt":0.75,"compactAt":0.85}}}

```

Accept the next contiguous sequence for the current turn. Ignore duplicates. Resume with `GET /turns/t1/events?after=1` after consuming event 1. A `text_reset` replaces accumulated text. A terminal `done` or `error` ends the stream. Disconnection leaves the task running. Request cancellation with `POST /turns/t1/cancel` and wait for the winning terminal event.

Replace local state from `GET /turns/t1/snapshot` when a gap persists. The cursor covers the turn and event log. Linked jobs are read independently and may advance after the answer.

```json
{"turnId":"t1","sessionId":"s1","status":"RUNNING","answer":"Chào bạn","lastSeq":1,"events":[],"jobs":[],"errorCode":null}
```

Deleting a conversation returns HTTP 409 with `SESSION_HAS_ACTIONS` while it holds a pending proposal, draft, or active action. A running turn or compaction returns `SESSION_BUSY`. A credit hold awaiting review returns `BILLING_REVIEW`.

Tool events pair by `callId`. The public `tool_start` event carries an empty `input` object even on replay. For example a result can contain `{"version":1,"status":"COMPLETED","ok":true,"name":"materials_search","callId":"call1"}`. A `material_sources` event lists file, locator, one-based segment and total when known. A `source_window` identifies the first and last transcript cues and whether retrieval was truncated. Neither implies that the entire document was used.

Explicit learner retries of eligible failed reads use a fresh key, the same session, unchanged inputs and `retryOfTurnId`. A new charge may apply. A retry cannot replay an approval. For quota errors, display `resetsAt` only when supplied by the relevant billing source. A capability limit has its own error code.

## Course cards

A learner course search can emit up to three `link` events before `done`, also returned in session replay.
Example payload for an event with kind `course`

```json
{"kind":"course","courseId":"c1","title":"Python","thumbnail":null,"price":0,"rating":4.8,"durationMin":90,"enrolled":false}
```

Use the catalog ID for internal navigation. Optional metadata can be null. Enrollment is a snapshot at search time.
The target page checks access again. Older answers without these events remain text.

## Reply language

Web and mobile send the optional `context.uiLanguage` (`vi` or `en`). The admin UI currently sends `vi`.
Use the requested reply language, then the latest clear message, retained conversation and UI language, falling back to Vietnamese.
The same choice applies to server-generated fallback messages. A lesson outline may carry a separate
`lessonLanguage` for the background writer. Approving the outline does not change the language of the lesson.
