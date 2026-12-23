# assistant

The CINX AI assistant: one agent loop serving learners, instructors and staff from a panel on the page they are on. The design is in [ADR 0001](../docs/adr/0001-assistant-service.md).

## Layout

| Path | What it holds |
|---|---|
| `app/agent/` | Capability registry, persona resolution, the Pydantic AI agent loop, prompts, the router and the two lanes |
| `app/capabilities/<persona>/` | One module per capability: its tools, instructions and any action types it may propose |
| `app/actions/` | Pending actions: proposal, approval rules, audit, DBOS execution |
| `app/sessions/` | Sessions, turns, the chat orchestration and SSE events; `runner.py` runs each turn apart from its request and logs its events |
| `app/governance/` | Kill switches, AI policy acceptance |
| `app/security/` | JWT verification, authorization freshness, token exchange |
| `app/tools/http.py` | Calls to domain services with an exchanged token |
| `app/messaging/` | Transactional outbox and its RabbitMQ relay |
| `evals/` | Capability eval suites (`evals/capabilities/<suite>/cases.json`) and the harness |

## Learner capabilities

| Capability | Pages | What it does |
|---|---|---|
| `learner.course_search` | all learner pages | Ranked course search (recommendation), keyword fallback |
| `learner.learning_path` | all learner pages | Builds a path draft phase by phase (`learning_path_start`, then `learning_path_add_phase` per phase) or proposes changes to an existing path; the learner approves |
| `learner.policy_qa` | all learner pages | Answers from CINX policies with the source (pgvector, `user.policy.*` events) |
| `learner.lesson_tutor` | lesson player | Socratic tutor grounded in the lesson transcript around the playback position |
| `learner.progress_coach` | all learner pages | What to study today, from courses, study plan, goals and streak |
| `learner.lab_tutor` | lab player | Explains the knowledge behind the lab and what an error means |
| `learner.product_guide` | all learner pages | Where to click in the app, from the guides in `seeds/product_guides`; instructors and staff have their own |
| `learner.quiz_review` | lesson player, course | Explains submitted attempts; never reveals answers the course hides |

On the lab player every capability is held to one rule: no steps, commands or code that complete a task
(`app/agent/prompts.py`, `LAB_RULE`).

Policies published before the assistant ran are loaded with `python scripts/backfill_policies.py`.

## Lanes

Code does part of the work before the agent loop:

| Lane | What it does |
|---|---|
| Grounded (`app/agent/grounded.py`) | The router (`app/agent/router.py`) picks the capability in one model call that reads the message, the talk so far and the page; a page with one capability needs no call, and a failed call falls back to the conversation's capability, then the page's own. The same call restates a follow-up as a full question, which the searches use. A policy question is searched by code and answered in one call; the lesson transcript, the lab and the how-to guides are read by code on every turn that uses them, a course search with its results, a progress question with the learning overview, a quiz question with the latest attempt |
| Planned (`app/agent/planned.py`) | A new learning path is planned in two model calls and written by code; the limits the learner stated are part of the plan and checked |

A conversation that stays in its capability, and anything that fails to route or to plan, runs the agent unchanged.
`assistant_turn_route_total{how}` counts how turns were routed and
`assistant_turn_route_overridden_total{routed,final}` the ones that ended in another capability. `python -m evals.router [runs]`
measures the router on the configured model: run it after changing a capability's title or description, or the model.

A capability with an answer check sends its text once, after it passed, instead of streaming text that may be taken
back.

A run is held to the step limit of the capability it chose (past it, the model gets no more tools).
`assistant_model_retries_total{capability,reason}` counts why the model had to redo an answer and
`assistant_tools_withdrawn_total{reason}` how often tools were taken away (a repeated call, the step limit).

## Instructor writing

The lesson chat's look, layout and drawing tools and their catalogue appear only after the model opens them with
`open_look_tools`, so a content edit sends much less.

A lab asked for in chat (CODE, PROJECT or ENVIRONMENT) is written by one writer call of at most
`LAB_DRAFT_MAX_OUTPUT_TOKENS` (40000, reasoning included), with one retry, inside the turn and charged with it. It is
grounded on the course materials when search finds relevant ones. Practice questions of one job are
written three at a time and recorded in order.

