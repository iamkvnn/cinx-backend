import type { Client } from "@colyseus/core";
import { ArraySchema, type MapSchema } from "@colyseus/schema";
import type { Principal } from "../auth.js";
import { recordActivities, type Activity } from "../activity.js";
import { config } from "../config.js";
import { enrolledVideoLessons, instructorIdsOf } from "../internal.js";
import { activityOf } from "../presence.js";
import { voiceGroup } from "./hearing.js";
import { padAt, sanitizeQuiz, sanitizeSlides, ZONE_BOUNDS, ZONE_SEATS, type QuizQuestion } from "./rules.js";
import type { LectureState, Player, QuizState } from "./schema.js";
import { WalkRoom } from "./WalkRoom.js";

const QUESTION_SECONDS = 15;
const REVEAL_SECONDS = 5;
const POINTS = 100;
// a lecture counts for XP from five minutes seated while it plays
const LECTURE_MIN_SECONDS = 5 * 60;

type ActivityState = {
  players: MapSchema<Player>;
  online: number;
  ownerId: string;
  quiz: QuizState;
  lecture: LectureState;
};

/** Whether the owner's plan lets a quiz game start; spending the use is part of the answer. */
export type QuizAllowance = { ok: true; leaderboard: boolean } | { ok: false; limit: number | null };

export interface LessonVideo { url: string; preview: boolean; courseId: string; courseTitle: string }

const NO_VIDEO = { videoUrl: "", hasVideo: false, courseId: "", courseTitle: "" };

/**
 * The zone layout's activities, shared by instructor zones and learner clubs: the quiz arena (host-written questions,
 * answered by standing on a pad) and the lecture hall (a lesson video and slides, in step for everyone). The host is
 * the room's owner; finished activities are credited for XP.
 */
export abstract class ActivityRoom<S extends ActivityState, M = unknown> extends WalkRoom<S, M> {
  protected readonly bounds = ZONE_BOUNDS;
  protected readonly seats = ZONE_SEATS;
  private questions: QuizQuestion[] = [];
  private leaderboard = false;
  /** Every player's score in the current game; mirrored into the state only when the plan has a leaderboard. */
  private readonly scores = new Map<string, number>();
  /** Per learner in the current game: questions answered and answered right, for the activity event. */
  private readonly answers = new Map<string, { answered: number; correct: number }>();
  /** Names of the current game's players, for the podium of their summaries. */
  private readonly names = new Map<string, string>();
  /** Seconds each learner sat in the lecture rows while the current lecture played. */
  private readonly watched = new Map<string, number>();

  /** A club sends the lesson link to each entitled viewer instead of putting it in the shared state. */
  protected readonly buyersOnly: boolean = false;
  /** The running club lecture's video, and who has been given its link. */
  private video: LessonVideo | null = null;
  private readonly entitled = new Set<string>();
  private readonly askedAt = new Map<string, number>();

  /** The id activities are credited under (`zoneId` of `campus.activity.completed`). */
  protected abstract placeId(): string;
  /** Spends one quiz game of the owner's plan, or says why not. */
  protected abstract spendQuiz(): Promise<QuizAllowance>;
  protected abstract lectureAllowed(): Promise<boolean>;
  /** The lesson's playable URL, or the `lecture:denied` reason. */
  protected abstract lessonVideo(courseId: string, lessonId: string): Promise<LessonVideo | { reason: string }>;

  protected resetActivities() {
    Object.assign(this.state.quiz, { phase: "idle", index: 0, total: 0, question: "", left: 0, answer: -1 });
    // the count starts here: left unset it stays NaN, and a viewer keeps an earlier lecture's link
    Object.assign(this.state.lecture, { live: false, playing: false, position: 0, slide: 0, round: 0, ...NO_VIDEO });
    this.video = null;
    this.entitled.clear();
  }

