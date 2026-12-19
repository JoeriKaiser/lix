# Lix v2 architecture blueprint: build-ready daily-driver specification

Original blueprint: 2026-12-07

Sections 1 to 4 specify the current contracts, including SQLite v4 and scoring version 2. Section 2 records earlier wire probes. The historical milestones in section 5 are not verification results for the current build.

Foundation: [docs/research/README.md](../research/README.md) (115+ peer-reviewed references) and empirical device audits from Sessions 1 through 9.

## 1. Locked scope and decisions

- **Language depth:** Mandarin flagship depth first (word-level Pinyin + sandhi + 10 authored survival episodes + SwiftF0 pitch contours). Japanese and Spanish share the exact same `PedagogicalDirector`, FSRS-5 skill graph, L1 tapering, and episode engine.
- **Voice roles (no replacement of Gemini 4 Live):** `gemini-4-live` remains 100% the real-time bidirectional Voice Actor for all live conversations. `ReferenceTtsPort` (backed initially by `gemini-3.8-flash-tts` on the existing Google key, swappable to Qwen3-TTS or Seed TTS later) is used strictly for short cached isolated WAV clips on tap-to-hear replays, HVPT drills, and post-call Replay & Fix comparison.
- **Free-tier safe turn auditing:** Match finalized learner transcripts locally. Reserve `gemini-flash-lite-latest` for ambiguous active target turns.
- **Personal daily-driver quality, 100% local-first:** Production-grade Android audio resilience (phone-call focus handling, Bluetooth hot-swap), real curriculum, and automated quality scorecards, with zero backend server, zero auth, and zero Play Billing until commercialization is explicitly chosen.

## 2. Empirically verified wire mechanics

Two live spikes against Google AI Studio confirmed the exact primitives v2 builds on:

1. **Silent mid-call Director steering on `gemini-4-live` (in-phase at `TurnComplete`):**
   Sending `clientContent` with `turnComplete = false` and a `[DIRECTOR]` prefix produces **0 audio chunks and 0 text output** while waiting silently, and `gemini-4-live` obeys the hidden stage note on the next user turn without reading `[DIRECTOR]` aloud (verified live: injected `[DIRECTOR] include 冰美式` -> 0 audio during 2.5 s silent check -> next reply cleanly produced `"我们可以练习点清爽的，比如冰美式。"`). Because `audioStreamEnd` triggers model generation immediately while `VoiceActivity(false)` arrives 100 to 300 ms later, `[DIRECTOR]` cues are emitted **only on `TurnComplete`** between turns while idle (never mid-generation on `VoiceActivity(false)`), keeping steering strictly in-phase with the live conversation. This avoids complex `toolCall` roundtrips completely.
2. **Cached native reference WAV clips via `gemini-3.8-flash-tts`:**
   Verified returning `HTTP 200`, `mime=audio/wav` in 2.6 s using `speechConfig.languageCode = "cmn-CN"` and pure Mandarin text (avoid `gemini-3.8-flash-lite-tts`, which timed out past 12 s). Clips are generated once and cached on disk alongside their precomputed SwiftF0 reference contour.

## 3. Four-plane system architecture

