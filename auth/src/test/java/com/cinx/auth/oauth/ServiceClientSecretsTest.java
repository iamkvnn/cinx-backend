package com.cinx.auth.oauth;

import com.cinx.auth.oauth.application.ClientSecretHasher;
import com.cinx.auth.oauth.application.ServiceClientSecrets;
import com.cinx.auth.oauth.domain.ServiceClient;
import com.cinx.auth.oauth.domain.ServiceClientRepository;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class ServiceClientSecretsTest {
    private final Map<String, String> hashes = new HashMap<>();
    private final List<String> hashCalls = new ArrayList<>();
    private final ClientSecretHasher hasher = new ClientSecretHasher() {
        public String hash(String secret) { hashCalls.add(secret); return "h:" + secret; }
        public boolean matches(String secret, String hash) { return hash.equals("h:" + secret); }
    };
    private final ServiceClientRepository repository = new ServiceClientRepository() {
        public Optional<ServiceClient> find(String clientId) { return findAll().stream().filter(c -> c.clientId().equals(clientId)).findFirst(); }
        public List<ServiceClient> findAll() {
            return hashes.entrySet().stream().map(e -> new ServiceClient(e.getKey(), e.getValue(), Set.of("client_credentials"), Map.of(), Set.of())).toList();
        }
        public void updateSecretHash(String clientId, String secretHash) { hashes.put(clientId, secretHash); }
    };
    private final ServiceClientSecrets secrets = new ServiceClientSecrets(repository, hasher);

    @Test
    void aConfiguredSecretIsHashedAndStoredNeverTheSecretItself() {
        hashes.put("cinx-a", null);
        secrets.sync(Map.of("cinx-a", "s3cret"));
        assertThat(hashes.get("cinx-a")).isEqualTo("h:s3cret");
    }

    @Test
    void anUnchangedSecretIsNotHashedAgain() {
        hashes.put("cinx-a", "h:s3cret");
        secrets.sync(Map.of("cinx-a", "s3cret"));
        assertThat(hashCalls).isEmpty();
    }

    @Test
    void aRotatedSecretReplacesTheHash() {
        hashes.put("cinx-a", "h:old");
        secrets.sync(Map.of("cinx-a", "new"));
        assertThat(hashes.get("cinx-a")).isEqualTo("h:new");
    }

    @Test
    void aClientWithNoSecretConfiguredIsDisabled() {
        hashes.put("cinx-a", "h:old");
        hashes.put("cinx-b", null);
        secrets.sync(Map.of("cinx-b", " "));
        assertThat(hashes.get("cinx-a")).isNull();
        assertThat(hashes.get("cinx-b")).isNull();
    }
}
