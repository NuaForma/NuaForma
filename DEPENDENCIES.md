# Dependency baseline

Source #234 uses two additional unmodified test faces (Noto Serif Light/LightItalic) from the already reviewed Noto Serif 2.015 archive, under the retained SIL OFL 1.1. [The fixture guide](nuaforma-pdf/src/test/resources/fonts/README.md) records archive provenance and exact hashes. There is no new Java dependency, lockfile change or production font installation.

## Stable release and exception policy

The maintainer approved the [stable-component and upgrade-debt policy](ARCHITECTURE.md#stable-components-and-upgrade-debt) on 2026-10-22. Prefer the latest suitable stable component releases and current security patches, with official release-note/license review, exact pins and real compatibility/fidelity checks. This applies to tooling, transitives and bundled native/JVM inputs, not only direct Gradle libraries. Never use dynamic `latest` resolution in reproducible builds or infer that a newer release is safe without testing.

Intentional supported boundaries include Java 17 embedded libraries/extensions and the separately qualified Java 17 validators, alongside Java 25 server/Playground. Keep those boundaries while updating their appropriate patch lines; a baseline exception does not automatically approve an outdated patch. Existing Kotlin/Gradle and vendor validator-transitive constraints remain subject to the evidence below and must be reassessed before each release.

For an older-version exception, record the selected and newer versions, the tested/reproduced blocker or compatibility requirement, security impact, affected scope and a tracked owner/issue plus reassessment/removal condition. Do not silently carry an exception forward. Do not accumulate local forks, duplicate compatibility logic, unchecked overrides or weakened gates to make an upgrade appear complete. Any unavoidable workaround needs explicit approval, a bounded design, regression tests and a removal condition.

The pinned Java runtime inputs and approved patch exceptions are recorded in [runtime compatibility](docs/java-runtime-compatibility.md). Reassess them before each release; review exact sources, native AMD64/ARM64 availability, security impact and qualification in [issue #105](https://github.com/NuaForma/NuaForma/issues/105). Do not mix architecture patch levels or bypass source/native checks.

## Current source update — 2026-10-30 (#51)

The maintainer approved the compatible dependency/runtime update set documented in the [dated review](docs/runtime-dependency-review-2026-10-30.md). It records complete before-update availability, selected source versions, isolated namespace/ABI exceptions, exact official checksum/signature evidence and current residual native findings. The Java 17/25 baselines remain unchanged. Later implementation/qualification results in that review supersede historical freshness counts below; no older alpha risk acceptance or publication is implied.

## Own PDF engine M0 reuse — 2026-10-24

`nuaforma-pdf` reuses the existing locked/reviewed Apache PDFBox 3.0.8 dependency and its existing FontBox/IO/Commons Logging graph. Upstream identifies 3.0.8 as the stable 3.x release (2026-07-11); no new Java dependency coordinate/version or verification trust exception is introduced. The native DOCX/PDF provider delegates to this shared module, which is present in the server runtime through the PDF provider. Runtime licensing follows the existing [PDFBox notice review](THIRD_PARTY.md). Three test-only Liberation Sans 2.1.5 faces from Debian `fonts-liberation` `1:2.1.5-3` retain unmodified bytes and complete SIL-OFL-1.1 material; provenance/hashes are recorded beside the fixtures. Fixture font files remain test-only; the native container separately bundles its reviewed Liberation font package. Reassess current stable versions and all exact-candidate obligations before a future engine release.

## OpenType test asset — 2026-11-01

Issue #184 adds one unmodified Noto Serif Regular 2.015 static TrueType test asset from the official Noto release, under SIL Open Font License 1.1. Its complete license, source/tag/archive provenance and SHA-256 values are retained in the [font fixture guide](nuaforma-pdf/src/test/resources/fonts/README.md). It supplies actual standard ligatures and OpenType positioning for independent Word/rendering tests. The engine continues using existing PDFBox/FontBox and Java 17 APIs; no Java coordinate/version or production font package is added. Test fonts are excluded from published library JARs.

## Code-quality build/test tooling — 2026-10-16

[Issue #94](https://github.com/NuaForma/NuaForma/issues/94) uses the explicitly approved unmodified [SonarScanner for Gradle 7.5.0.8588](https://plugins.gradle.org/plugin/org.sonarqube/7.5.0.8588), LGPL-3.0, and [JaCoCo 0.8.15](https://www.jacoco.org/jacoco/index.html), EPL-2.0. The official scanner release fixes multi-project task dependencies and updates its shaded scanner library/BouncyCastle; its tagged version catalog selects scanner library 4.2.1.1698. JaCoCo's release history documents official Java 25 support since 0.8.14 and Kotlin filtering fixes; 0.8.15 uses ASM 9.10.1 (BSD-style), with Ant as reporting tooling. These are build/test tools, not product API/runtime dependencies or shipped components. The scanner runs with the Java 25 CI JVM; library/server compilation and test baselines are unchanged. Runtime inventory assertions reject accidental Sonar/JaCoCo leakage.

Primary [scanner documentation/release notes](https://docs.sonarsource.com/sonarqube-cloud/analyzing-source-code/scanners/sonarscanner-for-gradle), [tagged license](https://github.com/SonarSource/sonar-scanner-gradle/blob/7.5.0.8588/LICENSE.txt), [JaCoCo change history](https://www.jacoco.org/jacoco/trunk/doc/changes.html) and [JaCoCo licensing](https://www.jacoco.org/jacoco/trunk/doc/license.html) were reviewed. Versions and resolved JaCoCo graphs are pinned; plugin implementation/shaded dependencies remain upstream build artifacts, not manually relabeled as Apache-2.0. Keep original licenses/notices and applicable source provisions if redistributing those tools. A version/license review is not a vulnerability-free guarantee. Authenticated Sonar analysis remains a separately verified rollout step; no secret is stored in Gradle files.

An OSV Maven-coordinate query on 2026-10-16 returned no known matches for the Gradle scanner plugin, its shaded scanner library, JaCoCo agent/Ant and ASM 9.10.1. Coordinate-level checks do not inspect every shaded component or establish the absence of vulnerabilities; retain upstream review and deliberate tooling upgrades.

## Build-only SBOM tooling — 2026-10-15

Issue #48 uses the approved official [CycloneDX Gradle plugin 3.5.1](https://github.com/CycloneDX/cyclonedx-gradle-plugin/tree/cyclonedx-gradle-plugin-3.5.1), Apache-2.0, with its documented CycloneDX 1.7 support and Java 17/25-compatible Gradle build boundary. Release-tag documentation, upstream license and its resolved build classpath were reviewed. Its core/JSON Schema validation transitives are build tooling only, not application, library or container-runtime dependencies. Generation explicitly selects production runtime configurations and removes build-environment metadata. The plugin is not a scanner or a replacement for runtime license/source/security qualification. See [SBOM scope and verification](docs/sbom.md).

## Correlated server logging — 2026-10-15

Issue #76 adds approved Apache Log4j 2.26.1 core/SLF4J 2 binding as server-runtime-only dependencies, aligning its transitive API. Official [download/maintenance information](https://logging.apache.org/log4j/2.x/download.html), [security advisories/threat model](https://logging.apache.org/security.html), Maven Central POMs and artifact LICENSE/NOTICE material were reviewed. This stable release is Apache-2.0; do not substitute Log4j 1, prerelease Log4j 3 or Logback. SLF4J remains 2.0.20. Optional appenders/transports, Jackson parsers, disruptors and mail/JMS libraries are not added. Only a local console appender is configured, with raw third-party categories disabled. Review exact locked artifacts and notices/sources before distributing an image; this is not a publication authorization or vulnerability-free guarantee. Embedded libraries retain Java 17 and no backend dependency.

## Embedded/publication tooling — 2026-10-12

Issue #15 uses Gradle's built-in `maven-publish` and optional in-memory `signing` plugins; no new production library or remote publishing plugin is introduced. Independent examples pin the stable Apache Maven Compiler 3.16.0, Dependency 3.11.0, Resources 3.5.0, JAR 3.5.1, Install 3.2.0 and Surefire 3.6.0 plugins, checked against primary Maven Central metadata/POMs. These Apache-2.0 build plugins and their build/test transitives remain tooling, not embedded-library or server dependencies. Maven 4/compiler beta releases were not selected. Java 17 and standalone Maven/Gradle execution are verified separately from version availability; consumer runtime JAR hashes must match the reviewed product graph.

Release helpers use Python's standard library and GnuPG only for local/public-key verification and disposable signing QA. The actual maintainer key stays in the protected GitHub environment and password manager. Source/documentation JARs retain the project license and third-party guide without shading dependency classes; combined-container redistribution remains a separate license/source gate. See [the preparation guide](docs/maven-central-releases.md).

This review began with the build scaffold for issue #1 on 2026-10-11 and records subsequent scoped integration reviews and upgrades. Implementation status and qualification limits belong in the module guides, not release-number assumptions. Direct and reviewed transitive versions are pinned in `gradle/libs.versions.toml`; the wrapper pins Gradle and its distribution checksum. Per-module lockfiles record resolved dependencies. Historical review snapshots below are identified separately from the current issue #38 upgrade baseline.

| Component | Version | Scope | License and primary reference |
| --- | --- | --- | --- |
| Gradle | 9.7.0 | Build tool and wrapper | [Apache-2.0](https://github.com/gradle/gradle/blob/v9.7.0/LICENSE) |
| Kotlin | 2.4.21 | Compiler and JVM standard library | [Apache-2.0 and bundled third-party notices](https://github.com/JetBrains/kotlin/blob/v2.4.21/license/LICENSE.txt) |
| JUnit Jupiter | 6.1.3 | Tests only | [EPL-2.0](https://github.com/junit-team/junit-framework/blob/r6.1.3/LICENSE.md) |
| MockK | 1.14.11 | Tests only | [Apache-2.0](https://github.com/mockk/mockk/blob/v1.14.11/LICENSE) |
| ArchUnit | 1.5.1 | Tests only | [Apache-2.0 with bundled dependency notices](https://github.com/TNG/ArchUnit/blob/v1.5.1/LICENSE) |
| NuaForma Image Comparison core and Kotlin DSL | 5.0.0 | PDF-engine golden-image tests only | [Apache-2.0](https://github.com/NuaForma/image-comparison/blob/v5.0.0/LICENSE), [original authorship and notices](https://github.com/NuaForma/image-comparison/blob/v5.0.0/NOTICE) |
| docx4j core + JAXB ReferenceImpl | 17.3.2 | DOCX implementation/runtime | [Apache-2.0 and bundled notices](https://github.com/plutext/docx4j/blob/VERSION_17_3_2/legals/NOTICE); reference JAXB/Activation use permissive EDL/BSD terms |
| Apache PDFBox | 3.0.8 | Optional PDF module implementation and isolated output-validation JVM only | [Apache-2.0 and bundled third-party terms](https://github.com/apache/pdfbox/blob/3.0.8/LICENSE.txt), [upstream notice](https://github.com/apache/pdfbox/blob/3.0.8/NOTICE.txt) |

## Compatibility and maintenance

Java 17 remains the embedded-library compilation/test baseline; current server/Playground compilation and tests use Java 25. See [runtime compatibility](docs/java-runtime-compatibility.md). Kotlin's [compatibility matrix](https://kotlinlang.org/docs/gradle-configure-project.html) explicitly supports Gradle through 9.7.0 for Kotlin 2.4.21, so the scaffold deliberately does not adopt the newer Gradle 9.8 line. [JUnit 6 requires Java 17](https://junit.org/); the current stable release was checked against the [JUnit releases](https://github.com/junit-team/junit-framework/releases).

The [Kotlin release history](https://kotlinlang.org/docs/releases.html), [MockK releases](https://github.com/mockk/mockk/releases), [ArchUnit releases](https://github.com/TNG/ArchUnit/releases) and repository activity were reviewed. None of these upstream repositories is archived. A recent release alone does not establish security or compatibility: rerun the actual scaffold tests and review upstream changes when updating versions.

## Distribution boundaries

The PDF-engine golden-image tests declare only `dev.nuaforma:image-comparison-kotlin:5.0.0`; the Java core arrives transitively. The Java-17 baseline and Apache-2.0 license/notices were reviewed against the maintained fork and its published Maven Central POMs/JARs. Existing Kotlin 2.4.21 and annotations 26.1.0 remain aligned; no new production dependency or test framework is introduced. Four new artifact/POM checksums are independently matched to fresh Central bytes in the existing review receipts. The tests use fixed bounded RGB images, exact pixel comparison, no exclusions and no rectangle fills; the fork's fill/resource-limit follow-ups are not advertised as resolved. The shared renderer's runtime classpath, published POMs and containers must not include either image-comparison artifact.

The PDF/A integration uses unmodified veraPDF 1.30.3 library JARs in a separate child-JVM distribution under the approved MPL-2.0 choice. The maintained [release/security notes](https://github.com/veraPDF/veraPDF-library/blob/v1.30.3/RELEASENOTES.md) and official signed CLI were reviewed. The legacy `stax-utils:20070216` is explicitly excluded: the native adapter invokes the fixed vendor validator API, never XML report formatting. An independent exclusion experiment confirmed equivalent rule/check outcomes through the official JSON reporting path with the StAX classes physically absent. The original vendor CLI is retained for research, not shipped or modified in production.

`veraPdfRuntime` is isolated from the engine/server runtime and Maven publication; only the PDF module's compile-only adapter uses its API types. The namespace belongs exclusively to `adapters.verapdf`, including failing ArchUnit fixtures. JAXB API is constrained to 2.3.1 to match the verified CLI instead of the historical beta selected by a transitive POM. Rhino/Saxon/JAXB and other transitives remain vendor-selected compatibility inputs for the bounded validator, not application expression engines; inspect their exact locked artifacts, hidden bundled dependencies, sources and security posture when upgrading. DOCX consumers remain independent of veraPDF.

Retain MPL and original GPL notices, the profiles' CC-BY-4.0 license/consortium attribution, exact packaged profile XML and component-specific embedded notices. `tools/container/prepare_verapdf_materials.py` archives matching source JARs/POMs and checksums before a local candidate build. This inventory is not a completed source/build-resource, recipient-access or security audit; repeat the candidate-specific release gate before any distribution. No image publication is authorized.

The repository architecture tests explicitly use Kotlin reflection at test compile/runtime scope to read Kotlin visibility without initializing production classes. This is the same pinned Kotlin component already present transitively through MockK at test runtime, not a new version or production dependency.

The original scaffold contained NuaForma project dependencies, Kotlin's standard library and its transitive JetBrains annotations; document, PDF and server dependencies were subsequently added in their owning modules as reviewed below. The Kotlin BOM aligns runtime Kotlin components, but does not override the compiler's private tool dependencies. Test libraries, their mocking agents and ArchUnit's bundled analysis libraries must not appear in published library runtime dependencies. `verifyBuildStructure` checks this boundary during the build; generated Maven POMs make dependency scopes reviewable.

JUnit's EPL-2.0 license applies to the test tooling, not to NuaForma's production code. It is not bundled into production JARs. Any later redistribution of test tools must carry their own required licenses and notices. Likewise, Gradle, Kotlin and other dependencies retain their own licensing obligations; Apache-2.0 on NuaForma does not replace them. Library JAR tasks include NuaForma's LICENSE without shading third-party classes.

Review transitive dependencies and upstream security advisories when adding or upgrading dependencies. Lockfiles fix selected versions but are not a vulnerability scan or a security guarantee. The template language is NuaForma-owned; external HTTP and PDF components are confined to their reviewed server/conversion boundaries.

## DOCX integration review

The version inventory below records the initial issue #5 integration. For current upgraded versions and retained compatibility exceptions, see [the issue #38 review](#compatible-dependency-upgrades--issue-38) and the checked-in lockfiles.

The DOCX watermark adapter's VML type-136 geometry is adapted from docx4j's Apache-2.0 [tagged Watermark sample](https://github.com/plutext/docx4j/blob/VERSION_17_1_0/docx4j-samples-docx4j/src/main/java/org/docx4j/samples/Watermark.java). Section inheritance, content-preserving anchors, bounds and request isolation are NuaForma's implementation. This adds no dependency or copied renderer; docx4j's existing license and notice obligations still apply.

For issue #5, docx4j core 17.1.0 is an implementation dependency and `docx4j-JAXB-ReferenceImpl` 17.1.0 supplies JAXB at runtime. The [upstream release history](https://www.docx4java.org/trac/docx4j) reports its September 2026 release; the repository is not archived and has current development activity. The [tagged parent POM](https://github.com/plutext/docx4j/blob/VERSION_17_1_0/pom.xml) targets Java 11; NuaForma compiles and executes the integration on Java 17. No JAXB implementation classes enter facade signatures. No global logger implementation is added.

The resolved production graph includes JAXB runtime/core/txw2 4.0.9, Jakarta JAXB API 4.0.5, Activation API 2.1.4, Angus Activation 2.0.3, istack 4.1.2, Commons Lang 3.20.0, Compress 1.28.0, IO 2.22.0, Codec 1.19.0, Collections 4.5.0, FontBox/PDFBox IO 3.0.8, XML Graphics 2.11, SLF4J 2.0.18 and docx4j's generated/copy/SVG/Xalan support artifacts. Upstream POM exclusions avoid optional native compressors, JUEL expression implementations and extra logging implementations. These are docx4j runtime dependencies, not adoption of a PDF conversion backend or an expression language.

Several upstream transitives are legacy components, notably ANTLR 2.7.7, StringTemplate 3.2.1, QDox 1.12.1 and MBassador 1.3.2. They are retained by the current docx4j distribution rather than selected as new NuaForma APIs. Do not expose their evaluators or assume that every transitive has docx4j's release cadence. Reassess upstream removals/upgrades and security advisories on each integration upgrade instead of overriding versions or pruning classes without compatibility tests.

Pinned Maven POMs, inherited license metadata and artifact license material were reviewed. The [third-party notice guide](THIRD_PARTY.md) records permissive Apache/MIT/BSD/EDL families and docx4j's additional bundled terms; redistribution must preserve original artifact notices. An OSV batch query on 2026-10-11 for all 36 resolved DOCX Maven runtime coordinates returned no known matches. This is an advisory-database snapshot, not proof of absence of vulnerabilities or approval for exposing untrusted templates without further hosted isolation.

## PDF research tooling

The optional `tools/pdf-evaluation` build contains retired backend experiments and remains outside the native provider/runtime and production dependency graph. Its dependency records apply to those tools only; current runtime components are documented in the [native runtime guide](deployment/pdf-runtime/README.md).

Issue #10 used a separate, unpublished Java 17 build under `tools/pdf-evaluation`. Its docx4j/FOP and Office experiments are retired research, outside the product graph. The current native engine and runtime contain no LibreOffice, Euro-Office, ONLYOFFICE or Bubblewrap dependency. Current shipped Java, OS, validator, font and application components require their own exact-candidate [distribution review](docs/runtime-distribution.md). Published historical images retain their original notices and source obligations.

## PDF output-validation review

PDFBox 3.0.8 is the approved structural output-checking library, not a DOCX renderer or PDF/A validator. Its [release downloads](https://pdfbox.apache.org/download.html), [Java compatibility and file-backed reading documentation](https://pdfbox.apache.org/3.0/migration.html), tagged license/notice and [security policy](https://pdfbox.apache.org/security.html) were reviewed on 2026-10-12. The production graph adds `pdfbox` and Apache-2.0 Commons Logging 1.4.0; FontBox and PDFBox IO 3.0.8 were already locked through docx4j. No optional cryptography or image-codec dependencies are selected. The isolated validator distribution contains the PDF module, contracts, Kotlin runtime, PDFBox/FontBox/IO, Commons Logging and compiler annotations; it does not include core, server, DOCX dependencies or test libraries.

PDFBox explicitly excludes denial-of-service through excessive CPU, recursion or memory from its security guarantees. Consequently renderer-produced PDF parsing belongs in a bounded child JVM with a fixed classpath, cleared inherited environment and private working directory under the ordinary container boundary. Strict parsing and application checks reject forms, attachments, executable actions and missing font embedding for the initial static profile. This does not establish PDF/A, accessibility, signature validity, glyph coverage or visual fidelity. Preserve upstream artifact license and notice materials when redistributing the validator.

An OSV batch query on 2026-10-12 for PDFBox, FontBox, PDFBox IO 3.0.8 and Commons Logging 1.4.0 returned no known matches. This is a dated advisory snapshot, not proof of absence of vulnerabilities. The current Dockerfile pins Debian inputs and both Java runtimes; public redistribution still requires the release-specific source/license audit. Removed Office/Bubblewrap components are not included in the new source image inventory.

## REST integration review

The inventory below records the initial issue #12 integration; issue #38 subsequently aligned shared dependencies, including SLF4J. Current resolved versions are in the server lockfile.

Issue #12 uses the approved Ktor 3.6.0 framework with its CIO server engine, request-body limits and status-page error mapping. The [tagged license](https://github.com/ktorio/ktor/blob/3.6.0/LICENSE), [release history](https://github.com/ktorio/ktor/releases), pinned Maven POMs and current source were reviewed on 2026-10-12. Ktor remains actively developed and Apache-2.0 licensed. CIO avoids introducing Netty/native transport into the service. Ktor and its coroutine/IO APIs remain server-only implementation dependencies behind the HTTP adapter, not library contracts.

The new resolved server production graph contains Ktor 3.6.0, Kotlinx Coroutines 1.11.0, Kotlinx Serialization 1.11.0, Kotlinx IO 0.9.1, Typesafe Config 1.4.9 and SLF4J API 2.0.19. Kotlinx and Config are Apache-2.0; SLF4J remains MIT. The Kotlin BOM retains the project's Kotlin 2.4.21 alignment. JSON uses a tree adapter with bounded UTF-8, nesting, token and number handling; parser exceptions and raw input are never returned or logged. Duplicate keys are rejected before tree construction. No serialization compiler plugin or domain DTO is introduced into contracts.

The Ktor test host and its client, coroutine test/debug, JUnit, Apache HTTP client, Byte Buddy and logging components are test-only; they must not enter the service runtime. Per-module lockfiles and the build's test-tool isolation check record/enforce scopes. Java 17 compile/runtime tests are required, not inferred from POMs. An OSV batch query on 2026-10-12 for all 72 resolved server runtime coordinates returned no known matches; this is a dated advisory snapshot, not a security guarantee. Redistribution must retain actual upstream license/copyright/notice material; final service/container packaging remains subject to its own inventory and distribution audit.

## OpenAPI test-tool review

The inventory below records the initial issue #13 integration. Later test-only upgrades are recorded under issue #38; do not treat the original Swagger Core/SnakeYAML versions as current pins.

For issue #13 the user approved Swagger Parser strictly as test tooling. The pinned `swagger-parser-v3` 2.1.48 [release](https://github.com/swagger-api/swagger-parser/releases/tag/v2.1.48), [Apache-2.0 license](https://github.com/swagger-api/swagger-parser/blob/v2.1.48/LICENSE), Maven POMs, activity and local parsing options were reviewed on 2026-10-12. The v3 artifact avoids the aggregate parser's legacy Swagger 2 modules. The parent targets Java 8; the actual integration is compiled/executed on Java 17. No annotations, vendor models, parser or remote-reference resolver enter production source or runtime.

New test transitives are Swagger Core/models/annotations 2.2.53, parser core/safe URL resolver 2.1.48, Jackson annotations 2.22 and core/databind/YAML/JSR310 2.22.3, SnakeYAML 2.6 and Jakarta Validation API 2.0.2 (Apache-2.0 families). Existing Commons IO/Lang, SLF4J and JAXB dependencies retain their previously reviewed terms. Original artifacts' licenses/notices must be preserved if test tools are ever redistributed; they are not part of the service/application distribution. Upstream Maven test dependencies such as JMockit, TestNG and WireMock are not adopted.

The initial transitive Jackson 2.22.1 selection matched two core and five databind advisories. The reviewed fixes include [core 2.22.3](https://github.com/FasterXML/jackson-core/releases/tag/jackson-core-2.22.3) and [databind 2.22.3](https://github.com/FasterXML/jackson-databind/releases/tag/jackson-databind-2.22.3), so a test-only Jackson BOM deliberately selects patched/aligned 2.22.3 components. An OSV batch query on 2026-10-12 for the fourteen final new test coordinates returned no known matches. This is a dated snapshot, not a guarantee. Keep this review/lock update explicit on upgrades; do not silently rely on Swagger's older transitive baseline. Production runtime coordinates are unchanged.

Production JSON/YAML specification output is derived from one NuaForma-owned JSON-compatible model. The YAML writer emits only quoted JSON scalars, mappings and sequences, not a general YAML parser. Tests use independent Jackson/SnakeYAML tree parsing and Swagger OpenAPI parsing. References are checked as local before parsing, with external reference validation/resolution disabled. Behavioral assertions test the used schema keyword subset against real API responses/requests and malformed/drift fixtures. No arbitrary uploaded specification is parsed, and no production HTTP/rendering dependency is added for documentation.

## Compatible dependency upgrades — issue #38

The user approved compatible upgrades on 2026-10-12 while retaining Java 17 and explicit compatibility exceptions. The coherent docx4j core/generated/copy/JAXB family is upgraded to 17.3.2. The [upstream release announcement](https://www.docx4java.org/forums/announces/docx4j-17-3-2-released-t3182.html), tagged LICENSE/NOTICE, Maven POMs and Java 11-compatible class files were reviewed. Its new font/FO capabilities are not adopted as new NuaForma features, and the LibreOffice backend remains unchanged. Historical FOP evaluation dependencies are retained to preserve that experiment; they are not production dependencies.

| Reviewed family | Selected version | Scope and license |
| --- | --- | --- |
| Commons Codec / Collections / Lang | 1.23.0 / 4.6.0 / 3.21.0 | DOCX runtime; Apache-2.0 |
| istack / JAXB plugins | 4.2.0 / 4.0.16 | DOCX runtime; EDL-1.0 / BSD-style |
| Checker qualifiers / Error Prone annotations | 4.3.1 / 2.50.0 | DOCX runtime; MIT / Apache-2.0; annotation artifacts, not compiler processors |
| SLF4J API / Commons Logging bridge | 2.0.20 | Existing runtime/test graphs; MIT / Apache-2.0; no logging implementation added |
| JetBrains annotations | 26.1.0 | Existing library/runtime annotation dependency; Apache-2.0 |
| Byte Buddy and agent / Objenesis | 1.18.14 / 3.6 | MockK tests only; Apache-2.0 |
| JSpecify / Coroutines | 1.0.1 / 1.11.0 | Test alignment; Apache-2.0; server Coroutines already 1.11.0 |
| JNA and platform | 5.19.1 | Existing tests only; Apache-2.0 option of its dual license |
| Apache HTTP client / core and H2 | 5.6.5 / 5.4.4 | Ktor tests only; Apache-2.0 |
| Swagger Core, models and annotations / SnakeYAML | 2.2.55 / 2.7 | OpenAPI tests only; Apache-2.0 |

Primary reviews included the published Maven POMs and their license/Java-baseline parent inheritance, [Commons releases](https://commons.apache.org/proper/commons-codec/changes.html), [Byte Buddy release notes](https://github.com/raphw/byte-buddy/blob/byte-buddy-1.18.14/release-notes.md), [JNA's explicit license choice](https://github.com/java-native-access/jna/blob/5.19.1/LICENSE), [Swagger Core](https://github.com/swagger-api/swagger-core/tree/v2.2.55) and the final locked artifact graph. All Java 17-effective class entries in the staged production JARs were inspected for class-file versions at most 61; higher-JDK multi-release branches are not Java 17 inputs. Actual integration tests, not class headers alone, establish the exercised compatibility.

Updated production transitives are declared directly as implementation dependencies in their owning module, rather than relying only on Gradle constraints: [Gradle's metadata mapping](https://docs.gradle.org/current/userguide/publishing_gradle_module_metadata.html) explains that Maven dependency-management constraints are not transitive. Standard generated POMs therefore carry explicit runtime versions for the already present artifacts, with no new library family, vendor API leakage or forced consumer-wide resolution. `verifyBuildStructure` protects these declarations and the runtime/test separation. Test-only alignment uses ordinary dependency constraints, not global resolution overrides.

Retain Gradle 9.7.0 at Kotlin's fully supported ceiling; compiler-private JetBrains annotations 13.0, Kotlin reflection 1.6.10 and Coroutines 1.8.0 remain unchanged on their isolated build configurations. QDox 1.12.1 and StringTemplate 3.2.1 remain docx4j's older API generations, not interchangeable with QDox 2.x or StringTemplate 4.x. Swagger's test-only Jakarta Activation 1.2.2, JAXB API 2.3.3 and Validation 2.0.2 retain the required older namespaces; the document runtime already uses the current Jakarta generation. No prerelease, JVM baseline increase, renderer/image pin change or additional production component is introduced.

The final primary-metadata check covers 161 distinct locked Maven coordinates: 153 match the checked newest stable release and the eight older coordinates are exactly the documented API-generation/compiler-private exceptions above. Common versions shared by multiple configurations are counted once; alignment removes older duplicate coordinates. An OSV batch query on 2026-10-12 for all 161 final coordinates returned no known matches. This is a dated advisory snapshot, not a guarantee. The complete Java 17 build, architecture/provider/REST/OpenAPI tests, Maven POM generation and OpenAPI export pass with 276 tests and no failures, errors or skipped tests. Generated DOCX POMs explicitly include the reviewed runtime versions; contracts/core POMs gain no DOCX, HTTP or logging dependency.

The historical qualification below used the then-existing synthetic DOCX fixtures and LibreOffice/Bubblewrap runtime. Those components have since been removed from the source image; this record does not qualify the current native engine or default-policy boundary. The fourteen-document matrix has 44 pages pixel-identical to the preceding production reference, with all selected fonts embedded and four rotated Code 39 NF001 barcodes independently decoded at both 100 and 300 DPI. Fresh full-engine and real-HTTP checks add 12 and 9 pages, all pixel-identical to their preceding references, with isolated NF001/NF002 data and correct rotated scans. All 32 unique matrix pages and the additional tenant-specific pages were visually inspected. No golden output or template geometry was changed to pass; the existing modern-inline-text-box limitation in #32 remains scoped and unchanged.

DOCX package inspection found the new serializer omits an empty `mc:Ignorable` attribute in settings; authored settings, body/style content and layout are unchanged. Generated font/header/watermark UUIDs remain request-specific by design. These serialization/identity differences are not claimed to be byte-identical ZIP output. Original references, private fonts, inventories and QA renders remain ignored and are not redistributed. The renderer source/license release gate and OS-package/image audit under #14 remain separate.

## Pre-upgrade version freshness audit — 2026-10-12

This section is the preserved pre-upgrade snapshot from issue #13; the selected baseline and retained exceptions after issue #38 are described above. Its table must not be read as the current lockfile inventory.

A read-only check compared all 165 distinct group/artifact/version coordinates in the six product-module lockfiles (including test and compiler-tool configurations) against primary Maven Central metadata. 126 already match the checked stable version; the 39 remaining coordinates are listed below. Counts include distinct versions of the same artifact on isolated configurations, not 165 independent libraries. The root settings lock contains only an empty catalog marker. Release candidates, snapshots, alpha/beta/milestone/EAP builds and Byte Buddy's alternative old-JDK classifier releases were excluded. Old metadata can be incomplete: ANTLR's metadata omits the selected 2.7.7, whose actual published POM was checked; it must not be downgraded to the last listed 2.7.6. This is a dated release inventory, not compatibility qualification or a complete security scan.

The explicit catalog pins Kotlin 2.4.21, JUnit 6.1.3, MockK 1.14.11, ArchUnit 1.5.1, PDFBox 3.0.8, Ktor 3.6.0, Kotlinx Serialization 1.11.0, Swagger Parser 2.1.48 and the Jackson test BOM 2.22.3 at the checked newest stable releases. Serialization 1.12.0-RC is not a stable upgrade. docx4j is the direct exception: 17.3.2 is published and advertised on the [upstream downloads page](https://www.docx4java.org/downloads.html), while our qualified integration remains 17.1.0. Upgrade it as a coherent family with license/security review, Java 17 integration, package-preservation tests and actual DOCX/PDF visual/barcode qualification; availability of the new release does not establish unchanged output.

| Maven coordinate and primary metadata | Locked before issue #38 | Checked newest stable |
| --- | --- | --- |
| [`com.google.errorprone:error_prone_annotations`](https://repo.maven.apache.org/maven2/com/google/errorprone/error_prone_annotations/maven-metadata.xml) | 2.3.3 | 2.50.0 |
| [`com.sun.istack:istack-commons-runtime`](https://repo.maven.apache.org/maven2/com/sun/istack/istack-commons-runtime/maven-metadata.xml) | 4.1.2 | 4.2.0 |
| [`com.thoughtworks.qdox:qdox`](https://repo.maven.apache.org/maven2/com/thoughtworks/qdox/qdox/maven-metadata.xml) | 1.12.1 | 2.2.0 |
| [`commons-codec:commons-codec`](https://repo.maven.apache.org/maven2/commons-codec/commons-codec/maven-metadata.xml) | 1.19.0 | 1.23.0 |
| [`io.swagger.core.v3:swagger-annotations`](https://repo.maven.apache.org/maven2/io/swagger/core/v3/swagger-annotations/maven-metadata.xml) | 2.2.53 | 2.2.55 |
| [`io.swagger.core.v3:swagger-core`](https://repo.maven.apache.org/maven2/io/swagger/core/v3/swagger-core/maven-metadata.xml) | 2.2.53 | 2.2.55 |
| [`io.swagger.core.v3:swagger-models`](https://repo.maven.apache.org/maven2/io/swagger/core/v3/swagger-models/maven-metadata.xml) | 2.2.53 | 2.2.55 |
| [`jakarta.activation:jakarta.activation-api`](https://repo.maven.apache.org/maven2/jakarta/activation/jakarta.activation-api/maven-metadata.xml) | 1.2.2 | 2.1.4 |
| [`jakarta.validation:jakarta.validation-api`](https://repo.maven.apache.org/maven2/jakarta/validation/jakarta.validation-api/maven-metadata.xml) | 2.0.2 | 3.1.1 |
| [`jakarta.xml.bind:jakarta.xml.bind-api`](https://repo.maven.apache.org/maven2/jakarta/xml/bind/jakarta.xml.bind-api/maven-metadata.xml) | 2.3.3 | 4.0.5 |
| [`net.bytebuddy:byte-buddy-agent`](https://repo.maven.apache.org/maven2/net/bytebuddy/byte-buddy-agent/maven-metadata.xml) | 1.18.2 | 1.18.14 |
| [`net.bytebuddy:byte-buddy`](https://repo.maven.apache.org/maven2/net/bytebuddy/byte-buddy/maven-metadata.xml) | 1.18.2 | 1.18.14 |
| [`net.java.dev.jna:jna-platform`](https://repo.maven.apache.org/maven2/net/java/dev/jna/jna-platform/maven-metadata.xml) | 5.9.0 | 5.19.1 |
| [`net.java.dev.jna:jna`](https://repo.maven.apache.org/maven2/net/java/dev/jna/jna/maven-metadata.xml) | 5.9.0 | 5.19.1 |
| [`org.antlr:stringtemplate`](https://repo.maven.apache.org/maven2/org/antlr/stringtemplate/maven-metadata.xml) | 3.2.1 | 4.0.2 |
| [`org.apache.commons:commons-collections4`](https://repo.maven.apache.org/maven2/org/apache/commons/commons-collections4/maven-metadata.xml) | 4.5.0 | 4.6.0 |
| [`org.apache.commons:commons-lang3`](https://repo.maven.apache.org/maven2/org/apache/commons/commons-lang3/maven-metadata.xml) | 3.20.0 | 3.21.0 |
| [`org.apache.httpcomponents.client5:httpclient5`](https://repo.maven.apache.org/maven2/org/apache/httpcomponents/client5/httpclient5/maven-metadata.xml) | 5.6.4 | 5.6.5 |
| [`org.apache.httpcomponents.core5:httpcore5-h2`](https://repo.maven.apache.org/maven2/org/apache/httpcomponents/core5/httpcore5-h2/maven-metadata.xml) | 5.4.3 | 5.4.4 |
| [`org.apache.httpcomponents.core5:httpcore5`](https://repo.maven.apache.org/maven2/org/apache/httpcomponents/core5/httpcore5/maven-metadata.xml) | 5.4.3 | 5.4.4 |
| [`org.checkerframework:checker-qual`](https://repo.maven.apache.org/maven2/org/checkerframework/checker-qual/maven-metadata.xml) | 3.54.0 | 4.3.1 |
| [`org.docx4j:docx4j-copy`](https://repo.maven.apache.org/maven2/org/docx4j/docx4j-copy/maven-metadata.xml) | 17.1.0 | 17.3.2 |
| [`org.docx4j:docx4j-core`](https://repo.maven.apache.org/maven2/org/docx4j/docx4j-core/maven-metadata.xml) | 17.1.0 | 17.3.2 |
| [`org.docx4j:docx4j-generated-objects`](https://repo.maven.apache.org/maven2/org/docx4j/docx4j-generated-objects/maven-metadata.xml) | 17.1.0 | 17.3.2 |
| [`org.docx4j:docx4j-JAXB-ReferenceImpl`](https://repo.maven.apache.org/maven2/org/docx4j/docx4j-JAXB-ReferenceImpl/maven-metadata.xml) | 17.1.0 | 17.3.2 |
| [`org.jetbrains:annotations`](https://repo.maven.apache.org/maven2/org/jetbrains/annotations/maven-metadata.xml) | 13.0 | 26.1.0 |
| [`org.jetbrains:annotations`](https://repo.maven.apache.org/maven2/org/jetbrains/annotations/maven-metadata.xml) | 23.0.0 | 26.1.0 |
| [`org.jetbrains.kotlin:kotlin-reflect`](https://repo.maven.apache.org/maven2/org/jetbrains/kotlin/kotlin-reflect/maven-metadata.xml) | 1.6.10 | 2.4.21 |
| [`org.jetbrains.kotlinx:kotlinx-coroutines-bom`](https://repo.maven.apache.org/maven2/org/jetbrains/kotlinx/kotlinx-coroutines-bom/maven-metadata.xml) | 1.10.2 | 1.11.0 |
| [`org.jetbrains.kotlinx:kotlinx-coroutines-core-jvm`](https://repo.maven.apache.org/maven2/org/jetbrains/kotlinx/kotlinx-coroutines-core-jvm/maven-metadata.xml) | 1.10.2 | 1.11.0 |
| [`org.jetbrains.kotlinx:kotlinx-coroutines-core-jvm`](https://repo.maven.apache.org/maven2/org/jetbrains/kotlinx/kotlinx-coroutines-core-jvm/maven-metadata.xml) | 1.8.0 | 1.11.0 |
| [`org.jetbrains.kotlinx:kotlinx-coroutines-core`](https://repo.maven.apache.org/maven2/org/jetbrains/kotlinx/kotlinx-coroutines-core/maven-metadata.xml) | 1.10.2 | 1.11.0 |
| [`org.jspecify:jspecify`](https://repo.maven.apache.org/maven2/org/jspecify/jspecify/maven-metadata.xml) | 1.0.0 | 1.0.1 |
| [`org.jvnet.jaxb:jaxb-plugins-runtime`](https://repo.maven.apache.org/maven2/org/jvnet/jaxb/jaxb-plugins-runtime/maven-metadata.xml) | 4.0.13 | 4.0.16 |
| [`org.objenesis:objenesis`](https://repo.maven.apache.org/maven2/org/objenesis/objenesis/maven-metadata.xml) | 3.4 | 3.6 |
| [`org.slf4j:jcl-over-slf4j`](https://repo.maven.apache.org/maven2/org/slf4j/jcl-over-slf4j/maven-metadata.xml) | 2.0.18 | 2.0.20 |
| [`org.slf4j:slf4j-api`](https://repo.maven.apache.org/maven2/org/slf4j/slf4j-api/maven-metadata.xml) | 2.0.18 | 2.0.20 |
| [`org.slf4j:slf4j-api`](https://repo.maven.apache.org/maven2/org/slf4j/slf4j-api/maven-metadata.xml) | 2.0.19 | 2.0.20 |
| [`org.yaml:snakeyaml`](https://repo.maven.apache.org/maven2/org/yaml/snakeyaml/maven-metadata.xml) | 2.6 | 2.7 |

Scope matters before upgrading: docx4j, Commons Codec/Collections/Lang, istack, JAXB plugins, legacy QDox/StringTemplate, Checker annotations and logging enter the document runtime. Byte Buddy/Objenesis are MockK test transitives; JNA and Apache HTTP components come through the Ktor test stack. Swagger Core/SnakeYAML/Validation are test-only. Kotlin reflection 1.6.10 and Coroutines 1.8.0 belong to the compiler's private build-tools configuration, not the engine runtime; Coroutines 1.10.2 occurs in other modules' test runtimes, while the server uses 1.11.0. JetBrains/JSpecify annotations also differ by configuration. Do not override these globally.

Jakarta Activation 1.2.2, Validation 2.0.2 and JAXB API 2.3.3 are older namespace/API generations in the parser test graph, not drop-in replacements for their newer majors; the document runtime already uses Activation 2.1.4 and JAXB API 4.0.5. Likewise QDox 2.x and StringTemplate 4.x require an upstream integration change, not just a forced version. The table deliberately distinguishes an available newer release from a safe compatible update. No existing dependency was upgraded as a side effect of this audit.

[Gradle's current release API](https://services.gradle.org/versions/current) reports 9.8.1, but the [Kotlin 2.4.21 compatibility matrix](https://kotlinlang.org/docs/gradle-configure-project.html) ends at 9.7.0, our deliberately retained fully supported wrapper. The recorded GitHub latest-release API review confirmed checkout 7.0.1 and setup-java 6.0.1; removed Office/Bubblewrap inputs no longer apply to this source image. [Adoptium's Java 17 Linux JRE API](https://api.adoptium.net/v3/assets/latest/17/hotspot?architecture=x64&image_type=jre&os=linux) confirms 17.0.20.1+1, matching the qualified runtime. Java 17 remains the baseline rather than being replaced with a newer Java major.

The separate unpublished FOP evaluation lockfile was also inspected: its docx4j/export/font family is still 17.1.0 versus 17.3.2; FOP 2.11 and Batik 1.19 match checked stable releases. This is research tooling, not the selected production renderer. Historical proof-of-concept files and workstation-provided Python/rendering utilities are not product dependencies. OS/base-image packages follow the immutable authenticated Debian snapshot and distribution/security branch, not necessarily the latest upstream version of each system library. Their inventories, image-digest freshness and branch security updates need a release-specific image audit under #14; this Maven audit does not claim every bundled OS package or image digest is globally latest. Keep the required source/license distribution audit as a separate release gate.

## Java 25 standalone server migration (2026-10-15)

Issue #71 retains the Java 17 library/API/dependency boundary and adds the unmodified Eclipse Temurin 25.0.4.1+1 server runtime; no Maven dependency is upgraded. The existing Gradle 9.7.0 wrapper supports Java 25 toolchains/daemon execution, and Kotlin 2.4.21 supports JVM target 25. Java and Kotlin release flags restrict library JDK APIs to 17 even when Gradle runs on 25. The independently bounded PDFBox/veraPDF JVMs remain on the existing Temurin 17.0.20.1+1 runtime and unchanged SerialGC/security/resource settings.

Primary release metadata, image indexes, Java `release` identities, source checksums and upstream legal directories are reviewed separately for native AMD64/ARM64. Both runtimes retain GPLv2/Classpath and module-specific materials; NuaForma's own code remains Apache-2.0. See [exact pinned inputs and compatibility](docs/java-runtime-compatibility.md), [the official Temurin release](https://github.com/adoptium/temurin25-binaries/releases/tag/jdk-25.0.4.1%2B1), [Gradle compatibility](https://docs.gradle.org/current/userguide/compatibility.html) and [Kotlin compiler options](https://kotlinlang.org/docs/compiler-reference.html). This records reviewed input selection, not an assertion that an unpublished image is qualified or has no vulnerabilities. Release-specific vulnerability disposition and anonymous matching-source provision remain mandatory before binary distribution; old alpha approval records cannot authorize this changed JVM input.

## GitHub Actions

[actions/download-artifact v8.0.2](https://github.com/actions/download-artifact/releases/tag/v8.0.2) is MIT-licensed and pinned to `9000827ccba6bdab643e8b6fd33ac0654aef8333`. The build workflow uses it only for the verified JaCoCo XML handoff within the same Actions run. Its bundled GitHub artifact client checks the archive digest. The action and its dependencies are CI tooling and do not enter any shipped library, distribution or image.

The manually dispatched container-release preparation also uses [actions/upload-artifact v7.0.2](https://github.com/actions/upload-artifact/releases/tag/v7.0.2), MIT-licensed and pinned to `cf430e030ddbb5b0abf93d22962f4752f3646cd9`. Its release, license and Node 24 action declaration were checked on 2026-10-12. It uploads only inventory/qualification metadata, not images, executable dependency binaries or private font fixtures; it is CI tooling, not a Java or container runtime dependency. The workflow has read-only repository permissions and does not publish packages.

The build workflow uses [actions/checkout v7.0.1](https://github.com/actions/checkout/tree/v7.0.1) and [actions/setup-java v6.0.1](https://github.com/actions/setup-java/tree/v6.0.1), both MIT-licensed, pinned to their full release commit hashes. Their upstream releases, runtime declarations and licenses were checked on 2026-10-11. They are CI tooling, not dependencies of published NuaForma libraries.

The current [gradle/actions v6.4.0 license](https://github.com/gradle/actions/blob/v6.4.0/LICENSE) identifies a vendor-included proprietary caching component. It is deliberately not adopted. The workflow uses the checked-in wrapper directly and validates its JAR checksum without that action.