```text
+-------------------------------------------------------------------------+
| 1. AUDIO & FLOOR PLANE (Kotlin + Android HAL, <100 ms)                  |
|    AudioRecord (16 kHz PCM + AEC) -> Adaptive L2 Floor Controller       |
|    (1400 ms Stage 0 grace -> 700 ms Stage 3, audioStreamEnd,            |
|     6-turn local PCM ring buffer, AudioFocus pause, BT hot-swap)        |
|    AudioTrack (24 kHz PCM drain-pause, 40 ms barge-in slices)           |
+-------------------------------------------------------------------------+
            |                                             ^
            v                                             |
+-------------------------------------------------------------------------+
| 2. VOICE ACTOR PLANE (gemini-4-live WebSocket)                          |
|    ONLY persona, native prosody, in-scene dialogue, barge-in.           |
|    Zero authority over curriculum, item budget, or mastery state.       |
+-------------------------------------------------------------------------+
            | input/output transcripts + VAD              ^ hidden [DIRECTOR]
            v                                             | clientContent(turnComplete=false)
+-------------------------------------------------------------------------+
| 3. PEDAGOGICAL DIRECTOR PLANE (Deterministic Kotlin FSM + SQLite v4)    |
|    - Spoken Skill Graph + FSRS-5 scheduler                              |
|    - EpisodePlanner (3-4 item cap, thematic scenes, fluency calls)      |
|    - In-call R1/R2/R3 retrieval timer + 45 s new-item spacing floor     |
|    - Corrective Feedback Engine (local diff + gated Flash-Lite audit,   |
|      prompt-first ladder, 2-retry anxiety circuit breaker)              |
|    - L1-to-L2 Tapering Controller (bound to graduated cold-recall count)|
|    - Automated Call Quality Scorecard                                   |
+-------------------------------------------------------------------------+
            |                                             ^
            v                                             |
+-------------------------------------------------------------------------+
| 4. GROUNDED UI & FORENSIC AUDIO PLANE (Jetpack Compose + Local DSP)     |
|    - Audio-first progressive script (masked live -> Peek Pinyin+contour |
|      -> Hanzi+Ruby -> Hanzi-only via word-level Mandarin lexicon)       |
|    - Verbally self-sufficient Scene Props (Menu, Receipt, Map)          |
|    - One-tap local Whisper Hint (first-syllable Pinyin, no audio break) |
|    - 30s Post-Call Replay & Fix (User PCM vs cached WAV + SwiftF0 curve)|
|    - 60s Voice Placement + 28-day rolling consistency grid              |
+-------------------------------------------------------------------------+
```

---

## 4. Concrete data models and specifications

### 4.1 SQLite v4 schema (`lix_sessions.db`)

Keep `sessions`, `transcript_entries` and `learner_memory`. Version 3 added the four tables below. Version 4 adds six scorecard columns in place. Fresh installs and upgrades use the same schema. Preserve skill rows, placement, earlier episode completions and all session history. Only upgrades from before v3 import legacy learner memory, once after seeding. Reading skills must never promote them from analyzer notes.

```sql
CREATE TABLE skill_items (
    id TEXT PRIMARY KEY,                      -- e.g. "zh-CN:duibuqi"
    language_code TEXT NOT NULL,
    target_script TEXT NOT NULL,              -- "对不起"
    phonetic TEXT NOT NULL,                   -- "duìbuqǐ"
    sandhi_phonetic TEXT NOT NULL,            -- connected-speech realization
    gloss_en TEXT NOT NULL,
    gloss_fr TEXT NOT NULL,
    part_of_speech TEXT NOT NULL,             -- FRAME | NOUN | MODIFIER | POLITENESS
    theme_id TEXT NOT NULL,
    spoken_duration_ms INTEGER NOT NULL,      -- enforced <= 2000 ms for new chunks
    orthography_note TEXT NOT NULL DEFAULT '',-- Bassetti -iu/-ui/-un warning
    mastery_stage TEXT NOT NULL DEFAULT 'NEW',-- NEW | LEARNING | CONSOLIDATING | GRADUATED
    script_tier TEXT NOT NULL DEFAULT 'AUDIO_FIRST', -- AUDIO_FIRST | DELAYED_PHONETIC | RUBY | TARGET_ONLY
    stability_days REAL NOT NULL DEFAULT 0.0,
    difficulty REAL NOT NULL DEFAULT 5.5,     -- higher D0 for Mandarin/Japanese vs Spanish
    last_review_ms INTEGER NOT NULL DEFAULT 0,
    due_at_ms INTEGER NOT NULL DEFAULT 0,
    cold_recall_streak INTEGER NOT NULL DEFAULT 0,
    l1_slip_count INTEGER NOT NULL DEFAULT 0,
    median_onset_ms INTEGER NOT NULL DEFAULT 0
);

CREATE TABLE episode_progress (
    episode_id TEXT PRIMARY KEY,
    language_code TEXT NOT NULL,
    status TEXT NOT NULL,                     -- LOCKED | AVAILABLE | COMPLETED
    completed_count INTEGER NOT NULL DEFAULT 0,
    last_played_ms INTEGER NOT NULL DEFAULT 0,
    npc_memory_json TEXT NOT NULL DEFAULT '{}'
);

CREATE TABLE practice_days (
    date_iso TEXT NOT NULL,                   -- YYYY-MM-DD
    language_code TEXT NOT NULL,
    cold_recalls INTEGER NOT NULL DEFAULT 0,
    repaired_errors INTEGER NOT NULL DEFAULT 0,
    spoken_seconds INTEGER NOT NULL DEFAULT 0,
    PRIMARY KEY (date_iso, language_code)
);

CREATE TABLE session_scorecards (
    session_id INTEGER PRIMARY KEY,
    new_items_count INTEGER NOT NULL,
    max_new_items_budget INTEGER NOT NULL,
    retrieval_turns INTEGER NOT NULL,
    intro_turns INTEGER NOT NULL,
    user_floor_share REAL NOT NULL,           -- -1.0 encodes unavailable, 0 is measured
    auditor_catches INTEGER NOT NULL,
    cold_recalls_passed INTEGER NOT NULL,
    avg_onset_ms INTEGER NOT NULL,
    scoring_version INTEGER NOT NULL DEFAULT 1,
    planned_target_count INTEGER,
    independent_target_count INTEGER,
    assisted_turns INTEGER,
    outside_plan_reuse_count INTEGER,
    cross_session_wins INTEGER,
    FOREIGN KEY(session_id) REFERENCES sessions(id) ON DELETE CASCADE
);
```

