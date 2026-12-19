package com.cinx.commerce.catalog.domain;

import java.util.Set;

/** Immutable runtime representation of one entry in the feature registry. */
public record FeatureDefinition(
        String key,
        String owner,
        ValueType valueType,
        String unit,
        Set<String> resetPolicies,
        boolean publicFeature,
        boolean saleable,
        Set<String> operationBindings,
        String composition) {

    public FeatureDefinition(String key, String owner, ValueType valueType, String unit, Set<String> resetPolicies,
                             boolean publicFeature, boolean saleable, Set<String> operationBindings) {
        this(key, owner, valueType, unit, resetPolicies, publicFeature, saleable, operationBindings, null);
    }

    /** LIMIT is a numeric cap that is not metered (e.g. people at once): a limit or unlimited, no unit or reset. */
    public enum ValueType { BOOLEAN, QUOTA, LIMIT }
}
