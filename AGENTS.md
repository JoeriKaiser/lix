# Lix agent guide

Lix is a local-first, voice-native Android language tutor. Mandarin is the flagship language (word-level Pinyin, tone sandhi, survival episodes, pitch contours). Japanese and Spanish share the same director, FSRS-5 skill graph, L1 tapering schedule, and episode engine.

## Canonical references and read triggers

Read the matching reference before modifying a subsystem. If documentation and implementation disagree, inspect the implementation and update the canonical document as part of the change.

| When modifying | Read first |
| --- | --- |
| Architecture, data models, SQLite schema, milestones | [docs/architecture/pedagogy-v2-blueprint.md](docs/architecture/pedagogy-v2-blueprint.md) |
| Pedagogy rules, phonetics, timing floors, empirical call audits | [docs/research/README.md](docs/research/README.md) |
| Any cross-plane interface or test fake | [app/src/main/java/com/lix/app/domain/port/Ports.kt](app/src/main/java/com/lix/app/domain/port/Ports.kt) |
| Build, test, lint, backup, or device audit commands | [Makefile](Makefile) |
| Device scorecard and telemetry audit | [scripts/audit_last_call.py](scripts/audit_last_call.py) |
| Shared JVM test fakes and fixtures | [app/src/test/java/com/lix/app/fakes/TestFakes.kt](app/src/test/java/com/lix/app/fakes/TestFakes.kt) |

## Decision order

Prioritize in this order when requirements conflict:

1. Correctness and pedagogical/data integrity
2. Privacy and secret hygiene
3. Audio and realtime call reliability
4. Accessibility
5. Latency and runtime performance
6. Maintainability
7. Developer experience
8. Convenience

Ask for clarification before making changes that risk data loss, alter storage/DI frameworks or major dependencies, change verified wire contracts, or conflict with this guide.

## Enforced automatically (mechanical gates)

These invariants are enforced by `make check` and CI ([.github/workflows/ci.yml](.github/workflows/ci.yml)):

- **Pure-Kotlin core & four-plane walls:** `domain/`, `pedagogy/`, and `phonetics/` contain zero `android.*`, `androidx.*`, or `okhttp3.*` imports, and `ui/`, `audio/`, `transport/`, and `data/` stay isolated across plane boundaries (`RepoInvariantsTest`). Keep `unitTests.isReturnDefaultValues = false` so accidental Android imports fail JVM tests immediately.
- **Compiler, coroutine, and suppression hygiene:** Kotlin compiles with `allWarningsAsErrors = true`. Every `@Suppress` / `@SuppressLint` carries an inline or preceding-line justification, `GlobalScope`/`runBlocking`/empty `catch` blocks are forbidden in main sources, UI sources stay emoji-free, generic dumping-ground filenames are blocked, and no hardcoded API keys exist in source (`RepoInvariantsTest`).
- **Doc freshness:** Every Markdown file link and `make <target>` in this file resolves to a real path or target (`RepoInvariantsTest`).
- **Zero-warning Android Lint:** [app/lint.xml](app/lint.xml) ignores dependency-version noise and `warningsAsErrors = true` fails on real correctness and accessibility warnings.
- **Curriculum, lexicon, and spec-data integrity:** `EpisodeCatalogTest` validates all 14 episodes, themes, prop mutations, and Mandarin lexicon alignment; `PedagogySpecDataTest` checks human-owned JSON tables under `app/src/test/resources/specs/`; `DirectorEventOrderSimulationTest` checks 30 seeded race interleavings.
- **Device DB safety:** Gradle blocks `connected*AndroidTest` by default so AGP cannot uninstall `com.lix.app` and wipe `lix_sessions.db`. Run `make android-test`, which runs `make backup-db` first and installs with `adb install -r`.

## Engineering and workflow standards

