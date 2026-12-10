package com.cinx.auth.oauth.application;

import com.cinx.auth.oauth.domain.ServiceClient;
import com.cinx.auth.oauth.domain.ServiceClientRepository;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Map;

/**
 * Brings each client's stored secret hash in line with the secret its service is configured with. A client with no
 * secret configured has its hash cleared, which disables it. Secrets are never logged.
 */
@Service
@RequiredArgsConstructor
public class ServiceClientSecrets {
    private static final Logger LOG = LoggerFactory.getLogger(ServiceClientSecrets.class);

    private final ServiceClientRepository clients;
    private final ClientSecretHasher hasher;

    @Transactional
    public void sync(Map<String, String> secrets) {
        for (ServiceClient client : clients.findAll()) {
            String secret = secrets.get(client.clientId());
            if (secret == null || secret.isBlank()) {
                if (client.enabled()) clients.updateSecretHash(client.clientId(), null);
                LOG.warn("Service client {} has no secret configured and is disabled", client.clientId());
            } else if (!client.enabled() || !hasher.matches(secret, client.secretHash())) {
                clients.updateSecretHash(client.clientId(), hasher.hash(secret));
            }
        }
    }
}
