package com.cinx.learning.lab.application;

import com.cinx.learning.lab.domain.LabFileRole;
import com.cinx.learning.lab.domain.LabPaths;
import com.cinx.learning.lab.domain.LabStack;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * The stacks of {@code contracts/labs/cinx-lab-stacks.yaml}, copied onto the classpath by the build, with the limits and
 * role-by-path rules that file states for every stack; no other stack id is accepted.
 */
@Component
public class LabStackCatalog {
    static final String RESOURCE = "contracts/labs/cinx-lab-stacks.yaml";

    private final Map<String, LabStack> stacks;
    private final List<GlobRole> roleByPath;
    private final Limits limits;

    LabStackCatalog() {
        try (InputStream in = new ClassPathResource(RESOURCE).getInputStream()) {
            JsonNode root = new ObjectMapper(new YAMLFactory()).readTree(in);
            this.stacks = readStacks(root.path("stacks"));
            this.roleByPath = readRoles(root.path("roleByPath"));
            this.limits = readLimits(root.path("limits"));
        } catch (IOException failure) {
            throw new IllegalStateException("Cannot load the lab stack catalog " + RESOURCE, failure);
        }
    }

    public List<LabStack> all() {
        return List.copyOf(stacks.values());
    }

    public Optional<LabStack> find(String id) {
        return Optional.ofNullable(id == null ? null : stacks.get(id));
    }

    public Limits limits() {
        return limits;
    }

    /** The role a new file gets from its path; the first matching rule wins, EDITABLE when none does */
    public LabFileRole roleFor(String path) {
        return roleByPath.stream().filter(r -> LabPaths.matches(r.glob(), path)).map(GlobRole::role).findFirst().orElse(LabFileRole.EDITABLE);
    }

    /** The extensions a learner may give a new file in this stack */
    public Set<String> learnerExtensions(LabStack stack) {
        return limits.learnerExtensions().getOrDefault(stack.language(), Set.of());
    }

    /** {@code learnerMaxBytes} and {@code maxProjectBytes} cap all files together; {@code maxFileBytes} each one */
    public record Limits(int maxFiles, int maxFileBytes, int maxProjectBytes, int learnerMaxCount, int learnerMaxBytes,
                         Map<String, Set<String>> learnerExtensions) {
    }

    private record GlobRole(String glob, LabFileRole role) {
    }

    private static Map<String, LabStack> readStacks(JsonNode list) {
        Map<String, LabStack> result = new LinkedHashMap<>();
        for (JsonNode s : list) {
            List<String> libraries = new ArrayList<>();
            s.path("libraries").forEach(x -> libraries.add(x.asText()));
            List<String> stackFiles = new ArrayList<>();
            s.path("stackFiles").forEach(x -> stackFiles.add(x.asText()));
            List<LabStack.TemplateFile> template = new ArrayList<>();
            s.path("template").forEach(f -> template.add(
                    new LabStack.TemplateFile(f.path("path").asText(), LabFileRole.valueOf(f.path("role").asText()), f.path("content").asText())));
            LabStack stack = new LabStack(s.path("id").asText(), s.path("label").asText(), s.path("language").asText(),
                    s.path("testFramework").asText(), libraries, s.path("preview").asText("none"), s.path("timeLimitSec").asInt(120),
                    s.path("memoryLimitMb").asInt(1024), stackFiles, template);
            result.put(stack.id(), stack);
        }
        return result;
    }

    private static List<GlobRole> readRoles(JsonNode list) {
        List<GlobRole> result = new ArrayList<>();
        list.forEach(r -> result.add(new GlobRole(r.path("glob").asText(), LabFileRole.valueOf(r.path("role").asText()))));
        return result;
    }

    private static Limits readLimits(JsonNode node) {
        Map<String, Set<String>> extensions = new LinkedHashMap<>();
        node.path("learnerExtensions").fields().forEachRemaining(e -> {
            List<String> list = new ArrayList<>();
            e.getValue().forEach(x -> list.add(x.asText()));
            extensions.put(e.getKey(), Set.copyOf(list));
        });
        return new Limits(node.path("maxFiles").asInt(100), node.path("maxFileBytes").asInt(262144), node.path("maxProjectBytes").asInt(2097152),
                node.path("learnerFiles").path("maxCount").asInt(20), node.path("learnerFiles").path("maxBytes").asInt(1048576), extensions);
    }
}
