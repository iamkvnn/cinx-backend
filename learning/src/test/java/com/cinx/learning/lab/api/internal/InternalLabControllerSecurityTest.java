package com.cinx.learning.lab.api.internal;

import com.cinx.common.security.CinxServiceClientAuthorization;
import com.cinx.learning.lab.api.mapper.LabApiMapperImpl;
import com.cinx.learning.lab.application.ILabReleaseService;
import com.cinx.learning.lab.application.query.LabRunnerBundle;
import com.cinx.learning.lab.domain.LabComparator;
import com.cinx.learning.lab.domain.LabMode;
import com.cinx.learning.lab.domain.LabSignature;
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
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.util.List;

import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(InternalLabController.class)
@Import({InternalLabControllerSecurityTest.SecurityTestConfig.class, CinxServiceClientAuthorization.class, LabApiMapperImpl.class})
class InternalLabControllerSecurityTest {
    private static final String BUNDLE = "/internal/labs/releases/r1/bundle";

    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private ILabReleaseService releases;

    private static RequestPostProcessor service(String clientId, String permission) {
        return jwt().jwt(j -> j.subject(clientId).claim("client_id", clientId))
                .authorities(new SimpleGrantedAuthority("PERM_" + permission));
    }

    @Test
    void theBundleNeedsAToken() throws Exception {
        mockMvc.perform(get(BUNDLE)).andExpect(status().isUnauthorized());
        verifyNoInteractions(releases);
    }

    @Test
    void onlyTheRunnerWithItsPermissionReadsHiddenTests() throws Exception {
        mockMvc.perform(get(BUNDLE).with(service("cinx-assistant-service", "learning.internal.lab.read"))).andExpect(status().isForbidden());
        mockMvc.perform(get(BUNDLE).with(service("cinx-runner-service", "learning.internal.course.read"))).andExpect(status().isForbidden());
        mockMvc.perform(get(BUNDLE).with(jwt().jwt(j -> j.subject("learner-1")))).andExpect(status().isForbidden());
        verifyNoInteractions(releases);
    }

    @Test
    void theRunnerGetsTheTestsAndNothingAboutTheLesson() throws Exception {
        doReturn(new LabRunnerBundle("r1", "l1", "hash-1", LabMode.FUNCTION,
                new LabSignature("twice", List.of(new LabSignature.Param("n", "int")), "int"), LabComparator.VALUE, 1e-6, 2000, 256, null,
                List.of(new LabRunnerBundle.Language("python-3.12", "class Solution:", null)),
                List.of(new LabRunnerBundle.TestCase("h1", "1000", "2000", false, 3), new LabRunnerBundle.TestCase("t2", "3", null, true, 1))))
                .when(releases).runnerBundle("r1");

        mockMvc.perform(get(BUNDLE).with(service("cinx-runner-service", "learning.internal.lab.read")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.contentHash").value("hash-1"))
                .andExpect(jsonPath("$.data.signature.params[0].type").value("int"))
                .andExpect(jsonPath("$.data.cases[0].expected").value("2000"))
                .andExpect(jsonPath("$.data.cases[0].visible").value(false))
                .andExpect(jsonPath("$.data.cases[1].expected").doesNotExist())
                .andExpect(jsonPath("$.data.statement").doesNotExist())
                .andExpect(jsonPath("$.data.hints").doesNotExist());
    }

    @Test
    void anEnvironmentBundleCarriesTheProfileTheRecipeAndItsHashToTheRunner() throws Exception {
        var recipe = new com.cinx.learning.lab.domain.LabRecipe(List.of("curl"), List.of(new com.cinx.learning.lab.domain.LabRecipe.Service("nginx", true)),
                List.of(new com.cinx.learning.lab.domain.LabRecipe.File("a.txt", "hi", true)), "echo");
        doReturn(new LabRunnerBundle("r1", "l1", "hash-1", null, null, null, 1e-6, 30000, 1024, null, List.of(), List.of(),
                com.cinx.learning.lab.domain.LabKind.ENVIRONMENT, null, List.of(), List.of(), null,
                new LabRunnerBundle.Environment("ubuntu-base", com.cinx.learning.lab.domain.LabMachineProfile.STANDARD, recipe, "abc123", "", "/home/learner/lab", 80, List.of(80, 3000)),
                List.of(new LabRunnerBundle.Step("s1", "check", "solve")))).when(releases).runnerBundle("r1");

        mockMvc.perform(get(BUNDLE).with(service("cinx-runner-service", "learning.internal.lab.read")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.environment.profile").value("STANDARD"))
                .andExpect(jsonPath("$.data.environment.recipeHash").value("abc123"))
                .andExpect(jsonPath("$.data.environment.previewPort").value(80))
                .andExpect(jsonPath("$.data.environment.previewPorts[1]").value(3000))
                .andExpect(jsonPath("$.data.environment.setupScript").value(""))
                .andExpect(jsonPath("$.data.environment.recipe.packages[0]").value("curl"))
                .andExpect(jsonPath("$.data.environment.recipe.services[0].id").value("nginx"))
                .andExpect(jsonPath("$.data.environment.recipe.services[0].learnerEditable").value(true))
                .andExpect(jsonPath("$.data.environment.recipe.files[0].executable").value(true))
                .andExpect(jsonPath("$.data.environment.recipe.learnerScript").value("echo"))
                .andExpect(jsonPath("$.data.steps[0].solveScript").value("solve"));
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
