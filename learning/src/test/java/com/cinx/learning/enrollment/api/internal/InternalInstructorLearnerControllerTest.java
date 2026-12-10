package com.cinx.learning.enrollment.api.internal;

import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.cinx.common.security.CinxServiceClientAuthorization;
import com.cinx.learning.enrollment.application.IInstructorLearnerAccessService;
import com.cinx.learning.enrollment.application.query.InstructorCourseView;
import java.util.List;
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

/** The learner list the campus fans event notifications out to: only the campus service, with the enrollment permission. */
@WebMvcTest(controllers = InternalInstructorLearnerController.class)
@Import({InternalInstructorLearnerControllerTest.SecurityTestConfig.class, CinxServiceClientAuthorization.class})
class InternalInstructorLearnerControllerTest {
    private static final String LEARNERS = "/internal/instructors/ins-1/learners";
    private static final String COURSES = "/internal/instructors/ins-1/courses?userId=u-1";
    private static final String COURSE_LEARNERS = "/internal/courses/c-1/learners";

    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private IInstructorLearnerAccessService service;

    private static RequestPostProcessor service(String clientId, String permission) {
        return jwt().jwt(j -> j.subject(clientId).claim("client_id", clientId))
                .authorities(new SimpleGrantedAuthority("PERM_" + permission));
    }

    @Test
    void theListNeedsAToken() throws Exception {
        mockMvc.perform(get(LEARNERS)).andExpect(status().isUnauthorized());
        verifyNoInteractions(service);
    }

    @Test
    void anotherServiceWithThePermissionIsRefused() throws Exception {
        mockMvc.perform(get(LEARNERS).with(service("cinx-notification-service", "learning.internal.enrollment.read")))
                .andExpect(status().isForbidden());
        verifyNoInteractions(service);
    }

    @Test
    void theCampusWithoutThePermissionIsRefused() throws Exception {
        mockMvc.perform(get(LEARNERS).with(service("cinx-campus-service", "learning.internal.course.read")))
                .andExpect(status().isForbidden());
        verifyNoInteractions(service);
    }

    @Test
    void theCampusReadsTheInstructorsLearners() throws Exception {
        doReturn(List.of("u-1", "u-2")).when(service).learnerIdsOf("ins-1");

        mockMvc.perform(get(LEARNERS).with(service("cinx-campus-service", "learning.internal.enrollment.read")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.userIds[0]").value("u-1"))
                .andExpect(jsonPath("$.data.userIds[1]").value("u-2"));
    }

    @Test
    void theCampusReadsTheInstructorsCoursesWithTheCoursePermission() throws Exception {
        doReturn(List.of(new InstructorCourseView("c-1", "SQL", null, true))).when(service).coursesOf("ins-1", "u-1");

        mockMvc.perform(get(COURSES).with(service("cinx-campus-service", "learning.internal.course.read")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.courses[0].courseId").value("c-1"))
                .andExpect(jsonPath("$.data.courses[0].title").value("SQL"))
                .andExpect(jsonPath("$.data.courses[0].thumbnailUrl").isEmpty())
                .andExpect(jsonPath("$.data.courses[0].enrolled").value(true));
    }

    @Test
    void theCoursesAreRefusedWithoutTokenToAnotherServiceOrWithoutTheCoursePermission() throws Exception {
        mockMvc.perform(get(COURSES)).andExpect(status().isUnauthorized());
        mockMvc.perform(get(COURSES).with(service("cinx-notification-service", "learning.internal.course.read")))
                .andExpect(status().isForbidden());
        mockMvc.perform(get(COURSES).with(service("cinx-campus-service", "learning.internal.enrollment.read")))
                .andExpect(status().isForbidden());
        verifyNoInteractions(service);
    }

    @Test
    void theCoursesNeedTheViewer() throws Exception {
        mockMvc.perform(get("/internal/instructors/ins-1/courses").with(service("cinx-campus-service", "learning.internal.course.read")))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(service);
    }

    @Test
    void theCampusReadsACoursesLearnersWithTheEnrollmentPermission() throws Exception {
        doReturn(List.of("u-1")).when(service).learnerIdsOfCourse("c-1");

        mockMvc.perform(get(COURSE_LEARNERS).with(service("cinx-campus-service", "learning.internal.enrollment.read")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.userIds[0]").value("u-1"));
    }

    @Test
    void aCoursesLearnersAreRefusedToAnotherServiceOrWithoutTheEnrollmentPermission() throws Exception {
        mockMvc.perform(get(COURSE_LEARNERS)).andExpect(status().isUnauthorized());
        mockMvc.perform(get(COURSE_LEARNERS).with(service("cinx-notification-service", "learning.internal.enrollment.read")))
                .andExpect(status().isForbidden());
        mockMvc.perform(get(COURSE_LEARNERS).with(service("cinx-campus-service", "learning.internal.course.read")))
                .andExpect(status().isForbidden());
        verifyNoInteractions(service);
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
