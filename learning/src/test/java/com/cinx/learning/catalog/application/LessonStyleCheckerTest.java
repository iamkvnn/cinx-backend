package com.cinx.learning.catalog.application;

import com.cinx.common.exception.BadRequestException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class LessonStyleCheckerTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Path EXAMPLES = Path.of("..", "contracts", "lesson-style", "examples");

    private final LessonStyleChecker checker = new LessonStyleChecker();

    private static ObjectNode example(String name) throws Exception {
        return (ObjectNode) JSON.readTree(Files.readString(EXAMPLES.resolve(name + ".json")));
    }

    private static Map<String, String> palette(JsonNode spec) {
        Map<String, String> map = new LinkedHashMap<>();
        spec.get("palette").fields().forEachRemaining(entry -> map.put(entry.getKey(), entry.getValue().asText()));
        return map;
    }

    @ParameterizedTest
    @ValueSource(strings = {"default", "ngan-ha", "nocturne", "cards-layout", "diagram-layout", "sheet-art", "diff-art"})
    void theExampleStylesPassAndStayExactlyAsTheyWere(String name) throws Exception {
        ObjectNode style = example(name);

        LessonStyleChecker.Result result = checker.check(style);

        assertThat(LessonStyleChecker.failingPairs(palette(result.spec()))).isEmpty();
        assertThat(result.adjusted()).isEmpty();
        assertThat(result.spec()).isEqualTo(style);
    }

    @Test
    void theClasspathDefaultIsTheContractExample() throws Exception {
        JsonNode bundled = JSON.readTree(getClass().getResourceAsStream("/lesson-style/default.json"));

        assertThat(bundled).isEqualTo(example("default"));
    }

    @Test
    void aBadPaletteIsRaisedUntilEveryPairReads() throws Exception {
        ObjectNode style = example("default");
        ObjectNode palette = (ObjectNode) style.get("palette");
        palette.put("ink", "#B0B0B0").put("muted", "#E0E0E0").put("brand", "#FFE08A").put("deep", "#F5E6A8")
                .put("soft", "#FFFFFF").put("accentInk", "#F59E0B").put("codeBg", "#EEEEEE").put("keyword", "#FFFFFF");

        LessonStyleChecker.Result result = checker.check(style);

        Map<String, String> fixed = palette(result.spec());
        assertThat(LessonStyleChecker.failingPairs(fixed)).isEmpty();
        assertThat(result.adjusted()).contains("ink", "muted", "brand", "deep", "accentInk", "codeBg");
        assertThat(LessonStyleChecker.contrast(fixed.get("ink"), fixed.get("bg"))).isGreaterThanOrEqualTo(4.5);
        assertThat(LessonStyleChecker.contrast("#FFFFFF", fixed.get("brand"))).isGreaterThanOrEqualTo(3.0);
        assertThat(LessonStyleChecker.contrast("#FFFFFF", fixed.get("deep"))).isGreaterThanOrEqualTo(4.5);
        // the hue of the text colour is kept: ink was a grey and stays a grey
        assertThat(fixed.get("ink")).matches("#([0-9A-F]{2})\\1\\1");
        // colours that already read are left alone
        assertThat(fixed.get("bg")).isEqualTo("#F4F8F7");
        assertThat(fixed.get("accent")).isEqualTo("#F59E0B");
    }

    @Test
    void theAdjustmentIsTheSameEveryTime() throws Exception {
        ObjectNode style = example("default");
        ((ObjectNode) style.get("palette")).put("ink", "#999999").put("brand", "#FFD54F");

        assertThat(checker.check(style).spec()).isEqualTo(checker.check(style).spec());
    }

    @Test
    void aTextColourThatCannotPassOnItsBackgroundMovesTheBackground() {
        Map<String, String> p = new LinkedHashMap<>();
        for (String key : new String[]{"bg", "ink", "muted", "brand", "deep", "soft", "accent", "accentInk", "surface", "line",
                "codeBg", "keyword", "string", "number"}) {
            p.put(key, "#808080");
        }

        Map<String, String> fixed = LessonStyleChecker.adjustPalette(p);

        assertThat(LessonStyleChecker.failingPairs(fixed)).isEmpty();
    }

    @Test
    void aBrandColourIsDarkenedUntilWhiteTextReadsOnIt() {
        String adjusted = LessonStyleChecker.adjustBrandColor("#FFE08A");

        assertThat(LessonStyleChecker.contrast("#FFFFFF", adjusted)).isGreaterThanOrEqualTo(3.0);
        assertThat(LessonStyleChecker.adjustBrandColor("#0F766E")).isEqualTo("#0F766E");
    }

    @Test
    void contrastFollowsTheWcagDefinition() {
        assertThat(LessonStyleChecker.contrast("#000000", "#FFFFFF")).isEqualTo(21.0, org.assertj.core.data.Offset.offset(0.001));
        assertThat(LessonStyleChecker.contrast("#777777", "#FFFFFF")).isEqualTo(4.48, org.assertj.core.data.Offset.offset(0.01));
    }

    @Test
    void aFieldTheSchemaDoesNotNameIsRefused() throws Exception {
        ObjectNode style = example("default");
        style.put("css", "body { display: none }");

        assertThatThrownBy(() -> checker.check(style)).isInstanceOf(BadRequestException.class).hasMessageContaining("css");
    }

    @Test
    void anUnknownFieldInsideThePaletteIsRefused() throws Exception {
        ObjectNode style = example("default");
        ((ObjectNode) style.get("palette")).put("glow", "#FFFFFF");

        assertThatThrownBy(() -> checker.check(style)).isInstanceOf(BadRequestException.class).hasMessageContaining("glow");
    }

    @Test
    void enumsRangesColoursAndCapsAreChecked() throws Exception {
        assertRefused(style -> style.put("font", "comic-sans"), "font");
        assertRefused(style -> style.put("corner", 2), "corner");
        assertRefused(style -> style.put("backdrop", "stars"), "backdrop");
        assertRefused(style -> style.put("family", "B"), "family");
        assertRefused(style -> style.put("version", 2), "version");
        assertRefused(style -> style.put("name", ""), "name");
        assertRefused(style -> style.put("name", "x".repeat(61)), "name");
        assertRefused(style -> ((ObjectNode) style.get("palette")).put("ink", "red"), "palette.ink");
        assertRefused(style -> ((ObjectNode) style.get("palette")).put("ink", "#12345"), "palette.ink");
        assertRefused(style -> ((ObjectNode) style.get("palette")).remove("keyword"), "palette.keyword");
        assertRefused(style -> ((ObjectNode) style.get("layouts")).put("code", "tower"), "layouts.code");
        assertRefused(style -> style.put("palette", "none"), "palette");
        assertRefused(style -> style.put("corner", "1"), "corner");
    }

    @Test
    void aTemplateIsCheckedLikeTheRest() throws Exception {
        ObjectNode style = example("default");
        ObjectNode template = JSON.createObjectNode().put("templateId", "t1").put("aspect", 1.778);
        template.putArray("layouts").addObject().put("index", 0).put("name", "Title").putArray("texts");
        ((ObjectNode) template.get("layouts").get(0)).putArray("shapes");
        template.putObject("mapping").put("title", 0).put("bullets", 0).put("code", 0).put("compare", 0).put("takeaway", 0);
        style.set("template", template);

        assertThat(checker.check(style).spec().get("template")).isEqualTo(template);

        ((ObjectNode) template.get("mapping")).put("code", -1);
        assertThatThrownBy(() -> checker.check(style)).isInstanceOf(BadRequestException.class).hasMessageContaining("mapping");
        ((ObjectNode) template.get("mapping")).put("code", 0);
        template.put("aspect", 5);
        assertThatThrownBy(() -> checker.check(style)).isInstanceOf(BadRequestException.class).hasMessageContaining("aspect");
        template.put("aspect", 1.5);
        ((ObjectNode) template.get("layouts").get(0)).putArray("texts").addObject().put("role", "script")
                .putObject("box").put("x", 0).put("y", 0).put("w", 1).put("h", 1);
        assertThatThrownBy(() -> checker.check(style)).isInstanceOf(BadRequestException.class).hasMessageContaining("role");
    }

    @Test
    void aStyleThatIsNotAnObjectIsRefused() {
        assertThatThrownBy(() -> checker.check(JSON.nullNode())).isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> checker.check(JSON.createArrayNode())).isInstanceOf(BadRequestException.class);
    }

    @Test
    void xuongMocPassesEveryPairIncludingMutedOnSoft() throws Exception {
        ObjectNode style = example("xuong-moc");

        LessonStyleChecker.Result result = checker.check(style);

        assertThat(result.adjusted()).isEmpty();
        assertThat(LessonStyleChecker.contrast(palette(result.spec()).get("muted"), palette(result.spec()).get("soft")))
                .isGreaterThanOrEqualTo(4.5);
    }

    @Test
    void theLayoutSetOfTheCardsExampleKeepsItsRegionsExactly() throws Exception {
        ObjectNode style = example("cards-layout");

        JsonNode saved = checker.check(style).spec();

        assertThat(saved.get("layoutSet")).isEqualTo(style.get("layoutSet"));
        assertThat(saved.get("layoutSet").get("variants").get("title")).isNotEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"bold", "cards", "diagram", "editorial", "family-a", "glow", "sheet", "magazine"})
    void everyReferenceLayoutSetIsAcceptedUnchanged(String name) throws Exception {
        ObjectNode style = example("default");
        style.set("layoutSet", JSON.readTree(Files.readString(EXAMPLES.resolve("..").resolve("layouts").resolve(name + ".json"))));
        style.set("icons", JSON.createObjectNode().put("enabled", false));

        JsonNode saved = checker.check(style).spec();

        assertThat(saved).isEqualTo(style);
    }

    @Test
    void aStyleWithoutLayoutSetOrIconsStillWorks() throws Exception {
        ObjectNode style = example("default");
        style.remove("layoutSet");
        style.remove("icons");

        assertThat(checker.check(style).spec()).isEqualTo(style);

        style.putNull("layoutSet");
        assertThat(checker.check(style).spec()).isEqualTo(style);
    }

    @Test
    void aCellOutsideThe12By6GridIsRefused() throws Exception {
        assertRefusedWith(cards -> cell(cards, "title", 0, "regions", 0).put("col", 12).put("colSpan", 2), "runs past column 12");
        assertRefusedWith(cards -> cell(cards, "title", 0, "regions", 0).put("row", 6).put("rowSpan", 2), "runs past row 6");
        assertRefusedWith(cards -> cell(cards, "title", 0, "regions", 0).put("col", 13), "col");
        assertRefusedWith(cards -> cell(cards, "title", 0, "regions", 0).put("rowSpan", 7), "row");
        assertRefusedWith(cards -> cell(cards, "bullets", 0, "regions", 0).put("colSpan", 0), "colSpan");
        assertRefusedWith(cards -> cell(cards, "code", 0, "regions", 0).remove("rowSpan"), "rowSpan is required");
        assertRefusedWith(cards -> {
            ((ObjectNode) variant(cards, "title", 0).get("decor").get(0)).put("bleed", false);
            cell(cards, "title", 0, "decor", 0).put("col", 11).put("colSpan", 3);
        }, "runs past column 12");
        // a cell that ends exactly on the last column and row is fine
        ObjectNode style = withLayoutSet();
        cell(style.get("layoutSet"), "title", 0, "regions", 0).put("col", 7).put("colSpan", 6).put("row", 4).put("rowSpan", 3);
        assertThat(checker.check(style).spec().get("layoutSet")).isEqualTo(style.get("layoutSet"));
    }

    @Test
    void aVariantIdMustBeWellFormedUniqueAndNotAFamilyAName() throws Exception {
        assertRefusedWith(cards -> variant(cards, "bullets", 0).put("id", variant(cards, "title", 0).get("id").asText()), "used twice");
        assertRefusedWith(cards -> variant(cards, "title", 0).put("id", "Bad_Id"), "id must match");
        assertRefusedWith(cards -> variant(cards, "title", 0).put("id", "a"), "id must match");
        assertRefusedWith(cards -> variant(cards, "title", 0).put("id", "split"), "family A");
    }

    @Test
    void aKindHoldsOneToSixVariantsAndAVariantAtMostTenRegionsAndEightDecor() throws Exception {
        assertRefusedWith(cards -> {
            ArrayNode list = (ArrayNode) cards.get("variants").get("code");
            while (list.size() < 7) {
                ObjectNode extra = list.get(0).deepCopy();
                extra.put("id", "extra-" + list.size());
                list.add(extra);
            }
        }, "layoutSet.variants.code must hold 1 to 6 variants");
        assertRefusedWith(cards -> ((ArrayNode) cards.get("variants").get("code")).removeAll(), "1 to 6 variants");
        assertRefusedWith(cards -> {
            ArrayNode regions = (ArrayNode) variant(cards, "title", 0).get("regions");
            while (regions.size() < 11) {
                regions.add(regions.get(0).deepCopy());
            }
        }, "1 to 10 regions");
        assertRefusedWith(cards -> {
            ArrayNode decor = variant(cards, "title", 0).putArray("decor");
            for (int i = 0; i < 9; i++) {
                decor.addObject().put("shape", "rect").put("fill", "soft").putObject("at").put("col", 1).put("row", 1).put("colSpan", 1).put("rowSpan", 1);
            }
        }, "at most 8 shapes");
    }

    @Test
    void unknownLayoutEnumsAndFieldsAreRefused() throws Exception {
        assertRefusedWith(cards -> region(cards).put("role", "script"), "role");
        assertRefusedWith(cards -> region(cards).put("step", "huge"), "step");
        assertRefusedWith(cards -> region(cards).put("surface", "glass"), "surface");
        assertRefusedWith(cards -> region(cards).put("tone", "neon"), "tone");
        assertRefusedWith(cards -> region(cards).put("align", "justify"), "align");
        assertRefusedWith(cards -> region(cards).put("onclick", "x()"), "onclick");
        assertRefusedWith(cards -> variant(cards, "title", 0).put("background", "accent"), "background");
        assertRefusedWith(cards -> ((ObjectNode) variant(cards, "title", 0).get("decor").get(0)).put("fill", "ink"), "fill");
        assertRefusedWith(cards -> ((ObjectNode) variant(cards, "title", 0).get("decor").get(0)).put("shape", "star"), "shape");
        assertRefusedWith(cards -> ((ObjectNode) variant(cards, "title", 0).get("decor").get(0)).put("opacity", 0.01), "opacity");
        assertRefusedWith(cards -> region(cards).putObject("items").put("flow", "masonry"), "items.flow");
        assertRefusedWith(cards -> region(cards).putObject("items").put("flow", "grid").put("columns", 5), "items.columns");
        assertRefusedWith(cards -> region(cards).putObject("items").put("flow", "grid").put("marker", "star"), "items.marker");
        assertRefusedWith(cards -> cards.put("name", ""), "layoutSet.name");
        assertRefusedWith(cards -> cards.remove("variants"), "variants");
    }

    @Test
    void iconsMustSayWhetherTheyAreEnabled() throws Exception {
        ObjectNode style = example("default");
        style.set("icons", JSON.createObjectNode());
        assertThatThrownBy(() -> checker.check(style)).isInstanceOf(BadRequestException.class).hasMessageContaining("icons.enabled");

        style.set("icons", JSON.createObjectNode().put("enabled", true).put("pack", "x"));
        assertThatThrownBy(() -> checker.check(style)).isInstanceOf(BadRequestException.class).hasMessageContaining("pack");

        style.set("icons", JSON.createObjectNode().put("enabled", true));
        assertThat(checker.check(style).spec().get("icons")).isEqualTo(style.get("icons"));
    }

    @Test
    void theTextPairsALayoutSetCanProduceAreRaisedForAPaletteThatFailsThem() throws Exception {
        ObjectNode style = withLayoutSet();
        // passes the old pairs (ink, muted and brand on bg and surface) but fails soft: a mid-tone tint
        ObjectNode palette = (ObjectNode) style.get("palette");
        palette.put("bg", "#FFFFFF").put("surface", "#FFFFFF").put("ink", "#1A1A1A").put("muted", "#6B6B6B")
                .put("brand", "#1D6F9A").put("deep", "#0B2F44").put("soft", "#7FB8D8");
        Map<String, String> before = palette(style);
        assertThat(LessonStyleChecker.failingPairs(before)).contains("muted/soft", "brand/soft");

        LessonStyleChecker.Result result = checker.check(style);

        Map<String, String> fixed = palette(result.spec());
        assertThat(LessonStyleChecker.failingPairs(fixed)).isEmpty();
        for (String[] pair : new String[][]{{"muted", "soft"}, {"brand", "soft"}, {"ink", "soft"}, {"muted", "surface"},
                {"brand", "surface"}, {"ink", "surface"}, {"muted", "bg"}, {"ink", "bg"}}) {
            assertThat(LessonStyleChecker.contrast(fixed.get(pair[0]), fixed.get(pair[1]))).as(pair[0] + " on " + pair[1])
                    .isGreaterThanOrEqualTo(4.5);
        }
        assertThat(result.adjusted()).isNotEmpty();
        assertThat(result.spec().get("layoutSet")).isEqualTo(style.get("layoutSet"));
    }

    @Test
    void anOwnPaletteOfAnyHexIsAcceptedNotOnlyPresets() throws Exception {
        ObjectNode style = example("cards-layout");
        ((ObjectNode) style.get("palette")).put("brand", "#7A1FA2").put("accent", "#00B8D4").put("soft", "#EBD9F5");

        LessonStyleChecker.Result result = checker.check(style);

        assertThat(LessonStyleChecker.failingPairs(palette(result.spec()))).isEmpty();
        assertThat(palette(result.spec()).get("accent")).isEqualTo("#00B8D4");
    }

    @Test
    void aLayoutV2StyleRoundTripsUnchangedWithItsGridLayersAndFreeShapes() throws Exception {
        ObjectNode style = example("diagram-layout");

        JsonNode saved = checker.check(style).spec();

        assertThat(saved).isEqualTo(style);
        assertThat(saved.get("layoutSet").get("grid").get("cols").asInt()).isEqualTo(24);
    }

    @Test
    void aCellMustFitTheGridTheSetDeclares() throws Exception {
        assertRefusedWith2(set -> cell(set, "title", 0, "regions", 0).put("col", 24).put("colSpan", 2), "runs past column 24");
        assertRefusedWith2(set -> cell(set, "title", 0, "regions", 0).put("row", 12).put("rowSpan", 2), "runs past row 12");
        assertRefusedWith2(set -> cell(set, "title", 0, "regions", 0).put("col", 25), "between 1 and 24");
        assertRefusedWith2(set -> ((ObjectNode) set.get("grid")).put("cols", 12).put("rows", 6), "between 1 and 12");
        assertRefusedWith2(set -> ((ObjectNode) set.get("grid")).put("cols", 16), "grid.cols");
        assertRefusedWith2(set -> ((ObjectNode) set.get("grid")).put("rows", 8), "grid.rows");
        assertRefusedWith2(set -> ((ObjectNode) set.get("grid")).remove("rows"), "grid.rows");
        // a 12 by 6 grid stated outright is the same as none
        ObjectNode legacy = example("cards-layout");
        ((ObjectNode) legacy.get("layoutSet")).putObject("grid").put("cols", 12).put("rows", 6);
        assertThat(checker.check(legacy).spec()).isEqualTo(legacy);
    }

    @Test
    void aBleedingDecorMayRunPastTheGridButAnythingElseMayNot() throws Exception {
        ObjectNode style = example("diagram-layout");
        ObjectNode decor = decor((ObjectNode) style.get("layoutSet"));
        decor.put("bleed", true).put("shape", "circle").putObject("at").put("col", 19).put("row", 8).put("colSpan", 8).put("rowSpan", 7);
        assertThat(checker.check(style).spec()).isEqualTo(style);

        assertRefusedWith2(set -> decor(set).put("bleed", false).put("shape", "circle").set("at",
                JSON.createObjectNode().put("col", 19).put("row", 8).put("colSpan", 8).put("rowSpan", 7)), "runs past column 24");
        assertRefusedWith2(set -> decor(set).put("bleed", true).put("shape", "circle").set("at",
                JSON.createObjectNode().put("col", 25).put("row", 1).put("colSpan", 2).put("rowSpan", 2)), "between 1 and 24");
    }

    @Test
    void aVariantIdNeverReadsAsASlot() throws Exception {
        assertRefusedWith2(set -> variant(set, "title", 0).put("id", "slot-2"), "slot-N");
        assertRefusedWith2(set -> variant(set, "title", 0).put("id", "slot-12"), "slot-N");
        ObjectNode style = example("diagram-layout");
        variant((ObjectNode) style.get("layoutSet"), "title", 0).put("id", "slot-machine");
        assertThat(checker.check(style).spec()).isEqualTo(style);
    }

    @Test
    void aKindOfSevenVariantsIsRefused() throws Exception {
        assertRefusedWith2(set -> {
            ArrayNode list = (ArrayNode) set.get("variants").get("bullets");
            while (list.size() < 7) {
                list.add(list.get(0).deepCopy());
                ((ObjectNode) list.get(list.size() - 1)).put("id", "extra-" + list.size());
            }
        }, "layoutSet.variants.bullets must hold 1 to 6 variants");
    }

    @Test
    void pathDataPointsGradientRotateLayerAndUseWhenAreChecked() throws Exception {
        assertRefusedWith2(set -> decor(set).put("shape", "path").put("d", "M 0 0 L 10 <script>"), ".d must be");
        assertRefusedWith2(set -> decor(set).put("shape", "path").put("d", "M0 0 ".repeat(130)), ".d must be");
        assertRefusedWith2(set -> decor(set).put("shape", "polygon").put("points", "0,0 50,x 10,90"), ".points must be");
        assertRefusedWith2(set -> decor(set).put("shape", "polygon").remove("points"), ".points is required for a polygon");
        assertRefusedWith2(set -> decor(set).put("shape", "path").remove("d"), ".d is required for a path");
        assertRefusedWith2(set -> decor(set).put("rotate", 46), ".rotate must be between -45 and 45");
        assertRefusedWith2(set -> decor(set).putObject("gradient").put("to", "ink"), "gradient.to");
        assertRefusedWith2(set -> decor(set).putObject("gradient").put("to", "bg").put("angle", 361), "gradient.angle");
        assertRefusedWith2(set -> region(set).put("rotate", 20), "rotate must be between -12 and 12");
        assertRefusedWith2(set -> region(set).put("layer", 6), "layer must be between 0 and 5");
        assertRefusedWith2(set -> region(set).put("layer", -1), "layer");
        assertRefusedWith2(set -> variant(set, "title", 0).put("useWhen", ""), "useWhen");
        assertRefusedWith2(set -> variant(set, "title", 0).put("useWhen", "x".repeat(121)), "useWhen");
        assertRefusedWith2(set -> region(set).put("role", "heading").putObject("items").put("flow", "grid").put("columns", 5), "items.columns");
        ObjectNode ok = example("diagram-layout");
        ObjectNode region = (ObjectNode) variant((ObjectNode) ok.get("layoutSet"), "title", 0).get("regions").get(0);
        region.put("rotate", -12).put("layer", 5);
        region.putObject("items").put("flow", "grid").put("columns", 4);
        ObjectNode decor = decor((ObjectNode) ok.get("layoutSet"));
        decor.put("shape", "path").put("d", "M0 0 C10,20 30,40 100,100 Z").put("rotate", 45);
        decor.putObject("gradient").put("to", "bg").put("angle", 360);
        assertThat(checker.check(ok).spec()).isEqualTo(ok);
    }

    @Test
    void theNewRolesAndShapesAreAccepted() throws Exception {
        ObjectNode style = example("diagram-layout");
        ObjectNode set = (ObjectNode) style.get("layoutSet");
        for (String role : new String[]{"illustration", "quote", "label"}) {
            region(set).put("role", role);
            assertThat(checker.check(style).spec()).isEqualTo(style);
        }
        decor(set).put("shape", "polygon").put("points", "0,0 100,0 50,100");
        assertThat(checker.check(style).spec()).isEqualTo(style);
        decor(set).put("shape", "path").put("d", "M0 100 L50 0 L100 100 Z");
        assertThat(checker.check(style).spec()).isEqualTo(style);
    }

    @Test
    void theArtDirectionIsCheckedLikeTheRest() throws Exception {
        assertRefusedArt(art -> art.remove("concept"), "artDirection.concept");
        assertRefusedArt(art -> art.put("concept", ""), "artDirection.concept");
        assertRefusedArt(art -> art.put("concept", "x".repeat(161)), "artDirection.concept");
        assertRefusedArt(art -> art.put("type", "x".repeat(161)), "artDirection.type");
        assertRefusedArt(art -> art.put("colour", "x".repeat(161)), "artDirection.colour");
        assertRefusedArt(art -> art.put("mood", "calm"), "mood");
        assertRefusedArt(art -> art.putArray("avoid").add("a").add("b").add("c").add("d"), "artDirection.avoid");
        assertRefusedArt(art -> art.putArray("avoid").add("x".repeat(81)), "artDirection.avoid");
        assertRefusedArt(art -> art.putArray("avoid").add(""), "artDirection.avoid");
        ObjectNode minimal = (ObjectNode) checker.check(example("sheet-art")).spec();
        minimal.set("artDirection", JSON.createObjectNode().put("concept", "A spreadsheet"));
        assertThat(checker.check(minimal).spec()).isEqualTo(minimal);
    }

    @Test
    void theMotifIsAnIllustrationOfPaletteRolesWithoutTextAndWithinTheNodeCeiling() throws Exception {
        assertRefusedArt(art -> motif(art).remove("nodes"), "artDirection.motif.nodes");
        assertRefusedArt(art -> motif(art).putArray("nodes"), "artDirection.motif.nodes");
        assertRefusedArt(art -> motif(art).put("extra", 1), "extra");
        assertRefusedArt(art -> motif(art).put("aspect", 2.6), "artDirection.motif.aspect");
        assertRefusedArt(art -> motif(art).put("idea", "x".repeat(121)), "artDirection.motif.idea");
        assertRefusedArt(art -> {
            ArrayNode nodes = (ArrayNode) motif(art).get("nodes");
            while (nodes.size() < 61) {
                nodes.add(nodes.get(0).deepCopy());
            }
        }, "1 to 60 nodes");
        assertRefusedArt(art -> ((ArrayNode) motif(art).get("nodes")).addArray().add("text").addObject().put("x", 1), "type must be one of");
        assertRefusedArt(art -> ((ArrayNode) motif(art).get("nodes")).addArray().add("circle").addObject().put("fill", "#FF0000"), ".fill must be one of");
        assertRefusedArt(art -> ((ArrayNode) motif(art).get("nodes")).addArray().add("circle").addObject().put("stroke", "bg"), ".stroke must be one of");
        assertRefusedArt(art -> ((ArrayNode) motif(art).get("nodes")).addArray().add("circle").addObject().put("href", "x"), "not a field of a motif node");
        assertRefusedArt(art -> ((ArrayNode) motif(art).get("nodes")).addArray().add("circle").addObject().put("r", -1), ".r must be a number");
        assertRefusedArt(art -> ((ArrayNode) motif(art).get("nodes")).addArray().add("circle").addObject().put("cx", "5"), ".cx must be a number");
        assertRefusedArt(art -> ((ArrayNode) motif(art).get("nodes")).addArray().add("line").addObject().put("strokeWidth", 7), ".strokeWidth");
        assertRefusedArt(art -> ((ArrayNode) motif(art).get("nodes")).addArray().add("line").addObject().put("opacity", 0.05), ".opacity");
        assertRefusedArt(art -> ((ArrayNode) motif(art).get("nodes")).addArray().add("path").addObject().put("d", "M0 0 <script>"), ".d must be");
        assertRefusedArt(art -> ((ArrayNode) motif(art).get("nodes")).addArray().add("polygon").addObject().put("points", "0,0 x,1"), ".points must be");
        assertRefusedArt(art -> ((ArrayNode) motif(art).get("nodes")).addArray().add("rect").addObject().put("round", "yes"), ".round must be");
        assertRefusedArt(art -> ((ArrayNode) motif(art).get("nodes")).addArray().add("rect"), "[type, attributes] pair");
        assertRefusedArt(art -> ((ArrayNode) motif(art).get("nodes")).add("circle"), "[type, attributes] pair");
    }

    @Test
    void aGlyphNeedsItsDataAndALiteralNeedsOneToThreeCharacters() throws Exception {
        assertRefusedWith2(set -> decor(set).put("shape", "glyph"), ".glyph is required for a glyph");
        assertRefusedWith2(set -> decor(set).put("shape", "glyph").putObject("glyph").put("source", "page"), "glyph.source");
        assertRefusedWith2(set -> decor(set).put("shape", "glyph").putObject("glyph").put("source", "literal"), "glyph.text");
        assertRefusedWith2(set -> decor(set).put("shape", "glyph").putObject("glyph").put("source", "literal").put("text", "ABCD"), "glyph.text");
        assertRefusedWith2(set -> decor(set).put("shape", "glyph").putObject("glyph").put("source", "literal").put("text", ""), "glyph.text");
        assertRefusedWith2(set -> decor(set).put("shape", "glyph").putObject("glyph").put("source", "sceneNumber").put("extra", 1), "extra");
        assertRefusedWith2(set -> decor(set).put("shape", "glyph").remove("fill"), ".fill");
        ObjectNode ok = example("diagram-layout");
        for (String source : new String[]{"sceneNumber", "headingWord"}) {
            ObjectNode decor = decor((ObjectNode) ok.get("layoutSet"));
            decor.put("shape", "glyph").putObject("glyph").put("source", source);
            assertThat(checker.check(ok).spec()).isEqualTo(ok);
        }
        decor((ObjectNode) ok.get("layoutSet")).putObject("glyph").put("source", "literal").put("text", "A1");
        assertThat(checker.check(ok).spec()).isEqualTo(ok);
    }

    @Test
    void aMotifDecorMayOmitItsFillButAnyOtherDecorNeedsOne() throws Exception {
        assertRefusedWith2(set -> decor(set).put("shape", "circle").remove("fill"), ".fill must be one of");
        assertRefusedWith2(set -> decor(set).put("shape", "motif").put("fill", "ink"), ".fill must be one of");
        ObjectNode ok = example("diagram-layout");
        ObjectNode decor = decor((ObjectNode) ok.get("layoutSet"));
        decor.put("shape", "motif").remove("fill");
        assertThat(checker.check(ok).spec()).isEqualTo(ok);
    }

    @Test
    void aPatternIsOnlyForARectBandOrPolygonWithAKnownKindAndScale() throws Exception {
        assertRefusedWith2(set -> decor(set).putObject("pattern").put("kind", "waves"), "pattern.kind");
        assertRefusedWith2(set -> decor(set).putObject("pattern").put("kind", "grid").put("scale", 0), "pattern.scale");
        assertRefusedWith2(set -> decor(set).putObject("pattern").put("kind", "grid").put("scale", 5), "pattern.scale");
        assertRefusedWith2(set -> decor(set).putObject("pattern").put("kind", "grid").put("extra", 1), "extra");
        assertRefusedWith2(set -> decor(set).put("shape", "circle").putObject("pattern").put("kind", "dots"), "pattern is only for");
        assertRefusedWith2(set -> decor(set).put("shape", "path").put("d", "M0 0 L9 9").putObject("pattern").put("kind", "dots"), "pattern is only for");
        assertRefusedWith2(set -> decor(set).put("shape", "line").putObject("pattern").put("kind", "dots"), "pattern is only for");
        ObjectNode ok = example("diagram-layout");
        ObjectNode decor = decor((ObjectNode) ok.get("layoutSet"));
        for (String shape : new String[]{"rect", "band"}) {
            decor.put("shape", shape).putObject("pattern").put("kind", "stripes");
            assertThat(checker.check(ok).spec()).isEqualTo(ok);
        }
        decor.put("shape", "polygon").put("points", "0,0 100,0 50,100").putObject("pattern").put("kind", "diagonal").put("scale", 4);
        assertThat(checker.check(ok).spec()).isEqualTo(ok);
    }

    @Test
    void anEmphasisIsOneOfThreeAndOnlyOneRegionOfAVariantHasIt() throws Exception {
        assertRefusedWith2(set -> region(set).put("emphasis", "glow"), ".emphasis must be one of");
        assertRefusedWith2(set -> {
            ArrayNode regions = (ArrayNode) variant(set, "title", 0).get("regions");
            ((ObjectNode) regions.get(0)).put("emphasis", "frame");
            ((ObjectNode) regions.get(1)).put("emphasis", "underline");
        }, "at most one region");
        ObjectNode ok = example("diagram-layout");
        for (String emphasis : new String[]{"frame", "selected", "underline"}) {
            region((ObjectNode) ok.get("layoutSet")).put("emphasis", emphasis);
            assertThat(checker.check(ok).spec()).isEqualTo(ok);
        }
    }

    @Test
    void aVariantHoldsAtMostOneGlyphAndTwoMotifShapes() throws Exception {
        assertRefusedWith2(set -> {
            ArrayNode decor = (ArrayNode) variant(set, "title", 0).putArray("decor");
            for (int i = 0; i < 2; i++) {
                ObjectNode glyph = decor.addObject().put("shape", "glyph").put("fill", "soft");
                glyph.putObject("glyph").put("source", "sceneNumber");
                glyph.putObject("at").put("col", 1).put("row", 1).put("colSpan", 4).put("rowSpan", 2);
            }
        }, "at most 1 glyph");
        assertRefusedWith2(set -> {
            ArrayNode decor = (ArrayNode) variant(set, "title", 0).putArray("decor");
            for (int i = 0; i < 3; i++) {
                decor.addObject().put("shape", "motif").putObject("at").put("col", 1).put("row", 1).put("colSpan", 4).put("rowSpan", 2);
            }
        }, "at most 2 motif");
        ObjectNode ok = example("diagram-layout");
        ArrayNode decor = (ArrayNode) variant((ObjectNode) ok.get("layoutSet"), "title", 0).putArray("decor");
        for (int i = 0; i < 2; i++) {
            decor.addObject().put("shape", "motif").putObject("at").put("col", 1).put("row", 1).put("colSpan", 4).put("rowSpan", 2);
        }
        assertThat(checker.check(ok).spec()).isEqualTo(ok);
    }

    @Test
    void theComponentsOfAnArtDirectionAreOptionalAndEachIdIsChecked() throws Exception {
        ObjectNode style = example("diff-art");
        assertThat(style.get("artDirection").get("components")).isNotNull();

        for (String part : new String[]{"frame", "code", "card", "list", "heading"}) {
            ObjectNode partial = example("diff-art");
            ObjectNode components = JSON.createObjectNode().put(part, ((ObjectNode) style.get("artDirection").get("components")).get(part).asText());
            ((ObjectNode) partial.get("artDirection")).set("components", components);
            assertThat(checker.check(partial).spec()).isEqualTo(partial);
            assertRefusedComponents(parts -> parts.put(part, "zigzag"), "artDirection.components." + part + " must be one of");
        }
        assertRefusedComponents(parts -> parts.put("code", "terminal2"), "[card, numbered, paper, slab, terminal]");
        assertRefusedComponents(parts -> parts.put("shadow", "soft"), "shadow");
        assertRefusedComponents(parts -> parts.put("frame", 3), "frame");
        ObjectNode none = example("diff-art");
        ((ObjectNode) none.get("artDirection")).set("components", JSON.createObjectNode());
        assertThat(checker.check(none).spec()).isEqualTo(none);
    }

    @Test
    void thePaperBackdropIsAccepted() throws Exception {
        ObjectNode style = example("default");
        style.put("backdrop", "paper");

        assertThat(checker.check(style).spec()).isEqualTo(style);
    }

    @Test
    void theComponentIdsHereAreTheIdsOfComponentsJson() throws Exception {
        JsonNode contract = JSON.readTree(Files.readString(EXAMPLES.resolveSibling("components.json")));
        Map<String, Set<String>> mine = Map.of("frame", LessonStyleChecker.FRAME_COMPONENTS, "code", LessonStyleChecker.CODE_COMPONENTS,
                "card", LessonStyleChecker.CARD_COMPONENTS, "list", LessonStyleChecker.LIST_COMPONENTS,
                "heading", LessonStyleChecker.HEADING_COMPONENTS);

        mine.forEach((part, ids) -> {
            Set<String> inFile = new HashSet<>();
            contract.get(part).get("styles").forEach(style -> inFile.add(style.get("id").asText()));
            assertThat(ids).as(part).isEqualTo(inFile);
        });
        Set<String> backdrops = new HashSet<>();
        contract.get("background").get("styles").forEach(style -> backdrops.add(style.get("id").asText()));
        for (String id : backdrops) {
            ObjectNode style = example("default");
            style.put("backdrop", id);
            assertThat(checker.check(style).spec()).as("backdrop " + id).isEqualTo(style);
        }
    }

    @Test
    void paperCodeAsksBrandToReadOnThePageAtBodySize() throws Exception {
        ObjectNode style = example("default");
        ObjectNode palette = (ObjectNode) style.get("palette");
        // brand reads on surface and soft at 4.5 and on the page at 3.0, but not on a darker page at 4.5
        palette.put("bg", "#E0DCD0").put("muted", "#4A5856");
        LessonStyleChecker.Result plain = checker.check(style);
        assertThat(plain.adjusted()).doesNotContain("brand");
        assertThat(LessonStyleChecker.contrast(palette(plain.spec()).get("brand"), "#E0DCD0")).isLessThan(4.5);

        ((ObjectNode) style).putObject("artDirection").put("concept", "Printed code").putObject("components").put("code", "paper");
        LessonStyleChecker.Result paper = checker.check(style);

        Map<String, String> fixed = palette(paper.spec());
        assertThat(paper.adjusted()).contains("brand");
        assertThat(LessonStyleChecker.contrast(fixed.get("brand"), fixed.get("bg"))).isGreaterThanOrEqualTo(4.5);
        assertThat(LessonStyleChecker.contrast(fixed.get("muted"), fixed.get("bg"))).isGreaterThanOrEqualTo(4.5);
        assertThat(LessonStyleChecker.contrast(fixed.get("ink"), fixed.get("bg"))).isGreaterThanOrEqualTo(4.5);
    }

    @ParameterizedTest
    @CsvSource({"frame,tab", "heading,number"})
    void smallWhiteTextOnTheBrandAsksForBodySizeContrast(String part, String id) throws Exception {
        ObjectNode style = example("nocturne");
        assertThat(LessonStyleChecker.contrast("#FFFFFF", palette(style).get("brand"))).isLessThan(4.5);
        assertThat(checker.check(style).adjusted()).isEmpty();

        style.putObject("artDirection").put("concept", "A tabbed report").putObject("components").put(part, id);
        LessonStyleChecker.Result result = checker.check(style);

        assertThat(result.adjusted()).contains("brand");
        assertThat(LessonStyleChecker.contrast("#FFFFFF", palette(result.spec()).get("brand"))).isGreaterThanOrEqualTo(4.5);
    }

    @Test
    void aTabCardPutsNoTextOnTheBrandSoItAsksForNothingMore() throws Exception {
        ObjectNode style = example("nocturne");
        style.putObject("artDirection").put("concept", "Index cards").putObject("components").put("card", "tab");

        assertThat(checker.check(style).adjusted()).isEmpty();
    }

    private void assertRefusedComponents(java.util.function.Consumer<ObjectNode> change, String message) throws Exception {
        ObjectNode style = example("diff-art");
        change.accept((ObjectNode) style.get("artDirection").get("components"));
        assertThatThrownBy(() -> checker.check(style)).as(message).isInstanceOf(BadRequestException.class)
                .hasMessageContaining(message);
    }

    private static ObjectNode motif(ObjectNode art) {
        return (ObjectNode) art.get("motif");
    }

    private void assertRefusedArt(java.util.function.Consumer<ObjectNode> change, String message) throws Exception {
        ObjectNode style = example("sheet-art");
        change.accept((ObjectNode) style.get("artDirection"));
        assertThatThrownBy(() -> checker.check(style)).as(message).isInstanceOf(BadRequestException.class)
                .hasMessageContaining(message);
    }

    private static ObjectNode decor(ObjectNode set) {
        ObjectNode variant = variant(set, "title", 0);
        if (!variant.has("decor") || variant.get("decor").isEmpty()) {
            variant.putArray("decor").addObject().put("shape", "rect").put("fill", "soft")
                    .putObject("at").put("col", 1).put("row", 1).put("colSpan", 4).put("rowSpan", 2);
        }
        return (ObjectNode) variant.get("decor").get(0);
    }

    private void assertRefusedWith2(java.util.function.Consumer<ObjectNode> change, String message) throws Exception {
        ObjectNode style = example("diagram-layout");
        change.accept((ObjectNode) style.get("layoutSet"));
        assertThatThrownBy(() -> checker.check(style)).as(message).isInstanceOf(BadRequestException.class)
                .hasMessageContaining(message);
    }

    private static ObjectNode withLayoutSet() throws Exception {
        return example("cards-layout");
    }

    private static ObjectNode variant(ObjectNode set, String kind, int at) {
        return (ObjectNode) set.get("variants").get(kind).get(at);
    }

    private static ObjectNode region(ObjectNode set) {
        return (ObjectNode) variant(set, "title", 0).get("regions").get(0);
    }

    private static ObjectNode cell(JsonNode set, String kind, int variant, String list, int at) {
        return (ObjectNode) set.get("variants").get(kind).get(variant).get(list).get(at).get("at");
    }

    private void assertRefusedWith(java.util.function.Consumer<ObjectNode> change, String message) throws Exception {
        ObjectNode style = example("cards-layout");
        change.accept((ObjectNode) style.get("layoutSet"));
        assertThatThrownBy(() -> checker.check(style)).as(message).isInstanceOf(BadRequestException.class)
                .hasMessageContaining(message);
    }

    private void assertRefused(java.util.function.Consumer<ObjectNode> change, String field) throws Exception {
        ObjectNode style = example("default");
        change.accept(style);
        assertThatThrownBy(() -> checker.check(style)).as(field).isInstanceOf(BadRequestException.class).hasMessageContaining(field);
    }
}
