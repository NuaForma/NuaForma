# Preferred table widths

Source issue #259 extends the existing `nuaforma-pdf` model with `PdfTableWidthPolicy.AUTO_FIT`, optional `preferredWidth` on `PdfTable` and `PdfTableCell`, and immutable `PdfPreferredWidth.points(value)` / `.percent(value)`. No artifact or dependency is added. These are alpha source APIs; publication is separate.

## Shared model

Physical preferences use points, from zero through 14,400. Percentages use ordinary percentages, from zero through 100. Values must be finite. A missing preference leaves size negotiation to the content. Table percentages refer to the containing content width; cell percentages refer to the preferred/resolved table width. They are preferences, not clipping rectangles or a command to scale text.

`FIXED` retains the supplied grid and its existing validation. `FIT_CONTENTS` retains the existing unwrapped text-only profile. `AUTO_FIT` accepts nonnegative grid hints, measures intrinsic content with the same font metrics and word boundaries as paragraph layout, combines cell/span requirements, and negotiates preferred column widths inside the containing width. Text wraps normally. Minimum content that cannot fit fails explicitly; this bounded profile does not clip images or split unbreakable strings to imitate every Word fallback. Automatic-width cells can measure qualified plain terminal default tabs. Interior or decorated tabs and floating images remain outside that profile. Existing cell, row, nesting, pagination, font and resource limits remain in force.

The width belongs to the current page, band or parent cell. Layout state remains request-local. Immutable document transformations and page-field resolution retain both table and cell preferences. The model contains no Word-specific objects and can also serve a future ODT reader.

## DOCX translation

Omitted `w:tblLayout` selects automatic layout. Qualified automatic tables preserve physical `dxa` and `pct` preferences from `tblW` and `tcW`; absent or zero-valued `auto`/`nil` dimensions do not impose a preference. DOCX percentages are integer fiftieths of a percent: `4000` becomes 80%, not 4,000%. Explicit fixed layouts retain the existing consistent physical-grid checks. The previously qualified all-automatic, unwrapped fixture remains on its existing `FIT_CONTENTS` path. Legacy Word alignment includes outside cell padding in the page-relative percentage reference; the adapter resolves that top-level preference into physical points for the current section before handing it to the neutral engine. Modern alignment retains the percentage. Specified/inherited complete cell margins remain required; no unqualified default-padding substitution is introduced.

Unknown units, malformed dimensions, unsupported structures and dimensions beyond the bounded profile fail with source diagnostics. Original width/layout attributes are checked before DOCX binding so serialization cannot silently discard an invalid attribute. This does not authorize external resource loading, font substitution or ignoring unsupported source features.

