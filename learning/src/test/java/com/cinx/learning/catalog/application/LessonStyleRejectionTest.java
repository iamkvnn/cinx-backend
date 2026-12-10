package com.cinx.learning.catalog.application;

import com.cinx.common.exception.BadRequestException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Each rule of the style contract refuses its own breach and names the field. */
class LessonStyleRejectionTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String REGION = "{\"role\":\"heading\",\"at\":{\"col\":1,\"row\":1,\"colSpan\":2,\"rowSpan\":1}}";
    private static final String DECOR = "{\"shape\":\"rect\",\"fill\":\"brand\",\"at\":{\"col\":1,\"row\":1,\"colSpan\":1,\"rowSpan\":1}}";

    private final LessonStyleChecker checker = new LessonStyleChecker();
    private ObjectNode base;

    @BeforeEach
    void setUp() throws IOException {
        base = (ObjectNode) JSON.readTree(Files.readString(Path.of("..", "contracts", "lesson-style", "examples", "default.json")));
        ObjectNode variants = JSON.createObjectNode();
        for (String kind : new String[]{"title", "bullets", "code", "compare", "takeaway"}) {
            variants.putArray(kind).add(json("{\"id\":\"v-" + kind + "\",\"name\":\"V\",\"regions\":[" + REGION
                    + "],\"decor\":[" + DECOR + "]}"));
        }
        ObjectNode set = base.putObject("layoutSet");
        set.put("id", "set").put("name", "Set");
        set.set("variants", variants);
        ObjectNode art = base.putObject("artDirection");
        art.put("concept", "Calm");
        art.set("motif", json("{\"nodes\":[[\"circle\",{\"cx\":1,\"cy\":1,\"r\":2,\"fill\":\"brand\"}]]}"));
    }

    @Test
    void theBuiltStyleIsAccepted() {
        assertThatCode(() -> checker.check(base)).doesNotThrowAnyException();
    }

    @Test
    void topLevelFieldsAreRequiredAndBounded() {
        refused(s -> s.put("version", 2), "version");
        refused(s -> s.put("family", "B"), "family");
        refused(s -> s.remove("palette"), "palette");
        refused(s -> s.put("corner", 2.0), "corner");
        refused(s -> s.remove("layouts"), "layouts");
        refused(s -> s.set("icons", JSON.createObjectNode()), "icons.enabled");
        assertThatThrownBy(() -> checker.check(null)).isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> checker.check(JSON.createArrayNode())).isInstanceOf(BadRequestException.class);
    }

    @Test
    void artDirectionAndItsMotifAreBounded() {
        refused(s -> object(s, "artDirection").set("avoid", read("[\"a\",\"b\",\"c\",\"d\"]")), "artDirection.avoid");
        refused(s -> motif(s).put("aspect", 3), "motif.aspect");
        refused(s -> motif(s).putArray("nodes"), "motif.nodes");
        refused(s -> node(s, "[\"circle\"]"), "pair");
        refused(s -> node(s, "[\"circle\",{\"bogus\":1}]"), "bogus");
        refused(s -> node(s, "[\"circle\",{\"r\":-1}]"), "of at least");
        refused(s -> node(s, "[\"circle\",{\"cx\":\"x\"}]"), "cx");
        refused(s -> node(s, "[\"circle\",{\"opacity\":2}]"), "between");
        refused(s -> node(s, "[\"circle\",{\"strokeWidth\":9}]"), "strokeWidth");
        refused(s -> node(s, "[\"path\",{\"d\":\"<script>\"}]"), "characters");
        refused(s -> node(s, "[\"polygon\",{\"points\":\"url()\"}]"), "points");
        refused(s -> node(s, "[\"rect\",{\"fill\":\"red\"}]"), "fill");
        refused(s -> node(s, "[\"rect\",{\"round\":1}]"), "true or false");
    }

    @Test
    void layoutSetsAndVariantsAreBounded() {
        refused(s -> object(s, "layoutSet").remove("variants"), "variants is required");
        refused(s -> object(s, "layoutSet").set("grid", json("{\"cols\":5,\"rows\":6}")), "grid.cols");
        refused(s -> object(s, "layoutSet").set("grid", json("{\"cols\":12,\"rows\":99}")), "grid.rows");
        refused(s -> object(object(s, "layoutSet"), "variants").putArray("title"), "must hold 1 to");
        refused(s -> ((ArrayNode) s.at("/layoutSet/variants/title")).addNull(), "must not be null");
        refused(s -> variant(s).put("id", "Bad Id"), ".id must match");
        refused(s -> variant(s).put("id", "slot-1"), "slot-N");
        refused(s -> variant(s).put("id", "v-bullets"), "used twice");
        refused(s -> variant(s).putArray("regions"), "regions must hold");
        refused(s -> {
            ObjectNode emphasised = json(REGION);
            emphasised.put("emphasis", "frame");
            variant(s).putArray("regions").add(emphasised).add(emphasised.deepCopy());
        }, "emphasis");
        refused(s -> ((ArrayNode) variant(s).get("regions")).addNull(), "must not be null");
        refused(s -> ((ArrayNode) variant(s).get("decor")).addNull(), "must not be null");
    }

    @Test
    void regionsMustSitOnTheGrid() {
        refused(s -> region(s).remove("at"), ".at is required");
        refused(s -> object(region(s), "at").remove("col"), ".col is required");
        refused(s -> object(region(s), "at").put("col", 0), "colSpan must be between");
        refused(s -> object(region(s), "at").put("row", 0), "rowSpan must be between");
        refused(s -> object(region(s), "at").put("col", 12), "runs past column");
        refused(s -> object(region(s), "at").put("row", 6).put("rowSpan", 2), "runs past row");
        refused(s -> region(s).put("rotate", 40), "rotate");
        refused(s -> region(s).set("items", json("{\"flow\":\"grid\",\"columns\":9}")), "items.columns");
    }

    @Test
    void decorShapesCarryWhatTheirKindNeeds() {
        refused(s -> decor(s).put("shape", "polygon"), "points is required");
        refused(s -> decor(s).put("shape", "path"), ".d is required");
        refused(s -> decor(s).put("shape", "polygon").put("points", "a,b"), "digits");
        refused(s -> decor(s).put("shape", "path").put("d", "url(x)"), "SVG path data");
        refused(s -> decor(s).put("opacity", 2), "opacity");
        refused(s -> decor(s).put("shape", "glyph"), "glyph is required");
        refused(s -> decor(s).put("shape", "glyph").set("glyph", json("{\"source\":\"literal\"}")), "glyph.text");
        refused(s -> decor(s).put("shape", "glyph").set("glyph", json("{\"source\":\"sceneNumber\",\"text\":\"\"}")), "1 to 3");
        refused(s -> decor(s).put("shape", "circle").set("pattern", json("{\"kind\":\"dots\"}")), "only for");
        refused(s -> decor(s).set("pattern", json("{\"kind\":\"dots\",\"scale\":9}")), "pattern.scale");
        refused(s -> {
            ObjectNode glyph = decor(s);
            glyph.put("shape", "glyph").set("glyph", json("{\"source\":\"sceneNumber\"}"));
            ArrayNode all = (ArrayNode) variant(s).get("decor");
            for (int i = 0; i < 3; i++) {
                all.add(glyph.deepCopy());
            }
        }, "glyph");
    }

    @Test
    void templatesAreBounded() {
        refused(s -> s.set("template", json("{\"templateId\":\"t\",\"aspect\":9}")), "template.aspect");
        refused(s -> s.set("template", json("{\"templateId\":\"t\",\"aspect\":1.7,\"layouts\":[]}")), "template.layouts");
    }

    private void refused(Consumer<ObjectNode> breach, String message) {
        ObjectNode style = base.deepCopy();
        breach.accept(style);
        assertThatThrownBy(() -> checker.check((JsonNode) style))
                .isInstanceOf(BadRequestException.class).hasMessageContaining(message);
    }

    private static ObjectNode object(JsonNode parent, String field) {
        return (ObjectNode) parent.get(field);
    }

    private static ObjectNode motif(ObjectNode style) {
        return object(object(style, "artDirection"), "motif");
    }

    private static void node(ObjectNode style, String pair) {
        motif(style).putArray("nodes").add(read(pair));
    }

    private static ObjectNode variant(ObjectNode style) {
        return (ObjectNode) style.at("/layoutSet/variants/title/0");
    }

    private static ObjectNode region(ObjectNode style) {
        return (ObjectNode) variant(style).at("/regions/0");
    }

    private static ObjectNode decor(ObjectNode style) {
        return (ObjectNode) variant(style).at("/decor/0");
    }

    private static JsonNode read(String text) {
        try {
            return JSON.readTree(text);
        } catch (IOException e) {
            throw new IllegalArgumentException(e);
        }
    }

    private static ObjectNode json(String text) {
        JsonNode node = read(text);
        return node.isObject() ? (ObjectNode) node : null;
    }
}
