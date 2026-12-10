package com.cinx.auth.session.domain;

import java.util.Optional;

public interface MfaChallengeRepository {
    MfaChallenge save(MfaChallenge challenge);

    Optional<MfaChallenge> lockByHash(String hash);
}
