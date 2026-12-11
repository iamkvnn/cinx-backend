import type { NextFunction, Request, Response } from "express";
import type { Principal } from "./auth.js";

/** What the campus API's routers share: the authenticated request and the two response shapes (`ApiResponse`, `ProblemDetail`). */

export type Authed = Request & { principal: Principal };
export type Middleware = (req: Request, res: Response, next: NextFunction) => unknown;

export const ok = (res: Response, message: string, data: unknown, status = 200) => res.status(status).json({ success: true, message, data });

/** A `ProblemDetail`; `code` names the reason a client shows (`club-limit`, `club-private`, ...). */
export const problem = (res: Response, status: number, title: string, detail: string, code?: string) =>
  res.status(status).type("application/problem+json").json({ type: "about:blank", title, status, detail, ...(code ? { code } : {}) });

export const me = (req: Request) => (req as Authed).principal;
