package com.cinx.user.friend.api;

import com.cinx.common.security.CinxServiceClientAuthorization;
import com.cinx.user.friend.api.internal.InternalFriendController;
import com.cinx.user.friend.application.IFriendService;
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

import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** A user's friends are for the campus service only, with the friends permission. */
@WebMvcTest(controllers = InternalFriendController.class)
@Import({InternalFriendControllerTest.SecurityTestConfig.class, CinxServiceClientAuthorization.class})
class InternalFriendControllerTest {
    private static final String FRIENDS = "/internal/users/an/friends";

    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private IFriendService friends;

    private static RequestPostProcessor service(String clientId, String permission) {
        return jwt().jwt(j -> j.subject(clientId).claim("client_id", clientId))
                .authorities(new SimpleGrantedAuthority("PERM_" + permission));
    }

    @Test
    void theListNeedsAToken() throws Exception {
        mockMvc.perform(get(FRIENDS)).andExpect(status().isUnauthorized());
        verifyNoInteractions(friends);
    }

    @Test
    void anotherServiceWithThePermissionIsRefused() throws Exception {
        mockMvc.perform(get(FRIENDS).with(service("cinx-learning-service", "user.internal.friends.read")))
                .andExpect(status().isForbidden());
        verifyNoInteractions(friends);
    }

    @Test
    void theCampusWithOnlyTheProfilePermissionIsRefused() throws Exception {
        mockMvc.perform(get(FRIENDS).with(service("cinx-campus-service", "user.internal.profile.read")))
                .andExpect(status().isForbidden());
        verifyNoInteractions(friends);
    }

    @Test
    void theCampusReadsTheFriendIds() throws Exception {
        when(friends.friendIdsOf("an")).thenReturn(List.of("binh", "chi"));

        mockMvc.perform(get(FRIENDS).with(service("cinx-campus-service", "user.internal.friends.read")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.userIds[0]").value("binh"))
                .andExpect(jsonPath("$.data.userIds[1]").value("chi"));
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
