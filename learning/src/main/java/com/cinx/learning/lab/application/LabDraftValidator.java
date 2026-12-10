package com.cinx.learning.lab.application;

import com.cinx.common.exception.BadRequestException;
import com.cinx.common.exception.ErrorCode;
import com.cinx.common.exception.FieldValidationError;
import com.cinx.learning.lab.application.command.SaveLabDraftCommand;
import com.cinx.learning.lab.domain.LabMode;
import com.cinx.learning.lab.domain.LabRuntime;
import com.cinx.learning.lab.domain.LabSignature;
import com.cinx.learning.lab.domain.LabValues;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

import static com.cinx.learning.lab.domain.LabLimits.*;

/**
 * Holds a saved draft to the limits and, in FUNCTION mode, every test literal to the signature's types (BR-LAB-14).
 * A draft may be incomplete (no language, no case): completeness is the check's job, not the save's.
 */
@Component
@RequiredArgsConstructor
class LabDraftValidator {
    private static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");

    private final LabRuntimeCatalog catalog;

    void validate(SaveLabDraftCommand draft) {
        List<FieldValidationError> errors = new ArrayList<>();
        LabMode mode = draft.mode() == null ? LabMode.FUNCTION : draft.mode();

        maxBytes(errors, "statement", draft.statement(), MAX_STATEMENT_BYTES);
        range(errors, "estimatedMinutes", draft.estimatedMinutes(), MIN_ESTIMATED_MINUTES, MAX_ESTIMATED_MINUTES);
        range(errors, "timeLimitMs", draft.timeLimitMs(), MIN_TIME_LIMIT_MS, MAX_TIME_LIMIT_MS);
        range(errors, "memoryLimitMb", draft.memoryLimitMb(), MIN_MEMORY_MB, MAX_MEMORY_MB);
        range(errors, "maxSubmissions", draft.maxSubmissions(), 1, MAX_SUBMISSIONS);
        passScore(errors, draft.passScore());

        if (mode == LabMode.FUNCTION) {
            signature(errors, draft.signature());
        }
        languages(errors, mode, draft);
        cases(errors, mode, draft);
        hints(errors, draft.hints());

        if (!errors.isEmpty()) {
            throw new BadRequestException(ErrorCode.VALIDATION_FAILED, "The lab draft is not valid", Map.of("errors", errors));
        }
    }

    private void signature(List<FieldValidationError> errors, LabSignature signature) {
        if (signature == null) {
            errors.add(error("signature", "a FUNCTION lab needs a signature"));
            return;
        }
        identifier(errors, "signature.functionName", signature.functionName());
        if (signature.params().isEmpty() || signature.params().size() > MAX_PARAMS) {
            errors.add(error("signature.params", "needs 1 to " + MAX_PARAMS + " parameters"));
        }
        Set<String> names = new HashSet<>();
        for (int i = 0; i < signature.params().size(); i++) {
            LabSignature.Param p = signature.params().get(i);
            String field = "signature.params[" + i + "]";
            identifier(errors, field + ".name", p.name());
            if (p.name() != null && !names.add(p.name())) {
                errors.add(error(field + ".name", "repeats another parameter's name"));
            }
            valueType(errors, field + ".type", p.type());
        }
        valueType(errors, "signature.returnType", signature.returnType());
    }

    private void languages(List<FieldValidationError> errors, LabMode mode, SaveLabDraftCommand draft) {
        Set<String> seen = new HashSet<>();
        Set<String> withSolution = new HashSet<>();
        for (int i = 0; i < draft.languages().size(); i++) {
            SaveLabDraftCommand.Language l = draft.languages().get(i);
            String field = "languages[" + i + "]";
            Optional<LabRuntime> runtime = catalog.find(l.runtimeId());
            if (runtime.isEmpty()) {
                errors.add(error(field + ".runtimeId", "is not a runtime the platform runs"));
                continue;
            }
            if (!seen.add(l.runtimeId())) {
                errors.add(error(field + ".runtimeId", "is offered twice"));
            }
            if (mode == LabMode.FUNCTION && !runtime.get().supportsFunctionMode()) {
                errors.add(error(field + ".runtimeId", "runs PROGRAM labs only"));
            }
            maxBytes(errors, field + ".starterCode", l.starterCode(), MAX_SOURCE_BYTES);
            maxBytes(errors, field + ".solutionCode", l.solutionCode(), MAX_SOURCE_BYTES);
            if (l.solutionCode() != null && !l.solutionCode().isBlank()) {
                withSolution.add(l.runtimeId());
            }
        }
        if (draft.referenceRuntimeId() != null && !withSolution.contains(draft.referenceRuntimeId())) {
            errors.add(error("referenceRuntimeId", "must be a language of this lab with a solution"));
        }
    }

