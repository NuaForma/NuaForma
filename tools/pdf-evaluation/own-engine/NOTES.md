# Footnotes and endnotes

Issue [#57](https://github.com/NuaForma/NuaForma/issues/57), roadmap part 13. The complete local build/publication checks pass 849 JVM tests with zero failures/errors/skips, plus five independent Java/Kotlin consumers. A focused preflight covers 97.1% of changed executable production lines; remote checks and the actual Sonar Quality Gate remain authoritative for delivery at the exact source/merge revisions. Integration delivery is recorded in the feature pull request. No release, output profile or new dependency is introduced.

## Model and layout

The shared `nuaforma-pdf` artifact owns immutable `PdfNote` definitions, typed owning `PdfNoteCall` occurrences, definition-local `PdfNoteLabel` markers and physical separator geometry. Source adapters resolve numbering in source order; pagination never increments a counter. Definitions retain logical note/reference/label identities, ordinary reference fields can cite their label targets, and generated PDF links work in both directions. This prepares future semantic output; it does not implement tagged PDF or PDF/A level A.

Footnote pagination reserves a page-bottom area transactionally before accepting the owning body lines. Rejected placements do not consume a note. Continuations preserve line order, paragraph spacing/keeps and labels without duplication; the continuation rule spans the text area. Endnotes follow the main text, with a separate rule and continuation pages. Body text, actual fonts, tables, existing page bands and final page-count iteration reuse the existing layout machinery. All mutable reservation state belongs to the current conversion.

`PdfTextStyle.baselineShift` expresses physical glyph rise independently of the source format. The DOCX adapter resolves its qualified superscript typography before layout. Automatic spacing preserves the ordinary natural font box and expands it when a raised marker requires more room; existing documents without raised markers retain their previous geometry. A future ODT adapter can supply its own effective sizes, shifts, numbering and note policies without adding ODT-specific logic to PDF rendering.

## Qualified bounded source scope

- Ordinary DOCX footnote/endnote parts and relationships, independently numbered continuous decimal, Roman or alphabetic labels (and the bounded source #230 Chicago profile below), explicit starts and source IDs independent of display numbers.
- Page-bottom footnotes can span paginated sections with one document-wide starting value and number format. An explicit section restart resets that section's footnote counter. Each note stays with the section containing its call. Document-end endnotes require one paginated section. Inert source bookmarks and links retain the existing resource policy. Note calls in page bands, frames or notes reject explicitly.
- Paragraph text, inherited character/paragraph formatting, raised markers, explicit paragraph spacing, hanging indents, keeps/widows and qualified automatic line spacing. Notes cannot contain images, tables, nested notes, executable/general fields or a generated contents list.
- Atomic table rows can own calls. A plain splittable row with consistent borders and top-aligned cells can also own calls. The page reserves the notes from the lines that print there. If a fragment cannot fit with its owning notes, the fragment moves to the next page. A kept body heading can stay with the first fragment of a plain row or with the repeated header before the first data row moves. A single plain repeated header row with consistent borders can own a footnote. Its first occurrence reserves the note and receives the backlink. Later occurrences repeat the raised label. Nested or vertically spanning tables with notes require a complete current-page placement.
- A rectangular body picture with text permitted on its left can retain its placement when the affected lines are blank and the exclusion stays above the reserved footnote area. [Qualified fixed full-width frames](WORD_FLOATING_BANDS.md) can precede footnote-aware text flow.
- Custom marks, each-page restarts, section-end or beneath-text placement, visible continuation notices and arbitrary separator styling remain outside the qualified profile. The [note restart guide](../../../docs/native-list-spacing-compatibility.md) describes the supported Word settings. The qualified separator is a 12-point paragraph with a 144-point rule. Continuation width is the full text area.
- Existing document/page/output limits and cooperative cancellation apply; additional bounds include 500 used notes, 128 paragraphs per definition and 20,000 measured footnote lines. No additional renderer process is introduced.

## Verification and independent Word evidence

`build_notes_fixtures.py` generates deterministic synthetic A4, US Letter, multipage, long-footnote, long-endnote, automatic-spacing and atomic-table cases. The production DOCX reader supplies the neutral model; no separate test reader implements notes. `OwnEngineNotesTest` checks source numbers, actual PDF content, page counts, all long-note sentinels, named targets, backlinks and embedded fonts. The registered provider runs all cases through standard PDF and PDF/A-1b, 2b and 3b, with independent validation of the actual returned bytes. Model tests also exercise concurrent renders, keeps, repeated headers, invalid placements, impossible protected groups, page budgets and cancellation.

Genuine Word exports are created read-only from these synthetic sources with `export_word.ps1`; Word never saves changes back to the source. Sources, Word PDFs, export receipts, generated PDFs and page comparisons are retained separately as review evidence. Word PDF font-size quantization and glyph positioning are recorded separately from actual source formatting differences.

Additional A4 and Letter comparisons cover a row that fits, a row that moves intact and a row that divides across two pages. All six cases with separately colored heading edges retain the same table markers and footnote on each page as Word.

Eight further A4 and Letter controls with a kept body heading match Word's heading and row pagination. They cover a table that fits, a header left beside the heading at the bottom of the page, a heading and header that move together, and a first data row split after the heading. The measured markers differ from Word by at most 0.12 pt.

Eight A4 and Letter proofs with a note in a repeating header retain the same rows, raised labels and owning footnote page as Word. The measured markers differ from Word by at most 0.14 pt.

Eight more A4 and Letter proofs place the note at the first, second, middle or last line of a split row. Word and the native exports place every tracked line and its note on the same page. This includes a fragment that moves because the current page lacks room for its note. Measured markers differ by at most 0.14 pt.

When several calls would start in a fragment, the first can stay while later calls continue with their owning lines. Three two-note A4 and Letter controls reproduced Word's page membership for every measured row line and note. In the fourth, Word kept the second reference on page one and placed its note on page two. The native output placed both on page two.

Modern Word controls also cover explicit page breaks before blank and visible paragraphs, with and without footnotes. Applying the configured page-start spacing policy keeps the next visible baseline within 0.1 point of Word in these controls.

Generate the seven source cases and ordinary PDF comparison candidates with `./gradlew :nuaforma-docx-pdf:renderOwnEngineNotes`. Copy the source/candidate files to a fresh evidence directory before creating Word exports. Run the existing `compare.py` with `--word-bounds` for each pair; only `split-note` uses the explicit `--allow-content-differences` switch, followed by the stricter complete-note/body audit. Run `python3 tools/pdf-evaluation/own-engine/audit_notes.py <reference-root> <engine-root> <comparison-root> <fresh-output.json>`, where comparison directories are named `notes-compare-<case>`. The audit refuses stale PDF hashes and an existing output file. PDFs produced by this comparison task alone make no archival claim; the registered-provider test performs independent PDF/A qualification.

All seven genuine Word proofs agree in page count (eleven page pairs). A4, Letter, the ordinary multipage report, long endnote, automatic-spacing document and atomic table have the same normalized content and words on every page. Their maximum observed line-baseline difference is 1.152 points (about 0.41 mm; the automatic-spacing case); the exact-spacing cases stay within 0.78 points. The long-footnote proof has a known continuation-boundary difference: the engine places one additional 12-point line on the first page. The same line continues on the second page in Word. Neither version loses text or changes its style. `audit_notes.py` verifies the complete ordered note stream, every unique long-note sentinel, unchanged owning-body pagination, geometry, clipping and exact current evidence hashes. This remains an explicit fidelity limitation, not a claim of identical pagination. The table fixture explicitly disables cell paragraph widow control, as required by the existing qualified table profile.

Engine-only goldens add `document-notes` (one page) and `continued-footnote` (three pages), covering raised markers, both note kinds, bands, continuation rules and a note-only final page. All four new PDFBox and independent Poppler pages were visually inspected. The previous 22 PNGs, inventory prefix and font/logo inventory are byte-identical. These new files supplement independent Word comparisons and cannot be regenerated during normal tests.

## Impact

The existing DOCX/PDF provider gains the qualified note profile; there is no transport, configuration, dependency, output-profile or website change. The Playground uses the same public provider automatically; no new UI is required. Release artifacts remain unchanged until separately authorized. PDF/A-1a/2a/3a and PDF/UA qualification remain roadmap part 15b.

## Chicago numbering and automatic separators (source #230)

This source increment follows published 0.4.0-alpha.7. DOCX `chicago` note numbering uses Word's observed four-symbol cycle: `*`, `†`, `‡`, `§`, followed by doubled, tripled and further repeated symbols. Each note kind owns its counter, source IDs are not ordinals, and section overrides retain the existing continuous-numbering restrictions. Explicit starts remain supported. Actual emitted Chicago ordinals are limited to 1–128 so each label fits the existing 32-character neutral-note budget. A decimal override disables Chicago rather than leaking the previous format. Symbols use the caller's qualified font; no proprietary symbol font or fallback is introduced.

The reader additionally qualifies separator paragraphs with `line="240" lineRule="auto"` and absent or zero before/after spacing. Own synthetic Word exports show the same geometry as the previously qualified exact 12-point separator, including a larger default-font control. Other line heights, nonzero paragraph spacing, custom separator content, malformed hierarchy and visible continuation notices remain explicit failures. Initial and continuation separators keep the existing shared geometry; this does not claim arbitrary custom separator support.

Tests cover three symbol cycles, both note kinds, start/length bounds, independent style selection, exact/automatic pixel parity, malformed inputs, A4/Letter output profiles, cleanup retention and long-note text preservation. Actual Word export evidence is kept locally; original corpus documents and existing golden files are unchanged. Public models, dependencies, transport, runtime and Playground UI are unchanged. The Playground automatically uses the same qualified reader for conversion and cleanup.

Two exact-source A4/Letter HTTP controls with twelve Chicago footnotes over two pages were exported through Microsoft Word and reviewed page by page. All four page pairs retain identical normalized text; maximum measured line-baseline difference is 0.14 points and word-start difference is 0.24 points. Ordinary stroke/glyph rasterization differences remain visible in overlays. Three independent Word-only exact/automatic separator controls (ordinary text, larger default type and repeated symbols) have zero changed pixels at 144 DPI. These controls do not replace the existing long-note pagination limitation.

## Empty separator paragraphs in unused notes parts

A Word footnote or endnote part with only separator and continuation
policies may retain up to eight empty paragraphs after a qualified rule.
A missing or malformed rule still reports a source diagnostic. Parts
with actual note definitions retain the existing spacing rules.


## Footnote numbering across sections

Sections with `numRestart="eachSect"` use the document-wide starting value for their first footnote. An absent section setting or explicit `continuous` carries the running number forward. Word exports confirm that `eachSect` in document settings alone leaves the saved sections continuous. The DOCX adapter resolves these labels before pagination and keeps a distinct PDF link target for each note, including when two notes share a label. Different section formats or starts in the same document remain outside the qualified profile.

Policy-only footnote and endnote parts may also contain a known paragraph-style
reference on the first separator paragraph. The reference does not affect output
because there are no note definitions in that part. Separator structure is still
validated, and notes with actual definitions use the normal separator checks.
Independent Word and native PDF comparisons found identical pages within each
renderer with and without the reference, including a style with large spacing.
