# Lix v2 architecture blueprint: build-ready daily-driver specification

Date: 2026-12-07
Status: Complete and verified against live `gemini-4-live` and `gemini-3.8-flash-tts` probes
Foundation: [docs/research/README.md](../research/README.md) (115+ peer-reviewed references) and empirical device audits from Sessions 1 through 9.

## 1. Locked scope and decisions

- **Language depth:** Mandarin flagship depth first (word-level Pinyin + sandhi + 10 authored survival episodes + SwiftF0 pitch contours). Japanese and Spanish share the exact same `PedagogicalDirector`, FSRS-5 skill graph, L1 tapering, and episode engine.
- **Voice roles (no replacement of Gemini 4 Live):** `gemini-4-live` remains 100% the real-time bidirectional Voice Actor for all live conversations. `ReferenceTtsPort` (backed initially by `gemini-3.8-flash-tts` on the existing Google key, swappable to Qwen3-TTS or Seed TTS later) is used strictly for short cached isolated WAV clips on tap-to-hear replays, HVPT drills, and post-call Replay & Fix comparison.
- **Free-tier safe turn auditing:** Run deterministic local transcript/Pinyin matching on every user turn (0 ms, 0 API calls) and call `gemini-flash-lite-latest` only when an active target turn is ambiguous.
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
| 3. PEDAGOGICAL DIRECTOR PLANE (Deterministic Kotlin FSM + SQLite v3)    |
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

### 4.1 SQLite v3 schema (`lix_sessions.db`, in-place migration from v2)

Retains `sessions`, `transcript_entries`, and `learner_memory`, and adds four tables:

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
    retrieval_turns INTEGER NOT NULL,
    intro_turns INTEGER NOT NULL,
    user_floor_share REAL NOT NULL,
    auditor_catches INTEGER NOT NULL,
    cold_recalls_passed INTEGER NOT NULL,
    avg_onset_ms INTEGER NOT NULL,
    FOREIGN KEY(session_id) REFERENCES sessions(id) ON DELETE CASCADE
);
```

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
      { "id": "coffee", "script": "咖啡", "phonetic": "kāfēi", "glossEn": "Coffee", "glossFr": "Cafe", "price": "¥28", "available": true },
      { "id": "tea", "script": "茶", "phonetic": "chá", "glossEn": "Tea", "glossFr": "The", "price": "¥22", "available": true }
    ]
  },
  "frictionEvent": {
    "triggerAfterR1Count": 2,
    "propMutation": { "itemId": "coffee", "badge": "ICED ONLY", "available": true },
    "verbalCue": "Lin realizes the espresso machine hot-water tap is broken and only iced coffee is ready right now; she explains this naturally out loud so the learner must negotiate or refuse."
  }
}
```

### 4.3 Word-level Mandarin lexicon and sandhi engine

A naive character-by-character Pinyin map misreads polyphones (`还` = `hái` vs `huán`) and neutral tones (`谢谢 xièxie`, `没关系 méi guānxi`).

- **Asset:** Bundle a stripped ~150 KB TSV (`assets/lexicon/mandarin_pinyin.tsv`) generated from CC-CEDICT containing the top ~5,000 high-frequency Mandarin words plus full single-character fallback.
- **Runtime pipeline (pure Kotlin, <1 ms per turn, offline):**
  1. Greedy longest-match forward segmentation against the in-memory prefix trie (matches `没关系` -> `méi guānxi`, `你还好吗` -> `nǐ hái hǎo ma` before falling back to single characters).
  2. Deterministic connected-speech tone-sandhi pass: `T3 + T3 -> T2 + T3`, half-third marking on non-final `T3`, `不` (`bù` -> `bú` before `T4`), and `一` (`yī` -> `yí` before `T4`, `yì` before `T1/T2/T3`).
  3. Bassetti orthography flagger: tags syllables containing `-iu`, `-ui`, or `-un` (such as `duìbuqǐ`) so review cards display a one-line acoustic hint (`duì -> pronounce the 'e' glide: d-w-e-i`).
- **Japanese fallback:** Use `gemini-flash-lite-latest` async post-turn annotation until a lightweight Kana/Kanji dictionary is bundled.

### 4.4 Deterministic `PedagogicalDirector` FSM and local-first Turn Auditor

- **Two-phase Quiet Stage Manager lifecycle:**
  - **Observation (`observeUserTurn` on `VoiceActivity(false)`):** Deterministically credits all matching unlocked phrases in the utterance, logs onset latency, updates FSRS-5 state (marking primed echoes as `Hard` without rewinding the scene), buffers isolated PCM clips, and queues async Tier 2 blind audio audits. Emits zero `[DIRECTOR]` directives.
  - **Sparse In-Phase Steering (`onTutorTurnComplete` on `TurnComplete`):** After observing both the learner's turn and the tutor's reply, stays silent by default and emits a soft, scene-subordinate stage note only on real macro transitions (next new-item unlock, episode friction twist once target items are unlocked, unaddressed omission/L1 slip, circuit-breaker rotation, or a single capped callback for a genuinely quiet item). Episode calls stay focused on their own target cast rather than pulling unrelated off-theme due reviews.
