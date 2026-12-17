package com.cinx.reporting;

import org.junit.jupiter.api.Test;

/** An empty MySQL migrates with Flyway and the JPA mappings validate against it. */
class ReportingContextIT extends AbstractMySqlContainerTest {
    @Test
    void emptyDatabaseMigratesAndJpaSchemaValidates() {
    }
}