**Switching the embedding model.** Search reads only rows of the configured model, so it finds nothing until they are
rebuilt: change the settings, then run `python scripts/backfill_policies.py` and `python scripts/requeue_transcripts.py`
in one sitting, and measure the score floors again.

## CozX deployment

Run the Assistant with one serving process. Drain the previous process before startup. Deploy the Learning participation and operation lookup endpoints first. Apply the Alembic migrations (`alembic upgrade head`, through `0023_draft_dispatch`). Resolve duplicate running turns before migrating. The migration preserves ambiguous legacy sessions without inferring a course or object when IDs disagree. A scoped panel cannot restore these sessions.

Deploy web, mobile and admin together with Assistant. Require a client update before using chat. Keep the existing Gateway path and disable buffering for SSE. See the [chat contract](../contracts/assistant/chat.md). Rolling back requires matching clients and server. Keep the expanded schema and ledger until outstanding holds have been reconciled.

From the assistant directory, run `python -m scripts.seed_product_guides` with the production embedding model and database configured for the target environment. Review indexed, unchanged and archived counts. The how-to capability is on by default (`PRODUCT_GUIDES_ENABLED`); until this command has run it answers that no guide was found. Its description lists the titles in the manifest, so a new guide is offered after a restart. Explicit capability overrides take precedence. Increment the guide revision when instructions change. Retire a guide using `active=false` and keep its entry in the manifest. The same command rebuilds embeddings after a model change. Guide data is internal.

At startup, interrupted turns with unknown cost leave a hold in `REVIEW`. Inspect it with `python -m scripts.reconcile_turn TURN_ID`. After checking provider usage, add `--credits N` for the verified integer amount, including zero when a release is justified. Reconciliation is atomic and only accepts a pending review. Never reissue a model call to determine its cost.

Approval tokens stay in memory. An unstarted approval returns to the decision queue. For a write with an unknown outcome, the approver can reopen the action. Learning path creation is reconciled by the original operation key. Other destinations require manual verification when no lookup exists. Never resubmit an uncertain write under a new key.

## Turns and what the page sees

- A turn runs in its own task (`TurnRunner`). The client that started it only reads its log (`agent_turn_event`), so
  leaving does not stop it. `GET /api/v1/assistant/turns/{id}/events?after=<seq>` resumes the stream,
  `GET /turns/{id}` says where it stands, and `POST /turns/{id}/cancel` stops it. Every SSE frame carries `id: <seq>`.
- Turns left running by a stopped process end as `INTERRUPTED` at the next start. The learner's token lives in memory
  only, so nothing carries them on.
- A tool that writes a draft returns `changed`, and an executed action returns `changed` too (`ActionType.changes`).
  The client refreshes and marks exactly that.
- `share_link` gives the learner a card to another page (a path, the draft, a lesson at a second). Every id is checked
  against learning, and the agent never moves the page itself.

## Adding a capability

1. Write its tools as `async def tool(ctx: RunContext[AgentDeps], ...)`, calling services through `ctx.deps.client` and proposing writes through `ctx.deps.propose`.
2. Register a `Capability` with its persona, placements, permissions, action types and eval suite (and step caps, if its job takes longer). Register any new `ActionType` with its approver rule, executor and `changes`.
3. Add `evals/capabilities/<suite>/cases.json` and run it until it meets its threshold before enabling it.

## Run locally

```bash
docker compose --profile assistant up -d postgres          # from cinx/
# A model: vLLM on a GPU host (docker compose --profile gpu up -d vllm),
# or any OpenAI-compatible endpoint via LLM_BASE_URL / LLM_DEFAULT_MODEL / LLM_FAST_MODEL.
cd assistant
pip install -r requirements-dev.txt
alembic upgrade head
uvicorn app.main:app --port 8092
```

Settings come from `../env/local.env` and `.env` (see `app/core/config.py`). The service never changes its own schema at startup.

## Models

Which model a turn runs on is the model catalog's answer (`app/models/service.py` › `ModelCatalog.resolve`), from a
reference kept on the conversation: `auto`, `platform:<entry>` or `own:<entry>`.

- **`auto`** is the capability's tier (`ModelTier`). An admin may assign a catalog entry to each tier; a tier with no
  entry runs on `LLM_DEFAULT_MODEL` / `LLM_FAST_MODEL` at `LLM_BASE_URL`, so an empty catalog changes nothing.
