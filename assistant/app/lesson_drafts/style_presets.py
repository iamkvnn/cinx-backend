"""The closed catalogue CozX picks a course style from (spec ai-lesson-styles, BR-AIS-06): palette presets, fonts,
corners, backdrops and layout variants. A style is data from this catalogue, never colours or code the model invents;
learning still checks contrast on every style (`POST .../lesson-styles/check`), so these palettes only start close.
"""

import colorsys
from dataclasses import dataclass
from typing import Any, Callable

from app.lesson_drafts.schemas import LAYOUTS_OF_KIND


FONTS = ("jakarta", "bevietnam", "noto-sans", "noto-serif")
CORNERS: dict[str, float] = {"sharp": 0.35, "default": 1.0, "round": 1.5}
BACKDROPS = ("dots", "grid", "glow", "none", "paper")
TONES = ("light", "dark")
BRAND = "brand"
PALETTE_KEYS = ("bg", "ink", "muted", "brand", "deep", "soft", "accent", "accentInk", "surface", "line", "codeBg",
                "keyword", "string", "number")


@dataclass(frozen=True)
class Preset:
    id: str
    label: str
    hint: str
    light: dict[str, str]
    dark: dict[str, str]


# Curated: every pair learning's LessonStyleChecker requires holds as written, in both tones (tests/test_lesson_style_tools.py)
PRESETS: dict[str, Preset] = {
    "bien-xanh": Preset("bien-xanh", "Biển xanh", "teal with an amber accent: fresh, clear",
        light=dict(
            bg="#F3FAF9", ink="#0E1B1A", muted="#56716F", brand="#0F7A72",
            deep="#11504B", soft="#D4F7F5", accent="#F59E0B", accentInk="#1B1409",
            surface="#FFFFFF", line="#DAECEA", codeBg="#112221", keyword="#80EFE6",
            string="#F8D477", number="#F98B9F",
        ),
        dark=dict(
            bg="#0B1615", ink="#EEF6F5", muted="#9CB4B3", brand="#149B90",
            deep="#174F4A", soft="#0F2422", accent="#F59E0B", accentInk="#1B1409",
            surface="#112423", line="#213A38", codeBg="#080F0E", keyword="#80EFE6",
            string="#F8D477", number="#F88197",
        ),
    ),
    "ngan-ha": Preset("ngan-ha", "Ngân Hà", "deep blue with a coral accent: academic, trustworthy",
        light=dict(
            bg="#F3F4F9", ink="#0E111B", muted="#5A6177", brand="#224ADD",
            deep="#132153", soft="#D5DCF6", accent="#FA6E4F", accentInk="#1B0C09",
            surface="#FFFFFF", line="#DBDEEB", codeBg="#111522", keyword="#889DED",
            string="#F8D477", number="#F88197",
        ),
        dark=dict(
            bg="#0B0D16", ink="#EEF0F6", muted="#9CA1B4", brand="#6985E8",
            deep="#19244D", soft="#191F39", accent="#FA6E4F", accentInk="#1B0C09",
            surface="#121624", line="#22273A", codeBg="#080A0F", keyword="#839AEC",
            string="#F8D477", number="#F88197",
        ),
    ),
    "xuong-moc": Preset("xuong-moc", "Xưởng Mộc", "rust on warm paper with a green accent: crafted, warm",
        light=dict(
            bg="#FAF6F3", ink="#1B150E", muted="#6E6253", brand="#B23C15",
            deep="#552211", soft="#F8DCD3", accent="#39AD73", accentInk="#091B12",
            surface="#FFFFFF", line="#ECE4DA", codeBg="#231510", keyword="#F09B7F",
            string="#F8D477", number="#F88197",
        ),
        dark=dict(
            bg="#16110B", ink="#F6F3EE", muted="#B4A99C", brand="#E76033",
            deep="#4F2517", soft="#311B14", accent="#39AD73", accentInk="#091B12",
            surface="#241C11", line="#3B2F21", codeBg="#0F0A08", keyword="#F09B7F",
            string="#F8D477", number="#F88197",
        ),
    ),
    "hoang-hon": Preset("hoang-hon", "Hoàng Hôn", "magenta with an orange accent: energetic, creative",
        light=dict(
            bg="#F9F3F5", ink="#1B0E13", muted="#775A65", brand="#B7245C",
            deep="#50162C", soft="#F5D6E2", accent="#F97316", accentInk="#1B1009",
            surface="#FFFFFF", line="#EBDBE1", codeBg="#211218", keyword="#E887AC",
            string="#F8D477", number="#F88197",
        ),
        dark=dict(
            bg="#160C0F", ink="#F6EEF1", muted="#B49CA5", brand="#E05C8E",
            deep="#4B1B2D", soft="#341722", accent="#F97316", accentInk="#1B1009",
            surface="#231319", line="#39232B", codeBg="#0F080B", keyword="#E887AC",
            string="#F8D477", number="#F88197",
        ),
    ),
    "rung-sau": Preset("rung-sau", "Rừng Sâu", "forest green with a lime accent: calm, natural",
        light=dict(
            bg="#F3F9F5", ink="#0E1B12", muted="#56715F", brand="#1F7A3E",
            deep="#194D2B", soft="#D8F3E1", accent="#C6E03A", accentInk="#181B09",
            surface="#FFFFFF", line="#DCEAE1", codeBg="#132017", keyword="#8DE2AA",
            string="#F8D477", number="#F9869B",
        ),
        dark=dict(
            bg="#0C150F", ink="#EEF6F1", muted="#9CB4A4", brand="#289E50",
            deep="#1E482C", soft="#122419", accent="#C6E03A", accentInk="#181B09",
            surface="#142218", line="#24372B", codeBg="#090E0B", keyword="#8DE2AA",
            string="#F8D477", number="#F88197",
        ),
    ),
    "tim-than": Preset("tim-than", "Tím Than", "violet with a mint accent: modern, tech",
        light=dict(
            bg="#F5F3F9", ink="#120E1B", muted="#665C7A", brand="#6331CE",
            deep="#29184E", soft="#E0D7F4", accent="#2DD4A7", accentInk="#091B16",
            surface="#FFFFFF", line="#E0DCEA", codeBg="#171221", keyword="#AE94E5",
            string="#F8D477", number="#F88197",
        ),
        dark=dict(
            bg="#0F0C15", ink="#F1EEF6", muted="#A49CB4", brand="#9978DF",
            deep="#2B1D49", soft="#241B37", accent="#2DD4A7", accentInk="#091B16",
            surface="#181322", line="#2A2438", codeBg="#0A090E", keyword="#A78CE3",
            string="#F8D477", number="#F88197",
        ),
    ),
    "da-lam": Preset("da-lam", "Đá Lam", "slate blue with a yellow accent: sober, professional",
        light=dict(
            bg="#F4F6F8", ink="#0E141B", muted="#5A6677", brand="#416799",
            deep="#223044", soft="#DBE4F0", accent="#F2C230", accentInk="#1B1609",
            surface="#FFFFFF", line="#DEE2E7", codeBg="#15191E", keyword="#8DB1E2",
            string="#F8D477", number="#F88197",
        ),
        dark=dict(
            bg="#0E1014", ink="#EEF2F6", muted="#9CA7B4", brand="#678CBE",
            deep="#253141", soft="#17202C", accent="#F2C230", accentInk="#1B1609",
            surface="#161A20", line="#272D34", codeBg="#0A0B0D", keyword="#8DB1E2",
            string="#F8D477", number="#F88197",
        ),
    ),
    "than-dat": Preset("than-dat", "Than Đá", "graphite with a red accent: strict, minimal",
        light=dict(
            bg="#F4F6F8", ink="#0E131B", muted="#596677", brand="#42669A",
            deep="#223044", soft="#DBE4F0", accent="#EF4444", accentInk="#1B0909",
            surface="#FFFFFF", line="#DEE2E7", codeBg="#15191E", keyword="#8DB0E2",
            string="#F8D477", number="#F88197",
        ),
        dark=dict(
            bg="#0E1014", ink="#EEF2F6", muted="#9CA6B4", brand="#698CBF",
            deep="#253041", soft="#19212E", accent="#EF4444", accentInk="#1B0909",
            surface="#161A20", line="#272D34", codeBg="#0A0B0D", keyword="#8DB0E2",
            string="#F8D477", number="#F88197",
        ),
    ),
    "sen-hong": Preset("sen-hong", "Sen Hồng", "rose with a teal accent: friendly, soft",
        light=dict(
            bg="#F8F4F6", ink="#1B0E14", muted="#795B68", brand="#AC376B",
            deep="#491D30", soft="#F1DAE4", accent="#17CFBB", accentInk="#091B19",
            surface="#FFFFFF", line="#E9DDE2", codeBg="#1F1419", keyword="#E28DB3",
            string="#F8D477", number="#F88197",
        ),
        dark=dict(
            bg="#140D10", ink="#F6EEF2", muted="#B49CA7", brand="#CF6995",
            deep="#452131", soft="#301A24", accent="#17CFBB", accentInk="#091B19",
            surface="#21151A", line="#36262D", codeBg="#0E090B", keyword="#E28DB3",
            string="#F8D477", number="#F88197",
        ),
    ),
    "mat-troi": Preset("mat-troi", "Mặt Trời", "amber brown with a blue accent: warm, optimistic",
        light=dict(
            bg="#FAF6F3", ink="#1B150E", muted="#746658", brand="#9E560B",
            deep="#59340D", soft="#FAE6D1", accent="#3B82F6", accentInk="#09101B",
            surface="#FFFFFF", line="#ECE3DA", codeBg="#241A0F", keyword="#F6B979",
            string="#F8D477", number="#F9869B",
        ),
        dark=dict(
            bg="#17110B", ink="#F6F2EE", muted="#B4A99C", brand="#D0720E",
            deep="#523414", soft="#2B1E0F", accent="#3B82F6", accentInk="#09101B",
            surface="#241B11", line="#3B2E21", codeBg="#0F0C07", keyword="#F6B979",
            string="#F8D477", number="#F88197",
        ),
    ),
}


