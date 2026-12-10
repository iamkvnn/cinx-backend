package com.cinx.learning.lab.application;

import com.cinx.learning.lab.domain.LabRecipe;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The runner's cache key of a recipe image: SHA-256 of the image id followed by the canonical recipe JSON (keys sorted, and
 * packages, services and files in a fixed order, so the same recipe always gives the same key); null for an empty recipe.
 */
public final class LabRecipeHash {
    private static final ObjectMapper JSON = new ObjectMapper();

    private LabRecipeHash() {
    }

    public static String of(String imageId, LabRecipe recipe) {
        if (recipe == null || recipe.isEmpty()) {
            return null;
        }
        return sha256((imageId == null ? "" : imageId) + canonical(recipe));
    }

    /** The recipe as compact JSON with sorted keys and a fixed order of its lists */
    public static String canonical(LabRecipe recipe) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("files", recipe.files().stream().sorted(Comparator.comparing(LabRecipe.File::path)).map(f -> {
            Map<String, Object> file = new LinkedHashMap<>();
            file.put("content", f.content());
            file.put("executable", f.executable());
            file.put("path", f.path());
            return file;
        }).toList());
        if (recipe.app() != null) {
            Map<String, Object> app = new LinkedHashMap<>();
            app.put("command", recipe.app().command());
            app.put("dir", recipe.app().dir());
            app.put("port", recipe.app().port());
            map.put("app", app);
        }
        map.put("learnerScript", recipe.learnerScript());
        map.put("packages", recipe.packages().stream().distinct().sorted().toList());
        map.put("services", recipe.services().stream().sorted(Comparator.comparing(LabRecipe.Service::id)).map(s -> {
            Map<String, Object> service = new LinkedHashMap<>();
            // the two flags only when off, so a recipe saved before they existed keeps its hash and its passed check
            if (!s.boot()) {
                service.put("boot", false);
            }
            service.put("id", s.id());
            service.put("learnerEditable", s.learnerEditable());
            if (!s.learnerRestarts()) {
                service.put("learnerRestarts", false);
            }
            return service;
        }).toList());
        try {
            return JSON.writeValueAsString(map);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Cannot write a lab recipe", e);
        }
    }

    private static String sha256(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is unavailable", e);
        }
    }
}