- **`platform:<entry>`** runs on the provider key an admin entered and is paid in credits by the entry's weights.
- **`own:<entry>`** runs on the user's own key for Anthropic, OpenAI or Google (`app/models/keys.py`) and holds no
  credits. A refused key ends the turn with `MODEL_KEY_INVALID`; nothing falls back to the platform's model.
- Background work a user starts (lesson drafts, practice questions) follows the same choice
  (`app/models/jobs.py`); suggestions always run on `auto`.

Keys are sealed with AES-256-GCM under `ASSISTANT_VAULT_KEY` (`app/models/vault.py`); without it no key can be stored
and the key routes answer 503. Provider classes are built in `app/llm/gateway.py` › `build`: OpenAI's own models go
through the Responses API, OpenAI-compatible servers through Chat Completions.

pydantic-ai is pinned (`requirements.txt`): a tool call or an answer sent back to the model is stored as a tool return
with outcome `retried` or a `retry-feedback` part since 2.6x, and as a `retry-prompt` part in turns stored before.
`app/agent/turns.py` › `returned` and `sent_back` read both; use them instead of matching `part_kind`.

## Credits

Usage is metered in CozX credits on `assistant.credits` (unit `CREDIT`), one pool for every placement and background job: one credit is 1,000 tokens weighted per model, `ceil((input x w_in + output x w_out) / 1000)`, with weights from `LLM_MODEL_WEIGHTS` (default 1 and 4). A turn holds `AGENT_TURN_CREDIT_CAP` before it starts and is charged what it used when it ends. Entitlements arrive from Commerce as `commerce.subscription.entitlements.changed` snapshots.

Each model's context window is `LLM_MODEL_CONTEXT[model]` when set, else the `max_model_len` the model server lists at `/v1/models` (vLLM), else `LLM_CONTEXT_WINDOW_FALLBACK`. A turn reports how much of it its last model request used (`done.context`). Before a turn, a conversation whose last turn filled `AGENT_COMPACT_AT` of the window is compacted: the fast model summarises all but the last `AGENT_COMPACT_KEEP_TURNS` turns, and the summary replaces them in the model's history. `POST /sessions/{id}/compact` does the same on request; both are charged like a turn.

## Lesson styles

The look of AI lessons (spec `docs/2-product/features/ai-lesson-styles.md`) is stored by learning; the assistant only
writes into it.

