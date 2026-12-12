# NuaForma DOCX/PDF provider

Numbered paragraphs can retain inline page boundaries and their list numbering. See [Word controls and limits](../docs/list-page-breaks.md).

The development candidate maps qualified Word table alignment into the shared model after width negotiation. See [candidate semantics and limits](../docs/table-alignment.md).

The development candidate admits inline tabs inside list paragraphs. See [candidate semantics and limits](../docs/list-tabs.md).

The development candidate admits bounded extent metadata on non-wrapping objects and validates unrotated Office frame flags and opaque solid paint. See [candidate semantics and limits](../docs/unwrapped-drawing-extents.md).

The development candidate maps Word floating drawing order and bounded editing metadata into shared physical layers. See [candidate semantics and limits](../docs/floating-drawing-order.md).

Current source follows ordinary Word text-edge whitespace policies and maps qualified inline picture extents to shared padding. See [semantics and limits](../docs/whitespace-and-image-padding.md).

Current source supports bounded `w:w` text scaling and explicit body page breaks. See [qualified semantics and limitations](../docs/scaling-and-page-breaks.md).

Current source supports solid paragraph shading and tight automatic line spacing, including Word-qualified inheritance and pagination. See [semantics and qualification](../docs/paragraph-formatting.md).

Current source supports text highlighting and solid run shading, including inherited colors, theme fills and Word-qualified automatic foreground choices. See [supported semantics and limits](../docs/text-backgrounds.md).

Current source follows Word when data expansion causes right, center or decimal tab alignment to collide with preceding text. See [tab placement and Word controls](../docs/tab-collisions.md).

Current source supports qualified DOCX soft line breaks without creating extra paragraphs or list items. See [supported controls and Word comparisons](../docs/soft-line-breaks.md); this refinement is not in unchanged alpha.3 artifacts.

Source #295 distinguishes virtual exact-leading measurements from final physical-page ink bounds. See [scope and Word controls](../docs/exact-leading-ink.md); this refinement is not in unchanged alpha.3 artifacts.

Unreleased #283–#287 and the #279 follow-up qualify [print preferences and contained nested indentation](../docs/word-print-preferences-and-contained-tables.md), including the approved additive right-margin option in the shared model and no new dependencies.

Unreleased source #279–#282 adds bounded signed table indentation, historical grids and Word-backed numbering inheritance. See [scope, restrictions and verification](../docs/word-table-and-numbering-inheritance.md).

Unreleased source #273–#278 adds qualified print-source metadata, default horizontal flow and fractional layout spellings. See [scope and verification](../docs/word-review-and-numeric-spellings.md).

Unreleased source #268–#271 resolves qualified cell margins and inactive run properties, preserves legal first-row fragments and admits qualified final-line tabs. See [Word mapping and qualification](../docs/word-cell-margins-and-final-tabs.md).

Unreleased source #259/#265/#266/#267 admits qualified Word width spellings, theme cell fills and run character spacing, and distinguishes omitted from explicit table indents. See [width spelling and placement](../docs/preferred-table-widths.md), [theme fills](../docs/theme-cell-fills.md) and [character spacing](../docs/character-spacing.md).

Source #264 accepts qualified direct minimum row heights, including omitted-rule Word declarations. See [source mapping, pagination and Word comparisons](../docs/minimum-table-row-heights.md). An exact height is supported for a plain empty body row that can stay intact.

Source #262 accepts qualified image compression-state hints while preserving source attributes, image bytes and existing drawing bounds. See [the source checks and Word controls](../docs/image-compression-states.md).

Source #258 passes qualified private-use symbols to the shared engine with the supplied physical font. See [glyph bounds and Word-control provenance](../docs/private-font-glyphs.md).

Source #260 resolves declared default table styles and inherited margin edges, with bounded ordinary border metadata. See [the table-style profile](../docs/word-table-style-defaults.md).

Source #259 translates qualified automatic and implicit table layout with physical/percentage preferences into the [shared preferred-width model](../docs/preferred-table-widths.md). This is unreleased source behavior.

Source #234 qualifies [Word-compatible synthetic bold](../docs/word-synthetic-bold.md) using the same supplied regular/italic face when the actual bold face is absent. Real bold faces take priority; missing families/italic faces and embedding restrictions still reject. No ambient font lookup or cross-family substitution is added. This is unreleased source behavior.

Source #233 qualifies [passive Office package resources](../docs/word-passive-office-package.md): bounded property-panel metadata, equivalent auxiliary styles and owned unused font/theme resources. Caller fonts remain mandatory; active bindings and divergent effects reject. The Playground shares this admission and focused cleanup. This is unreleased source behavior.

Source #232 qualifies [Word typography preferences](../docs/word-typography-preferences.md): trailing-space underlining, effective punctuation containment and hyphenation suppression, simple-script Far East preferences, style/grammar editor metadata and bounded standard-contextual ligatures. Active unqualified layout remains an explicit error. The Playground uses the same provider and preserves qualified constructs during cleanup. This is unreleased source behavior.

Source #230 qualifies validated style-pane sort preferences, next-paragraph style metadata and bounded Chicago note numbering with ordinary automatic separator spacing. See the [editor preferences](../docs/word-editor-settings.md#style-editing-preferences-source-230) and [note profile](../tools/pdf-evaluation/own-engine/NOTES.md#chicago-numbering-and-automatic-separators-source-230). This is unreleased source behavior; existing paragraph styles and strict unsupported-feature failures remain.

Source #231 adds [qualified table lists, deeper numeric starts, bounded level overrides, minimum line spacing and one-section note restart preferences](../docs/native-list-spacing-compatibility.md). The public PDF paragraph API gains an optional immutable line-height floor without changing existing constructor/copy descriptors. The Playground uses the same provider and retains these constructs during cleanup; no UI, transport or publication change is included.

Source #229 additionally qualifies bounded multi-paragraph DOCPROPERTY values and passive save-time privacy/drawing-grid preferences. See the [field profile](../docs/word-fields-and-bookmarks.md#multi-paragraph-properties-source-229) and [editor-setting profile](../docs/word-editor-settings.md#save-time-privacy-and-drawing-grid-preferences-source-229). This is unreleased source behavior.

Source #228 qualifies body-level bookmark boundaries, actual string document properties, literal SET/REF values and passive legacy form checkboxes. See [the field and bookmark profile](../docs/word-fields-and-bookmarks.md); this is not part of published alpha.7.

Source #149 supports bounded inline vector checkboxes through the
same native reader and shared PDF engine. See the [source feature and contract
scope](../docs/checkbox-content.md); this is not part of published alpha.7.

A VML group can position a single line using its local coordinate origin and size. The group must be absolutely positioned relative to the page on both axes, with explicit dimensions and endpoints inside its bounds. The line retains its stroke and the group's foreground or background placement. Groups with mixed shapes, transforms or other unsupported effects remain outside this profile.

