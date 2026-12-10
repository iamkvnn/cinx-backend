package com.cinx.learning.catalog.application;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.List;

/**
 * The LessonStyle of {@code contracts/lesson-style/style-spec.schema.json} as Java records, so Jackson can refuse any field
 * the schema does not name. Optional members are nullable; {@link LessonStyleChecker} enforces the required ones and the ranges.
 */
public record LessonStyleSpec(Integer version, String family, String name, Logo logo, Palette palette, String font, Double corner,
                              String backdrop, Layouts layouts, Template template, LayoutSet layoutSet, Icons icons, ArtDirection artDirection) {

    public record Logo(String light, String dark) {
    }

    public record Palette(String bg, String ink, String muted, String brand, String deep, String soft, String accent,
                          String accentInk, String surface, String line, String codeBg, String keyword, String string,
                          String number) {
    }

    public record Layouts(String title, String bullets, String code, String compare, String takeaway) {
    }

    public record Box(Double x, Double y, Double w, Double h) {
    }

    public record TextBox(String role, Box box, String font, Double size, String color, Boolean bold, String align) {
    }

    public record Shape(String type, Box box, String fill, String stroke, String imageKey) {
    }

    public record Background(String color, String imageKey) {
    }

    public record TemplateLayout(Integer index, String name, Background background, List<TextBox> texts, List<Shape> shapes) {
    }

    public record Mapping(Integer title, Integer bullets, Integer code, Integer compare, Integer takeaway) {
    }

    public record Template(String templateId, Double aspect, List<TemplateLayout> layouts, Mapping mapping, String sourceKey) {
    }

    public record Icons(Boolean enabled) {
    }

    public record Cell(Integer col, Integer row, Integer colSpan, Integer rowSpan) {
    }

    public record Items(String flow, Integer columns, String marker, String surface, String gap) {
    }

    public record Region(String role, Cell at, String step, String align, String valign, String surface, String tone,
                         Items items, Integer layer, Double rotate, String emphasis) {
    }

    public record Gradient(String to, Double angle) {
    }

    public record Glyph(String source, String text) {
    }

    public record DecorPattern(String kind, Integer scale) {
    }

    /** The course motif, shaped like an illustration; its nodes stay raw because each is a [type, attributes] pair. */
    public record Motif(String idea, Double aspect, List<JsonNode> nodes) {
    }

    /** One id per part of a page, from {@code contracts/lesson-style/components.json}; each is optional. */
    public record Components(String frame, String code, String card, String list, String heading) {
    }

    public record ArtDirection(String concept, String type, String colour, List<String> avoid, Motif motif, Components components) {
    }

    public record Decor(String shape, Cell at, Boolean bleed, String fill, Double opacity, String points, String d,
                        Gradient gradient, Double rotate, Glyph glyph, DecorPattern pattern) {
    }

    public record Variant(String id, String name, String background, List<Region> regions, List<Decor> decor, String useWhen) {
    }

    public record Variants(List<Variant> title, List<Variant> bullets, List<Variant> code, List<Variant> compare,
                           List<Variant> takeaway) {
    }

    /** The page grid a set's cells count on; a set without one is 12 by 6 (made before layout v2). */
    public record Grid(Integer cols, Integer rows) {
    }

    public record LayoutSet(String id, String name, Variants variants, Grid grid) {
    }
}
