# Horizontal text scaling and explicit page breaks

Current source adds `PdfTextStyle.horizontalScale` / immutable `withHorizontalScale(factor)` and `PdfPageBreak(style)` to the existing shared PDF model. Existing style constructors and copy methods retain their signatures and the new setting. No package or dependency is added; a future ODT adapter can reuse these neutral controls.

## Horizontal scaling

The default factor is one; finite factors from 0.01 through 6 scale glyph outlines and natural advances horizontally. Extra character spacing and kerning adjustments remain point-based. Vertical size, baseline, underline thickness and line height stay unchanged. Decorations, links and following runs use the resulting physical advances. Shaping caches include the scale and belong to each render.

The DOCX adapter resolves `w:w` through ordinary run/paragraph-style inheritance and explicit resets to 100 percent. Original namespaces, duplicates, attributes and values are checked before binding. Only integer percentages from 1 through 600 are qualified; malformed, zero or out-of-range input fails at its original source location. Existing complex-script and font-feature limits remain applicable.

## Explicit page boundaries

`PdfPageBreak(style)` keeps a physical boundary inside one logical paragraph, preserving identity, indentation, text styles and source offsets. DOCX `w:br w:type="page"` maps to that control. Consecutive controls deliberately retain blank pages; an ending control does not invent another paragraph-mark line before the next paragraph. Page bands and page fields follow the resulting physical pages. Ordinary wrapping breaks keep their existing behavior.

In equal-width body columns, `PdfPageBreak(style).withColumnAdvance()` moves text into the next column. From the last column, it moves to the first column on the next page. A DOCX column break at the end of a paragraph also moves the paragraph mark into the destination column, using one line of space there.

Body paragraphs use the shared flow engine; owning footnotes remain on the page containing their call. Page-count, text, cancellation and control budgets remain active. Word ignores saved inline page and column break markers in ordinary body table cells. NuaForma follows that behavior for those cells and retains their surrounding text and soft line breaks. Frame, page band, note and linked or directed text restrictions still apply to inline page boundaries. Wrapping around body frames remains separate. Single-page foundation rendering requires a paginated flow to use this control.

A plain body paragraph containing only a hard page break can have compressed automatic line spacing of 0.05 lines or less. It advances the page without reserving an empty line or carrying its paragraph spacing forward. The minimum physical height still applies to visible text lines.

An unmarked leading page break can also move an ordinary body paragraph with a note call and an active keep-with-next or keep-lines rule. The note stays with its call on the new page. Word exports that use a leading inline break and the corresponding paragraph-level page break have identical pages for both keep rules on A4 and Letter.

## Word controls and golden files

`python3 tools/pdf-evaluation/create_scaling_break_fixtures.py <fresh-directory>` builds inert A4/Letter sources and refuses an existing output directory. Genuine Word exports retain unchanged source hashes. Fourteen controls cover natural/compressed/expanded widths, tracking, kerning, inheritance/reset, wrapping, decorations, leading/trailing/consecutive page boundaries and shaded paragraphs split across pages. All 28 Word/native page pairs were visually reviewed before initial native references were authored.

The longest scaled wrapped line accumulates a measured horizontal marker difference of 0.312 point from Word; page-break controls stay within 0.061 point horizontally. New scaling controls specify a 0.35-point horizontal comparison bound; existing fixture bounds stay unchanged. Vertical differences remain below 0.143 point. Complete content, paper dimensions, embedded fonts and exact native reference pixels at 96 dpi are independently asserted. No masks are used and no established golden image was replaced. This permits small font-width differences and does not claim pixel identity between Word and the native engine.

The Playground shares the provider semantics and needs no separate control. Qualified rejection reasons remain visible in development diagnostics; production retains its redacted policy. These are source capabilities, not a claim about an already published release.
