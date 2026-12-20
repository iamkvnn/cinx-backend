/** Settings from the environment; local defaults match the host profile of the Java services (`application-local.yaml`). */
const env = process.env;

export const DEFAULT_EARSHOT = 16;
/** Players farther than this are not in a client's view at all (`INTEREST_ADD`), so nobody can be heard beyond it. */
const MAX_EARSHOT = 30;

/** The metres within which players chat and hear each other: `CAMPUS_EARSHOT`, or the default when unset or not a sane number. */
export function parseEarshot(raw: string | undefined) {
  const n = Number(raw);
  return raw !== undefined && raw.trim() !== "" && Number.isFinite(n) && n > 0 ? Math.min(n, MAX_EARSHOT) : DEFAULT_EARSHOT;
}

export const config = {
  port: Number(env.CAMPUS_PORT ?? 2567),
  auth: {
    issuer: env.AUTH_ISSUER_URI ?? "http://localhost:8888",
    jwks: env.AUTH_JWK_SET_URI ?? "http://localhost:8888/.well-known/jwks.json",
    audience: env.AUTH_AUDIENCE ?? "cinx-api",
  },
  service: {
    clientId: "cinx-campus-service",
    clientSecret: env.CINX_CAMPUS_SERVICE_CLIENT_SECRET ?? "",
    tokenUri: env.AUTH_TOKEN_URI ?? "http://localhost:8888/oauth/token",
    commerce: env.COMMERCE_BASE_URL ?? "http://localhost:8087",
    learning: env.LEARNING_BASE_URL ?? "http://localhost:8084",
    user: env.USER_BASE_URL ?? "http://localhost:8089",
  },
  db: {
    host: env.CAMPUS_DB_HOST ?? "localhost",
    port: Number(env.CAMPUS_DB_PORT ?? env.MYSQL_PORT ?? 3300),
    database: env.CAMPUS_DB_NAME ?? "campusdb",
    user: env.CAMPUS_DB_USER ?? "root",
    password: env.CAMPUS_DB_PASSWORD ?? env.MYSQL_ROOT_PASSWORD ?? "",
  },
  /** Where slide images may come from: the object store learning's uploads go to. Empty accepts any http(s) image. */
  mediaOrigins: (env.CAMPUS_MEDIA_ORIGINS ?? "").split(",").map((s) => s.trim()).filter(Boolean),
  rabbit: {
    host: env.RABBITMQ_HOST ?? "localhost",
    port: Number(env.RABBITMQ_PORT ?? 5672),
    user: env.RABBITMQ_USERNAME ?? "cinx",
    password: env.RABBITMQ_PASSWORD ?? "",
  },
  plaza: {
    capacity: Number(env.CAMPUS_PLAZA_CAPACITY ?? 150),
  },
  hearing: { earshot: parseEarshot(env.CAMPUS_EARSHOT) },
  /** LiveKit for voice: `url` is what the browser dials, `apiUrl` what campus calls. An empty `url` turns voice off. */
  voice: {
    url: (env.LIVEKIT_URL ?? "").trim(),
    apiUrl: env.LIVEKIT_API_URL ?? "http://localhost:7880",
    apiKey: env.LIVEKIT_API_KEY ?? "",
    apiSecret: env.LIVEKIT_API_SECRET ?? "",
  },
  production: env.NODE_ENV === "production",
  /** A season code to force for development (`seasons.ts`); ignored in production. */
  seasonOverride: (env.CAMPUS_SEASON_OVERRIDE ?? "").trim(),
};
