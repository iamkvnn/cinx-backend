package com.cinx.learning.catalog.application;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/** The object keys a style or a template's layouts name, and the signed GET URLs the responses carry for them. */
final class LessonStyleAssets {
    private static final int MAX_KEYS = 200;

    private LessonStyleAssets() {
    }

    /** Logo keys and every image key of the template layouts (shape images and backgrounds) in a style. */
    static Set<String> keysOfStyle(JsonNode style) {
        Set<String> keys = new LinkedHashSet<>();
        if (style == null) {
            return keys;
        }
        add(keys, style.path("logo").path("light"));
        add(keys, style.path("logo").path("dark"));
        keysOfLayouts(style.path("template").path("layouts"), keys);
        return keys;
    }

    /** Image keys of a list of template layouts. */
    static void keysOfLayouts(JsonNode layouts, Collection<String> keys) {
        if (layouts == null || !layouts.isArray()) {
            return;
        }
        for (JsonNode layout : layouts) {
            add(keys, layout.path("background").path("imageKey"));
            for (JsonNode shape : layout.path("shapes")) {
                add(keys, shape.path("imageKey"));
            }
        }
    }

    static Map<String, String> sign(Collection<String> keys, ObjectStorage storage) {
        Map<String, String> urls = new LinkedHashMap<>();
        keys.stream().limit(MAX_KEYS).forEach(key -> urls.put(key, storage.generatePrivateGetUrl(key)));
        return urls;
    }

    private static void add(Collection<String> keys, JsonNode node) {
        if (node != null && node.isTextual() && !node.asText().isBlank()) {
            keys.add(node.asText());
        }
    }
}
