package com.cinx.common.messaging;

import com.fasterxml.jackson.databind.JsonNode;

/** Reads the numeric limit of a feature in an entitlement snapshot event. */
public final class FeatureQuota {
    private FeatureQuota() {
    }

    /** Null when the feature has neither {@code quotaLimit} nor {@code limit}; a ternary of long and null would unbox the null and throw. */
    public static Long limitOf(JsonNode feature) {
        if (feature.hasNonNull("quotaLimit")) return feature.get("quotaLimit").asLong();
        if (feature.hasNonNull("limit")) return feature.get("limit").asLong();
        return null;
    }
}
