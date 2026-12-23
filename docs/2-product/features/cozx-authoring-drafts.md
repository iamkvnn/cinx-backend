# CozX authoring drafts: labs and quizzes

What CozX may draft for an instructor, and the contract between the assistant and the clients.

## Rules

- The instructor asks for a lab in the course editor chat: CODE, PROJECT or ENVIRONMENT. It is written from their
  words and, when the course has relevant materials, grounded on them; the card lists the sources or says there are none.
- The request decides which lesson, not the screen: "this lab" is the open one, a named lesson is that one, a new lab
  is a new lesson. When the request does not say, CozX asks, even with a lab open.
- Nothing is written before approval. Approval creates the lesson and lab when missing and saves the draft without
  starting a check. A lab that already has content is replaced, and the card says so. A lab keeps its kind.
- A lab edited after the card was made is not overwritten: approval is refused. Approving again what is already saved succeeds.
- CozX does not run a lab. After a failed check the instructor may ask CozX to fix it; the result is another card.
- ENVIRONMENT labs use the standard profile: allow-listed packages and catalog services, no setup script.
- In the lab editor, "CozX viết nháp" and "Nhờ CozX sửa theo lỗi" save the lab, then put the request in the chat.
- In the course editor chat the instructor may ask for a quiz. CozX proposes it on a card; nothing is written before
  approval. Scored types only: single choice, multiple choice, matching, ordering, short text.
- The quiz goes into the quiz lesson on screen or named, else into a new quiz lesson in the named chapter. Questions
  are appended to a quiz that already has some; a question already there is skipped.

## Contract: lab action

Action type `lab.write`, approved by the instructor who asked.

```
{ "courseId": "...", "lessonId": "..." | null, "sectionId": "..." | null, "lessonTitle": "...",
  "kind": "CODE" | "PROJECT" | "ENVIRONMENT", "runtimeId", "mode", "stackId", "imageId",
  "proposal": { ... }, "sources": [{ "materialId", "file", "locator" }], "base": "<draft hash>" | null, "replaces": false }
```

`proposal` uses the field names of the web lab types. The card's preview is the proposal plus `lessonTitle`,
`newLesson`, `replaces`, `kind`, `runtimeId`, `mode`, `stackId`, `imageId` and `sources`. Execution reads the draft,
lays the proposal over it and saves it with `PUT /api/v1/courses/{courseId}/lessons/{lessonId}/lab?check=false`.

## Contract: quiz action

Action type `quiz.write`, approved by the instructor who asked.

```
{ "courseId": "...", "lessonId": "..." | null, "sectionId": "..." | null, "lessonTitle": "...",
  "questions": [ <learning's CreateQuizQuestionRequest> ] }
```

`lessonId` set: that quiz lesson. `lessonId` null: a new quiz lesson titled `lessonTitle` in `sectionId`.
