package com.cinx.learning;

import org.junit.jupiter.api.Test;

/** An empty MySQL migrates with Flyway and the JPA mappings validate against it. */
class LearningContextIT extends AbstractMySqlContainerTest {
    @Test
    void emptyDatabaseMigratesAndJpaSchemaValidates() {
    }
}
