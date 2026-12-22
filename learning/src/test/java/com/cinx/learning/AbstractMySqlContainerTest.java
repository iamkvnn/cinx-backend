package com.cinx.learning;

import java.util.Map;

import com.cinx.learning.catalog.application.InstructorDirectory;
import com.cinx.learning.catalog.application.ObjectStorage;
import com.cinx.learning.notificationprojection.application.LearningNotifications;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Base of every integration test in this module: one MySQL container for the whole JVM and one cached Spring
 * context, so the module pays for the container and Flyway once, not once per class. The ports that leave the service are
 * mocked here: a mock declared in a subclass would give that class a context of its own.
 */
@SpringBootTest
@ActiveProfiles("test")
@Testcontainers(disabledWithoutDocker = true)
public abstract class AbstractMySqlContainerTest {
    static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.0")
            .withCommand("--innodb-flush-log-at-trx-commit=0", "--skip-log-bin", "--innodb-doublewrite=0")
            .withTmpFs(Map.of("/var/lib/mysql", "rw"));

    static {
        if (org.testcontainers.DockerClientFactory.instance().isDockerAvailable()) {
            MYSQL.start();
        }
    }

    @MockitoBean
    protected InstructorDirectory instructors;

    @MockitoBean
    protected ObjectStorage storage;

    @MockitoBean
    protected LearningNotifications notifications;

    @DynamicPropertySource
    static void mysqlProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", MYSQL::getJdbcUrl);
        registry.add("spring.datasource.username", MYSQL::getUsername);
        registry.add("spring.datasource.password", MYSQL::getPassword);
        registry.add("spring.datasource.driver-class-name", MYSQL::getDriverClassName);
    }
}
