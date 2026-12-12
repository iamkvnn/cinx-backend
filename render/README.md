# render

Node 24 + TypeScript worker that turns an AI lesson draft into files. No database, no HTTP API of learning's: it
consumes one request event and answers with one result event. Four kinds of build (flow `ai-lesson-authoring`):

| `kind` | Makes | Output keys it needs |
|---|---|---|
| `READING_PDF` | a reading PDF from the print page | `pdf` |
| `VIDEO` | a narrated MP4 and its WebVTT subtitles | `video`, `subtitles` |
| `SLIDES` | a landscape slides PDF and an editable PPTX | `pdf`, `pptx` |
| `VOICE_SAMPLE` | one sentence spoken in an instructor's own cloned voice, as a WAV | `audio` |

```
learning ──learning.lesson.build.requested──▶ render.lesson-build.queue ──▶ render
                                                       │ headless Chromium ──▶ <RENDER_BUNDLE_URL>/print.html (cinx-web)
                                                       │ PutObject ───────────▶ bucket, key = outputKeys.pdf
learning ◀──render.lesson.build.completed | .failed── cinx.domain.events
```

| | |
|---|---|
| Consumes | `LessonBuildRequested` v1: exchange `learning.events.exchange`, key `learning.lesson.build.requested`, queue `render.lesson-build.queue`, DLQ `render.lesson-build.dlq` through `dlx.exchange`; manual ack, prefetch `RENDER_MAX_PARALLEL` (1) |
| Consumes | `BrandTemplateImportRequested` v1: key `learning.brand-template.import.requested` on `learning.events.exchange`, queue `render.template-import.queue`, DLQ `render.template-import.dlq`; its own channel, manual ack, prefetch 1 (see [Template import](#template-import)) |
| Consumes (not in the contract yet) | `learning.lesson.build.cancel.requested` `{"buildId": "<id>"}` on `learning.events.exchange` (topic). Each worker binds its own exclusive, non-durable, auto-delete queue (server-named), no ack; see [Cancellation](#cancellation) |
| Publishes | `LessonBuildCompleted` (`render.lesson.build.completed`), `LessonBuildFailed` (`render.lesson.build.failed`) and, for VIDEO, `LessonBuildProgress` (`render.lesson.build.progress`) on `cinx.domain.events`: persistent JSON, publisher confirm, `mandatory`, headers `eventId`, `eventType`, `eventVersion`, `aggregateType: LessonBuild`, `aggregateId: <buildId>`, `occurredAt`. A progress event that cannot be sent is logged and dropped. For an import: `BrandTemplateImportCompleted` (`render.brand-template.import.completed`) and `BrandTemplateImportFailed` (`.failed`) on `cinx.domain.events`, the same headers with `aggregateType: BrandTemplate`, `aggregateId: <templateId>` |
| HTTP | `GET /health` on `RENDER_PORT` (8095): 200 `{"status":"UP"}` while the consumer is connected, else 503. `GET /metrics`: Prometheus text (`cinx_render_*`). `GET /audio/<buildId>/<sceneId>.wav`: a running VIDEO build's narration, and `GET /asset/<buildId>/<name>`: a running build's style images, for the renderer's own Chrome only (see below) |
| Contract | `contracts/asyncapi/cinx-events.yaml`: channels `lessonBuildRequested`, `lessonBuildProgress`, `lessonBuildCompleted`, `lessonBuildFailed` |

## One build

1. Parse the body. No JSON or no `buildId`: nack without requeue (DLQ). A `buildId` with a body that breaks the contract
   (bad `kind`, no scene or more than 40, a scene of an unknown kind, `outputKeys.pdf` missing; `outputKeys.audio` for a `VOICE_SAMPLE`) is answered `INVALID_REQUEST` and acked.
2. `READING_PDF`: print the scenes (below). A page that fails or never becomes ready: `RENDER_FAILED`. Upload the PDF to
   `outputKeys.pdf` (`UPLOAD_FAILED` on failure).
3. `SLIDES`: print the same page with `mode: "slides"` and build the PPTX; upload both.
4. `VIDEO`: see [Video](#video).
   `VOICE_SAMPLE`: see [Own voice](#own-voice). No browser, no Remotion, no PDF.
5. Publish `completed` with `files: [{role, key, contentType, bytes}]` (`pages` for a PDF, `durationSeconds` for a video or a voice sample) and
   `rendererVersion` (`version` of `<RENDER_BUNDLE_URL>/version.json`, else `unknown`). Ack only after the broker confirmed. If it
   never does, the delivery is requeued after a pause; learning dedups on `eventId`.

## The print page contract (cinx-web)

The scenes are drawn by cinx-web, never by the worker. The bundle must serve `print.html`, and the worker:

1. launches Chrome Headless Shell and opens `<RENDER_BUNDLE_URL>/print.html`;
2. before any page script runs, sets `window.__CINX_LESSON__ = { lessonTitle, language, scenes, style? }` (`language` is `vi` or `en`;
   `scenes` are the contract's `LessonScene`s, rebuilt from their known fields only, `layout`, `cues` and `steps` included;
   `style` is the course's style when it has one, see [Styles and cues](#styles-and-cues));
3. waits until `document.body.dataset.ready === "true"` (at most `RENDER_READY_TIMEOUT_MS`);
4. prints with `page.pdf({ format: "A4", printBackground: true })`, so the page lays itself out with `@media print`
   and `break-before` / `break-after` between scenes.

The page must set `data-ready` only when fonts, images and layout are final, and should also serve `version.json` (`{"version": "..."}`).
The payload is data: the worker never executes code from a request, and it blocks every request whose origin is not the
bundle's (or listed in `RENDER_ALLOWED_ORIGINS`), so a page cannot pull in anything else (BR-AIC-12).

## Slides

PDF: the print page again, but `window.__CINX_LESSON__.mode` is `"slides"`: one scene per landscape page. The worker prints with
`width: 13.333in, height: 7.5in, preferCSSPageSize` (an `@page` size in the page wins), and still sends each scene's `narration`
in the payload, so in `slides` mode the page must leave it out. The reading PDF payload has no `mode` field.

PPTX (`src/slides/pptx.ts`, PptxGenJS): 16:9, one slide per scene, real text boxes (nothing is a picture, so an author can edit
all of it). Layouts: `title` (heading and the lines as a subtitle), `bullets`, `code` (the code in a Courier New box on a dark
fill, its lines as a caption above), `compare` (up to four columns, side by side; without columns the lines become bullets),
`takeaway` (the lines large and centred). The scene's `narration` is the slide's notes. Content type
`application/vnd.openxmlformats-officedocument.presentationml.presentation`. Learning serves it to course editors only (BR-AIC-22).

With a template style (`style.template.sourceKey`) the PPTX is built by `src/slides/pptx-template.ts` instead; see [Template PPTX](#template-pptx).

With a layout set (`style.layoutSet`, no template) each scene is drawn natively from what it resolves to (`src/slides/pptx-layout.ts`): its own `page` (a layout variant that wins over every set, counted on the set's grid, else 24 by 12), else the variant its `layout` names in the set. `layout` is `slot-N` (the N-th variant of its kind, wrapping), a family-A name (slot 1 or 2), or a variant id; anything else is slot 1 (`src/style/layout-resolve.ts`, the same rule as cinx-web). A deck with no set still draws a scene that has a page, and the other scenes stay the plain slide. The page is background, decor and regions on the set's grid (24 by 12, or 12 by 6 when `layoutSet.grid` is absent) with the margins of `layout-metrics.json`: text boxes, item cards (up to 4 columns) with number, dot or icon markers, code block, column panels, logo, a pull `quote` (the first line; a `lines` region of the same page shows the rest), a `label`, and the scene's `illustration`. Regions stack by `layer`; `rotate` turns a text, code, logo or illustration region (not the cards of `lines` or `columns`). Decor may be a rectangle, band, circle, rule, polygon or path, with a gradient, opacity and a turn; polygons, paths and gradients are SVG pictures, as are illustrations, all built from data in the palette's colours, never from markup in the request. Icons are SVG images built from the pack's node data in the style's colour. Art-direction vocabulary (BR-AIS-36, 37): decor `glyph` is a text box (scene number, first heading word or a literal; style font, weight and fill share from `layout-metrics.json`, shrunk to the box width, role colour at its opacity); decor `motif` is an SVG of `style.artDirection.motif` (aspect kept, nothing when the style has none); `pattern` on a rect, band or polygon is one SVG picture (grid, dots, stripes, diagonal) in the shape's geometry that replaces the flat fill; region `emphasis` (`frame`, `selected`, `underline`) is drawn as accent shapes above the region. Patterns and the motif are pictures, so not editable in PowerPoint. **Component styles** (UC-AIS-11, BR-AIS-38 to 42): `style.artDirection.components` picks one id per page part (`frame`, `code`, `card`, `list`, `heading`) from `components.json`, which also holds the shared numbers (shares of the page height) and `takes`, the room a style adds around its content. The request check keeps only well-formed ids; an id the library does not know, or none, draws the part's default (today's look), and `backdrop` may now be `paper`. Every layout-set slide gets the page frame (`src/slides/pptx-parts.ts`): brand mark (the style's logo, else its initial and name; the frame style's `noLogo` rule when the logo is missing), lesson title, progress and page number in the corners and bands the frame style names, white on a dark page or under a dark shape (cinx-web's `chromeDark`, ported); the deck is static, so progress shows earlier scenes as done, the current one in the accent and the rest as the track. `ledger` and `margin`, `tab` (a brand tab with rounded bottom corners, a pill for the page number) and `minimal` are drawn as in cinx-web; the page number is `02 / 04` runs, large mono numerals, a pill or the bare number. Backdrop `paper` is a 640 by 360 grain PNG (2 bits a pixel, about 60 KB, from a fixed seed, so a deck is reproducible) stretched over the plain page, plus the accent margin rule at 55%; it is drawn only on a page whose background is `bg`, as in cinx-web. Code: `terminal` (a bar with three dots), `numbered` and `paper` (line numbers in a second text box that shares the code's size, spacing and anchor; `paper` colours keywords, strings and numbers in the page's roles, on no box), `slab` (square, accent rule down the left); a trailing newline of the code is dropped, because PptxGenJS does not split a string that ends in one. Cards: `soft` (default), `flat` (square), `outline` (no fill, ink border; keeps its fill on a dark page), `offset` (a second shape moved right and down; accent on a dark page) and `tab` (a brand strip on top). Lists: `numerals` (two-digit large light mono numbers in a wider slot), `dash` (an accent dash, numbers followed by a slash), `check` (an SVG check box) and `rows` (hairlines under all points but the last, on a plain stack). Headings: `underline`, `bar`, `kicker` (number with a dash above) and `number` (a brand badge), each taking its `takes` from the region and placed against the text's estimated extent. Approximations: the progress of a static deck is by scene, not by time; the grain is a picture of black specks, not cinx-web's fractal noise, and not tiled; the `tab` card has square corners (cinx-web rounds them and curves the strip); heading bar, badge and rule are placed by an estimate of the text's width and rows (PowerPoint wraps differently, and may leave a gap); a turned region keeps the plain code and heading styles; `numbered` code has no current-line rule (only the video highlights a line); the bar of a `terminal` and the tab of `tab` use `round2SameRect`; backdrops `glow`, `dots` and `grid` are still not drawn in a PPTX; family-A slides ignore the style altogether and have no frame. The numerals, check boxes, grain and brand initial are shapes and pictures, so the grain and checks are not editable. `layout-metrics.json`, `components.json` and `icons/*.json` are read at run time from `RENDER_LESSON_STYLE_DIR` (default: the checkout's `contracts/lesson-style`; the image copies them to `/app/contracts/lesson-style`; without `components.json` a deck has no frame and every part draws its default). Without a layout set and without a page the deck is the plain one above.

## Template import

`src/template/{consumer,read,map,ooxml,colors}.ts`. Learning sends `BrandTemplateImportRequested {templateId, ownerId, sourceKey, outputPrefix}` when an instructor
uploads a `.pptx` or `.potx`; render reads it **as data** and answers with one event. Imports have their own channel and prefetch 1, so one never
waits behind a video; the delivery is acked after the broker confirmed the answer (an unconfirmed one is requeued, learning dedups on `eventId`). A body with
no `templateId` goes to the DLQ; one that names it but misses a field is answered `READ_FAILED`.

Refused before anything is read (`BrandTemplateImportFailed.code`):

| Code | When |
|---|---|
| `ENCRYPTED` | the file starts with the OLE compound magic `D0 CF 11 E0` (a password-protected file, or an old `.ppt`) |
| `MACROS` | a `vbaProject.bin` entry, or a content type with `macroEnabled` / `vbaProject` |
| `TOO_LARGE` | over 100 MB uploaded, more than 2000 entries (judged from the end record before the zip is parsed), an entry over 50 MB or all of them over 200 MB inflated. The declared sizes are checked, and every entry is also inflated through a counter that stops at the cap whatever its header says |
| `INVALID_FILE` | not a zip, a broken entry, no `[Content_Types].xml`, an unsafe entry name (`..`, `\`, leading `/`), or an XML part with a `DOCTYPE` or entity declaration |
| `NO_MASTER` | no `ppt/slideMasters/*`, or a master none of whose layouts can be read |
| `READ_FAILED` | anything else, including a slide that is not landscape between 1:1 and 2.5:1, or a download or image upload that failed |

XML is parsed with `fast-xml-parser` with entities off and a DOCTYPE refused outright; nothing in the file is executed, rendered or fetched (an external picture link is skipped).

What is read, from the presentation's first slide master (`sldMasterIdLst`): the slide size, the theme's colours and major/minor fonts, and the master's layouts in
its `sldLayoutIdLst` order (a layout's position is its `index`). Per layout: its name; its placeholders (`title`/`ctrTitle` as `title`, `subTitle`, `body`/`obj`/`tx`/no type
as `body`, `ftr`, `sldNum`; `dt`, `pic` and the rest are skipped) with their box, taken from the master's placeholder of the same kind when the layout has none, and
their font size, bold, colour, alignment and face from the cascade layout list style, layout prompt run, master placeholder, master `txStyles`; plain shapes
(`rect`, `roundRect`, `ellipse`, `line` with solid fills and strokes, scheme colours resolved through the colour map and the theme with `lumMod`, `lumOff`, `tint`, `shade`;
a shape style's `fillRef` / `lnRef` when the shape has no fill of its own); the master's shapes too unless the layout has `showMasterSp="0"`; pictures and a picture background
(PNG and JPEG, checked by their first bytes, kept and written to `<outputPrefix>/image-N.png|jpg`; groups are flattened through their transform). Boxes are fractions of the slide,
a font size is a fraction of the slide's height, at most 30 layouts, 12 texts and 40 shapes per layout, 30 images. A solid or picture background; a layout without
one takes the master's.

Fonts map to the four listed faces (`jakarta`, `bevietnam`, `noto-sans`, `noto-serif`): serif families to Noto Serif, Vietnamese-first faces (Be Vietnam, `SVN-`, `UTM`) to Be Vietnam Pro, geometric sans
(Montserrat, Poppins, Inter, Century Gothic...) to Plus Jakarta Sans, the rest, Calibri and Arial among them, to Noto Sans. Every face seen that is not already a listed one is in `replacedFonts`.

`warnings` are codes, once each: `SMARTART`, `CHART`, `TABLE`, `UNSUPPORTED_OBJECT`, `EFFECTS` (gradients, shadows, 3-D, transitions, animations), `UNSUPPORTED_IMAGE` (EMF, WMF, SVG, GIF,
anything that is not a PNG or JPEG, external links, over 10 MB), `TOO_MANY_IMAGES`, `GROUP_FLATTENED`, `UNSUPPORTED_SHAPE`, `STATIC_TEXT` (text in a plain shape, not kept), `ROTATION_IGNORED`, `TRUNCATED`, `TOO_MANY_LAYOUTS`.

The proposed mapping (`map.ts`, BR-AIS-12) uses each layout's `type`: title from `title`, bullets from `obj` or `tx`, compare from `twoObj`, `twoTxTwoObj` or `twoColTx`, takeaway from `secHead`, code on the
bullets' layout; a kind with no match (or whose layout lacks the title or body it needs) takes the first layout with a title and a body. `Completed` carries `aspect`, `layouts`, `mapping`, `theme`, `replacedFonts` and `warnings`.

## Template PPTX

`src/slides/pptx-template.ts`, used by a SLIDES build when the style's `template.sourceKey` is set (BR-AIS-14). The worker downloads the template, opens it with the same safe reader, and writes a new package from
its parts: the theme, master, layouts and everything they use stay as they are, byte for byte; the old slides, their notes and comments, their media, `docProps/app.xml` and the thumbnail are removed; each scene becomes a slide on the layout
`template.mapping[kind]` names (a missing index falls back to the first layout with a title and a body), and the narration its notes.

Per scene the slide instantiates the layout's own placeholders, so it inherits their position and text style: the heading in the title, `title` lines in the subtitle (or the first body), `bullets` and `takeaway` lines as paragraphs of the body (the
master's bullets apply), `code` as the caption lines then the code as Courier New paragraphs without bullets (11, 14 or 18 pt by line count), `compare` as one body per column (a bold title paragraph then the items) when the layout has at least as many bodies as columns,
else all columns in the first body, else the lines. Content the layout has no placeholder for goes in a plain text box. A slide-number placeholder is filled with a field. The package is made consistent: a `.potx` content type becomes a presentation's, `sldIdLst` is written in schema order (a section list or custom show that named the old slides is removed), the relationships and `[Content_Types].xml` name every new part,
a notes master is added on a copy of the template's theme when the template has none (its XML comes from a one-slide PptxGenJS deck), and every part nothing refers to is left out. A template that cannot be read at build time (deleted from the bucket) falls back to the PptxGenJS deck above and is logged; one that is no longer a valid package fails the build `RENDER_FAILED`.
Only the generated XML is tested here, never opened in PowerPoint.

## Styles and cues

`LessonBuildRequested.style` (contracts `lesson-style/style-spec.schema.json`) and each scene's `layout`, `cues` and `steps` are validated like the scenes are: known fields only, exact types, ranges and enums, anything else is `INVALID_REQUEST`.
No style, or `null`, draws the Cinx default.

**Images.** A style names images by bucket key: the logos and, for a template, the images of its layouts. For every build with a style the worker downloads each key into the build's work directory (PNG or JPEG only, by the first bytes), serves
it at `GET /asset/<buildId>/<name>` (`name` is `a0.png`, `a1.jpg`... a lookup key, never a path; only while the build runs) and replaces the key by that URL, `RENDER_AUDIO_BASE_URL` plus the path, in the style it passes on. An image that cannot be read is left out
(a logo is removed, a shape dropped, a picture background falls back to its colour) and logged; the build does not fail. The template's `sourceKey` is not passed on. The print page may load the worker's origin (it is added to `RENDER_ALLOWED_ORIGINS` for the browser the worker drives), and the asset
responses carry `Access-Control-Allow-Origin: *` for Remotion's Chrome.

**Print payload** (READING_PDF and SLIDES): `window.__CINX_LESSON__ = { lessonTitle, language, scenes, style?, mode? }`, with `style` in the shape above, URLs for images, and the scenes with their `layout`, `cues` and `steps`. Slides and the reading PDF show every line at once: the page ignores the cues.

**Cues** (BR-AIS-15). `cues[i]` is the index of the narration sentence that speaks `lines[i]` (or null for the scene's start); a step's `cue` is the sentence it happens on. Indexes refer to `splitSentences(narration, language)` (`src/tts/sentences.ts`), and the shared fixture
`contracts/lesson-style/sentences.fixture.json` is tested against it. For VIDEO the worker turns indexes into frames from the audio it measured: `sentenceFrames[k]` is the frame, counted from the scene's own start, where sentence `k` begins,
`round((sum of the earlier sentences' seconds + 0.2 s per gap) * 30)`, the same instants as the subtitles; a scene with no narration has `[]`. The bundle maps a cue to `sentenceFrames[cue]` (an index outside the list shows the line at the scene's start).

VIDEO input props are now

```json
{ "lessonTitle": "...", "language": "vi",
  "style": { "...": "the style, image keys replaced by URLs; absent when the course has none" },
  "scenes": [{ "id": "s1", "kind": "bullets", "heading": "...", "lines": [], "narration": "...", "layout": "spotlight", "cues": [0, 1], "steps": null,
               "durationInFrames": 207, "sentenceFrames": [0, 81] }],
  "audio": [{ "sceneId": "s1", "src": "http://127.0.0.1:8095/audio/<buildId>/s1.wav" }] }
```

There is no result table and nothing in a code scene is run (BR-AIS-16): `steps` is data, `type` a line and `focus` a part of one.

## Video

A VIDEO build, in order (`src/video/run.ts`):

1. The `voice` must be in the configured list (below) or be `own`, else `INVALID_REQUEST` before anything runs (BR-AIC-11).
   No voice means `RENDER_DEFAULT_VOICE` (`vieneu-mai-anh`). Then the voice's engine is made ready (`prepareVoice`): a VieNeu voice
   needs the server to answer and to know the preset, else `RENDER_FAILED` ("the VieNeu voice server is not available"); the build
   never switches to another voice by itself. `vi-vais1000` (Piper) is chosen explicitly and does not need the server.
2. Each scene's `narration` is split into sentences (`Intl.Segmenter`) and each sentence is synthesised by one function,
   `synthesize(sentence, voice, language) -> { wavPath, seconds }` (`src/tts/index.ts`): VieNeu for a `vieneu-*` voice or `own`,
   Piper for `vi-vais1000`, Google Cloud TTS for a `google-*` voice. `seconds` is measured from the WAV. For VieNeu the sentence
   first goes through `prepareSpeechText` (below); the subtitles keep the author's own words.
3. A scene's audio is its sentences joined by 0.2 s of silence (own WAV concatenation, no ffmpeg needed). The scene lasts audio
   + 0.6 s, `durationInFrames = ceil(seconds * 30)`. A scene with no narration lasts its `seconds` hint, else 3 s.
4. Subtitles (`src/subtitles/vtt.ts`): WebVTT, one cue per sentence, start and end taken from the measured audio and the scene's
   frame offset. No speech recognition (BR-AIC-17). Uploaded to `outputKeys.subtitles` as `text/vtt`.
5. Render with `@remotion/renderer`: `selectComposition` then `renderMedia`, `serveUrl = <RENDER_BUNDLE_URL>/remotion/`,
   composition id `LessonVideo`, codec `h264`, the same Chrome Headless Shell as the PDF. The worker overrides the composition's
   `fps` (30) and `durationInFrames` (the sum of the scenes') with its own.
   Input props, data only (BR-AIC-12, nothing from the request is executed); a styled build adds `style` and each scene's `layout`, `cues`, `steps` and
   `sentenceFrames` ([Styles and cues](#styles-and-cues)):

   ```json
   { "lessonTitle": "...", "language": "vi", "scenes": [{ "id": "s1", "kind": "bullets", "heading": "...", "lines": [], "narration": "...", "durationInFrames": 207, "sentenceFrames": [0, 81] }],
     "audio": [{ "sceneId": "s1", "src": "http://127.0.0.1:8095/audio/<buildId>/s1.wav" }] }
   ```

   The `src` is served by this worker's HTTP server (`RENDER_AUDIO_BASE_URL`), only while that build runs and only that build's
   files; a request is a lookup key, never a file path. cinx-web's `LessonVideo` plays each `audio` entry in its scene's `Sequence`.
6. Upload the MP4 (`video/mp4`, streamed from disk) to `outputKeys.video`. `completed` has `files` for `video` and `subtitles`
   and `durationSeconds`: the video's length (sum of the scenes' frames / 30, i.e. audio plus pads).

Progress: `render.lesson.build.progress` `{buildId, percent, renderedSeconds}` at most every 5 s. Speech is the first 10 %, the
render the rest (capped at 99; `completed` is the 100). `renderedSeconds` is `floor(renderedFrames / 30)` from Remotion's
`onProgress`.

### Cancellation

`learning.lesson.build.cancel.requested`, body `{"buildId": "<id>"}`, on `learning.events.exchange`. Every worker hears it; the one
running that build aborts the render through Remotion's `cancelSignal` (`makeCancelSignal`), and speech stops before the next
sentence. The build is answered `render.lesson.build.failed` `{buildId, code: "CANCELLED", message, renderedSeconds}` with
`renderedSeconds = floor(frames rendered / 30)` (0 when it was still speaking). A cancel that arrives before its build started
(queued behind another) is remembered for 10 minutes and applies when the build begins. A cancel that arrives after the render
finished is too late: the build completes. Nothing is uploaded for a cancelled build.

### Voices

BR-AIC-11: a voice is one of these ids, or the author's own (`own`, below). A preset is never cloned from anyone's recording.

| Voice id | Engine | Voice | Speaks | Licence |
|---|---|---|---|---|
| `vieneu-mai-anh` (default) | VieNeu | Mai Anh, Bắc nữ | `vi` and `en` | VieNeu-TTS v3 Turbo; see the project's model card for its licence terms |
| `vieneu-minh-quan` | VieNeu | Minh Quân, Bắc nam (an alias of the preset "Hải Đăng" on the server) | `vi` and `en` | as above |
| `vieneu-ngoc-huyen` | VieNeu | Ngọc Huyền, Bắc nữ | `vi` and `en` | as above |
| `vieneu-quang-son` | VieNeu | Quang Sơn, Trung nam | `vi` and `en` | as above |
| `vieneu-thai-son` | VieNeu | Thái Sơn, Nam nam | `vi` and `en` | as above |
| `vi-vais1000` | Piper | `vi_VN-vais1000-medium.onnx` (+ `.onnx.json`), 22.05 kHz, 63 MB, `vi` only | [rhasspy/piper-voices `v1.0.0`](https://huggingface.co/rhasspy/piper-voices/tree/v1.0.0/vi/vi_VN/vais1000/medium), trained on the [VAIS-1000 corpus](https://ieee-dataport.org/documents/vais-1000-vietnamese-speech-synthesis-corpus) | CC BY 4.0 (its model card); credit VAIS-1000 where the voice is used |
| `google-vi-a`, `google-vi-d` | Google Cloud TTS | `vi-VN-Neural2-A`, `vi-VN-Neural2-D` | texttospeech.googleapis.com | Google's service terms; only when a Google key is configured |
| `google-en-f`, `google-en-d` | Google Cloud TTS | `en-US-Neural2-F`, `en-US-Neural2-D` | as above | as above |

**VieNeu** (`src/tts/vieneu.ts`) is [VieNeu-TTS v3 Turbo](https://github.com/pnnbao97/VieNeu-TTS) behind its own OpenAI-compatible
server (`apps/openai_speech.py`, the `vieneu` compose service). The worker calls, at `VIENEU_URL`:

| Call | Used for |
|---|---|
| `GET /v1/voices` | the reachability check at a build's start, and that the preset exists (a voice's `id` and its `aliases`) |
| `POST /v1/audio/speech` JSON `{model: "vieneu-v3-turbo", voice, input, response_format: "wav"}` | one sentence; the answer is a 48 kHz 16-bit mono WAV whose header announces an unknown length (the worker rewrites it). `429` (server busy, CPU serves one stream) is retried up to four times after its `Retry-After`; `Authorization: Bearer` is sent when `VIENEU_API_KEY` is set |
| `POST /v1/voices` multipart `name`, `file`, `denoise=true` | enrolling an own voice (below) |

The server holds enrolled voices **in its memory only** and has no call to remove one: each build uses its own name
(`own-<buildId>`), so nothing is shared, and a restart of the container clears them.

When the server does not answer at a build's start, a VIDEO build with a VieNeu voice fails `RENDER_FAILED` and says so; it does not
fall back to Piper in the middle of a lesson (the voice would change between lessons without the author knowing). Choose
`vi-vais1000` to narrate without the server. Google TTS (`src/tts/google.ts`, REST `text:synthesize`, LINEAR16) is implemented but
**not tried against the real service**; only the request shape is tested, with a fake `fetch`. `GOOGLE_TTS_API_KEY` sends
`x-goog-api-key`; `GOOGLE_TTS_CREDENTIALS` is a service-account JSON file (self-signed JWT exchanged for a token).

Piper itself (release `2023.11.14-2`) is GPL-3.0 and is only run as a separate process, never linked. There is no English Piper
voice yet: add one only after its licence is confirmed (the `lessac` voices carry a different dataset licence). Add a preset in
`src/tts/voices.ts` (a VieNeu one needs the server's name for it) and, for Piper, fetch its files in the Dockerfile.

#### Text preparation for VieNeu

`prepareSpeechText(text, language)` (`src/tts/text-prep.ts`, pure, unit-tested) runs on each sentence before VieNeu speaks it:

1. whole-word replacements from `src/tts/lexicon.json` for the lesson's language (`replacements.vi`, `replacements.en`;
   case-sensitive, so list each spelling; the longest term wins). Start: "B-Tree" and "B-tree" become "bi tri" in `vi` and "bee tree" in `en`.
2. an ALL-CAPS token of 3 or more letters (`A-Z`, not touching a letter or a digit) that has a vowel is an ordinary word written in
   capitals and is lowercased (`SELECT` becomes `select`), unless it is listed in `acronyms` (SQL, API, CPU, GPU, HTTP, HTTPS, JSON,
   HTML, CSS, URL, JWT, SDK, IDE, CLI, RAM, SSD, AWS, CI, CD). A token with no vowel (`MVCC`) is an initialism and is kept.

To tune it, edit the JSON (a new term, a new acronym) or the two rules in `prepareSpeechText`; the function takes a lexicon argument.

### Own voice

UC-AIC-07, BR-AIC-11, 23, 24. An instructor's own voice is used by `voice: "own"` with `voiceSampleKey`, the object key of their recording
in the bucket (WAV, 16-bit PCM; learning owns the object and its deletion). Without a `voiceSampleKey`, or with a sample that is not
a PCM WAV, silent, or shorter than one second after trimming, the build is `INVALID_REQUEST`. Otherwise (`prepareVoice`):

1. the sample is read from the bucket (`ObjectStore.get`) and trimmed to at most 8 s after its leading silence (`src/tts/sample.ts`);
2. it is enrolled on the VieNeu server as `own-<buildId>` (denoised) and used for that build's speech;
3. the sample is sent to the VieNeu server and nowhere else: it is not uploaded, not served by the audio host, not logged (a log line
   names the build, never the key), and the server keeps only the derived voice, in memory.

A `VOICE_SAMPLE` build is what the instructor hears after saving their recording: `voice` must be `own`, `scenes[0].narration` is
spoken once (a single speech request), the WAV is uploaded to `outputKeys.audio` as `audio/wav`, and `completed` carries
`files: [{role: "audio", ...}]` and `durationSeconds`. `rendererVersion` is `unknown`: no scene bundle is involved. Learning charges no
minutes and sends no notification for it.

### Remotion licence

Remotion is free for up to three people; beyond that it needs a company licence, and automated rendering for end users falls under
its Automators plan. A thesis deployment is inside the free terms; a commercial one is not.

## Browser

One browser for the whole service: `puppeteer-core` drives the Chrome Headless Shell that `ensureBrowser()` of
`@remotion/renderer` downloads (phase 2 renders video with the same binary). It lands in `node_modules/.remotion` on first use
(about 140 MB); `pnpm browser` fetches it ahead of time and prints its path. `RENDER_BROWSER_EXECUTABLE` overrides it.
A browser is started per build and closed after it. Remotion drives the same binary for VIDEO builds.

## Configuration

Names and placeholder values: `env/dev/render.env.example`.

| Variable | Default | Meaning |
|---|---|---|
| `RENDER_PORT` | 8095 | health and metrics |
| `RENDER_MAX_PARALLEL` | 1 | builds at once, also the prefetch |
| `RABBITMQ_HOST` / `_PORT` / `_USERNAME` / `_PASSWORD`, `RENDER_AMQP_URL` | localhost, 5672, cinx | broker; the URL wins when set |
| `RENDER_LESSON_STYLE_DIR` | `<checkout>/contracts/lesson-style` | `layout-metrics.json` and `icons/*.json` for a layout set's PPTX; the image sets `/app/contracts/lesson-style` |
| `RENDER_BUNDLE_URL` | `http://localhost:4173` | where cinx-web's bundle is served |
| `RENDER_READY_TIMEOUT_MS` / `RENDER_PDF_TIMEOUT_MS` | 60000 / 120000 | page load and ready wait, and the print |
| `RENDER_ALLOWED_ORIGINS` | empty | extra origins the page may load from; the origin of `RENDER_AUDIO_BASE_URL` (style images) is always allowed |
| `RENDER_BROWSER_EXECUTABLE`, `RENDER_CHROME_NO_SANDBOX` | empty, false | browser path; the image sets no-sandbox true |
| `RENDER_AUDIO_BASE_URL` | `http://127.0.0.1:<RENDER_PORT>` | how Remotion's Chrome and the print page reach this worker's `/audio/...` and `/asset/...` |
| `RENDER_VIDEO_CONCURRENCY`, `RENDER_TMP_DIR` | Remotion's default, OS temp | frame workers; scratch directory (a build's own subdirectory is removed afterwards) |
| `VIENEU_URL` | `http://localhost:8100` | the VieNeu server; in compose `http://vieneu:8000` |
| `VIENEU_API_KEY`, `VIENEU_TIMEOUT_MS` | empty, 120000 | bearer token if the server has `VIENEU_API_KEY`; one speech request's timeout |
| `PIPER_BINARY`, `PIPER_VOICES_DIR` | `piper`, `/opt/piper/voices` | the image sets `/opt/piper/piper` and its voices |
| `RENDER_DEFAULT_VOICE` | `vieneu-mai-anh` | voice when a request has none |
| `GOOGLE_TTS_API_KEY` / `GOOGLE_TTS_CREDENTIALS` | empty | either one turns the `google-*` voices on |
| `AWS_S3_ENDPOINT`, `AWS_S3_BUCKET`, `AWS_REGION`, `AWS_ACCESS_KEY`, `AWS_SECRET_KEY` | | the bucket learning uses (DigitalOcean Spaces, `forcePathStyle: false`) |
| `RENDER_S3_ACL` | `public-read` | canned ACL for the upload; learning links build files by their public URL |

## Run it

```bash
cd render
pnpm install
pnpm browser                     # optional: download Chrome Headless Shell now
cp ../env/dev/render.env.example .env   # fill the secret names; nothing secret is committed
pnpm dev                         # tsx watch; reads ../env/local.env and .env if present
```

With compose: `docker compose --profile render up -d --build render vieneu` (needs `env/dev/render.env`, RabbitMQ and a served bundle).
The `vieneu` service (CPU, ONNX) is built from the VieNeu-TTS repository's own `docker/Dockerfile.cpu` at the pinned tag `v3.8.5`
(upstream publishes no image) and tagged `cinx-vieneu:3.8.5`; the model, about 1 GB, downloads into the `vieneu-hf-cache` volume on
the first start, so wait for its healthcheck. The host reaches it on port 8100. On a CPU it speaks at roughly 0.5 to 0.65 times real time
and serves one request at a time. A worker run on the host (`pnpm dev`) sets `VIENEU_URL=http://localhost:8100`.
The image is built from the repository root: `docker build -f render/Dockerfile -t cinx-render-service .` It also fetches, at build
time and checksummed: Piper `2023.11.14-2` (`github.com/rhasspy/piper/releases/download/2023.11.14-2/piper_linux_{x86_64,aarch64}.tar.gz`),
the vais1000 voice from `huggingface.co/rhasspy/piper-voices` at `v1.0.0`, and Debian's `ffmpeg` (not called by the worker's code; Remotion
carries its own, and it is there for debugging and as a fallback).

## Tests

```bash
pnpm typecheck && pnpm test      # payload validation, the handler with a fake browser, bucket, TTS and renderer, AMQP behaviour,
                                 # sentence splitting and VTT timing, PPTX read back with a zip reader, template import
                                 # (hand-made and PptxGenJS-made OOXML), the template PPTX, style validation and assets
pnpm test:browser                # opt-in: real headless Chromium against a local stand-in for print.html
```

VieNeu, the own voice and `VOICE_SAMPLE` are tested with a fake `fetch` standing in for the VieNeu server and a fake bucket
(`test/vieneu.test.ts`); the request shapes were also tried once by hand against VieNeu's real server (v3.8.5, CPU).

Not covered by any test: a template made by Office (the fixtures are hand-made and PptxGenJS-made), the template PPTX opened in PowerPoint, a template import over a live broker, a real Remotion render (needs cinx-web's bundle at `<RENDER_BUNDLE_URL>/remotion/`), a real Piper run
(the test uses a stand-in executable), Google TTS, an MP4 upload to Spaces, reading a sample from Spaces (`S3Store.get`), the compose
`vieneu` build and its volume, and a cancel over a live broker.
