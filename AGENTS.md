# Lix agent guide

Lix is a local-first, voice-native Android language tutor. Mandarin is the flagship language (word-level Pinyin, tone sandhi, survival episodes, pitch contours). Japanese and Spanish share the same director, FSRS-5 skill graph, L1 tapering schedule, and episode engine.

This file contains rules that should influence agent decisions. Detailed specifications and research live in the canonical references below; read the relevant document before changing that subsystem rather than relying on summaries.

## Canonical references

| Concern | Source of truth |
| --- | --- |
| v2 architecture, data models, milestones | [docs/architecture/pedagogy-v2-blueprint.md](docs/architecture/pedagogy-v2-blueprint.md) |
| SLA, phonetic, and empirical call research | [docs/research/README.md](docs/research/README.md) |
| Hexagonal port contracts | [app/src/main/java/com/lix/app/domain/port/Ports.kt](app/src/main/java/com/lix/app/domain/port/Ports.kt) |
| Build, test, lint, and audit commands | [Makefile](Makefile) |
| Device scorecard and telemetry audit | [scripts/audit_last_call.py](scripts/audit_last_call.py) |

If documentation and implementation disagree, inspect the implementation and correct the relevant canonical document as part of the change.

## Decision order

When requirements conflict, prioritize:

1. Correctness and pedagogical/data integrity
2. Privacy and secret hygiene
3. Audio and realtime call reliability
4. Accessibility
5. Latency and runtime performance
6. Maintainability
7. Developer experience
8. Convenience

Ask for clarification before proceeding when requirements are ambiguous, or when a change may cause data loss, changes storage/DI frameworks or major dependencies, alters verified wire contracts, requires broad refactoring, or conflicts with this guide.

## Working agreement

- If the workspace is a git repository, inspect `git status` first and preserve user changes. Do not rewrite or remove unrelated work.
- Before modifying a subsystem, inspect adjacent modules, port contracts, schemas/types, and existing tests. Follow an existing pattern where possible.
- Keep diffs minimal, cohesive, and task-focused. Avoid drive-by refactors, broad renames, speculative abstractions, and unrelated formatting.
- Preserve existing port contracts and SQLite backward compatibility unless a breaking change is intentional and agreed.
- Prefer readable, explicit Kotlin and existing utilities over cleverness or new abstractions. If introducing a new pattern, explain why existing patterns are insufficient.
- Verify Android SDK, Compose, and library APIs against the installed versions in `gradle/libs.versions.toml`; do not invent or assume API behavior.
- Do not hide blockers or incomplete behavior. If safe completion is impossible, leave the repository in a compiling state and explain the blocker.
- Mention meaningful out-of-scope findings separately; fix them only when they block correctness, reliability, security, or safe completion.

## Research depth before planning or changing a subsystem

Tracing a feature from the UI down one read path is not enough. Before proposing a plan or editing code that reads, transforms, or persists state:

- **Zoom out before proposing fixes or making architectural assumptions.** Do not jump straight to symptom patches. Inspect end-to-end timing, cross-plane interactions, and system invariants first, and verify whether the underlying mechanism itself is flawed before recommending a change. Zooming out to find the strongest first-principles solution is the norm for this codebase.
- **Read both the write path and the read path.** Check how `SqliteSessionRepository` writes and migrates columns, how `VoiceSessionController` feeds `PedagogicalDirector`, and how `MandarinPhoneticsEngine` normalizes text before Tier 1 matching.
- **Read the canonical document, not just its headings.** `pedagogy-v2-blueprint.md` and `docs/research/` carry empirically verified wire behavior, timing floors, and grading rules that summaries drop.
- **Reuse existing domain definitions.** Match existing definitions of mastery stages, tapering stages, cold recall, onset latency, and script tiers rather than inventing a second definition in a sibling class.
- **Resolve unknowns before presenting a plan.** Check the codebase first instead of deferring verifiable shapes or assumptions to implementation time.

## Non-negotiable engineering rules

Do not:

- add temporary production hacks, fake production behavior, placeholder TODO implementations, dead code, or commented-out alternatives;
- suppress Kotlin compiler or Android Lint warnings globally, or locally without a narrow, documented justification;
- swallow exceptions or claim functionality works when critical logic is incomplete;
- duplicate business logic across UI, controller, and director layers, or add overlapping dependencies;
- create generic dumping grounds such as `helpers.kt`, `utils.kt`, or `misc.kt`; name files and classes by responsibility;
- hardcode or log `GEMINI_API_KEY`, tokens, or user secrets in source, tests, fixtures, or logcat;
- ship core interaction flows or state-machine changes without matching unit tests;
- add emojis to code, comments, documentation, headers, or UI copy unless explicitly requested.

Production paths must use real implementations. Test doubles belong strictly in `app/src/test` (or explicit debug boundaries) and must never activate accidentally in production.

---

## Four-plane architecture and authority split

