package com.cinx.user;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.cinx.user.profile.application.UserEvents;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Tag;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

/** Onboarding over HTTP against a real MySQL: one request, the idempotent replay and the 409 conflict. */
@AutoConfigureMockMvc
class OnboardingFlowIT extends AbstractMySqlContainerTest {
    private static final String PATH = "/api/v1/profiles/me/onboarding";

    @Autowired MockMvc mockMvc;
    @Autowired JdbcTemplate jdbc;
    @MockitoBean UserEvents userEvents;

    private String terms;
    private String privacy;

    @BeforeEach
    void publishTheRequiredPolicies() {
        terms = publish("TERMS");
        privacy = publish("PRIVACY");
    }

    @AfterEach
    void unpublishThem() {
        // the required policies would be demanded of every later onboarding in this JVM
        jdbc.update("delete from policy_acceptance where policy_id in (?, ?)", terms, privacy);
        jdbc.update("delete from policy_documents where id in (?, ?)", terms, privacy);
    }

    @Test
    @Tag("TC-AUTH-02-02")
    void oneRequestCreatesTheProfileRecordsTheAgreementEmitsTheTopicsAndKeepsTheGoalAnswers() throws Exception {
        String userId = newUserId();

        onboard(userId, "key-1", body(List.of("c1", "c2")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.userId").value(userId));

        assertThat(jdbc.queryForObject("select count(*) from `user` where user_id = ?", Integer.class, userId)).isEqualTo(1);
        assertThat(jdbc.queryForList("select policy_id from policy_acceptance where user_id = ?", String.class, userId))
                .containsExactlyInAnyOrder(terms, privacy);
        assertThat(jdbc.queryForObject("select goal from learner_profile where user_id = ?", String.class, userId)).isEqualTo("SKILL_UP");
        verify(userEvents, times(1)).publishProfileOnboarded(any(), eq(userId));
        verify(userEvents, times(1)).publishPreferredCategoriesUpdated(userId, List.of("c1", "c2"));
    }

    @Test
    @Tag("TC-AUTH-02-05")
    void sameKeyAndBodyReturnsTheExistingProfileAndAnotherKeyOrBodyIsAConflict() throws Exception {
        String userId = newUserId();
        onboard(userId, "key-1", body(List.of("c1"))).andExpect(status().isOk());

        onboard(userId, "key-1", body(List.of("c1")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.userId").value(userId));
        onboard(userId, "key-1", body(List.of("c2"))).andExpect(status().isConflict());
        onboard(userId, "key-2", body(List.of("c1"))).andExpect(status().isConflict());

        assertThat(jdbc.queryForObject("select count(*) from `user` where user_id = ?", Integer.class, userId)).isEqualTo(1);
        verify(userEvents, times(1)).publishProfileOnboarded(any(), eq(userId));
        verify(userEvents, times(1)).publishPreferredCategoriesUpdated(userId, List.of("c1"));
    }

    private ResultActions onboard(String userId, String key, String body) throws Exception {
        return mockMvc.perform(post(PATH)
                .header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body)
                .with(jwt().jwt(j -> j.subject(userId).claim("email", userId + "@cinx.test"))));
    }

    private String body(List<String> topics) {
        String categories = topics.stream().map(t -> "\"" + t + "\"").collect(Collectors.joining(",", "[", "]"));
        return """
                {"name":"Tran Thi B","gender":"FEMALE","bio":"Bio","preferredCategoryIds":%s,
                 "acceptedPolicyIds":["%s","%s"],
                 "learningProfile":{"goal":"SKILL_UP","level":"BASIC","minutesPerDay":30,"contentLanguage":"VI"}}
                """.formatted(categories, terms, privacy);
    }

    private String publish(String type) {
        String id = type.toLowerCase() + "-" + UUID.randomUUID();
        jdbc.update("insert into policy_documents (id, version, created_at, updated_at, policy_type, slug, title, status,"
                + " version_number, published_at, display_order) values (?, 0, NOW(6), NOW(6), ?, ?, ?, 'PUBLISHED', 1, NOW(6), 1)",
                id, type, id, type);
        return id;
    }

    private static String newUserId() {
        return UUID.randomUUID().toString();
    }
}
