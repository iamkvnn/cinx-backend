# campus

The realtime campus: Colyseus rooms for the 3D open campus in cinx-web. Node 22+, TypeScript,
Colyseus (`@colyseus/core`, WebSocket transport), Drizzle on MySQL (`campusdb`).

## What it serves

| Path | What |
|---|---|
| `/matchmake/**`, `/<process>/<room>` | Colyseus seat reservation (HTTP) and the room socket (WebSocket); behind the gateway at `/campus/**` |
| `/api/v1/campus/presence` | people per Plaza channel, with the channel's `roomId` to join it by id, for the lobby |
| `/api/v1/campus/zones`, `/zones/{id}` | instructor zones, with whether the caller may enter, who is online and how many public sessions are open (`sessions`) |
| `/api/v1/campus/zones/mine` (GET, PUT) | the caller's zone, campus plan, this month's usage and stats (learners who may enter, quiz games, average players); PUT creates or renames it (instructor with `campus.zone.host`) |
| `/api/v1/campus/zones/mine/lessons` (GET) | video lessons of the courses the instructor teaches, for a zone lecture |
| `/api/v1/campus/zones/{id}/courses` (GET) | the zone owner's published courses, with whether the caller holds each (`enrolled`); 502 when learning cannot be read |
| `/api/v1/campus/clubs…` | learner clubs: list, mine (with plan and today's quiz use), create, edit, archive, invite code, join by code, the owner's enrolled video lessons |
| `/api/v1/campus/places/{kind}/{placeId}/threads`, `/threads/{id}…`, `/replies/{id}…` | the community board of a zone or club (below) |
| `/api/v1/campus/seasons/current` | the season in force (`null` between seasons) and every seasonal accessory the caller unlocked |
| `/api/v1/campus/me/presence` (GET, PUT) | the caller's status line and whether friends see them: `{status, hidden}`; PUT takes either field (204) |
| `/api/v1/campus/friends/online` | the caller's friends on the campus now: where, doing what, and whether the caller would get in |
| `/health` | liveness |

Rooms (`src/rooms/`, both on `WalkRoom`):

- `plaza`: any signed-in user. Matchmaking fills one instance to `CAMPUS_PLAZA_CAPACITY` (150), then
  opens the next; each instance is a channel. A client receives other players only within about 30 m
  (`interestDelta` in `rules.ts`, Colyseus state views, refreshed at 4 Hz from a `SpatialGrid`, so a pass costs the neighbours, not everyone); counts stay global: the state's `online` is every connected player of the room.
- `zone` (option `zoneId`): one room per instructor zone. A seat goes to the owner or to a learner
  holding one of the owner's courses (learning). The seat count is the owner's
  `campus.zone.capacity` (commerce); a full zone refuses instead of opening a copy. The owner can
  remove someone (`kick`) until the room closes.
- `club` (option `clubId`, `code` for a private one): a learner's club, with the zone's activities
  (`ActivityRoom`). Public clubs admit anyone not banned; private ones (`campus.club.private`) the owner
  and members. Seats: the owner's `campus.club.capacity`. The owner can `kick`, `ban` and `unban`.
  A club nobody enters for 60 days is archived by a daily sweep.

**Refused and removed.** A zone or club that turns someone away at the door throws a `ServerError` whose
code is an HTTP-like status and whose message is a stable key (`src/rooms/access.ts` › `REFUSALS`):
`not-found`, `removed` (sent out earlier, until the room closes), `no-course` (zone), `banned`, `private`
(club), `full`, `no-plan` (the owner's plan has no zone or club), `busy` (two first visitors at once: try
again), `unauthorized`, `bad-request`. Someone the host kicks or bans is closed with code `4403`
(`REMOVED_CLOSE`) and the reason `removed` or `banned`, and gets no reconnection window.

Every walking room accepts `teleport {x, z}` inside its bounds, once per 2 s per client
(`acceptTeleport`), so quick travel does not trip the walking-speed check.

**People and moderation.** State views show each client only the players near it, so the host asks the room
for everyone. Messages a room ignores from anyone but its host get no answer at all.

| Message | Who | Answer |
|---|---|---|
| `members` | the zone's or club's owner (`canModerate`; nobody in the Plaza) | `members {players: [{sessionId, userId, name, color, seat, hand, handAt, host}]}`: every connected player, raised hands first in the order they went up (`handAt`, epoch ms), then by name (`moderation.ts` › `rosterOf`). The web asks every 3 s while a host panel is open |
| `bans` | the club's owner | `bans {ok: true, users: [{userId, name, bannedAt}]}` newest first, or `{ok: false}` when it cannot be read; also sent to the owner after each `ban` and `unban` |
| `ban {userId}` | the club's owner | stores the name the person had in the room (`club_ban.user_name`) for the list |
| `report {targetId, reason, note?}` | anyone | `report {ok}`. `targetId` is a session id in the room, `reason` one of `REPORT_REASONS` (`reports.ts`), `note` up to 280 characters; never oneself. A reporter's repeat about the same person answers `ok` without a second row; ten people per connection at most (`reportDecision`) |

Mute and block are the viewer's own, on the device (cinx-web, `cinx.campus.moderation.<userId>`): the service
never sees them and the other person is not told.

**Zone activities** (`ZoneRoom`; the host is the zone's owner):

| Activity | Messages | Plan |
|---|---|---|
| Quiz arena | host `quiz:start {questions}`, `quiz:stop`; players answer by standing on pad A–D (`rules.ts` › `padAt`); `quiz:result` to each player at the reveal; at the end `quiz:summary` only to those who answered at least once (podium and rank with `campus.leaderboard`), `quiz:cancelled` to them when the host stops it; the host does not score | each game spends one `campus.quiz.sessions` (`quota_usage`, per UTC month); scores in the state only with `campus.leaderboard` |
| Lecture hall | host `lecture:start {title, courseId?, lessonId?, slides?}`, `lecture:control {playing, position, slide}`, `lecture:end`; `hand` | `campus.lecture-hall`; the lesson must be in a course the host teaches; slides come from `CAMPUS_MEDIA_ORIGINS` (learning's uploads). In a club the video link stays out of the shared state: a viewer sends `lecture:watch` and gets `lecture:video {round, url}`, with an empty url unless the lesson is a preview, or they hold or teach the course |
| Seats | `sit {seat}` (an unknown, out-of-reach or taken seat answers `sit:denied {seat, reason}`, reason `unknown`, `reach` or `taken`); lecture rows and the tables' chairs | none |

Seats and the arena are in zone coordinates in `rules.ts`; cinx-web draws the same places.

**Sessions** (`rooms/sessions.ts`, wired in `WalkRoom`; every plan). A session is a group inside one room: its
members share a voice group, a chat and pinned lessons. Anyone in a zone or club opens one; the Plaza has private
sessions only. Nothing is stored: a session ends when its last member leaves, and a private one when either of its
two members does. The limits are the constants at the top of `sessions.ts`.

| Message | Does |
|---|---|
| `session:open {title}` | opens a public session (title filtered like chat); one session per connection |
| `session:join {id}`, `session:leave` | joins a listed session; leaving hands ownership to the earliest member |
| `session:close {id}` | the owner, or the room's host for a public session, ends it for everyone |
| `session:remove {sessionId}` | the owner or the host takes a member out of a public session |
| `session:pin {courseId, lessonId}` | a member pins a lesson of a course they hold or teach; learning gives its title and type |
| `session:unpin {lessonId}` | whoever pinned it, the owner or the host |
| `session:chat {text}` | a line to the members; the last lines are kept for whoever joins later |
| `session:invite {sessionId}`, `session:answer {from, accept}` | asks one person into a private session of two; the invite lapses after 30 s |

The room answers with `session:list {sessions}` (public sessions, to everyone, on join and on every change; each row
carries `studying`, the title of its first pinned lesson, or null),
`session:state` (to members on every change; with `chat` for someone who just joined), `session:chat`,
`session:left {reason}` (`left`, `closed`, `removed`), `session:invited {from, userId, name}`, `session:declined`
and `session:denied {reason}` (`sessions.ts` › `Denial`). `Player.session` carries the session id. Block is the
viewer's own, so the client drops an invite from someone it blocked.

**Community board** (`threads/`; `kind` is `zone` or `club`). A zone's board is open to whoever may enter the zone
(its owner, a holder of one of the owner's courses); a club's is readable when public or by a member, writable by a
member (the owner included); a banned user gets neither. 403 otherwise, 404 for an unknown or archived place or a
deleted post. The place's owner is the host.

| Route | What |
|---|---|
| `GET /places/{kind}/{placeId}/threads?cursor=&limit=20` | `{items, nextCursor}`: the first page holds every pinned thread, then the others by `lastActivityAt` (newest first); the cursor pages the others; a body in the list is cut to 280 characters |
| `POST /places/{kind}/{placeId}/threads {title, body}` | 201 Thread; title 1–120, body 1–4000 characters; 5 threads per user per hour (429) |
| `GET /threads/{id}?cursor=&limit=30` | `{thread, replies, nextCursor}`, replies oldest first |
| `POST /threads/{id}/replies {body}` | 201 Reply; body 1–2000; 423 when locked; 30 replies per user per hour (429) |
| `PATCH /threads/{id} {title?, body?}`, `PATCH /replies/{id} {body}` | the author edits (`editedAt`) |
| `PATCH /threads/{id}/moderation {pinned?, locked?}` | the host pins or locks |
| `DELETE /threads/{id}`, `DELETE /replies/{id}` | the author or the host; soft delete (`deleted_at`) |
| `POST /threads/{id}/report`, `POST /replies/{id}/report {reason, note?}` | 204; `user_report` with `ref_kind`/`ref_id`, once per reporter and post, never one's own |

Text goes through the chat word filter (masked, line breaks kept). Hourly limits count the rows of the last hour, so
they hold across instances. The club pins of before were carried over as pinned threads by `drizzle/0010`
(`pinAsThread`); `club_pin` stays, read by nothing. After a post the place's live room gets `thread:new {threadId,
title, authorName}` or `thread:reply {threadId, authorName}` (`tellRoom`, through the matchmaker). In a zone room a
client that posted a question to learning sends `qna:asked {courseId}`: the room checks the course is one of the
owner's (learning, cached five minutes), allows one per user per 30 s (`rooms/qna.ts`) and broadcasts
`qna:asked {name, courseTitle}` with learning's title, never the question.

**Scheduled events.** `GET/POST /api/v1/campus/events`, `DELETE /events/{id}`: a zone owner schedules
a quiz, lecture or meetup (15–180 min, up to 60 days ahead), spending one `campus.events.scheduled`;
cancelling does not give it back. The zone's room shows its live event, or the next within a day.
`PUT/DELETE /events/{id}/reminder` (204) ring and silence the caller's bell on an event (`event_reminder`;
404 for an unknown or cancelled event, 409 once it started or its reminder went out); the list says
`reminded` per event. `POST /events` takes an optional `courseId`, one of the owner's published courses (else 400):
the event is then about that course (`courseId`, `courseTitle` in the list) and only its learners are told.

**Events out.** When a learner finishes a quiz game or sits through five minutes or more of a lecture, `activity.ts` writes `campus.activity.completed` v1 to the `outbox`
table and `relay.ts` publishes it to `cinx.domain.events` with publisher confirms (one per batch, one connection closed at shutdown; eight attempts,
then `FAILED`). Learning turns it into XP and counts the day for the streak.

Through the same outbox, for notification (`events.ts`, at most 500 recipients per message):
`campus.event.scheduled` to the instructor's learners, or the course's for an event about one (learning's list;
if learning cannot be read the event is still scheduled and nobody is told), `campus.event.reminder.due` 15 minutes
before the start to whoever rang the bell (a 60 s timer claims each event once through `reminder_sent_at`),
`campus.event.changed` to them when the host edits the title, kind or time, and `campus.event.cancelled` when the host
cancels. `threads/` writes `campus.thread.replied` with each reply
(with the zone's or club's title as `placeTitle`), to the thread's author unless they replied themselves.

**Seasons.** `season` (seeded by `drizzle/0008_seasons.sql`, with the sources of its dates) holds Noel, Tết, exam
season and Trung thu as half-open windows in UTC, each with one or two accessories (`rules.ts` ›
`SEASONAL_ACCESSORIES`). A credited activity (`recordActivities`) during a season unlocks its accessories for good
(`user_unlock`); a room accepts a seasonal accessory in the look only when the user unlocked it, else the player wears
none. `CAMPUS_SEASON_OVERRIDE=<code>` forces a season outside production (`NODE_ENV=production` ignores it). Lunar
dates and the exam dates must be checked and seeded per year.

**Friends and status** (`presence.ts`, `presence-api.ts`). Each player carries `status` (at most 60 characters, the
chat's word filter masks blocked words), `activity` (`plaza`, `zone`, `club`, `quiz`, `lecture`, `session`). A zone or club derives the activity once a
second (`activityOf`): a player who answered in the running game or stands on a pad, and the host, `quiz`; a lecture
seat while a lecture is live, and the host, `lecture`; a member of a public session, `session` (a private session
shows nothing); else the place.

| Message / call | Does |
|---|---|
| `look:set {look}` (room) | one per 2 s per connection; the look made valid as at the door (`rules.ts` › `sanitizeLook`, a seasonal accessory only when unlocked) and shown to the room without a rejoin |
| `status:set {text}` (room) | one per 5 s per connection; sets the avatar's `status`, stores it in `user_pref` and tells friends' presence; a text over 60 characters is ignored, `""` clears |
| `PUT /me/presence {status?, hidden?}` | stores `user_pref` (400 for a status over 60 characters or a non-boolean `hidden`) and puts the status on the user's live avatars |
| `GET /friends/online` | `[{userId, name, look, status, activity, since, place: {kind, id, title, channel, roomId}, at: {x, z}, canJoin, reason}]`, joinable first, then by name |

`since` is when the friend entered that place; `at` is in the room's coordinates (a zone's and a club's are centred on
it); `place.id` is the room id for a Plaza channel and `title` is `""` there. `canJoin` and `reason` follow the door's
rules and keys (`access.ts`): zone `not-found`, `no-course` (owner or holds one of the owner's courses, learning's
answer cached a minute per pair), `full`; club `not-found`, `banned`, `private`, `full` (the owner always gets in). A
removal by the host is not checked. The Plaza never refuses: a full channel seats the joiner in the next one. Friends
come from user's `GET /internal/users/{id}/friends` (`USER_BASE_URL`, permission `user.internal.friends.read`), cached
a minute per viewer; when user cannot be read the call answers 502. Hidden users and users not in a room are left out,
so where someone is and their status reach only their friends, plus everyone in the same room.

**The presence index is in this process's memory.** Rooms add a connection when it joins and drop it when it leaves
(a dropped socket stays for its 20 s reconnection window); activity changes and teleports update it at once, positions
and looks are sampled every 5 s. A user in two tabs counts their newest connection. A new connection is hidden from
friends until its `user_pref` row is read (it borrows the user's other connection's status and visibility meanwhile).
It works only while one process holds every room: a second campus process would see only its own players, and the
index would have to move to a shared store (Redis presence) first.

**Voice** (`voice.ts`, `rooms/hearing.ts`; LiveKit, audio only, every plan). Each campus room has its own LiveKit
room `campus-<roomId>`, and only a token from that campus room opens it: the room is the boundary nobody can listen
across. Inside it the server picks who hears whom: a player in a group (the running quiz it plays, the live
lecture it sits in, else its session; the host joins the quiz, else the lecture) hears that group only, wherever its members
stand; anyone else hears the players within `CAMPUS_EARSHOT` metres (16 by default, at most 30) who are not in a group. Four times a second each listener's
subscriptions are brought to that set, calling LiveKit only for what changed. A modified client can still subscribe
itself to anyone in the same LiveKit room; LiveKit has no server lock inside a room. Each player carries `mic`
(`off`, `on`, `muted`). Personal mute and block are the listener's own, in cinx-web.

| Message | Does |
|---|---|
| `voice:join` | answers `voice:token {url, token}` (one hour, microphone only, `canPublish` false while muted by the host), or `voice:unavailable` when `LIVEKIT_URL` is empty or LiveKit fails |
| `voice:ready` | the client is connected to LiveKit (after joining or reconnecting); only then is it subscribed, and all its subscriptions are sent again |
| `voice:mic {on}` | sets the avatar's `mic`; on `true` the server reads the microphone's track sid from LiveKit (never from the client) and starts routing it; ignored while muted by the host |
| `voice:mute {sessionId, muted}` | host only, not on themselves; revokes or restores publishing in LiveKit and sets `mic` to `muted` or `off`; the mute holds while the room lives, across rejoins |

Leaving the campus room removes the participant from the LiveKit room.

**Plans.** `src/features.ts` reads the `campus.*` keys from commerce's entitlement snapshot
(`contracts/entitlements/cinx-features.yaml`); the values per plan are seeded by commerce
`V15__campus_features.sql` (zones) and `V16__campus_clubs.sql` (clubs: create 1/3/10, capacity
10/30/80, quizzes per UTC day 5/100/unlimited, lecture Plus+, private Max). Club quizzes are counted
per UTC day (`quota.ts`, window `day`), zone quizzes and events per UTC month.

**Auth.** The gateway lets `/campus/**` through like `/ws/**`. `PlazaRoom.onAuth` verifies the
access token (signature against auth's JWKS, issuer, audience, `typ: at+jwt`) when a seat is requested; the socket that
follows carries only the reserved seat.

**Trust.** Clients move their own avatar; the server accepts a step only if it is reachable at
walking speed (`src/rooms/rules.ts` › `acceptMove`). Chat goes only to avatars within earshot.

## Run

```bash
pnpm install
pnpm dev          # host run: reads ../env/local.env, auth on :8888, MySQL on :3300, RabbitMQ on :5672
pnpm test         # unit tests for the room rules
pnpm typecheck
pnpm db:generate  # after editing src/db/schema.ts: writes the next SQL file in drizzle/
```

The server applies pending migrations in `drizzle/` before it listens. `campusdb` is created by
`mysql-init/04-campus.sql` on a fresh MySQL volume; on an existing one, create it by hand.
In Compose the service is `campus`; copy `env/dev/campus.env.example` to `env/dev/campus.env`.
