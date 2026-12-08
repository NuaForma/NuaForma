# NuaForma documentation

- [Horizontal table alignment](table-alignment.md): candidate left/center/right placement after width negotiation.

- [Tabs inside lists](list-tabs.md): candidate inline tab controls following list markers and hanging indentation.
- [Page breaks inside lists](list-page-breaks.md): numbered-item continuation, deliberate blank pages and ending boundaries.

- [Non-wrapping drawing extents](unwrapped-drawing-extents.md): candidate passive extents and validated Office frame paint/text settings.

- [Floating drawing order](floating-drawing-order.md): candidate physical layers, ordering and Word anchor editing metadata.

- [Word text edges and picture padding](whitespace-and-image-padding.md): XML whitespace defaults and measured inline picture extents.

- [Scaling and page boundaries](scaling-and-page-breaks.md): horizontal text scaling and explicit page breaks within one logical paragraph.

- [Paragraph formatting](paragraph-formatting.md): solid paragraph backgrounds and Word-compatible automatic line spacing below one line.

- [Text backgrounds](text-backgrounds.md): highlighting, solid run shading, inherited colors and Word-backed A4/Letter controls.

- [Tabs after data expansion](tab-collisions.md): Word-compatible alignment collisions, passed stops and A4/Letter template controls.

- [Soft line breaks](soft-line-breaks.md): typed inline controls, explicit paragraph-mark metrics and Word-backed body/table/band/pagination tests.

