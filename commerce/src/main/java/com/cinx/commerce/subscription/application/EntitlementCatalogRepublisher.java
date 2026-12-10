package com.cinx.commerce.subscription.application;

import com.cinx.commerce.catalog.application.PlanCatalogLookup;
import com.cinx.commerce.catalog.application.query.PlanFeatureGrant;
import com.cinx.commerce.subscription.domain.CommerceSubscriptionRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * Keeps consumers' entitlement projections in step with the plan catalog: a migration that changes a plan version's
 * grants (a new feature, a new quota) publishes nothing by itself, so on start every plan version whose grants differ
 * from what its subscribers were last sent gets their snapshots republished.
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "cinx.subscription.republish-on-catalog-change", havingValue = "true", matchIfMissing = true)
public class EntitlementCatalogRepublisher {
    private final PlanCatalogLookup plans;
    private final CommerceSubscriptionRepository subscriptions;
    private final SubscriptionProvisioningService provisioning;
    private final EntitlementFingerprints fingerprints;
    private final Clock clock;

    @EventListener(ApplicationReadyEvent.class)
    public void onStart() {
        republishChanged();
    }

    /** Returns how many snapshots were published. */
    public int republishChanged() {
        int published = 0;
        for (String planVersionId : subscriptions.findCurrentPlanVersionIds()) {
            String fingerprint = fingerprint(plans.grantsOf(planVersionId));
            if (fingerprint.equals(fingerprints.find(planVersionId).orElse(null))) {
                continue;
            }
            int count = provisioning.republish(planVersionId);
            fingerprints.save(planVersionId, fingerprint, LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC));
            log.info("Plan version {} grants changed: republished {} entitlement snapshot(s)", planVersionId, count);
            published += count;
        }
        return published;
    }

    /** SHA-256 of the grants in a fixed order, so the same grants always give the same fingerprint */
    static String fingerprint(List<PlanFeatureGrant> grants) {
        String canonical = grants.stream()
                .sorted(Comparator.comparing(PlanFeatureGrant::featureKey))
                .map(g -> String.join("|", g.featureKey(), g.grantType(), Objects.toString(g.booleanValue()),
                        Objects.toString(g.quotaLimit()), Objects.toString(g.quotaUnlimited()), Objects.toString(g.quotaUnit()),
                        Objects.toString(g.resetPolicy())))
                .collect(Collectors.joining("\n"));
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(canonical.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
