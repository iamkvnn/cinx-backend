package com.cinx.learning.lab.application;

import com.cinx.common.exception.BadRequestException;
import com.cinx.common.exception.ErrorCode;
import com.cinx.common.exception.FieldValidationError;
import com.cinx.learning.lab.application.command.SaveLabProjectCommand;
import com.cinx.learning.lab.domain.LabFileRole;
import com.cinx.learning.lab.domain.LabPaths;
import com.cinx.learning.lab.domain.LabStack;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.cinx.learning.lab.domain.LabLimits.*;

/**
 * Holds a saved PROJECT draft to the stack catalog's limits: paths, unique and relative, roles, sizes. A draft may be
 * incomplete (no EDITABLE file, no test file): completeness is the check's job, as in phase A. The stack's own files are
 * not judged here: the save restores them.
 */
@Component
@RequiredArgsConstructor
class LabProjectValidator {
    static final int MIN_TIME_LIMIT_SEC = 10;
    static final int MIN_PROJECT_MEMORY_MB = 256;

    private final LabStackCatalog catalog;

    void validate(LabStack stack, String lockedStackId, SaveLabProjectCommand draft) {
        List<FieldValidationError> errors = new ArrayList<>();
        if (draft.stackId() != null && !draft.stackId().equals(lockedStackId)) {
            errors.add(error("stackId", "cannot change after the lab is created"));
        }
        maxBytes(errors, "statement", draft.statement(), MAX_STATEMENT_BYTES);
        range(errors, "estimatedMinutes", draft.estimatedMinutes(), MIN_ESTIMATED_MINUTES, MAX_ESTIMATED_MINUTES);
        range(errors, "timeLimitSec", draft.timeLimitSec(), MIN_TIME_LIMIT_SEC, stack.timeLimitSec());
        range(errors, "memoryLimitMb", draft.memoryLimitMb(), MIN_PROJECT_MEMORY_MB, stack.memoryLimitMb());
        range(errors, "maxSubmissions", draft.maxSubmissions(), 1, MAX_SUBMISSIONS);
        BigDecimal score = draft.passScore();
        if (score != null && (score.compareTo(BigDecimal.ONE) < 0 || score.compareTo(BigDecimal.TEN) > 0 || score.stripTrailingZeros().scale() > 2)) {
            errors.add(error("passScore", "must be from 1 to 10, at most two decimals"));
        }
        hints(errors, draft.hints());
        files(errors, stack, draft.files());

        if (!errors.isEmpty()) {
            throw new BadRequestException(ErrorCode.VALIDATION_FAILED, "The lab draft is not valid", Map.of("errors", errors));
        }
    }

    private void files(List<FieldValidationError> errors, LabStack stack, List<SaveLabProjectCommand.File> files) {
        LabStackCatalog.Limits limits = catalog.limits();
        if (files.size() > limits.maxFiles()) {
            errors.add(error("files", "at most " + limits.maxFiles() + " files"));
            return;
        }
        Set<String> seen = new HashSet<>();
        List<String> paths = new ArrayList<>();
        long total = 0;
        for (int i = 0; i < files.size(); i++) {
            SaveLabProjectCommand.File f = files.get(i);
            String field = "files[" + i + "]";
            String problem = LabPaths.problem(f.path());
            if (problem != null) {
                errors.add(error(field + ".path", problem));
                continue;
            }
            if (!seen.add(f.path())) {
                errors.add(error(field + ".path", "repeats another file's path"));
            }
            paths.add(f.path());
            if (stack.stackFiles().contains(f.path())) {
                continue;
            }
            LabFileRole role = f.role() == null ? catalog.roleFor(f.path()) : f.role();
            if (role == LabFileRole.STACK) {
                errors.add(error(field + ".role", "STACK is for the files the stack owns"));
            }
            maxBytes(errors, field + ".solution", f.solution(), limits.maxFileBytes());
            maxBytes(errors, field + ".starter", f.starter(), limits.maxFileBytes());
            total += bytes(f.solution());
        }
        if (total > limits.maxProjectBytes()) {
            errors.add(error("files", "at most " + (limits.maxProjectBytes() / 1024) + " KB in all"));
        }
        for (int i = 0; i < paths.size(); i++) {
            for (int j = i + 1; j < paths.size(); j++) {
                if (LabPaths.conflicts(paths.get(i), paths.get(j))) {
                    errors.add(error("files", paths.get(i) + " and " + paths.get(j) + " cannot both exist: one is a folder of the other"));
                }
            }
        }
    }

    private static void hints(List<FieldValidationError> errors, List<String> hints) {
        long count = hints.stream().filter(h -> h != null && !h.isBlank()).count();
        if (count > MAX_HINTS) {
            errors.add(error("hints", "at most " + MAX_HINTS + " hints"));
        }
        for (int i = 0; i < hints.size(); i++) {
            if (hints.get(i) != null && hints.get(i).length() > MAX_HINT_CHARS) {
                errors.add(error("hints[" + i + "]", "at most " + MAX_HINT_CHARS + " characters"));
            }
        }
    }

    private static void range(List<FieldValidationError> errors, String field, Integer value, int min, int max) {
        if (value != null && (value < min || value > max)) {
            errors.add(error(field, "must be from " + min + " to " + max));
        }
    }

    private static void maxBytes(List<FieldValidationError> errors, String field, String value, int max) {
        if (bytes(value) > max) {
            errors.add(error(field, "at most " + (max / 1024) + " KB"));
        }
    }

    private static long bytes(String value) {
        return value == null ? 0 : value.getBytes(StandardCharsets.UTF_8).length;
    }

    private static FieldValidationError error(String field, String message) {
        return new FieldValidationError(field, message, null);
    }
}