- [Exact-leading text and physical page bounds](exact-leading-ink.md): virtual measurement, final ink checks and Word-backed A4/Letter controls (source #295).

- [Word print preferences and contained nested tables](word-print-preferences-and-contained-tables.md): numbering display names, image save-DPI, theme locks, zero-gutter positioning, bounded nested indentation and legacy percentage-table right margins (#283–#287, #279 follow-up; locally qualified, unreleased).
- [Word table placement and numbering inheritance](word-table-and-numbering-inheritance.md): signed physical indentation, previous grids, definition links and inherited numbering levels (#279–#282).
- [Word print-source metadata and numeric spellings](word-review-and-numeric-spellings.md): qualified review/view/preview metadata, horizontal defaults and integer binding (#273–#278).

- [Cell margins and final-line tabs](word-cell-margins-and-final-tabs.md): physical cell frames, first-row fragmentation and inactive run formatting (source #268–#271).
- [Minimum table row heights](minimum-table-row-heights.md): neutral physical row floors and three-page Word controls on A4/Letter (source #264).
- [Image compression-state metadata](image-compression-states.md): qualified embedded picture hints and seven-image Word controls (source #262).
- [Font-defined private glyphs](private-font-glyphs.md): bounded caller-font symbols and preserved logical aliases (source #258).
- [Word table style defaults](word-table-style-defaults.md): default/derived table margins and ordinary border variants (source #260).
- [Preferred table widths](preferred-table-widths.md): shared automatic layout with physical/percentage preferences (source #259).

Choose a guide for the task you want to complete. Module guides are the technical reference; this index links to them rather than maintaining duplicate API descriptions.

## Use NuaForma

- [Project overview](../README.md) and [website/downloads](https://nuaforma.dev).
- [Template language](../nuaforma-template/README.md): placeholders, null/missing values, conditions, nested repetitions, formatting and pipes.
- [Word templates](../nuaforma-docx/README.md): paragraph/table rules, text boxes, images, fonts and watermarks.
- [Rich text](rich-text.md): explicit bounded RTF insertion, independent boundary trims, inline placement and font policies (selected for alpha.5).
- [Checkbox content](checkbox-content.md): boolean expressions and font-independent inline vector marks (selected for 0.5.0-alpha.4).
- [PDF output](../nuaforma-docx-pdf/README.md): standard/PDF-A profiles, font requirements, isolation and fidelity limits.
- [Native JPEG pictures and label metadata (source #226)](native-picture-compatibility.md): bounded image decoding, package validation and Playground impact.
- [Word editor/web settings](word-editor-settings.md): qualified shape identifiers, HTML-export preferences and passive privacy/drawing-grid settings that preserve print layout (source #227 / #229 / #230).
- [Word fields and bookmarks](word-fields-and-bookmarks.md): actual single/multi-paragraph string properties, literal assignments, legacy checkboxes and block-level bookmark boundaries (source #228 / #229).
- [REST API](../nuaforma-server/README.md): multipart requests/resources, capabilities, assessment, errors and downloadable OpenAPI JSON/YAML.
- [Embedded Java/Kotlin examples](../examples/embedded/README.md): consume library artifacts without running a server.
- [Development Playground](../nuaforma-playground/README.md): prepare/export requests, select/upload fonts and generate documents through the same API; distributed as a separate development-only container.
- [Playground template cleanup](template-cleanup.md): remove unsupported constructs from a copied template without evaluating markers; caller-owned visual review (source #191).
- [Marked template diagnostic PDF](template-diagnostic-pdf.md): development-only parser error navigation, available since 0.3.0-alpha.4.

- [Word notes](../tools/pdf-evaluation/own-engine/NOTES.md): qualified footnotes/endnotes, bounded Chicago symbols and automatic separator spacing (source #230).
- [Lists and minimum line spacing](native-list-spacing-compatibility.md): source-ordered table lists, deeper starts, bounded overrides, `atLeast` and one-section note restart preferences (source #231).
- [Word typography preferences](word-typography-preferences.md): trailing-space underlines, inherited punctuation/hyphenation guards, editor metadata and bounded standard-contextual ligatures (source #232).

## Deploy and operate

- [Source service container](../deployment/pdf-runtime/SERVICE.md): building, configuration, limits and shutdown. The service and separate Playground share the native provider and independently isolated validators.
- [ARM64 and Podman](../deployment/pdf-runtime/ARM64.md), [runtime default security policies](../deployment/pdf-runtime/APPARMOR.md) and [container/validator boundaries](../deployment/pdf-runtime/README.md).
- [Font and extension mounts](../deployment/pdf-runtime/MOUNTS.md).
- [Operational logging](logging.md): correlation, safe errors and sensitive development diagnostics.
- [Health endpoints](health.md) and [source Helm chart](../deployment/helm/README.md).
- [Static CycloneDX inventory](sbom.md): component scope, exclusions and build-time validation.
- [Java runtime compatibility](java-runtime-compatibility.md): Java 17 libraries, Java 25 server/Playground and separate Java 17 validators.

## Release

- [Single-final-approval release procedure](release-process.md): green CI, build once, verify identity/source coverage and publish under one final review.

## Develop, extend and contribute

- [Build and test](development.md).
- [Code quality and coverage](code-quality.md): SonarQube Cloud, JVM coverage and safe CI setup.
- [Branches, releases and the separate website](branch-workflow.md).
- [Own PDF engine design](architecture/conversion-engine.md): shared `nuaforma-pdf`, native DOCX adapter, shared layout/writing model, planned ODT adapter and remaining milestones.
- [Own PDF engine foundation](../nuaforma-pdf/README.md): the shared renderer used by the registered DOCX/PDF provider, with bounded pagination, tables, page bands, frames and image wrapping.
- [Own-engine DOCX fidelity proof](../tools/pdf-evaluation/own-engine/README.md): strict synthetic DOCX-to-neutral-model adapter, real Word-exported reference, reproducible overlay/difference and measured scope/limitations.
- [Own-engine report fidelity trial](../tools/pdf-evaluation/own-engine/REPORT.md): fixed tables, repeated column headers, header/footer bands and flowing pagination, with a Word comparison recorded per page.
- [Own-engine advanced table trials](../tools/pdf-evaluation/own-engine/ADVANCED.md): horizontal/vertical merges, nested tables and split rows, with actual Word references and per-page differences including Word's oversized-row clipping.
- [Own-engine frame trials](../tools/pdf-evaluation/own-engine/FRAMES.md): images in both page bands, text frames, wrapping, rotations and full-page barcode decoding, plus concurrent shared-engine verification.
- [Native requested-watermark qualification](../tools/pdf-evaluation/own-engine/WATERMARKS.md): original-scope restoration, profile restrictions, genuine Word references and protected visual regressions.
- [Own-engine roadmap](architecture/own-engine-roadmap.md): prioritized increments, delivery gates and current scope.
- [Own-engine paragraph pagination](../tools/pdf-evaluation/own-engine/PAGINATION.md): keeps, widow/orphan control and explicit page breaks compared with a real Word export.
- [Own-engine lists and numbering](../tools/pdf-evaluation/own-engine/LISTS.md): bullets, multiple levels, shared sequences/restarts, styled labels and chapter numbering compared per page with Word.
- [Create/install extensions](extensions.md) and the [independent value-pipe example](../examples/value-pipes/README.md).
- [Contribution guidelines](../CONTRIBUTING.md).
- [Architecture decisions](../ARCHITECTURE.md), [provider contracts](../nuaforma-contracts/README.md) and [provider discovery/core](../nuaforma-core/README.md).
- [Dependency reviews](../DEPENDENCIES.md), [third-party notices](../THIRD_PARTY.md) and [license](../LICENSE).

## Source versus published versions

Unreleased #234 qualifies [Word-compatible synthetic bold](word-synthetic-bold.md) and its additive neutral style API, with unchanged DOCX embedding and EMF font policies.

Unreleased #233 qualifies [passive Office package resources](word-passive-office-package.md), with strict graph checks and unchanged caller-font requirements.

This checkout uses the native DOCX reader and shared `nuaforma-pdf` renderer. Libraries target Java 17; server/Playground use Java 25, with separate Java 17 PDF validators. This guide targets the native engine selected for `0.5.0-alpha.9`. Consult the actual signed release and matching Maven/container artifacts for published availability; older LibreOffice-based images do not gain this implementation automatically. Source builds and checks do not themselves publish artifacts. Local evaluation can use staged libraries and the source container; publication retains its candidate-specific qualification and approval gates.

Published 0.4.0-alpha.1 retains runtime contract `0.8`, accepting compatible provider minima `0.1` through `0.8`. Its DOCX/PDF providers require 0.8 for optional document inspection and source diagnostics; rich-text metadata and the PDF diagnostic facet remain available. Keep all NuaForma libraries aligned and review the [rich-text compatibility notes](rich-text.md#contracts-and-compatibility) when upgrading extensions. PDF generation defaults to PDF/A-3b. Only exact `NUAFORMA_PDFA_VALIDATION=false` delegates conformance checking downstream; structural/font checks and the container validation boundary remain mandatory. See the [current PDF guide](../nuaforma-docx-pdf/README.md).

Selected 0.4.0-alpha.2 (#191) adds the Playground-only template-cleanup facet under contract `0.9`; source runtimes accept compatible minima `0.1` through `0.9`. New PDF providers require 0.9; published alpha.1 artifacts and older provider JVM descriptors remain unchanged. See [cleanup behavior and boundaries](template-cleanup.md).

XLSX, ODT and ODS, external template retrieval, signable PDF fields, PDF/A level A and PDF/UA remain planned. Attachments and encryption are not implemented. The [roadmap](architecture/own-engine-roadmap.md) distinguishes qualified combinations from further work.

## Maintainer release guides

- [Maven Central signing, upload and publication](maven-central-releases.md).
- [Container qualification and publication](container-releases.md), including mandatory website/download synchronization.
- [Bundled runtime licensing/source provision](runtime-distribution.md).

Preparation, publication and website deployment are separate actions. These guides do not authorize a release or deploy the site.

## Development Maven publications

See [Nexus publishing](nexus-publishing.md) for stable-versus-prerelease routing, automatic develop snapshots and manual dispatch, repository setup and anonymous Maven/Gradle consumption. [The release procedure](release-process.md) retains the single final approval for immutable product releases.

Unreleased source contract 0.8 adds [source diagnostics and DOCX inspection](template-diagnostic-pdf.md#source-diagnostics-and-docx-inspection-unreleased-170); built-in providers require 0.8. The released alpha.5 baseline described above remains 0.7.

Version 0.4.0-alpha.3 adds qualified paragraph-mark metrics, signed/hanging indents, measured header/footer reservation and a bounded EMF subset. See the [Word compatibility profile](../tools/pdf-evaluation/own-engine/WORD_COMPATIBILITY.md), [release notes](../release-notes/0.4.0-alpha.3.md) and [candidate runtime audit](release-0.4.0-alpha.3-audit.md).

Version 0.4.0-alpha.4 (#203) preserves qualified [floating Word stories and paragraph-mark formatting](../tools/pdf-evaluation/own-engine/WORD_FLOATING_BANDS.md), with focused cleanup and explicit remaining source limits.

See the [alpha.4 release notes](../release-notes/0.4.0-alpha.4.md) and [candidate runtime audit](release-0.4.0-alpha.4-audit.md).

Version 0.4.0-alpha.6 (#208) preserves validated style revision metadata and focuses unsupported drawing diagnostics/cleanup. See the [release notes](../release-notes/0.4.0-alpha.6.md) and [candidate runtime audit](release-0.4.0-alpha.6-audit.md).

Version 0.4.0-alpha.6 (#213) preserves qualified picture metadata and described EMF headers, with cleanup results beside the Playground control. See the [profile](word-picture-metadata.md), [release notes](../release-notes/0.4.0-alpha.6.md) and [candidate audit](release-0.4.0-alpha.6-audit.md).

Version 0.4.0-alpha.7 (#218) treats bounded EMF header-description text as unused metadata, retaining otherwise supported logos without requiring a terminator. Invalid ranges and unsupported graphics remain errors. See the [compatibility policy](word-picture-metadata.md#bounded-description-compatibility-040-alpha7-218). See the [release notes](../release-notes/0.4.0-alpha.7.md) and [candidate audit](release-0.4.0-alpha.7-audit.md).

Unreleased #223 qualifies solid/null extended-pen metadata and separates actual pattern/bitmap failures in diagnostics. See [the pen profile](word-picture-metadata.md#solid-and-null-pen-metadata-unreleased-223); this source change is not a new published alpha.

- [Paragraph justification and passive Word metadata](word-justification-metadata.md): source qualification, Word reference and retained strict boundaries.

- [Automatic East Asian text spacing](word-automatic-text-spacing.md): qualified inactive switches, field-aware guards and A4/Letter Word references.

- [Automatic right-indent adjustment](word-right-indent-adjustment.md): validated inactive-grid paragraph switches and unchanged Word/golden geometry.

- [Paragraph metadata](word-paragraph-metadata.md): qualified baselines, inherited run language and alternate style display names.

- [Conditional Word objects](word-markup-compatibility.md): one selected representation for native PDF processing and diagnostics.

- [Mixed natural line spacing](mixed-natural-line-spacing.md): physical wrapped-line metrics, variable-height pagination and bounded combinations.

- [Word compatibility modes](word-compatibility-modes.md): qualified mode-14 layout, strict settings validation and independent Word references.
- [Word run theme colors](word-theme-colors.md): bounded palette resolution, HSL tint/shade, style inheritance and original-source validation.
- [Initial sections, form protection and printer trays](word-initial-section-metadata.md): bounded initial-continuous admission, preserved editing metadata and mixed-paper Word proofs.
- [Physical OOXML trash items](word-package-trash.md): bounded admission of standard discarded ZIP data without template or layout participation.
- [Mixed Latin font roles](word-mixed-latin-fonts.md): independent ASCII/high-ANSI inheritance, Word comparisons, script limits and unchanged shared PDF contracts.
- [Passive picture, revision and proofing preferences](word-passive-editing-preferences.md): original-source validation, preserved templates and unchanged printed pages.

Unreleased #250 extends [passive custom XML storage](word-passive-office-package.md#unbound-custom-xml-data-source-250) with bounded unbound data, exact owned graphs and preserved template bytes. Active bindings remain unsupported.

Unreleased #251 qualifies [unused document-variable storage](word-passive-editing-preferences.md#unused-document-variable-storage-source-251), with original-source checks and unchanged template bytes. Displayed `DOCVARIABLE` fields remain unsupported.

Unreleased #252 qualifies [Unicode spaces at run boundaries](word-unicode-spaces.md), preserving nonbreaking content without redundant XML space markers.

Unreleased #253 extends [bookmark qualification](word-fields-and-bookmarks.md#ordered-table-bookmark-endings-source-253) with ordered table-level endings and the existing strict text-reference guard.

Unreleased #254–#257 qualify original proofing preferences, printer-tray metadata, empty unused editing bookmarks and explicit default font hints through the linked Word guides above. Their A4/Letter counterfactuals retain existing Word/golden pixels and original template bytes.

- [Character spacing](character-spacing.md): shared physical tracking and qualified DOCX translation (#266).
- [Theme cell fills](theme-cell-fills.md): direct/inherited theme backgrounds and Word controls (#265).

- [Word paragraph-style defaults](word-paragraph-style-defaults.md): qualified implicit defaults and source retention (unreleased source work).

- [Word note separator metadata](word-note-separator-metadata.md): qualified nonprinting control formatting, original-source guards and retained pagination limits.

- [Word cell paragraph pagination](word-cell-pagination-defaults.md): ordinary body-cell keeps, first-row fragments, independent Word controls and retained limits (unreleased #296/#298).

- [Wide fixed body tables](wide-fixed-tables.md): retain declared columns inside the physical page without widening nested cells or page bands.

- [Long words in fixed cells](long-word-breaking.md): opt-in grapheme-safe wrapping with preserved columns, source offsets and measured overflow.

Selected 0.5.0-alpha.9 preserves more Word table layouts, page-band logos, paragraph formatting and saved fields. It supports qualified German automatic hyphenation and retains eligible full-size JPEGs. See the [release notes](../release-notes/0.5.0-alpha.9.md) and [candidate audit](release-0.5.0-alpha.9-audit.md).

- [Font family and face identity](font-family-identities.md): shared bounded OpenType naming and extended variant qualification (unreleased source).
