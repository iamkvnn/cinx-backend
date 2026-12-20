package com.cinx.user.profile.api;

import com.cinx.user.profile.api.mapper.UserMapper;
import com.cinx.user.profile.application.IUserService;
import com.cinx.user.profile.application.query.CvLink;
import org.junit.jupiter.api.Tag;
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
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.test.web.servlet.MockMvc;

import java.time.LocalDateTime;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(UserController.class)
@Import(CvLinkControllerSecurityTest.SecurityTestConfig.class)
class CvLinkControllerSecurityTest {
    @Autowired
    private MockMvc mockMvc;
    @MockBean
    private IUserService userService;
    @MockBean
    private UserMapper userMapper;

    @Tag("TC-TEACH-03-02")
    @Test
    void aLearnerCannotOpenAnotherApplicantsCvLink() throws Exception {
        // the admin link is keyed by userId; a learner without review.any is refused before the service runs
        mockMvc.perform(get("/api/v1/admin/profiles/user-2/cv-url").with(learner("user-1")))
                .andExpect(status().isForbidden());
        verifyNoInteractions(userService);
    }

    @Test
    void aLearnerGetsTheLinkOfTheirOwnCv() throws Exception {
        when(userService.cvLink("user-1")).thenReturn(new CvLink("https://signed", LocalDateTime.of(2026, 12, 20, 10, 10)));

        mockMvc.perform(get("/api/v1/profiles/me/cv-url").with(learner("user-1")))
                .andExpect(status().isOk());
        verify(userService).cvLink("user-1");
    }

    @Test
    void aReviewerOpensAnApplicantsCvLink() throws Exception {
        when(userService.cvLink(anyString())).thenReturn(new CvLink("https://signed", LocalDateTime.of(2026, 12, 20, 10, 10)));

        mockMvc.perform(get("/api/v1/admin/profiles/user-2/cv-url")
                        .with(SecurityMockMvcRequestPostProcessors.jwt().jwt(j -> j.subject("admin-1"))
                                .authorities(new SimpleGrantedAuthority("PERM_user.instructor.review.any"))))
                .andExpect(status().isOk());
        verify(userService).cvLink("user-2");
    }

    private static SecurityMockMvcRequestPostProcessors.JwtRequestPostProcessor learner(String subject) {
        return jwt().jwt(j -> j.subject(subject)).authorities(new SimpleGrantedAuthority("PERM_user.profile.read.self"));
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