- Scenes carry `cues` (per on-screen line, the index of the narration sentence that speaks it), code `steps`, a
  `layout` (`slot-N` or an author's variant id), an optional `page` (a layout variant drawn for that scene alone),
  `illustration` (SVG node data) and `label` (a short tag). Sentences are split by `app/lesson_drafts/sentences.py`
  exactly as render does it; the shared cases are `cinx/contracts/lesson-style/sentences.fixture.json`.
- The model never writes cue numbers. It writes beats: each on-screen line with the words said as it appears, a code
  scene's walk (lines typed while each sentence is said) and highlights, each with its words. `lesson_drafts/beats.py`
  joins them into the narration in screen order, so every cue is exact by construction. `lesson_drafts/alignment.py`
  checks the wording (a line and its words share a content word; the code's values are said as written, a fixed date
  is not "today"); a scene worded off is sent back once and the better answer kept, never a failed draft. CozX edits
  send the same beats (`lesson_draft_edit`); narration CozX sends as one block is matched line by line
  (`alignment.match_cues`).
- One authoring path (BR-AIC-19): every draft comes from the chat (outline, approval, `lesson_draft_start`) and is
  written scene by scene (`service.py` › `_write_outlined`). Direct creation (`POST /lesson-drafts`), batch drafting
  (`/lesson-draft-jobs`, `LessonDraftJob`), the model-made outline (`_plan`, `write_outline`) and their workflows are
  gone; migration `0019_lesson_layers` drops `lesson_draft_job`.
- Slots (BR-AIS-18, 30): a scene is written with `layout: "slot-N"`. The scene writer reads the variants that apply
  (name and `useWhen` per kind: the lesson's own set, else the course's, else family A's from
  `layouts/family-a.json`) and answers `slot`; code only falls back to `slot-1` when it gives none or one out of range.
  The background job holds no user token, so `lesson_draft_start` reads the course style with the user's token and
  stores `layouts.hints_of(set)` on the draft (`lesson_draft.layout_hints`); `layouts.applicable` picks the list. A
  slot whose variant has an illustration region goes to the first plain one when the scene got no drawing, and the
  other way round (`layouts.settle_slot`). A scene an author pinned keeps its explicit id. Editing never re-picks
  layouts, so a new layout set needs no pass over the draft.
- Art direction (UC-AIS-10, BR-AIS-33 to 37): `design_course_art` writes one idea for the course
  (`art_direction.py`: concept, type, colour, avoid, palette, font; the brand kit's `brandColor` pinned), draws its
  motif (`draw_motif`, the illustration writer with the motif limit from `layout-metrics.json`), then a layout set
  whose prompt opens with the idea (`layout_writer.art_direction_text`), and saves all of it as one style version with
  a `style_changed` card of kind `artDirection`. Redone variants and scene pages read the idea from the style too.
  `layout_check.py` knows the vocabulary: `glyph`, `motif` and `pattern` decor and region `emphasis`.
- Component styles (UC-AIS-11, BR-AIS-38 to 42): the idea also picks the style's `backdrop` (now with `paper`) and one id
  for each of five page parts, `artDirection.components` = {frame, code, card, list, heading}. The ids are `Literal`s read
  from `contracts/lesson-style/components.json` (`art_direction.py` › `ComponentStyles`; a test pins them to the file), so
  the reply schema lists them and an unknown id is sent back like any shape fault; the idea prompt carries the guide's part
  "Components and the frame" and each style's one-line description (a frame also says its progress). "Thử ý khác" makes a
  new idea and so picks again. `update_course_style` takes a `components` patch (any subset, in a call of its own): it
  merges into `artDirection.components`, saves a new version and shows a `style_changed` card of kind `components` with
  before and after (undo saves `before` again, like the other kinds). A course with no art direction changes nothing and
  is offered `design_course_art` (the concept is required wherever an art direction is stored); a course on "Theo mẫu của
  tôi" changes nothing. `layout_check.py` fits text to what is left after the `takes` of the heading, code and list styles
  (`check_layout_set` and `check_variant` take `components`; `code_room` too).
- Illustrations (UC-AIS-09, BR-AIS-31): the scene writer may mark a scene (`illustrate`, a short idea) while the
  lesson's allowance lasts (one for every three scenes, `illustrations.allowed_for`). The job draws it right away with
  a separate structured call (`illustrations.draw`: the guide's illustration section, one example, palette roles only,
  a 0-100 box, at most 80 nodes), so the earliest marked scenes get the drawings. `check_illustration` drops a bad
  drawing after one send-back, never failing the draft; every call is charged as the job's usage. A drawing is stored on
  `scene.illustration` as `[shape, {attributes}]` nodes.
- Lesson and scene layers (BR-AIS-29): the draft has `layoutSet` (column `layout_set`, shown by `view()` and by
  `GET /internal/lesson-drafts/{id}` for learning's build snapshot). `DraftPatch.layoutSet` replaces it (an object) or
  removes it (`null`); absent leaves it. `UpdateScene` takes `page`, `illustration` and `label` the same way. Both go
  through `layout_check` (shape and rules, not the text fit: the font is not known in a patch) and
  `illustrations.check_illustration`; 400 on a fault.
- Own palettes (BR-AIS-20): both style tools accept a full palette of 14 `#RRGGBB` roles besides a preset id; it goes
  through learning's check like a preset. `update_course_style` also switches the course's icons on or off
  (`style.icons.enabled`, BR-AIS-28), and a proposed look keeps the course's layout set and icon switch.
- Icons (BR-AIS-26..28): `lesson_drafts/icons.py` loads every `contracts/lesson-style/icons/*.json` pack (the folder is
  `LESSON_STYLE_CONTRACT_DIR`, by default the repository's `contracts/lesson-style`, or `/contracts/lesson-style` in the
  image, which `Dockerfile` copies there), indexes the Vietnamese and English tags without accents, and offers the scene
  writer a shortlist of about 24 for bullets, compare and takeaway scenes. The model picks `icon` per point or column;
  an id the library does not have is dropped, in the writer, in `beats.compose` and in `lesson_draft_edit` (`icons` on
  an update op, `icon` on beats). Rewriting a scene's lines without icons clears its icons.
- Layout sets and pages (UC-AIS-07, BR-AIS-21..25, 29): the layout writer (`lesson_drafts/layout_writer.py`) is one
  structured call whose context is `layout-guide.md`, a summary of `layout-metrics.json`, two reference sets from
  `layouts/`, the topic, the style and the text of the lesson or the course's drafts. Sets are on the 24 x 12 grid (a set
  without `grid` is the older 12 x 6 and is read by scaling its cells by two). `layout_check.py` checks the shape and
  the rules: cells in the grid (a `bleed` decor shape may run past the edge), text never over text, text over an
  illustration or a strong decor shape (above 0.3 opacity; brand and deep stay quiet on a dark page) only on a surface,
  roles per kind from the metrics, layers and turns (at most 12 degrees, never body text or code), 2-6 variants per
  kind each with a `useWhen`, ids unique and never a slot or family-A name, and a text-fit estimate at the smallest size
  from `glyph-widths.json` (a rotated region on its unrotated box, a label as a chip without vertical padding). A cell
  one past the grid is clamped, anything else is sent back once, and the better answer is kept; a set that never passes
  is not applied. Tools, all only when the instructor asks (BR-AIS-24) and all refused for a course on its PowerPoint
  template (BR-AIS-25): `design_course_layouts` and `revise_course_layout` (saved in learning with the caller's token,
  owner or manager; card `style_changed` with `kind: "layouts"`), `design_lesson_layouts` (written to the draft's
  `layoutSet` through the draft edit path, so anyone who can edit the draft can; card `kind: "lessonLayouts"` with
  `{draftId, version, before, after}`), `design_scene_page` (`scene.page`; card `kind: "scenePage"` with `{draftId,
  version, sceneId, before, after}`) and `draw_scene_illustration` (`scene.illustration`; removal is `lesson_draft_edit`
  with `illustration: null`). `version` on those cards is the draft's version after the change, which the web patches
  with `before` to undo. The inner calls run on the turn's own model and usage.
- `python -m evals.lesson_layouts [--dry-run] [--verbose]` checks every reference set of the contract, designs sets for
  a few briefs and one scene's page, and reports the check's pass rate, the first-try rate and the problems left.
  `python -m evals.lesson_author [--dry-run] [--verbose]` drafts its cases from a fixed outline each, with slots and
  drawings, and reports alignment, the share of cued lines whose own sentences speak them: lexical (`alignment.aligned`,
  which misses paraphrases) and judged by the model, which the floor applies to; a dry run also needs its scripted drawing
  to pass.
- `instructor.lesson_author` has `propose_course_styles` (three looks from the presets in `lesson_drafts/style_presets.py`,
  each checked by learning's `POST /api/v1/learning/instructor/lesson-styles/check`; the owner's READY PowerPoint
  template replaces the third) and `update_course_style` (a change from the same catalogue, saved with the user's own
  token, so learning's role check applies). They emit the cards `style_options` (a waiting card) and `style_changed`.

## Verification scripts

The scripts never print a secret or a token; `e2e_infra.py` uses throwaway infrastructure.

- `scripts/verify_token_exchange.py`: checks token exchange and service tokens against a running auth service (`AUTH_URL`, default `http://localhost:8888`); it needs an existing account and the assistant client secrets in the environment.
- `scripts/e2e_infra.py`: chat, approval through DBOS, the audit trigger, the outbox relay, the entitlement consumer and credits on a real Postgres and RabbitMQ, with a scripted model (no tokens spent). Run `alembic upgrade head` on an empty database first.

## Tracing

Set `OTEL_EXPORTER_OTLP_ENDPOINT` (for example `http://localhost:4318`, Tempo from `docker compose --profile observability up -d tempo grafana`). Spans carry model, token counts and tool names, never prompt or answer content.

## Evals

```bash
python -m evals.harness --suite learner_course_search --k 3
```

`--out runs.json` keeps every answer with its time and tokens. `python -m evals.conversations --out chats.json` runs
multi-turn conversations for a person or a grader to read, and `python -m evals.router` measures the router.

The harness drives the real agent against the configured model, with a fixed catalog in place of learning. A case passes only if all `k` runs pass (pass^k). The suite fails below `EVAL_PASS_K_THRESHOLD` (default 0.9).
