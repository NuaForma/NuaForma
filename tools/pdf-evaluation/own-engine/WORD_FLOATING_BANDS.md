# Floating Word stories and cleanup (#203, unreleased source)

This source change addresses a cleanup report that removed an anchored image, paragraph-mark highlighting and a complete footer. Four later relationship/content-type removals were consequences of removing that footer. The private document was unavailable; all fixtures are generated from existing public synthetic resources. No private document or existing golden file is changed.

## Supported source and layout

- Qualified images with `wp:anchor` and `wrapNone` can occur in body paragraphs with notes and in header/footer stories. Page-relative physical coordinates and paragraph-relative y coordinates retain their anchor. Signed y offsets are allowed only when final placement stays on the physical page.
- Existing bounded VML rectangle and DrawingML text-frame profiles can occur in page bands. PAGE/NUMPAGES/SECTIONPAGES fields resolve for each repeated page before frame measurement. Frame bounds, rotation and content must still satisfy the existing frame profile.
- Unwrapped page-band art uses the saved drawing layer. Header objects with distinct explicit layer or stacking order may overlap. Their position does not reserve extra body space or move ordinary footer text. Measured ordinary story content still uses the existing reservation policy, and explicit strict neutral-model bands retain their height and margin checks.
- An unwrapped background picture in a page band can align to the physical page top. An explicit offset from the upper margin area uses the same physical top origin. The existing clipping and extent checks apply to both. Word exported both forms identically to their explicit page-offset controls.
- A fixed, square-wrapped footer picture can cross the physical bottom edge when its wrap clearance starts inside the bottom margin. The visible part is clipped at the page edge. A fully off-page picture whose clearance is also outside the page is omitted for that section. In a Word export with a shared footer, the picture appeared on the upright pages and had no effect on the shorter landscape pages.
- Word's zero-valued `wp14:sizeRelH`/`sizeRelV` placeholders are validated and retain the explicit `wp:extent` rectangle. Active nonzero percentage sizing is rejected rather than guessed. Unknown anchor children identify the actual child path, so cleanup can target it rather than deleting the entire drawing/story.
- Valid `w:pPr/w:rPr/w:highlight` on nonprinting paragraph marks survives cleanup. A separate Word export with `none`, yellow and green mark formatting confirms that it does not create a background behind ordinary visible text. `none` is also accepted on numbered marks; colored numbered marks and visible-run highlighting remain outside this change, because their visible backgrounds require separate qualification.
- Passive attached-template references can still be detached during cleanup. Saved internal formatting remains; no local/network target is fetched. Remaining template instructions stay literal.

Wrapped page-band images and frames, overlapping footer objects, ambiguous header stacking, cell anchors, unqualified drawing effects and nonzero relative sizing remain explicit failures. Unwrapped body images with notes must not overlap the reserved footnote area. Source and physical-page bounds, cancellation, resource budgets, request-local state and independent PDF validation remain mandatory. Cleanup validates structural support. Font availability, template syntax, data and final layout are checked during generation.

## Direct paint in anchored text frames

A single explicit solid fill can override a valid saved theme fill reference in a qualified anchored text frame. A saved minor-font reference to the dark or light theme color is passive when fixed Latin runs specify their font and color directly. Active outline and effect references remain outside these two cases. Microsoft Word controls with and without the redundant references matched in text and rendered pixels.

## Regression coverage

`WordFloatingBandsTest` derives A4/Letter documents from the public Word compatibility fixture, converts large header/smaller footer EMF logos to floating drawings, adds a body logo with Word relative-size placeholders and mark highlighting, and retains actual footnotes/endnotes. It checks cleanup followed by actual provider PDF generation, literal-marker retention, paired passive-template detachment, focused unknown-child cleanup, rejected active sizing/wrapping, a repeated footer text frame with page fields, archival validation and unchanged PDF/A-1b transparency refusal.

