# 0.5.0-alpha.8 candidate runtime and distribution review

## Qualification

[PR #322](https://github.com/NuaForma/NuaForma/pull/322) passed the full Java 25 product suite and Java 17 consumer checks in the [Build run](https://github.com/NuaForma/NuaForma/actions/runs/46985457656), both architectures in the [native container run](https://github.com/NuaForma/NuaForma/actions/runs/46985457768), and the actual Sonar Quality Gate with 81.7% new-code coverage.

The full local corpus converted 134 of 250 DOCX files. One local sample used an approved font substitution. All 712 pages in the preceding local comparison retained identical pixels and extracted text. All 97 release-tool tests passed, including a six-module loopback publication rehearsal.

## Runtime and corresponding sources

This candidate retains the Debian snapshot, shipped Java pins and third-party dependency inputs of the [0.5.0-alpha.5 source baseline](release-0.5.0-alpha.5-audit.md). AMD64 uses Temurin 17.0.21.1+2 and 25.0.5.1+2, which contain the November Base64 fix. ARM64 retains its qualified baseline. See the [runtime guide](java-runtime-compatibility.md).

Release preparation compares the native image inventories and corresponding-source identities against the published [sources-v0.5.0-alpha.5 release](https://github.com/NuaForma/NuaForma/releases/tag/sources-v0.5.0-alpha.5).

## Remaining findings

The [runtime review](runtime-dependency-review-2026-10-30.md) and [issue #51](https://github.com/NuaForma/NuaForma/issues/51) cover the open runtime findings, including the bundled FreeType CID issue. The protected release review covers the documented findings for this evaluation alpha.

The candidate publishes six signed libraries to Nexus prereleases, both multiarch images to GHCR and the GitHub prerelease. The verified image digests identify the matching website installation kits.
