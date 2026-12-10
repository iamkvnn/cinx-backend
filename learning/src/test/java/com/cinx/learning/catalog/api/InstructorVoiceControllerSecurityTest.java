package com.cinx.learning.catalog.api;

import com.cinx.learning.catalog.api.mapper.InstructorVoiceApiMapper;
import com.cinx.learning.catalog.application.IInstructorVoiceService;
import com.cinx.learning.catalog.application.command.SaveInstructorVoiceCommand;
import org.junit.jupiter.api.Test;
import org.mapstruct.factory.Mappers;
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

import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(InstructorVoiceController.class)
@Import(InstructorVoiceControllerSecurityTest.SecurityTestConfig.class)
class InstructorVoiceControllerSecurityTest {
    private static final String URL = "/api/v1/learning/instructor/voice";

    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private IInstructorVoiceService voiceService;

    @Test
    void everyRouteNeedsAToken() throws Exception {
        mockMvc.perform(get(URL)).andExpect(status().isUnauthorized());
        mockMvc.perform(delete(URL)).andExpect(status().isUnauthorized());
        verifyNoInteractions(voiceService);
    }

    @Test
    void aLearnerWithoutTheCurriculumPermissionIsForbidden() throws Exception {
        mockMvc.perform(get(URL).with(jwt().jwt(j -> j.subject("learner-1"))
                .authorities(new SimpleGrantedAuthority("PERM_learning.progress.read.self")))).andExpect(status().isForbidden());
        verifyNoInteractions(voiceService);
    }

    @Test
    void theSubjectIsTheTokenUserNeverAnythingInTheRequest() throws Exception {
        var instructor = jwt().jwt(j -> j.subject("instructor-1")).authorities(new SimpleGrantedAuthority("PERM_learning.curriculum.update.own"));

        mockMvc.perform(put(URL).with(instructor).contentType(MediaType.APPLICATION_JSON)
                .content("{\"fileKey\":\"instructors/instructor-1/voice/a.wav\",\"durationSeconds\":20,\"userId\":\"someone-else\"}"))
                .andExpect(status().isOk());
        mockMvc.perform(delete(URL).with(instructor)).andExpect(status().isNoContent());

        verify(voiceService).save("instructor-1", new SaveInstructorVoiceCommand("instructors/instructor-1/voice/a.wav", 20.0));
        verify(voiceService).delete("instructor-1");
    }

    @TestConfiguration
    @EnableMethodSecurity
    static class SecurityTestConfig {
        @Bean
        InstructorVoiceApiMapper instructorVoiceApiMapper() {
            return Mappers.getMapper(InstructorVoiceApiMapper.class);
        }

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