Lix splits runtime responsibilities across four planes. Respect these boundaries when adding features or fixing bugs.

1. **Audio and floor plane (`audio/`, `service/`):** 16 kHz mono PCM capture with AEC, 24 kHz playback with fast barge-in flush, adaptive silence gate, audio focus pause/resume, and Bluetooth routing.
   - `AudioCapturePort.start` invokes `onFrame` on a hot audio capture thread with a reusable buffer. Copy bytes into a bounded queue and return immediately. Never block, do I/O, or allocate heavily inside `onFrame`.
2. **Voice actor plane (`transport/gemini/`):** `gemini-4-live` over WebSocket handles persona, native prosody, in-scene dialogue, and barge-in.
   - The Voice Actor has zero authority over curriculum, item budgets, mastery state, or progression.
3. **Pedagogical director plane (`pedagogy/`, `phonetics/`, `session/`, `data/`):** Deterministic Kotlin FSM (`PedagogicalDirector`), Spoken FSRS-5 scheduler (`SpokenFsrsScheduler`), offline Mandarin lexicon and tone-sandhi engine (`MandarinPhoneticsEngine`), and SQLite persistence (`lix_sessions.db`).
   - All curriculum decisions, turn scoring, and skill-graph updates live here, not in model prompts.
4. **UI plane (`ui/`):** Jetpack Compose Material 3 screens, audio-first transcript rendering, scene props, and post-call review cards.

---

## Verified runtime and wire invariants

Do not break or work around these empirically verified rules without re-testing against live APIs and device telemetry.

- **Silent mid-call steering (in-phase at `TurnComplete`):** Backstage `[DIRECTOR]` stage notes go through `VoiceSessionTransport.sendSilentDirectorDirective` using `clientContent` with `turnComplete = false`. This is verified silent on `gemini-4-live` and avoids `toolCall` roundtrips. Never let `[DIRECTOR]` notes be spoken aloud. Because `audioStreamEnd` triggers model generation immediately while `VoiceActivity(false)` arrives 100 to 300 ms later, never emit `[DIRECTOR]` directives on `VoiceActivity(false)` or mid-generation (that causes 1-turn phase lag); emit sparse macro stage notes only on `TurnComplete` between turns while idle.
- **Free-tier safe turn auditing:** Tier 1 runs locally (0 ms, 0 API calls) via `MandarinPhoneticsEngine` normalization. Tier 2 (`GeminiTurnAuditor`, backed by `gemini-flash-lite-latest` with fallback) runs only when an active target turn is ambiguous.
- **Blind audio audits:** When `GeminiTurnAuditor` audits raw 16 kHz turn PCM, the prompt must stay strictly blind and never include the expected target phrase. Passing the expected phrase causes confirmation hallucination and defeats syllable-drop detection.
- **Reference TTS (Milestone 3):** Cached native WAV clips use `gemini-3.8-flash-tts` behind a port (avoid `gemini-3.8-flash-lite-tts`, which timed out past 12 s in live probes).
- **Pedagogical limits:**
  - Cap new chunks at 3 to 4 per 5-minute Mandarin/Japanese call (4 to 6 for Spanish), each `<= 2.0 s` spoken, with a 45 s spacing floor between new items.
  - Target `>= 3:1` retrieval-to-intro ratio and `>= 40%` learner floor share.
  - Correct at most 1 error per turn. Enforce the 2-retry anxiety circuit breaker (downgrade to a warm recast on attempt 3 and move on).
  - Keep the sycophancy denylist in Voice Actor prompts (no empty praise like "Perfect!" or "Amazing!").
- **Audio-first UI and props:** Mask raw target script during live tutor speech on early stages (tap-to-peek phonetic + contour support). Any scene prop (menu, receipt, map) must stay verbally self-sufficient so calls still work hands-free with the screen locked.

---

## Codebase boundaries and current stack

Lix is currently in active experimentation. Keep dependencies lean and avoid speculative framework migrations.

- **Hexagonal seam (`domain/port/Ports.kt`):** Keep `domain/model` and `domain/port` pure Kotlin with zero `android.*`, `okhttp3.*`, or Compose imports. All I/O, audio hardware, persistence, and Gemini clients sit behind ports so `PedagogicalDirector` and `VoiceSessionController` stay fast to test on the JVM.
- **Manual DI and raw SQLite:** Wiring lives in `di/AppContainer.kt` and storage lives in `data/SqliteSessionRepository.kt` and `data/SharedPrefsAppPreferences.kt`. Do not introduce Hilt, Room, KSP, or codegen frameworks unless explicitly agreed. Keeping the `Ports.kt` seam clean makes any future storage or DI swap straightforward.
- **Keep files focused:** `CallScreen.kt`, `PedagogicalDirector.kt`, `VoiceSessionController.kt`, and `SqliteSessionRepository.kt` are already large. Place new screens, sheets, scene props, and UI components in separate files under `ui/` rather than appending to `CallScreen.kt`. Extract cohesive helpers instead of growing god classes.
- **English-first app chrome:** App UI copy is English-first. Do not add multi-locale `strings.xml` parity checks for app chrome unless requested. Keep `BridgeLanguage` (EN/FR) strictly for learner coaching and glosses.
- **Secrets and backup hygiene:** Never commit `local.properties`. Do not add deprecated `androidx.security:security-crypto` (it pulls in Tink). If secrets move to encrypted storage later, wrap `AndroidKeyStore` AES-GCM directly. Keep `lix_prefs` out of cloud backups if persisting keys locally.
- **SQLite migrations:** Any change to `lix_sessions.db` must include an in-place `onUpgrade` migration path so existing learner history and skill items survive app updates.

