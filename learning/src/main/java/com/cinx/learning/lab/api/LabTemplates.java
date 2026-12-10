package com.cinx.learning.lab.api;

import com.cinx.learning.lab.api.kind.LabKindPackages;
import com.cinx.learning.lab.api.mapper.LabPackageCodec;
import com.cinx.learning.lab.domain.LabKind;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * The lab templates cinx ships (BR-LAB-38): package files under {@code lab-templates/}, read once at start-up through the
 * same codec as an import, so a template that does not fit the package format stops the service from starting.
 */
@Component
public class LabTemplates {
    /** What the gallery shows of a template; {@code count} is its tasks (ENVIRONMENT), tests (PROJECT) or cases (CODE) */
    public record Template(String id, LabKind kind, String title, String summary, String stack, int count, int minutes, String yaml) {
    }

    private final Map<String, Template> templates = new LinkedHashMap<>();

    public LabTemplates(LabPackageCodec codec) {
        try {
            Resource[] files = new PathMatchingResourcePatternResolver().getResources("classpath:lab-templates/*.lab.yaml");
            for (Resource file : List.of(files).stream().sorted(Comparator.comparing(Resource::getFilename)).toList()) {
                String yaml = file.getContentAsString(StandardCharsets.UTF_8);
                LabPackageCodec.Parsed parsed = codec.read(yaml);
                JsonNode meta = parsed.template();
                if (meta == null || !meta.hasNonNull("id")) {
                    throw new IllegalStateException("Lab template " + file.getFilename() + " has no template block");
                }
                var d = parsed.draft();
                int count = LabKindPackages.of(parsed.kind()).templateCount(d, meta);
                templates.put(meta.get("id").asText(), new Template(meta.get("id").asText(), parsed.kind(), meta.path("title").asText(),
                        meta.path("summary").asText(), meta.path("stack").asText(""), count, d.estimatedMinutes() == null ? 0 : d.estimatedMinutes(), yaml));
            }
        } catch (IOException e) {
            throw new IllegalStateException("Cannot read the lab templates", e);
        }
    }

    public List<Template> all() {
        return List.copyOf(templates.values());
    }

    public Optional<Template> find(String id) {
        return Optional.ofNullable(templates.get(id));
    }
}
