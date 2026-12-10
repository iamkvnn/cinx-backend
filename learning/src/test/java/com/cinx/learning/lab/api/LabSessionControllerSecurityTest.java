package com.cinx.learning.lab.api;

import com.cinx.learning.lab.api.mapper.LabApiMapper;
import com.cinx.learning.lab.application.ILabSessionService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.test.web.servlet.MockMvc;

import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(LabSessionController.class)
@Import(LabSessionControllerSecurityTest.SecurityTestConfig.class)
class LabSessionControllerSecurityTest {
    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private ILabSessionService sessions;
    @MockBean
    private LabApiMapper mapper;

    @Test
    void everySessionRouteNeedsAToken() throws Exception {
        mockMvc.perform(post("/api/v1/assessments/labs/l1/sessions")).andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/v1/assessments/lab-sessions/s1")).andExpect(status().isUnauthorized());
        mockMvc.perform(delete("/api/v1/assessments/lab-sessions/s1")).andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/v1/assessments/lab-sessions/s1/ticket")).andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/v1/assessments/lab-sessions/s1/archive-ticket")).andExpect(status().isUnauthorized());
        verifyNoInteractions(sessions);
    }

    @Test
    void theOwnerIsTakenFromTheTokenNeverFromTheRequest() throws Exception {
        var learner = jwt().jwt(j -> j.subject("learner-1"));

        mockMvc.perform(post("/api/v1/assessments/labs/l1/sessions").param("userId", "someone-else").with(learner)).andExpect(status().isCreated());
        mockMvc.perform(get("/api/v1/assessments/lab-sessions/s1").param("userId", "someone-else").with(learner)).andExpect(status().isOk());
        mockMvc.perform(delete("/api/v1/assessments/lab-sessions/s1").with(learner)).andExpect(status().isOk());
        mockMvc.perform(post("/api/v1/assessments/lab-sessions/s1/ticket").with(learner)).andExpect(status().isOk());
        when(sessions.archiveTicket("learner-1", "s1")).thenReturn(new com.cinx.learning.lab.application.query.LabArchiveTicketView("http://x", java.time.Instant.EPOCH));
        mockMvc.perform(post("/api/v1/assessments/lab-sessions/s1/archive-ticket").param("userId", "someone-else").with(learner)).andExpect(status().isOk());

        verify(sessions).start("learner-1", "l1");
        verify(sessions).get("learner-1", "s1");
        verify(sessions).end("learner-1", "s1");
        verify(sessions).ticket("learner-1", "s1");
        verify(sessions).archiveTicket("learner-1", "s1");
    }

    @TestConfiguration
    @EnableMethodSecurity
    static class SecurityTestConfig {
        @Bean
        SecurityFilterChain securityFilterChain(HttpSecurity http, JwtDecoder jwtDecoder) throws Exception {
            http.csrf(AbstractHttpConfigurer::disable)
                    .authorizeHttpRequests(auth -> auth.anyRequest().authenticated())
                    .oauth2ResourceServer(oauth2 -> oauth2.jwt(jwt -> jwt.decoder(jwtDecoder)));
            return http.build();
        }

        @Bean
        JwtDecoder jwtDecoder() {
            return token -> {
                throw new UnsupportedOperationException("JWT decoder is bypassed by jwt() test authentication");
            };
        }
    }
}
