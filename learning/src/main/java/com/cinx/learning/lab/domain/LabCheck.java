package com.cinx.learning.lab.domain;

import com.fasterxml.jackson.annotation.JsonCreator;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * An instructor's check of one draft content (BR-LAB-01): the reference solution fills the expected outputs, then every
 * language's starter must fail at least one test and every solution must pass them all. A PROJECT's check keeps its two
 * runs in {@code project} instead. Stored on its candidate release.
 */
public record LabCheck(
        LabCheckStatus status,
        List<Issue> issues,
        List<Language> languages,
        LocalDateTime startedAt,
        LocalDateTime finishedAt,
        Project project,
        Environment environment) {

    @JsonCreator
    public LabCheck {
        issues = issues == null ? List.of() : List.copyOf(issues);
        languages = languages == null ? List.of() : List.copyOf(languages);
    }

    public LabCheck(LabCheckStatus status, List<Issue> issues, List<Language> languages, LocalDateTime startedAt,
                    LocalDateTime finishedAt, Project project) {
        this(status, issues, languages, startedAt, finishedAt, project, null);
    }

    public LabCheck(LabCheckStatus status, List<Issue> issues, List<Language> languages, LocalDateTime startedAt,
                    LocalDateTime finishedAt) {
        this(status, issues, languages, startedAt, finishedAt, null);
    }

    public enum IssueCode {
        NO_TESTS,
        NO_LANGUAGES,
        NO_REFERENCE_SOLUTION,
        REFERENCE_COMPILE_ERROR,
        REFERENCE_FAILED,
        NO_EDITABLE_FILE,
        SOLUTION_BUILD_ERROR,
        SOLUTION_FAILED,
        STARTER_PASSES,
        RUNNER_ERROR,
        SUPERSEDED,
        NO_STEPS,
        SETUP_FAILED,
        CHECK_PASSES_BEFORE,
        SOLVE_FAILED,
        CHECK_FAILS_AFTER
    }

    /** A reason the check failed; {@code runtimeId}, {@code caseId} and {@code caseStatus} when they apply */
    public record Issue(IssueCode code, String runtimeId, String caseId, LabCaseStatus caseStatus, String detail) {
        public static Issue of(IssueCode code) {
            return new Issue(code, null, null, null, null);
        }
    }

    /** One language's two runs; a null result is still running, a null solution with {@code hasSolution} false is never run */
    public record Language(String runtimeId, boolean hasSolution, Result starter, Result solution) {
        boolean done() {
            return starter != null && (!hasSolution || solution != null);
        }

        boolean ok() {
            return starter != null && starter.ok() && (!hasSolution || (solution != null && solution.ok()));
        }
    }

    public record Result(int passed, int total, boolean ok, long slowestMs, String compileOutput, List<Failure> failures) {
        public Result {
            failures = failures == null ? List.of() : List.copyOf(failures);
        }
    }

    public record Failure(String caseId, LabCaseStatus status, String stdout) {
    }

    public static LabCheck queued(List<Language> languages, LocalDateTime now) {
        return new LabCheck(LabCheckStatus.QUEUED, List.of(), languages, now, null);
    }

    public static LabCheck failed(List<Issue> issues, LocalDateTime now) {
        return new LabCheck(LabCheckStatus.FAILED, issues, List.of(), now, now);
    }

    public boolean finished() {
        return status == LabCheckStatus.PASSED || status == LabCheckStatus.FAILED;
    }

    public LabCheck running() {
        return new LabCheck(LabCheckStatus.RUNNING, issues, languages, startedAt, null, project, environment);
    }

    public LabCheck fail(List<Issue> more, LocalDateTime now) {
        List<Issue> all = new ArrayList<>(issues);
        all.addAll(more);
        return new LabCheck(LabCheckStatus.FAILED, all, languages, startedAt, now, project, environment);
    }

    /** Records one validation run; once every language is done the check passes or fails. */
    public LabCheck record(String runtimeId, LabAttemptPurpose purpose, Result result, LocalDateTime now) {
        List<Language> next = languages.stream().map(l -> !Objects.equals(l.runtimeId(), runtimeId) ? l
                : purpose == LabAttemptPurpose.VALIDATE_STARTER
                        ? new Language(l.runtimeId(), l.hasSolution(), result, l.solution())
                        : new Language(l.runtimeId(), l.hasSolution(), l.starter(), result)).toList();
        if (!next.stream().allMatch(Language::done)) {
            return new LabCheck(LabCheckStatus.RUNNING, issues, next, startedAt, null, project);
        }
        boolean ok = issues.isEmpty() && next.stream().allMatch(Language::ok);
        return new LabCheck(ok ? LabCheckStatus.PASSED : LabCheckStatus.FAILED, issues, next, startedAt, now, project);
    }

    public static LabCheck queuedProject(LocalDateTime now) {
        return new LabCheck(LabCheckStatus.QUEUED, List.of(), List.of(), now, null, new Project(null, null));
    }

    /**
     * Records one of a PROJECT's two runs; once both are in, the check passes or fails. The solution must build, report at
     * least one test and pass every test it reported (that list is the release's). The starter must fail at least one of
     * those tests or not build; a test it does not report counts as failed.
     */
    public LabCheck recordProject(LabAttemptPurpose purpose, ProjectRun run, LocalDateTime now) {
        Project current = project == null ? new Project(null, null) : project;
        Project next = purpose == LabAttemptPurpose.VALIDATE_STARTER
                ? new Project(current.solution(), run) : new Project(run, current.starter());
        if (next.solution() == null || next.starter() == null) {
            return new LabCheck(LabCheckStatus.RUNNING, issues, languages, startedAt, null, next);
        }
        List<Issue> all = new ArrayList<>(issues);
        all.addAll(next.verdict());
        return new LabCheck(all.isEmpty() ? LabCheckStatus.PASSED : LabCheckStatus.FAILED, all, languages, startedAt, now, next);
    }

    /** A PROJECT's two runs: the reference solution's and the starter's; a null run is still running */
    public record Project(ProjectRun solution, ProjectRun starter) {
        /** Every test the solution reported, with how each run ended; the starter alone when the solution has not reported */
        public List<ProjectTest> tests() {
            ProjectRun base = solution != null && !solution.tests().isEmpty() ? solution : starter;
            if (base == null) {
                return List.of();
            }
            Map<String, ProjectRunTest> mine = starter == null ? Map.of() : byId(starter);
            Map<String, ProjectRunTest> sol = solution == null ? Map.of() : byId(solution);
            return base.tests().stream().map(t -> new ProjectTest(t.id(), t.file(), t.name(), t.hidden(),
                    sol.containsKey(t.id()) ? sol.get(t.id()).status() : null,
                    mine.containsKey(t.id()) ? mine.get(t.id()).status() : null,
                    sol.containsKey(t.id()) && sol.get(t.id()).status() != LabTestStatus.PASSED ? sol.get(t.id()).message() : null)).toList();
        }

        List<Issue> verdict() {
            List<Issue> issues = new ArrayList<>();
            if (solution.outcome() == LabRunOutcome.BUILD_ERROR || solution.outcome() == LabRunOutcome.COMPILE_ERROR) {
                issues.add(new Issue(IssueCode.SOLUTION_BUILD_ERROR, null, null, null, solution.buildLog()));
            } else if (solution.outcome() != LabRunOutcome.OK) {
                issues.add(new Issue(IssueCode.SOLUTION_FAILED, null, null, null, solution.outcome().name()));
            } else if (solution.tests().isEmpty()) {
                issues.add(Issue.of(IssueCode.NO_TESTS));
            } else {
                solution.tests().stream().filter(t -> t.status() != LabTestStatus.PASSED)
                        .forEach(t -> issues.add(new Issue(IssueCode.SOLUTION_FAILED, null, t.id(), null, t.message())));
            }
            if (issues.isEmpty() && starterPassesEverything()) {
                issues.add(Issue.of(IssueCode.STARTER_PASSES));
            }
            return issues;
        }

        private boolean starterPassesEverything() {
            if (starter.outcome() != LabRunOutcome.OK) {
                return false;
            }
            Map<String, ProjectRunTest> reported = byId(starter);
            return solution.tests().stream().allMatch(t -> reported.containsKey(t.id()) && reported.get(t.id()).status() == LabTestStatus.PASSED);
        }

        private static Map<String, ProjectRunTest> byId(ProjectRun run) {
            Map<String, ProjectRunTest> result = new LinkedHashMap<>();
            run.tests().forEach(t -> result.putIfAbsent(t.id(), t));
            return result;
        }
    }

    /** One of a PROJECT's runs: how it ended, its build log (last 16 KB) and every test it reported */
    public record ProjectRun(LabRunOutcome outcome, String buildLog, long durationMs, List<ProjectRunTest> tests) {
        public ProjectRun {
            tests = tests == null ? List.of() : List.copyOf(tests);
        }
    }

    /** A test as one run reported it; {@code hidden} is true unless its file is a VISIBLE_TEST file of the lab */
    public record ProjectRunTest(String id, String file, String name, boolean hidden, LabTestStatus status, String message) {
    }

    /** A test of the solution's list with the status each run gave it; null while that run is pending or did not report it */
    public record ProjectTest(String id, String file, String name, boolean hidden, LabTestStatus solution, LabTestStatus starter,
                              String message) {
    }

    public static LabCheck queuedEnvironment(LocalDateTime now) {
        return new LabCheck(LabCheckStatus.QUEUED, List.of(), List.of(), now, null, null, null);
    }

    /**
     * Records an ENVIRONMENT's check result and judges it against the draft's step ids: it passes only when setup worked,
     * every check failed on the fresh machine, every solve script worked, and every check passed afterwards.
     */
    public LabCheck recordEnvironment(Environment result, List<String> stepIds, LocalDateTime now) {
        List<Issue> found = result.verdict(stepIds);
        return new LabCheck(found.isEmpty() ? LabCheckStatus.PASSED : LabCheckStatus.FAILED, found, languages, startedAt, now, project, result);
    }

    /**
     * What the runner reported for an ENVIRONMENT check; {@code steps} are in the draft's order. A step's issue carries its
     * id in {@link Issue#caseId()}.
     */
    public record Environment(boolean setupOk, String setupLog, long setupMs, List<EnvironmentStep> steps) {
        public Environment {
            steps = steps == null ? List.of() : List.copyOf(steps);
        }

        public List<Issue> verdict(List<String> stepIds) {
            List<Issue> issues = new ArrayList<>();
            if (stepIds.isEmpty()) {
                issues.add(Issue.of(IssueCode.NO_STEPS));
                return issues;
            }
            if (!setupOk) {
                issues.add(new Issue(IssueCode.SETUP_FAILED, null, null, null, setupLog));
                return issues;
            }
            Map<String, EnvironmentStep> byId = new LinkedHashMap<>();
            steps.forEach(s -> byId.putIfAbsent(s.stepId(), s));
            for (String id : stepIds) {
                EnvironmentStep step = byId.get(id);
                if (step == null || step.before() == null) {
                    issues.add(new Issue(IssueCode.RUNNER_ERROR, null, id, null, "no result for this task"));
                    continue;
                }
                if (step.before()) {
                    issues.add(new Issue(IssueCode.CHECK_PASSES_BEFORE, null, id, null, step.beforeMessage()));
                }
                if (!Boolean.TRUE.equals(step.solveOk())) {
                    issues.add(new Issue(IssueCode.SOLVE_FAILED, null, id, null, step.solveLog()));
                }
                if (!Boolean.TRUE.equals(step.after())) {
                    issues.add(new Issue(IssueCode.CHECK_FAILS_AFTER, null, id, null, step.afterMessage()));
                }
            }
            return issues;
        }
    }

    /** One task of an ENVIRONMENT check: its check before, its solve script, its check after */
    public record EnvironmentStep(String stepId, Boolean before, String beforeMessage, Boolean solveOk, String solveLog, Boolean after,
                                  String afterMessage) {
    }

    /** A starter is right when it fails at least one test: it does not compile, or a test does not pass. */
    public static Result starterResult(LabRunResult run, int total) {
        int passed = passed(run);
        boolean ok = run.outcome() == LabRunOutcome.COMPILE_ERROR || (run.outcome() == LabRunOutcome.OK && passed < total);
        return new Result(passed, total, ok, slowest(run), run.compileOutput(), List.of());
    }

    /** A solution is right when it compiles and passes every test within the limits. */
    public static Result solutionResult(LabRunResult run, int total) {
        int passed = passed(run);
        boolean ok = run.outcome() == LabRunOutcome.OK && passed == total;
        List<Failure> failures = run.cases().stream()
                .filter(c -> c.status() != LabCaseStatus.PASSED)
                .map(c -> new Failure(c.caseId(), c.status(), c.stdout()))
                .toList();
        return new Result(passed, total, ok, slowest(run), run.compileOutput(), failures);
    }

    private static int passed(LabRunResult run) {
        return run.outcome() != LabRunOutcome.OK ? 0
                : (int) run.cases().stream().filter(c -> c.status() == LabCaseStatus.PASSED).count();
    }

    private static long slowest(LabRunResult run) {
        return run.cases().stream().mapToLong(LabRunResult.Case::timeMs).max().orElse(0);
    }
}
