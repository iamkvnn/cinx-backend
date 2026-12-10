package com.cinx.learning.lab.application;

import com.cinx.learning.lab.domain.LabRuntime;
import com.cinx.learning.lab.domain.LabSignature;
import com.cinx.learning.lab.domain.LabStarters;
import com.cinx.learning.lab.domain.LabValues;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** Reads the real contract file, so a change there that breaks the stubs fails here. */
class LabRuntimeCatalogTest {
    private final LabRuntimeCatalog catalog = new LabRuntimeCatalog();
    private final LabSignature topBooks = new LabSignature("topBooks",
            List.of(new LabSignature.Param("codes", "string[]"), new LabSignature.Param("k", "int")), "string[]");

    private LabRuntime runtime(String id) {
        return catalog.find(id).orElseThrow();
    }

    @Test
    void listsTheSixRuntimesAndOnlySqlIsProgramOnly() {
        assertThat(catalog.all()).extracting(LabRuntime::id)
                .containsExactly("python-3.12", "node-22-js", "node-22-ts", "java-21", "cpp-gcc14", "postgres-16");
        assertThat(catalog.all()).filteredOn(r -> !r.supportsFunctionMode()).extracting(LabRuntime::id).containsExactly("postgres-16");
        assertThat(runtime("java-21").timeFactor()).isEqualTo(2.0);
        assertThat(runtime("java-21").programFileName()).isEqualTo("Main.java");
        assertThat(catalog.find("ruby-3")).isEmpty();
    }

    @Test
    void theContractAndTheLiteralCheckerKnowTheSameValueTypes() {
        assertThat(catalog.valueTypes()).containsExactlyInAnyOrderElementsOf(LabValues.TYPES);
    }

    @Test
    void fillsEachStubFromTheSignature() {
        assertThat(LabStarters.function(topBooks, runtime("python-3.12")))
                .isEqualTo("class Solution:\n    def topBooks(self, codes: List[str], k: int) -> List[str]:\n");
        assertThat(LabStarters.function(topBooks, runtime("java-21")))
                .contains("public String[] topBooks(String[] codes, int k) {");
        assertThat(LabStarters.function(topBooks, runtime("cpp-gcc14")))
                .contains("vector<string> topBooks(vector<string>& codes, int k) {");
        assertThat(LabStarters.function(topBooks, runtime("node-22-ts")))
                .startsWith("function topBooks(codes: string[], k: number): string[] {");
        assertThat(LabStarters.function(topBooks, runtime("node-22-js")))
                .contains(" * @param {string[]} codes\n * @param {number} k\n * @return {string[]}")
                .contains("var topBooks = function(codes, k) {");
    }

    @Test
    void spellsNestedArraysAndStructures() {
        LabSignature merge = new LabSignature("merge", List.of(new LabSignature.Param("slots", "int[][]")), "int[][]");
        LabSignature depth = new LabSignature("maxDepth", List.of(new LabSignature.Param("root", "TreeNode")), "int");

        assertThat(LabStarters.function(merge, runtime("python-3.12"))).contains("slots: List[List[int]]) -> List[List[int]]:");
        assertThat(LabStarters.function(merge, runtime("cpp-gcc14"))).contains("vector<vector<int>> merge(vector<vector<int>>& slots)");
        assertThat(LabStarters.function(depth, runtime("python-3.12"))).contains("root: Optional[TreeNode]) -> int:");
        assertThat(LabStarters.function(depth, runtime("cpp-gcc14"))).contains("int maxDepth(TreeNode* root)");
    }

    @Test
    void cutsTheMarkedRegionOutOfAProgramSolution() {
        String python = "n = int(input())\n# BEGIN SOLUTION\nprint(n * 2)\n# END SOLUTION\n";
        String java = "class Main {\n    public static void main(String[] a) {\n        // BEGIN SOLUTION\n        System.out.println(2);\n        // END SOLUTION\n    }\n}";

        assertThat(LabStarters.program(python, runtime("python-3.12"))).isEqualTo("n = int(input())\npass  # TODO: viết phần này\n");
        assertThat(LabStarters.program(java, runtime("java-21")))
                .isEqualTo("class Main {\n    public static void main(String[] a) {\n        // TODO: viết phần này\n    }\n}");
        assertThat(LabStarters.program("SELECT 1;", runtime("postgres-16"))).isEqualTo("SELECT 1;");
        assertThat(LabStarters.program("# BEGIN SOLUTION\nx = 1", runtime("python-3.12"))).isEqualTo("# BEGIN SOLUTION\nx = 1");
    }
}
