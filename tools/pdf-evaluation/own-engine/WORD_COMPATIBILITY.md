# Word paragraph metadata and page-band logos

Unreleased source #273–#278 adds qualified print-source metadata, default horizontal flow and fractional layout spellings. See [scope and verification](../../../docs/word-review-and-numeric-spellings.md).

Issue #196 uses generated public documents rather than a private input document. The original input was unavailable for conversion; no claim about its exact rendering is made.

`build_word_compatibility_fixture.py` creates A4 and Letter documents with a large header EMF logo, a smaller footer EMF logo, real footnotes/endnotes, flowing text, signed indents and paragraph-mark run properties. Both logos are synthetic colored geometry. No private document, branding or text is embedded.

## Translation rules

- Paragraph-mark `pPr/rPr` supplies minimum natural line metrics and empty-paragraph formatting. It does not replace visible run formatting. Empty formatting-only runs do not require unused faces.
- Left/right indents may be negative within the physical page. First-line/hanging lengths remain nonnegative; hanging takes precedence. Off-page content rejects explicitly.
- DOCX page bands opt into measured content reservation. Body and footnotes share the remaining area. Footer offset is measured from the physical page bottom; a footer beyond the original bottom margin does not justify deleting it.
- Linked style metadata does not change the independent definitions selected by `pStyle` and `rStyle`. Named style-pane filters affect the editor UI only. Recognized attributes remain validated.
- An en space (`U+2002`) can separate words in ordinary horizontal text. It uses its supplied font's advance or a half-em blank when the font lacks that glyph. The PDF preserves its Unicode value. A line occupied by leading unpainted en spaces can move its first word to the next line. Twelve Georgia controls on A4 and Letter retained the Word line breaks, with measured marker positions within 0.13 pt horizontally and 0.10 pt vertically.

## Bounded EMF support

The DOCX adapter translates a qualified GDI EMF subset into request-local PNG pixels at 288 dpi for the declared size. The shared model and PDF writer remain source-neutral. This rasterizes image paths/text; image text is not searchable.

Records cover solid/null brushes, basic/extended pens, lines, polygons, Bezier paths, rectangles, ellipses, rounded rectangles, bounded transforms/clipping, saved contexts, RGB source-copy DIBs and explicitly positioned text. Text uses configured physical font bytes and existing permission checks. There is no system-font substitution, Office invocation or external resource loading.

A single qualified EMF multiformat comment can carry a PDF alternative alongside ordinary GDI records. The conversion draws the classic EMF records and leaves the alternative untouched. Unknown records, EMF+ comments, GDI escapes, unsupported bitmaps and unqualified modes reject with an image-part diagnostic. Playground cleanup can remove that image and its reference while preserving surrounding band text and notes. Resource-limit/cancellation failures are not removable formatting.

Limits include 4 MiB input, 20,000 records, 256 object handles, 32 saved contexts, 32,000 points and 64 clip operations. Raster limits are 4096 pixels per edge and 4,194,304 cumulative pixels per translation, alongside existing request byte limits. Identical image/size combinations share request-local results.

Transparency is retained. Proven fully opaque rasters use RGB; their PDF/A-1b conversion is independently validated. PDF/A-1b continues to reject genuinely transparent images; no background is filled and no silent flattening is introduced. Standard PDF and PDF/A-2b/3b retain existing validation requirements. An additional real-provider test renders EMF text from configured physical font bytes, and seeded mutation tests inspect 1,200 damaged geometry/bitmap/font records for bounded, declared failures.

## Verification

Focused tests: `NativeWordCompatibilityTest`, `PdfWordGeometryTest`, `EmfPictureTest`, `WordLogoNotesTest`, `WordSettingsMetadataTest` and `WordAuthoringMetadataTest`. The combination test checks real conversion and independent PDF validation, both logos on every page, footnotes/final body content and unchanged cleanup bytes for supported source.

Export generated documents with `export_word_fonts.ps1` using repository Liberation Sans faces; use `compare.py` for per-page comparison and inspect rendered pages. Results stay under ignored build output until reviewed. Existing golden files must not be regenerated.

Real Word comparison on 2026-11-02 produced two pages for both A4 and Letter. Position-sorted words match on every page, both logos remain visible and footnotes stay above the footer. The standalone automatic image line uses the larger of the image and minimum font boxes; an unprinted paragraph mark does not add descent below a taller image. This preserves the Word paragraph/page boundaries in both cases.

