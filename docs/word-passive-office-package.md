# Passive Office package resources (source #233 and #250)

This unreleased source profile admits bounded, validated resources without treating them as printed text or template instructions. It does not add custom-XML binding, external resource retrieval, source-font substitution or arbitrary DrawingML effects.

- A single empty `mso-contentType` processing instruction before the root of `customXml/itemN.xml` is accepted. Other instructions, nonempty arguments, duplicate instructions, instructions inside/after the root, DTDs and entities remain errors. Generic XML parsing remains strict; malformed conversion-copy diagnostics identify the offending part.
- Internally owned, unbound custom XML data is excluded only from the private print model. Source #250 extends the original Office property-panel root allowlist to arbitrary passive data, after bounded ownership, relationship, content-type and optional datastore-property checks. Data, schema references and code-like strings are never executed, fetched or treated as template instructions. Any Word data binding remains an error. Bibliography namespace content and parts whose datastore properties declare the bibliography schema retain separate strict bibliography admission, including foreign or malformed-root rejection.
- `word/stylesWithEffects.xml` requires its matching relationship/content type and equivalent supported ordinary styles/defaults. XML prefix, property order and equivalent on/off spelling do not create false differences. Additional ordinary styles must be unused and nondefault. Active or divergent formatting remains unsupported. Cleanup of that failure removes the auxiliary part rather than ordinary styles or story text.

A qualified ordinary paragraph style can supply an explicit font, size and
color when its effect copy omits the run properties. An East Asian font slot
can repeat the same qualified family as the Latin slots.
For legacy compatibility mode 14, the ordinary style also takes precedence
over a qualified saved copy of after-spacing, explicit Latin font aliases,
themed text color and a single themed bottom rule. Other differences retain
the source diagnostic. [Microsoft's styles-with-effects specification](https://learn.microsoft.com/en-us/openspecs/office_standards/ms-docx/6d73a0c5-2d94-461e-81c8-843ad0e911a6)
- Empty or internally owned font-table relationships and bounded `.ttf`/`.odttf` resources are accepted after graph/identity checks. Source font declarations are excluded from the private print model; font bytes are not decoded or installed. The caller must still supply every used face through the existing font catalogue. Missing fonts remain an error.
- Internal PNG/JPEG theme-image relationships are accepted when complete and unused by printed theme-style references. Missing, external, orphaned and ambiguous resources remain errors. Active theme-style use with these images is not qualified.

The original package is retained by the owning DOCX serializer. Admission changes only the reader's request-local print model. Existing archive/XML limits, deadlines, cancellation and output validation remain unchanged. No public API, dependency or request option is added.

## Playground and regression coverage

The Playground uses the same provider. Qualified packages need no cleanup changes; unsupported active resources still produce source diagnostics and focused cleanup. Metadata containing braces does not activate template evaluation. There is no permissive fallback or automatic font replacement.

Two synthetic A4/Letter fixtures combine all admitted graphs, with nonprinting unclosed-brace metadata, embedded Liberation Sans, an unused theme image and equivalent auxiliary styles. Real Microsoft Word exports are committed with source/PDF hash provenance. All four PDF profiles must match the existing typography golden images exactly, retain Word text positions and embed caller fonts. Tests also cover malformed graphs, divergent styles, no network retrieval, missing caller fonts, cancellation and cleanup retaining story/style bytes. Existing bibliography rejection tests remain applicable.

Fixtures live under `nuaforma-docx-pdf/src/test/resources/passive-office-package`. The utility `tools/pdf-evaluation/own-engine/build_passive_office_fixture.py` takes `--base`, `--theme-source`, `--font` and a fresh `--output`; it refuses to replace a fixture. The A4 base is `typography-preferences/trailing-1/source.docx`; Letter uses `typography-preferences/bands-letter/source.docx`. The theme comes from the own-engine styles fixture and the font from the approved Liberation Sans test resources. Export each new source with `export_word.ps1 -Source ... -Output ... -UpdateFields`. Existing golden files are immutable; these cases reuse the corresponding base images.

The scope follows Microsoft's descriptions of [styles parts](https://learn.microsoft.com/en-us/office/open-xml/word/how-to-extract-styles-from-a-word-processing-document) and [document-property custom XML](https://learn.microsoft.com/en-us/previous-versions/office/developer/sharepoint-2010/bb447589%28v%3Doffice.14%29). These references describe the formats; the restrictions above define NuaForma's qualified subset.

## Unbound custom XML data (source #250)

Data parts remain bounded to `item1.xml` through `item99.xml`, with at most 16,384 elements per admitted data tree. Each requires exactly one internal main-document custom-data relationship. An optional properties sidecar must be independently owned, have the standard content type, a valid datastore identity and bounded schema-reference strings. Shared sidecars, missing parts, ambiguous IDs, external/foreign edges, malformed XML, unsupported Word/DrawingML/XSL data namespaces and active data mappings reject. The existing archive, XML, cancellation and byte budgets still apply; passive data is not a way to bypass them.

The untouched custom-data graph is checked before DOCX serialization can drop malformed relationships or normalize content-type failures. Development errors identify the original part and XML path without including stored payload text. The reader independently repeats graph admission for the print interpretation.

Case-consistent `customXml` directory spelling variants are qualified for these owned data graphs, with exact relationship targets. This does not introduce case-insensitive OPC path lookup or admit orphan parts. The empty Office processing-instruction exception described above is unchanged; other processing instructions and DTD/entity content remain errors.

Internal relationships for custom XML data, its datastore properties and `docProps/custom.xml` can also use an exact path rooted at the package, such as `/customXml/item1.xml`. Relative and rooted references to the same data part together are ambiguous and still rejected. [Microsoft's package-part documentation](https://learn.microsoft.com/en-us/dotnet/api/system.io.packaging.packagepart.createrelationship)

An unbound datastore may explicitly record an empty schema namespace alongside its other references. The DOCX keeps this metadata byte-for-byte, and the print model excludes the already qualified datastore. A missing URI attribute or a whitespace-only value remains invalid. [Microsoft's schema-reference documentation](https://learn.microsoft.com/en-us/dotnet/api/documentformat.openxml.customxmldataproperties.schemareference)

Synthetic A4/Letter sources under `unbound-custom-xml` extend the existing passive-package fixtures with two owned application-data graphs, including unfinished template-looking and code-like strings. Their independently exported Word pages reuse existing immutable goldens only after exact raster equality. Regression checks cover all four PDF profiles, source/cleanup preservation, malformed and active graphs, node budgets, cancellation and simultaneous tenants. No font catalogue, template value, visible layout or output profile is selected by stored data.

Rebuild the sources with `python tools/pdf-evaluation/own-engine/build_unbound_custom_xml_fixture.py --base nuaforma-docx-pdf/src/test/resources --output build/unbound-custom-xml-sources`, then use the existing independent Word export procedure. Run `./gradlew :nuaforma-docx-pdf:test --tests 'dev.nuaforma.docx.pdf.NativeUnboundCustomXmlTest'` and the normal build. The Playground shares qualification and diagnostics; admitted data remains byte-for-byte intact in an unchanged cleaned template. These are unreleased source capabilities, not a claim of full custom-XML binding support.

Microsoft describes [custom XML storage](https://learn.microsoft.com/en-us/visualstudio/vsto/custom-xml-parts-overview?view=visualstudio) separately from [document data bindings](https://learn.microsoft.com/en-us/dotnet/api/documentformat.openxml.wordprocessing.databinding?view=openxml-3.0.1). NuaForma admits bounded unbound storage while continuing to reject active mappings.
