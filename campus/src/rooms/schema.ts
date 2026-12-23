import { schema, t, type SchemaType } from "@colyseus/schema";

/** One avatar as every client in the room sees it. */
export const Player = schema({
  userId: t.string(),
  name: t.string(),
  skin: t.string(),
  hair: t.string(),
  hairColor: t.string(),
  top: t.string(),
  bottom: t.string(),
  accessory: t.string(),
  /** `rules.ts` › `OUTFITS`. */
  outfit: t.string(),
  x: t.number(),
  z: t.number(),
  ry: t.number(),
  sitting: t.boolean(),
  /** The seat id taken (`lecture:r:c`, `study:t:n`), or "" when standing. */
  seat: t.string(),
  hand: t.boolean(),
  connected: t.boolean(),
  /** The player's status line (at most 60 characters, filtered); "" for none. */
  status: t.string(),
  /** `plaza`, `zone`, `club`, `quiz`, `lecture` or `session` (`presence.ts` › `activityOf`). */
  activity: t.string(),
  /** The microphone: `off`, `on`, or `muted` by the host (the player cannot turn it on in this room). */
  mic: t.string(),
  /** The id of the session the player is in (`sessions.ts`), "" for none. */
  session: t.string(),
}, "Player");
export type Player = SchemaType<typeof Player>;

export const PlazaState = schema({
  channel: t.uint8(),
  /** Connected players in the whole room; `players` holds only those near each viewer. */
  online: t.uint16(),
  /** View-tagged: each client sees only the players its StateView holds (itself and those nearby). */
  players: t.map(Player).view(),
}, "PlazaState");
export type PlazaState = SchemaType<typeof PlazaState>;

/** The arena's game. The answer of the current question is sent only at the reveal; scores only when the plan has a leaderboard. */
export const QuizState = schema({
  phase: t.string(),
  index: t.uint8(),
  total: t.uint8(),
  question: t.string(),
  options: t.array("string"),
  /** Seconds left in the current phase. */
  left: t.uint8(),
  /** -1 until the reveal. */
  answer: t.int8(),
  scores: t.map("uint16"),
}, "QuizState");
export type QuizState = SchemaType<typeof QuizState>;

/** The lecture hall: the host's video and slides, kept in step for everyone; `position` advances once a second while playing. */
export const LectureState = schema({
  live: t.boolean(),
  title: t.string(),
  /** Empty in a club: each viewer asks for the link (`lecture:watch`) and only a buyer gets it. */
  videoUrl: t.string(),
  hasVideo: t.boolean(),
  /** Counts the lectures started in this room, so a viewer's link is never used for a later one. */
  round: t.uint16(),
  courseId: t.string(),
  courseTitle: t.string(),
  playing: t.boolean(),
  position: t.float32(),
  slides: t.array("string"),
  slide: t.uint8(),
}, "LectureState");
export type LectureState = SchemaType<typeof LectureState>;

/** The zone's live event, or the next one within a day; times are epoch milliseconds. */
export const EventState = schema({
  id: t.string(),
  title: t.string(),
  kind: t.string(),
  startsAt: t.float64(),
  endsAt: t.float64(),
  live: t.boolean(),
  /** The course the event is for, "" when it is for all the owner's learners. */
  courseTitle: t.string(),
}, "EventState");
export type EventState = SchemaType<typeof EventState>;

export const ZoneState = schema({
  zoneId: t.string(),
  title: t.string(),
  ownerId: t.string(),
  capacity: t.uint16(),
  /** Connected players in the whole room, like the Plaza's. */
  online: t.uint16(),
  /** View-tagged like the Plaza's: each client sees itself and the players near it. */
  players: t.map(Player).view(),
  quiz: QuizState,
  lecture: LectureState,
  event: EventState,
}, "ZoneState");
export type ZoneState = SchemaType<typeof ZoneState>;
