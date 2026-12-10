package com.cinx.learning.lab.api;

import com.cinx.learning.lab.api.mapper.LabApiMapper;
import com.cinx.learning.lab.application.ILabAuthoringService;
import com.cinx.learning.lab.application.ILabReleaseService;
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
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.test.web.servlet.MockMvc;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(LabLessonController.class)
@Import({LabLessonControllerSecurityTest.SecurityTestConfig.class, com.cinx.learning.lab.api.kind.LabKindTestBeans.class})
class LabLessonControllerSecurityTest {
    private static final String LAB = "/api/v1/courses/c1/lessons/l1/lab";

    @MockBean
    private com.cinx.learning.lab.application.ILabAttemptService kindApiILabAttemptService;
    @MockBean
    private com.cinx.learning.lab.application.ILabProjectAttemptService kindApiILabProjectAttemptService;
    @MockBean
    private com.cinx.learning.lab.application.ILabEnvironmentAttemptService kindApiILabEnvironmentAttemptService;
    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private ILabAuthoringService authoring;
    @MockBean
    private com.cinx.learning.lab.application.ILabProjectAuthoringService projects;
    @MockBean
    private com.cinx.learning.lab.application.ILabEnvironmentAuthoringService environments;
    @MockBean
    private com.cinx.learning.lab.application.ILabSessionService sessions;
    @MockBean
    private ILabReleaseService releases;
    @MockBean
    private LabApiMapper mapper;

    @Test
    void theDraftNeedsAToken() throws Exception {
        mockMvc.perform(get(LAB)).andExpect(status().isUnauthorized());
        verifyNoInteractions(authoring);
    }

    @Test
    void aLearnerCannotReadOrSaveTheDraftWithItsHiddenTests() throws Exception {
        var learner = jwt().jwt(j -> j.subject("learner-1")).authorities(new SimpleGrantedAuthority("PERM_learning.progress.read.self"));

        mockMvc.perform(get(LAB).with(learner)).andExpect(status().isForbidden());
        mockMvc.perform(put(LAB).with(learner).contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isForbidden());
        mockMvc.perform(post(LAB + "/releases").with(learner).contentType(MediaType.APPLICATION_JSON).content("{\"contentHash\":\"h\"}"))
                .andExpect(status().isForbidden());
        verifyNoInteractions(authoring, releases);
    }

    @Test
    void theEditorIsTakenFromTheTokenAndTheServiceChecksTheCourse() throws Exception {
        mockMvc.perform(put(LAB)
                        .with(jwt().jwt(j -> j.subject("instructor-1")).authorities(new SimpleGrantedAuthority("PERM_learning.curriculum.update.own")))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"mode\":\"FUNCTION\"}"))
                .andExpect(status().isOk());
        verify(authoring).save(eq("instructor-1"), eq("c1"), eq("l1"), any(), eq(true));
    }

    @Test
    void aProjectSaveGoesToTheProjectServiceWithItsIfMatchHash() throws Exception {
        var editor = jwt().jwt(j -> j.subject("instructor-1")).authorities(new SimpleGrantedAuthority("PERM_learning.curriculum.update.own"));
        String project = "{\"kind\":\"PROJECT\",\"stackId\":\"node-api\",\"files\":[]}";

        mockMvc.perform(put(LAB).with(editor).header("If-Match", "\"abc123\"").contentType(MediaType.APPLICATION_JSON).content(project))
                .andExpect(status().isOk());
        mockMvc.perform(put(LAB).with(editor).contentType(MediaType.APPLICATION_JSON).content(project)).andExpect(status().isOk());

        verify(projects).save(eq("instructor-1"), eq("c1"), eq("l1"), any(), eq(true), eq("abc123"));
        verify(projects).save(eq("instructor-1"), eq("c1"), eq("l1"), any(), eq(true), eq(null));
        verifyNoInteractions(authoring);
    }

    @Test
    void anEnvironmentSaveCheckAndTestMachineNeedAnEditor() throws Exception {
        var learner = jwt().jwt(j -> j.subject("learner-1")).authorities(new SimpleGrantedAuthority("PERM_learning.progress.read.self"));
        String body = "{\"contentHash\":\"h\"}";

        mockMvc.perform(post(LAB + "/checks").contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isUnauthorized());
        mockMvc.perform(post(LAB + "/checks").with(learner).contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isForbidden());
        mockMvc.perform(post(LAB + "/sessions").with(learner)).andExpect(status().isForbidden());
        verifyNoInteractions(environments, sessions);
    }

    @Test
    void anEnvironmentDraftGoesToTheEnvironmentServiceWithItsIfMatchHashAndNeverChecksOnSave() throws Exception {
        var editor = jwt().jwt(j -> j.subject("instructor-1")).authorities(new SimpleGrantedAuthority("PERM_learning.curriculum.update.own"));
        String draft = "{\"kind\":\"ENVIRONMENT\",\"imageId\":\"ubuntu-base\",\"steps\":[]}";

        mockMvc.perform(put(LAB).with(editor).header("If-Match", "\"abc\"").contentType(MediaType.APPLICATION_JSON).content(draft))
                .andExpect(status().isOk());
        mockMvc.perform(post(LAB + "/checks").with(editor).contentType(MediaType.APPLICATION_JSON).content("{\"contentHash\":\"abc\"}"))
                .andExpect(status().isAccepted());
        mockMvc.perform(post(LAB + "/sessions").with(editor)).andExpect(status().isCreated());

        verify(environments).save(eq("instructor-1"), eq("c1"), eq("l1"), any(), eq("abc"));
        verify(environments).startCheck("instructor-1", "c1", "l1", "abc");
        verify(sessions).startTestMachine("instructor-1", "c1", "l1");
        verifyNoInteractions(authoring, projects);
    }

    @Test
    void theStackCatalogIsPublicToSignedInUsersOnly() throws Exception {
        mockMvc.perform(get("/api/v1/courses/lab-stacks")).andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/v1/courses/lab-stacks").with(jwt().jwt(j -> j.subject("u")))).andExpect(status().isOk());
        verify(projects).stacks();
    }

    @Test
    void theEnvironmentCatalogWithItsRecipeAllowListsIsForSignedInUsersOnly() throws Exception {
        mockMvc.perform(get("/api/v1/courses/lab-environments")).andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/v1/courses/lab-environments").with(jwt().jwt(j -> j.subject("u")))).andExpect(status().isOk());
        verify(environments).catalog();
    }

    @Test
    void anEnvironmentSaveWithAProfileAndARecipeReachesTheServiceAsACommand() throws Exception {
        var editor = jwt().jwt(j -> j.subject("instructor-1")).authorities(new SimpleGrantedAuthority("PERM_learning.curriculum.update.own"));
        String draft = "{\"kind\":\"ENVIRONMENT\",\"imageId\":\"ubuntu-base\",\"profile\":\"STANDARD\",\"steps\":[],"
                + "\"recipe\":{\"packages\":[\"curl\"],\"services\":[{\"id\":\"nginx\"}],\"files\":[],\"learnerScript\":\"echo\"}}";

        mockMvc.perform(put(LAB).with(editor).contentType(MediaType.APPLICATION_JSON).content(draft)).andExpect(status().isOk());

        verify(environments).save(eq("instructor-1"), eq("c1"), eq("l1"), any(), eq(null));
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
