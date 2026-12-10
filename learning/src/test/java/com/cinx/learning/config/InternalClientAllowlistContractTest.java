package com.cinx.learning.config;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Every service the authorization contract grants a learning-internal permission must pass the internal chain's
 * client allowlist, or its calls fail with 401 although its token carries the permission.
 */
class InternalClientAllowlistContractTest {
    @Test
    void everyGrantedServiceIsAllowedByTheInternalDecoder() throws Exception {
        JsonNode contract = new ObjectMapper(new YAMLFactory())
                .readTree(Path.of("..", "contracts", "security", "cinx-authorization.yaml").toFile());
        List<String> granted = new ArrayList<>();
        contract.path("serviceGrants").path("cinx-learning-internal").fieldNames().forEachRemaining(granted::add);
        String config = Files.readString(Path.of("src", "main", "java", "com", "cinx", "learning", "config", "SecurityConfig.java"));
        String allowlist = config.substring(config.indexOf("JwtDecoder internalJwtDecoder()"));

        assertThat(granted).contains("cinx-runner-service");
        for (String client : granted) {
            assertThat(allowlist).as("internal allowlist of %s", client).contains("\"" + client + "\"");
        }
    }
}
