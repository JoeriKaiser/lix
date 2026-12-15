# Session 29 implementation plan: beginner Mandarin calls

Status: proposed. This plan describes changes to `da2210e`, not current behavior. Start with the [v2 blueprint](pedagogy-v2-blueprint.md) and [research constraints](../research/README.md). Keep Gemini Live, Kotlin, manual DI, SQLite, the existing silence gate and on-device SwiftF0. No new service, model, dependency or always-on audio audit.

## What the call established

Session 29 was a 127.2-second Stage 0 review of *Outside the Subway*. The Director planned four reviews and no introductions. Logcat reported no skipped-frame events, playback underruns or dropped transport frames. Preserve that baseline.

| Observation | What to change or verify |
| --- | --- |
| The tutor used Mandarin in 11 of 12 turns. The audit recognized 63% of Hanzi. The learner asked for clarification after the rain cue. | Count unfamiliar phrases at the time of speech. A turn containing Mandarin says nothing about how much the learner understood. |
| The only episode phrase produced without the tutor saying it first was `你还好吗`. The tutor supplied `我很累` and `为什么`. The learner never produced `因为`. | Distinguish an opportunity, an echo, a retrieval and a verified cold win. The transcript alone cannot establish response timing or hint use. |
| `我要一杯咖啡` earned independent credit for `我要` and `一杯`. The tutor had already said `咖啡`. The rain event fired immediately afterward. | Keep useful vocabulary credit separate from lesson progress. The coffee order must not unlock rain. |
| The audit showed 4:1 with zero introductions. The learner had 31% of measured speech time and a mean onset of 3,256 ms. | Fix the denominator and inspect timing before drawing conclusions about hesitation. |
| Two `为什么` retries passed the shape threshold but missed the register threshold. `你还好吗` passed on retry. | Separate shape from pitch height. These numbers do not establish which pronunciations were correct. |

## Decisions to agree before implementation

- **History:** recommend an additive SQLite v4 migration for versioned scorecards and episode totals. Keeping v3 and logging the breakdown only would lose the distinction after logcat rolls over. Never reinterpret old counts as verified results, clear app data or regrade old sessions.
- **Completion:** recommend counting an episode as practiced after any saved attempt, but marking it complete only after independent retrieval of at least the authored `triggerAfterR1Count` distinct episode targets and a learner turn following the scene twist. Without a twist, require independent retrieval of at least half the targets, rounded up. This is a practice checkpoint, not mastery. Keep every episode selectable. Preserve prior completions.
- **Timing:** keep the existing 16-hour minimum for FSRS cross-session eligibility, not a new 24-hour rule. Use 24 hours only for claims explicitly labeled 24h+. Recommend measuring playback completion through a small `AudioPlaybackPort` extension before changing timing used for grades. No change to Gemini messages or when steering is sent.
- **Pitch:** a close contour alone is not proof of correct pronunciation. Show what matched, withhold uncertain height judgments and keep all replay results outside FSRS. Do not relax both thresholds to make Session 29 pass.

## 1. Make assessment reproducible

Implement first. Otherwise a higher score after changing the tutor could just reflect different accounting.

### 1.1 One result per learner turn

In `VoiceSessionController`, serialize Director mutations from transcript finalization, hint actions, blind audit results and session end. Keep audio capture independent. Use the existing session token and transcript entry ID to associate each attempt with the preceding tutor output, active target, hint exposure, onset and time of speech. Finalize once whether `VoiceActivity(false)` or the first tutor transcript arrives first. Ignore duplicate completions. Never reuse an earlier tutor transcript when the current turn has no transcript.

In `PedagogicalDirector` and `TargetTurnMatcher`, derive item results once from that evidence. Keep one turn count and a distinct set of matched skill IDs. Resolve overlapping matches longest first, with an explicit active target winning a tie. Preserve separate non-overlapping chunks in one sentence. Match complete normalized syllables, not arbitrary substrings of concatenated Pinyin. Use `MandarinPhoneticsEngine` for segmentation and normalization.

| Evidence | Accounting and progression |
| --- | --- |
| Kickoff, silent cue, silence, help request, quoted translation question | No learner retrieval, failure or advancement. Keep the pending teaching goal. |
| Initial motor echo, tutor just supplied the answer, Peek, Whisper Hint or guided repair | Assisted practice only. No cold win or independent stage advancement. Bind help to the affected item and attempt, not the entire call. |
| Correct, independent episode answer at an eligible stage | Count one retrieval turn, even if several targets match. Advance each eligible item once. Track distinct episode targets separately. |
| Independent reuse outside the episode | Credit each known skill for scheduling. Report separately. No episode progress, friction or episode retrieval numerator. In free practice, use the planned review set instead of an episode. |
| Correct but over 3,000 ms or missing reliable onset | Independent production can count for practice, but grade at most `HARD`. No verified cold win or graduation. Report unknown timing separately from slow timing. |
| Confirmed omission or known-language slip | Correct at most one issue, omission first. Attribute a slip only to the slipped item. Preserve valid evidence for other items. No penalty for genuine help requests. |