def _rgb(hex_colour: str) -> tuple[float, float, float]:
    h = hex_colour.lstrip("#")
    return int(h[0:2], 16) / 255, int(h[2:4], 16) / 255, int(h[4:6], 16) / 255


def _hex(rgb: tuple[float, float, float]) -> str:
    return "#%02X%02X%02X" % tuple(round(max(0.0, min(1.0, v)) * 255) for v in rgb)


def luminance(hex_colour: str) -> float:
    r, g, b = (v / 12.92 if v <= 0.03928 else ((v + 0.055) / 1.055) ** 2.4 for v in _rgb(hex_colour))
    return 0.2126 * r + 0.7152 * g + 0.0722 * b


def contrast(a: str, b: str) -> float:
    """The WCAG 2 contrast ratio of two colours."""
    high, low = sorted((luminance(a), luminance(b)), reverse=True)
    return (high + 0.05) / (low + 0.05)


def _hls(h: float, l: float, s: float) -> str:
    return _hex(colorsys.hls_to_rgb(h % 1, max(0.0, min(1.0, l)), max(0.0, min(1.0, s))))


def _clamp(value: float, low: float, high: float) -> float:
    return max(low, min(high, value))


def _until(start: float, step: float, enough: Callable[[float], bool]) -> float:
    """Walk a lightness from `start` by `step` until `enough` holds (at most 100 steps)."""
    value = start
    for _ in range(100):
        if enough(value):
            return value
        value += step
    return value


