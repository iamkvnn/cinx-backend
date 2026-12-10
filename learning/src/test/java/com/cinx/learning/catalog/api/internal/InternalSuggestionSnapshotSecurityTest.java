package com.cinx.learning.catalog.api.internal;

import com.cinx.common.security.CinxServiceClientAuthorization;
import com.cinx.learning.assessment.api.internal.InternalGradingController;
import com.cinx.learning.assessment.application.IAssignmentGradingService;
import com.cinx.learning.assessment.application.query.GradingSnapshot;
import com.cinx.learning.catalog.api.mapper.CatalogApiMapper;
import com.cinx.learning.catalog.application.ICourseChangeService;
import com.cinx.learning.catalog.application.ICourseService;
import com.cinx.learning.catalog.application.ICurriculumService;
import com.cinx.learning.community.api.internal.InternalQuestionController;
import com.cinx.learning.community.application.IQuestionSnapshotService;
import com.cinx.learning.community.application.query.QuestionSnapshot;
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

/** The three snapshots the assistant's background suggestions read: its service identity, one permission each. */
@WebMvcTest(controllers = {InternalCourseReviewController.class, InternalQuestionController.class, InternalGradingController.class})
@Import({InternalSuggestionSnapshotSecurityTest.SecurityTestConfig.class, CinxServiceClientAuthorization.class})
class InternalSuggestionSnapshotSecurityTest {
    private static final String REVIEW = "/internal/courses/c1/review-snapshot";
    private static final String QUESTION = "/internal/qna/questions/q1";
    private static final String GRADING = "/internal/assessments/submissions/s1/grading-snapshot";

    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private ICourseService courseService;
    @MockBean
    private ICurriculumService curriculumService;
    @MockBean
    private ICourseChangeService courseChangeService;
    @MockBean
    private CatalogApiMapper catalogApiMapper;
    @MockBean
    private IQuestionSnapshotService questionSnapshotService;
    @MockBean
    private IAssignmentGradingService gradingService;

    private static RequestPostProcessor service(String clientId, String permission) {
        return jwt().jwt(j -> j.subject(clientId).claim("client_id", clientId))
                .authorities(new SimpleGrantedAuthority("PERM_" + permission));
    }

    @Test
    void everySnapshotNeedsAToken() throws Exception {
        for (String path : List.of(REVIEW, QUESTION, GRADING)) {
            mockMvc.perform(get(path)).andExpect(status().isUnauthorized());
        }
        verifyNoInteractions(courseService, questionSnapshotService, gradingService);
    }

    @Test
    void anotherServiceWithThePermissionIsRefused() throws Exception {
        mockMvc.perform(get(QUESTION).with(service("cinx-notification-service", "learning.internal.qna.read")))
                .andExpect(status().isForbidden());
        verifyNoInteractions(questionSnapshotService);
    }

    @Test
    void theAssistantNeedsEachSnapshotsOwnPermission() throws Exception {
        // the Q&A permission opens neither the grading nor the course review snapshot
        mockMvc.perform(get(GRADING).with(service("cinx-assistant-service", "learning.internal.qna.read")))
                .andExpect(status().isForbidden());
        mockMvc.perform(get(REVIEW).with(service("cinx-assistant-service", "learning.internal.qna.read")))
                .andExpect(status().isForbidden());
        verifyNoInteractions(gradingService, courseService);
    }

    @Test
    void theAssistantReadsAQuestionWithoutItsAsker() throws Exception {
        doReturn(new QuestionSnapshot("q1", "c1", "l1", "Khoá ghép?", "Em thấy có bạn dùng khoá ghép.", 0, false, "owner-1"))
                .when(questionSnapshotService).snapshot("q1");

        mockMvc.perform(get(QUESTION).with(service("cinx-assistant-service", "learning.internal.qna.read")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.ownerId").value("owner-1"))
                .andExpect(jsonPath("$.data.instructorAnswered").value(false))
                .andExpect(jsonPath("$.data.userId").doesNotExist())
                .andExpect(jsonPath("$.data.askedByUserId").doesNotExist());
    }

    @Test
    void theAssistantReadsASubmissionWithoutItsLearner() throws Exception {
        doReturn(new GradingSnapshot("s1", "asg-1", "c1", "owner-1", "Thiết kế lược đồ", null,
                List.of(new GradingSnapshot.Criterion("cr1", "3NF", null, 4.0)), "CREATE TABLE ...", List.of(), false))
                .when(gradingService).gradingSnapshot("s1");

        mockMvc.perform(get(GRADING).with(service("cinx-assistant-service", "learning.internal.grading.read")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.criteria[0].maxPoints").value(4.0))
                .andExpect(jsonPath("$.data.userId").doesNotExist())
                .andExpect(jsonPath("$.data.learnerName").doesNotExist());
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
