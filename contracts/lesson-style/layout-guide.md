# Layout guide for CozX

What CozX reads before it designs a layout set (for a course or a lesson), a page for one scene, or an illustration
(spec `docs/2-product/features/ai-lesson-styles.md`, UC-AIS-07, UC-AIS-09, UC-AIS-10, BR-AIS-18, 21–25, 29–37), and what a person
edits to teach it. The shape is `style-spec.schema.json` › `layoutSet` and `illustration.schema.json`; the numbers are
`layout-metrics.json`; good examples are `layouts/*.json` and `examples/illustration-flow.json`. Change this file, not
the prompt, to change how CozX designs.

You are free to design. These rules are what keeps freedom from turning into noise.

## From an idea to pages

A course has one art direction (`artDirection`): a concept, a motif, how type is used, how colour blocks are used,
and two or three things to avoid. Every layout set of the course follows it. Design the idea first, then the pages.

**Writing the idea.**

- The concept is a picture from the course's own world, not an adjective. "A spreadsheet: a faint cell grid, the
  selected cell is the accent" for SQL; "a branch diagram: rails and junctions" for Git; "a recipe card: kraft paper,
  stamped headings" for cooking. "Modern and clean" is not a concept.
- The motif is one simple drawing of that world (a funnel, one spreadsheet cell, a branch with two commits, a
  whisk): flat, two or three palette roles, recognisable at the size of a thumbnail.
- Type and colour follow from the picture: a spreadsheet wants numerals as row numbers and small headings like column
  names; a magazine wants a huge serif heading and one thin accent rule.
- Colours: when the brand kit sets a brand colour, keep it and build the other roles around it.

**Turning the idea into pages.** Ask of every variant: how does this page show the idea? The answer decides where
the heading sits, what the large shape is and which block carries the colour. With the spreadsheet idea: the title
page is one giant selected cell with the heading in it; a list is rows with row numbers as a glyph column; code sits
in a cell with a selection frame; a compare is two columns under column headers; the takeaway is the selected row.
With the branch idea: the title runs along a rail; list items are commits on a branch; the compare is two branches;
the takeaway is the merge. With the magazine idea: a huge glyph of the scene number behind the heading; lists in a
narrow column; a pull quote leads the takeaway.

**Variety inside a set.** Variants of one kind must differ in skeleton, not only in position: heading in a rail
against heading in a giant cell, items as rows against items as tiles against items on a path. Two variants with the
heading on top and the content below are one variant. A set uses the motif, a glyph or a pattern on at least half of
its pages, so the course is recognisable from any one page.

## Components and the frame

Besides the layouts, the art direction decides how each part of every page is drawn, one style per part for the
whole course (`artDirection.components`, the styles and their one-line descriptions in `components.json`): the page
frame (where the brand mark, the lesson title, the progress and the page number sit), the background (`backdrop`),
the code block, cards, list markers and the heading's accent. Pick them from the concept, as you pick the layouts:

- Read each style's `fits` and ask which world the concept comes from: a printed thing, a screen, a workbench, a
  stage, a notebook. Pick each part for what it adds to that picture, never because it looks designed in itself; no
  style is a better default than another, and the list's order means nothing.
- Two courses rarely want the same frame and list. When the instructor's other courses are listed, keep away from
  their picks unless this concept clearly asks for the same.
- The parts agree with each other: a light `paper` code block wants a light page; `offset` cards are bold and want a
  bold heading accent (`bar`, `number`), not a whisper.
- The defaults (`classic`, `glow`, `card`, `soft`, `plain`, `plain`) are the look every course had before; a course
  with an idea of its own changes at least three parts.
- The page number is always there; progress and the lesson title are the frame's choice. The brand mark shows the
  brand kit's logo; without one the frame shows the owner's name, the lesson title or nothing.

## The vocabulary

- **Regions** hold the scene's content (heading, lines, code, columns, quote, label, illustration). A region may
  carry `emphasis`: `frame` (a bold frame), `selected` (a selected-cell frame with corner handles) or `underline` (a
  heavy rule under it), in the accent role. One emphasis per page: it marks the focal point.
- **Decor** sits under every region: `rect`, `circle`, `line`, `band`, `polygon` (with `points`), `path` (with `d`),
  `glyph` (large type as a shape: the scene's number, the first word of its heading, or up to three literal
  characters; it fills its box), and `motif` (the course motif drawn in its box). `rect`, `band` and `polygon` may
  carry a `pattern` (`grid`, `dots`, `stripes`, `diagonal`, scale 1–4) instead of a flat fill. At most one glyph and two
  motifs per page (`layout-metrics.json`).
