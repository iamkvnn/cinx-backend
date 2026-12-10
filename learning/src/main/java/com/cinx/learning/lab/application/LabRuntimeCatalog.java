package com.cinx.learning.lab.application;

import com.cinx.learning.lab.domain.LabRuntime;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** The runtimes of {@code contracts/labs/cinx-lab-runtimes.yaml}, copied onto the classpath by the build; no other id is accepted. */
@Component
public class LabRuntimeCatalog {
    static final String RESOURCE = "contracts/labs/cinx-lab-runtimes.yaml";

    private final Map<String, LabRuntime> runtimes;
    private final Set<String> valueTypes;

    LabRuntimeCatalog() {
        try (InputStream in = new ClassPathResource(RESOURCE).getInputStream()) {
            JsonNode root = new ObjectMapper(new YAMLFactory()).readTree(in);
            this.runtimes = readRuntimes(root.path("runtimes"));
            this.valueTypes = readValueTypes(root.path("valueTypes"));
        } catch (IOException failure) {
            throw new IllegalStateException("Cannot load the lab runtime catalog " + RESOURCE, failure);
        }
    }

    public List<LabRuntime> all() {
        return List.copyOf(runtimes.values());
    }

    public Optional<LabRuntime> find(String id) {
        return Optional.ofNullable(id == null ? null : runtimes.get(id));
    }

    /** Every value type the contract lists (scalars, arrays, structures) */
    public Set<String> valueTypes() {
        return valueTypes;
    }

    private static Map<String, LabRuntime> readRuntimes(JsonNode list) {
        Map<String, LabRuntime> result = new LinkedHashMap<>();
        for (JsonNode r : list) {
            Map<String, String> types = new LinkedHashMap<>();
            Set<String> byReference = new HashSet<>();
            r.path("types").fields().forEachRemaining(e -> {
                if (e.getKey().equals("byReference")) {
                    e.getValue().forEach(x -> byReference.add(x.asText()));
                } else {
                    types.put(e.getKey(), e.getValue().asText());
                }
            });
            LabRuntime runtime = new LabRuntime(
                    r.path("id").asText(),
                    r.path("label").asText(),
                    r.path("language").asText(),
                    r.path("fileName").asText(),
                    text(r.path("programFileName")),
                    r.path("timeFactor").asDouble(1.0),
                    types,
                    byReference,
                    text(r.path("stub")));
            result.put(runtime.id(), runtime);
        }
        return result;
    }

    private static Set<String> readValueTypes(JsonNode node) {
        List<String> types = new ArrayList<>();
        for (String group : List.of("scalars", "arrays", "structures")) {
            node.path(group).forEach(t -> types.add(t.asText()));
        }
        return Set.copyOf(types);
    }

    private static String text(JsonNode node) {
        return node.isMissingNode() || node.isNull() ? null : node.asText();
    }
}
