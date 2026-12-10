package com.cinx.auth.oauth.domain;

import java.util.List;
import java.util.Optional;

public interface ServiceClientRepository {
    Optional<ServiceClient> find(String clientId);

    List<ServiceClient> findAll();

    /** Stores the secret hash; null disables the client. */
    void updateSecretHash(String clientId, String secretHash);
}
