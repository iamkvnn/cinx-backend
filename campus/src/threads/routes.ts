import express from "express";
import type { Middleware } from "../http.js";
import { commentRoutes } from "./comments.js";
import { moderationRoutes } from "./moderation.js";
import { postRoutes } from "./posts.js";

/**
 * The community board of a zone or a club: threads and their replies, edited by their authors, pinned, locked and
 * removed by the place's host, reported by readers. The place's live room hears about new posts (`thread:new`,
 * `thread:reply`); a reply tells the thread's author through `campus.thread.replied`.
 */

/** The board routes (`/places/…/threads`, `/threads/…`, `/replies/…`) behind the given bearer check. */
export function threadsApi(authenticate: Middleware) {
  const api = express.Router();
  api.use(["/places", "/threads", "/replies"], authenticate);
  postRoutes(api);
  commentRoutes(api);
  moderationRoutes(api);
  return api;
}
