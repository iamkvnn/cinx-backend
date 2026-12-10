package com.cinx.learning.catalog.application;

import com.cinx.common.exception.BadRequestException;
import com.cinx.common.exception.ErrorCode;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/**
 * Validates a lesson style against the contract schema and raises every colour pair to WCAG 2.2 AA (BR-AIS-06, BR-AIS-07).
 * The adjustment is deterministic: a text colour moves in lightness, keeping its hue, to the nearest shade that passes; a
 * background moves only when its text colour is fixed (white on the brand) or no shade of the text can pass.
 */
@Component
public class LessonStyleChecker {
    private static final ObjectMapper STRICT = JsonMapper.builder()
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
            .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
            .build();
    private static final Pattern HEX = Pattern.compile("^#[0-9A-Fa-f]{6}$");
    private static final Set<String> FONTS = Set.of("jakarta", "bevietnam", "noto-sans", "noto-serif");
    private static final Set<String> BACKDROPS = Set.of("dots", "grid", "glow", "paper", "none");
    /** The ids of `contracts/lesson-style/components.json`, per part; a test keeps these equal to that file. */
    static final Set<String> FRAME_COMPONENTS = Set.of("classic", "ledger", "margin", "tab", "minimal");
    static final Set<String> CODE_COMPONENTS = Set.of("card", "terminal", "numbered", "paper", "slab");
    static final Set<String> CARD_COMPONENTS = Set.of("soft", "flat", "outline", "offset", "tab");
    static final Set<String> LIST_COMPONENTS = Set.of("plain", "numerals", "dash", "check", "rows");
    static final Set<String> HEADING_COMPONENTS = Set.of("plain", "underline", "bar", "kicker", "number");
    private static final Set<String> TITLE = Set.of("split", "centred");
    private static final Set<String> BULLETS = Set.of("list", "spotlight");
    private static final Set<String> CODE = Set.of("wide", "beside");
    private static final Set<String> COMPARE = Set.of("columns", "table");
    private static final Set<String> TAKEAWAY = Set.of("card", "tiles");
    private static final Set<String> TEXT_ROLES = Set.of("title", "subtitle", "body", "footer", "slideNumber");
    private static final Set<String> SHAPES = Set.of("rect", "roundRect", "ellipse", "line", "image");
    private static final Set<String> ALIGNS = Set.of("left", "center", "right");
    private static final Set<String> SURFACES = Set.of("none", "card", "tint", "outline", "brand", "deep", "accent");
    private static final Set<String> REGION_ROLES = Set.of("heading", "subtitle", "lines", "code", "notice", "columns", "logo", "illustration", "quote",
            "label");
    private static final Set<String> STEPS = Set.of("display", "h1", "h2", "body", "caption");
    private static final Set<String> BOX_ALIGNS = Set.of("start", "center", "end");
    private static final Set<String> TONES = Set.of("default", "brand", "muted");
    private static final Set<String> FLOWS = Set.of("stack", "grid");
    private static final Set<String> MARKERS = Set.of("none", "number", "dot", "icon");
    private static final Set<String> GAPS = Set.of("tight", "normal", "loose");
    private static final Set<String> PAGE_BACKGROUNDS = Set.of("bg", "surface", "soft", "brand", "deep");
    private static final Set<String> DECOR_SHAPES = Set.of("rect", "circle", "line", "band", "polygon", "path", "glyph", "motif");
    private static final Set<String> PATTERN_SHAPES = Set.of("rect", "band", "polygon");
    private static final Set<String> PATTERN_KINDS = Set.of("grid", "dots", "stripes", "diagonal");
    private static final Set<String> GLYPH_SOURCES = Set.of("sceneNumber", "headingWord", "literal");
    private static final Set<String> EMPHASES = Set.of("frame", "selected", "underline");
    private static final Set<String> MOTIF_NODES = Set.of("path", "circle", "rect", "line", "polyline", "polygon", "ellipse");
    private static final Set<String> MOTIF_COLOURS = Set.of("none", "brand", "accent", "soft", "deep", "surface", "line", "ink", "muted");
    private static final Set<String> MOTIF_NUMBERS = Set.of("cx", "cy", "r", "rx", "ry", "x", "y", "width", "height", "x1", "y1", "x2", "y2");
    private static final Set<String> MOTIF_NON_NEGATIVE = Set.of("r", "rx", "ry", "width", "height");
    private static final Pattern MOTIF_POINTS = Pattern.compile("^[0-9. ,\\-]+$");
    private static final Set<String> DECOR_FILLS = Set.of("brand", "accent", "soft", "line", "deep", "surface");
    private static final Set<String> GRADIENT_ENDS = Set.of("brand", "accent", "soft", "line", "deep", "surface", "bg");
    private static final Set<Integer> GRID_COLS = Set.of(12, 24);
    private static final Set<Integer> GRID_ROWS = Set.of(6, 12);
    private static final Pattern POINTS = Pattern.compile("^[0-9. ,]+$");
    private static final Pattern PATH_DATA = Pattern.compile("^[MLHVCSQTAZmlhvcsqtaz0-9 ,.\\-]+$");
    /** `slot-N` names the n-th variant of a kind in a scene; a variant id of that shape would be ambiguous. */
    private static final Pattern SLOT_NAME = Pattern.compile("^slot-[0-9]+$");
    private static final int MAX_VARIANTS = 6;
    private static final int MAX_REGIONS = 10;
    private static final int MAX_DECOR = 8;
    /** `layout-metrics.json` › `motif.maxNodes`, `motif.perPage` and `glyph.perPage`. */
    private static final int MOTIF_MAX_NODES = 60;
    private static final int MOTIF_PER_PAGE = 2;
    private static final int GLYPH_PER_PAGE = 1;
    /** The names of family A's ten variants; a variant of a layout set never takes one (schema `layoutVariant.id`). */
    private static final Set<String> FAMILY_A = Set.of("split", "centred", "list", "spotlight", "wide", "beside", "columns", "table",
            "card", "tiles");
    private static final Pattern VARIANT_ID = Pattern.compile("^[a-z][a-z0-9-]{1,30}$");
    private static final int SCHEMA_COLUMNS = 24;
    private static final int SCHEMA_ROWS = 12;
    private static final int LEGACY_COLUMNS = 12;
    private static final int LEGACY_ROWS = 6;
    private static final String WHITE = "#FFFFFF";
    private static final String CODE_TEXT = "#E8EEF0";
    private static final double STEP = 0.005;
    private static final int ROUNDS = 6;
    /** The order the colours are settled in; a background that must move is settled by its pair's own fix. */
    private static final List<String> ORDER =
            List.of("codeBg", "brand", "deep", "ink", "muted", "accentInk", "keyword", "string", "number");