| Case/page | Matching words | Maximum word-box top difference | Raw changed pixels at 144 dpi |
| --- | ---: | ---: | ---: |
| A4/1 | 369/369 | 0.148 pt | 3.169% |
| A4/2 | 96/96 | 0.649 pt | 1.166% |
| Letter/1 | 327/327 | 0.148 pt | 2.204% |
| Letter/2 | 138/138 | 0.639 pt | 1.174% |

These are unaligned measurements, not a pixel-identity claim or a relaxed assertion threshold. Small note/footnote baseline and separator-weight differences remain. Raw PDF content-stream text order differs for page bands, so text inventory and position-sorted word comparisons are recorded separately. No existing reference or tolerance was changed to hide differences. GDI left/right transform composition was independently checked with the Windows transform APIs; both noncommuting cases have pixel-position regression tests.

Playground impact: fewer unnecessary removals, focused image failures and original numeric values in cleanup explanations. No new production cleanup endpoint or permissive conversion mode is introduced.

References: [paragraph marks](https://learn.microsoft.com/en-us/dotnet/api/documentformat.openxml.wordprocessing.paragraphmarkrunproperties?view=openxml-3.0.1), [linked styles](https://learn.microsoft.com/en-us/dotnet/api/documentformat.openxml.wordprocessing.linkedstyle?view=openxml-3.0.1), [style-pane filters](https://learn.microsoft.com/en-us/dotnet/api/documentformat.openxml.wordprocessing.stylepaneformatfilter?view=openxml-3.0.1), [EMF](https://learn.microsoft.com/en-us/openspecs/windows_protocols/ms-emf/).


## Placeable WMF pictures

The native adapter renders placeable WMF pictures with a matching anisotropic
window, solid fills, null pens and filled polygon commands. Frame checksums,
record sizes, object handles, points and cumulative raster size are validated
before output. Unsupported records identify the media part for Playground
cleanup. The raster uses the existing local PNG transport and shared image
budgets. [Microsoft's WMF format](https://learn.microsoft.com/en-us/openspecs/windows_protocols/ms-wmf/ba5458c6-e885-41e6-b5d7-d54ef9e1065f)

A4 and Letter controls cover the same shape in body and page bands in standard
PDF and PDF/A-3b. The outer bounds of the painted areas differ from Word by at
most one pixel at 96 dpi. Raster sampling inside the shape differs between
renderers. An unknown drawing command fails in both profiles.


## Saved Word Editor review state

The adapter validates the recognized saved writing-style review decisions
and writing goals before excluding the auxiliary editor part from the print
model. The document's normal bookmarks and content retain their own rules.
Unknown state, extension or workflow content remains unsupported. A
four-page Word control was pixel-identical with the editor part removed.
[Microsoft's Word Editor observation state](https://learn.microsoft.com/en-us/openspecs/office_standards/ms-ointxml/c811a731-c259-4712-ad74-3df0f25ca913)


The Word setting that resaves displayed placeholder text is inert when none
of the retained controls displays a placeholder. The adapter validates the
boolean setting and guards displayed placeholders separately. A four-page
Word control was pixel-identical with that setting removed.
[OOXML placeholder resave setting](https://learn.microsoft.com/en-us/dotnet/api/documentformat.openxml.wordprocessing.formsdesign?view=openxml-3.0.1)


## Hyphenation at a page boundary

When Word explicitly allows a hyphenated word on the last line of a page,
the adapter preserves the renderer's supported discretionary breaks. The
secondary Word 2013 setting is overridden by this permission. When both
settings are present and the permission is disabled, the adapter requires
proof that hyphenation cannot affect pagination.
[Word's permission setting](https://learn.microsoft.com/en-us/openspecs/office_standards/ms-docx/e0c0663e-a5e7-4a44-8360-b0b5df1f43e6)
[Word's secondary setting](https://learn.microsoft.com/en-us/openspecs/office_standards/ms-docx/e6cd53b7-89ac-4c64-a6b2-cd1df8b08228)

The two-page Word export and native PDF/A-3b place the two fragments of a
soft-hyphenated word on the same pages. Sample glyph positions differ by
at most 0.12 pt. Changing the overridden setting preserves all pixels
within each renderer.


## Legacy table AutoFit settings

The adapter accepts the option that keeps tables from shrinking beside
floating content when all tables are fixed or when no object can cause
side wrapping. The option that lets content override preferred column
widths is accepted when every cell in an AutoFit table supplies a positive
preferred width. Nested tables are checked independently.
[Word's constrained AutoFit behavior](https://learn.microsoft.com/en-us/openspecs/office_standards/ms-oe376/4e337d41-9bc9-44af-84ba-ee65ff75f4ac)
[Word's preferred cell width option](https://learn.microsoft.com/en-us/dotnet/api/documentformat.openxml.wordprocessing.autofittofirstfixedwidthcell?view=openxml-3.0.1)

Toggling both settings preserved all pixels in the 30-page Word control.
A synthetic AutoFit table with explicit cell widths also preserves all
pixels between native PDF/A-3b outputs.


## Terminal page breaks and legacy paragraph marks

In the qualified legacy Word modes, an enabled split setting preserves an
empty line for the paragraph mark after a terminal page break. Its
formatting determines how far the following paragraph moves. Breaks with
text after them within the same paragraph retain their existing layout.
Word compatibility mode 15 ignores this switch in the comparison.
[Word's paragraph-mark setting](https://learn.microsoft.com/en-us/dotnet/api/documentformat.openxml.wordprocessing.splitpagebreakandparagraphmark?view=openxml-3.0.1)

For a 16-point mark, the two legacy Word controls moved the following line
by 21.38 pt and the native PDF/A-3b by 21.31 pt. Word and native positions
with the split enabled differ by at most 0.10 pt. The break with continuing
text was pixel-identical before and after toggling the setting within each
renderer. The separate Hangul width option is accepted for documents
without Hangul text, Hangul field instructions or symbol substitutions.
[Word's fixed Hangul width option](https://learn.microsoft.com/en-us/dotnet/api/microsoft.office.interop.word.wdcompatibility?view=word-pia)


## Floating table and cell placement switches

The legacy cell alignment switch is inactive when no cell contains a
potentially floating drawing or text frame. Floating objects anchored
outside cells remain subject to their own placement rules. The
row-splitting switch is inactive when no table can float.
[Word's cell alignment switch](https://learn.microsoft.com/en-us/dotnet/api/documentformat.openxml.wordprocessing.donotverticallyaligncellwithshape?view=openxml-3.0.1)
[Word's row-splitting switch](https://learn.microsoft.com/en-us/dotnet/api/documentformat.openxml.wordprocessing.donotbreakconstrainedforcedtable?view=openxml-3.0.1)

The separate and combined switches left all 30 pages of the Word control
pixel-identical. The synthetic table with explicit cell margins was also
pixel-identical within Word and within native PDF/A-3b with both switches
on or off.


## Legacy text frame alignment and column cache

The legacy text box alignment switch puts text at the top of supported
horizontal VML rectangles, including saved footer rectangles. Word
compatibility mode 15 retains the stored alignment. Non-top DrawingML
frames with the effective switch remain outside this qualification.
Cached column balancing is inactive in sections with a single column.
[Word's text box alignment switch](https://learn.microsoft.com/en-us/dotnet/api/documentformat.openxml.wordprocessing.donotverticallyalignintextbox?view=openxml-3.0.1)

The saved frame with the switch enabled and an explicitly top-aligned
frame were pixel-identical within Word and within native PDF/A-3b. The
footer glyph positions agree within 0.18 pt. The modern mode retained
its bottom alignment with and without the switch in both renderers.


## Word 2003 compatibility and ANSI kerning

Mode 11 uses the qualified legacy layout. Existing rules still validate
the individual Word settings and visible content. The legacy ANSI
kerning switch is qualified for classic pair kerning on Windows-1252
text and for runs where kerning is inactive. Unresolved text references
and active OpenType kerning require separate qualification.
[Word's ANSI kerning switch](https://learn.microsoft.com/en-us/dotnet/api/documentformat.openxml.wordprocessing.useansikerningpairs?view=openxml-3.0.1)

The 30-page Word export was pixel-identical in modes 11 and 12. Six
synthetic comparison PDFs cover the ANSI switch in modes 11, 12 and 15.
Each pair is pixel-identical within its renderer, and the Word and native
glyph positions differ by at most 0.18 pt.

Ordinary body and table-cell paragraphs can keep the document's automatic
hyphenation setting when their text fits on each explicit line. The final
renderer checks the line widths after template substitution. If the bound
words require additional wrapping, the render reports the unsupported layout.
Word and PDF/A-3b pairs with fitting lines were pixel-identical within each
renderer with the setting enabled and disabled.
