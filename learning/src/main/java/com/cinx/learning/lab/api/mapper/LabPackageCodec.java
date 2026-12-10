package com.cinx.learning.lab.api.mapper;

import com.cinx.common.exception.BadRequestException;
import com.cinx.common.exception.ErrorCode;
import com.cinx.common.exception.FieldValidationError;
import com.cinx.learning.lab.api.dto.request.SaveLabDraftRequest;
import com.cinx.learning.lab.api.dto.response.LabAuthoringPayload;
import com.cinx.learning.lab.api.dto.response.LabAuthoringResponse;
import com.cinx.learning.lab.api.dto.response.LabEnvironmentAuthoringResponse;
import com.cinx.learning.lab.api.dto.response.LabProjectAuthoringResponse;
import com.cinx.learning.lab.api.kind.LabKindPackages;
import com.cinx.learning.lab.domain.LabKind;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import com.fasterxml.jackson.dataformat.yaml.YAMLGenerator;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The lab package (contracts/labs/cinx-lab-package.schema.json) as YAML: an export is the draft without its ids, hashes and
 * dates, field by field as the schema allows; an import is read back into the draft save's own request, so it goes through
 * the same validators and plan checks as a save (BR-LAB-37).
 */
@Component
public class LabPackageCodec {
    public static final String FORMAT = "cinx-lab-package";
    public static final int VERSION = 1;
    public static final int MAX_BYTES = 1024 * 1024;

    private static final Set<String> COMMON = Set.of("statement", "estimatedMinutes", "passScore", "maxSubmissions", "hints", "tutorEnabled");
    private static final Map<String, Set<String>> ITEMS = Map.of(
            "cases", Set.of("name", "input", "expected", "expectedLocked", "visible", "weight"),
            "steps", Set.of("title", "body", "checkScript", "solveScript", "hints"),
            "languages", Set.of("runtimeId", "starterCode", "starterEdited", "solutionCode"),
            "files", Set.of("path", "role", "solution", "starter", "starterEdited"));

    private final ObjectMapper json;
    private final ObjectMapper yaml;
    private final Clock clock;

    public LabPackageCodec(Clock clock) {
        this.clock = clock;
        this.json = new ObjectMapper().findAndRegisterModules().configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
        this.yaml = new ObjectMapper(new YAMLFactory().disable(YAMLGenerator.Feature.WRITE_DOC_START_MARKER)
                .enable(YAMLGenerator.Feature.MINIMIZE_QUOTES).enable(YAMLGenerator.Feature.LITERAL_BLOCK_STYLE))
                .findAndRegisterModules().configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
    }

    /** A package read back: its kind, the template block when it is one of cinx's, and the draft save it amounts to. */
    public record Parsed(LabKind kind, JsonNode template, SaveLabDraftRequest draft) {
    }

    public String export(LabAuthoringPayload payload) {
        LabKind kind = kindOf(payload);
        ObjectNode draft = json.valueToTree(switch (payload) {
            case LabEnvironmentAuthoringResponse e -> e.draft();
            case LabProjectAuthoringResponse p -> p.draft();
            case LabAuthoringResponse c -> c.draft();
            default -> throw new IllegalArgumentException("Unknown lab payload " + payload.getClass());
        });
        ObjectNode lab = json.createObjectNode();
        Set<String> allowed = new java.util.HashSet<>(COMMON);
        allowed.addAll(LabKindPackages.of(kind).fields());
        draft.fields().forEachRemaining(f -> {
            if (!allowed.contains(f.getKey()) || f.getValue().isNull()) {
                return;
            }
            lab.set(f.getKey(), ITEMS.containsKey(f.getKey()) ? only(f.getValue(), ITEMS.get(f.getKey())) : f.getValue());
        });
        LabKindPackages.of(kind).tidyExport(lab);
        ObjectNode root = json.createObjectNode();
        root.put("format", FORMAT);
        root.put("version", VERSION);
        root.put("kind", kind.name());
        root.put("exportedAt", Instant.now(clock).toString());
        root.set("lab", lab);
        try {
            return yaml.writeValueAsString(root);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Cannot write a lab package", e);
        }
    }

    public Parsed read(String text) {
        if (text == null || text.isBlank()) {
            throw invalid(List.of(error("package", "is empty")));
        }
        if (text.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > MAX_BYTES) {
            throw invalid(List.of(error("package", "is over 1 MB")));
        }
        JsonNode root;
        try {
            root = yaml.readTree(text);
        } catch (JsonProcessingException e) {
            throw invalid(List.of(error("package", "is not YAML: " + e.getOriginalMessage())));
        }
        List<FieldValidationError> errors = new ArrayList<>();
        if (root == null || !root.isObject()) {
            throw invalid(List.of(error("package", "is not a YAML mapping")));
        }
        if (!FORMAT.equals(root.path("format").asText())) {
            errors.add(error("format", "must be " + FORMAT));
        }
        if (root.path("version").asInt(-1) != VERSION) {
            errors.add(error("version", "must be " + VERSION));
        }
        LabKind kind = null;
        try {
            kind = LabKind.valueOf(root.path("kind").asText());
        } catch (IllegalArgumentException e) {
            errors.add(error("kind", "must be CODE, PROJECT or ENVIRONMENT"));
        }
        if (!root.path("lab").isObject()) {
            errors.add(error("lab", "is missing"));
        }
        if (!errors.isEmpty()) {
            throw invalid(errors);
        }
        ObjectNode lab = root.get("lab").deepCopy();
        lab.put("kind", kind.name());
        try {
            return new Parsed(kind, root.get("template"), json.treeToValue(lab, SaveLabDraftRequest.class));
        } catch (JsonProcessingException e) {
            throw invalid(List.of(error("lab", "does not fit the package format: " + e.getOriginalMessage())));
        }
    }

    public static LabKind kindOf(LabAuthoringPayload payload) {
        return payload instanceof LabEnvironmentAuthoringResponse ? LabKind.ENVIRONMENT
                : payload instanceof LabProjectAuthoringResponse ? LabKind.PROJECT : LabKind.CODE;
    }

    private JsonNode only(JsonNode list, Set<String> keys) {
        if (!list.isArray()) {
            return list;
        }
        ArrayNode out = json.createArrayNode();
        for (JsonNode item : list) {
            ObjectNode kept = json.createObjectNode();
            item.fields().forEachRemaining(f -> {
                if (keys.contains(f.getKey()) && !f.getValue().isNull()) {
                    kept.set(f.getKey(), f.getValue());
                }
            });
            out.add(kept);
        }
        return out;
    }

    private static FieldValidationError error(String field, String message) {
        return new FieldValidationError(field, message, null);
    }

    private static BadRequestException invalid(List<FieldValidationError> errors) {
        return new BadRequestException(ErrorCode.VALIDATION_FAILED, "The lab package is not valid", Map.of("errors", errors));
    }
}