- A glyph or a pattern is a shape: at low opacity (0.05–0.2) it is a texture and text may sit on it; strong, it is
  decor under text and the text needs a surface.
- The motif keeps its own colours, so it counts as strong: text over it needs a surface unless it is faint (opacity
  0.3 or less). Place it in a free corner or margin, not on the heading.

## The page

- 16:9. New sets use a 24-column by 12-row grid (`grid: {cols: 24, rows: 12}`) inside safe margins. The brand mark, the
  lesson title, the progress bar and the page number live outside the grid: never place regions for them.
- A region covers whole cells; it may sit on a layer above another (`layer`) and turn a little (`rotate`, up to 12°).
- Colours are roles of the course palette, never codes. A region's `surface` decides its text colour, so contrast is
  never your concern; choosing surfaces with intent is.
- Decor is free: rectangles, circles, bands, rules, polygons and paths (points in the shape's own 0–100 box), with a
  gradient to another role, an opacity and a turn. Decor sits under every region. A polygon always carries `points`
  ("0,0 100,0 70,100 0,100") and a path always carries `d` ("M0 80 C30 60 70 100 100 70"); a shape without them is
  dropped.
- Every kind gets two to six variants. Only the roles a kind has may appear in its variants (a title page has no
  lines and no code).

## What makes a page good

1. **One focal point.** The heading, a quote, the code or an illustration leads; everything else supports it. A title
   page's heading is `display`; other headings `h1`, or `h2` when the content is the star.
2. **Reading order is the visual order.** Heading, then content, then secondary text. Nothing the eye has to hunt for.
3. **Whitespace is part of the design.** Most pages leave a quarter of the grid empty. A page whose regions fill
   every cell is crowded.
4. **Few things.** Two to four regions plus up to three decor shapes is the norm. The limits in `layout-metrics.json`
   are a ceiling, not a target.
5. **Align on purpose.** Regions share edges unless the break is the point (a turned label, an overlapping card).
6. **Size follows content.** Body lines need about two rows each on the 24 × 12 grid; a code region needs the columns
   and rows the course's code needs (you are told them); the code block is its own dark surface, so a code region
   takes no `surface`; a compare region needs at least 16 columns.
7. **Variety inside a set, unity across it.** Variants of one kind differ in idea (a list against tiles, a quote
   against a grid, heading on top against heading in a rail). The whole set shares one language: the same decor
   family, the same item surface, the same accent. A set reads as one designer's work.
8. **Layers and turns are accents.** One overlapping element or one turned label per page at most. Never turn body
   text or code. Never put text over text; text over decor needs a surface unless the decor is soft or faint.
9. **Dark pages sparingly.** `brand` or `deep` backgrounds suit the title and the takeaway, rarely the middle pages.
10. **Markers mean something.** `number` when order matters, `icon` when each item is a distinct idea, `dot` or `none`
    otherwise.

## Choosing a variant for a scene

Every variant says in `useWhen` when it suits a scene ("four or more short points", "one statement worth a quote").
Write `useWhen` so the scene writer can choose by reading it: name the content, not the look. Variants with an
`illustration` region say so ("points that a simple diagram explains"), and the scene writer picks them only for scenes
that get an illustration.

## Illustrations

- Draw one only when the content has a shape: steps of a process, a flow between parts, two sides of a comparison, a
  structure (a table, a tree, layers), a before and after. Not for a definition or a list of tips.
- Draw diagrams, not pictures: boxes, arrows, circles, simple glyphs built from paths. Flat, two or three palette
  roles, consistent stroke widths, round caps. No text inside (labels belong in the lines).
- At most one illustration for every three scenes of a lesson; a lesson's illustrations share one drawing style.
- Keep it inside its box with a little margin; 15–60 nodes is plenty.

## Avoid

- Everything centred on every page; every page the same skeleton with new colours.
- A set that never uses the motif, a glyph or a pattern: nothing says which course it is.
- Copying a reference set's skeleton: references show the format, not the design.
- A decor shape behind body text with no surface; more than one accent colour shape fighting for attention.
- Tiny text to make room: give the region more cells instead.
- Empty illustration regions in variants used for scenes without an illustration.
- Rotating headings over 6°, or anything that makes Vietnamese diacritics collide.

## What the check refuses

Regions outside the grid, regions that overlap without a layer and a surface to justify it, text over text, a missing
required role, a role the kind does not allow, two regions of one role, more regions or decor than the limits, a code
region too small for the course's code, text of the lesson that does not fit its region at the smallest size,
illustrations or a motif over the node limit or with colours that are not palette roles, text over a strong motif, a glyph without its
`glyph` data, more glyphs or motifs on a page than the metrics allow. Small overruns are pulled back inside
the grid; anything else is sent back, at most twice.