`PdfFloatingBandsTest` checks repeated image/frame placement, fields, concurrency/isolation, negative footer-relative offsets without baseline drift, physical overflow, unsupported wrapping/overlap and body glyphs over unwrapped header art. Existing page-band, image, note and visual golden tests remain part of the complete build.

`PdfPageBandsTest` checks the visible paint order and rejects an ambiguous stack. A4 and Letter Word exports matched the expected colors at all eighteen sampled points across the two rectangles and their overlap, including a header object explicitly placed behind another object.

A fixed anchored text frame may hide its DrawingML outline with direct no-fill while retaining the line width from an embedded theme. An explicit width overrides the theme width. The line remains unpainted and adds half its width to the text inset on each side. In Word and native PDF/A-3b exports, a 1 pt theme line and a direct 1 pt override of a 3 pt theme line produced pixel-identical pairs within each exporter. The native text displacement relative to the zero-width control differed from Word by at most 0.10 pt per axis across the 1, 3 and 4 pt probes. See the [DrawingML outline](https://learn.microsoft.com/en-us/dotnet/api/documentformat.openxml.drawing.outline) and [line reference](https://learn.microsoft.com/en-us/dotnet/api/documentformat.openxml.drawing.linereference).

For the qualified plain Latin text in fixed anchored frames, the WordprocessingML style hierarchy still selects the font. Word exports with different DrawingML font references produced identical glyphs with an inherited font and with the document-default font declaration removed. The frame color supplies the foreground for absent or automatic run color and preserves an explicit inherited or direct WordprocessingML color. Four matched control pairs were pixel- and text-identical in the native PDF/A-3b proof. The font experiment and color controls also matched within the Word exports.

A fixed rectangular frame can paint its embedded solid theme outline when it has no direct outline. The visible border reserves half its width in the text area. A no-fill outline reserves the same space in a height-autofitted frame with square text wrapping inside the frame. The Word and native PDF/A-3b exports matched the visible border RGB and the text. The tested marker differed by 0.038 pt horizontally and 0.239 pt vertically for both the visible and hidden cases.

A fixed anchored text frame may explicitly hide a double outline with no-fill while retaining the stored width, standard miter and empty end markers. The text inset is half the stored outline width on each side. A visible double outline remains outside this profile. An empty anchored text box preserves its fill even when its saved font reference cannot affect visible text. The 6 pt hidden stroke moved the marker by approximately 3 pt on each axis in Word and native PDF/A-3b. The empty frame with and without its font reference rendered pixel-identically within each exporter.

Fixed, unrotated anchored rectangles with no surrounding text wrap may use the DrawingML rounded rectangle preset. The converter keeps the default corner adjustment or one literal corner adjustment and applies the preset's inset to the text area. The corner radius survives the PDF model's layout transformations and applies to the fill and outline. In the native PDF/A-3b checks, a zero adjustment reproduced the ordinary rectangle exactly. Three nonzero adjustments visibly changed the corners and moved the text to within 0.16 pt per axis of the relative displacement in Word.

A leading, unrotated fixed text frame centered on the Word text margins can reserve the full width of the body when the saved square wrap covers the complete text column. Its top follows the top text margin. Leading frames move down to clear an earlier frame if either one disallows overlap. Paint order remains independent of the reserved body space. In eight PDF/A-3b checks against Word, the frame markers matched within 0.20 pt per axis. The body displacement caused by the frames matched within 0.11 pt after comparison against corresponding no-frame controls. Those controls retained the existing difference in paragraph spacing.

A blank paragraph hosting a leading margin frame can retain its direct or style-inherited outline level. The outline level does not make the paragraph visible or end the leading frame group. Word and native PDF/A-3b exports matched their corresponding no-outline controls pixel for pixel in both cases.

A fixed leading frame that excludes the full body width can precede text with footnotes. Consecutive frames can reserve space as long as their visible areas do not overlap and their combined exclusion fits above the note area. On A4 and Letter, adding a footnote preserved the measured frame and body marker positions in both Word and the native PDF/A-3b export, with one and two leading frames.

A plain fixed frame that excludes the full body width starts its text at the top when paragraph spacing exceeds the text area. The glyphs must still fit within the inset, and the frame keeps its saved wrap rectangle. On A4 and Letter, the centered overfull frame and the corresponding top-aligned control with ordinary spacing rendered identically within both Word and native PDF/A-3b, including the following body and footnote.

## Independent Word comparison

Real references use Microsoft Word `ExportAsFixedFormat`, version 16.0, build 16.0.20527. The source copies and exporter provenance are retained locally under `build/203-qualification`. Engine test artifacts are written under the adapter's `build/word-floating-bands`. The source OPC entry bytes must match the Word reference inputs; ZIP timestamps are not document content.

Both A4 and Letter retain two pages with matching text and position-sorted words on every page. The maximum measured word-box top difference is approximately 0.70 pt (0.25 mm). These are bounded synthetic observations, not a pixel-identity or general Word-compatibility guarantee. All six final side-by-side pages were visually reviewed for placement, drawing order, clipping, lost content and notes. Both PDFs use embedded Liberation Sans regular/bold faces; no replacement family was observed.

| Case/page | Matching words | Maximum word-box top difference | Raw changed pixels at 144 dpi |
| --- | ---: | ---: | ---: |
| A4/1 | 348/348 | 0.107 pt | 5.880% |
| A4/2 | 117/117 | 0.629 pt | 1.167% |
| LETTER/1 | 327/327 | 0.147 pt | 2.374% |
| LETTER/2 | 138/138 | 0.699 pt | 1.551% |
| FRAME/1 | 351/351 | 0.107 pt | 5.898% |
| FRAME/2 | 120/120 | 0.629 pt | 1.186% |

The FRAME case is A4 with an additional floating footer text frame and a real page field. The raw raster differences include antialiasing, small font metrics and the retained note-separator differences; they are not a relaxed test threshold. Strict normalized text and position-sorted word comparisons pass on all six pages. Existing golden images and tolerances remain unchanged.

An initial comparison exposed a 21.3 pt body displacement from incorrectly reserving unwrapped header art, plus body text painted below header artwork. Those defects were fixed rather than accepted by changing reference files or assertion thresholds.

References: [relative image width](https://learn.microsoft.com/en-us/dotnet/api/documentformat.openxml.office2010.word.drawing.relativewidth?view=openxml-3.0.1), [paragraph-mark properties](https://learn.microsoft.com/en-us/dotnet/api/documentformat.openxml.wordprocessing.paragraphproperties.paragraphmarkrunproperties?view=openxml-3.0.1). Source semantics are qualified against the actual Word exports, not inferred from element names alone.

For anchored text boxes with an implicit role, Word's arrowhead and grouping locks govern editing. An empty nonvisual shape-properties node and equivalents carrying either lock or both produced identical PDF pages in Word and in the native renderer. Other lock attributes and malformed lock elements remain outside this qualification. [DrawingML shape locks](https://learn.microsoft.com/en-us/dotnet/api/documentformat.openxml.drawing.shapelocks)

A fixed square-wrapped frame can cover the entire text column below its
owning paragraph's anchor. If the frame displaces the owner's first line,
the line retains its spacing before the paragraph. The keep-with-next
case preserves that placement when the group fits on the same page.
Word and native PDF/A-3b controls differed by at most 0.08 pt vertically
at the measured markers. An exclusion that would reach above the
paragraph anchor remains outside this qualification for spaced owners.

The native adapter qualifies Word's canonical rectangular VML text box
when the complete page-relative object sits below the body on every
candidate page. It retains the footer text, padding and foreground
order. Wrap metadata on that object has no effect on body indentation.

The original and equivalent rectangular Word variants matched on all 30
pages of the qualification source. A separate one-page Word and native
PDF/A-3b control matched each renderer's ordinary rectangle pixel for
pixel. The measured footer text position differed by 0.10 pt between
renderers.