- Inspect `git status` first and preserve unrelated user changes.
- Before planning or editing stateful logic, zoom out across all four planes, read both the write path and the read path, and reuse existing domain definitions (`MasteryStage`, `TaperingStage`, `ScriptTier`, cold recall, onset latency).
- Keep diffs minimal, cohesive, and task-focused. Prefer explicit Kotlin and existing patterns; avoid speculative abstractions or dumping-ground files (`utils.kt`, `helpers.kt`).
- Verify Android SDK, Compose, and library APIs against [gradle/libs.versions.toml](gradle/libs.versions.toml).
- Keep manual DI ([app/src/main/java/com/lix/app/di/AppContainer.kt](app/src/main/java/com/lix/app/di/AppContainer.kt)) and raw SQLite ([app/src/main/java/com/lix/app/data/SqliteSessionRepository.kt](app/src/main/java/com/lix/app/data/SqliteSessionRepository.kt)); introduce Hilt, Room, or KSP only if explicitly agreed.
- Keep production paths backed by real implementations; place test doubles in `app/src/test/java/com/lix/app/fakes/` and keep them aligned with production contract tests.
- Keep app chrome copy English-first with zero emojis unless requested; reserve `BridgeLanguage` (EN/FR) for learner coaching and glosses.
- Keep `local.properties` untracked and `lix_prefs` out of cloud backups; wrap `AndroidKeyStore` AES-GCM directly if moving secrets to encrypted storage later.
- Place new screens, sheets, props, and previews in dedicated files under `ui/` rather than appending to `CallScreen.kt`.
- Report blockers and skipped checks honestly; leave the repository compiling.

---

## Four-plane architecture and authority split

1. **Audio and floor plane (`audio/`, `service/`):** 16 kHz mono PCM capture with AEC, 24 kHz playback with fast barge-in flush, adaptive silence gate, audio focus pause/resume, and Bluetooth routing.
   - `AudioCapturePort.start` invokes `onFrame` on a hot capture thread with a reusable buffer: copy bytes into a bounded queue and return immediately with zero blocking, I/O, or per-frame allocations.
   - `AudioPlaybackPort.timingSnapshot(): PlaybackTiming` reports rendered duration, last drain, and reliability. Prefer `AdaptiveSilenceGate.voicedMs` and `renderedMs` when both reliably cover the whole call; otherwise fall back to server voice activity and tutor generation durations together and report the fallback.
2. **Voice actor plane (`transport/gemini/`):** `gemini-4-live` over WebSocket handles persona, native prosody, in-scene dialogue, and barge-in. It holds zero authority over curriculum, item budgets, mastery state, or progression.
3. **Pedagogical director plane (`pedagogy/`, `phonetics/`, `session/`, `data/`):** Deterministic Kotlin FSM (`PedagogicalDirector`), Spoken FSRS-5 scheduler (`SpokenFsrsScheduler`), offline Mandarin lexicon and tone-sandhi engine (`MandarinPhoneticsEngine`), and SQLite persistence (`lix_sessions.db`). All curriculum, scoring, and skill-graph updates live here.
4. **UI plane (`ui/`):** Jetpack Compose Material 3 screens, audio-first transcript rendering, scene props, and post-call review cards.

---

## Runtime contracts and verified wire behavior

Preserve these empirically verified behaviors; re-verify wire changes against live APIs and device telemetry.

- **Silent mid-call steering (in-phase at `TurnComplete`):** Send backstage `[DIRECTOR]` notes through `VoiceSessionTransport.sendSilentDirectorDirective` via `clientContent` with `turnComplete = false` (verified silent on `gemini-4-live`, avoids `toolCall` roundtrips). Emit at most one sparse note only on `TurnComplete` while idle and never during learner speech (`audioStreamEnd` triggers generation immediately while `VoiceActivity(false)` lags 100 to 300 ms). Observe every completed tutor turn including the opening; `canSteer = false` means observe only. Assess learner turns against the actual preceding tutor output.
- **Timing:** Server `TurnComplete` ends generation, not playback. Grade reliable onset only from `TurnComplete` to learner `VoiceActivity(true)`, excluding overlap, queued playback, mute, focus loss, reconnects, and disabled gating. Keep local `lastDrainNanos` to `lastSpeechStartNanos` as a shadow comparison only.
- **Turn evidence:** Serialize Director updates, not capture. Finalize each turn once regardless of whether `VoiceActivity(false)` or tutor output arrives first. Run local Tier 1 normalized-syllable matching first; reserve blind 16 kHz async Tier 2 (`GeminiTurnAuditor`, `gemini-flash-lite-latest` with fallback, never including the expected phrase) for ambiguous active turns. Apply each verdict only to its original attempt; treat missing or unresolved evidence as unverified.
- **Reference TTS:** Generate cached native WAV clips through `ReferenceTtsPort` using `gemini-3.8-flash-tts` (avoid `gemini-3.8-flash-lite-tts`, which timed out past 12 s in live probes).
- **Pedagogical limits:**
  - Cap new chunks at 3 to 4 per 5-minute Mandarin/Japanese call (4 to 6 for Spanish), each `<= 2.0 s` spoken, with one outstanding introduction at a time. Count only tutor-confirmed first presentations at least 45 s apart, even after a circuit breaker.
  - At Stage 0, answer help requests first, stay in character, and offer one achievable task using familiar phrases, concise EN/FR coaching, and spoken explanations of unfamiliar props.
  - Count at most one independent planned retrieval per learner turn. Treat echoes, supplied answers, Peek, Whisper Hint, and guided repairs as assisted practice; treat help requests as neutral, not failures. Track outside-plan reuse for scheduling only. Compute `>= 3:1` only with confirmed introductions and `>= 40%` floor share only with measured speech (`null` when denominator is missing).
  - Grade once per attempted skill. For reviews, only the first unassisted test before answer exposure with reliable onset `1..3,000 ms` at least 16 hours after the prior review earns a cross-session win. Two cross-session wins reach `GRADUATED`. Label the gap accurately as 16h minimum (never 24h+).
  - Call `recordEpisodeCompleted` only when distinct independent R1 successes meet `triggerAfterR1Count` plus a post-twist learner turn (or half the targets rounded up without a twist). Keep all episodes selectable.
  - Correct at most 1 error per turn, enforce the 2-retry circuit breaker (warm recast on attempt 3 and move on), and keep the sycophancy denylist in Voice Actor prompts.