New writes explicitly set `scoring_version = 2`. The default preserves legacy rows as version 1 with five unknown breakdowns. Keep legacy counts as recorded. Do not infer verified wins from them or regrade transcripts. Readers, including the audit CLI, distinguish unknown from measured zero and decode unavailable floor share as `null`. Store counts here, not another transcript.

### 4.2 Episode JSON schema (`app/src/main/assets/episodes/zh-CN/*.json`)

Ship 10 hand-authored A0-A1 Mandarin survival episodes (plus 2 starter episodes each for Japanese and Spanish so all languages run through the same engine). Each episode obeys the thematic combinatorial rule (never taxonomic lists) and the **verbally self-sufficient prop rule** (works hands-free in a pocket if the screen is locked):

```json
{
  "id": "zh_ep01_cafe_order",
  "languageCode": "zh-CN",
  "orderIndex": 1,
  "title": "Lin's Coffee Counter",
  "npcName": "Lin",
  "settingSummary": "A neighborhood cafe in Beijing. Lin stands behind the espresso bar.",
  "targetItemIds": ["zh-CN:wo_yao", "zh-CN:kafei", "zh-CN:re_de", "zh-CN:bu_yao"],
  "prop": {
    "type": "MENU_CARD",
    "title": "Lin's Cafe",
    "items": [
      { "id": "coffee", "script": "咖啡", "phonetic": "kāfēi", "glossEn": "Coffee", "glossFr": "Cafe", "detail": "¥28", "available": true },
      { "id": "tea", "script": "茶", "phonetic": "chá", "glossEn": "Tea", "glossFr": "The", "detail": "¥22", "available": true }
    ]
  },
  "frictionEvent": {
    "triggerAfterR1Count": 2,
    "bannerText": "Iced coffee only",
    "propMutation": { "itemId": "coffee", "badge": "ICED ONLY", "available": true },
    "verbalCue": "Lin realizes the espresso machine hot-water tap is broken and only iced coffee is ready right now; she explains this naturally out loud so the learner must negotiate or refuse."
  }
}
```

A saved attempt counts toward practice through the session and `practice_days`. Only a completed checkpoint calls `recordEpisodeCompleted`. Keep all episodes selectable.

- With a twist, trigger `FrictionEvent` once after `triggerAfterR1Count` distinct episode targets clear R1 independently. Defer while the learner needs help. Update the prop and verbal cue together. Require a subsequent learner turn for completion. Sending the cue alone proves neither completion nor resolution of the scene.
- Without a twist, require independent retrieval of at least half the episode targets, rounded up. Repeating one phrase cannot satisfy a two-target requirement. Neither checkpoint establishes mastery.

### 4.3 Word-level Mandarin lexicon and sandhi engine

A naive character-by-character Pinyin map misreads polyphones (`还` = `hái` vs `huán`) and neutral tones (`谢谢 xièxie`, `没关系 méi guānxi`).

