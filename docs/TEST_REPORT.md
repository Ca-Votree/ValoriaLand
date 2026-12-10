# Test Report

**Checked:** 2026-12-06

## Automated checks

| Command | Result |
|---|---|
| `.\gradlew.bat clean build test` after WorldEdit selection, GUI service-boundary, async database contract, and migration fixes | PASS, 36 tests |
| `.\gradlew.bat :valorialand-test:test :valorialand-platform:build` | PASS |
| `.\gradlew.bat :valorialand-platform:build` | PASS |
| `.\gradlew.bat clean build -PbuildId=local-verify` | PASS |
| `.\gradlew.bat :valorialand-test:test` after configuration, localization, and command changes | PASS, 12 tests |
| `.\gradlew.bat clean build` after configuration and localization changes | PASS, 10 tests |
| `.\gradlew.bat :valorialand-test:test` after dependency and executor lifecycle changes | PASS, 15 tests |
| `.\gradlew.bat clean build` after dependency and executor lifecycle changes | PASS, 15 tests |
| `.\gradlew.bat :valorialand-test:test` after backup, restore, export, retention, pricing-cache, Land ID, and repository changes | PASS, 30 tests |
| `.\gradlew.bat clean build test` after backup, restore, export, retention, pricing-cache, Land ID, and repository changes | PASS, 30 tests |
| `.\gradlew.bat clean build test` after runtime pricing fallback and WorldGuard mapping/reconciliation changes | PASS, 35 tests |

The latest run contains 36 tests: 1 configuration merge test, 2 localization tests, 2 confirmation tests, 2 integration registry tests, 1 database executor shutdown test, 7 schema migration/Land ID tests, 2 Land repository CRUD tests, 2 WorldGuard mapping repository tests, 3 backup/restore/retention tests, 5 geometry tests, 1 WorldEdit-to-native polygon mapping test, 2 GUI configuration tests, 2 region-ID candidate tests, and 4 pricing tests. All reported zero failures, errors, or skipped tests.

## Artifact check

The generated `ValoriaLand-2.0.0-SNAPSHOT-local-verify.jar` contains `plugin.yml`, API/core/GUI/storage classes, and relocated bStats classes under `vn/valoria/land/lib/bstats/`.

## Not verified

- Startup and behavior on a live Paper server were not tested; no server instance was available.
- The T-002 architectural acceptance is incomplete: core still imports Bukkit and depends on concrete storage/integration modules, and bootstrap initializes services.
- The configuration tests cover recursive default merging and preservation of configured values, not end-to-end reload failure/atomicity or migration backup on disk.
- Localization tests cover inert player input and fallback precedence; malformed custom YAML retaining the previous runtime bundle is not covered end to end.
- Confirmation tests cover one-shot execution and expiry. Live command invocation and server status output have not been tested on Paper.
- Dependency registry and executor lifecycle have unit coverage, but missing-plugin startup and shutdown during an active server DB operation have not been tested on a live Paper server.
- Backup/restore tests use a real temporary SQLite database and filesystem archive. The admin confirmation/disable flow has not been exercised on a live Paper server. ZIP backup creation currently supports SQLite only; MySQL backup fails explicitly.
- WorldGuard mapping storage, migration, and region-ID collision candidate behavior have automated tests. No live Paper/WorldGuard server was available; exact live verification steps are in `INSTALLATION.md`. The admin land create/delete transaction has not yet been wired to `WorldGuardLandService` and remains for the land-workflow task.
- WorldEdit polygon coordinate conversion has an automated geometry conformance test, but selection reading against a live WorldEdit server has not been exercised.
- JSON export covers current land, geometry, contract, member, transaction, history, and audit tables. MySQL-consistent snapshot/restore remains unimplemented.
- GUI transaction collection loading and block-rule preset application compile and use asynchronous application-service calls; they have not been exercised in a live Paper GUI session.
- Builds report existing deprecated API usage in `LandCommand` and Gradle deprecations that will become incompatible with Gradle 10.

## Final regression for tasks A1–A5, B1–B6, C1–C5

**Checked:** 2026-12-10 (Asia/Saigon)

| Command | Result |
|---|---|
| `.\gradlew.bat build test` | PASS, `BUILD SUCCESSFUL`; 50 tests in the latest XML test results, zero failures/errors |

The final automated suite includes state-machine transitions, expression parsing and limits, concurrent active-contract reservation, transaction recovery boundaries, and Rectangle/WorldGuard containment conformance. Gradle reported all tasks up-to-date on this final regression run; the tests had been executed in the preceding integrated run.

### C7 live-server acceptance — NOT RUN

No Paper server JAR or running server, WorldGuard/WorldEdit/Vault plugin JARs, or fake economy plugin are available in this workspace. Therefore no live startup or §38 checklist results are claimed. In particular, live admin land create/edit/delete and WorldGuard region behavior, rental/purchase/renewal/expiration flows across restart, GUI interaction, and shutdown/threading behavior remain unverified. C7 remains open until the required server environment is available and the checklist is run; this report intentionally records no simulated live result.