- **Hard working-memory governor:**
  - Max **3 to 4** new chunks per 5-minute Mandarin/Japanese call (4 to 6 for Spanish), each `<= 2.0 s` spoken.
  - Minimum **45 seconds** between introducing item `N` and item `N+1`.
  - Per-item in-call states: `T0_MOTOR_ECHO` (not counted as retrieval) -> `R1_DELAYED` (20-35 s, >= 1 intervening turn) -> `R2_RECOMBINED` (90-150 s) -> `R3_COLD_EXIT` (240-300 s cold roleplay).
  - Target turn ratio: **>= 3:1 retrieval-to-intro** (`<= 20%` intros, `>= 60%` retrieval/combinatorial).
  - Every 4th or 5th session triggers a **0-new-item Fluency Episode** built strictly from `CONSOLIDATING` and `GRADUATED` items.
- **Two-tier free-tier-safe Turn Auditor:**
  1. **Tier 1 (Local deterministic check, 0 ms, 0 API calls):** Normalizes `inputAudioTranscription` through the Mandarin lexicon/Pinyin normalizer and checks for:
     - Exact target match (`你还好吗` present -> pass, log onset latency to FSRS).
     - Exact omission/substitution (`你好吗` when `你还好吗` expected -> immediate `[DIRECTOR]` prompt directive!).
     - L1 slip on a known item (English/French token matching a known item's gloss -> immediate `[DIRECTOR]` elicitation directive!).
  2. **Tier 2 (`gemini-flash-lite-latest` async check, ~900 ms):** Invoked **only** when Tier 1 is inconclusive on an active target turn (roughly 2 to 4 calls per 5-minute session, staying comfortably inside AI Studio free-tier limits).
- **Corrective feedback invariants:**
  - Max 1 error per turn. Priority: active target omission > L1 slip on known item > meaning-breaking tone error > non-target grammar.
  - Prompt-first (`d = 0.83`) on active targets and known L1 slips; **2-retry anxiety circuit breaker** downgrades to a warm recast on attempt 3 and advances the scene.
  - Sycophancy denylist in Voice Actor prompt (forbids `"Perfect!"`, `"Spot on!"`, `"Amazing!"`, `"Splendid!"`; confirms via in-scene action or crisp 2-word task check).
- **L1-to-L2 Tapering Schedule (bound to verified `GRADUATED` cold-recall count):**
  - Stage 0 (0-30 items): 35-45% tutor L2
  - Stage 1 (31-120 items): 55-70% tutor L2
  - Stage 2 (121-350 items): 75-85% tutor L2 (sandwich glossing)
  - Stage 3 (351-900 items): 90-95% tutor L2 (ACTFL target)
  - Stage 4 (900+ items): 98-100% tutor L2
- **Spoken FSRS-5 grading & graduation:**
  - `Again (1)`: failed recall or supplied by tutor
  - `Hard (2)`: recalled after hint/prompt or onset `> 3.0 s`
  - `Good (3)`: cold unassisted recall `<= 3.0 s`
  - `Easy (4)`: spontaneous unprompted reuse in a novel sentence
  - **Graduation rule:** Requires **2 cross-session cold spoken recalls** (Day 1 >= 16 h later + Day 3-4) at Desired Retention `0.88`.

### 4.5 Android daily-driver audio resilience

- **Phone call / audio focus interruptions:** Implement `OnAudioFocusChangeListener` in [AudioSessionCoordinator.kt](../../app/src/main/java/com/lix/app/audio/AudioSessionCoordinator.kt) so `AUDIOFOCUS_LOSS_TRANSIENT` (incoming phone call) cleanly mutes capture, sends `audioStreamEnd`, and pauses playback instead of fighting the dialer, resuming cleanly on `AUDIOFOCUS_GAIN`.
- **Mid-call Bluetooth hot-swap:** Register an `AudioDeviceCallback` on `AudioManager` so connecting or disconnecting earbuds mid-walk automatically re-routes `setCommunicationDevice` without dropping the WebSocket call.
- **60-second Voice Placement Onboarding:** Optional one-tap "Find my level" call for returning learners in Spanish, Japanese, or Mandarin that runs 4 escalating spoken probes and seeds initial `skill_items` + L1 tapering stage so non-beginners never get trapped in Day 1.

### 4.6 Automated call quality scorecard

Computed deterministically in Kotlin on `endSession()`, saved to `session_scorecards`, and inspectable both on the post-call summary screen and via a tiny host CLI script (`scripts/audit_last_call.py`):
- New items introduced (target: `<= 4`)
- Retrieval-to-intro ratio (target: `>= 3.0`)
- Learner floor share (target: `>= 40%`)
- Auditor catches vs missed errors
- Verified 24h+ cold recalls passed
- Technical telemetry: `Choreographer` drops, `AudioTrack` underruns, startup latency, median turn finalization ms.

---

## 5. Three-milestone build roadmap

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
