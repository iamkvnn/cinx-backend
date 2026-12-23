import { createServiceToken } from "@cinx/service-token";
import { config } from "./config.js";

/** Calls to other services' `/internal/**` APIs with a service token from the auth service, as `CinxServiceTokenRequestInterceptor` does in Java. */

type Target = "learning" | "commerce" | "user";

/** auth issues one token per target service, so each target keeps its own. */
const tokenFor = (target: Target) =>
  createServiceToken({
    tokenUri: config.service.tokenUri,
    clientId: config.service.clientId,
    clientSecret: config.service.clientSecret,
    audience: `cinx-${target}-internal`,
  });
const serviceTokens = { learning: tokenFor("learning"), commerce: tokenFor("commerce"), user: tokenFor("user") };

async function getInternal<T>(target: Target, path: string): Promise<T> {
  const res = await fetch(`${config.service[target]}${path}`, {
    headers: { authorization: `Bearer ${await serviceTokens[target].get()}` },
    signal: AbortSignal.timeout(5000),
  });
  if (!res.ok) throw new Error(`GET ${path} failed: ${res.status}`);
  return ((await res.json()) as { data: T }).data;
}

/** Whether the learner holds any course of the instructor (learning). */
export async function holdsCourseOf(instructorId: string, userId: string) {
  const data = await getInternal<{ hasAccess: boolean }>(
    "learning",
    `/internal/instructors/${encodeURIComponent(instructorId)}/learners/${encodeURIComponent(userId)}/access`,
  );
  return data.hasAccess;
}

/** The instructors who teach a course (learning). */
export async function instructorIdsOf(courseId: string) {
  return getInternal<string[]>("learning", `/internal/courses/${encodeURIComponent(courseId)}/instructor-ids`);
}

/** A published lesson's title and type (learning); rejects when the course or lesson is not there. */
export async function lessonOf(courseId: string, lessonId: string) {
  return getInternal<{ id: string; title: string; lessonType: string }>(
    "learning",
    `/internal/courses/${encodeURIComponent(courseId)}/lessons/${encodeURIComponent(lessonId)}`,
  );
}

/** The video a lecture plays and whether its lesson is a free preview (learning); the room decides who receives it. */
export async function videoOf(courseId: string, lessonId: string) {
  return getInternal<{ videoUrl?: string; preview?: boolean }>(
    "learning",
    `/internal/courses/${encodeURIComponent(courseId)}/lessons/${encodeURIComponent(lessonId)}/lecture-video`,
  );
}

export interface EnrolledVideoLessons {
  courses: { courseId: string; title: string; lessons: { lessonId: string; title: string; durationSec: number }[] }[];
}

/** The video lessons of the courses the user holds (learning); a club owner lectures from these. */
export async function enrolledVideoLessons(userId: string) {
  return getInternal<EnrolledVideoLessons>("learning", `/internal/enrollments/users/${encodeURIComponent(userId)}/video-lessons`);
}

/** The video lessons of the courses the instructor teaches (learning); a zone host lectures from these. */
export async function taughtVideoLessons(instructorId: string) {
  return getInternal<EnrolledVideoLessons>("learning", `/internal/instructors/${encodeURIComponent(instructorId)}/video-lessons`);
}

/** How many learners hold at least one of the instructor's courses, i.e. may enter the zone (learning). */
export async function learnerCountOf(instructorId: string) {
  const data = await getInternal<{ learners: number }>("learning", `/internal/instructors/${encodeURIComponent(instructorId)}/learners/count`);
  return data.learners;
}

/** The learners who hold at least one of the instructor's courses (learning); they hear about the zone's new events. */
export async function learnerIdsOf(instructorId: string) {
  const data = await getInternal<{ userIds: string[] }>("learning", `/internal/instructors/${encodeURIComponent(instructorId)}/learners`);
  return data.userIds;
}

export interface InstructorCourse { courseId: string; title: string; thumbnailUrl: string | null; enrolled: boolean }

/** The published courses the instructor teaches, with whether the user holds each (learning). */
export async function coursesOf(instructorId: string, userId: string): Promise<InstructorCourse[]> {
  const data = await getInternal<{ courses: InstructorCourse[] }>(
    "learning",
    `/internal/instructors/${encodeURIComponent(instructorId)}/courses?userId=${encodeURIComponent(userId)}`,
  );
  return data.courses.map((c) => ({ courseId: c.courseId, title: c.title, thumbnailUrl: c.thumbnailUrl ?? null, enrolled: !!c.enrolled }));
}

/** The learners entitled to a course, without its owner and instructors (learning); they hear about events on it. */
export async function courseLearnerIds(courseId: string) {
  const data = await getInternal<{ userIds: string[] }>("learning", `/internal/courses/${encodeURIComponent(courseId)}/learners`);
  return data.userIds;
}

/** The user's entitlement snapshot (commerce). */
export async function entitlementSnapshot(userId: string) {
  return getInternal<Record<string, unknown>>("commerce", `/internal/entitlements/users/${encodeURIComponent(userId)}`);
}

/** The user's friends (user service, permission `user.internal.friends.read`). */
/** Display names from the users' profiles, the name the rest of the web shows; a miss is remembered for a minute. */
const profileNames = new Map<string, { name: string | null; at: number }>();

/** The user's profile name (user service), cached five minutes; null when the profile cannot be read. */
export async function profileNameOf(userId: string) {
  const hit = profileNames.get(userId);
  if (hit && Date.now() - hit.at < (hit.name ? 5 * 60_000 : 60_000)) return hit.name;
  const name = await getInternal<{ name?: string | null }>("user", `/internal/users/${encodeURIComponent(userId)}`)
    .then((d) => d.name?.replace(/\s+/g, " ").trim() || null)
    .catch(() => null);
  profileNames.set(userId, { name, at: Date.now() });
  return name;
}

export async function friendIdsOf(userId: string) {
  const data = await getInternal<{ userIds: string[] }>("user", `/internal/users/${encodeURIComponent(userId)}/friends`);
  return data.userIds;
}
