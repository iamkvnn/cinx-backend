package com.cinx.learning.lab.application;

import com.cinx.common.exception.BadRequestException;
import com.cinx.common.exception.FieldValidationError;
import com.cinx.learning.lab.application.command.SaveLabDraftCommand;
import com.cinx.learning.lab.application.command.SaveLabDraftCommand.Language;
import com.cinx.learning.lab.application.command.SaveLabDraftCommand.TestCase;
import com.cinx.learning.lab.domain.LabLimits;
import com.cinx.learning.lab.domain.LabMode;
import com.cinx.learning.lab.domain.LabSignature;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.Arrays;
import java.util.List;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

class LabDraftValidatorTest {
    private final LabDraftValidator validator = new LabDraftValidator(new LabRuntimeCatalog());

    @Test
    void aCompleteDraftAndAnEmptyProgramDraftPass() {
        LabSignature signature = new LabSignature("add", List.of(new LabSignature.Param("a", "int")), "int");
        assertThatCode(() -> validator.validate(draft(LabMode.FUNCTION, signature, null, null, null,
                List.of(new TestCase(null, "one", "1", "2", true, 1, true)), null))).doesNotThrowAnyException();
        assertThatCode(() -> validator.validate(draft(LabMode.PROGRAM, null, null, null, null, null, null)))
                .doesNotThrowAnyException();
    }

    @Test
    void aFunctionLabNeedsASignatureWithValidNamesAndTypes() {
        assertThat(fields(draft(null, null, null, null, null, null, null))).contains("signature");

        LabSignature bad = new LabSignature("1x", Arrays.asList(new LabSignature.Param("a", "int"),
                new LabSignature.Param("a", "nope"), new LabSignature.Param(null, null)), "void?");
        assertThat(fields(draft(LabMode.FUNCTION, bad, null, null, null, null, null))).contains(
                "signature.functionName", "signature.params[1].name", "signature.params[1].type",
                "signature.params[2].name", "signature.params[2].type", "signature.returnType");

        LabSignature noParams = new LabSignature("f", List.of(), "int");
        assertThat(fields(draft(LabMode.FUNCTION, noParams, null, null, null, null, null))).contains("signature.params");
    }

    @Test
    void numericLimitsAndTheStatementSizeAreEnforced() {
        SaveLabDraftCommand draft = new SaveLabDraftCommand(LabMode.PROGRAM, null, "x".repeat(2_000_000), 100_000,
                new BigDecimal("11"), 1_000_000, 1_000_000, null, 100_000, null, null, null, null);

        assertThat(fields(draft)).contains("statement", "estimatedMinutes", "passScore", "timeLimitMs", "memoryLimitMb",
                "maxSubmissions");
        assertThat(fields(draft(LabMode.PROGRAM, null, new BigDecimal("0.5"), null, null, null, null))).containsExactly("passScore");
        assertThat(fields(draft(LabMode.PROGRAM, null, new BigDecimal("5.125"), null, null, null, null))).containsExactly("passScore");
    }

    @Test
    void languagesMustBeKnownUniqueAndTheReferenceNeedsASolution() {
        String runtime = new LabRuntimeCatalog().find("python").map(r -> r.id()).orElse("python");
        List<Language> languages = List.of(new Language("cobol", null, false, null),
                new Language(runtime, "x", false, " "), new Language(runtime, "x", false, null));

        assertThat(fields(draft(LabMode.PROGRAM, null, null, languages, runtime, null, null)))
                .contains("languages[0].runtimeId", "referenceRuntimeId");
    }

    @Test
    void casesAndHintsAreCheckedAgainstTheLimits() {
        LabSignature signature = new LabSignature("f", List.of(new LabSignature.Param("a", "int")), "int");
        List<TestCase> cases = List.of(
                new TestCase(null, "n".repeat(500), null, null, true, 100_000, true),
                new TestCase(null, null, "abc", "def", true, null, true));

        assertThat(fields(draft(LabMode.FUNCTION, signature, null, null, null, cases, null))).contains(
                "cases[0].input", "cases[0].name", "cases[0].weight", "cases[0].expected", "cases[1].input", "cases[1].expected");

        List<TestCase> tooMany = IntStream.range(0, LabLimits.MAX_CASES + 1)
                .mapToObj(i -> new TestCase(null, null, "1", null, true, null, false)).toList();
        assertThat(fields(draft(LabMode.PROGRAM, null, null, null, null, tooMany, null))).containsExactly("cases");

        List<String> hints = IntStream.range(0, LabLimits.MAX_HINTS + 1).mapToObj(i -> "h".repeat(LabLimits.MAX_HINT_CHARS + 1)).toList();
        assertThat(fields(draft(LabMode.PROGRAM, null, null, null, null, null, hints))).contains("hints", "hints[0]");
    }

    private static SaveLabDraftCommand draft(LabMode mode, LabSignature signature, BigDecimal passScore, List<Language> languages,
                                             String reference, List<TestCase> cases, List<String> hints) {
        return new SaveLabDraftCommand(mode, signature, null, null, passScore, null, null, null, null, reference, languages, cases, hints);
    }

    @SuppressWarnings("unchecked")
    private List<String> fields(SaveLabDraftCommand draft) {
        BadRequestException thrown = catchThrowableOfType(BadRequestException.class, () -> validator.validate(draft));
        assertThat(thrown).isNotNull();
        return ((List<FieldValidationError>) thrown.getProperties().get("errors")).stream().map(FieldValidationError::field).toList();
    }
}
