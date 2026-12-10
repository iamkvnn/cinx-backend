package com.cinx.learning.lab.domain;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class LabProjectDomainTest {
    private static LabRunResult.Test test(String id, LabTestStatus status) {
        return new LabRunResult.Test(id, "tests/a.test.js", id, status, 5, null);
    }

    private static LabRunResult ran(LabRunOutcome outcome, LabRunResult.Test... tests) {
        return new LabRunResult(outcome, null, null, List.of(), Instant.now(), Instant.now(), List.of(tests), null);
    }

    @Test
    void aProjectScoresOnePointATestOverTheReleasesList() {
        List<String> list = List.of("a", "b", "c");

        assertThat(LabScore.ofTests(list, ran(LabRunOutcome.OK, test("a", LabTestStatus.PASSED), test("b", LabTestStatus.PASSED),
                test("c", LabTestStatus.PASSED)))).isEqualByComparingTo("10.00");
        assertThat(LabScore.ofTests(list, ran(LabRunOutcome.OK, test("a", LabTestStatus.PASSED), test("b", LabTestStatus.FAILED),
                test("c", LabTestStatus.ERROR)))).isEqualTo(new BigDecimal("3.33"));
        assertThat(LabScore.ofTests(list, ran(LabRunOutcome.OK, test("a", LabTestStatus.PASSED), test("b", LabTestStatus.PASSED))))
                .isEqualTo(new BigDecimal("6.67"));
    }

    @Test
    void aMissingTestFailsAnUnknownOneIsIgnoredAndARepeatedOneNeedsEveryReportPassed() {
        List<String> list = List.of("a", "b");

        // "b" is missing: the learner cannot shrink the denominator
        assertThat(LabScore.ofTests(list, ran(LabRunOutcome.OK, test("a", LabTestStatus.PASSED)))).isEqualTo(new BigDecimal("5.00"));
        assertThat(LabScore.ofTests(list, ran(LabRunOutcome.OK, test("a", LabTestStatus.PASSED), test("zzz", LabTestStatus.PASSED))))
                .isEqualTo(new BigDecimal("5.00"));
        assertThat(LabScore.ofTests(list, ran(LabRunOutcome.OK, test("a", LabTestStatus.PASSED), test("a", LabTestStatus.FAILED),
                test("b", LabTestStatus.PASSED)))).isEqualTo(new BigDecimal("5.00"));
        assertThat(LabScore.ofTests(List.of(), ran(LabRunOutcome.OK, test("a", LabTestStatus.PASSED)))).isEqualTo(new BigDecimal("0.00"));
        assertThat(LabScore.ofTests(list, ran(LabRunOutcome.BUILD_ERROR))).isEqualTo(new BigDecimal("0.00"));
    }

    @Test
    void testsThatReportedBeforeATimeLimitStillCount() {
        assertThat(LabScore.ofTests(List.of("a", "b"), ran(LabRunOutcome.TIME_LIMIT, test("a", LabTestStatus.PASSED)))).isEqualTo(new BigDecimal("5.00"));
    }

    @Test
    void startersComeFromTheMarkerRegionInEverySyntax() {
        assertThat(LabStarters.file("src/a.js", "function f() {\n  // BEGIN SOLUTION\n  return 1;\n  // END SOLUTION\n}"))
                .isEqualTo("function f() {\n  // TODO: viết phần này\n}");
        assertThat(LabStarters.file("a.py", "def f():\n    # BEGIN SOLUTION\n    return 1\n    # END SOLUTION"))
                .isEqualTo("def f():\n    pass  # TODO: viết phần này");
        assertThat(LabStarters.file("q.sql", "-- BEGIN SOLUTION\nSELECT 1;\n-- END SOLUTION\n"))
                .isEqualTo("-- TODO: viết phần này\n");
        assertThat(LabStarters.file("index.html", "<body>\n  <!-- BEGIN SOLUTION -->\n  <h1>x</h1>\n  <!-- END SOLUTION -->\n</body>"))
                .isEqualTo("<body>\n  <!-- TODO: viết phần này -->\n</body>");
        assertThat(LabStarters.file("c.rb", "# BEGIN SOLUTION\nx\n# END SOLUTION")).isEqualTo("# TODO: viết phần này");
    }

    @Test
    void aFileWithoutACompleteRegionIsItsOwnStarter() {
        assertThat(LabStarters.file("a.js", "plain\ncode")).isEqualTo("plain\ncode");
        assertThat(LabStarters.file("a.js", "// BEGIN SOLUTION\nnever closed")).isEqualTo("// BEGIN SOLUTION\nnever closed");
        assertThat(LabStarters.file("a.js", null)).isNull();
    }

    @Test
    void pathsMustBeRelativeAndFlat() {
        assertThat(LabPaths.problem("src/App.tsx")).isNull();
        assertThat(LabPaths.problem("../etc/passwd")).isNotNull();
        assertThat(LabPaths.problem("src/../x")).isNotNull();
        assertThat(LabPaths.problem("/abs")).isNotNull();
        assertThat(LabPaths.problem("a//b")).isNotNull();
        assertThat(LabPaths.problem("a\\b")).isNotNull();
        assertThat(LabPaths.problem("")).isNotNull();
        assertThat(LabPaths.problem("x".repeat(401))).isNotNull();
        assertThat(LabPaths.problem("x".repeat(400))).isNull();
        assertThat(LabPaths.conflicts("src", "src/a.js")).isTrue();
        assertThat(LabPaths.conflicts("src/a.js", "src/b.js")).isFalse();
    }

    @Test
    void globsFollowTheCatalogsRoleRules() {
        assertThat(LabPaths.matches("tests/hidden/**", "tests/hidden/a.test.js")).isTrue();
        assertThat(LabPaths.matches("**/*.test.*", "a.test.js")).isTrue();
        assertThat(LabPaths.matches("**/*.test.*", "src/deep/a.test.tsx")).isTrue();
        assertThat(LabPaths.matches("**/test_*.py", "tests/test_x.py")).isTrue();
        assertThat(LabPaths.matches("tests/**", "src/x.js")).isFalse();
        assertThat(LabPaths.matches("**", "anything/at/all")).isTrue();
    }

    @Test
    void aReportedFileNameMatchesItsPathOrJavaClass() {
        assertThat(LabPaths.sameFile("tests/a.test.js", "tests/a.test.js")).isTrue();
        assertThat(LabPaths.sameFile("./tests/a.test.js", "tests/a.test.js")).isTrue();
        assertThat(LabPaths.sameFile("lab.CalculatorTest", "src/test/java/lab/CalculatorTest.java")).isTrue();
        assertThat(LabPaths.sameFile("CalculatorTest", "src/test/java/lab/CalculatorTest.java")).isTrue();
        assertThat(LabPaths.sameFile("OtherCalculatorTest", "src/test/java/lab/CalculatorTest.java")).isFalse();
        assertThat(LabPaths.sameFile("tests/b.test.js", "tests/a.test.js")).isFalse();
    }
}
