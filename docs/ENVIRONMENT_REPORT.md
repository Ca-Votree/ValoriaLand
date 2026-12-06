# ValoriaLand V2 Environment Report

**Checked:** 2026-12-05
**Workspace:** Windows 11 x64

## Verified local environment

| Component | Observed value | Evidence |
|---|---|---|
| Java on shell PATH | Eclipse Temurin OpenJDK 25.0.5.1 | `java -version` |
| Java used by Gradle | Eclipse Temurin 21.0.12 | Gradle wrapper output |
| Gradle wrapper | 9.9.3 | `gradlew.bat --version` |
| Project Java toolchain | Java 25 | Root `build.gradle` |
| Declared Minecraft API | Paper API `26.2.build.135-stable` | Paper Maven repository |

The user reports a production server running Paper 26.2 build 135. Paper's
public build API confirms build 135 is stable. No server JAR or running server
was available in the workspace, so an actual plugin startup test remains
unavailable.

## Dependency compatibility matrix

| Dependency | Current declaration | Current use | Verification status |
|---|---|---|---|
| Paper | User reports `26.2` build `135` | Server implementation | Confirmed as a stable build using Paper's public build API |
| Paper API | `26.2.build.135-stable` | Compile-only Bukkit/Paper APIs | Exact artifact resolves and clean build succeeds; live startup not tested |
| Vault API | `1.7.1`; user reports plugin `VaultUnlocked-2.20.3` | Compile-only economy integration | API compiles; provider discovery behavior with VaultUnlocked is not verified |
| PlaceholderAPI | `2.12.3` | Compile-only placeholder integration | User-reported version; integration compiles; release notes state 26.2 support |
| WorldGuard | `7.0.19` | Compile-only integration API; hard plugin dependency | Artifact resolves; region adapter compiles against the verified API; live behavior is untested |
| WorldEdit | `7.4.6` | Compile-only optional integration API | Artifact resolves and build succeeds; no selection adapter or live behavior tested |
| HikariCP | `6.2.1` | Database connection pool | Included in plugin build |
| SQLite JDBC | `3.49.1.0` | Default database driver | Included in plugin build |
| MySQL Connector/J | `9.2.0` | Optional MySQL driver | Included in plugin build |
| ItemsAdder / Oraxen | Not declared | No custom GUI adapter present | Not implemented |

WorldGuard, WorldEdit, PlaceholderAPI, and VaultUnlocked versions above are
user-reported. The WorldGuard region adapter and persistent mapping/reconcile
service are implemented and compile against WorldGuard 7.0.19, but no live
server behavior has been confirmed. The current economy service checks for a
plugin named `Vault`; compatibility with the reported `VaultUnlocked` plugin
name/service must be confirmed before claiming the economy integration works.

### Compatibility sources

- [Paper requirements](https://docs.papermc.io/paper/getting-started): Paper
  26.1 and later require Java 25.
- [Paper build 135 metadata](https://fill.papermc.io/v3/projects/paper/versions/26.2/builds/135):
  confirms Paper 26.2 build 135 is stable.
- [Paper API artifact](https://repo.papermc.io/repository/maven-public/io/papermc/paper/paper-api/26.2.build.135-stable/paper-api-26.2.build.135-stable.pom):
  confirms the exact compile dependency exists.
- [Paper plugin descriptor reference](https://docs.papermc.io/paper/dev/plugin-yml/):
  supports `api-version` values through 26.3.
- [PlaceholderAPI 2.12.3 release](https://github.com/PlaceholderAPI/PlaceholderAPI/releases/tag/2.12.3):
  release notes mention 26.2 support.

## Current module and build architecture

Current Gradle modules:

- `valorialand-api`
- `valorialand-core`
- `valorialand-platform`
- `valorialand-gui`
- `valorialand-integrations`
- `valorialand-storage`
- `valorialand-test`

The project builds with Gradle 9.9.3 and Java 25 toolchains. Shadow 9.6.1
packages the platform artifact. The platform
module now owns plugin bootstrap, commands, listeners, and scheduling. The GUI
module owns the inventory menu, and the storage module owns the database
connection manager. The platform module creates the shaded plugin JAR and
includes a build identifier in both the artifact filename and generated
plugin metadata.

The module boundaries are an initial migration toward the V2 target. Config
management, localization, and application/domain services remain in
`valorialand-core`; core still uses Bukkit APIs and concrete storage services,
so repository interfaces and a fully platform-independent domain are future
work. Land create/delete transaction wiring to the region service, native/
WorldEdit selection, transaction journaling/recovery, and the custom GUI
adapter are also not implemented.
These are explicit follow-up implementation items, not features certified by
this foundation report.

## Build strategy and validation

- Use Java 25, as required by the reported Paper 26.2 runtime; Gradle itself
  runs on the installed JDK 21 and uses JDK 25 as the compiler toolchain.
- Compile against the exact Paper 26.2 build 135 API artifact.
- Compile against the user-reported WorldGuard, WorldEdit, and
  PlaceholderAPI API versions; keep server-provided APIs compile-only.
- Keep server-provided APIs compile-only; package runtime libraries required by
  the plugin in the shaded JAR.
- Run `.\gradlew.bat :valorialand-test:test :valorialand-platform:build` for the
  current focused validation.

The clean build and tests completed successfully with build ID
`build-test-262-135`. The packaged descriptor declares API version `26.2` and
the JAR contains the platform, GUI, storage, and integration classes. This
verifies compilation and packaging, but not startup on a live Minecraft
server. The plugin JAR is produced under
`valorialand-platform\build\libs`.

## Required environment confirmation

The server and economy plugin versions are confirmed by the user. The
VaultUnlocked service registration and provider discovery, WorldGuard region
operations/reconciliation, WorldEdit selection, and runtime plugin loading
must be exercised on the actual server.
