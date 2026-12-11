/** The zone's live Q&A notice (`qna:asked`), kept free of Colyseus so it can be tested on its own. */

/** At most one notice per user in this window. */
export const QNA_GAP_MS = 30_000;

/** Whether a user who last sent a notice at `lastAt` (epoch ms) may send one at `now`. */
export function qnaAllowed(lastAt: number | undefined, now: number) {
  return lastAt === undefined || now - lastAt >= QNA_GAP_MS;
}

/** The course the notice names when it is one of the zone owner's, else null; its title is learning's, not the client's. */
export function ownerCourse<T extends { courseId: string }>(courses: readonly T[], courseId: unknown) {
  return typeof courseId === "string" ? (courses.find((c) => c.courseId === courseId) ?? null) : null;
}