Keep the cue sent to the model separate from the opportunity the learner actually heard. A directive sent after tutor turn N can affect tutor turn N+1, not the learner answer immediately following N. Record the intended target and match it against the next completed tutor transcript. If the tutor supplies the answer, classify the following repetition as assisted. If interrupted or unclear, do not claim verified independence. Do not penalize a learner for ignoring a question the tutor never asked.

Keep Tier 2 asynchronous, blind and limited to ambiguous active turns. Apply each result once to its original attempt using the original timestamp and priming evidence. A late verdict may correct that attempt, never overwrite a later success or inject a stale correction. A timeout, empty clip or unresolved audit at hang-up is unverified, not a pass or a confirmed error. Freeze the report before the Director can be reused by another call. Save it off the UI thread after obtaining the session ID. Do not block hang-up on network work.

### 1.2 Use the same evidence for grading and reporting

Replace `bestOnsetMs` plus call-wide assistance flags with the onset and assistance of the actual graded attempt. For a review, use the first genuine test before any answer exposure for cross-session credit. A later successful repair can improve practice status but cannot manufacture a first-try win. For new material, use the latest eligible delayed attempt. Grade once per skill per call. Leave unattempted items unchanged.

Have `SpokenFsrsScheduler` own the grade and cross-session eligibility used by `finishSession`, the summary and practice days. Require a known onset in 1..3,000 ms, no assistance and a correct response for a verified cold win. Preserve `EASY` only for genuinely spontaneous, unassisted reuse within 2,000 ms. Count a skill at most once per call as a cold win. Use the attempt time for the 16-hour check. Keep two qualifying cross-session wins for graduation.

`SqliteSessionRepository.getSkillItems` currently runs legacy memory promotion on every read. Move genuine legacy import to the upgrade path for pre-v3 databases, after seeding. Do not let new analyzer prose promote `NEW` skills by substring. Preserve existing skill rows and placement decisions. Keep generated notes descriptive, never authoritative for scoring.

### 1.3 Persist and display honest metrics

- Start `retrievalTurns` at zero. Count introductions only when the tutor transcript confirms the first presentation of an unlocked new item. Track scheduled, observed and unconfirmed introductions separately in diagnostics. Never divide by zero. Show a review count or no-introduction status instead of a numeric ratio in `SessionScorecard`, `DebriefScreen`, history and `scripts/audit_last_call.py`.
- For v4, add a scoring version and nullable fields for planned target count, distinct independent target count, assisted turns, distinct outside-plan reuse and cross-session wins. Mark legacy rows as version 1 with unknown breakdowns. Write version 2 explicitly. Update creation, `onUpgrade`, both repository directions and audit reads, including old databases. Store counts, not a second transcript. Do not mix unknowns with zeros.
- Use the frozen report for the HUD, debrief, practice-day totals and `recordEpisodeCompleted`. Keep elapsed call duration separate from learner speech seconds. Check `CallViewModel` recommendations and `HomeScreen` after a partial call, a completed call and a restart. Do not claim that firing a cue proves the learner resolved the scene.
- Correlate structured `LixDirector`, audio and `ReplayFix` events with a local call identifier and the saved session ID. Filter the audit to that call's time and process, with a separate replay interval. Report missing logs as unavailable, not zero. Log IDs, classifications, times and counts, never keys, raw audio or new free-text transcript copies. Remove transcript text from blind-audit log lines.

**Tests:** replay the Session 29 sequence with controlled times in `PedagogicalDirectorTest` and `VoiceSessionControllerTest`. Expect one independent episode turn, two independent outside-plan skills, no rain, no completion and no ratio. Do not invent historical cold wins. Cover both event orders, repeated deltas, late audits, consecutive calls, a fast echo followed by a slow answer, hint then recovery, 0/3,000/3,001 ms and just below/at 16 hours. Exercise v2, v3 and fresh v4 databases on disposable installations. Verify preserved history, stable repeated reads and UI/CLI agreement.

## 2. Make beginner turns understandable and useful

**Files:** `DirectorPromptBuilder`, `PedagogicalDirector`, `TargetTurnMatcher`, `MandarinPhoneticsEngine`, `scripts/audit_last_call.py`.