- **Audio-first UI and Replay & Fix:** Mask raw target script during early-stage live tutor speech with tap-to-peek phonetic + contour support, and keep scene props verbally self-sufficient. Compare only isolated, comparable clips in Replay & Fix, keep omissions playable without contour scoring, display shape results in text with pitch height advisory/unknown (never as FSRS evidence), and count a mismatch-to-match repair once per session and item.
- **SQLite migrations:** Upgrade `lix_sessions.db` in place (API 29 compatible, no SQLite 3.24+ upsert syntax). SQLite v4 preserves history, placement, and episode completions. Import legacy memory only during pre-v3 upgrades after seeding. Write `scoring_version = 2` explicitly, preserve v1 records with unknown breakdowns as `null`, and never regrade old sessions.

---

## Stack, verification, and UI gates

- **Stack:** Kotlin 2.3.20, Java 21, AGP 9.0.1, Gradle 9.1.0 (`compileSdk = 36`, `targetSdk = 36`, `minSdk = 29`), Compose BOM `2026.03.01` + Material 3 (`enableEdgeToEdge()`), OkHttp 4.12.0, Coroutines 1.10.2, KotlinX Serialization 1.8.1, ONNX Runtime Android 1.24.3 (SwiftF0).
- **Primary verification:** Run `make check` for the debug build, JVM tests, lint and Python suite. CI uses the same target. Use `make compose-metrics` for opt-in Compose stability reports, and see the [verification roadmap](docs/architecture/agent-code-quality-roadmap.md) for opt-in complexity and integrity checks (`scripts/kotlin_feedback.py`, `scripts/check_integrity.py`).
- **On-device verification:** Run `make android-test` (auto-backs up `lix_sessions.db` via `make backup-db`, installs with `adb install -r`, runs `am instrument`). Inspect device UI via `android screen capture` and `android layout -p`, and render Compose `@Preview` states in [app/src/main/java/com/lix/app/ui/LixPreviews.kt](app/src/main/java/com/lix/app/ui/LixPreviews.kt).
- **Live call audits and telemetry:** Run `make audit-call` (or `make audit-list`) after live device calls. Emit compact structured logcat events (`LixCall`, `LixDirector`, `ReplayFix`) containing IDs, classifications, timings, and counts only (never secrets, audio, or transcript text) and surface them in [scripts/audit_last_call.py](scripts/audit_last_call.py).
- **Accessibility:** Maintain `enableEdgeToEdge()` insets, 48 dp minimum touch targets, WCAG 2.2 AA contrast, clear TalkBack semantics, 1.5x font scaling, and `LocalReducedMotion` compliance.
- **Maintenance:** Update this guide and [docs/architecture/pedagogy-v2-blueprint.md](docs/architecture/pedagogy-v2-blueprint.md) when package ownership, ports, runtime invariants, or `Makefile` targets change, and prune obsolete rules when superseded by mechanical checks.
