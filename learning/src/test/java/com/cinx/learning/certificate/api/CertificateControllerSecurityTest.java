package com.cinx.learning.certificate.api;

import com.cinx.common.exception.BadRequestException;
import com.cinx.common.exception.ErrorCode;
import com.cinx.common.exception.GlobalExceptionHandler;
import com.cinx.learning.certificate.api.dto.response.CertificateRequestResponse;
import com.cinx.learning.certificate.api.mapper.CertificateApiMapper;
import com.cinx.learning.certificate.application.ICertificateService;
import com.cinx.learning.certificate.application.query.CertificateRequestView;
import com.cinx.learning.shared.domain.CertificateStatus;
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
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(CertificateController.class)
@Import({CertificateControllerSecurityTest.SecurityTestConfig.class, GlobalExceptionHandler.class})
class CertificateControllerSecurityTest {
    private static final String APPLY = "/api/v1/certificates/apply/c1";
    private static final String MINE = "/api/v1/certificates/my-certificate/c1";
    private static final String ALL = "/api/v1/certificates/my-certificates";

    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private ICertificateService certificateService;
    @MockBean
    private CertificateApiMapper certificateApiMapper;

    @Test
    @Tag("TC-LRN-09-01")
    void applyingLeavesTheRequestPendingForTheLearner() throws Exception {
        when(certificateService.applyForCertificate("learner-1", "c1")).thenReturn(view(CertificateStatus.PENDING));
        when(certificateApiMapper.toResponse(any(CertificateRequestView.class))).thenAnswer(call -> response(call.getArgument(0)));

        mockMvc.perform(post(APPLY).with(jwt().jwt(j -> j.subject("learner-1"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("PENDING"));
        verify(certificateService).applyForCertificate("learner-1", "c1");
    }

    @Test
    @Tag("TC-LRN-09-02")
    void anUnmetConditionIsAbadRequestWithItsCode() throws Exception {
        when(certificateService.applyForCertificate(anyString(), anyString()))
                .thenThrow(new BadRequestException(ErrorCode.COURSE_NOT_COMPLETED, "not yet"));

        mockMvc.perform(post(APPLY).with(jwt().jwt(j -> j.subject("learner-1"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("COURSE_NOT_COMPLETED"));
    }

    @Test
    @Tag("TC-LRN-09-04")
    void aLearnerReadsOnlyTheirOwnIssuedCertificates() throws Exception {
        when(certificateService.getCertificate("learner-1", "c1")).thenReturn(view(CertificateStatus.APPROVED));
        when(certificateService.getMyCertificates("learner-1")).thenReturn(List.of(view(CertificateStatus.APPROVED)));
        when(certificateApiMapper.toResponse(any(CertificateRequestView.class))).thenAnswer(call -> response(call.getArgument(0)));

        mockMvc.perform(get(MINE).with(jwt().jwt(j -> j.subject("learner-1"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("APPROVED"));
        mockMvc.perform(get(ALL).with(jwt().jwt(j -> j.subject("learner-1"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].status").value("APPROVED"));
        verify(certificateService).getCertificate("learner-1", "c1");
        verify(certificateService).getMyCertificates("learner-1");
    }

    private static CertificateRequestView view(CertificateStatus status) {
        return new CertificateRequestView("r1", "learner-1", "c1", status, null, null, null, null, null, null);
    }

    private static CertificateRequestResponse response(CertificateRequestView view) {
        return new CertificateRequestResponse(view.id(), view.userId(), view.courseId(), view.status(), view.certificateUrl(),
                view.requestedAt(), view.approvedAt(), view.rejectionReason(), view.rejectedAt(), null);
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
