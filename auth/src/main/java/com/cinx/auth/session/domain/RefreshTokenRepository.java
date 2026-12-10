package com.cinx.auth.session.domain;

import java.util.Optional;

public interface RefreshTokenRepository {
    RefreshToken save(RefreshToken token);

    /** Loads the token and write-locks it, so two refreshes of one token cannot both succeed. */
    Optional<RefreshToken> lockByHash(String hash);
}