    /** The style as it should be stored, and the palette keys that were changed to make it readable. */
    public record Result(ObjectNode spec, List<String> adjusted) {
    }

    /**
     * Pairs a course's components add to the palette's own (BR-AIS-07): paper code is body-size text on the page, and the
     * tab frame and the number heading set small white text on the brand.
     */
    private record Extras(boolean paperCode, boolean whiteOnBrand) {
        static final Extras NONE = new Extras(false, false);

        static Extras of(LessonStyleSpec spec) {
            LessonStyleSpec.Components c = spec.artDirection() == null ? null : spec.artDirection().components();
            return c == null ? NONE : new Extras("paper".equals(c.code()), "tab".equals(c.frame()) || "number".equals(c.heading()));
        }
    }

    private record Constraint(String fg, String bg, double min) {
        boolean fixedFg() {
            return fg.startsWith("#");
        }
    }

    /** Binds, validates and adjusts; a style the schema refuses is a 400 naming the field. */
    public Result check(JsonNode raw) {
        if (raw == null || !raw.isObject()) {
            throw invalid("style must be an object");
        }
        LessonStyleSpec spec;
        try {
            spec = STRICT.treeToValue(raw, LessonStyleSpec.class);
        } catch (JsonProcessingException | IllegalArgumentException e) {
            throw invalid(describe(e));
        }
        validate(spec);
        Map<String, String> palette = paletteOf(spec.palette());
        Map<String, String> adjusted = adjustPalette(palette, Extras.of(spec));
        ObjectNode out = raw.deepCopy();
        List<String> changed = new ArrayList<>();
        ObjectNode node = (ObjectNode) out.get("palette");
        adjusted.forEach((key, value) -> {
            if (!value.equals(palette.get(key))) {
                node.put(key, value);
                changed.add(key);
            }
        });
        return new Result(out, changed);
    }

    /** Brand colour of a kit: white text must read on it at the large-text minimum of 3.0. */
    public static String adjustBrandColor(String hex) {
        Predicate<String> ok = candidate -> contrast(WHITE, candidate) >= 3.0;
        if (ok.test(hex)) {
            return hex;
        }
        String found = nearestPassing(hex, ok);
        return found == null ? hex : found;
    }

    /** The palette with every pair raised to its minimum; a colour that already passes keeps its exact text. */
    public static Map<String, String> adjustPalette(Map<String, String> input) {
        return adjustPalette(input, Extras.NONE);
    }

    private static Map<String, String> adjustPalette(Map<String, String> input, Extras extras) {
        Map<String, String> p = new LinkedHashMap<>(input);
        for (int round = 0; round < ROUNDS; round++) {
            Map<String, String> before = new LinkedHashMap<>(p);
            for (String key : ORDER) {
                settle(p, key, extras);
            }
            // a pair no shade of its text could fix: move its background instead
            for (Constraint c : constraints(p, extras)) {
                if (!passes(p, c) && !c.bg().startsWith("#")) {
                    moveBackground(p, c);
                }
            }
            if (before.equals(p)) {
                break;
            }
        }
        return p;
    }