Version 0.4.0-alpha.5 (#208) retains validated style revision metadata and identifies rejected image elements/attributes at their concrete source locations. Playground cleanup can remove the focused construct while retaining a supported logo and surrounding story; normal generation remains strict. See [scope and review requirements](../docs/template-cleanup.md#style-revisions-and-focused-drawing-failures-040-alpha5-208).

Version 0.4.0-alpha.4 (#203) preserves qualified unwrapped floating images and existing VML/DrawingML text frames in page bands, zero-valued Word relative-size placeholders, and nonprinting paragraph-mark highlighting. Unwrapped objects preserve their physical coordinates without moving ordinary footer text or reserving extra body space. Unsupported anchor children identify their own XML location, so cleanup can retain the rest of the story. See the [floating-story qualification](../tools/pdf-evaluation/own-engine/WORD_FLOATING_BANDS.md).

Version 0.4.0-alpha.3 Word compatibility work for #196 is described in the [paragraph, logo and page-band profile](../tools/pdf-evaluation/own-engine/WORD_COMPATIBILITY.md): signed physical-page indents, paragraph-mark metrics, measured header/footer reservation and a bounded EMF subset. Synthetic A4/Letter cases contain header/footer logos and real footnotes; the private original document has not been qualified.

The registered `DocxPdfProvider` reuses `nuaforma-docx` for template processing and DOCX output, translates supported filled DOCX into the neutral model, and writes PDF through `nuaforma-pdf`. Rendering takes place in the hosting JVM with request-local state. There is no LibreOffice backend or external document-renderer fallback. The native engine is published in the `0.3.0-alpha.2` evaluation release.

Source #226 adds bounded embedded JPEG decoding and validated sensitivity-label package metadata. See [qualified formats, limits and label-policy boundaries](../docs/native-picture-compatibility.md). This is not part of published alpha.7.

Source #227 also qualifies identifier-only `hdrShapeDefaults` with supported VML content and the HTML-export preferences `relyOnVML`/`targetScreenSz`. These do not alter PDF geometry or renderer selection; see [validation and remaining limits](../docs/word-editor-settings.md).

## Output and validation

Standard PDF 1.7 and PDF/A-1b, 2b and 3b use the existing profile identifiers and version rules. The absent profile remains `pdfa-3b`. PDF/A-1b rejects transparent images; there is no silent flattening or profile downgrade. Selected standalone TrueType faces are embedded subject to their permissions. Use exact family/face resources or the configured deployment catalog; no system-font substitution is performed.

Every delivered native PDF requires independent structural/font/active-content checks. Archival output additionally uses the exact requested veraPDF flavour unless the trusted operator explicitly disables conformance checking. The existing immutable, default-on operator policy remains separate from request options. Disabling conformance checking retains structural checks and does not establish PDF/A compliance. PDF/UA, PDF/A level A and attachments remain unsupported.

The separate validator uses Java 17. Container validation retains a private directory, bounded JVM/process, read-only installations, a cleared inherited environment and cleanup. Server and validator share the ordinary container filesystem and network boundary under runtime default policies; Bubblewrap and a custom seccomp file are not required. Deployment-level egress controls remain the operator's responsibility. An unavailable or failed validator never causes unvalidated delivery or a renderer fallback. Standard DOCX output remains available without the PDF validator.

## Supported source profile

Version `0.3.0-alpha.2` detaches validated passive Word template references during the shared DOCX preprocessing step, before loading or rendering. It uses only saved internal styles, never the referenced `.dotx`/`.dotm` or a local/network target. Absent or explicitly disabled automatic style updates are supported; enabled updates and malformed references reject with actionable diagnostics. See the [DOCX policy](../nuaforma-docx/README.md#input-and-failure-policy) for output handling. Earlier versions reject these references. This improvement does not broaden support for other external resources or visible constructs.

The native profile is deliberately bounded to the qualified shared layout features: explicit page geometry and fonts, supported inherited paragraph/run/table styles, multilevel lists, tabs, next-page sections, page-band variants and decimal fields, standalone inline PNG/JPEG-image paragraphs, supported frames/rotations, and qualified fixed/merged/nested/fragmented tables. Roadmap part 10 adds paragraph-bound DrawingML PNG images, rectangular text wrapping and source cropping; [qualification](../tools/pdf-evaluation/own-engine/ANCHORED_IMAGES.md) records its current limits. Word compatibility mode 12 (including the absent/default setting) retains legacy table-text alignment; unreleased [source #244](../docs/word-compatibility-modes.md) qualifies mode 14 with its legacy policy. Mode 15 anchors the outer table border to the declared indent. Declared table widths must still fit their containing page; conversion does not shrink columns to hide overflow. Language support is per qualified script/font combination; this is not universal Word compatibility. PNG/JPEG image pipes reuse existing DOCX image normalization before native conversion, within standalone image paragraphs. Mixed inline text/image paragraphs remain explicitly unqualified.

The source profile preserves subscript in ordinary body text and table cells. Subscripts use the same reduced size as superscripts and a compact baseline drop approximating Word's font-specific placement. A bordered, left-aligned Word mode 15 table with exact saved column and cell widths can also retain a single interior row that omits its last cell.

Direct single-line borders around ordinary body text retain the rule, spacing and text shading. Adjacent runs with matching formatting share one box. The bordered group must fit without splitting across physical lines. Borders inherited from styles, unsupported stroke effects and mixed formatting inside a shared box report a diagnostic.

Modern Word mode 15 supports automatic hyphenation for ordinary German body and table text, including default tabs with optional background shading in left-aligned or justified paragraphs. The PDF engine uses reformed German patterns and respects paragraph suppression, the uppercase policy and run-level proofing. A one-word external hyperlink can appear with ordinary German text. The linked word stays intact and keeps its target. A bookmark attached to German text retains its destination through automatic wrapping. In justified text, ordinary spaces after consecutive default tabs can shrink slightly to fit a complete word. Later line breaks can still differ from Word. Languages and layout combinations outside this profile retain the existing explicit-line qualification.

A centered two-column table with a merged heading and consistent physical cell preferences can use the fitted grid that Word saved within the text area. A fixed single-column table can inherit its physical width and repeat matching outer cell edges while retaining the absence of inner rules.

Explicit hyperlinks and matched bookmark ranges support inert HTTP/HTTPS/mailto actions, internal named targets and flat user-bookmark outlines. Wrapped links and links inside qualified tables retain their text style, including single underlining. Missing/duplicate targets and unsafe URI schemes reject; conversion never opens or downloads a link. See the [navigation profile](../tools/pdf-evaluation/own-engine/NAVIGATION.md) for source and layout restrictions.

The [contents/reference profile](../tools/pdf-evaluation/own-engine/REFERENCES.md) adds bounded decimal SEQ counters, REF/PAGEREF text/page references, body page totals and a heading-based clickable TOC. Simple and complete complex Word fields are translated into symbolic neutral-model values; saved field results supply formatting only. Generated contents retain explicit TOC paragraph styles and logical heading/caption/reference roles. A TOC can select explicitly named Word paragraph styles. Cross-paragraph text ranges, general field expressions and unrestricted content controls remain unqualified. Preparation for future PDF/A level A does not change the available output profiles.

The [footnote/endnote profile](../tools/pdf-evaluation/own-engine/NOTES.md) maps source note parts, numbering and superscript markers into the shared model. Footnotes reserve page-bottom space, may continue, and stay with the section containing their reference. Sections with an explicit `eachSect` setting restart footnote numbering at the document's starting value. Other sections continue numbering. Endnotes follow the main text and require one paginated section. Custom marks, each-page restarts, per-section starting values and formats across sections, wrapped objects and splitting table rows with notes remain outside the qualified profile. A simple table row that fits on the page together with its footnote can stay whole even if Word permits the row to split. The independent Word record identifies a one-line continuation-boundary difference.

Word authoring metadata is interpreted separately from print properties. Known editor identifiers, style-list metadata and inactive script fallback metadata may be ignored; unsupported effective settings, remote resource loading, unqualified revisions, fields or anchoring and other visible constructs reject explicitly. Production-adapter source budgets include 8 MiB compressed/expanded DOCX, 4 MiB per part, 256 ZIP entries, 32 pages and the shared model's bounded content limits; stricter caller limits still apply. The entry ceiling increase is unreleased source work under #297; all byte limits remain unchanged.

Unreleased source supports two or three equal-width text columns with an explicit gap, as well as two columns with explicit widths. Ordinary left-to-right paragraphs fill each column in reading order. A terminal continuous section can begin its columns below full-width paragraphs on the same page when page geometry and page-band settings are compatible. Several explicitly sized two-column regions can share a page, with full-width paragraphs or in-flow tables between regions. Each bounded region requires an explicit column break and unprinted section marks, and must fit on one page. A column break moves text into the next column, or onto the next page from the last column. A column break at the end of a paragraph also moves that paragraph's final mark into the next column. A page break starts the next physical page in its first column. Column separators, tables inside columns and notes remain outside this profile. Artwork is supported only with qualified placement in a single column region.

Exact line boxes that would clip the supplied font bounds reject explicitly. The native smoke test qualifies 11-point Liberation Serif at a 16-point exact line; its former 13.2-point line remains a negative case. PDF version checks use the effective document/catalog version, together with independent structural and archival validation, rather than the header line alone.

Requested text watermarks use the existing `TextWatermark` options in standard PDF, PDF/A-2b and PDF/A-3b: text resolves once through the same bounded DOCX template session, then the native engine centers a background decoration on every physical page. RGB color, clockwise rotation and opacity are retained; decoration does not participate in pagination. Every requested watermark rejects for PDF/A-1b, including opacity 1 or text that would resolve empty. Blank resolved text suppresses the watermark in the other profiles. Tabs and line endings normalize to spaces, matching the existing DOCX shape representation. Fonts come from the explicit document-default family and the supplied deployment/request catalog; there is no ambient font substitution. The qualified script restrictions still apply; rotated RTL glyph extraction may follow physical order, while `ActualText` retains the original logical Unicode.

`paragraphDefaults` fallbacks are not yet qualified for the native route and reject explicitly. Embedded source-font packages and arbitrary Word-saved documents are not universally supported. These are remaining compatibility gaps, not permissions to omit styling.

## Embedded configuration

`DocxPdfProvider(NativePdfConfiguration(...))` provides explicit embedded composition; `NativeDocxPdfProvider` exposes the same native implementation for direct use. `NativePdfFont` validates font identity and holds an immutable byte snapshot. An exact PostScript spelling, such as the Arial MT name that Word saves for Arial, can select a uniquely registered face of the same family. Supply an independent `PdfProcessValidator` with the reviewed Java 17 distribution. The configuration bounds concurrent conversions with immediate admission failure rather than an unbounded queue. Each call checks the hosting cancellation/deadline and limits PDF output before publishing bytes to the caller.

The optional PDF output setting `wordFontAlternates: true` allows a DOCX to use
the alternate family explicitly saved in its Word font table when the primary
family is unavailable. The alternate must already be configured or supplied
with the request. A registered primary retains precedence and normal face and
embedding checks apply. Development logging reports the two family names and
the selected face. The default is `false`. [Word's alternate font behavior](https://learn.microsoft.com/en-us/openspecs/office_standards/ms-oe376/6e8d1c56-bd7c-49fd-bf54-6fba80806032)

The default registered provider captures trusted JVM properties and deployment-font snapshots at construction. The container sets `nuaforma.pdf.validator.java`, `nuaforma.pdf.validator.directory` and `nuaforma.pdf.validator.launcher`; `nuaforma.pdf.parallelism` retains its bounded operator setting. Libraries do not read environment variables. `nuaforma.pdf.pdfaValidation` retains the existing strict `true`/`false`, default-on policy. The obsolete renderer launcher does not select another backend.

Explicit embedded composition uses `NativePdfConfiguration`; zero-argument discovery and content/value-pipe overloads capture the same native configuration. Default profile identifiers remain stable. Qualify actual templates against the supported source subset before adopting this evaluation version.

## Operator conformance policy (unreleased issue #93 source)

Only exact `true` or `false` is accepted for the trusted `nuaforma.pdf.pdfaValidation` property; the absent value enables it. The common server/Playground entry point maps `NUAFORMA_PDFA_VALIDATION` to this immutable startup policy. Requests cannot override it. Disabled conformance retains structural/font/active-content validation and never claims verified archival compliance. All validator dependencies and their notices remain bundled.

## Qualification and references

Selected alpha.6 (#172) adds [paragraph borders and passive drawn lines](../tools/pdf-evaluation/own-engine/LINES.md), including inherited automatic paragraph rules, connected frames and opaque VML/DrawingML strokes in body/table/page-band paragraphs. The guide defines the qualified styles and positioning limits. This does not add arbitrary shape, wrapping-line or theme-effect support; earlier published alphas remain unchanged.

The engine's reviewed golden files and Word-export comparison documents remain protected references. Native adapter tests additionally exercise template expansion, a Word-saved DOCX, branding/fonts, page layout, actual independent validation, limits, concurrency and recovery. LibreOffice-specific orchestration helpers have moved out of production sources into test-only historical comparisons; their tests do not qualify the native backend.

The [registered-provider integration trials](../tools/pdf-evaluation/own-engine/NATIVE-INTEGRATION.md) retain six new Word-matched pages, including an 80-row conditional report, with per-page content/geometry results and visual review.

Full repository/consumer, Word/golden, REST/Playground and native AMD64/ARM64 checks qualify the bounded source profile. Each release still requires exact-candidate validation, signing, source/notices and website handoff. See the [roadmap](../docs/architecture/own-engine-roadmap.md) and [shared engine guide](../nuaforma-pdf/README.md).

### Hidden template text (source fix #154)

The DOCX stage evaluates only print-view text and removes resolved hidden runs from its private PDF intermediary before automatic font collection and native reading. Hidden text does not enter the PDF, and fonts used only by removed hidden runs are not required; ordinary DOCX output retains the source runs and their formatting. This also applies to development diagnostic PDFs. Visibility uses the [Word template rules](../nuaforma-docx/README.md#word-template-rules), including inherited toggles and explicit overrides; it does not infer visibility from color, position or the operatorâ€™s Word display settings. Existing golden files remain unchanged. This change is included in the selected alpha.5 release; earlier artifacts remain immutable.

## Rich-text source feature

The selected alpha.5 release accepts the same filled [`richText("rtf")`](../docs/rich-text.md) document for standard PDF and PDF/A-1b/2b/3b, including single strikeout. Native layout/script restrictions, font embedding and independent validation remain mandatory. The owning guide explains scope and limits; earlier alphas do not contain this pipe.

## Passive bibliography metadata

Current source qualifies bibliography `Sources` parts reached through document `customXml` relationships, with optional validated datastore properties. The conversion copy excludes only these identified passive metadata trees and relationships from its print model; the owning DOCX generator retains them. Bibliography text cannot change text direction, template evaluation or printed content. Bibliography content remains strictly validated. Source #250 separately qualifies [bounded unbound custom XML data](../docs/word-passive-office-package.md#unbound-custom-xml-data-source-250); data bindings, orphan parts in the conversion copy, duplicate IDs, invalid owned graphs and external property targets reject explicitly. Before conversion, the owning DOCX serializer omits unreachable ZIP members; this does not admit arbitrary active or malformed custom XML. Existing archive/XML/deadline limits remain. Citation fields and arbitrary custom-XML data binding are not added by this profile.

## Playground template cleanup (source #191)

Selected 0.4.0-alpha.2 (#191) adds the optional contract 0.9 template-cleanup facet for the development Playground. It removes unsupported structures from a separate DOCX copy without evaluating template instructions, validates the retained source through the existing native reader and non-evaluating DOCX facade, and returns a separate removal report. The caller alone accepts content/appearance. Normal generation remains strict and published 0.4.0-alpha.1 artifacts remain unchanged. See [template cleanup](../docs/template-cleanup.md).

## Passive package properties (0.4.0-alpha.1, #182)

The native reader accepts validated scalar custom document properties in `docProps/custom.xml`, linked by an internal package relationship and the matching content type. Names and values remain nonprinting metadata unless explicitly referenced by a qualified `DOCPROPERTY` field; braces, including unbalanced braces, never activate the template parser. String, boolean, numeric and timestamp values are qualified as passive metadata; nested values, binary/active constructs, linked properties, duplicate identifiers, malformed relationships and unknown types reject explicitly. Source #228 adds bounded actual string-property evaluation through the [field profile](../docs/word-fields-and-bookmarks.md); unsupported visible fields/types still reject rather than using potentially stale cached text.

The DOCX stage already validates and detaches passive attached-template references without downloading their targets. The PDF reader accepts the resulting empty `word/_rels/settings.xml.rels` when the settings part exists. Nonempty settings relationships remain unsupported. The settings themselves are retained for the existing print-property interpretation; this feature does not discard effective settings or admit unqualified print settings. Unsupported ZIP members identify their bounded package path through the existing diagnostic `part`, including in Playground development diagnostics. Existing limits and external-resource restrictions remain in force. No new request option, public contract or Playground control is required; earlier releases remain unchanged.

The same source fix qualifies known editing-only settings: document editing protection, style-pane filtering, system-font save preferences, subdocument statistics and chart-change tracking. Source #227 accepts validated identifier-only header shape defaults alongside otherwise supported VML objects; visible defaults remain unqualified. See the [editor/web-setting profile](../docs/word-editor-settings.md). Print properties such as default tab intervals, decimal separators and note settings continue through the existing reader. Protection metadata does not encrypt a document or grant PDF permissions; see [Microsoft's editing-restriction definition](https://learn.microsoft.com/en-us/dotnet/api/documentformat.openxml.wordprocessing.documentprotection).

Section `docGrid` declarations with an absent or `default` type are inactive. The `lines` mode can align ordinary single-spaced body paragraphs to a vertical pitch. `snapToGrid` follows the effective paragraph style, exact line heights retain their own spacing, and tables follow `adjustLineHeightInTable`. Character grids and malformed declarations reject explicitly. See [document grids](../docs/word-editor-settings.md#vertical-document-line-grids).

A nonnegative printer paper `pgSz/@code` is accepted as printer-selection metadata; explicit page width, height and orientation still determine PDF geometry. This does not require a printer or alter the requested physical page size.

Negative Word top and bottom margins fix the corresponding body edge at their absolute distance from the page edge. The header or footer retains its original offset and can overlap the body. A fixed bottom margin combined with notes remains outside the current profile.

A header/footer without printed content may be omitted when its saved distance leaves no usable band inside the margin. This applies only to plain blank paragraphs without borders, line decorations, anchored images, lists, fields, destinations or outline roles. Visible content and decorated whitespace still require valid band geometry; they are never dropped to make conversion succeed. Bands with valid geometry retain their existing behavior.

For ordinary body flow, a first-page or even-page header or footer reserves space only on pages that print that band. Other pages use their own measured bands and the section margins.

Numbering definitions may retain validated list-gallery template codes, tentative-level flags and positive decimal durable instance identifiers. Those authoring attributes are excluded without changing the existing list rules. Explicitly disabled `restartNumberingAfterBreak` is accepted; enabled section-dependent numbering restarts remain unsupported. Actual numbering formats, levels, counters, style links and printed formatting still pass the existing strict reader.

Known paragraph revision/collaboration identifiers are removed from the print copy, including those retained on note separators. Unused complex-script size/bold/italic properties are excluded only when the existing document-wide script check finds no complex text or forced complex-script use; malformed fallback properties still reject. Actual complex-script formatting keeps the existing strict checks.

Selected 0.4.0-alpha.1 includes #184 and supports automatic before/after spacing and its HTML compatibility policy, physical-page mirrored indents, conditional table-style regions and legacy Normal-style precedence exceptions. Explicit kerning thresholds and standard OpenType ligatures use caller-supplied font outlines while retaining logical Unicode text and subset/full embedding. The [formatting proof](../tools/pdf-evaluation/own-engine/FORMATTING.md) owns the independent Word fixtures, compatibility rules and bounded combinations; these changes are selected for 0.4.0-alpha.1; earlier releases remain unchanged. Mirrored lists/tabs/RTL, positional conditional styles on merged cells, explicit `cnfStyle` and broader OpenType features remain unsupported. Unknown or malformed settings still reject explicitly.

Bounded `webSettings` HTML round-trip metadata (division margins/borders and browser/PNG preferences) is validated separately and excluded from the print model. Paragraph `divId` bindings remain unsupported. These are [stored HTML structures](https://learn.microsoft.com/en-us/dotnet/api/documentformat.openxml.wordprocessing.div), not additional Word paragraph borders. Foreign elements, external relationship attributes, unexpected nested content and arbitrary text reject with the actual web-settings part; a web-settings rejection no longer points at the font table.

Selected alpha.6 (#170) preserves concrete native rejection details and source coordinates in development mode. The optional contract 0.8 `DocumentDiagnosticProvider` produces marked DOCX inspection copies even when native PDF conversion fails; a separate conservative preview leaves malformed fragments and structural regions literal. See the [diagnostic guide](../docs/template-diagnostic-pdf.md#source-diagnostics-and-docx-inspection-unreleased-170). Earlier published alphas remain unchanged.

Selected for 0.4.0-alpha.6, #213 qualifies passive Word picture metadata and corrects EMF header classification, with the cleanup download beside its control in Playground. See [qualified scope and regression coverage](../docs/word-picture-metadata.md).

Unreleased #223 qualifies unused solid/null extended-pen metadata and valid BS_NULL/PS_NULL combinations. Actual pattern/bitmap failures identify the relevant BrushStyle, cbBmi or cbBits instead of one generic pattern-pen message. See [qualified pen semantics and remaining limits](../docs/word-picture-metadata.md#solid-and-null-pen-metadata-unreleased-223). No new dependency, font or published release is introduced.

Source #235 qualifies inherited/direct `w:jc=both`, numbering cleanup bookkeeping, internal JPEG/PNG package previews and valid Word font-save preferences. These passive preferences do not change supplied-font or PDF embedding policy. See [qualification and limits](../docs/word-justification-metadata.md).

In ordinary modern Word body text using regular Verdana, a justified line can reduce the spaces between words to keep a word that falls just beyond the line width. A fitting final line retains its natural spacing.

Unreleased #236 qualifies valid `autoSpaceDE`/`autoSpaceDN` switches for unaffected text and explicitly disabled settings, with field-aware guards for active East Asian spacing. See [qualification, references and limits](../docs/word-automatic-text-spacing.md). The shared PDF API and font policy are unchanged.

Valid `adjustRightInd` paragraph switches are qualified for absent, default and vertical-only grids. Source/cleanup bytes and right-indent geometry are retained. See [automatic right-indent adjustment](../docs/word-right-indent-adjustment.md).

Paragraph text baselines, bounded automatic alignment, omitted Latin run-language inheritance and validated alternate style display names are qualified in source. Source/cleanup bytes remain intact; see [paragraph metadata](../docs/word-paragraph-metadata.md) for script boundaries, references and regressions.

Qualified `mc:AlternateContent` is selected before PDF template evaluation and native reading, including development inspection. Namespace bindings determine the selected representation; unsupported selected geometry remains rejected. Supported cleanup preserves source bytes. See [conditional Word objects](../docs/word-markup-compatibility.md).

Unreleased #241 supports qualified mixed font sizes in automatically spaced paragraphs using each physical line's actual font metrics. Minimum line heights, fragmentation and supported container layouts share those measurements; [mixed natural line spacing](../docs/mixed-natural-line-spacing.md) documents Word references, preserved goldens and remaining bidi/floating-image boundaries.

Unreleased #245 resolves [qualified Word run theme colors](../docs/word-theme-colors.md), including embedded palettes, bounded HSL tint/shade and inherited/direct color overrides. Original themed-color structure is checked before serialization; unsupported effects remain explicit. Standard PDF and all three B-level archival profiles share this mapping.

Unreleased #246 admits a [qualified initial continuous section and passive form-editing protection](../docs/word-initial-section-metadata.md). Explicit page geometry and genuine later transition restrictions remain enforced; qualified cleanup retains original bytes and protection settings. No shared model or public API is added.

Unreleased #247 also admits standard, untyped [OOXML trash items](../docs/word-package-trash.md) as bounded physical ZIP data. Their bytes do not participate in PDF layout or template processing; all ordinary package and relationship checks remain active.

Source #248 qualifies bounded [mixed Latin font roles](../docs/word-mixed-latin-fonts.md), preserving independent ASCII/high-ANSI inheritance and actual supplied families through the existing neutral text model. Source #249 validates [passive picture and revision-recording preferences](../docs/word-passive-editing-preferences.md) without accepting tracked content or changing image bytes. The Playground shares both profiles and the original-source diagnostics. These changes are unreleased source behavior.

Source #251 qualifies [bounded unused document-variable storage](../docs/word-passive-editing-preferences.md#unused-document-variable-storage-source-251). Values remain in the template without becoming print text or instructions. Original metadata errors retain development locations; `DOCVARIABLE` field rendering is not added. This behavior is unreleased.

Source #252 qualifies [nonbreaking Unicode-space boundaries](../docs/word-unicode-spaces.md) without redundant preservation markers, with unchanged glyph/font rules and Word-backed wrapping tests. This is unreleased source behavior.

Source #253 qualifies [ordered bookmark endings in tables](../docs/word-fields-and-bookmarks.md#ordered-table-bookmark-endings-source-253), preserving row order and destinations. Text REF to affected block-ended ranges remains unsupported. This is unreleased source behavior.

### Additional unreleased source qualifications (#254–#257)

Validated [spelling/grammar display preferences](../docs/word-passive-editing-preferences.md#spelling-and-grammar-display-preferences-source-254), [printer tray codes](../docs/word-initial-section-metadata.md#printer-tray-selection-source-255) and [empty unused Word editing bookmarks](../docs/word-fields-and-bookmarks.md#empty-word-editing-bookmarks-source-256) are omitted only from the private print interpretation. Original template/qualified cleanup bytes remain intact. [Explicit default font hints](../docs/word-mixed-latin-fonts.md#explicit-default-font-hints-source-257) use the existing qualified font selector. Original malformed metadata, active references and unqualified font overrides retain their strict source checks. A4/Letter Word counterfactuals and all four PDF profiles reuse existing immutable goldens. The Playground shares the same provider behavior; these changes add no option, package, dependency or public model.

Unreleased implicit paragraph-style handling and its qualified limits are documented in [Word paragraph-style defaults](../docs/word-paragraph-style-defaults.md).

Unreleased regular legacy text inputs and unused Word editing selections are described in the [field and bookmark guide](../docs/word-fields-and-bookmarks.md), including remaining character and navigation limits.

Unreleased source work additionally qualifies [note separator metadata](../docs/word-note-separator-metadata.md) and [Word sequence field formatting](../docs/word-fields-and-bookmarks.md#sequence-field-formatting), preserving the documented source and rendering limits.

Unreleased source work also qualifies [case-insensitive Word sequence counters](../docs/word-fields-and-bookmarks.md#sequence-counter-identity) and [ordinary body-cell paragraph pagination defaults](../docs/word-cell-pagination-defaults.md), with retained original template bytes and strict source validation.

Selected 0.5.0-alpha.4 [wide fixed-table qualification](../docs/wide-fixed-tables.md) retains explicit body grids extending into the right margin while preserving physical page, nested-cell and page-band bounds.

Selected 0.5.0-alpha.4 [long-word wrapping](../docs/long-word-breaking.md) preserves fixed body-table columns while breaking oversized unshaped words at grapheme boundaries. Automatic widths, nested cells and page bands retain their existing policies.

Selected 0.5.0-alpha.4 [font family identity qualification](../docs/font-family-identities.md) is shared by DOCX and native PDF. Extended Light, Display and similar designs retain their precise family names rather than impersonating their base family; ordinary four-face style linking remains supported.

## Additional native layout support

Unrotated DrawingML text boxes can use Word shape autofit. Wrapped text adjusts the height while retaining the specified width. Unwrapped text adjusts both dimensions. The final shape and contents must fit on the physical page.

A square-wrapped frame at either text margin can use height-only autofit. A saved margin-relative height percentage in this case leaves the measured text height in control.


A narrow profile admits direction properties on ordinary nonprinting header tabs and paragraph marks when the ordinary and complex-script faces and sizes match. The check runs after template evaluation. Visible text still follows the native script and direction checks.

Ordinary modern Word body and table-cell paragraphs use the visible runs to measure automatic or minimum line spacing. Empty paragraphs and soft line breaks retain their paragraph-mark metrics.

A foreground frame measured from the physical page can use solid strokes or the two Word medium-gap compound styles with a common color and nominal width.

A qualified page-relative text box can align to the left, center or right and to the top, center or bottom of the physical page. A fixed unrotated DrawingML text box can omit its horizontal text direction, zero text rotation, or top alignment. Alignment uses the finished frame size. A stroke on an expressly aligned page edge follows the physical page crop.

An inline DrawingML group in an otherwise empty header paragraph can combine a rectangular text box and a solid horizontal rule. Group scaling applies to the child coordinates. The inline height and its bottom clearance contribute to the header's occupied space.

Saved chapter settings on `pgNumType` preserve decimal numbering when the requested level has no possible heading in the source. A possible heading at that level or numbering style links still require chapter-prefix support and produce a diagnostic.

An unbound inline combo box in the main story prints its saved text and run styles, including a displayed placeholder. The list entries and last selection remain authoring metadata. Controls with data bindings or nontext runs remain outside this profile.

An unbound inline Word checkbox with a saved ballot box or ballot box with X (`U+2610` or `U+2612`) preserves its cached glyph, size and color. The saved run uses its high-ANSI face or its explicit East Asian font hint. The selected face must be supplied during conversion. Controls with other symbols, bindings or cell-level placement remain outside this profile.

Embedded Office SVG pictures may use an internal SVG part with static filled paths and a distinct embedded raster fallback. The renderer uses the SVG for qualified inputs with the existing picture placement. External references, scripts, complex styling and effects remain outside this profile.

In development mode, text-frame overflow diagnostics identify the affected dimension or physical edge and include the measured required and available space in points.

Fixed tables can retain empty grid positions at either outer edge of a row. The declared omission must agree with the physical column widths. Only actual cells paint their content and borders.

The Word numeric picture 0 is accepted on PAGE, NUMPAGES and SECTIONPAGES. These fields still resolve against the final pagination.

Ordinary unrotated fixed DrawingML text boxes in the main story can keep their original rectangle while longer text continues below it. The frame and text remain within the physical page.

In a merged table, permission for an ordinary row to split is accepted when the resolved table can keep the relevant row whole. The current restrictions for fragmenting merged cells still apply.

A qualified left-to-right paragraph can retain a bookmark at the end of its last physical line or at the start of an empty line. Links resolve to this anchor without adding printable characters.

Standalone text frames with omitted fill and outline declarations can retain their transparent paint. Explicit colors still follow the qualified frame paint profile.

Word paragraph styles can reset an inherited outline level to body text. Direct body-level overrides on heading paragraphs require additional qualification.

Generated contents require a style for each requested outline level used by a heading in the document. Unused requested levels can omit their styles.

Separately positioned page-fixed footer rectangles can retain Word's non-overlap flag when their physical boxes are disjoint. An explicit offset can start from the right margin.

Hyperlinks can retain the clickable area of tab runs, including the full gap for tabs without visible leaders. Existing navigation target validation applies.

Fixed body frames can share a page with footnotes when their painted bounds leave the actual footnote region clear. Intersections remain explicit layout errors.

Saved DrawingML outline properties can accompany an explicitly invisible frame outline. The stored properties are validated and the visible frame remains transparent.

A qualified Word page reference within its own internal hyperlink resolves to the actual page of the common target.

Fixed flat body tables with one solid color can use different qualified direct cell-border widths.

A background header picture can retain a closed tight wrapping contour that sits wholly above the body. In a single otherwise empty header paragraph, one or two such pictures can use negative paragraph-relative vertical offsets, measured from the start of the header. An unlinked picture wholly beyond the right edge of the page is omitted. Other kinds of shaped wrapping require separate qualification.
An otherwise empty header can retain one foreground picture with top-and-bottom wrapping. Its lower edge, vertical clearance and the anchor paragraph's line height determine the starting position of the body text.

Qualified fixed table cells can suppress the end mark while retaining visible text and ordinary tab layout.
An ordinary vertically merged origin can also suppress the final end mark while retaining all of its printed paragraphs.
An empty merged origin can suppress its only paragraph mark, with the specified row height still governing the minimum.
For a qualified empty merge, the visible outline keeps the origin's top border and the final continuation's bottom border.

Existing external-link targets can remain clickable inside a fixed unrotated text frame. Annotations use translated physical page coordinates.

When a hidden ordinary cell mark follows a trailing soft line break, the final unprinted line is omitted while earlier lines remain intact.

Isolated fixed unrotated footer frames can continue visible text below the nominal rectangle. The actual ink remains within the page and clear of other footer objects.

Numbered paragraph marks can retain their highlight on the label and supported separator.

Validated absent or nil text-run borders leave normal text drawing unchanged. A border around ordinary spaces before visible text retains its box and width. A trailing box made entirely of spaces can disappear at a manual line break or paragraph end, as it does in Word.

Embedded pictures with an explicitly invisible outline can retain a validated miter and empty arrow ends.

Validated saved fill, line and effects metadata leaves a frame's explicit unpainted appearance unchanged.

A complete legacy checkbox field with no form metadata or saved result remains unprinted.

When a qualified plain typography property differs between style parts, Word's primary styles control the result. Valid primary-only style references and reciprocal character links are preserved.

Saving HTML as separate files is an authoring preference and leaves PDF output unchanged.

The preference to save a document preview image leaves PDF output unchanged.

Page-fixed unwrapped pictures can keep an external link whose clickable rectangle follows the picture.

Qualified horizontal borders of equal width can retain regional colors across cells and horizontal merges. In qualified ordinary body tables, competing borders of one color can retain the physical side edges of cells merged across up to four rows. A fixed grid can move an entire vertical merge group to the next page when each side of the break has a complete solid rule of the same color. The two pages retain their respective rule widths.

A bounded final EMF object deletion can immediately precede a valid end record when only that deletion falls outside the recorded count. Near the right edge of a sufficiently wide unscaled RGB source-copy bitmap, up to two uncovered columns can be clipped without changing the source scale or bitmap limits.

Fixed unwrapped page-band pictures may retain their visible portion when a physical page edge clips the source crop. A fixed unwrapped picture with a signed vertical offset from the body margin uses the top body margin as its origin. A fixed footer picture with square wrapping on both sides uses the same coordinates when its wrapping exclusion is entirely below both the footer text and the body text area. Bounded signed crop values can expose part of the original image rectangle without changing its layout size.

An empty DrawingML picture stretch uses the full destination rectangle, like an explicit empty `fillRect`. Missing or repeated stretch elements and inset fill rectangles remain outside the qualified picture profile.

An embedded PNG or JPEG can carry one DrawingML duotone. The renderer maps the source luminance to the two sRGB, black/white preset, or document theme colors, preserving transparency. Qualified theme colors can apply a tint followed by saturation modulation. [Office duotone behavior](https://learn.microsoft.com/en-us/openspecs/office_standards/ms-oi29500/c4fb5e6e-431f-4152-91d2-3b48831d77af)

A picture whose stored transform qualifies for aspect fitting retains its source crop. The fitted size stays within the original inline allocation.

A terminal cell preference within the qualified downward rounding tolerance retains the saved fixed-table grid.

A fixed full-page header picture can layer behind body text while retaining the order of smaller header objects.

An isolated single-cell page-band table can keep its qualified top stroke and ordinary text.

A fixed unwrapped image in the first cell of an isolated one-row page-band table can retain its column and page offsets.

A qualified picture can keep tiny proportional discrepancy between its stored internal and outer extents. Fixed page-band table text can wrap an oversized word within its column.

A fixed left-aligned page-band table in current Word layout mode can extend into the saved right margin while staying within the page.

Qualified names can contain an ordinary colon or curly apostrophe. A closed same-paragraph bookmark can retain zero-valued column metadata.

An isolated qualified two-column automatic table can fall back to its saved grid when its styled contents need word wrapping. An ordinary first-line default tab before a hanging indent lands at that indent, and additional tabs follow the default grid. Automatic table widths use the same positions, including for shaded tabs. Automatic cell widths can measure one undecorated default tab between two ordinary text fields using the final field text. Text after the tab can wrap at word boundaries, and a subsequent soft line break resets measurement to the paragraph's continuation indent.

A plain white source background without children retains the default physical page appearance.

Within a render, crops and semantic copies of a picture can share its bounded decoded raster.

The checked setting for tracking future moved text does not alter the existing print model.

Existing hyperlink relationship diagnostics report their source part and relationship position without displaying the destination value.

A hidden Office Store task pane with an isolated internal package graph and no document bindings can be omitted from PDF conversion. The converter keeps the DOCX story content and uses the saved document without loading the add-in.

Dedicated fixed horizontal inline text frames can retain their visible rectangle and body-line metrics.

Qualified DrawingML text frames accept passive nonvisual identity properties. A fixed frame anchored to an ordinary body paragraph can reserve the full line width above and below its bounds, including when painted behind text.

Qualified square-wrapped side frames can grow vertically to fit their text. When height-only autofit determines the height, the adapter accepts a saved percentage relative to the margin.

Fixed square-wrapped body frames can reach the left or right text margin. Two such frames anchored to the same ordinary paragraph can share the page when their painted bounds are disjoint, with text flowing through the remaining column space.

Foreground body frames at the left text margin can wrap around a validated rectangular contour. Fixed frames retain a saved automatic rectangular contour that extends slightly beyond their measured dimensions.

External hyperlinks in fixed, unrotated foreground side frames remain clickable at their final page positions.

The first body paragraph can own both page-positioned and paragraph-positioned side frames. An inline picture can keep its own full line when its painted bounds clear the side-frame exclusions.

A fixed top-aligned side frame can omit the empty space after its final paragraph when checking whether the contents fit. Its last line can also use its painted text bounds within the frame's inner padding.

Fixed side frames owned by the first body paragraph can measure their width as a percentage of the text area. Horizontal alignment is resolved after sizing. Explicit automatic line spacing above single spacing for an ordinary standalone picture uses the paragraph's text style to measure the extra space.

A fixed text-relative table at the right margin can share vertical space with these frames when their painted bounds are disjoint. The table's saved side clearance and the frame boundaries both constrain the available line width.

A fixed centered table can preserve its position beside unprinted body paragraphs. Visible text that would intersect the table still requires a supported wrapping layout.

An ordinary paragraph with automatic, exact, or minimum line spacing that starts with a hard page break begins its text on the next page, even when the previous page has insufficient room for an additional empty line. Page-bottom footnotes remain with the pages containing their references.

The saved `spcFirstLastPara` switch is accepted in qualified fixed unrotated Word text boxes. Word's inline and anchored textbox exports preserve the same paragraph spacing for both switch values.

Lists in qualified body DrawingML textboxes share a sequence in source order, independent of list counters in the main story.

Default unbound rich-text wrappers preserve stored paragraphs in the main story, cells and textboxes. A validated italic end marker applies to the control's editing metadata.

The horizontal body-text profile includes Han, hiragana and katakana in ordinary left-aligned, single-spaced paragraphs with MS Gothic from 8 to 20 points. It uses character-oriented wrapping across saved runs and the Word line metrics for this face. This profile covers both natural and qualified vertical-grid spacing. Legacy single-byte and double-byte width balancing is inactive in space-free text without fields or symbol runs. Other East Asian typography settings and complex scripts follow their own qualification. Bounded legacy textbox inset preferences in page-band settings are inactive when neither page band contains VML objects.

Square-wrapped ordinary pictures retain Word's foreground layering and saved drawing order.

The qualified inactive punctuation overflow preference is retained for ordinary text. An explicitly disabled East Asian prohibited-line-break preference also keeps the ordinary paragraph layout.

A leading explicit page break keeps its physical boundary before a supported paragraph that keeps its lines together or stays with the following paragraph. This also applies to ordinary body flow with page-bottom footnotes.

Explicitly positioned unwrapped pictures can fit their source aspect ratio into qualified page or margin percentages.

Qualified bookmark destinations before a leading hard break retain the source page, and destinations after it follow the text.

An ordinary paragraph after a standalone contents end marker retains its text, formatting and links.

Supported fixed, unwrapped rectangular frames resolve their relative width and height independently.

A centered or decimal-aligned field can move left to remain inside the line when the full field fits after the preceding text.

An unresolved ordinary Word hyperlink keeps its visible text. Existing names resolve with explicit case-preserving identity.

An in-bounds stop can move the field to a continuation line. A right-aligned outside stop can use the physical margin of ordinary body text.

Ordinary header and footer paragraphs can keep a qualified right tab at the page-margin boundary.
A leading default tab can contribute to the alignment of ordinary centered or right-aligned text, including in headers and footers.

Plain trailing default tabs keep their advances on a single right-aligned text line. A saved Symbol bullet using the legacy U+F0FF marker prints as Word's hollow outline, with the size specified by the numbering level or the paragraph mark.

A plain-text control in a header or footer text frame can retain its saved formatting when the stored text exactly matches the package's built-in document title. A stale title or an unverifiable source produces a diagnostic at the binding.
Qualified one-row header and footer tables retain their top rule and empty spacer cells. A bare note label in a page band is rendered as a literal one, as Word displays it.

A standalone inline picture in a header or footer paragraph can retain one terminal soft line break, including in supported page-band table cells. A page-band paragraph can use ordinary tabs to position its only inline picture. An inline horizontal footer line can share a plain paragraph with a page number. It moves to the preceding line when their combined width exceeds the line width.

A fixed footer group can combine one opaque closed DrawingML path with one ordinary text frame. Straight and cubic segments keep their geometry, and artwork beyond the right edge is clipped by the physical page.

Legacy footer PAGE frames can preserve a center- or right-aligned number, or both, on the line anchored by a following empty paragraph. Their tab positions use the page margins, independent of the empty paragraph’s right indentation.

An ordinary paragraph may use Word’s saved list tab as a left tab without displaying a number.

A qualified unstyled picture with an empty outline has the same appearance as a picture without the outline. Visible outlines and unqualified effects still identify their source location.

Legacy Word compatibility switches for East Asian width balancing, backslash display, and justified soft returns are accepted when they cannot affect the qualified document. For ordinary Latin text, a saved zero complex-script font size in a style leaves the visible font unchanged. Passive smart tag identities can annotate ordinary runs, including nested annotations, while preserving the text and its formatting.
A qualified one-row page-band table may keep its saved text positions when its right edge extends slightly beyond the paper. Horizontal rules and cell fills are cropped at the physical edge.

An unpainted last left tab retains its font metrics when the requested blank advance extends past the line.

Qualified horizontal bands retain ordinary row lines without adding an interior vertical stroke to an outside-only table outline.

Separately stored Word hyperlink fragments retain the complete external destination and visible label.

An ordinary row with no owning note can stay whole in note-aware layout. A required physical row split retains an explicit diagnostic.

Oversized visible HTTP and HTTPS paths can wrap at existing character boundaries while retaining styling and navigation.

A matching visible web hyperlink can continue at a character boundary when the next preferred boundary is wider than the line.

A literal SET assignment may retain its result value for ordinary references when Word wraps the saved invisible result in its own bookmark.

An ordinary title sharing the opening field-code paragraph stays in its original place when the saved contents start in the next paragraph.

Qualified percentage cell shading, including 15% shading, blends the stored RGB colors into Word's PDF shade.

A fixed Word grid may retain a subpoint column when its actual spanning cells all have room for their margins.

A fixed text-relative table with an isolated anchor stays at its saved vertical offset while the body continues independently.

A bookmark after a standalone Word page break keeps its destination on the source page.

A right-aligned line with explicit center and right tab stops preserves the tab fields and follows Word's right-edge alignment.

A fixed, flat modern Word table can retain independent border strokes and measured cell clearances, including when a saved grid supplies omitted cell widths. When every cell in a complete fixed or automatically sized grid declares all four visible edges and its saved physical width, those edges replace a uniform table outline. Qualified inset and outset borders paint as solid strokes with their Word precedence when adjacent cells declare different borders. Ordinary rows with matching visible edges can keep those edges across pages even when another row uses a different border. A single repeated header can join those rows when its bottom edge matches their top edge.

A whole fixed row may continue on the next page when the adjoining strokes match the table's outside border.

A word moving to a narrower continuation line is measured against that line before applying the existing word-breaking policy.

Consecutive undecorated terminal tabs can occupy blank continuation lines when their default or ordinary left stops exceed the text area.

A final explicit left tab with an underscore leader can use its saved stop within one eighth of a point of the right text edge. In ordinary left-aligned text, this retains the leader on a blank line and suppresses it after visible text, as Word does at this boundary. The physical page limit still applies.

Ordinary decimal list numbers in body paragraphs inherit font and emphasis from a paragraph mark that sets the same explicit family for both Latin font slots and specifies its size. Explicit properties on the numbering level take precedence.

A row can split at ordinary line boundaries when its own sides and surrounding joins match the fixed table outline.

A visible run without a resolved font family reports the missing declaration at its source location.

Empty trailing fields after a nondecorated right tab also keep the blank continuation lines used by Word.

A Word Watermarks gallery wrapper can retain its ordinary saved header drawing, including an empty closing marker. The drawing itself still follows the native profile.

Built-in page-number galleries can carry qualified language, font and color metadata on the closing editing marker. The visible page field retains the formatting of its own runs. A validated pair of hidden gallery bookmarks can be omitted when the package has no fields or internal links that could use it.

A saved table of contents keeps its document styles when Word stores separate font properties for insertion and the control end mark. When the built-in contents listing has saved entries with valid internal bookmarks and the document has no visible outline headings, the engine can keep those entry titles and styles and resolve their page references from the generated pages. Repeated dot leaders at a bookmark can wrap without moving the destination from the first line.

Modern body tables with complete explicit margins in every cell retain their spacing and borders when the table does not declare default cell margins.

Fixed nested tables with complete direct margins can keep their saved grid and alignment inside non-splitting parent rows.

Blank endnote separator policies can remain in documents that contain no numbered endnotes. Existing footnote layout is preserved.

Word paragraph shading retains the explicit solid color or measured percentage blend, including through style inheritance.

Word run shading uses its own measured solid or percentage color while retaining paragraph backgrounds and text styling.

An empty footnote or endnote continuation notice with explicit zero paragraph spacing leaves note pagination intact.
A referenced blank footnote continuation notice with ordinary automatic line spacing reserves its measured height below the printed notes.

A valid bookmark ending before a cell's first paragraph keeps its original text boundary without adding a paragraph.

A Word list marked to restart after section breaks restarts in the main story at the next section. A manual page break and separate text-box lists keep their respective numbering sequences.

Unused Word picture-bullet definitions can retain either a validated internal PNG or a validated empty legacy VML placeholder without an image relationship. Visible picture bullets remain outside the qualified profile.

Modern fixed and automatic flat tables can retain distinct border colors when the strokes share one width.

An isolated nonoverlapping table with a qualified text-relative anchor can keep ordinary full-width flow with a 100% automatic width.
A near-full-width table centered between the margins can reserve space in the body when its horizontal grid and text-relative anchor are qualified.
The same placement can coexist with footnotes outside the table when the table and the reserved notes fit on its anchor page.

An explicit inline cell paragraph can cancel a saved floating style frame and its overlapping behavior while preserving the cell's text.

Fixed square-wrapped body frames that cover the text column retain their qualified bottom effect extent and the following text clearance.

For a qualified top-aligned fixed square-wrapped frame, text may use the bottom inset while it remains inside the original frame rectangle. The surrounding text retains the original wrap clearance.

Solid native table strokes can be up to six points. Modern flat tables with one border color retain mixed stroke widths, including with automatic layout.

A qualified full-width two-row merge preserves the blank continuation line and thicker hidden top-rule clearance without painting a divider.

Automatic and percentage cell widths preserve a qualified unbroken line when Word disables wrapping for that cell.
An ordinary one-column automatic table can widen and wrap repeated periods and ellipses used as form fillers. Cells with protected widths or disabled wrapping keep their declared behavior.
In a qualified flat table, keep-with-next on the first paragraph of the leading cell keeps the row with its successor. A vertically merged cell keeps its leading column as it continues across rows. The cell to its right can keep its own paragraphs together without controlling the row boundary. A paragraph in a cell spanning several columns can also keep its lines together. A group larger than one page starts on a fresh page and can continue across subsequent pages.
A heading can stay with a split first table row when its cells share a line grid. Differing grids work when the entire first row fits with the heading on the current page.

A hidden, undecorated empty cell marker contributes neither its final line nor its paragraph spacing.

Single underlines preserve explicit RGB independently of run ink, while automatic color follows that ink.

An isolated fixed drawing frame in the first header paragraph uses the band origin before the paragraph spacing.

Thick single underlines apply Word-verified line metrics within the measured 8–20 point range.

Development diagnostics name the conversion stage and its specific measured byte or part budget. The production response remains redacted.

A qualified inline or fixed unwrapped body picture preserves its declared viewport while fitting its stored aspect ratio. A supported inline EMF can use the same fitted geometry. A leading inline picture can share an ordinary left-aligned body paragraph with text, using its reserved width and baseline when the text wraps. Recognized drawing creation identifiers do not affect the render. A horizontal non-wrapping line can retain Word's unused vertical-distance markers and inactive saved fill. An ordinary body line can preserve Word's layout-in-cell setting outside a table.

A full-width solid background in the first header paragraph clips to the paper and preserves the positions of the frame, logo and body text.
A fixed, unwrapped frame can also use an unprinted later header paragraph as its origin. A single fixed page-positioned frame in an otherwise empty header can retain its saved no-overlap setting.
A qualifying centered header frame can resolve its width from the text margins and its height from the page. A full-width square-wrapped frame above the body margin reserves its measured height, trailing clearance and the unprinted anchor line.

Unwrapped body pictures align to the top, center or bottom of a physical page using the outer extent and effect distances.

Ordinary Basic Latin text keeps its ASCII typeface when Word saves a fallback hint for a different script.

An empty plain right tab within one twip of the text edge is consumed once. A subsequent default tab can place a short field in the free right margin when the whole field fits the physical page.

A fixed top-aligned inline text frame can show overflowing text inside the physical page while retaining its declared body line height. A preceding heading can stay with a dedicated inline frame, and an explicit page break before the frame still takes precedence.

An isolated fixed body table anchored vertically to text can keep an explicit horizontal offset from the left margin when its width fits the text area. Visible text alongside the floating table still requires wrapping support.

A fixed margin-offset table can retain direct thin horizontal rules and explicitly suppressed edges across horizontal spans when its saved grid and cell widths agree. The normal floating-table clearance checks apply to its surrounding body content.

Word compatibility mode 14 can fit a styled 100%-width table to the current text area when its saved grid and cell percentages agree. Horizontal spans preserve row shading and solid horizontal rules, including different rule colors and widths. The qualified grid keeps the legacy side padding when a zero indent specifies it. Fitted tables with horizontal rules can continue across pages within a row or between whole rows. Each page fragment retains its own top and bottom rules.

An ordinary fixed 100%-width body table in compatibility mode 14 can also retain a corroborated percentage grid with merged cells and one repeating header row. With an explicit zero indent and direct outer cell margins, Word positions the grid using the first row's padding. Solid cell outlines can use 1–3 point strokes of the same color.

An explicit fixed body table can use up to 20 columns within the shared grid budget. A legacy fixed percentage from 100% to 101% can use the saved column proportions when the grid agrees with the requested width and both direct outer cell paddings fit within the physical page. A row can omit one trailing slot up to 2 points wide when its recorded percentage agrees with the saved grid. These fixed grids can continue between whole rows with one leading header and complete solid cell outlines in one color, including mixed widths between 1 and 3 points. The next page repeats the leading header. A qualified full-width body row or a complete row of top-aligned cells with those outlines can split where the visible content in each cell fits. If the first fragment cannot fit the saved minimum row height, the row moves as a whole. Line and row breaks can still differ from Word. At a qualified landscape-to-portrait section transition, an unpainted marker after a table does not create an extra page when the section inherits an ordinary page-number footer.

A fixed table that covers the body column can use an explicit top offset from the physical page. A bounded sequence of full-width left-margin anchors can share a page, with body text flowing in the remaining space and consecutive tables keeping their vertical positions clear of each other.

A full-width automatic margin anchor can reuse a saved two-column grid with a spanning first row when all physical widths agree. A neutral automatic row shading exception preserves the underlying table fill.

An ordinary modern automatic body table can protect a merged cell’s physical preference when the column minimums fit the preferred table width. Unresolved competing widths produce a measured layout rejection. A paragraph set to stay with the next block can stay with the first printable fragment of a single-cell body row.

Explicit script theme roles in regular and high-ANSI run slots can select a script face according to the saved `themeFontLang` setting. This covers qualified Arabic, Hebrew and East Asian theme choices for otherwise ordinary text. Complex shaping and font permissions retain their existing rules.

Word documents with direct font choices for rendered Arabic runs can carry otherwise unused complex-script and East Asian theme names in their document defaults. The adapter validates and omits those inactive settings while retaining the Latin theme fonts. Active theme font selection and fields remain subject to the source profile.
Explicitly directed separators, dotted dates and single digits with or without a spaced en dash in a Hebrew paragraph use the saved complex-script font and size. Different ASCII and high-ANSI font choices do not replace the resolved complex-script face for this text.
Ordinary right-to-left body paragraphs map Word's signed indents to the physical starting and ending sides of the page. A first-line or hanging indent applies only to the starting edge of the first line.
Ordinary Hebrew body lines can measure mixed font sizes separately. Word's unprinted right-to-left paragraph mark leaves those printed line heights unchanged.
With explicit default fonts for every script and no theme font assignments, a validated theme language leaves the selected faces unchanged.

Ordinary paginated body text can use a bounded negative right paragraph indent when the printed glyphs remain inside the physical page. For an ordinary exact-height body line, `suppressBottomSpacing` may remove trailing space at a page boundary if the measured text fits. Word’s first-line suppression is accepted when no exact or minimum body line heights are active and there are no notes. For a single-column body, the section may explicitly use one footnote column or the default.

An eligible left-aligned picture on its own body line can extend into the free right page margin. Layout failures report the applicable measured width.

Two non-overlapping pictures with saved rectangular tight contours can retain their behind-text drawing order and paragraph offsets in an unprinted closing sequence. Their contours leave the remaining empty paragraphs clear.

A centered, single-row page-band table with symmetric side edges can follow Word's right-to-left visual order. Fixed, unwrapped pictures can use the first unprinted paragraph in either outer cell as their position reference.

A validated shadow occlusion flag leaves an unshadowed raster unchanged. A single pair of differently cased identifiers for the same inactive flag is also qualified. Actual shadow effects and unknown extension payloads remain subject to profile checks.

Page-fixed background pictures with explicit page offsets can extend beyond the physical page. The painted picture is clipped at the page edge while retaining its scale and source crop. Completely off-page pictures remain unsupported.

Ordinary dotted run underlines follow the font's underline thickness, use a 1.44-point dot and gap, and retain the requested underline color across formatted text.

A kept heading reserves the start of its next ordinary paragraph even when that paragraph owns a fixed unwrapped page picture.

A fixed ordinary body table can omit edge grid columns while retaining a bottom rule on the cells that remain. Conditional column styling still uses the saved grid and must be unaffected by the omission.

For a qualified fixed body table with a physical preferred width, ordinary cells can take their widths from the saved grid when they have no explicit preference. Sub-point differences caused by Word truncating fractional grid columns retain the saved position of the column boundaries.

Qualified unwrapped paragraph-relative pictures in headers and footers may extend past a paper edge. They retain their position and scale while their visible portions are clipped. An equivalent body picture may bleed through the top edge of its page when its whole width fits.

An explicit Word symbol run can preserve a qualified private-use glyph from the supplied symbol font and the run’s existing styling. Missing fonts or glyphs remain explicit conversion errors.

For ordinary regular text, a supplied Cambria Math face can provide the rounded-square glyph U+25A2 when the requested face lacks it. The surrounding text keeps its original face and the symbol remains searchable text in the PDF.

Inline pictures in body text, headers and footers preserve their position when Word stores valid text-wrap distances. Inline effect extents still contribute to layout.

An inline image alone in a left-aligned or justified paragraph can use the full text width when only its saved right effect extent exceeds the line by up to half a point. The full image and its vertical effect space are preserved.

Qualified modern centered two-column tables can keep a full-width merged heading and complete matching cell outlines, including when those outlines repeat a table-style border.

Wider centered tables with complete matching cell outlines can preserve horizontal merges when a complete physical row confirms the saved column grid. An unmerged cell with a zero automatic width can take its preference from that grid. The renderer still measures the bound cell content when fitting the table.

The same centered table profile supports single-column vertical merges alongside horizontal spans. When a consistent grid has been fitted to the section width, the stored grid guides the cell and table width preferences.

A plain empty paragraph immediately after the final table can stay on that page when it fits inside the original bottom margin and exceeds the footer reservation by at most a quarter point. Visible final content and space reserved for footnotes keep their normal placement rules.

A qualified full-width percentage table can preserve its saved physical grid and explicit cell borders when those borders take precedence over a redundant single or outset table outline. An empty continuation of a vertical merge uses the alignment of the cell that owns its content.

A fixed body table with matching saved widths and a saved trailing omitted column can keep bounded mixed solid borders across horizontal and vertical spans. Both the inherited outline and direct cell strokes remain available to the shared border resolver.

A left-aligned automatic table with a saved grid wider than the paper can retain its full visible prefix when the trailing slots are omitted or explicitly unpainted, empty cells. The renderer requires the saved cell widths and empty paragraph metrics to agree before excluding those slots from the print layout.

Automatic table widths can measure a consecutive group of default tabs before or between ordinary text fields in a left-aligned or justified paragraph. Background shading retains the same spacing and follows the resolved tab advances. In a tab-only cell, plain tabs add no intrinsic width, and shaded tabs contribute width through the last shaded advance. Explicit stops, links, underlining and strikethrough remain outside this automatic-width qualification. When the first default tab on an ordinary text line points past the right edge, its field can continue at a default stop on the following line. The tab background moves with the field. A shaded tab at the paragraph end can occupy a continuation line on its own. If an overflowing tab precedes a manual line break, the break still starts the following line.

A paragraph can preserve its tab stops alongside a floating image when its lines keep the full text width. A tab-only anchor retains the same line advance as an ordinary tab-only paragraph.

In ordinary left-aligned cells with modern Word compatibility settings, fitting leading spaces keep their horizontal advance. An unadorned leading run that occupies one full line advances to the next line before displaying text.

A final single-column continuous section can keep ordinary paragraphs on the same physical page as the preceding section. The following text uses its own narrower margins, and the page retains the preceding section's header and footer. This qualification covers documents that fit on one page with matching paper, top margins and line grids.

A paragraph-anchored, full-width square-wrap frame with height-only autofit reserves its measured height. For an explicitly right-aligned frame, Word's saved right effect extent also determines the printed horizontal position.

An ordinary table can stay above a paragraph-anchored frame when it fits in the available space. If the frame blocks the first row, the table starts below it. Splitting a table across the frame on the same page remains outside the profile.

A narrow floating table with a fixed saved grid can use the left margin when its anchor paragraph and the flow up to an explicit page break are blank. A small negative vertical offset uses space within the preceding blank paragraph.

A nonoverlapping text-relative table that fills the body width can continue by rows across a page boundary. Its saved vertical offset applies where the first fragment starts. Continued rows use the normal top margin of the following page.

A full-width body table anchored to the physical page and the left margin accepts equal side clearances from 1 to 9 points. On pages without headers or footers, its fixed position may precede unpainted blank body lines. Visible preceding content and other floating objects still require a separately qualified layout.

A foreground text frame on a dedicated picture cover keeps its placement and stacking order. The picture's wrap is retained. An unused hidden zero-length Word selection at the end of the frame can be omitted from the PDF layout.

A square-wrapped picture can repeat the anchor's wrap distances on the wrap element when the values agree. For a qualified isolated body picture, a right effect extent up to one point extends the wrap clearance without moving or resizing the picture.

A large square-wrapped picture on a dedicated first-page cover can retain its original size and be clipped at the physical paper edges. When the wrapping fills the entire body area, a following continuous section starts on the next page and uses its own page layout.

A full-width square-wrapped picture in an otherwise empty two-paragraph footer reserves space for the picture and the following blank paragraph. An isolated transparent, empty vertical-text marker that fits entirely above the body can be omitted from the header.

A fixed inline rectangle can carry text without an explicit text-box flag. Word places a rectangle alone on a justified line at the left edge. Its horizontal drawing mode determines text direction when Word saves a redundant vertical paragraph marker inside the rectangle. In ordinary table cells, bounded groups of solid VML polygons keep their recorded inline size, stacking order and holes.

An unwrapped transparent VML text frame in the bottom page strip can retain its page-relative position and drawing order. A fixed legacy table with matching stored widths keeps its uniform grid when Word explicitly suppresses the top edge inside a vertical merge.

The corresponding unwrapped VML text frame in a header can be drawn above a page-relative VML background group. Qualified groups preserve their solid background, filled polygons and small internal PNGs in their original order.
The same profile retains a narrow saved edge stroke and supports interleaved polygons and pictures when a later polygon does not overlap an earlier picture.

Tracked Word text saved across adjacent runs can retain its interword spaces where the text nodes omit an explicit whitespace policy. Fixed legacy tables with explicit matching cell widths can also retain solid quarter-point cell borders over a uniform half-point table grid.

An ordinary body bullet can use the matching saved hanging indent for the start of its text when Word saves no compatibility mode and leaves the numbering tab implicit. This also covers a pair of ordinary tab stops one twip on either side of the indent.

An unrotated fixed first-page text frame with a rectangular tight-wrap contour can leave room to its right for body text. A heading inside an unrotated page-relative frame keeps its outline destination at the printed position.

A qualified solid rectangle or straight-edged polygon behind the first body paragraph can be clipped at the physical page edge. The fill and visible parts of a solid rectangular outline retain their position and stacking order.

A tight-wrapped picture anchored to the top margin can keep its printed bounds above the body. An unedited shaped contour is supported when its body portion fits entirely within the first empty anchor line. That picture and a separate fixed text frame may share the same anchor when their painted bounds are disjoint.

A fixed tight-wrapped text frame can measure its vertical offset from the top text margin. Heading bookmarks inside the frame resolve to the printed text and can coexist with the generated outline destination.

Two fixed transparent text frames can have intersecting wrap contours when their printed text is vertically separate. Both contours still reserve body space. A keep group can start on the next page when a full-width floating picture fills the remainder of the current text area.

A full-width tight-wrapped picture can align to the physical right and bottom edges of the page. A small saved right-alignment effect clips the picture at the paper. Its wrap region ends at the lower text margin, while the image remains visible down to the physical page edge.

An eligible baseline color JPEG can stay compressed in the PDF when its normalized PNG exceeds the image byte budget. The embedded stream omits EXIF, Photoshop metadata and comments. The original source, decoded image and output limits apply.

Complete direct single-stroke cell borders can cover a uniform outset table outline. A qualified text-relative table with a complete saved grid retains its independent border colors, minimum row heights and physical width into the right margin.

In an ordinary unmerged body table, a single-row horizontal style band with disabled perimeter edges can carry redundant disabled inner and diagonal edges. The supported table grid and direct cell strokes retain their original paint.

A centered body picture with top-and-bottom wrapping includes a small saved right effect when calculating its horizontal center. An isolated square-wrapped body picture can use the top margin as its vertical reference while retaining the saved wrap clearances.

A column break in an ordinary single-column body paragraph advances to the next page. A qualified margin-relative square picture can retain a small lower wrap clearance without moving or resizing the painted image.

A centered top-and-bottom picture anchored to a body paragraph measures its vertical offset before the paragraph's leading space. Qualified margin-relative square pictures retain up to half a point of saved right and bottom wrap clearance.

A fixed square-wrapped body picture can start within the space before its owning paragraph. Earlier body lines retain their layout. A long simple hyperlink whose displayed address matches its target can move to a fresh line after prose and continue across lines with the same link target.

A low picture with top-and-bottom wrapping can stay on the page when the opening lines of its anchor paragraph fit above it. Qualified 12-point Calibri paragraphs in modern Word documents can use bounded interword space compression with justified, one-and-a-half line spacing.

A fixed group of nonoverlapping rectangles in a single row can retain its fills, outlines and top-and-bottom wrapping as vector artwork in the PDF.

In ordinary center- or right-aligned body lists with text only, the first line and its number or bullet move together.
