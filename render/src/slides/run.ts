import { printPayload, withPageStyle, type BuildDeps } from "../build.js";
import { failed, diagnostic, short } from "../outcome.js";
import type { BuildResult, LessonBuildRequested } from "../types.js";
import { buildPptx, PPTX_CONTENT_TYPE } from "./pptx.js";
import { buildTemplatePptx } from "./pptx-template.js";
import { drawsLayouts } from "../style/layout-resolve.js";
import type { DeckLogos } from "./pptx-layout.js";

/** The logo images a layout set's `logo` region draws; one that cannot be read is left out and the region shows the style's name. */
async function fetchLogos(request: LessonBuildRequested, deps: BuildDeps): Promise<DeckLogos> {
  const logos: DeckLogos = {};
  for (const side of ["light", "dark"] as const) {
    const key = request.style?.logo?.[side];
    if (!key) continue;
    try {
      logos[side] = await deps.store.get(key);
    } catch (err) {
      deps.log(`build ${request.buildId}: logo ${key} cannot be read, the PPTX leaves it out: ${diagnostic(err)}`);
    }
  }
  return logos;
}

/** The PPTX on the template's own master when the style has one (BR-AIS-14), else the plain PptxGenJS deck. */
async function buildSlidesPptx(request: LessonBuildRequested, deps: BuildDeps): Promise<Uint8Array> {
  const lesson = { lessonTitle: request.lessonTitle, language: request.language, scenes: request.scenes, style: request.style };
  const template = request.style?.template;
  if (template?.sourceKey) {
    let source: Uint8Array | null = null;
    try {
      source = await deps.store.get(template.sourceKey);
    } catch (err) {
      // the instructor may have deleted the template since; the style keeps its layouts, so the deck is still made, on the plain layout
      deps.log(`build ${request.buildId}: template ${template.sourceKey} cannot be read, the PPTX uses the plain layout: ${diagnostic(err)}`);
    }
    if (source) return buildTemplatePptx(source, lesson, template.mapping);
  }
  return buildPptx(lesson, drawsLayouts(request.style, request.scenes) ? { logos: await fetchLogos(request, deps) } : {});
}

/**
 * A SLIDES build: the PDF is cinx-web's print page in `slides` mode (one landscape scene per page); the PPTX is drawn here
 * with real text boxes and the narration in the notes. Both are uploaded before the build completes.
 */
export async function runSlidesBuild(request: LessonBuildRequested, deps: BuildDeps): Promise<BuildResult> {
  const { buildId } = request;
  const { pdf: pdfKey, pptx: pptxKey } = request.outputKeys as { pdf: string; pptx: string };

  let pdf: Awaited<ReturnType<BuildDeps["renderer"]["render"]>>;
  let pptx: Uint8Array;
  try {
    pdf = await withPageStyle(request, deps, (style) => deps.renderer.render(printPayload(request, style, "slides")));
    pptx = await buildSlidesPptx(request, deps);
  } catch (err) {
    deps.log(`build ${buildId} could not be rendered: ${diagnostic(err)}`);
    return failed(buildId, "RENDER_FAILED", short(err));
  }
  try {
    await deps.store.put(pdfKey, pdf.pdf, "application/pdf");
    await deps.store.put(pptxKey, pptx, PPTX_CONTENT_TYPE);
  } catch (err) {
    deps.log(`build ${buildId} could not be uploaded: ${diagnostic(err)}`);
    return failed(buildId, "UPLOAD_FAILED", short(err));
  }
  return {
    type: "completed",
    event: {
      buildId,
      files: [
        { role: "pdf", key: pdfKey, contentType: "application/pdf", bytes: pdf.pdf.byteLength },
        { role: "pptx", key: pptxKey, contentType: PPTX_CONTENT_TYPE, bytes: pptx.byteLength },
      ],
      ...(pdf.pages > 0 ? { pages: pdf.pages } : {}),
      rendererVersion: await deps.rendererVersion(),
    },
  };
}
