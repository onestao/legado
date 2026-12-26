# Compose acceptance profiles

This policy changes *when* exact tests run, never declares skipped tests passed.
Full release is still the existing reviewed **compose push** workflow. A scoped
preview is not an installable package, release candidate, or optical hardware
receipt. It publishes no APK and cannot update the accepted/best marker.

| Profile | How to run | Required fresh evidence |
|---|---|---|
| Development preview | Push a dedicated compose-preview or compose-preview/NAME branch based on current compose; automatic or manual development-preview | compile resource-backed classpath once, all 25 existing core test assertions using preview resource/JDK21 configuration, exact primary native group(s), fresh XML and screenshots, independent same-tree verifier |
| Module | Same dedicated branch; request module (or multiple admitted leaf scopes automatically escalate) | same 25 core, exact union of primary and expanded related native groups, independently verified XML and screenshots |
| Full | Push reviewed changes to compose normally (no diagnostic-only/visual-smoke-only marker). Also use this on every release/best candidate and as the periodic regression run. | existing 25 core + 4 sleep timer and 5 TTS wake-lock policy methods in the existing core worker, 152 logical native method contracts, 242 Stage5 JVM methods, five synthetic protocol fixtures, 11 actual Android methods (9 instrumentation + 2 independent-install WebDAV), existing same-source APK pair and separate optical acceptance workflow |

compose-preview branches are not matched by the Cloud Check & Build push
filters. Do not use dev/... or compose for scoped runs. A preview request
never injects arbitrary test filters or changed-path text. The dedicated job
fetches current origin/compose and computes the cumulative committed diff;
the base must be a strict exact commit ancestor. Base, tree, HEAD, run,
attempt, requested/effective profile, changed paths and exact selected methods
are recorded and recomputed. If compose advances so that ancestry no longer
holds, rebase after review or use full. The preview workflow must be present
in the branch's base; changes to the workflow itself require full.

First conservative allowlist, deliberately not a wildcard:
- MainChromeGesturePolicy.kt: numeric literal only in otherwise unchanged
  file; actual Main native group stage4-e (9).
- ReadAloudPlayerDisplayPolicy.kt: numeric literal only in the existing
  typography section, with the entire chapter identity/paging section
  unchanged. Preview stage4-b + stage4-c (23); module adds reader-glass (7).
- Everything else, including audio-seek/cache behavior, new declarations,
  imports, symbol/operation changes, file adds/deletes/renames/mode changes,
  tests, resources, AppConfig, ThemeConfig, DB, backend, plugin, cloud,
  storage, dependencies, build/workflow or unknown paths requires full.
  Expand this allowlist only through reviewed full-gated policy changes.

Explicit development-preview cannot force a narrower run; multiple safe
leaf groups become module. Explicit full or unclassified scope produces
FULL REQUIRED and no green preview: submit the reviewed change to compose.
No preview artifacts are accepted by full/optical promotion. The scoped job
gathers group failures, uploads only scoped evidence, and the second job
checks exact methods, no missing/failed/skipped or extra groups, identity and
SHA-256 inventory. No previous-run receipt can be substituted. Core preview
assertions use the native test resources/JDK21 configuration to avoid a
second compile; this is not a substitute for the full historical JDK17 core
receipt. Software screenshots are not hardware blur evidence.

Modern full dedup: one exact Stage2 XML-only method was already required in
Stage5 shard two, NativeAiProviderBackupRoundTripTest.actualZipRestoresOrderDefaultAndExplicitFollowOverTargetOverride.
Both producers run :app:testAppDebugUnitTest with Android resources, JDK17
Gradle/JDK21 test launcher, ABI and no build cache or Kotlin incremental.
Full executes that method once in its existing Stage5 class worker alongside
its independently required second method; Stage2 runs the remaining 17
isolated methods. Full aggregator verifies the entire shard two and exact
same-run execution profile, actual XML and no failure/skip, and checks the
explicit duplicate reference. It never creates a fake Stage2 method result.
The 66/25 historical marker remains 66 logical method contracts, with one
shared same-run receipt. Historical default 18-method Stage2 runner and
immutable old diagnostic pins remain unchanged. All other class/method
isolation, protocol tests, APK identity, full native/optical criteria remain.
The 13 provider-policy method workers are not grouped until their isolation
and runtime equivalence are separately demonstrated.

Suggested operating practice: ordinary broad feature batches stay full;
scoped branch for eligible numerical presentation tuning, then full once
before best/release; full regression periodically (e.g. weekly or after a
series of scopes). No scheduled/paid runner is automatically introduced.
