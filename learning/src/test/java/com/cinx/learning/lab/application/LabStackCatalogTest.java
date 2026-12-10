package com.cinx.learning.lab.application;

import com.cinx.learning.lab.domain.LabFileRole;
import com.cinx.learning.lab.domain.LabStack;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class LabStackCatalogTest {
    private final LabStackCatalog catalog = new LabStackCatalog();

    @Test
    void loadsTheEightStacksOfTheContract() {
        assertThat(catalog.all()).extracting(LabStack::id).containsExactly("web-static", "react-vite", "node-api", "python-pytest",
                "python-fastapi", "java-maven", "java-spring-boot", "sql-postgres");
        LabStack spring = catalog.find("java-spring-boot").orElseThrow();
        assertThat(spring.timeLimitSec()).isEqualTo(180);
        assertThat(spring.stackFiles()).contains("pom.xml");
        assertThat(spring.template()).anyMatch(t -> t.role() == LabFileRole.STACK && t.path().equals("pom.xml"));
        assertThat(catalog.find("cobol")).isEmpty();
    }

    @Test
    void everyTemplateHasAnEditableAndATestFileAndItsStackFiles() {
        for (LabStack stack : catalog.all()) {
            assertThat(stack.template()).as(stack.id()).anyMatch(t -> t.role() == LabFileRole.EDITABLE);
            assertThat(stack.template()).as(stack.id()).anyMatch(t -> t.role().isTest());
            assertThat(stack.template().stream().filter(t -> t.role() == LabFileRole.STACK).map(LabStack.TemplateFile::path).toList())
                    .as(stack.id()).containsExactlyInAnyOrderElementsOf(stack.stackFiles());
        }
    }

    @Test
    void limitsAndRolesComeFromTheCatalog() {
        assertThat(catalog.limits().maxFiles()).isEqualTo(100);
        assertThat(catalog.limits().maxFileBytes()).isEqualTo(262144);
        assertThat(catalog.limits().learnerMaxCount()).isEqualTo(20);
        assertThat(catalog.learnerExtensions(catalog.find("node-api").orElseThrow())).contains("js", "ts").doesNotContain("py");
        assertThat(catalog.roleFor("tests/hidden/books.test.js")).isEqualTo(LabFileRole.HIDDEN_TEST);
        assertThat(catalog.roleFor("tests/books.test.js")).isEqualTo(LabFileRole.VISIBLE_TEST);
        assertThat(catalog.roleFor("src/test/java/lab/FooHiddenTest.java")).isEqualTo(LabFileRole.HIDDEN_TEST);
        assertThat(catalog.roleFor("src/app.js")).isEqualTo(LabFileRole.EDITABLE);
    }
}
