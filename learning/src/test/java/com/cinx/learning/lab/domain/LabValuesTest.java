package com.cinx.learning.lab.domain;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class LabValuesTest {
    @Test
    void acceptsTheLiteralsOfEveryType() {
        assertThat(LabValues.check("9", "int")).isNull();
        assertThat(LabValues.check("3000000000", "long")).isNull();
        assertThat(LabValues.check("2.5", "double")).isNull();
        assertThat(LabValues.check("true", "bool")).isNull();
        assertThat(LabValues.check("\"abc\"", "string")).isNull();
        assertThat(LabValues.check("\"ệ\"", "char")).isNull();
        assertThat(LabValues.check("[\"B2\",\"B1\"]", "string[]")).isNull();
        assertThat(LabValues.check("[[480,540],[600,660]]", "int[][]")).isNull();
        assertThat(LabValues.check("[1,2,3]", "ListNode")).isNull();
        assertThat(LabValues.check("[3,9,20,null,null,15,7]", "TreeNode")).isNull();
        assertThat(LabValues.check("[]", "TreeNode")).isNull();
    }

    @Test
    void rejectsWhatDoesNotFit() {
        assertThat(LabValues.check("3000000000", "int")).isEqualTo("needs an int");
        assertThat(LabValues.check("1.5", "int")).isEqualTo("needs an int");
        assertThat(LabValues.check("abc", "string")).isEqualTo("not a JSON literal");
        assertThat(LabValues.check("\"ab\"", "char")).isEqualTo("needs one character in double quotes");
        assertThat(LabValues.check("[1,2] 3", "int[]")).isEqualTo("not a JSON literal");
        assertThat(LabValues.check("[1,[2]]", "int[][]")).isEqualTo("needs a 2-D array int[][]");
        assertThat(LabValues.check("[null,1]", "TreeNode")).startsWith("needs a level-order tree");
        assertThat(LabValues.check(" ", "int")).isEqualTo("missing value");
    }

    @Test
    void checksAnInputLineByLineNamingTheParameter() {
        List<LabSignature.Param> params = List.of(new LabSignature.Param("codes", "string[]"), new LabSignature.Param("k", "int"));

        assertThat(LabValues.checkInput("[\"B2\",\"B1\"]\n2\n\n", params)).isEmpty();
        assertThat(LabValues.checkInput("[\"B2\"]\r\n\"2\"", params)).containsExactly("line 2 (k): needs an int");
        assertThat(LabValues.checkInput("[\"B2\"]", params)).containsExactly("expected 2 line(s), one per parameter, got 1");
    }
}
