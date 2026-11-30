# Minimum table row heights

Unreleased source qualification under [#264](https://github.com/NuaForma/NuaForma/issues/264).

## Shared model

`PdfTableRow.minimumHeight` is an optional physical row advance in points, including its cell frame. The default is null, retaining natural sizing. Values must be finite and within 0–14,400 points. Existing Java constructor overloads remain available. This format-neutral setting stays in `nuaforma-pdf`, ready for a later ODT adapter; no dependency is added.

The measured row is at least this tall and may grow for its contents, spans or nested tables. TOP/CENTER/BOTTOM alignment distributes the available space using the existing cell policy. Normalization and page-band field reconstruction preserve the floor. A height-controlled row moves intact when the remaining page is too short; impossible floors fail rather than silently losing blank height. Content that exceeds a smaller floor retains the existing qualified fragmentation rules. Repeated headers and existing non-splitting/alignment limits still apply.

## Word source mapping

The reader accepts original `w:trHeight` measurements with `w:hRule="atLeast"`, or with the rule omitted. The omitted-rule behavior is qualified against actual Word exports. Word's minimum is a content-area measurement: the adapter adds resolved cell top/bottom padding and the applicable top border advance to obtain the shared physical floor. A zero minimum has no effect. Explicit `auto` is qualified only with zero measurement.

A direct `exact` height is qualified for a flat body row with plain empty cells. The row stays together and its physical height includes the greatest bottom cell padding. In eight A4 and Letter comparisons, the row height agreed with Word within 0.04 points. Exact heights that would clip content, inherited table-style height rules, malformed measurements and nonzero explicit `auto` remain outside the qualified subset.

## Regression coverage

`build_minimum_row_height_fixture.py` reproduces explicit-minimum and omitted-rule documents on A4 and US Letter. Each has three pages: short/large floors, natural content above the floor, vertical alignment, and a paginated table with repeated headers. Actual Word exports of both rule variants have identical pixels. Thirty-six text markers retain their page and horizontal position within 0.051 points; maximum vertical differences are 0.180 points on A4 and 0.201 on Letter. Assertions allow 0.21 points to account for coordinate rounding.

`NativeMinimumRowHeightTest` checks original-source diagnostics, atomic rejection, unchanged cleanup, Word text/geometry, embedded fonts and six initial golden pages. Standard PDF and PDF/A-1b/2b/3b are independently validated and match those pages exactly. The six new reference images have source/Word/golden checksums and review notes; they do not replace existing goldens. Shared Kotlin and Java tests cover the neutral API, copies, spans, nested tables, overflow and fragmentation.

Additional independent Word exports with row splitting enabled retain the same three pages on both papers. The real HTTP route also retains all six qualified native pages exactly for that variant. The normal combined build for source #261–#264 passes 1,538 tests (639 in the DOCX/PDF module and 303 in the shared PDF module), without failures or skipped tests. Real HTTP checks pass 112 golden profile pages and 52 negative cases. The unchanged local 250-document corpus retains nine PDFs and thirteen pixel-exact prior pages; nine minimum-height barriers advance to another explicit limitation. Corpus outputs are not Word-fidelity references.

Playground impact: generation and cleanup use the same reader, so qualified row floors no longer need removal. No additional UI, transport, fallback or release is introduced.
