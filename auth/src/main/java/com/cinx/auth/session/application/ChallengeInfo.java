package com.cinx.auth.session.application;

import com.cinx.auth.session.domain.MfaChallenge;
import com.cinx.auth.shared.domain.Client;

/** What a still-open second-factor challenge says about the paused sign-in. */
public record ChallengeInfo(String accountId, MfaChallenge.Kind kind, Client client, String deviceName,
                            String firstFactor) {
}