- **Asset:** Bundle a stripped ~150 KB TSV (`assets/lexicon/mandarin_pinyin.tsv`) generated from CC-CEDICT containing the top ~5,000 high-frequency Mandarin words plus full single-character fallback.
- **Runtime pipeline (pure Kotlin, <1 ms per turn, offline):**
  1. Greedy longest-match forward segmentation against the in-memory prefix trie (matches `没关系` -> `méi guānxi`, `你还好吗` -> `nǐ hái hǎo ma` before falling back to single characters).
  2. Deterministic connected-speech tone-sandhi pass: `T3 + T3 -> T2 + T3`, half-third marking on non-final `T3`, `不` (`bù` -> `bú` before `T4`), and `一` (`yī` -> `yí` before `T4`, `yì` before `T1/T2/T3`).
  3. Bassetti orthography flagger: tags syllables containing `-iu`, `-ui`, or `-un` (such as `duìbuqǐ`) so review cards display a one-line acoustic hint (`duì -> pronounce the 'e' glide: d-w-e-i`).
- **Japanese fallback:** Use `gemini-flash-lite-latest` async post-turn annotation until a lightweight Kana/Kanji dictionary is bundled.

### 4.4 Deterministic `PedagogicalDirector` FSM and local-first Turn Auditor

#### Turn evidence and steering

`VoiceSessionController` serializes Director observations, hints, audit verdicts and session end independently of capture. Finalize learner speech once per call token and transcript entry, whether `VoiceActivity(false)` or the first tutor transcript arrives first. Bind the actual preceding tutor output, active target, hints, onset and attempt timestamp to that entry. Never substitute an older tutor transcript for missing or interrupted context.

`observeUserTurn` emits no directives. `onTutorTurnComplete` observes each completed tutor turn, including the opening. With `canSteer = false`, observe only. Otherwise send at most one silent note at an idle server `TurnComplete`, never during learner speech or generation. Suppress duplicate notes and retain pending corrections. A note after tutor turn N can influence tutor turn N+1. Only that next tutor output can establish whether the intended question was asked or the answer supplied. Do not judge the learner immediately following N against the new note. An ignored cue is not a failed answer. Unreliable tutor context cannot verify independence.

- Tier 1 uses `TargetTurnMatcher` and `MandarinPhoneticsEngine` to match complete normalized syllables. Resolve overlaps longest first, with the active target winning ties. Keep distinct non-overlapping chunks. One learner turn can advance several eligible items once each but adds at most one planned retrieval turn.
- Kickoff, silent notes, silence, help and quoted translation questions neither test nor advance an item. T0 motor echoes, tutor-supplied answers, Peek, Whisper Hint and guided repairs are assisted practice for the affected attempt, not independent retrieval. Preserve evidence for other items.
- Use episode targets for episode progress and the planned set in free practice. Schedule independent reuse of known skills outside the plan separately. For example, `我要` and `一杯` in a coffee order can each earn scheduling credit without advancing the subway episode or triggering rain.
- Tier 2 runs asynchronously only on ambiguous active turns. Keep the 16 kHz audio prompt blind to the expected answer. Apply the verdict once to the original evidence and time, never to a later success. Do not inject a stale correction. Empty audio, timeout or unresolved work at hang-up is unverified.
- Prompt for one confirmed issue per turn, active omission before a known English/French slip. Attribute a slip only to the slipped item. After two failed retries, model once and pivot to familiar material. Never interrupt a sentence.

#### Accessible Stage 0 turns

Answer help first, respond in character, then offer one achievable speaking task. Use one familiar reaction and a short question. Keep normal turns within ten bridge-language words. During repair, a brief English or French explanation can replace a forced Mandarin opening. Confirm through the scene, without empty praise. Cue the intent without giving the answer: for `为什么`, say something surprising and invite the learner to ask why.

Build vocabulary from practiced items at call start, confirmed introductions and complete backchannels. Keep locked phrases out of examples, memory and prop descriptions. Use the bridge gloss for unfamiliar props. A requested translation does not enroll a new target. For each completed Mandarin turn, match known phrases first, then segment unmatched runs. Knowing a phrase does not establish knowledge of its individual characters. Report covered and total Hanzi, unknown phrases, answer exposure and possible same-clause glosses. Neither a possible gloss nor Mandarin presence establishes comprehension. Prioritize unresolved help over new content, the twist and callbacks. Clear the repair after a simpler response.

#### Pacing and progression

