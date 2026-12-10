package com.cinx.learning.catalog.api;

import com.cinx.learning.catalog.api.mapper.BrandKitApiMapper;
import com.cinx.learning.catalog.api.mapper.LessonStyleApiMapper;
import com.cinx.learning.catalog.application.IBrandKitService;
import com.cinx.learning.catalog.application.ICourseLessonStyleService;
import com.cinx.learning.catalog.application.LessonStyleSpec;
import com.cinx.learning.catalog.application.command.CreateBrandKitUploadCommand;
import com.cinx.learning.catalog.application.command.ImportBrandTemplateCommand;
import com.cinx.learning.catalog.application.command.SaveLessonStyleCommand;
import com.cinx.learning.catalog.application.command.SaveTemplateMappingCommand;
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

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest({BrandKitController.class, LessonStyleController.class})
@Import(BrandKitControllerSecurityTest.SecurityTestConfig.class)
class BrandKitControllerSecurityTest {
    private static final String KIT = "/api/v1/learning/instructor/brand-kit";
    private static final String STYLE = "/api/v1/learning/instructor/courses/c1/lesson-style";
    private static final String CHECK = "/api/v1/learning/instructor/lesson-styles/check";

    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private IBrandKitService brandKits;
    @MockBean
    private ICourseLessonStyleService lessonStyles;

    @Test
    void everyRouteNeedsAToken() throws Exception {
        mockMvc.perform(get(KIT)).andExpect(status().isUnauthorized());
        mockMvc.perform(delete(KIT + "/templates/t1")).andExpect(status().isUnauthorized());
        mockMvc.perform(get(STYLE)).andExpect(status().isUnauthorized());
        mockMvc.perform(post(CHECK).contentType(MediaType.APPLICATION_JSON).content("{\"spec\":{}}")).andExpect(status().isUnauthorized());
        verifyNoInteractions(brandKits, lessonStyles);
    }

    @Test
    void aLearnerWithoutTheCurriculumPermissionIsForbiddenEverywhere() throws Exception {
        var learner = jwt().jwt(j -> j.subject("learner-1")).authorities(new SimpleGrantedAuthority("PERM_learning.progress.read.self"));

        mockMvc.perform(get(KIT).with(learner)).andExpect(status().isForbidden());
        mockMvc.perform(get(STYLE).with(learner)).andExpect(status().isForbidden());
        mockMvc.perform(post(CHECK).with(learner).contentType(MediaType.APPLICATION_JSON).content("{\"spec\":{}}")).andExpect(status().isForbidden());
        verifyNoInteractions(brandKits, lessonStyles);
    }

    @Test
    void theSubjectIsTheTokenUserNeverAnythingInTheRequest() throws Exception {
        var instructor = jwt().jwt(j -> j.subject("instructor-1")).authorities(new SimpleGrantedAuthority("PERM_learning.curriculum.update.own"));

        mockMvc.perform(post(KIT + "/uploads").with(instructor).contentType(MediaType.APPLICATION_JSON)
                .content("{\"purpose\":\"LOGO\",\"contentType\":\"image/png\",\"sizeBytes\":1000,\"userId\":\"someone-else\"}"))
                .andExpect(status().isOk());
        mockMvc.perform(post(KIT + "/templates").with(instructor).contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"School\",\"sourceKey\":\"instructors/instructor-1/brand/sources/a.pptx\"}")).andExpect(status().isOk());
        mockMvc.perform(put(KIT + "/templates/t1/mapping").with(instructor).contentType(MediaType.APPLICATION_JSON)
                .content("{\"mapping\":{\"title\":0,\"bullets\":1,\"code\":1,\"compare\":2,\"takeaway\":0}}")).andExpect(status().isOk());
        mockMvc.perform(delete(KIT + "/templates/t1").with(instructor)).andExpect(status().isNoContent());
        mockMvc.perform(put(STYLE).with(instructor).contentType(MediaType.APPLICATION_JSON)
                .content("{\"source\":\"TEMPLATE\",\"templateId\":\"t1\"}")).andExpect(status().isOk());

        verify(brandKits).createUpload("instructor-1", new CreateBrandKitUploadCommand("LOGO", "image/png", 1000));
        verify(brandKits).importTemplate("instructor-1", new ImportBrandTemplateCommand("School", "instructors/instructor-1/brand/sources/a.pptx"));
        verify(brandKits).saveMapping("instructor-1", "t1", new SaveTemplateMappingCommand(new LessonStyleSpec.Mapping(0, 1, 1, 2, 0)));
        verify(brandKits).deleteTemplate("instructor-1", "t1");
        verify(lessonStyles).save("instructor-1", "c1", new SaveLessonStyleCommand("TEMPLATE", null, "t1"));
    }

    @Test
    void aMappingMissingAKindIsRejectedBeforeTheService() throws Exception {
        var instructor = jwt().jwt(j -> j.subject("instructor-1")).authorities(new SimpleGrantedAuthority("PERM_learning.curriculum.update.own"));

        mockMvc.perform(put(KIT + "/templates/t1/mapping").with(instructor).contentType(MediaType.APPLICATION_JSON)
                .content("{\"mapping\":{\"title\":0}}")).andExpect(status().isBadRequest());
        verifyNoInteractions(brandKits);
    }

    @TestConfiguration
    @EnableMethodSecurity
    static class SecurityTestConfig {
        @Bean
        BrandKitApiMapper brandKitApiMapper() {
            return Mappers.getMapper(BrandKitApiMapper.class);
        }

        @Bean
        LessonStyleApiMapper lessonStyleApiMapper() {
            return Mappers.getMapper(LessonStyleApiMapper.class);
        }

        @Bean
        SecurityFilterChain securityFilterChain(HttpSecurity http, JwtDecoder jwtDecoder) throws Exception {
            http.csrf(AbstractHttpConfigurer::disable)
                    .authorizeHttpRequests(auth -> auth.anyRequest().authenticated())
                    .oauth2ResourceServer(oauth -> oauth.jwt(jwt -> jwt.decoder(jwtDecoder)));
            return http.build();
        }

        @Bean
        JwtDecoder jwtDecoder() {
            return mock(JwtDecoder.class);
        }
    }
}
