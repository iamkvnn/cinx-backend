import PptxModule from "pptxgenjs";
import { loadLayoutData, type LayoutData } from "../style/layout-data.js";
import { drawsLayouts } from "../style/layout-resolve.js";
import type { LessonScene, LessonStyle, PrintPayload } from "../types.js";
import { drawLayoutScene, type DeckLogos } from "./pptx-layout.js";

export const PPTX_CONTENT_TYPE = "application/vnd.openxmlformats-officedocument.presentationml.presentation";

// the package is CommonJS with a default export: Node hands us the class, the type checker the module object
const PptxGenJS = PptxModule as unknown as typeof PptxModule.default;
type Pptx = InstanceType<typeof PptxModule.default>;

const W = 10;
const H = 5.625;
const MARGIN = 0.6;
const FONT = "Calibri";
const MONO = "Courier New";
const INK = "1F2937";
const MUTED = "6B7280";
const ACCENT = "2563EB";
const CODE_BG = "111827";
const CODE_INK = "E5E7EB";

type Slide = ReturnType<Pptx["addSlide"]>;

/** Font size that shrinks as a text box fills up; PowerPoint's own shrink-on-overflow does the rest when the file is opened. */
const sized = (base: number, count: number, chars: number) => (count > 8 || chars > 600 ? base - 6 : count > 5 || chars > 350 ? base - 3 : base);

function heading(slide: Slide, text: string, lang: string) {
  slide.addText(text, { x: MARGIN, y: 0.35, w: W - 2 * MARGIN, h: 0.9, fontFace: FONT, fontSize: 30, bold: true, color: INK, valign: "middle", fit: "shrink", lang });
}

const bullets = (items: string[], fontSize: number): Exclude<Parameters<Slide["addText"]>[0], string> =>
  items.map((text) => ({ text, options: { bullet: true, breakLine: true, fontSize, paraSpaceAfter: 8 } }));

/** One slide per scene, with a layout per scene kind. The text boxes are real text, so the author can edit them. */
function drawScene(pptx: Pptx, scene: LessonScene, lang: string) {
  const slide = pptx.addSlide();
  slide.background = { color: "FFFFFF" };
  const lines = scene.lines ?? [];

  switch (scene.kind) {
    case "title": {
      slide.background = { color: "EFF6FF" };
      slide.addShape("rect", { x: MARGIN, y: 2.0, w: 0.9, h: 0.08, fill: { color: ACCENT }, line: { color: ACCENT } });
      slide.addText(scene.heading, { x: MARGIN, y: 2.2, w: W - 2 * MARGIN, h: 1.5, fontFace: FONT, fontSize: 40, bold: true, color: INK, valign: "top", fit: "shrink", lang });
      if (lines.length) slide.addText(lines.join("\n"), { x: MARGIN, y: 3.8, w: W - 2 * MARGIN, h: 1.2, fontFace: FONT, fontSize: 20, color: MUTED, valign: "top", fit: "shrink", lang });
      break;
    }
    case "bullets": {
      heading(slide, scene.heading, lang);
      const size = sized(24, lines.length, lines.join("").length);
      slide.addText(bullets(lines, size), { x: MARGIN, y: 1.5, w: W - 2 * MARGIN, h: H - 2.1, fontFace: FONT, color: INK, valign: "top", fit: "shrink", lang });
      break;
    }
    case "code": {
      heading(slide, scene.heading, lang);
      let top = 1.4;
      if (lines.length) {
        slide.addText(lines.join(" "), { x: MARGIN, y: top, w: W - 2 * MARGIN, h: 0.6, fontFace: FONT, fontSize: 16, color: MUTED, valign: "top", fit: "shrink", lang });
        top += 0.7;
      }
      const code = scene.code ?? "";
      const rows = code.split("\n").length;
      slide.addText(code, {
        x: MARGIN, y: top, w: W - 2 * MARGIN, h: H - top - 0.5, fontFace: MONO, fontSize: rows > 14 ? 11 : rows > 9 ? 14 : 18,
        color: CODE_INK, fill: { color: CODE_BG }, valign: "top", margin: 12, fit: "shrink", lang: "en-US",
      });
      break;
    }
    case "compare": {
      heading(slide, scene.heading, lang);
      const columns = (scene.columns ?? []).slice(0, 4);
      if (columns.length === 0) {
        slide.addText(bullets(lines, 22), { x: MARGIN, y: 1.5, w: W - 2 * MARGIN, h: H - 2.1, fontFace: FONT, color: INK, valign: "top", fit: "shrink", lang });
        break;
      }
      const gap = 0.3;
      const width = (W - 2 * MARGIN - gap * (columns.length - 1)) / columns.length;
      columns.forEach((column, i) => {
        const x = MARGIN + i * (width + gap);
        slide.addText(column.title ?? "", { x, y: 1.45, w: width, h: 0.5, fontFace: FONT, fontSize: 22, bold: true, color: ACCENT, valign: "middle", fit: "shrink", lang });
        slide.addShape("line", { x, y: 1.98, w: width, h: 0, line: { color: "D1D5DB", width: 1 } });
        const items = column.items ?? [];
        slide.addText(bullets(items, sized(20, items.length, items.join("").length)), { x, y: 2.1, w: width, h: H - 2.7, fontFace: FONT, color: INK, valign: "top", fit: "shrink", lang });
      });
      break;
    }
    case "takeaway": {
      slide.background = { color: "F0FDF4" };
      slide.addText(scene.heading, { x: MARGIN, y: 0.6, w: W - 2 * MARGIN, h: 0.7, fontFace: FONT, fontSize: 18, bold: true, color: "15803D", valign: "middle", fit: "shrink", lang });
      slide.addText(lines.length ? lines.join("\n") : scene.heading, { x: MARGIN, y: 1.5, w: W - 2 * MARGIN, h: H - 2.3, fontFace: FONT, fontSize: lines.join("").length > 160 ? 24 : 32, bold: true, color: INK, valign: "middle", fit: "shrink", lang });
      break;
    }
  }
  slide.addNotes(scene.narration);
}

export interface PptxOptions {
  /** The metrics and icon packs; read from `RENDER_LESSON_STYLE_DIR` when a layout set needs them and none are given. */
  data?: LayoutData;
  /** The style's logos as image bytes, for a layout set's `logo` region. */
  logos?: DeckLogos;
}

/**
 * The editable deck: 16:9, one slide per scene, the narration in each slide's notes. A style with a layout set (and no template)
 * draws each scene's resolved variant natively, and a scene's own page wins over the set; every other slide is the plain one below, as before.
 */
export async function buildPptx(lesson: Pick<PrintPayload, "lessonTitle" | "language" | "scenes"> & { style?: LessonStyle | null }, options: PptxOptions = {}): Promise<Uint8Array> {
  const pptx = new PptxGenJS();
  pptx.layout = "LAYOUT_16x9";
  pptx.title = lesson.lessonTitle;
  pptx.company = "Cinx";
  const lang = lesson.language === "vi" ? "vi-VN" : "en-US";
  if (drawsLayouts(lesson.style, lesson.scenes)) {
    const data = options.data ?? (await loadLayoutData());
    // a scene with no page, in a style with no set, is still the plain slide
    for (const [i, scene] of lesson.scenes.entries()) if (!drawLayoutScene(pptx, scene, lesson.style, data, options.logos ?? {}, lang, i, { title: lesson.lessonTitle, total: lesson.scenes.length })) drawScene(pptx, scene, lang);
  } else {
    for (const scene of lesson.scenes) drawScene(pptx, scene, lang);
  }
  return (await pptx.write({ outputType: "uint8array" })) as Uint8Array;
}