  protected setUpActivities() {
    this.onMessage("quiz:start", async (client, msg: { questions?: unknown }) => {
      if (!this.isHost(client)) return;
      if (this.state.quiz.phase === "question" || this.state.quiz.phase === "reveal") return client.send("quiz:denied", { reason: "running" });
      const questions = sanitizeQuiz(msg.questions);
      if (!questions) return client.send("quiz:denied", { reason: "invalid" });
      const allowance = await this.spendQuiz();
      if (!allowance.ok) return client.send("quiz:denied", { reason: "quota", limit: allowance.limit });
      this.questions = questions;
      this.leaderboard = allowance.leaderboard;
      this.scores.clear();
      this.answers.clear();
      this.names.clear();
      this.state.quiz.scores.clear();
      this.ask(0);
    });

    this.onMessage("quiz:stop", (client) => {
      if (!this.isHost(client)) return;
      const running = this.state.quiz.phase === "question" || this.state.quiz.phase === "reveal";
      Object.assign(this.state.quiz, { phase: "idle", left: 0, answer: -1 });
      // a stopped game earns nothing; only those who played are told
      if (running) for (const c of this.playersOfGame()) c.send("quiz:cancelled", {});
    });

    this.onMessage("lecture:start", async (client, msg: { title?: unknown; courseId?: unknown; lessonId?: unknown; slides?: unknown }) => {
      if (!this.isHost(client)) return;
      if (!(await this.lectureAllowed())) return client.send("lecture:denied", { reason: "plan" });
      const slides = sanitizeSlides(msg.slides, config.mediaOrigins);
      if (!slides) return client.send("lecture:denied", { reason: "slides" });
      let found: LessonVideo | null = null;
      if (typeof msg.courseId === "string" && typeof msg.lessonId === "string") {
        const video = await this.lessonVideo(msg.courseId, msg.lessonId);
        if ("reason" in video) return client.send("lecture:denied", { reason: video.reason });
        found = video;
      }
      if (!found && !slides.length) return client.send("lecture:denied", { reason: "empty" });
      const title = typeof msg.title === "string" ? msg.title.replace(/\s+/g, " ").trim().slice(0, 80) : "";
      this.watched.clear();
      this.entitled.clear();
      this.video = found;
      Object.assign(this.state.lecture, {
        live: true, title, playing: false, position: 0, slide: 0, round: this.state.lecture.round + 1,
        videoUrl: found && !this.buyersOnly ? found.url : "", hasVideo: !!found,
        courseId: found?.courseId ?? "", courseTitle: found?.courseTitle ?? "",
      });
      this.state.lecture.slides = new ArraySchema(...slides);
    });

    this.onMessage("lecture:control", (client, msg: { playing?: unknown; position?: unknown; slide?: unknown }) => {
      const lecture = this.state.lecture;
      if (!this.isHost(client) || !lecture.live) return;
      if (typeof msg.playing === "boolean") lecture.playing = msg.playing && lecture.hasVideo;
      if (typeof msg.position === "number" && Number.isFinite(msg.position) && msg.position >= 0) lecture.position = msg.position;
      if (typeof msg.slide === "number" && Number.isInteger(msg.slide) && msg.slide >= 0 && msg.slide < lecture.slides.length) lecture.slide = msg.slide;
    });

    this.onMessage("lecture:end", (client) => {
      if (!this.isHost(client)) return;
      this.creditLecture();
      Object.assign(this.state.lecture, { live: false, playing: false, position: 0, slide: 0, title: "", ...NO_VIDEO });
      this.video = null;
      this.state.lecture.slides = new ArraySchema();
      for (const p of this.state.players.values()) p.hand = false;
    });

    // a free preview, the host, or someone who holds or teaches the course; an empty url means "buy it first"
    this.onMessage("lecture:watch", async (client) => {
      const video = this.video;
      if (!video || !this.buyersOnly || !this.state.lecture.live) return;
      const userId = (client.auth as Principal).userId;
      const round = this.state.lecture.round;
      let allowed = video.preview || this.isHost(client) || this.entitled.has(userId);
      if (!allowed) {
        // each check calls learning, so one viewer is checked at most every two seconds
        if (Date.now() - (this.askedAt.get(userId) ?? 0) < 2000) return;
        this.askedAt.set(userId, Date.now());
        try {
          const [held, teachers] = await Promise.all([enrolledVideoLessons(userId), instructorIdsOf(video.courseId)]);
          allowed = held.courses.some((c) => c.courseId === video.courseId) || teachers.includes(userId);
        } catch (err) {
          return console.error("lecture access not checked", err); // the client asks again
        }
      }
      if (this.video !== video) return;
      if (allowed) this.entitled.add(userId);
      client.send("lecture:video", { round, url: allowed ? video.url : "" });
    });

    this.clock.setInterval(() => this.tick(), 1000);
    this.clock.setInterval(() => this.refreshActivity(), 1000);
  }

  /** What each player is doing, for friends: derived once a second from seats, pads and the game. */
  private refreshActivity() {
    const kind = this.place().kind;
    const quiz = this.state.quiz.phase === "question" || this.state.quiz.phase === "reveal";
    this.state.players.forEach((p, sessionId) => {
      this.setActivity(sessionId, p, activityOf({
        place: kind, seat: p.seat, host: p.userId === this.state.ownerId, quiz,
        playing: quiz && (this.answers.has(p.userId) || padAt(p.x, p.z) >= 0), lectureLive: this.state.lecture.live, session: this.inPublicSession(sessionId),
      }));
    });
  }

