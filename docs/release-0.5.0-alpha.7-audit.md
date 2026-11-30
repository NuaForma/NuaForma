# 0.5.0-alpha.7 candidate runtime and distribution review

## Qualification

[PR #319](https://github.com/NuaForma/NuaForma/pull/319) qualified native Word compatibility changes through the complete module suite, Java 17 consumer checks, both native container checks and the actual Sonar Quality Gate. Sonar reported 80.5% coverage on new code. See the [Build run](https://github.com/NuaForma/NuaForma/actions/runs/46434583558), [native container run](https://github.com/NuaForma/NuaForma/actions/runs/46434583596) and [develop build and signed snapshot](https://github.com/NuaForma/NuaForma/actions/runs/46442761986).

The final local corpus yielded 119 PDFs from 250 unchanged inputs. A raster and text comparison found all 641 previously successful pages unchanged after splitting the table reader for coverage instrumentation. The last coverage round passed 48 targeted tests.

## Runtime and corresponding sources

This candidate retains the Debian snapshot, shipped Java pins and third-party dependency inputs of the [0.5.0-alpha.5 source baseline](release-0.5.0-alpha.5-audit.md). AMD64 uses Temurin 17.0.21.1+2 and 25.0.5.1+2, which contain the November Base64 fix. ARM64 retains the previously qualified runtime baseline. Adoptium scopes the reported issue to affected x86-64 systems. [Adoptium advisory](https://adoptium.net/en-GB/news/2026/11/temurin-november-2026-cspu-java4shell) [Runtime guide](java-runtime-compatibility.md)

Release preparation compares the actual native image inventories and exact corresponding-source identities against the public [sources-v0.5.0-alpha.5 release](https://github.com/NuaForma/NuaForma/releases/tag/sources-v0.5.0-alpha.5). The protected release workflow selects the signed candidate and verifies the actual artifacts before publication.

## Remaining findings

The [runtime review](runtime-dependency-review-2026-10-30.md) and [issue #51](https://github.com/NuaForma/NuaForma/issues/51) cover open runtime findings, including the bundled FreeType CID issue. The final protected review covers the documented findings for this evaluation alpha.

The candidate publishes the six signed libraries to Nexus prereleases, both multiarch images to GHCR and the GitHub prerelease. The publication evidence supplies the exact image digests for the matching website and installation kits.
