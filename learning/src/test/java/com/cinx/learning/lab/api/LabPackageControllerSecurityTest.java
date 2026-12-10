package com.cinx.learning.lab.api;

import com.cinx.learning.lab.api.mapper.LabApiMapper;
import com.cinx.learning.lab.api.mapper.LabPackageCodec;
import com.cinx.learning.lab.application.ILabAuthoringService;
import com.cinx.learning.lab.application.ILabEnvironmentAuthoringService;
import com.cinx.learning.lab.application.ILabProjectAuthoringService;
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

import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(LabPackageController.class)
@Import({LabPackageControllerSecurityTest.SecurityTestConfig.class, com.cinx.learning.lab.api.kind.LabKindTestBeans.class})
class LabPackageControllerSecurityTest {
    private static final String LAB = "/api/v1/courses/c1/lessons/l1/lab";

    @MockBean
    private com.cinx.learning.lab.application.ILabAttemptService kindApiILabAttemptService;
    @MockBean
    private com.cinx.learning.lab.application.ILabReleaseService kindApiILabReleaseService;
    @MockBean
    private com.cinx.learning.lab.application.ILabProjectAttemptService kindApiILabProjectAttemptService;
    @MockBean
    private com.cinx.learning.lab.application.ILabEnvironmentAttemptService kindApiILabEnvironmentAttemptService;
    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private ILabAuthoringService authoring;
    @MockBean
    private ILabProjectAuthoringService projects;
    @MockBean
    private ILabEnvironmentAuthoringService environments;
    @MockBean
    private LabApiMapper mapper;
    @MockBean
    private LabPackageCodec codec;
    @MockBean
    private LabTemplates templates;

    @Test
    void exportImportAndTemplatesNeedAToken() throws Exception {
        mockMvc.perform(get(LAB + "/export")).andExpect(status().isUnauthorized());
        mockMvc.perform(post(LAB + "/import").contentType("application/yaml").content("format: x")).andExpect(status().isUnauthorized());
        mockMvc.perform(post(LAB + "/from-template/env-nginx-proxy")).andExpect(status().isUnauthorized());
        verifyNoInteractions(authoring, projects, environments, codec);
    }

    @Test
    void aLearnerCannotExportOrReplaceALabsDraft() throws Exception {
        var learner = jwt().jwt(j -> j.subject("learner-1")).authorities(new SimpleGrantedAuthority("PERM_learning.progress.read.self"));

        mockMvc.perform(get(LAB + "/export").with(learner)).andExpect(status().isForbidden());
        mockMvc.perform(post(LAB + "/import").with(learner).contentType(MediaType.TEXT_PLAIN).content("format: x")).andExpect(status().isForbidden());
        mockMvc.perform(post(LAB + "/from-template/env-nginx-proxy").with(learner)).andExpect(status().isForbidden());
        verifyNoInteractions(authoring, projects, environments, codec);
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
