# Word print preferences and contained nested tables

Unreleased source work #283–#287 and the #279 follow-up remain within the existing DOCX adapter and shared PDF engine. The approved additive `PdfTable.rightOverflow` / `withRightOverflow(points)` model extension retains existing constructors and defaults to zero. No package, dependency, font substitution or fallback converter is added. The following scope is locally qualified against genuine exact-source Word references and the normal full build; it is not a published release claim.

## Numbering display names

A bounded abstract-numbering `name` is a display identifier. A qualified name occurs at most once per abstract definition, is nonblank and at most 253 characters, and contains only the expected value attribute with no nested/text payload. They are checked before typed binding and omitted only from private print interpretation. Concrete numbering definitions and counters remain unchanged. Literal braces and non-Latin metadata do not become instructions or require fonts. Active LISTNUM fields and `numStyleLink` redirection retain their separate restrictions.

The validated `w:useNormalStyleForList` editing switch controls style selection when numbering is first applied in Word. Existing list items render with the styles and numbering already stored in the document. Two Word exports of a 30-page document with existing lists were pixel-identical with and without this switch. [Word list editing compatibility](https://learn.microsoft.com/en-us/dotnet/api/documentformat.openxml.wordprocessing.usenormalstyleforlist)

## Table accessibility text

Word table captions and descriptions in `w:tblPr` are preserved in the DOCX and have no paint effect in the untagged PDF profiles. The adapter validates each original `w:tblCaption` and `w:tblDescription` as a unique leaf with a single qualified `w:val`. The value remains literal metadata during generation and Playground cleanup. A visible caption written as an ordinary document paragraph still renders as body text. [WordprocessingML table description](https://learn.microsoft.com/en-us/dotnet/api/documentformat.openxml.wordprocessing.tabledescription)

## Image save resolution and theme editing

The closed `w14:defaultImageDpi` preference has a required `w14:val` integer from 0 to 2,147,483,647. The adapter validates its original namespace, attributes and uniqueness, then excludes this save preference from the print copy. It does not change explicit picture extents, embedded image bytes, rendering resolution, compression policy or image budgets. Source controls cover multiple save-DPI values with body/header/footer pictures and both enabled and disabled automatic picture compression. A Word export with the zero value matches an export from the same document without the preference.

The `w:styleLockTheme` and `w:styleLockQFSet` on/off flags restrict theme and Quick Style set editing. Its original leaf structure and namespace remain validated. Printed theme colors and actual font selection continue through their existing resolvers; the editing lock is omitted only from the print copy. Cleanup and the original template retain these settings unchanged.

Microsoft describes [default image DPI](https://learn.microsoft.com/en-us/dotnet/api/documentformat.openxml.office2010.word.defaultimagedpi) as a save preference, with separate `useLocalDpi` and `doNotAutoCompressPictures` precedence. The [theme lock](https://learn.microsoft.com/en-us/dotnet/api/documentformat.openxml.wordprocessing.stylelockthemespart) prevents theme-part modification.

## Minimal Word packages and table grids

A DOCX consisting of the content types, root relationships and main document can supply page geometry and direct formatting without a style part or document relationships. For that package the reader uses the observed current Word defaults of Aptos at 12 points, 8 points after a paragraph and 278 twips for automatic line spacing. Explicit paragraph and character properties still take precedence. Referenced styles, links and other resources continue to require their actual package definitions.

An ordinary body table in that minimal package can omit its grid when every row contains simple cells with the same positive physical widths in the same order. The inferred grid follows the existing automatic-width and table-boundary checks. The usual collapsed-border clearance applies when the table supplies no cell margins. Inconsistent widths, merges and nested or positioned gridless tables remain outside this profile.

A local two-page Word export matched the same DOCX with an explicit grid pixel for pixel. The native standard PDF and PDF/A-3b preserve those two pages and all extracted glyphs. Compared with Word, the physical page dimensions differ by 0.02 points, and glyph origins differ by up to 2.16 points horizontally and 0.14 points vertically. [Minimum WordprocessingML document](https://learn.microsoft.com/en-us/office/open-xml/word/structure-of-a-word-processing-document)

## Fixed tables with percentage widths

A modern, left-aligned flat body table can use a fixed percentage preferred width when the percentage of the page's text width equals its saved column grid. Each row must declare the same physical cell widths as that grid. Nested or positioned tables, row width exceptions, and conflicting column widths need separate qualification. The measured grid determines the existing fixed table layout.

Word exported a landscape table at 100% with the same pixels as its physical-width equivalent. [Word preferred table width](https://learn.microsoft.com/en-us/dotnet/api/documentformat.openxml.wordprocessing.tablewidth)

When a document contains no table-style definitions, a dangling `TableGrid` reference follows Word's behavior and leaves the direct table formatting in place. Word exported a table with and without that reference identically. Adding an actual Table Grid definition changed the rendering, so the reader does not invent the missing definition.

## Binding gutters

On ordinary pages a positive `pgMar/gutter` enlarges the left margin, the right margin with `sectPr/rtlGutter`, or the top margin with `settings/gutterAtTop`. Word exports matched the respective explicit-margin controls exactly. The header and footer offsets are still measured from the page edges. A top gutter with a fixed negative top margin or an active right gutter remains outside the qualified profile.

An absent or zero width has no effect on page geometry. The source checks reject duplicates, unknown attributes, foreign names and nested payloads before binding. The flags do not select a paragraph's text direction. See Microsoft's definitions for [right-side gutters](https://learn.microsoft.com/en-us/dotnet/api/documentformat.openxml.wordprocessing.gutteronright) and [top-positioned gutters](https://learn.microsoft.com/en-us/dotnet/api/documentformat.openxml.wordprocessing.gutterattop).

## PostScript printing preference

A validated `settings/printPostScriptOverText` preference has no visual effect in a document without fields. Word exported the source and an otherwise identical file without the preference with identical pixels and text. A true preference with fields, including split field instructions, remains outside the qualified profile.

## Signed nested indentation

Word's qualified nested-table layout clamps a negative table indent to zero while retaining positive indentation. The adapter validates the original signed value and applies that observed clamp only to nested print placement. Top-level signed indentation remains unchanged. Containing-cell and physical page bounds remain enforced; the shared renderer's existing restrictions are retained.

Only the existing supported nesting depth, row-splitting and border combinations apply. In particular, this change does not make a splitting parent row with a nested table supported. The synthetic Word controls use a nonsplitting parent row and retain both negative and explicit-zero child indentation in compatibility modes 12 and 15 on A4/Letter.

## Legacy percentage-table right margin

The shared model optionally permits a bounded amount of right-margin use through `PdfTable.withRightOverflow(points)`. The value must be finite and between zero and 14,400 points. Existing constructors retain zero, so callers must explicitly opt in. Width resolution, document normalization and header/footer field replacement preserve the value. The additional room cannot bypass the physical page edge or a nested table's containing-cell edge; the opted-in outer stroke must also fit.

For root-level legacy Word percentage tables with a declared effective indent, the adapter retains the established percentage reference including cell padding and allows the qualified right padding to extend into the page margin. This does not enable arbitrary page overflow, general nested-table overflow, right/center table alignment or an unqualified modern-width rounding policy. All sixteen exact-source legacy Word probes pass for negative and zero indentation with physical automatic, natural, 50% and 100% preferences on A4/Letter. Marker offsets are at most 0.09 point horizontally and 0.081 point vertically. The combined final qualification is recorded below.

## Legacy right-aligned tables with uniform direct cell borders

A fixed, right-aligned legacy body table can use direct cell borders when each complete cell has the same solid stroke on all four sides. The engine includes half that stroke in the existing right clearance, keeping the cell border resolver and the saved column widths. Word exported a direct-border table and its table-level grid equivalent identically.

## Fixed page-band tables with open outer edges

A modern fixed one-row header or footer table with two to eight complete cells can retain the horizontal outer strokes and vertical column separators with open left and right sides. Visible strokes have one solid style and the physical cell widths agree with the saved grid. A small overhang into the right margin can use the table's right cell padding allowance, subject to the physical page edge. Word exported inherited and explicitly declared versions of this border grid identically.

A one-cell page-band table with a single top rule can use the same fixed rendering if its explicit physical table and cell widths match the saved grid, even when Word omits the layout setting. Word exported both layout declarations identically for this structure.

## Verification

The normal full build passes 1,715 tests: 788 in the DOCX/PDF adapter and 331 in the shared PDF module, with zero failures, errors or skipped tests. The final candidate freezes 330 changed/new source and fixture files and 91 runtime JARs. The compiled inputs and installed/frozen runtime JARs agree.

Seventy synthetic source/Word-reference pairs span 94 Word pages. The maintained builders reproduce every uncompressed ZIP entry and all Word provenance hashes are checked. Forty-two metadata sources spanning 66 pages match both independent counterfactuals and existing Word baselines exactly in pixels and text. Existing native goldens are borrowed by path, including both theme pages and all four mirrored pages. Twenty new initial native pages, eight for nested tables and twelve for legacy widths, were visually reviewed. No existing protected golden was replaced.

Final real HTTP qualification produces 97 PDFs and 133 pages that match the protected/initial native images exactly. All source text, paper geometry and embedded-font checks pass; 273 Word marker positions differ by at most 0.09 point horizontally and 0.12 point vertically. Seven invalid HTTP requests reject with the original part/element and no PDF. Nine actual Playground cleanup/download/idempotence/reuse routes retain the complete original template bytes and produce thirteen exact native pages with independent Word checks.

All 250 local corpus inputs remain unchanged. Ten PDFs retain fifteen pixel-exact earlier pages; no additional complete conversion is claimed. Eight first diagnoses change: six feature-related movements and two exact per-request public-font availability movements. These corpus checks compare earlier native output, not Word fidelity. Private source documents, fonts and intermediates remain local.

The optional allowance defaults to zero and preserves every earlier Java 17 public table signature; only the getter and immutable option method are added. The existing A4/Letter, nesting, splitting, font and output-profile restrictions remain authoritative. CI/Sonar, a PR, merge, artifact release and site publication are outside this local qualification.


## Proofing settings in page-number wrappers

A built-in Word page-number gallery can store a no-proofing flag on the
wrapper's run metadata. The flag controls spelling and grammar checking.
The PDF adapter retains the stored paragraph, actual page fields and
their printed formatting. Unfamiliar galleries, data bindings and
malformed control properties retain source diagnostics.

The saved end marker of a page-number control can also carry a theme tint
or shade and character spacing. These properties can be consumed with the
wrapper when their XML is valid. The stored page fields and their run
formatting still determine the printed appearance. Word exports with and
without the end-marker properties match on A4 and Letter.

## Physical page frames

A Word section can draw a solid frame in front of the page content.
The four sides share a color and width and may use different offsets.
An offset measures from its physical page edge to the outer edge of the
border. The first-page and subsequent-page modes reset for each section,
independently of displayed page numbers. A frame is a PDF artifact and
does not reserve body or header space.

[Word page-border defaults](https://learn.microsoft.com/en-us/openspecs/office_standards/ms-oi29500/5307147f-a81a-42d2-b84c-3a2b50576876)
