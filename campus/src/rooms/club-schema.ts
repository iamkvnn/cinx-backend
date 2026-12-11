import { schema, t, type SchemaType } from "@colyseus/schema";
import { LectureState, Player, QuizState } from "./schema.js";

/** A learner's club: the zone's layout and activities under the club's own id, title and template. */
export const ClubState = schema({
  clubId: t.string(),
  title: t.string(),
  ownerId: t.string(),
  /** `study`, `lounge` or `arena`: where a visitor spawns and the sign's colour. */
  template: t.string(),
  capacity: t.uint16(),
  /** Connected players in the whole room, like the Plaza's. */
  online: t.uint16(),
  /** View-tagged like the Plaza's: each client sees itself and the players near it. */
  players: t.map(Player).view(),
  quiz: QuizState,
  lecture: LectureState,
}, "ClubState");
export type ClubState = SchemaType<typeof ClubState>;
