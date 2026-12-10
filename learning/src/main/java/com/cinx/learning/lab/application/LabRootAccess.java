package com.cinx.learning.lab.application;

import com.cinx.common.exception.ErrorCode;
import com.cinx.common.exception.ForbiddenException;
import com.cinx.learning.entitlement.application.SubscriptionFeatureAccess;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.LocalDateTime;

/** Whether an instructor's plan grants the ROOT machine profile ({@code studio.lab.environment.root}, the Studio plan). */
@Component
@RequiredArgsConstructor
public class LabRootAccess {
    private final SubscriptionFeatureAccess features;
    private final LabEnvironmentCatalog catalog;
    private final Clock clock;

    public boolean allowed(String userId) {
        return features.hasFeature(userId, catalog.rootFeature(), LocalDateTime.now(clock));
    }

    /** @throws ForbiddenException FEATURE_NOT_ENTITLED when the plan does not grant it */
    public void require(String userId) {
        if (!allowed(userId)) {
            throw new ForbiddenException(ErrorCode.FEATURE_NOT_ENTITLED, "The ROOT machine profile is not part of this plan");
        }
    }
}
