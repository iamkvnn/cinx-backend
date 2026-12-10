package com.cinx.learning.lab.api;

import com.cinx.learning.lab.api.mapper.LabApiMapper;
import com.cinx.learning.lab.application.ILabAttemptService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.test.web.servlet.MockMvc;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(LabController.class)
@Import({LabControllerSecurityTest.SecurityTestConfig.class, com.cinx.learning.lab.api.kind.LabKindTestBeans.class})
class LabControllerSecurityTest {
    @MockBean
    private com.cinx.learning.lab.application.ILabAuthoringService kindApiILabAuthoringService;
    @MockBean
    private com.cinx.learning.lab.application.ILabReleaseService kindApiILabReleaseService;
    @MockBean
    private com.cinx.learning.lab.application.ILabProjectAuthoringService kindApiILabProjectAuthoringService;
    @MockBean
    private com.cinx.learning.lab.application.ILabEnvironmentAuthoringService kindApiILabEnvironmentAuthoringService;
    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private ILabAttemptService labs;
    @MockBean
    private com.cinx.learning.lab.application.ILabProjectAttemptService projects;
    @MockBean
    private com.cinx.learning.lab.application.ILabEnvironmentAttemptService environments;
    @MockBean
    private com.cinx.learning.lab.application.ILabTutorContextService tutor;
    @MockBean
    private LabApiMapper mapper;

    @Test
    void theTutorContextNeedsATokenAndReadsAsTheLearnerInIt() throws Exception {
        mockMvc.perform(get("/api/v1/assessments/labs/l1/tutor-context")).andExpect(status().isUnauthorized());
        verifyNoInteractions(tutor);

        mockMvc.perform(get("/api/v1/assessments/labs/l1/tutor-context").param("userId", "someone-else").with(jwt().jwt(j -> j.subject("learner-1"))))
                .andExpect(status().isOk());
        verify(tutor).context("learner-1", "l1");
    }

    @Test
    void everyLabRouteNeedsAToken() throws Exception {
        mockMvc.perform(get("/api/v1/assessments/labs/l1")).andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/v1/assessments/lab-attempts/a1")).andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/v1/assessments/labs/l1/submissions").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(labs);
    }

    @Test
    void theLearnerIsTakenFromTheTokenNeverFromTheRequest() throws Exception {
        mockMvc.perform(get("/api/v1/assessments/lab-attempts/a1").param("userId", "someone-else").with(jwt().jwt(j -> j.subject("learner-1"))))
                .andExpect(status().isOk());
        verify(labs).attempt("learner-1", "a1");
    }

    @Test
    void aSubmissionCarriesItsIdempotencyKey() throws Exception {
        mockMvc.perform(post("/api/v1/assessments/labs/l1/submissions").with(jwt().jwt(j -> j.subject("learner-1")))
                        .header("Idempotency-Key", "key-1").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"runtimeId\":\"python-3.12\",\"source\":\"x\"}"))
                .andExpect(status().isAccepted());
        verify(labs).submit(eq("learner-1"), eq("l1"), any(), eq("key-1"));
    }

    @Test
    void aProjectLabIsServedByTheProjectServiceAndTheFilesComeFromTheBody() throws Exception {
        when(labs.kindOfLesson("learner-1", "l1")).thenReturn(com.cinx.learning.lab.domain.LabKind.PROJECT);
        var learner = jwt().jwt(j -> j.subject("learner-1"));

        mockMvc.perform(get("/api/v1/assessments/labs/l1").with(learner)).andExpect(status().isOk());
        mockMvc.perform(post("/api/v1/assessments/labs/l1/runs").with(learner).contentType(MediaType.APPLICATION_JSON)
                .content("{\"files\":{\"src/a.js\":\"x\"}}")).andExpect(status().isAccepted());
        mockMvc.perform(post("/api/v1/assessments/labs/l1/submissions").with(learner).header("Idempotency-Key", "k")
                .contentType(MediaType.APPLICATION_JSON).content("{\"files\":{}}")).andExpect(status().isAccepted());

        verify(projects).view("learner-1", "l1");
        verify(projects).run("learner-1", "l1", java.util.Map.of("src/a.js", "x"));
        verify(projects).submit("learner-1", "l1", java.util.Map.of(), "k");
        verify(labs, org.mockito.Mockito.never()).view(any(), any());
    }

    @Test
    void anEnvironmentLabIsServedByTheEnvironmentServiceAndTheSessionComesFromTheBody() throws Exception {
        when(labs.kindOfLesson("learner-1", "l1")).thenReturn(com.cinx.learning.lab.domain.LabKind.ENVIRONMENT);
        var learner = jwt().jwt(j -> j.subject("learner-1"));

        mockMvc.perform(get("/api/v1/assessments/labs/l1").with(learner)).andExpect(status().isOk());
        mockMvc.perform(post("/api/v1/assessments/labs/l1/submissions").with(learner).header("Idempotency-Key", "k")
                .contentType(MediaType.APPLICATION_JSON).content("{\"sessionId\":\"s1\"}")).andExpect(status().isAccepted());
        mockMvc.perform(post("/api/v1/assessments/labs/l1/runs").with(learner).contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest());

        verify(environments).view("learner-1", "l1");
        verify(environments).submit("learner-1", "l1", "s1", "k");
        verify(labs, org.mockito.Mockito.never()).view(any(), any());
        verifyNoInteractions(projects);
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