def derive_palette(brand: str, accent: str | None, tone: str) -> dict[str, str]:
    """A full palette in one tone from two colours, as for the owner's brand: the page tinted by the brand's hue and
    every pair stepped until it reads at AA."""
    h, _, s = colorsys.rgb_to_hls(*_rgb(brand))
    s = _clamp(s, 0.4, 0.9)
    tint = _clamp(s * 0.5, 0.12, 0.4)
    ah, al, asat = colorsys.rgb_to_hls(*_rgb(accent)) if accent else ((h + 0.45) % 1, 0.55, 0.85)
    accent = _hls(ah, _clamp(al, 0.45, 0.7), _clamp(asat, 0.5, 0.95))
    white = "#FFFFFF"
    if tone == "light":
        bg, surface = _hls(h, 0.965, tint), white
        line, ink = _hls(h, 0.89, tint * 0.8), _hls(h, 0.08, 0.3)
        muted = _hls(h, _until(0.45, -0.01, lambda l: contrast(_hls(h, l, 0.14), bg) >= 4.8), 0.14)
        main = _hls(h, _until(0.5, -0.01, lambda l: contrast(_hls(h, l, s), white) >= 4.7), s)
        deep = _hls(h, _until(0.2, -0.01, lambda l: contrast(_hls(h, l, s * 0.85), white) >= 9), s * 0.85)
        soft, code_bg = _hls(h, 0.9, _clamp(s * 0.9, 0.4, 1)), _hls(h, 0.1, s * 0.45)
    else:
        bg, surface = _hls(h, 0.065, tint * 0.9), _hls(h, 0.105, tint * 0.9)
        line, ink = _hls(h, 0.18, tint * 0.7), _hls(h, 0.95, 0.3)
        muted = _hls(h, _until(0.66, 0.01, lambda l: contrast(_hls(h, l, 0.14), surface) >= 4.8), 0.14)
        deep = _hls(h, _until(0.2, -0.01, lambda l: contrast(_hls(h, l, s * 0.7), white) >= 9), s * 0.7)
        soft, code_bg = _hls(h, 0.1, _clamp(s * 0.55, 0.3, 0.7)), _hls(h, 0.045, s * 0.4)
        # learning asks the brand to read on dark cards and chips; asking white text to read on it too at body size has
        # no answer, and learning then turns the cards light under light ink
        main = _hls(h, _until(0.3, 0.005, lambda l: min(contrast(_hls(h, l, s), surface),
                                                         contrast(_hls(h, l, s), soft)) >= 4.6), s)
    dark_ink = _hls(ah, 0.07, 0.5)
    accent_ink = dark_ink if contrast(dark_ink, accent) >= contrast(white, accent) else white
    code_sat = _clamp(s, 0.6, 0.95)

    def on_code(hue: float, sat: float, start: float) -> str:
        return _hls(hue, _until(start, 0.01, lambda l: contrast(_hls(hue, l, sat), code_bg) >= 7), sat)

    return {"bg": bg, "ink": ink, "muted": muted, "brand": main, "deep": deep, "soft": soft, "accent": accent,
            "accentInk": accent_ink, "surface": surface, "line": line, "codeBg": code_bg,
            "keyword": on_code(h, code_sat, 0.72), "string": on_code(0.12, 0.9, 0.72), "number": on_code(0.97, 0.9, 0.74)}