    private void cases(List<FieldValidationError> errors, LabMode mode, SaveLabDraftCommand draft) {
        if (draft.cases().size() > MAX_CASES) {
            errors.add(error("cases", "at most " + MAX_CASES + " test cases"));
            return;
        }
        LabSignature signature = draft.signature();
        boolean typed = mode == LabMode.FUNCTION && signature != null && !signature.params().isEmpty()
                && signature.params().stream().allMatch(p -> LabValues.TYPES.contains(p.type()))
                && LabValues.TYPES.contains(signature.returnType());
        for (int i = 0; i < draft.cases().size(); i++) {
            SaveLabDraftCommand.TestCase c = draft.cases().get(i);
            String field = "cases[" + i + "]";
            if (c.input() == null) {
                errors.add(error(field + ".input", "is required"));
            }
            maxBytes(errors, field + ".input", c.input(), MAX_CASE_BYTES);
            maxBytes(errors, field + ".expected", c.expected(), MAX_CASE_BYTES);
            if (c.name() != null && c.name().length() > MAX_CASE_NAME_CHARS) {
                errors.add(error(field + ".name", "at most " + MAX_CASE_NAME_CHARS + " characters"));
            }
            range(errors, field + ".weight", c.weight(), MIN_WEIGHT, MAX_WEIGHT);
            if (c.expectedLocked() && (c.expected() == null || c.expected().isBlank())) {
                errors.add(error(field + ".expected", "a locked test needs its expected output"));
            }
            if (typed && c.input() != null) {
                LabValues.checkInput(c.input(), signature.params())
                        .forEach(issue -> errors.add(error(field + ".input", issue)));
                if (c.expectedLocked() && c.expected() != null && !c.expected().isBlank()) {
                    String problem = LabValues.check(c.expected(), signature.returnType());
                    if (problem != null) {
                        errors.add(error(field + ".expected", problem));
                    }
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

    private static void passScore(List<FieldValidationError> errors, BigDecimal score) {
        if (score != null && (score.compareTo(BigDecimal.ONE) < 0 || score.compareTo(BigDecimal.TEN) > 0
                || score.stripTrailingZeros().scale() > 2)) {
            errors.add(error("passScore", "must be from 1 to 10, at most two decimals"));
        }
    }

    private static void identifier(List<FieldValidationError> errors, String field, String name) {
        if (name == null || name.length() > MAX_IDENTIFIER_CHARS || !IDENTIFIER.matcher(name).matches()) {
            errors.add(error(field, "must be an identifier of at most " + MAX_IDENTIFIER_CHARS + " letters, digits or _"));
        }
    }

    private void valueType(List<FieldValidationError> errors, String field, String type) {
        if (type == null || !LabValues.TYPES.contains(type) || !catalog.valueTypes().contains(type)) {
            errors.add(error(field, "is not a supported value type"));
        }
    }

    private static void range(List<FieldValidationError> errors, String field, Integer value, int min, int max) {
        if (value != null && (value < min || value > max)) {
            errors.add(error(field, "must be from " + min + " to " + max));
        }
    }

    private static void maxBytes(List<FieldValidationError> errors, String field, String value, int max) {
        if (value != null && value.getBytes(StandardCharsets.UTF_8).length > max) {
            errors.add(error(field, "at most " + (max / 1024) + " KB"));
        }
    }

    private static FieldValidationError error(String field, String message) {
        return new FieldValidationError(field, message, null);
    }
}
