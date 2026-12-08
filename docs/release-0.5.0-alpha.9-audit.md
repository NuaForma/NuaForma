# 0.5.0-alpha.9 candidate runtime and distribution review

## Qualification

The final [DOCX compatibility PR #325](https://github.com/NuaForma/NuaForma/pull/325) passed the [Java 17 consumer and Java 25 build](https://github.com/NuaForma/NuaForma/actions/runs/47964240403), [native AMD64 and ARM64 qualification](https://github.com/NuaForma/NuaForma/actions/runs/47964240370), and the [Sonar Quality Gate](https://sonarcloud.io/dashboard?id=NuaForma_NuaForma&pullRequest=325) on revision `122593f9`. Sonar measured 80.3% coverage on changed code.

The final local corpus converted 168 of 250 DOCX files. All 894 pages from the preceding local round retained identical rendering and extracted text. The corpus contains real documents tested locally, and representative layout controls were independently exported from Word.

## Runtime and corresponding sources

This candidate retains the Debian snapshot, Java pins, and third-party JVM dependency graph of the [0.5.0-alpha.5 source baseline](release-0.5.0-alpha.5-audit.md). AMD64 ships the November Temurin fixes 17.0.21.1+2 and 25.0.5.1+2. The ARM64 inputs retain the qualified baseline. Adoptium documents that the November Base64 issue affects x64. See the [runtime guide](java-runtime-compatibility.md) and [Adoptium advisory](https://adoptium.net/en-GB/news/2026/11/temurin-november-2026-cspu-java4shell).

The new German hyphenation patterns are bundled as unmodified source with their MIT license and copyright. See [Third-party notices](../THIRD_PARTY.md).

Preparation compares the actual image inventories and corresponding-source identities to the published [sources-v0.5.0-alpha.5 release](https://github.com/NuaForma/NuaForma/releases/tag/sources-v0.5.0-alpha.5).

## Remaining findings

The [runtime review](runtime-dependency-review-2026-10-30.md) and [issue #51](https://github.com/NuaForma/NuaForma/issues/51) track the outstanding runtime findings, including the bundled FreeType CID issue. The protected release review evaluates those findings for this evaluation alpha.

The candidate publishes six signed libraries to Nexus prereleases, the two multiarch image indexes to GHCR, and the GitHub prerelease. The verified image digests identify the matching website installation kits.