  protected override voiceGroupOf(_sessionId: string, p: Player): string | null {
    const quiz = this.state.quiz.phase === "question" || this.state.quiz.phase === "reveal";
    return voiceGroup({
      seat: p.seat, host: p.userId === this.state.ownerId, session: p.session,
      playing: quiz && (this.answers.has(p.userId) || padAt(p.x, p.z) >= 0), quiz, lectureLive: this.state.lecture.live,
    });
  }

  /** Records finished activities in the outbox; learning turns them into XP. A failed write is logged, not retried. */
  private credit(items: Activity[]) {
    recordActivities(items).catch((err) => console.error("campus activity not recorded", err));
  }

  protected creditLecture() {
    // someone who was never given the video did not attend
    const locked = this.buyersOnly && !!this.video;
    this.credit([...this.watched].filter(([userId, s]) => s >= LECTURE_MIN_SECONDS && (!locked || this.entitled.has(userId)))
      .map(([userId, s]) => ({ userId, zoneId: this.placeId(), activity: "LECTURE", minutes: Math.floor(s / 60) })));
    this.watched.clear();
  }

  protected isHost(client: Client) {
    return (client.auth as Principal).userId === this.state.ownerId;
  }

  /** The connected clients who answered at least one question of the current game. */
  private playersOfGame() {
    return this.clients.filter((c) => this.answers.has((c.auth as Principal).userId));
  }

  /**
   * Sends each player of the finished game its own summary; the podium and rank only when the plan has a leaderboard.
   * Someone who only watched gets nothing.
   */
  private sendSummaries() {
    const ranked = [...this.scores].sort((a, b) => b[1] - a[1]);
    const podium = this.leaderboard ? ranked.slice(0, 3).map(([userId, score]) => ({ userId, name: this.names.get(userId) ?? "", score })) : [];
    for (const client of this.playersOfGame()) {
      const userId = (client.auth as Principal).userId;
      const a = this.answers.get(userId)!;
      const score = this.scores.get(userId) ?? 0;
      // tied scores share a rank
      const rank = this.leaderboard ? ranked.filter(([, s]) => s > score).length + 1 : null;
      client.send("quiz:summary", { correct: a.correct, answered: a.answered, total: this.questions.length, score, rank, players: ranked.length, podium });
    }
  }

  private ask(index: number) {
    const q = this.questions[index];
    Object.assign(this.state.quiz, { phase: "question", index, total: this.questions.length, question: q.question, left: QUESTION_SECONDS, answer: -1 });
    this.state.quiz.options = new ArraySchema(...q.options);
  }

  /** Scores everyone standing on a pad when the time runs out; the pad under each avatar is its answer. */
  private reveal() {
    const q = this.questions[this.state.quiz.index];
    for (const client of this.clients) {
      const player = this.state.players.get(client.sessionId);
      // the host runs the game and does not play it
      if (!player || this.isHost(client)) continue;
      const pad = padAt(player.x, player.z);
      if (pad < 0) continue;
      const correct = pad === q.answer;
      const userId = (client.auth as Principal).userId;
      const tally = this.answers.get(userId) ?? { answered: 0, correct: 0 };
      this.answers.set(userId, { answered: tally.answered + 1, correct: tally.correct + (correct ? 1 : 0) });
      const score = (this.scores.get(userId) ?? 0) + (correct ? POINTS : 0);
      this.scores.set(userId, score);
      this.names.set(userId, player.name);
      if (this.leaderboard) this.state.quiz.scores.set(userId, score);
      client.send("quiz:result", { index: this.state.quiz.index, pad, correct, score });
    }
    Object.assign(this.state.quiz, { phase: "reveal", answer: q.answer, left: REVEAL_SECONDS });
  }

  private tick() {
    const quiz = this.state.quiz;
    if (quiz.phase === "question" || quiz.phase === "reveal") {
      quiz.left = Math.max(0, quiz.left - 1);
      if (quiz.left === 0) {
        if (quiz.phase === "question") this.reveal();
        else if (quiz.index + 1 < this.questions.length) this.ask(quiz.index + 1);
        else {
          Object.assign(quiz, { phase: "done", left: 0 });
          this.sendSummaries();
          this.credit([...this.answers].map(([userId, a]) => ({ userId, zoneId: this.placeId(), activity: "QUIZ_GAME", correct: a.correct, total: this.questions.length })));
        }
      }
    }
    if (this.state.lecture.playing) {
      this.state.lecture.position += 1;
      for (const p of this.state.players.values()) {
        if (p.seat.startsWith("lecture:") && p.userId !== this.state.ownerId) this.watched.set(p.userId, (this.watched.get(p.userId) ?? 0) + 1);
      }
    }
  }

  onDispose() {
    if (this.state.lecture.live) this.creditLecture();
  }
}