Keep the five-minute budget at 3 to 4 new Mandarin/Japanese chunks or 4 to 6 Spanish chunks, each at most 2 s spoken. A fluency call introduces none. Count only the first tutor presentation of an unlocked item. Allow one pending introduction, retry an ignored cue once at a later eligible boundary, then defer. Space confirmed introductions by at least 45 s on every path, including circuit-breaker rotation. Prioritize overdue practice over adding content.

| Stage | Eligibility and target window |
| --- | --- |
| `T0_MOTOR_ECHO` | Initial reproduction is assisted practice. |
| `R1_DELAYED` | Target 20 to 35 s after confirmed introduction, with an intervening exchange. Reviews may start at R1 immediately. |
| `R2_RECOMBINED` | After R1, target 90 to 150 s with another known chunk. |
| `R3_COLD_EXIT` | After R2, target the closing roleplay at 240 to 300 s of a five-minute call. |

Use the earliest eligible idle boundary. Log missed windows, accept late attempts without skipping prerequisites and leave unfinished stages unfinished. Cap callbacks. Moving on from a stalled echo earns no recall. After three completed exchanges below 40% learner share, fold a request to combine known chunks into the next eligible note, at most once per three exchanges. Never shorten beginner thinking time or push for longer speech after a help request.

- **L1-to-L2 tapering targets by `GRADUATED` count, not calendar days:**
  - Stage 0 (0-30 items): 35-45% tutor L2
  - Stage 1 (31-120 items): 55-70% tutor L2
  - Stage 2 (121-350 items): 75-85% tutor L2 (sandwich glossing)
  - Stage 3 (351-899 items): 90-95% tutor L2 (ACTFL target)
  - Stage 4 (900+ items): 98-100% tutor L2

#### Spoken FSRS-5 grading

Grade each attempted skill once per call. Leave unattempted skills unchanged. For reviews, only the first genuine test before answer exposure can earn a cross-session win. A later repair can improve practice but cannot replace that first test. For new material use the latest eligible delayed attempt. Use the graded attempt's own assistance and onset, never the fastest onset from another turn.

| Grade | Evidence |
| --- | --- |
| `AGAIN` | Confirmed failed recall. |
| `HARD` | Correct with assistance, onset over 3,000 ms or unknown onset. Slow and unknown timing are distinct in diagnostics. Independent production can still count for practice. |
| `GOOD` | Correct, independent and reliably timed at 1 to 3,000 ms inclusive. |
| `EASY` | Genuinely spontaneous, unassisted reuse with reliable onset at 1 to 2,000 ms inclusive. |

`SpokenFsrsScheduler` owns cold-win and cross-session eligibility. Only `GOOD` and `EASY` qualify as cold wins. Count each skill at most once per call. For cross-session credit require a prior review at least 16 hours before the attempt, not before hang-up or audit completion. Graduation requires two qualifying cross-session wins. Desired retention is `0.88`. Reserve "24h+" for intervals actually measured at 24 hours or more.

### 4.5 Android daily-driver audio resilience

Keep these timing boundaries separate. Use monotonic intervals and wall time for persisted timestamps.

| Measure | Boundaries and use |
| --- | --- |
| Server onset | Tutor `TurnComplete` to learner `VoiceActivity(true)`. This remains the grading interval. Zero or missing onset is unknown. |
| Server speech estimates | Learner `VoiceActivity(true)` to `VoiceActivity(false)` and first tutor `AudioChunk` to server completion or interruption. Generation ending does not mean playback drained. |
| Local speech estimates | `AdaptiveSilenceGate.voicedMs` excludes pre-roll and hangover. `AudioPlaybackPort.timingSnapshot(): PlaybackTiming` supplies `renderedMs`, `lastDrainNanos` and `reliable`. Count rendered frames, excluding flushed audio. |
| Local onset | Compare `lastDrainNanos` to `AdaptiveSilenceGate.lastSpeechStartNanos` on the `System.nanoTime()` clock. Shadow comparison only, pending evaluation on speaker and Bluetooth. |

For persisted floor share and practice seconds, prefer local speech estimates when both are available and reliable throughout the call. Otherwise use the server estimates for the entire call and report the fallback. Never mix or sum the two sources.

Exclude unreliable onsets, including overlap, undrained playback, mute, focus loss, reconnects, disabled gating and missing boundaries. Never substitute local onset for a missing server interval or use drain to steer. No logging, I/O or new per-frame allocation on capture.

