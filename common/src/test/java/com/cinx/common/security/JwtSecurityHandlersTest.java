package com.cinx.common.security;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.BadCredentialsException;

import static org.assertj.core.api.Assertions.assertThat;

class JwtSecurityHandlersTest {
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/me");
    private final MockHttpServletResponse response = new MockHttpServletResponse();

    @Test
    void entryPointAnswers401WithTheLoginMessage() throws Exception {
        new JwtAuthenticationEntryPoint().commence(request, response, new BadCredentialsException("x"));

        JsonNode json = objectMapper.readTree(response.getContentAsString());
        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(json.get("code").asText()).isEqualTo("UNAUTHORIZED");
        assertThat(json.get("detail").asText()).isEqualTo("Please login and try again");
    }

    @Test
    void deniedHandlerAnswers403WithAccessDenied() throws Exception {
        new JwtAccessDeniedHandler().handle(request, response, new AccessDeniedException("x"));

        JsonNode json = objectMapper.readTree(response.getContentAsString());
        assertThat(response.getStatus()).isEqualTo(403);
        assertThat(json.get("code").asText()).isEqualTo("FORBIDDEN");
        assertThat(json.get("detail").asText()).isEqualTo("Access denied");
    }

    @Test
    void deniedHandlerNamesTheStepUpRequirement() throws Exception {
        new JwtAccessDeniedHandler().handle(request, response, new MfaStepUpRequiredException());

        JsonNode json = objectMapper.readTree(response.getContentAsString());
        assertThat(response.getStatus()).isEqualTo(403);
        assertThat(json.get("code").asText()).isEqualTo("MFA_STEP_UP_REQUIRED");
        assertThat(json.get("detail").asText()).isEqualTo("MFA step-up required");
    }
}
