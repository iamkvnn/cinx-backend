import type { TemplateLayout, TemplateMapping } from "../types.js";

const TWO_COLUMNS = new Set(["twoObj", "twoTxTwoObj", "twoColTx"]);

const has = (l: TemplateLayout, role: "title" | "body") => l.texts.some((t) => t.role === role);

// a template made outside Office often has no layout types: its layout names are the next best hint
const NAMED: Record<"title" | "bullets" | "compare" | "takeaway", RegExp> = {
  title: /\b(title|cover|opening|bìa|tiêu đề|mở đầu)\b/i,
  bullets: /\b(content|body|text|bullets?|nội dung)\b/i,
  compare: /\b(two|2|compar|comparison|so sánh|hai cột)\b/i,
  takeaway: /\b(section|divider|header|break|summary|chương|phân đoạn)\b/i,
};

/**
 * The layout each scene kind starts with (BR-AIS-12): title from the layout of type `title`, bullets from `obj` or `tx`, compare from
 * a two-column type, takeaway from a section header, and code on the bullets' layout. Without types, a layout's name decides
 * (cover, content, two columns, divider). A kind with no match falls back to the first layout that has a title and a body;
 * the instructor reviews and changes the result.
 */
export function autoMap(layouts: TemplateLayout[], types: (string | null)[]): TemplateMapping {
  const first = (types_: Set<string>, need: ("title" | "body")[]) => layouts.findIndex((l, i) => types_.has(types[i] ?? "") && need.every((n) => has(l, n)));
  // names only speak for a layout without a type: an Office "Title Only" (type titleOnly) is no title slide
  const named = (kind: keyof typeof NAMED, need: ("title" | "body")[]) => layouts.findIndex((l, i) => !types[i] && NAMED[kind].test(l.name) && need.every((n) => has(l, n)));
  const pick = (byType: number, byName: number) => (byType >= 0 ? layouts[byType].index : byName >= 0 ? layouts[byName].index : null);
  const fallback = layouts.find((l) => has(l, "title") && has(l, "body"))?.index ?? layouts[0]?.index ?? 0;

  const bullets = pick(first(new Set(["obj", "tx"]), ["title", "body"]), named("bullets", ["title", "body"])) ?? fallback;
  const twoBodies = layouts.find((l) => l.texts.filter((t) => t.role === "body").length >= 2)?.index ?? null;
  return {
    title: pick(first(new Set(["title"]), ["title"]), named("title", ["title"])) ?? fallback,
    bullets,
    code: bullets,
    compare: pick(first(TWO_COLUMNS, ["title", "body"]), named("compare", ["title", "body"])) ?? twoBodies ?? bullets,
    takeaway: pick(first(new Set(["secHead"]), ["title"]), named("takeaway", ["title"])) ?? bullets,
  };
}