- **Phone call / audio focus interruptions:** Implement `OnAudioFocusChangeListener` in [AudioSessionCoordinator.kt](../../app/src/main/java/com/lix/app/audio/AudioSessionCoordinator.kt) so `AUDIOFOCUS_LOSS_TRANSIENT` (incoming phone call) cleanly mutes capture, sends `audioStreamEnd`, and pauses playback instead of fighting the dialer, resuming cleanly on `AUDIOFOCUS_GAIN`.
- **Mid-call Bluetooth hot-swap:** Register an `AudioDeviceCallback` on `AudioManager` so connecting or disconnecting earbuds mid-walk automatically re-routes `setCommunicationDevice` without dropping the WebSocket call.
- **60-second Voice Placement Onboarding:** Optional one-tap "Find my level" call for returning learners in Spanish, Japanese, or Mandarin that runs 4 escalating spoken probes and seeds initial `skill_items` + L1 tapering stage so non-beginners never get trapped in Day 1.

### 4.6 Automated call quality scorecard

Freeze `FinishedDirectorReport` before the Director can serve another call. Do not wait for network work at hang-up. Save off the UI thread after obtaining the session ID. Keep the HUD, debrief, history, practice days and audit consistent with the Director's evidence.

- Start `retrievalTurns` at zero. Divide independent planned retrieval turns by confirmed introductions only when `introTurns > 0`. Target at least 3:1 then. Otherwise `retrievalToIntroRatio` is `null`: show a review count or no introductions. Distinguish scheduled, observed and unconfirmed introductions in diagnostics.
- Report planned targets, distinct independent targets, assisted turns, distinct outside-plan reuse and cross-session wins separately. Auditor catches do not measure missed errors. Use the same graded attempts for practice-day credit.
- `userFloorShare` is learner speech divided by combined learner and tutor speech, targeting at least 40%. With no measured speech return `null`. Practice-day spoken seconds come from `learnerSpeechMs`, not elapsed call duration. Use `episodeCompleted` for the checkpoint in section 4.2.

`scripts/audit_last_call.py` joins the saved session ID to `LixCall` markers (`start call=TOKEN`, `end call=TOKEN`, `saved call=TOKEN session=ID`). Scope Director, audio and transport events by process and live interval. Use Kotlin's `[coverage]` counts at speech time, not vocabulary reconstructed later. Inspect skipped frames, playback underruns and dropped frames. Keep post-call `ReplayFix` events separate by `session=ID`. Missing logs are unavailable, not zero. Log identifiers, classifications, counts and timing only, never secrets, transcript copies or raw audio.

### 4.7 Replay & Fix

Use one comparison path for initial and retry recordings. Compare only isolated, comparable speech. Keep omitted-syllable clips playable with `contourComparable = false`. Pair the latest recording with its reference even if the retry arrives first. Clear stale results when the latest clip cannot be scored.

SwiftF0 contours use octave filtering and symmetric Chao 1 to 5 normalization. Keep reference voices separate. Compare shape with mean-centered DTW and report height only with usable calibration on both sides. Retain the 0.65 shape and 0.90 absolute register thresholds as comparison baselines. Record calibration source, usable clip counts, voiced frames, span-floor use and abstention reasons. Unknown `registerShift` is `null`, never zero.

A null comparison means insufficient evidence. `ToneOutcome` distinguishes `SHAPE_MISMATCH`, `SHAPE_ONLY` when height is unknown, `HEIGHT_DIFFERENCE` with close shape, and `AGREEMENT`. `isGoodMatch` means reliable shape agreement. Height is advisory. Give one text cue at a time with accessible playback, retry and skip controls. Whole-phrase alignment cannot establish syllable-level pronunciation accuracy. Count a measurable shape mismatch followed by a reliable match once per session and item. Replay never changes FSRS.

---

### 4.8 Verification

Host CI and local development share `make check` for debug assembly, JVM tests, lint and Python tooling tests. The JVM and Android test source sets share [repository cases](../../app/src/sharedTest/java/com/lix/app/data/SessionRepositoryContract.kt). Structured memory takes precedence at call startup. Absent that, use the latest non-empty original summary by language and start time. History can display annotations separately.

