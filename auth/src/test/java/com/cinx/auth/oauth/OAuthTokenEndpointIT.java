package com.cinx.auth.oauth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.cinx.auth.AbstractMySqlContainerTest;
import com.cinx.auth.oauth.application.ServiceClientSecrets;
import com.nimbusds.jwt.SignedJWT;
import com.jayway.jsonpath.JsonPath;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

/** POST /oauth/token against the real Spring stack and MySQL: a service secret gets a 5-minute token, a wrong one is refused. */
@AutoConfigureMockMvc
class OAuthTokenEndpointIT extends AbstractMySqlContainerTest {
    private static final String CLIENT = "cinx-learning-service";
    private static final String AUDIENCE = "cinx-assistant-internal";

    @Autowired MockMvc mvc;
    @Autowired ServiceClientSecrets secrets;

    @Test
    @Tag("TC-OA-07-01")
    void aValidServiceSecretGetsAFiveMinuteTokenAndAWrongSecretIsInvalidClient() throws Exception {
        secrets.sync(Map.of(CLIENT, "it-learning-secret"));

        String body = mvc.perform(post("/oauth/token").contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .param("grant_type", "client_credentials").param("client_id", CLIENT)
                        .param("client_secret", "it-learning-secret").param("audience", AUDIENCE))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.token_type").value("Bearer"))
                .andReturn().getResponse().getContentAsString();
        assertThat(((Number) JsonPath.read(body, "$.expires_in")).longValue()).isEqualTo(300L);
        var claims = SignedJWT.parse(JsonPath.read(body, "$.access_token")).getJWTClaimsSet();
        assertThat(claims.getSubject()).isEqualTo(CLIENT);
        assertThat(claims.getAudience()).containsExactly(AUDIENCE);
        assertThat(claims.getExpirationTime().getTime() - claims.getIssueTime().getTime()).isEqualTo(300_000L);

        mvc.perform(post("/oauth/token").contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .param("grant_type", "client_credentials").param("client_id", CLIENT)
                        .param("client_secret", "wrong-secret").param("audience", AUDIENCE))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("invalid_client"))
                .andExpect(header().string(HttpHeaders.WWW_AUTHENTICATE, "Basic realm=\"cinx-auth\""));
    }
}