1. Replace conflicting Stage 0 instructions with a short priority order: answer help first, respond in character, then offer one achievable speaking task. Use one familiar reaction and one short question. Keep the existing ten-word bridge-language budget for normal turns. Allow a brief explanation instead of forcing a Mandarin opening during a repair. Retain the praise ban, first-person role and English/French coaching.
2. Build the allowed vocabulary from a session-start snapshot of practiced items, confirmed introductions and a small shared list of complete backchannels. Exclude locked phrases from examples, memory and prop descriptions. Use the bridge gloss for an unfamiliar prop. A one-off requested translation does not silently become curriculum. Do not treat every character within a known phrase as a known word.
3. Evaluate completed Mandarin tutor turns locally. Match known phrases first, then segment unmatched runs. Log covered and total Hanzi spans, unfamiliar phrases, answer exposure and whether the same clause has a plausible explanation. Two unrelated Latin words do not prove a translation. Treat uncertain gloss detection as a review flag, not proof of comprehension. The audit consumes Kotlin counts, not a second vocabulary list reconstructed after the call.
4. Check the opening and subsequent replies, including turns following help. At an idle `TurnComplete`, prioritize unresolved comprehension over new content, the twist and routine callbacks. Send at most one silent note. Preserve pending corrections, suppress duplicate notes and clear the repair state after a simpler response. Never send on `VoiceActivity(false)`, while the learner is speaking or mid-generation. A note cannot undo speech already heard.
5. For recall, cue intent without naming the answer. For `为什么`, have Wei say something surprising and invite the learner to ask why. For `因为`, after explaining the requested phrase, stay with the reason rather than changing to coffee. Mark immediate reproduction as practice and offer a later independent opportunity. Keep the rain scenario understandable without looking at the prop.

**Tests:** cover the subway opening, mixed-language unrelated gloss, known-only Mandarin, French help, a question quoting Hanzi, an interrupted turn, a supplied answer, an ignored cue and repeated drift. Test decisions and observed outcomes rather than exact prompt wording. Keep Japanese and Spanish out of Hanzi-specific checks.

## 3. Pace retrieval and give the learner more speaking time

**Files:** `PedagogicalDirector`, `VoiceSessionController`, `AdaptiveSilenceGate`, `AndroidAudioPlayback`, `Ports.kt` and port fakes if approved.

- Route every introduction through one eligibility check, including circuit-breaker rotation. Remove the 25-second fast path. Space confirmed introductions by at least 45 seconds. Allow only one outstanding introduction. If ignored, retry it once at a later eligible boundary, then defer it without claiming delivery. After two failed retries, model once and pivot to familiar material rather than bypass spacing.
- Time R1 from confirmed introduction: target 20 to 35 seconds with an intervening exchange. Target R2 at 90 to 150 seconds with another known chunk. Target R3 in the closing roleplay at 240 to 300 seconds of a five-minute call, only after R2. Reviews may start at R1 immediately. Use earliest eligible idle boundaries, log missed windows and accept late valid attempts without skipping prerequisites. A short call leaves unfinished stages unfinished. Prioritize overdue practice over adding content. Preserve callback caps and the stale-echo escape without awarding recall.
- Trigger `FrictionEvent` once from distinct eligible episode R1 successes, never global `coldRecallsPassed`. Defer while the learner needs help. Keep prop and verbal cue together. A single repeated phrase cannot satisfy a two-target requirement.
- First measure existing server voice-activity intervals and tutor generation time alongside local timing. Server `TurnComplete` is not playback drain. Estimate learner speech from existing local speech decisions excluding pre-roll and hangover, and tutor playback from rendered frames excluding flushed audio. Use a monotonic clock for intervals and wall time for persistence. Mark overlapping speech, reconnects, muted periods, missing timing and gate-disabled calls explicitly. No I/O, logging or new per-frame allocation on capture.
- Compare both clocks on speaker and Bluetooth before using the local interval for grading. Exclude unreliable onsets. Keep steering on server `TurnComplete` regardless of playback timing. Report learner speech divided by combined speech duration, with no value for an empty denominator. Keep a separate legacy measure during comparison.
- If the learner has under 40% of speech after three completed exchanges, ask for a short response combining known chunks instead of another yes/no question. Fold that guidance into the next eligible note, at most once per three exchanges while below target. Do not shorten Stage 0 thinking time, interrupt speech or force longer answers after a help request.

**Tests:** fake-clock boundaries at 44,999/45,000 ms, R1 without an intervening turn, R2 without recombination, early exit, missed windows, two retries, ignored unlock and repeated callback. Update Session 24's 30-second unlock expectation while preserving its synonym regression. Cover interrupted playback, queued audio, focus loss, disabled gate, reconnection and no double-counted speech.