CI also targets disposable API 29 and 36 emulators. The protected `make android-test` path validates instrumentation counts and completion. See the [verification roadmap](agent-code-quality-roadmap.md) for evidence and pending checks.

## 5. Historical three-milestone build roadmap

These were the original requirements and exit gates, not measured outcomes. SQLite v3, the 24h+ milestone and the original pitch overlay goal below do not override the current schema, 16-hour eligibility rule or advisory pitch contract in section 4.

### Milestone 1: Director v1 + SQLite v3 Skill Graph + Progressive Script UI + Audio Resilience
1. SQLite v3 migration (`skill_items`, `episode_progress`, `practice_days`, `session_scorecards`) + Spoken FSRS-5 scheduler.
2. Bundled word-level Mandarin CC-CEDICT Pinyin trie + tone-sandhi engine (`3+3`, half-third, `不`, `一`, Bassetti `-iu/-ui/-un` tags).
3. Deterministic `PedagogicalDirector` FSM + silent `clientContent(turnComplete = false)` `[DIRECTOR]` injector + local-first Tier 1 / gated Tier 2 `TurnAuditor`.
4. Audio-first Compose transcript UI (masked while tutor speaks on Stages 0-1, tap-to-peek tone-marked Pinyin + minimal 5-level pitch contour glyphs, per-item progressive fading to Hanzi + Ruby -> Hanzi-only).
5. `AudioFocus` pause/resume on phone calls + `AudioDeviceCallback` Bluetooth hot-swap + `scripts/audit_last_call.py` scorecard CLI.
- **Exit gate:** A 4-minute Mandarin call teaches 3 to 4 phrases (not 17), hits >= 3:1 retrieval ratio, catches an intentional dropped syllable (`你还好吗` -> `你好吗`) via `[DIRECTOR]` live, masks raw Hanzi during streaming audio, and logs a clean scorecard with 0 UI frame drops.

### Milestone 2: Interactive Scene Props + L2 Floor Control + Habit Loop
1. 10 authored Mandarin survival episodes (+ 2 Japanese, 2 Spanish starter episodes) in `assets/episodes/` with verbally self-sufficient Compose prop cards (Cafe Menu, Wrong Receipt, Street Map) and mid-scene friction triggers.
2. Stage-adaptive silence gate grace window (`1,400 ms` Stage 0 -> `700 ms` Stage 3), one-tap local **Whisper Hint** (first-syllable Pinyin without interrupting Gemini Live), and onset-latency logging into FSRS-5.
3. Post-call Competence Summary screen (verified 24h+ cold-recall wins, session scorecard) + 28-day rolling rhythm grid + 60-second Voice Placement call.
- **Exit gate:** Complete 2 consecutive Mandarin cafe episodes across 2 days (both on-screen with prop cards and pocket screen-off mode) where Day 2 pulls Day 1's phrases as cold retrievals and scores hesitant recalls (`> 3 s`) as `Hard`.

### Milestone 3: Native Reference Audio Bank + 30-Second Replay & Fix with SwiftF0
1. 6-turn local 16 kHz PCM ring buffer during calls.
2. `ReferenceTtsPort` backed by cached `gemini-3.8-flash-tts` pure-target WAV clips (swappable to Qwen3-TTS / Seed TTS later) with blocked single-talker (Sessions 1-5) -> 4-6 voice multi-talker HVPT rotation.
3. Bundle **SwiftF0** (`model.onnx`, 95,842 params) via `onnxruntime-android` + symmetric P5-P95 Chao 1-5 T-value normalization (comparing register height only when both user and native have multi-clip speaker bounds, otherwise self-normalizing both contours cleanly for shape DTW) + Compose `Canvas` native-vs-user pitch contour overlay inside the 30-second post-call **Replay & Fix** card.
- **Exit gate:** Deliberate Tone 1 vs Tone 4 error (`mā` vs `mà`) surfaces on Replay & Fix with side-by-side raw user audio, pure Putonghua WAV clip, and accurate 1-5 contour overlay.

### Future appendix (only if commercializing publicly later)
- Ephemeral token minting backend (`BidiGenerateContentConstrained`) so no API key ships in release APKs.
- Google Play Billing + per-user minute quotas + audio privacy consent flow.
- Optional cloud Azure AI Speech Pronunciation Assessment behind `PronunciationAssessorPort` for phoneme-level segmental grading.