    /** The pairs that are still under their minimum, as "fg/bg"; empty when the palette is readable. */
    public static List<String> failingPairs(Map<String, String> p) {
        return failingPairs(p, Extras.NONE);
    }

    private static List<String> failingPairs(Map<String, String> p, Extras extras) {
        return constraints(p, extras).stream().filter(c -> !passes(p, c)).map(c -> c.fg() + "/" + c.bg()).toList();
    }

    public static double contrast(String a, String b) {
        double la = luminance(a);
        double lb = luminance(b);
        return (Math.max(la, lb) + 0.05) / (Math.min(la, lb) + 0.05);
    }

    public static double luminance(String hex) {
        int rgb = Integer.parseInt(hex.substring(1), 16);
        return 0.2126 * linear((rgb >> 16) & 0xFF) + 0.7152 * linear((rgb >> 8) & 0xFF) + 0.0722 * linear(rgb & 0xFF);
    }

    /** A background that white text reads on better than black text: the web draws its tinted chips in light ink there. */
    public static boolean isDark(String hex) {
        return luminance(hex) < 0.179;
    }

    private static double linear(int channel) {
        double c = channel / 255.0;
        return c <= 0.04045 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4);
    }

    private static List<Constraint> constraints(Map<String, String> p, Extras extras) {
        List<Constraint> list = new ArrayList<>();
        list.add(new Constraint("ink", "bg", 4.5));
        list.add(new Constraint("ink", "surface", 4.5));
        list.add(new Constraint("muted", "bg", 4.5));
        list.add(new Constraint("muted", "surface", 4.5));
        list.add(new Constraint("brand", "bg", 3.0));
        list.add(new Constraint(WHITE, "brand", 3.0));
        list.add(new Constraint(WHITE, "deep", 4.5));
        // the text colour of a region follows from its surface (schema `$defs.surface`); a tone swaps ink for brand or muted
        list.add(new Constraint("ink", "soft", 4.5));
        list.add(new Constraint("muted", "soft", 4.5));
        list.add(new Constraint("brand", "surface", 4.5));
        list.add(new Constraint("brand", "soft", 4.5));
        if (!isDark(p.get("bg"))) {
            list.add(new Constraint("deep", "soft", 4.5));
        }
        list.add(new Constraint("accentInk", "accent", 4.5));
        list.add(new Constraint(CODE_TEXT, "codeBg", 4.5));
        list.add(new Constraint("keyword", "codeBg", 4.5));
        list.add(new Constraint("string", "codeBg", 4.5));
        list.add(new Constraint("number", "codeBg", 4.5));
        if (extras.paperCode()) {
            list.add(new Constraint("brand", "bg", 4.5));
            list.add(new Constraint("muted", "bg", 4.5));
        }
        if (extras.whiteOnBrand()) {
            list.add(new Constraint(WHITE, "brand", 4.5));
        }
        return list;
    }

    private static boolean passes(Map<String, String> p, Constraint c) {
        return contrast(resolve(p, c.fg()), resolve(p, c.bg())) >= c.min();
    }

    private static String resolve(Map<String, String> p, String ref) {
        return ref.startsWith("#") ? ref : p.get(ref);
    }

    /** The constraints that decide where {@code key} may sit: as text, or as the background of a fixed text colour. */
    private static boolean owns(Constraint c, String key) {
        return c.fg().equals(key) || (c.fixedFg() && c.bg().equals(key));
    }

    private static void settle(Map<String, String> p, String key, Extras extras) {
        if (constraints(p, extras).stream().filter(c -> owns(c, key)).allMatch(c -> passes(p, c))) {
            return;
        }
        String current = p.get(key);
        String found = nearestPassing(current, candidate -> {
            Map<String, String> trial = new LinkedHashMap<>(p);
            trial.put(key, candidate);
            return constraints(trial, extras).stream().filter(c -> owns(c, key)).allMatch(c -> passes(trial, c));
        });
        if (found != null) {
            p.put(key, found);
            return;
        }
        // no shade satisfies every pair: keep white readable on it, then move the backgrounds of its other pairs
        List<Constraint> fixed = constraints(p, extras).stream().filter(c -> c.fixedFg() && c.bg().equals(key)).toList();
        if (!fixed.isEmpty()) {
            String shade = nearestPassing(current, candidate -> {
                Map<String, String> trial = new LinkedHashMap<>(p);
                trial.put(key, candidate);
                return fixed.stream().allMatch(c -> passes(trial, c));
            });
            if (shade != null) {
                p.put(key, shade);
            }
        }
        for (Constraint c : constraints(p, extras)) {
            if (c.fg().equals(key) && !passes(p, c)) {
                moveBackground(p, c);
            }
        }
    }

    private static void moveBackground(Map<String, String> p, Constraint c) {
        String key = c.bg();
        String found = nearestPassing(p.get(key), candidate -> {
            Map<String, String> trial = new LinkedHashMap<>(p);
            trial.put(key, candidate);
            return passes(trial, c);
        });
        if (found != null) {
            p.put(key, found);
        }
    }

    /** The shade of {@code hex} with the nearest lightness that satisfies {@code ok}; darker first on a tie; null when none does. */
    private static String nearestPassing(String hex, Predicate<String> ok) {
        double[] hsl = toHsl(hex);
        for (int i = 1; i <= Math.round(1 / STEP); i++) {
            double d = i * STEP;
            for (int direction : new int[]{-1, 1}) {
                double lightness = Math.max(0, Math.min(1, hsl[2] + direction * d));
                String candidate = fromHsl(hsl[0], hsl[1], lightness);
                if (ok.test(candidate)) {
                    return candidate;
                }
            }
        }
        return null;
    }

    private static double[] toHsl(String hex) {
        int rgb = Integer.parseInt(hex.substring(1), 16);
        double r = ((rgb >> 16) & 0xFF) / 255.0;
        double g = ((rgb >> 8) & 0xFF) / 255.0;
        double b = (rgb & 0xFF) / 255.0;
        double max = Math.max(r, Math.max(g, b));
        double min = Math.min(r, Math.min(g, b));
        double l = (max + min) / 2;
        double h = 0;
        double s = 0;
        if (max != min) {
            double d = max - min;
            s = l > 0.5 ? d / (2 - max - min) : d / (max + min);
            if (max == r) {
                h = (g - b) / d + (g < b ? 6 : 0);
            } else if (max == g) {
                h = (b - r) / d + 2;
            } else {
                h = (r - g) / d + 4;
            }
            h /= 6;
        }
        return new double[]{h, s, l};
    }

    private static String fromHsl(double h, double s, double l) {
        double r;
        double g;
        double b;
        if (s == 0) {
            r = l;
            g = l;
            b = l;
        } else {
            double q = l < 0.5 ? l * (1 + s) : l + s - l * s;
            double p = 2 * l - q;
            r = hue(p, q, h + 1.0 / 3);
            g = hue(p, q, h);
            b = hue(p, q, h - 1.0 / 3);
        }
        return String.format("#%02X%02X%02X", Math.round(r * 255), Math.round(g * 255), Math.round(b * 255));
    }

    private static double hue(double p, double q, double t) {
        double x = t < 0 ? t + 1 : t > 1 ? t - 1 : t;
        if (x < 1.0 / 6) {
            return p + (q - p) * 6 * x;
        }
        if (x < 0.5) {
            return q;
        }
        if (x < 2.0 / 3) {
            return p + (q - p) * (2.0 / 3 - x) * 6;
        }
        return p;
    }

    private static Map<String, String> paletteOf(LessonStyleSpec.Palette c) {
        Map<String, String> map = new LinkedHashMap<>();
        map.put("bg", c.bg());
        map.put("ink", c.ink());
        map.put("muted", c.muted());
        map.put("brand", c.brand());
        map.put("deep", c.deep());
        map.put("soft", c.soft());
        map.put("accent", c.accent());
        map.put("accentInk", c.accentInk());
        map.put("surface", c.surface());
        map.put("line", c.line());
        map.put("codeBg", c.codeBg());
        map.put("keyword", c.keyword());
        map.put("string", c.string());
        map.put("number", c.number());
        return map;
    }

    private static void validate(LessonStyleSpec s) {
        if (s.version() == null || s.version() != 1) {
            throw invalid("version must be 1");
        }
        if (!"A".equals(s.family())) {
            throw invalid("family must be A");
        }
        text("name", s.name(), 1, 60);
        if (s.logo() != null) {
            optionalText("logo.light", s.logo().light(), 300);
            optionalText("logo.dark", s.logo().dark(), 300);
        }
        if (s.palette() == null) {
            throw invalid("palette is required");
        }
        paletteOf(s.palette()).forEach((key, value) -> color("palette." + key, value));
        oneOf("font", s.font(), FONTS);
        if (s.corner() == null || s.corner() < 0.3 || s.corner() > 1.5) {
            throw invalid("corner must be between 0.3 and 1.5");
        }
        oneOf("backdrop", s.backdrop(), BACKDROPS);
        if (s.layouts() == null) {
            throw invalid("layouts is required");
        }
        oneOf("layouts.title", s.layouts().title(), TITLE);
        oneOf("layouts.bullets", s.layouts().bullets(), BULLETS);
        oneOf("layouts.code", s.layouts().code(), CODE);
        oneOf("layouts.compare", s.layouts().compare(), COMPARE);
        oneOf("layouts.takeaway", s.layouts().takeaway(), TAKEAWAY);
        if (s.template() != null) {
            validate(s.template());
        }
        if (s.layoutSet() != null) {
            validate(s.layoutSet());
        }
        if (s.icons() != null && s.icons().enabled() == null) {
            throw invalid("icons.enabled is required");
        }
        if (s.artDirection() != null) {
            artDirection(s.artDirection());
        }
    }

    private static void artDirection(LessonStyleSpec.ArtDirection art) {
        text("artDirection.concept", art.concept(), 1, 160);
        optionalText("artDirection.type", art.type(), 160);
        optionalText("artDirection.colour", art.colour(), 160);
        if (art.avoid() != null) {
            if (art.avoid().size() > 3) {
                throw invalid("artDirection.avoid must hold at most 3 lines");
            }
            for (String line : art.avoid()) {
                text("artDirection.avoid", line, 1, 80);
            }
        }
        if (art.motif() != null) {
            motif(art.motif());
        }
        if (art.components() != null) {
            LessonStyleSpec.Components c = art.components();
            optionalOneOf("artDirection.components.frame", c.frame(), FRAME_COMPONENTS);
            optionalOneOf("artDirection.components.code", c.code(), CODE_COMPONENTS);
            optionalOneOf("artDirection.components.card", c.card(), CARD_COMPONENTS);
            optionalOneOf("artDirection.components.list", c.list(), LIST_COMPONENTS);
            optionalOneOf("artDirection.components.heading", c.heading(), HEADING_COMPONENTS);
        }
    }

    /** The motif is an illustration (BR-AIS-37): palette roles only, no text node, a ceiling on the node count. */
    private static void motif(LessonStyleSpec.Motif motif) {
        optionalText("artDirection.motif.idea", motif.idea(), 120);
        if (motif.aspect() != null && (motif.aspect() < 0.5 || motif.aspect() > 2.5)) {
            throw invalid("artDirection.motif.aspect must be between 0.5 and 2.5");
        }
        if (motif.nodes() == null || motif.nodes().isEmpty() || motif.nodes().size() > MOTIF_MAX_NODES) {
            throw invalid("artDirection.motif.nodes must hold 1 to " + MOTIF_MAX_NODES + " nodes");
        }
        int at = 0;
        for (JsonNode node : motif.nodes()) {
            motifNode("artDirection.motif.nodes[" + at++ + "]", node);
        }
    }

    private static void motifNode(String path, JsonNode node) {
        if (node == null || !node.isArray() || node.size() != 2 || !node.get(0).isTextual() || !node.get(1).isObject()) {
            throw invalid(path + " must be a [type, attributes] pair");
        }
        oneOf(path + " type", node.get(0).asText(), MOTIF_NODES);
        JsonNode attrs = node.get(1);
        var names = attrs.fieldNames();
        while (names.hasNext()) {
            String name = names.next();
            JsonNode value = attrs.get(name);
            String where = path + "." + name;
            if (MOTIF_NUMBERS.contains(name)) {
                motifNumber(where, value, MOTIF_NON_NEGATIVE.contains(name) ? 0 : -Double.MAX_VALUE, Double.MAX_VALUE);
                continue;
            }
            switch (name) {
                case "d" -> motifText(where, value, 800, PATH_DATA);
                case "points" -> motifText(where, value, 400, MOTIF_POINTS);
                case "fill", "stroke" -> oneOf(where, value.isTextual() ? value.asText() : null, MOTIF_COLOURS);
                case "strokeWidth" -> motifNumber(where, value, 0.25, 6);
                case "opacity" -> motifNumber(where, value, 0.1, 1);
                case "round" -> {
                    if (!value.isBoolean()) {
                        throw invalid(where + " must be true or false");
                    }
                }
                default -> throw invalid(where + " is not a field of a motif node");
            }
        }
    }

    private static void motifNumber(String path, JsonNode value, double min, double max) {
        if (!value.isNumber() || value.asDouble() < min || value.asDouble() > max) {
            String bounds = max < Double.MAX_VALUE ? " between " + min + " and " + max : min > -Double.MAX_VALUE ? " of at least " + min : "";
            throw invalid(path + " must be a number" + bounds);
        }
    }

    private static void motifText(String path, JsonNode value, int max, Pattern allowed) {
        if (!value.isTextual() || value.asText().length() > max || !allowed.matcher(value.asText()).matches()) {
            throw invalid(path + " must be at most " + max + " characters of the allowed set");
        }
    }

    private static void validate(LessonStyleSpec.LayoutSet set) {
        text("layoutSet.id", set.id(), 1, 36);
        text("layoutSet.name", set.name(), 1, 60);
        LessonStyleSpec.Variants v = set.variants();
        if (v == null) {
            throw invalid("layoutSet.variants is required");
        }
        int[] grid = grid(set.grid());
        Set<String> ids = new java.util.HashSet<>();
        variants("title", v.title(), ids, grid);
        variants("bullets", v.bullets(), ids, grid);
        variants("code", v.code(), ids, grid);
        variants("compare", v.compare(), ids, grid);
        variants("takeaway", v.takeaway(), ids, grid);
    }

    /** The columns and rows cells are counted on: the set's own grid, else the legacy 12 by 6. */
    private static int[] grid(LessonStyleSpec.Grid grid) {
        if (grid == null) {
            return new int[]{LEGACY_COLUMNS, LEGACY_ROWS};
        }
        if (grid.cols() == null || !GRID_COLS.contains(grid.cols())) {
            throw invalid("layoutSet.grid.cols must be one of " + GRID_COLS.stream().sorted().toList());
        }
        if (grid.rows() == null || !GRID_ROWS.contains(grid.rows())) {
            throw invalid("layoutSet.grid.rows must be one of " + GRID_ROWS.stream().sorted().toList());
        }
        return new int[]{grid.cols(), grid.rows()};
    }

    private static void variants(String kind, List<LessonStyleSpec.Variant> list, Set<String> ids, int[] grid) {
        String path = "layoutSet.variants." + kind;
        if (list == null || list.isEmpty() || list.size() > MAX_VARIANTS) {
            throw invalid(path + " must hold 1 to " + MAX_VARIANTS + " variants");
        }
        int at = 0;
        for (LessonStyleSpec.Variant variant : list) {
            String where = path + "[" + at++ + "]";
            if (variant == null) {
                throw invalid(where + " must not be null");
            }
            if (variant.id() == null || !VARIANT_ID.matcher(variant.id()).matches()) {
                throw invalid(where + ".id must match " + VARIANT_ID.pattern());
            }
            if (FAMILY_A.contains(variant.id())) {
                throw invalid(where + ".id must not be a family A variant name");
            }
            if (SLOT_NAME.matcher(variant.id()).matches()) {
                throw invalid(where + ".id must not be slot-N (that names the n-th variant of a kind)");
            }
            if (!ids.add(variant.id())) {
                throw invalid(where + ".id \"" + variant.id() + "\" is used twice in the layout set");
            }
            text(where + ".name", variant.name(), 1, 40);
            if (variant.useWhen() != null) {
                text(where + ".useWhen", variant.useWhen(), 1, 120);
            }
            if (variant.background() != null) {
                oneOf(where + ".background", variant.background(), PAGE_BACKGROUNDS);
            }
            if (variant.regions() == null || variant.regions().isEmpty() || variant.regions().size() > MAX_REGIONS) {
                throw invalid(where + ".regions must hold 1 to " + MAX_REGIONS + " regions");
            }
            int r = 0;
            int emphasised = 0;
            for (LessonStyleSpec.Region region : variant.regions()) {
                region(where + ".regions[" + r++ + "]", region, grid);
                if (region.emphasis() != null) {
                    emphasised++;
                }
            }
            if (emphasised > 1) {
                throw invalid(where + ".regions may give emphasis to at most one region");
            }
            if (variant.decor() != null) {
                if (variant.decor().size() > MAX_DECOR) {
                    throw invalid(where + ".decor must hold at most " + MAX_DECOR + " shapes");
                }
                int d = 0;
                int glyphs = 0;
                int motifs = 0;
                for (LessonStyleSpec.Decor decor : variant.decor()) {
                    decor(where + ".decor[" + d++ + "]", decor, grid);
                    glyphs += "glyph".equals(decor.shape()) ? 1 : 0;
                    motifs += "motif".equals(decor.shape()) ? 1 : 0;
                }
                if (glyphs > GLYPH_PER_PAGE) {
                    throw invalid(where + ".decor may hold at most " + GLYPH_PER_PAGE + " glyph");
                }
                if (motifs > MOTIF_PER_PAGE) {
                    throw invalid(where + ".decor may hold at most " + MOTIF_PER_PAGE + " motif shapes");
                }
            }
        }
    }

    private static void region(String path, LessonStyleSpec.Region region, int[] grid) {
        if (region == null) {
            throw invalid(path + " must not be null");
        }
        oneOf(path + ".role", region.role(), REGION_ROLES);
        cell(path + ".at", region.at(), grid, false);
        range(path + ".layer", region.layer(), 0, 5);
        range(path + ".rotate", region.rotate(), -12, 12);
        optionalOneOf(path + ".step", region.step(), STEPS);
        optionalOneOf(path + ".align", region.align(), BOX_ALIGNS);
        optionalOneOf(path + ".valign", region.valign(), BOX_ALIGNS);
        optionalOneOf(path + ".surface", region.surface(), SURFACES);
        optionalOneOf(path + ".tone", region.tone(), TONES);
        optionalOneOf(path + ".emphasis", region.emphasis(), EMPHASES);
        LessonStyleSpec.Items items = region.items();
        if (items != null) {
            oneOf(path + ".items.flow", items.flow(), FLOWS);
            if (items.columns() != null && (items.columns() < 1 || items.columns() > 4)) {
                throw invalid(path + ".items.columns must be between 1 and 4");
            }
            optionalOneOf(path + ".items.marker", items.marker(), MARKERS);
            optionalOneOf(path + ".items.surface", items.surface(), SURFACES);
            optionalOneOf(path + ".items.gap", items.gap(), GAPS);
        }
    }

    private static void decor(String path, LessonStyleSpec.Decor decor, int[] grid) {
        if (decor == null) {
            throw invalid(path + " must not be null");
        }
        oneOf(path + ".shape", decor.shape(), DECOR_SHAPES);
        cell(path + ".at", decor.at(), grid, Boolean.TRUE.equals(decor.bleed()));
        if ("motif".equals(decor.shape())) {
            optionalOneOf(path + ".fill", decor.fill(), DECOR_FILLS);
        } else {
            oneOf(path + ".fill", decor.fill(), DECOR_FILLS);
        }
        glyphAndPattern(path, decor);
        if ("polygon".equals(decor.shape()) && decor.points() == null) {
            throw invalid(path + ".points is required for a polygon");
        }
        if ("path".equals(decor.shape()) && decor.d() == null) {
            throw invalid(path + ".d is required for a path");
        }
        if (decor.points() != null && (decor.points().length() > 300 || !POINTS.matcher(decor.points()).matches())) {
            throw invalid(path + ".points must be at most 300 characters of digits, dots, commas and spaces");
        }
        if (decor.d() != null && (decor.d().length() > 600 || !PATH_DATA.matcher(decor.d()).matches())) {
            throw invalid(path + ".d must be at most 600 characters of SVG path data (commands, digits, spaces, commas, dots, minus)");
        }
        range(path + ".rotate", decor.rotate(), -45, 45);
        if (decor.gradient() != null) {
            oneOf(path + ".gradient.to", decor.gradient().to(), GRADIENT_ENDS);
            range(path + ".gradient.angle", decor.gradient().angle(), 0, 360);
        }
        if (decor.opacity() != null && (decor.opacity() < 0.05 || decor.opacity() > 1)) {
            throw invalid(path + ".opacity must be between 0.05 and 1");
        }
    }

    private static void glyphAndPattern(String path, LessonStyleSpec.Decor decor) {
        LessonStyleSpec.Glyph glyph = decor.glyph();
        if ("glyph".equals(decor.shape())) {
            if (glyph == null) {
                throw invalid(path + ".glyph is required for a glyph");
            }
            oneOf(path + ".glyph.source", glyph.source(), GLYPH_SOURCES);
            if ("literal".equals(glyph.source())) {
                text(path + ".glyph.text", glyph.text(), 1, 3);
            } else {
                optionalText(path + ".glyph.text", glyph.text(), 3);
                if (glyph.text() != null && glyph.text().isEmpty()) {
                    throw invalid(path + ".glyph.text must be 1 to 3 characters");
                }
            }
        }
        LessonStyleSpec.DecorPattern pattern = decor.pattern();
        if (pattern != null) {
            if (!PATTERN_SHAPES.contains(decor.shape())) {
                throw invalid(path + ".pattern is only for a rect, band or polygon");
            }
            oneOf(path + ".pattern.kind", pattern.kind(), PATTERN_KINDS);
            if (pattern.scale() != null && (pattern.scale() < 1 || pattern.scale() > 4)) {
                throw invalid(path + ".pattern.scale must be between 1 and 4");
            }
        }
    }

    /**
     * A cell on the set's page grid, counted from 1, that does not run past the last column or row. A bleeding decor shape
     * extends to the page edge, so it may run past the grid; it must still start inside it.
     */
    private static void cell(String path, LessonStyleSpec.Cell cell, int[] grid, boolean bleed) {
        if (cell == null) {
            throw invalid(path + " is required");
        }
        int columns = grid[0];
        int rows = grid[1];
        int[] values = {number(path + ".col", cell.col()), number(path + ".row", cell.row()),
                number(path + ".colSpan", cell.colSpan()), number(path + ".rowSpan", cell.rowSpan())};
        int maxColSpan = bleed ? SCHEMA_COLUMNS : columns;
        int maxRowSpan = bleed ? SCHEMA_ROWS : rows;
        if (values[0] < 1 || values[0] > columns || values[2] < 1 || values[2] > maxColSpan) {
            throw invalid(path + ".col and .colSpan must be between 1 and " + maxColSpan);
        }
        if (values[1] < 1 || values[1] > rows || values[3] < 1 || values[3] > maxRowSpan) {
            throw invalid(path + ".row and .rowSpan must be between 1 and " + maxRowSpan);
        }
        if (bleed) {
            return;
        }
        if (values[0] + values[2] - 1 > columns) {
            throw invalid(path + " runs past column " + columns + " (col + colSpan - 1 must be at most " + columns + ")");
        }
        if (values[1] + values[3] - 1 > rows) {
            throw invalid(path + " runs past row " + rows + " (row + rowSpan - 1 must be at most " + rows + ")");
        }
    }

    private static void range(String path, Number value, double min, double max) {
        if (value != null && (value.doubleValue() < min || value.doubleValue() > max)) {
            throw invalid(path + " must be between " + (long) min + " and " + (long) max);
        }
    }

    private static int number(String path, Integer value) {
        if (value == null) {
            throw invalid(path + " is required");
        }
        return value;
    }

    private static void validate(LessonStyleSpec.Template t) {
        text("template.templateId", t.templateId(), 1, 36);
        if (t.aspect() == null || t.aspect() < 1 || t.aspect() > 2.5) {
            throw invalid("template.aspect must be between 1 and 2.5");
        }
        if (t.layouts() == null || t.layouts().isEmpty() || t.layouts().size() > 30) {
            throw invalid("template.layouts must hold 1 to 30 layouts");
        }
        int at = 0;
        for (LessonStyleSpec.TemplateLayout layout : t.layouts()) {
            String path = "template.layouts[" + at++ + "]";
            if (layout == null || layout.index() == null || layout.index() < 0) {
                throw invalid(path + ".index must be 0 or more");
            }
            text(path + ".name", layout.name(), 0, 120);
            if (layout.background() != null) {
                if (layout.background().color() != null) {
                    color(path + ".background.color", layout.background().color());
                }
                optionalText(path + ".background.imageKey", layout.background().imageKey(), 300);
            }
            if (layout.texts() == null || layout.texts().size() > 12) {
                throw invalid(path + ".texts must hold at most 12 boxes");
            }
            for (LessonStyleSpec.TextBox box : layout.texts()) {
                if (box == null) {
                    throw invalid(path + ".texts must not hold null");
                }
                oneOf(path + ".texts.role", box.role(), TEXT_ROLES);
                box(path + ".texts.box", box.box());
                if (box.font() != null) {
                    oneOf(path + ".texts.font", box.font(), FONTS);
                }
                if (box.size() != null && (box.size() < 0.01 || box.size() > 0.2)) {
                    throw invalid(path + ".texts.size must be between 0.01 and 0.2");
                }
                if (box.color() != null) {
                    color(path + ".texts.color", box.color());
                }
                if (box.align() != null) {
                    oneOf(path + ".texts.align", box.align(), ALIGNS);
                }
            }
            if (layout.shapes() == null || layout.shapes().size() > 40) {
                throw invalid(path + ".shapes must hold at most 40 shapes");
            }
            for (LessonStyleSpec.Shape shape : layout.shapes()) {
                if (shape == null) {
                    throw invalid(path + ".shapes must not hold null");
                }
                oneOf(path + ".shapes.type", shape.type(), SHAPES);
                box(path + ".shapes.box", shape.box());
                if (shape.fill() != null) {
                    color(path + ".shapes.fill", shape.fill());
                }
                if (shape.stroke() != null) {
                    color(path + ".shapes.stroke", shape.stroke());
                }
                optionalText(path + ".shapes.imageKey", shape.imageKey(), 300);
            }
        }
        LessonStyleSpec.Mapping m = t.mapping();
        if (m == null) {
            throw invalid("template.mapping is required");
        }
        for (Integer index : new Integer[]{m.title(), m.bullets(), m.code(), m.compare(), m.takeaway()}) {
            if (index == null || index < 0) {
                throw invalid("template.mapping must name a layout index (0 or more) for every kind");
            }
        }
        optionalText("template.sourceKey", t.sourceKey(), 300);
    }

    private static void box(String path, LessonStyleSpec.Box box) {
        if (box == null) {
            throw invalid(path + " is required");
        }
        for (Double v : new Double[]{box.x(), box.y(), box.w(), box.h()}) {
            if (v == null || v < 0 || v > 1) {
                throw invalid(path + " must give x, y, w and h between 0 and 1");
            }
        }
    }

    private static void color(String path, String value) {
        if (value == null || !HEX.matcher(value).matches()) {
            throw invalid(path + " must be a #RRGGBB colour");
        }
    }

    private static void text(String path, String value, int min, int max) {
        if (value == null || value.length() < min || value.length() > max) {
            throw invalid(path + " must be " + (min > 0 ? min + " to " : "at most ") + max + " characters");
        }
    }

    private static void optionalText(String path, String value, int max) {
        if (value != null && value.length() > max) {
            throw invalid(path + " must be at most " + max + " characters");
        }
    }

    private static void oneOf(String path, String value, Set<String> allowed) {
        if (value == null || !allowed.contains(value)) {
            throw invalid(path + " must be one of " + allowed.stream().sorted().toList());
        }
    }

    private static void optionalOneOf(String path, String value, Set<String> allowed) {
        if (value != null) {
            oneOf(path, value, allowed);
        }
    }

    private static String describe(Exception e) {
        if (e instanceof com.fasterxml.jackson.databind.JsonMappingException mapping) {
            String path = mapping.getPath().stream()
                    .map(ref -> ref.getFieldName() != null ? ref.getFieldName() : "[" + ref.getIndex() + "]")
                    .reduce((a, b) -> b.startsWith("[") ? a + b : a + "." + b).orElse("style");
            String message = mapping.getOriginalMessage();
            return path + ": " + (message.length() > 160 ? message.substring(0, 160) : message);
        }
        return "style is not valid JSON of the lesson style";
    }

    private static BadRequestException invalid(String message) {
        return new BadRequestException(ErrorCode.VALIDATION_FAILED, "Invalid lesson style: " + message);
    }
}
