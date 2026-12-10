/** Shapes of the job message, the bundle and the result, as in contracts/asyncapi/cinx-events.yaml and contracts/openapi/cinx-internal.yaml. */

export type Purpose = "RUN" | "SUBMIT" | "EXPECTED" | "VALIDATE_STARTER" | "VALIDATE_SOLUTION" | "VALIDATE_ENVIRONMENT";
export const PURPOSES: readonly Purpose[] = ["RUN", "SUBMIT", "EXPECTED", "VALIDATE_STARTER", "VALIDATE_SOLUTION", "VALIDATE_ENVIRONMENT"];

export type LabKind = "CODE" | "PROJECT" | "ENVIRONMENT";

export interface LabRunRequested {
  attemptId: string;
  lessonId: string;
  /** Absent means CODE. */
  kind?: LabKind;
  releaseId: string;
  contentHash: string;
  purpose: Purpose;
  /** ENVIRONMENT SUBMIT only: the live session whose machine is graded. */
  sessionId?: string | null;
  /** CODE: a runtime id; PROJECT: a stack id; ENVIRONMENT: an image id. */
  runtimeId: string;
  source: string;
  /** PROJECT: path to content of the attempt's own files. */
  files?: Record<string, string>;
  customInput?: string | null;
  caseIds: string[];
  limits: { timeLimitMs: number; memoryLimitMb: number; outputLimitBytes: number };
}

export type CaseStatus = "PASSED" | "WRONG_ANSWER" | "TIME_LIMIT" | "MEMORY_LIMIT" | "RUNTIME_ERROR" | "OUTPUT_LIMIT";
export type Outcome = "OK" | "COMPILE_ERROR" | "BUILD_ERROR" | "TIME_LIMIT" | "SESSION_GONE" | "INTERNAL_ERROR";
export type TestStatus = "PASSED" | "FAILED" | "ERROR" | "SKIPPED" | "TIME_LIMIT";

export interface LabTestResult {
  testId: string;
  file: string;
  name: string;
  status: TestStatus;
  timeMs: number;
  message?: string | null;
}

/** One step's check in an ENVIRONMENT submit. */
export interface LabStepResult {
  stepId: string;
  passed: boolean;
  /** The check script's stdout, 500 characters at most. */
  message: string | null;
  timeMs: number;
}

/** The instructor's check of an ENVIRONMENT lab, phase by phase (LabEnvironmentCheck in the AsyncAPI file). */
export interface LabEnvironmentCheck {
  setupOk: boolean;
  setupLog: string | null;
  setupMs: number;
  steps: {
    stepId: string;
    before: boolean | null;
    beforeMessage: string | null;
    solveOk: boolean | null;
    solveLog: string | null;
    after: boolean | null;
    afterMessage: string | null;
  }[];
}

export interface LabCaseResult {
  caseId: string;
  status: CaseStatus;
  timeMs: number;
  memoryKb: number;
  stdout: string | null;
  stderr: string | null;
}

export interface LabRunCompleted {
  attemptId: string;
  outcome: Outcome;
  compileOutput: string | null;
  customOutput?: string | null;
  cases: LabCaseResult[];
  /** PROJECT only: every test the framework reported. */
  tests?: LabTestResult[];
  /** PROJECT only: the last 16 KB of the build and test output. */
  buildLog?: string | null;
  /** ENVIRONMENT SUBMIT only: each step's check, in step order. */
  steps?: LabStepResult[];
  /** VALIDATE_ENVIRONMENT only. */
  environmentCheck?: LabEnvironmentCheck | null;
  startedAt: string;
  finishedAt: string;
}

export type Comparator = "VALUE" | "EXACT" | "TOKENS" | "FLOAT";

export interface LabSignature {
  functionName: string;
  params: { name: string; type: string }[];
  returnType: string;
}

export interface LabBundle {
  releaseId: string;
  lessonId: string;
  contentHash: string;
  kind?: "CODE";
  mode: "FUNCTION" | "PROGRAM";
  signature?: LabSignature | null;
  comparator: Comparator;
  floatTolerance: number;
  timeLimitMs: number;
  memoryLimitMb: number;
  sqlSetup?: string | null;
  languages: { runtimeId: string; starterCode: string }[];
  cases: { id: string; input: string; expected: string | null; visible: boolean; weight: number }[];
}

export type FileRole = "READ_ONLY" | "VISIBLE_TEST" | "HIDDEN_TEST" | "STACK";

/** A PROJECT release: the fixed files laid over an attempt's files, never the editable ones. */
export interface ProjectBundle {
  releaseId: string;
  lessonId: string;
  contentHash: string;
  kind: "PROJECT";
  stackId: string;
  files: { path: string; role: FileRole; content: string }[];
  editablePaths: string[];
  testIds?: string[] | null;
  timeLimitMs: number;
  memoryLimitMb: number;
}

/** An ENVIRONMENT release: the machine to build and the steps' scripts (which never leave the runner). */
export interface EnvironmentBundle {
  releaseId: string;
  lessonId: string;
  contentHash: string;
  kind: "ENVIRONMENT";
  environment: {
    imageId: string;
    /** Absent means STANDARD. */
    profile?: "STANDARD" | "ROOT";
    /** Validated again by the runner against the catalog; never trusted as it arrives. */
    recipe?: unknown;
    /** Learning's cache key; the runner derives its own from the validated recipe and the base image. */
    recipeHash?: string | null;
    setupScript: string;
    workDir: string;
    /** Sent by learning before phase E: the one preview port. */
    previewPort?: number | null;
    /** The lab's preview ports, in tab order (at most the catalog's preview.maxPorts). */
    previewPorts?: number[];
  };
  steps: { id: string; checkScript: string; solveScript: string }[];
  timeLimitMs?: number;
  memoryLimitMb?: number;
}

export type Bundle = LabBundle | ProjectBundle | EnvironmentBundle;