Microsoft documents table widths as preferences that can be overridden by shared-grid and content requirements: [table width](https://learn.microsoft.com/en-us/dotnet/api/documentformat.openxml.wordprocessing.tablewidth), [cell width](https://learn.microsoft.com/en-us/dotnet/api/documentformat.openxml.wordprocessing.tablecellwidth), [units](https://learn.microsoft.com/en-us/dotnet/api/documentformat.openxml.wordprocessing.tablewidthunitvalues). The source qualification is bounded; it is not a claim of implementing every Word automatic-layout behavior.

A modern, left-aligned body table can retain a stored grid wider than the text area when the total agrees with its declared table percentage and every saved cell or span agrees with its own proportion. This case uses the resolved grid and can enter the page margins. Both physical page edges remain bounds. Cell percentages retain the existing 100 percent maximum.

## Qualification

`PdfAutoTableWidthsTest` exercises real wrapping, physical/percentage context, merged cells, immutable reconstruction, embedded fonts and explicit overflow. `JavaPdfEngineTest` exercises the Java factories and constructors. `NativePreferredTableModelTest` checks DOCX translation and invalid source values. `NativePreferredTableTest` exercises actual generation and independent validation for all four supported PDF profiles.

`tools/pdf-evaluation/own-engine/build_preferred_table_width_fixture.py` reproducibly creates A4/Letter probes for physical, percentage, implicit automatic and merged-cell tables. Microsoft Word references use the repository Liberation Sans faces and retain source/PDF/font hashes. Existing golden files must remain unchanged; initial references require rendering and review before adoption. The combined normal build passes 1,563 tests with no failures, errors or skips. All 26 synthetic markers per paper remain within 0.080 points horizontally and 0.170 points vertically of Word. The unchanged local 250-source corpus retains nine complete PDFs and 241 explicit rejections; all nine prior PDFs and thirteen pages remain pixel-exact. Passing an earlier table barrier does not imply complete conversion or Word fidelity for a corpus document.

Playground impact: the existing generation and cleanup paths use this same source reader and shared renderer. No new switch, UI, production fallback or release is introduced.

## Additional source spellings and omitted indents (#259, #267)

Qualified source now accepts bounded decimal `dxa` spellings, truncating positive fractional twips exactly as Word does. Literal percentages such as `33.3%` require `pct` units and an exact integer fiftieth after conversion. Original attributes are validated before canonicalization for integer-only DOCX binding; duplicates, wrong namespaces, unknown units and out-of-range values remain explicit failures. `auto`/`nil` still require zero. This does not change the neutral width API.

For top-level legacy Word tables, an omitted effective `tblInd` differs from explicit zero: the former places the table at the containing origin; explicit zero retains the existing cell-padding adjustment. Inherited declarations retain their meaning. Mode 15 and nested-table behavior are unchanged. Independent Word probes cover omitted/12/14/15 compatibility modes, omitted/explicit zero and A4/Letter, with complete glyph-position differences below .21 points.

`NativePreferredWidthSpellingTest` retains the existing width goldens for literal percentage, integer-decimal and fractional-twip sources. `NativeImplicitTableIndentTest` owns sixteen new synthetic sources and actual Word references. These are source qualification additions, not a published release or a claim that every automatic table layout is supported. The Playground uses the same reader; no new option or dependency is introduced.

## Physical AutoFit cell width protection

In a top-level automatic table, an enabled [Word cell no-wrap setting](https://learn.microsoft.com/en-us/dotnet/api/documentformat.openxml.wordprocessing.nowrap) protects a positive physical preference on a single, unmerged cell. Other columns first shrink toward their intrinsic minimum. The table may grow beyond its overall preference where the containing width permits. If the protected preference still cannot fit, the containing width takes priority. Text continues to wrap at its normal opportunities. For fixed layouts the toggle has no effect. Automatic cells with percentage or unspecified widths have different no-wrap semantics and remain outside this profile.

The neutral model exposes this priority through immutable `PdfTableCell.withProtectedPreferredWidth(enabled)`. It applies during automatic grid sizing and does not change existing cell constructors. Playground generation and cleanup use the same reader.

## Terminal default tabs

Automatic tables can retain trailing default tabs on otherwise ordinary left-aligned text. The controls are excluded from intrinsic width measurement. Preserved spaces before a terminal tab remain in the line. The ordinary PDF layout verifies that the computed stop fits the resolved cell. The qualified case uses the preceding text's font and formatting, with no explicit stops or decoration. Interior, leader, other alignment and overflowing tab cases retain an explicit diagnostic.

## Table-level shading without cell spacing

[Word applies table-level shading to the gaps between table cells](https://learn.microsoft.com/en-us/openspecs/office_standards/ms-oi29500/ee110ab2-af6a-4ee8-923d-9a12a2fe65ab). With contiguous cells, a qualified direct table-level clear fill is preserved in the source and contributes no PDF paint. Explicit or styled cell fills still paint their own cells. Inter-cell spacing and unqualified patterns or shapes remain source-diagnosed.

## Whole-grid width protection

A cell occupying a single row and spanning the full grid of a qualified top-level AutoFit table may protect its combined physical width. Where the table has a physical preference, it is raised to at least the span's preference, subject to the available page width. Column negotiation still takes place separately. Partial spans and percentage-based tables with this whole-grid toggle remain explicit source rejections.

A cell with the clear shading pattern and an explicit RGB fill paints that fill.
The unused foreground may be automatic, absent or a valid RGB value. Patterned
shading and unqualified foreground combinations still report a source error.

## Empty zero-height paragraphs after a table

An empty body paragraph immediately following a table can specify zero automatic
line height without contributing a line to the PDF. The qualified paragraph has
no content, paint, spacing or pagination effect. Nonempty and visibly spaced
paragraphs retain a source diagnostic.

## Nil table indentation

A nil table indentation with an explicit zero measurement leaves the indentation
unspecified at its level. Word can use an inherited physical indent. Legacy
Word therefore treats a nil setting differently from a physical zero indent.

## Missing table-default cell margins

Modern Word tables in body flow can omit their cell margins entirely. For
uniform table borders, the supported default is zero top and bottom margin
and a horizontal clearance of at least half a point, increased to half the
border width when that is wider. Explicit table and cell margins continue
to participate in the normal source hierarchy. The qualified default covers
body tables with ordinary uniform borders.

## Embedded theme colors on solid borders

Ordinary solid table and cell borders can select a color from the embedded Word
theme. A qualified tint or shade adjusts the active palette color even when
the cached RGB value differs.
The existing physical border and conflict rules apply to the resolved color.

## Independent visibility of grid edges

Modern, left-aligned body tables with a flat grid can paint outside and inside
edges independently when the visible edges share one solid stroke. A table
style supplies any edges left unspecified by the direct table properties.
A direct absent edge can hide that side while retaining the other styled edges.
This profile uses resolved cell margins and ordinary, unmerged cells.

## Full-width text-relative table anchors

A single fixed, left-aligned body table that fills the text width within a
quarter point can use the qualified text-relative anchor with nonoverlap.
Word places this table in body flow because there is no room beside it.
The A4 and Letter controls place the same rows on the same pages near a
page boundary. General floating tables that require side wrapping retain
a source diagnostic.

A centered table that reserves space in ordinary body flow can continue
onto the next page. When its first row moves to a fresh page, the table
keeps its starting offset. Once rows have already printed, continuation
rows start at the normal top of the body area. A centered table with larger
side gaps inside the text column requires blank flow to an explicit page break.

A centered text-relative table can extend into both margins when the grid
and border fit within the physical page. Word retains ordinary body text
that fits above its anchor. This also applies to an automatic table when
its saved point widths match the complete grid. Four Word and native
PDF/A-3b controls retained the same text order. The table marker's relative
position differed by at most 0.84 pt horizontally and 0.04 pt vertically.

When the anchored table covers the complete text column, a paragraph
line or following ordinary table that would intersect it moves below it.
Content that fits above the anchor retains its position. Three Word and
native PDF/A-3b controls preserved the positions relative to preceding
text within 0.08 pt vertically, including the case where an ordinary
table starts immediately after a paragraph above the anchor.

A single text-relative table that almost fills the text column can use
Word's default left margin or its explicit left margin alignment. The
stored vertical offset and a resolved automatic grid are retained. For
right alignment, a wide table can use the left margin while its right
edge stays at the text margin. Both use the same flow exclusion as wide
centered anchors. The adapter checks the outer border against both
physical page edges.

A qualified automatic floating grid with colored cell edges can keep its
saved widths when every row declares the same point-based preferences.
The row preferences must agree with the saved total width and differ by
at most 3 points per column. The saved columns continue to position the
borders.

A right-aligned table in Word compatibility mode 14 can extend past the
right text margin by its right cell padding. The supported anchor has no
vertical offset and cannot overlap other anchors. Five Word and native
PDF/A-3b controls with different padding and uniform borders placed the
table and following text within 0.05 pt of the Word markers. An all-zero
row-level look mask has no effect when the table has no conditional style
regions. The controls with and without that mask rendered identically.

Later rows in the same legacy floating table can omit the first column
when they declare the exact width of the skipped grid slot. The remaining
cells keep their column positions and may suppress the edge next to that
slot or retain matching horizontal rules. Four Word and native PDF/A-3b
controls retained the position of the following text. Measured vertical
differences across the table and following text were at most 0.06 pt.
Those horizontal rules can use a different color from the main grid at
the same width. Word and the native renderer both kept the darker stroke
at a shared boundary and painted the explicit red or white exterior rule.

## Optional hyphens in automatic cells

An optional hyphen contributes to the minimum width only when its break is
taken. The unbroken width excludes the mark. The renderer measures the
visible hyphen in its own text style and keeps the existing handling of mixed
scripts, positioned objects and tabs.

## Protected widths that extend into the margin

A modern left-aligned body table can reuse its saved grid when a negative
indent and matching physical cell widths place its outer edge in the right
margin. The table and protected horizontal spans must agree with that grid.
The measured content and strokes must fit inside the physical page.

For a flat body table with multiple inline tabs or an explicit tab stop,
the same geometry can use fixed column widths when the saved grid agrees
with the point widths on the table and in each row. The tabs are then
positioned during normal line layout inside each cell. Both outside edges
must fit on the physical sheet.

## Rounded fixed column widths

Complete fixed tables can retain their saved grid when each physical cell
preference exceeds its grid column by at most one twip and the declared table
width is within the sum of the column rounding. This also qualifies centered
legacy tables with one common stroke on the top, bottom and inner horizontal
edges and explicitly suppressed vertical edges. Merged, omitted and nested
cells still require their own qualified grid rules.

Two identical, valid explicit layout settings can be treated as one setting.
Conflicting layout settings remain ambiguous and are reported at their source.
For a fixed body table with automatic overall width, complete rows that all
declare the same physical cell widths can redistribute the saved column widths.
Their total must agree with the saved grid.

## Empty table properties in conditional styles

A qualified conditional table region can contain an empty table-property block.
It leaves the region's paragraph, text and cell properties in effect.
Table-wide conditional properties with attributes or content retain a source
diagnostic.

## Explicitly suppressed grids and implicit cell margins

A modern, flat body table with one uniform grid stroke can override all edges
of all cells with explicit absent strokes. Word uses the equivalent borderless
table, including the borderless default padding and width calculation.
Identical cell and table strokes can also share the same implicit padding.
Other cell-border combinations retain the existing qualification.

In a modern, flat, left-aligned body table with matching explicit column and cell widths, a cell can replace an individual table edge with its own solid stroke or suppress it with an explicit absent stroke. The remaining edges inherit the table's strokes. This applies to fixed tables and automatic tables whose saved physical grid is corroborated by the cell widths.

A complete, explicitly outlined automatic single-column table with matching physical table, grid and cell widths can retain its saved width into the right margin when its left edge is slightly offset into the left margin. The table must remain within the physical page.

Qualified vertical merges retain the originating cell's top edge and the final continuation's bottom edge. In a modern unstyled body grid with matching physical cell widths, a single outline stroke and no interior horizontal table rule, an ordinary adjacent cell can supply its own matching horizontal rules. The originating cell's alignment governs a merged cell whose continuation paragraphs are empty and unpainted.

## Cached table condition flags

Word print rendering uses the actual table regions and look settings. Qualified
condition flags in row, cell and paragraph properties remain in the source
package and do not override those calculated regions in the PDF.

## Paragraph pagination inside table cells

Widow control keeps at least two physical lines of a paragraph together at
both ends of a split row. A two- or three-line paragraph stays intact. A longer
paragraph can split where two or more lines fit on each side. The cell retains
its measured line boxes, and the row cut must satisfy the constraints of every
cell. Word exports on A4 and US Letter cover two- through four-line paragraphs
in column-spanning cells.

Keep-lines remains qualified on single-line paragraphs. Multiline keep-lines,
paragraph-to-paragraph keeps and explicit page breaks retain their diagnostics.

## Vertical cell alignment in split rows

A complete cell that fits in the first physical fragment of a split row can
use top, center or bottom alignment within that fragment. Content split across
fragments starts at the top of each fragment. The available height includes
the row frame, and cell content keeps its existing clipping bounds. Word
exports on A4 and US Letter cover each alignment with a shorter sibling cell.

## Uniform conditional styles across a column span

A horizontal span in a modern body table can retain its conditional formatting
when each covered grid slot resolves to the same table-style layers. A span
whose slots select different layers retains its diagnostic. A4 and US Letter
Word exports confirm the shared row fill and text formatting against a directly
formatted control.

A centered automatic table with a complete shared physical grid keeps its
alignment when a row records a left-justification exception. The reader
requires matching widths in every row. Other row justification exceptions
retain a diagnostic. A4, US Letter and a multipage Word report corroborate
the common table placement.

In a qualified flat physical grid, a direct cell edge explicitly set to
none with zero width suppresses that edge just like a nil declaration.
It still differs from an omitted cell edge, which may inherit the table
stroke. A4 and US Letter Word controls verify the two explicit spellings.

A single near-full-width centered floating table can reserve its height in its
own paginated section, even when a later section uses different paper geometry.
A4 and US Letter Word controls include a following landscape section and
document-wide footnotes before or after the table.

A flat page-band table with a single top rule can repeat the same stroke
on its cells. The inherited and direct widths and colors must match. The
existing bottom-edge policy remains in effect, including an explicit
bottom suppression.

Word can retain a complete physical grid in an automatic table whose final
rows omit one narrow trailing column. The adapter uses that grid only when the
overall and spanning cell widths agree with it and every omitted width matches
the saved column. A4 and US Letter Word controls agree with explicitly fixed
tables, including ordinary wrapping inside a cell.


The adapter also keeps the saved physical grid of a two-column automatic table
when its first row omits a narrow leading column and the remaining rows each
span both columns. The saved table width, first cell width, spanning cell
widths and omitted width must agree with the grid. The leading omission
remains visible and retains the eligible cell rules. Word controls on A4
and US Letter produce identical output with the same grid explicitly fixed.


Modern body tables with a corroborated physical grid can use direct dashed
cell edges at the qualified half- and three-quarter-point source widths.
The PDF uses the stroke widths and dash patterns observed in Word on A4
and US Letter. On those controls the endpoints of long horizontal strokes
differed from Word by up to 1.32 points. The engine keeps separate dash runs
at adjacent cell boundaries and applies Word's low conflict weight for
dashed edges. [Microsoft's cell border precedence](https://learn.microsoft.com/en-us/openspecs/office_standards/ms-oi29500/7c791c5d-44c3-4fe8-abdd-8f136761bb93)


A fixed body table saved with a percentage preference can retain a trailing
omission expressed as a percentage. The saved percentage must agree, within
half its source unit, with the omitted portion of the physical grid. A
25-page Word control retained the same appearance when the two qualified
omissions used the corresponding explicit twip widths.


An ordinary body table can retain uniform direct double borders when all
six saved edge rules use the same color, half-point source bands and zero
spacing. Each cell width and any horizontal span must agree with the saved
physical grid. Word exports of three samples and both A4 and Letter controls
were pixel-identical after making that grid explicitly fixed. The two
renderers both paint .48-point bands in the paper controls.

## Saved column widths past the right text margin

A positively indented, left-aligned Word table can retain its automatic layout declaration and place its saved physical grid partly into the right margin. For a qualified plain body table, the declared table width and every direct cell width must agree with the grid. The table still has to fit on the physical page. A seven-page Word counterfactual retained the same pixels and text when the measured automatic table was explicitly marked fixed.

## Bottom-to-top cell text

A fixed body table can use `w:textDirection` values `btLr` or `lr` for a single top-aligned text paragraph. Paragraph alignment applies along the rotated reading direction. The cell margins, grid, shading and borders remain in the page coordinate system. Merged cells keep the origin's direction and the rotated text stays on one page. Other vertical writing modes and rotated content requiring wrapping remain unqualified. [Word table text directions](https://learn.microsoft.com/en-us/openspecs/office_standards/ms-oi29500/ad8ec7f9-73a3-41aa-b193-562caeda1103)

In ordinary flat body tables, fixed row heights can retain visible text when all content fits the saved physical row. The formatter reports the required and available heights when the text would otherwise be clipped.

A page-band table with a uniform inherited grid can suppress that grid when each row has all four cell borders explicitly set to `nil` or a complete row exception suppresses all six edges. A full-span cell can use the second form. Mixed visible edges remain outside this qualification.
