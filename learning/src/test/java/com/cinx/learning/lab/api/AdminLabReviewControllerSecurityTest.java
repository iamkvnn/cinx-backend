package com.cinx.learning.lab.api;

import com.cinx.common.paging.PageResult;
import com.cinx.common.security.CinxMfaVerifier;
import com.cinx.learning.lab.api.mapper.LabApiMapperImpl;
import com.cinx.learning.lab.application.ILabReviewService;
import com.cinx.learning.lab.application.query.LabReviewView;
import com.cinx.learning.lab.domain.LabRecipe;
import com.cinx.learning.lab.domain.LabReviewStatus;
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
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(AdminLabReviewController.class)
@Import({LabApiMapperImpl.class, CinxMfaVerifier.class, AdminLabReviewControllerSecurityTest.SecurityTestConfig.class})
class AdminLabReviewControllerSecurityTest {
    private static final String QUEUE = "/api/v1/admin/lab-reviews";
    private static final LocalDateTime AT = LocalDateTime.of(2026, 11, 15, 9, 0);

    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private ILabReviewService reviews;

    private static RequestPostProcessor admin(boolean mfa, String... permissions) {
        var builder = jwt().jwt(j -> {
            j.subject("admin-1");
            if (mfa) {
                j.claim("acr", CinxMfaVerifier.REQUIRED_ACR).claim("amr", List.of("otp")).claim("auth_time", Instant.now().getEpochSecond());
            }
        });
        return builder.authorities(java.util.Arrays.stream(permissions).map(p -> (org.springframework.security.core.GrantedAuthority) new SimpleGrantedAuthority("PERM_" + p))
                .toArray(org.springframework.security.core.GrantedAuthority[]::new));
    }

    private static LabReviewView row(LabReviewStatus status, boolean detail) {
        return new LabReviewView("r1", 2, "c1", "Nginx", "l1", "Proxy", "i1", "Linh", "ubuntu-base", AT, status, null, null, null,
                detail ? new LabReviewView.Detail("Statement", "useradd x", new LabRecipe(List.of("curl"), List.of(), List.of(), "echo"),
                        List.of(new LabReviewView.Step("s1", "Install", "body", "check", "solve")), "r0") : null);
    }