### Technology stack

- **Language and JVM:** Kotlin 2.3.20, Java 21 toolchain.
- **Build tooling:** Android Gradle Plugin 9.0.1, Gradle 9.1.0, Version Catalog (`gradle/libs.versions.toml`). `compileSdk = 36`, `targetSdk = 36`, `minSdk = 29`.
- **UI:** Jetpack Compose (BOM `2026.03.01`), Material 3, edge-to-edge via `enableEdgeToEdge()` in `MainActivity`.
- **Networking, serialization, and ML:** OkHttp 4.12.0, KotlinX Coroutines 1.10.2, KotlinX Serialization JSON 1.8.1, ONNX Runtime Android 1.24.3 (for 132 KB SwiftF0 pitch model).
- **Testing:** JUnit 4 + `kotlinx-coroutines-test` in `app/src/test` for fast JVM unit tests.

### Package structure

```text
com.lix.app
├── LixApplication.kt       # Holds AppContainer
├── MainActivity.kt         # Single Activity, edge-to-edge, audio permissions
├── audio/                  # AudioRecord, AudioTrack, silence gate, clip player, WAV codec, SwiftF0 ONNX extractor
├── data/                   # SQLite repository, SharedPreferences, starter curriculum, episode catalog
├── di/                     # AppContainer manual dependency graph
├── domain/
│   ├── model/              # Pure Kotlin domain models (audio, acoustic, language, pedagogy, episodes, session)
│   └── port/               # Ports.kt interfaces for audio, transport, auditing, reference TTS, pitch, episodes, storage
├── pedagogy/               # PedagogicalDirector FSM, TargetTurnMatcher, DirectorPromptBuilder, PlacementDirector, FSRS-5
├── phonetics/              # Offline Mandarin CC-CEDICT trie, tone-sandhi engine, Chao 1-5 PitchContourAnalyzer
├── service/                # Foreground microphone service for active calls
├── session/                # VoiceSessionController and ReplayFixCoordinator
├── transport/gemini/       # Gemini Live WebSocket, shared REST client, TurnAuditor, ReferenceTts, Analyzer, Placement
└── ui/                     # CallViewModel, HomeScreen, CallScreen, ReplayFixCard, ScenePropCard, WhisperHint, sheets, theme
```

---

## Verification, testing, and UI gates

- **Code changes:** Run `make check` (`./gradlew assembleDebug testDebugUnitTest lintDebug`), or at minimum `./gradlew assembleDebug testDebugUnitTest` for pure Kotlin changes. Do not pass `--no-daemon` so the Gradle daemon stays warm.
- **Honest reporting:** Never report a check or gate as passing unless it was actually run and succeeded. State any skipped check and the reason.
- **Documentation-only changes:** Verify links and consistency with the codebase; do not run unrelated Gradle builds solely for ceremony.
- **Device call audits:** After testing live voice or pedagogy changes on a connected device, run `make audit-call` (`python3 ./scripts/audit_last_call.py`) and check the scorecard, jank count, and `AudioTrack` underruns.
- **Dogfooding telemetry by default:** Whenever adding or changing a pedagogy, audio, acoustic, or scoring subsystem (for example pitch contours, turn auditing, or floor gating), emit compact, structured logcat telemetry (never logging secrets or credentials) and surface it in `scripts/audit_last_call.py` so real device sessions can be evaluated quantitatively rather than by feel alone.
- **Meaningful tests:** Add or update deterministic JVM unit tests in `app/src/test` for FSM transitions, FSRS scheduling, phonetics/sandhi rules, protocol parsing, and signal-processing edge cases. Test behavior through `Ports.kt` fakes rather than brittle internals, and never call external networks from unit tests.
- **Accessibility and layout:** Keep `enableEdgeToEdge()` with proper status/navigation bar insets, minimum 48 dp touch targets, readable contrast (WCAG 2.2 AA), clear screen-reader labels for icon buttons, and stable layouts during state changes.

## Documentation maintenance

Update canonical docs when behavior changes:

- package ownership, ports, or runtime invariants: update this file and `docs/architecture/pedagogy-v2-blueprint.md`;
- new build/verification workflows: update `Makefile` and this file.