def tone_of(palette: dict[str, str]) -> str:
    return "dark" if luminance(palette["bg"]) < 0.18 else "light"


def palette_for(preset_id: str, tone: str, owner_palette: dict[str, str] | None) -> dict[str, str]:
    """The palette of a preset in a tone; `brand` is derived from the owner's brand and accent colours."""
    if preset_id == BRAND:
        base = owner_palette or PRESETS["bien-xanh"].light
        return derive_palette(base["brand"], base.get("accent"), tone)
    return dict(getattr(PRESETS[preset_id], tone))


def preset_of(palette: dict[str, str]) -> str | None:
    """The preset a palette came from, by its page and brand colours; None for a custom or a brand palette."""
    for preset in PRESETS.values():
        for tone in TONES:
            colours = getattr(preset, tone)
            if colours["bg"].lower() == palette.get("bg", "").lower() and \
                    colours["brand"].lower() == palette.get("brand", "").lower():
                return preset.id
    return None


def corner_name(corner: float) -> str:
    return min(CORNERS, key=lambda name: abs(CORNERS[name] - corner))


def build_style(base: dict[str, Any], *, palette: dict[str, str], font: str, corner: float, backdrop: str,
                layouts: dict[str, str]) -> dict[str, Any]:
    """A LessonStyle (version 1, family A) with the name and logo of `base`, the course's current or default style."""
    style = {"version": 1, "family": "A", "name": base.get("name") or "Cinx", "logo": base.get("logo"),
             "palette": palette, "font": font, "corner": corner, "backdrop": backdrop,
             "layouts": {kind: layouts.get(kind) or variants[0] for kind, variants in LAYOUTS_OF_KIND.items()},
             "template": None}
    # a new look keeps the course's own layout set and its icon switch: they are not part of a palette or a font
    style.update({key: base[key] for key in ("layoutSet", "icons") if base.get(key) is not None})
    return style


def own_palette_text() -> str:
    """What the prompt says about a palette the model mixes itself (BR-AIS-20)."""
    return ("A palette of your own, in place of a palette id, gives all 14 roles as #RRGGBB: bg and surface (page and "
            "cards), ink and muted (text on them), brand (headings and marks; white text sits on it), deep (closing "
            "card; white text sits on it), soft (tinted chips; ink sits on it), accent and accentInk, line, codeBg and "
            "its keyword, string and number colours. Learning raises any pair that is hard to read, so aim for a calm "
            "set with a clear contrast between text and background.")


def catalogue_text() -> str:
    """The catalogue as the prompt lists it."""
    presets = "\n".join(f"  - {p.id}: {p.hint}" for p in PRESETS.values())
    layouts = "; ".join(f"{kind} {' | '.join(variants)}" for kind, variants in LAYOUTS_OF_KIND.items())
    return (f"Palettes (each in tone light or dark; `brand` is derived from the course owner's own colours):\n{presets}\n"
            f"  - {BRAND}: the owner's brand colours\n"
            f"Fonts: {', '.join(FONTS)} (jakarta is friendly, bevietnam rounded, noto-sans neutral, noto-serif bookish).\n"
            f"Corners: sharp, default, round. Backdrops: {', '.join(BACKDROPS)}. Icons on lines can be turned on or off.\n"
            f"Layouts per scene kind: {layouts}.")
