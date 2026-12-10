/** Settings from the environment; defaults match the host profile of the other services. */
const env = process.env;

function int(name: string, fallback: number) {
  const n = Number(env[name]);
  return Number.isFinite(n) && n > 0 ? Math.floor(n) : fallback;
}

export const config = {
  port: int("RUNNER_PORT", 8094),
  /** Jobs graded at once; also the consumer's prefetch. */
  maxParallel: int("RUNNER_MAX_PARALLEL", 2),
  /** PROJECT jobs built and tested at once, and the second consumer's prefetch: a build is long and heavy. */
  maxParallelProject: int("RUNNER_MAX_PARALLEL_PROJECT", 1),
  auth: {
    clientId: "cinx-runner-service",
    clientSecret: env.CINX_RUNNER_SERVICE_CLIENT_SECRET ?? "",
    tokenUri: env.AUTH_TOKEN_URI ?? "http://localhost:8888/oauth/token",
  },
  learningBaseUrl: env.LEARNING_BASE_URL ?? "http://localhost:8084",
  rabbit: {
    /** A full URL wins over the host, port and credentials below. */
    url: (env.RUNNER_AMQP_URL ?? "").trim(),
    host: env.RABBITMQ_HOST ?? "localhost",
    port: int("RABBITMQ_PORT", 5672),
    user: env.RABBITMQ_USERNAME ?? "cinx",
    password: env.RABBITMQ_PASSWORD ?? "",
  },
  docker: {
    socketPath: env.DOCKER_SOCKET_PATH ?? "/var/run/docker.sock",
    /** `runsc` (gVisor) on a Linux host that has it, `runc` otherwise. */
    containerRuntime: env.RUNNER_CONTAINER_RUNTIME ?? "runc",
    cpus: Number(env.RUNNER_CPUS ?? 1) || 1,
    pidsLimit: int("RUNNER_PIDS_LIMIT", 256),
  },
  /** Hard cap on one attempt, compile and every case together. */
  attemptTimeoutMs: int("RUNNER_ATTEMPT_TIMEOUT_MS", 120_000),
  compileTimeoutMs: int("RUNNER_COMPILE_TIMEOUT_MS", 30_000),
  /** The runtime catalog; empty looks for ./contracts/ (a build copy) and then ../contracts/labs/ (the repository). */
  runtimesFile: (env.RUNNER_RUNTIMES_FILE ?? "").trim(),
  /** The stack catalog; empty looks for ./contracts/ (a build copy) and then ../contracts/labs/ (the repository). */
  stacksFile: (env.RUNNER_STACKS_FILE ?? "").trim(),
  /** ENVIRONMENT lab machines (cinx-lab-environments.yaml): sessions, their networks, the egress proxy, the socket and the preview. */
  lab: {
    /** The environment catalog; empty looks for ./contracts/ (a build copy) and then ../contracts/labs/ (the repository). */
    environmentsFile: (env.RUNNER_ENVIRONMENTS_FILE ?? "").trim(),
    /** Live learner machines at once; over it a START is answered FAILED. Learning's own cap is the real queue. */
    maxSessions: int("RUNNER_MAX_SESSIONS", 6),
    /** Throwaway machines of the instructor's check at once (not counted in maxSessions). */
    maxValidations: int("RUNNER_MAX_VALIDATIONS", 2),
    /** The session queue's prefetch: START, STOP, SUBMIT and VALIDATE are handled this many at a time. */
    maxParallelSession: int("RUNNER_MAX_PARALLEL_SESSION", 4),
    /** Every machine gets its own internal /28 network cut from this pool (IPv4 CIDR, /8 to /28), so pick a range the host and compose do not use. */
    pool: (env.RUNNER_LAB_POOL ?? "10.213.0.0/16").trim(),
    egressNetworkName: env.RUNNER_LAB_EGRESS_NETWORK ?? "cinx-lab-egress",
    proxyContainer: "lab-proxy",
    proxyImage: env.RUNNER_LAB_PROXY_IMAGE ?? "cinx-lab-proxy:1",
    /** Host port (127.0.0.1 only) the proxy's second listener (3129) is published on. */
    proxyHostPort: int("RUNNER_LAB_PROXY_HOST_PORT", 3129),
    /**
     * Where the runner reaches that listener to preview a machine: 127.0.0.1 and the published port for a runner on the host;
     * `lab-proxy` and 3129 for a runner in compose, which joins the egress network instead of any machine's network.
     */
    previewProxyHost: (env.RUNNER_LAB_PROXY_HOST ?? "127.0.0.1").trim(),
    previewProxyPort: int("RUNNER_LAB_PROXY_PORT", int("RUNNER_LAB_PROXY_HOST_PORT", 3129)),
    /** A ROOT machine on `runc` is refused unless this is true (dev only; production runs ROOT on gVisor, `runsc`). */
    allowRootOnRunc: (env.RUNNER_ALLOW_ROOT_ON_RUNC ?? "").trim().toLowerCase() === "true",
    /** Recipe images built at once (each is an apt install in its own container). */
    maxRecipeBuilds: int("RUNNER_MAX_RECIPE_BUILDS", 2),
    /** A recipe build (apt, files, learner script) is stopped after this long. */
    recipeBuildTimeoutSec: int("RUNNER_RECIPE_BUILD_TIMEOUT_SEC", 900),
    /** Recipe images not used for this many days are removed by the sweep. */
    recipeImageGcDays: int("RUNNER_RECIPE_IMAGE_GC_DAYS", 14),
    /** The secret learning signs socket and preview tickets with. Empty refuses every ticket. */
    ticketSecret: env.LAB_SESSION_TICKET_SECRET ?? "",
  },
};

export type Config = typeof config;