## 4. Separate pitch coaching from pronunciation judgments

**Files:** `PitchContourAnalyzer`, `AcousticModels`, `TurnRecordingRingBuffer`, `ReplayFixCoordinator`, `ReplayFixCard`, `scripts/audit_last_call.py`.

1. Use one comparison path for initial and retry recordings. Require isolated, comparable speech. Keep omitted-syllable clips available for listening, but do not compare a shorter phrase to the full reference as a tone error. Preserve symmetric normalization, octave filtering and per-voice reference grouping. Never pool different reference voices.
2. Report shape distance, optional register shift, calibration source, usable clip count per speaker, voiced frames, span-floor use and reason for abstention. Keep the present 0.65 shape and 0.90 absolute register thresholds as comparison baselines. Do not encode unavailable height as zero. Session 29 used only two selected clips per side. That does not validate speaker-wide bounds.
3. Show separate results for insufficient evidence, shape mismatch, close shape with uncertain height, close shape with a height difference, and agreement on both. Treat register-only disagreement as coaching, not a categorical pronunciation failure. Do not claim syllable-level diagnosis from whole-phrase alignment. Keep one actionable cue at a time and allow the learner to move on.
4. Associate results with the latest recording, including retries made before native audio arrives. Never display an old curve for an unscorable new clip. Count a repair once per session and item only after a measurable mismatch followed by a reliable match. A match, miss, match sequence must not increment twice. Handle missing references, cancellation and rapid retries without stale updates.
5. Validate with synthetic curves and consented, independently labeled examples. Include level versus falling tones, correct shapes in different registers, sandhi, neutral endings, low voicing, fry, brief clips and multiple voices. Compare existing and proposed decisions on the same examples. Report false rejections, false acceptances and abstentions separately by voice and calibration mode. Keep evaluation clips out of production storage and logs. If labels are unavailable, keep height advisory and make no accuracy claim.

**Tests:** extend `PitchContourAnalyzerTest`, `TurnRecordingRingBufferTest` and `ReplayFixCoordinatorTest`. Check the first two `为什么` retry measurements as decision inputs, not fabricated audio. Preserve clear level-versus-falling discrimination and the successful `你还好吗` retry. Verify text feedback, playback, retry and accessible controls on the Pixel.

## 5. Delivery and acceptance

Deliver sections 1 through 4 as independently reviewable changes. Establish the baseline before changing prompts. Compare timing in diagnostics before switching grading clocks. Keep pitch threshold changes separate from retry correctness. Update the blueprint and agent guide with accepted runtime and port changes, not proposed ones.

Run the named JVM tests and their affected callers for each change. Include `SpokenFsrsSchedulerTest`, `MandarinPhoneticsEngineTest` and `AdaptiveSilenceGateTest` where applicable. Use fake ports, deterministic clocks and no network in unit tests. Test the Python report against temporary old/new SQLite fixtures and mixed-session logs. Before installing the combined build, run `make check`, then `make dev-install`. Preserve the learner's existing device history. Run `make audit-call` after each call and again after retries while logs are available.

| Device exercise | Acceptance evidence |
| --- | --- |
| Repeat Episode 3 three times at Stage 0, including one screen-off run. Ask for help, switch to coffee, then return to the lesson. | No off-topic unlocks or credited echoes. Offer at least one answer-free opportunity per target in a full call. Inspect any missed opportunity. No repeated unexplained turn following a clarification request. |
| Run a five-minute episode with genuinely new items, then repeat after at least 16 hours. Use a hint, pause over three seconds and try an intentional omission while the item is active. | At most four new Mandarin chunks, at least 45 seconds apart. Aim for 3:1 retrieval to introduction only with introductions. No assisted or slow graduation. Compare what was said with the transcript and verdict. If ASR restores a dropped syllable, record the blind spot rather than claiming detection. |
| Compare speaker and Bluetooth, include a barge-in and an audio-focus interruption. | Target at least 40% learner speech across representative full calls. Report per-call results and timing exclusions. No dropped frames, playback underruns, skipped-frame events or audible Director instructions. Missing telemetry is not a pass. |
| Retry `为什么` and `你还好吗`, then compare a deliberate level/falling contrast. | Correct clip and reference, no stale result, no duplicate repair, no register-only failure. Record the learner's judgment separately from the algorithm's output. |

Review the transcript alongside the counts. Ask whether the learner understood the question, had time to answer and found the retry cue useful. Do not optimize the score by suppressing Mandarin, teaching fewer targets than planned or counting echoes. If a change regresses call reliability, revert that behavior independently and retain backward-compatible readers and learner history.
