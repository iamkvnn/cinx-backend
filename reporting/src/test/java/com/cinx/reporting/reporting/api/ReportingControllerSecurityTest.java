package com.cinx.reporting.reporting.api;

import com.cinx.reporting.reporting.api.mapper.ReportingOverviewMapperImpl;
import com.cinx.reporting.reporting.application.AdminDashboardService;
import com.cinx.reporting.reporting.application.ReportingQueryService;
import com.cinx.reporting.reporting.application.query.FinanceOverview;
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
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;

import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = ReportingController.class)
@Import({ReportingOverviewMapperImpl.class, ReportingControllerSecurityTest.SecurityTestConfig.class})
class ReportingControllerSecurityTest {
    @Autowired
    private MockMvc mockMvc;
    @MockBean
    private ReportingQueryService reportingQueryService;
    @MockBean
    private AdminDashboardService adminDashboardService;

    @Tag("TC-ADM-02-02")
    @Test
    void financeOverviewIsRefusedWithoutTheFinanceReadPermission() throws Exception {
        // the dashboard permission alone is not enough for the money figures
        mockMvc.perform(get("/api/v1/reporting/finance/overview").with(admin("reporting.dashboard.read")))
                .andExpect(status().isForbidden());
        verifyNoInteractions(reportingQueryService);
    }

    @Tag("TC-ADM-02-02")
    @Test
    void financeOverviewIsServedWithTheFinanceReadPermission() throws Exception {
        when(reportingQueryService.financeOverview()).thenReturn(new FinanceOverview(45, new BigDecimal("12500000.50")));

        mockMvc.perform(get("/api/v1/reporting/finance/overview").with(admin("reporting.finance.read")))
                .andExpect(status().isOk());
        verify(reportingQueryService).financeOverview();
    }

    private static SecurityMockMvcRequestPostProcessors.JwtRequestPostProcessor admin(String permission) {
        return jwt().jwt(j -> j.subject("admin-1")).authorities(new SimpleGrantedAuthority("PERM_" + permission));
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
