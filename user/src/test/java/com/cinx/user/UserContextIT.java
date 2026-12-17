package com.cinx.user;

import org.junit.jupiter.api.Test;

/** An empty MySQL migrates with Flyway and the JPA mappings validate against it. */
class UserContextIT extends AbstractMySqlContainerTest {
    @Test
    void emptyDatabaseMigratesAndJpaSchemaValidates() {
    }
}
