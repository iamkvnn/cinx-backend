package com.cinx.notification;

import org.junit.jupiter.api.Test;

/** An empty MySQL migrates with Flyway and the JPA mappings validate against it. */
class NotificationContextIT extends AbstractMySqlContainerTest {
    @Test
    void emptyDatabaseMigratesAndJpaSchemaValidates() {
    }
}