    @Test
    void everyEndpointNeedsAToken() throws Exception {
        mockMvc.perform(get(QUEUE)).andExpect(status().isUnauthorized());
        mockMvc.perform(get(QUEUE + "/r1")).andExpect(status().isUnauthorized());
        mockMvc.perform(post(QUEUE + "/r1/approve")).andExpect(status().isUnauthorized());
        mockMvc.perform(post(QUEUE + "/r1/reject").contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"no\"}")).andExpect(status().isUnauthorized());
        verifyNoInteractions(reviews);
    }

    @Test
    void anInstructorOrALearnerCannotReadOrDecideAReview() throws Exception {
        var instructor = admin(true, "learning.curriculum.update.own", "learning.course.update.any");

        mockMvc.perform(get(QUEUE).with(instructor)).andExpect(status().isForbidden());
        mockMvc.perform(get(QUEUE + "/r1").with(instructor)).andExpect(status().isForbidden());
        mockMvc.perform(post(QUEUE + "/r1/approve").with(instructor)).andExpect(status().isForbidden());
        mockMvc.perform(post(QUEUE + "/r1/reject").with(instructor).contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"no\"}"))
                .andExpect(status().isForbidden());
        verifyNoInteractions(reviews);
    }

    @Test
    void theQueueIsPagedAndDefaultsToPendingReviewWithoutTheScripts() throws Exception {
        when(reviews.list(LabReviewStatus.PENDING_REVIEW, 1, 10)).thenReturn(new PageResult<>(List.of(row(LabReviewStatus.PENDING_REVIEW, false)), 1, 10, 1));

        mockMvc.perform(get(QUEUE).with(admin(false, "learning.course.review.any")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].releaseId").value("r1"))
                .andExpect(jsonPath("$.data[0].courseTitle").value("Nginx"))
                .andExpect(jsonPath("$.data[0].instructorName").value("Linh"))
                .andExpect(jsonPath("$.data[0].reviewStatus").value("PENDING_REVIEW"))
                .andExpect(jsonPath("$.data[0].setupScript").doesNotExist())
                .andExpect(jsonPath("$.data[0].steps").doesNotExist())
                .andExpect(jsonPath("$.meta.totalElements").value(1));
        when(reviews.list(LabReviewStatus.REJECTED, 3, 5)).thenReturn(new PageResult<>(List.of(), 3, 5, 0));
        mockMvc.perform(get(QUEUE + "?status=REJECTED&page=3&size=5").with(admin(false, "learning.course.review.any"))).andExpect(status().isOk());
        verify(reviews).list(LabReviewStatus.REJECTED, 3, 5);
        mockMvc.perform(get(QUEUE + "?status=BOGUS").with(admin(false, "learning.course.review.any"))).andExpect(status().isBadRequest());
    }

    @Test
    void openingOneReleaseShowsTheScriptsRecipeAndTasks() throws Exception {
        when(reviews.get("r1")).thenReturn(row(LabReviewStatus.PENDING_REVIEW, true));

        mockMvc.perform(get(QUEUE + "/r1").with(admin(false, "learning.course.review.any")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.statement").value("Statement"))
                .andExpect(jsonPath("$.data.setupScript").value("useradd x"))
                .andExpect(jsonPath("$.data.recipe.packages[0]").value("curl"))
                .andExpect(jsonPath("$.data.recipe.learnerScript").value("echo"))
                .andExpect(jsonPath("$.data.steps[0].checkScript").value("check"))
                .andExpect(jsonPath("$.data.steps[0].solveScript").value("solve"))
                .andExpect(jsonPath("$.data.previousReleaseId").value("r0"));
    }

    @Test
    void approvingNeedsReviewAndPublishPermissionsAndAFreshMfaAndUsesTheTokenSubject() throws Exception {
        when(reviews.approve("admin-1", "r1")).thenReturn(row(LabReviewStatus.APPROVED, false));

        mockMvc.perform(post(QUEUE + "/r1/approve").with(admin(true, "learning.course.review.any"))).andExpect(status().isForbidden());
        mockMvc.perform(post(QUEUE + "/r1/approve").with(admin(true, "learning.course.publish.any"))).andExpect(status().isForbidden());
        mockMvc.perform(post(QUEUE + "/r1/approve").with(admin(false, "learning.course.review.any", "learning.course.publish.any")))
                .andExpect(status().isForbidden());
        verifyNoInteractions(reviews);

        mockMvc.perform(post(QUEUE + "/r1/approve").with(admin(true, "learning.course.review.any", "learning.course.publish.any")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.reviewStatus").value("APPROVED"));
        verify(reviews).approve("admin-1", "r1");
    }

    @Test
    void rejectingNeedsReviewPermissionAndMfaAndAReasonOfOneToAThousandCharacters() throws Exception {
        when(reviews.reject(eq("admin-1"), eq("r1"), any())).thenReturn(row(LabReviewStatus.REJECTED, false));
        var json = MediaType.APPLICATION_JSON;

        mockMvc.perform(post(QUEUE + "/r1/reject").with(admin(false, "learning.course.review.any")).contentType(json).content("{\"reason\":\"no\"}"))
                .andExpect(status().isForbidden());
        mockMvc.perform(post(QUEUE + "/r1/reject").with(admin(true, "learning.course.review.any")).contentType(json).content("{\"reason\":\"\"}"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(post(QUEUE + "/r1/reject").with(admin(true, "learning.course.review.any")).contentType(json).content("{}"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(post(QUEUE + "/r1/reject").with(admin(true, "learning.course.review.any")).contentType(json)
                .content("{\"reason\":\"" + "x".repeat(1001) + "\"}")).andExpect(status().isBadRequest());
        verifyNoInteractions(reviews);

        mockMvc.perform(post(QUEUE + "/r1/reject").with(admin(true, "learning.course.review.any")).contentType(json).content("{\"reason\":\"Unsafe script\"}"))
                .andExpect(status().isOk());
        verify(reviews).reject("admin-1", "r1", "Unsafe script");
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
