package com.cinx.user.friend.api;

import com.cinx.user.friend.application.FriendLimitReachedException;
import com.cinx.user.friend.application.FriendRequestRateLimitedException;
import com.cinx.user.friend.application.IFriendService;
import com.cinx.user.friend.application.query.FriendPage;
import com.cinx.user.friend.application.query.FriendRelation;
import com.cinx.user.friend.application.query.FriendView;
import com.cinx.user.friend.application.query.SentFriendRequest;
import com.cinx.user.friend.domain.FriendRequestStatus;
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

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** /api/v1/users/me/friends*: a token always, the self permissions, the caller is the subject, and the J2 statuses. */
@WebMvcTest(FriendController.class)
@Import(FriendControllerSecurityTest.SecurityTestConfig.class)
class FriendControllerSecurityTest {
    private static final String ME = "/api/v1/users/me";
    private static final String SEND = "{\"userId\":\"binh\"}";

    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private IFriendService friends;

    private static RequestPostProcessor as(String permission) {
        return jwt().jwt(j -> j.subject("an")).authorities(new SimpleGrantedAuthority("PERM_" + permission));
    }

    @Test
    void everyCallNeedsAToken() throws Exception {
        mockMvc.perform(get(ME + "/friends")).andExpect(status().isUnauthorized());
        mockMvc.perform(get(ME + "/friends/relations").param("userIds", "binh")).andExpect(status().isUnauthorized());
        mockMvc.perform(get(ME + "/friend-requests")).andExpect(status().isUnauthorized());
        mockMvc.perform(post(ME + "/friend-requests").contentType(MediaType.APPLICATION_JSON).content(SEND)).andExpect(status().isUnauthorized());
        mockMvc.perform(post(ME + "/friend-requests/r1/accept")).andExpect(status().isUnauthorized());
        mockMvc.perform(delete(ME + "/friends/binh")).andExpect(status().isUnauthorized());
        verifyNoInteractions(friends);
    }

    @Test
    void readingNeedsTheReadPermission() throws Exception {
        mockMvc.perform(get(ME + "/friends").with(as("user.profile.update.self"))).andExpect(status().isForbidden());
        mockMvc.perform(get(ME + "/friend-requests").with(as("notification.read.self"))).andExpect(status().isForbidden());
        verifyNoInteractions(friends);
    }

    @Test
    void changesNeedTheUpdatePermission() throws Exception {
        String read = "user.profile.read.self";
        mockMvc.perform(post(ME + "/friend-requests").contentType(MediaType.APPLICATION_JSON).content(SEND).with(as(read)))
                .andExpect(status().isForbidden());
        mockMvc.perform(post(ME + "/friend-requests/r1/accept").with(as(read))).andExpect(status().isForbidden());
        mockMvc.perform(post(ME + "/friend-requests/r1/decline").with(as(read))).andExpect(status().isForbidden());
        mockMvc.perform(delete(ME + "/friend-requests/r1").with(as(read))).andExpect(status().isForbidden());
        mockMvc.perform(delete(ME + "/friends/binh").with(as(read))).andExpect(status().isForbidden());
        verifyNoInteractions(friends);
    }

    @Test
    void theCallerIsAlwaysTheTokensSubject() throws Exception {
        when(friends.send("an", "binh")).thenReturn(new SentFriendRequest("r1", FriendRequestStatus.PENDING));
        String write = "user.profile.update.self";

        mockMvc.perform(post(ME + "/friend-requests").contentType(MediaType.APPLICATION_JSON).content(SEND).with(as(write)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.id").value("r1"))
                .andExpect(jsonPath("$.data.status").value("PENDING"));
        mockMvc.perform(post(ME + "/friend-requests/r2/accept").with(as(write))).andExpect(status().isNoContent());
        mockMvc.perform(post(ME + "/friend-requests/r3/decline").with(as(write))).andExpect(status().isNoContent());
        mockMvc.perform(delete(ME + "/friend-requests/r4").with(as(write))).andExpect(status().isNoContent());
        mockMvc.perform(delete(ME + "/friends/binh").with(as(write))).andExpect(status().isNoContent());

        verify(friends).accept("an", "r2");
        verify(friends).decline("an", "r3");
        verify(friends).cancel("an", "r4");
        verify(friends).unfriend("an", "binh");
    }

    @Test
    void theListAndRelationsReadAsTheContractSays() throws Exception {
        when(friends.friends("an", null, 50)).thenReturn(new FriendPage(
                List.of(new FriendView("binh", "Bình", null, LocalDateTime.parse("2026-11-10T08:00:00"))), null));
        Map<String, FriendRelation> relations = new LinkedHashMap<>();
        relations.put("binh", new FriendRelation(FriendRelation.State.OUTGOING, "r1"));
        relations.put("chi", FriendRelation.NONE);
        when(friends.relations(eq("an"), any())).thenReturn(relations);
        String read = "user.profile.read.self";

        mockMvc.perform(get(ME + "/friends").with(as(read)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].userId").value("binh"))
                .andExpect(jsonPath("$.data.items[0].since").value("2026-11-10T08:00:00Z"))
                .andExpect(jsonPath("$.data.nextCursor").isEmpty());
        mockMvc.perform(get(ME + "/friends/relations").param("userIds", "binh,chi").with(as(read)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.binh.state").value("outgoing"))
                .andExpect(jsonPath("$.data.binh.requestId").value("r1"))
                .andExpect(jsonPath("$.data.chi.state").value("none"));
        verify(friends).relations("an", List.of("binh", "chi"));
    }

    @Test
    void anUnknownDirectionOrAMissingUserIsABadRequest() throws Exception {
        mockMvc.perform(get(ME + "/friend-requests").param("direction", "sideways").with(as("user.profile.read.self")))
                .andExpect(status().isBadRequest());
        mockMvc.perform(post(ME + "/friend-requests").contentType(MediaType.APPLICATION_JSON).content("{}")
                        .with(as("user.profile.update.self")))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(friends);
    }

    @Test
    void theDaysLimitIs429AndAFullListIs409FriendLimit() throws Exception {
        when(friends.send("an", "binh")).thenThrow(new FriendRequestRateLimitedException());
        when(friends.send("an", "chi")).thenThrow(new FriendLimitReachedException());
        doThrow(new FriendLimitReachedException()).when(friends).accept("an", "r9");
        String write = "user.profile.update.self";

        mockMvc.perform(post(ME + "/friend-requests").contentType(MediaType.APPLICATION_JSON).content(SEND).with(as(write)))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().string("Retry-After", "86400"))
                .andExpect(jsonPath("$.code").value("QUOTA_EXCEEDED"));
        mockMvc.perform(post(ME + "/friend-requests").contentType(MediaType.APPLICATION_JSON).content("{\"userId\":\"chi\"}").with(as(write)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("FRIEND_LIMIT"));
        mockMvc.perform(post(ME + "/friend-requests/r9/accept").with(as(write)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("FRIEND_LIMIT"));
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
