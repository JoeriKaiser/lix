# Session 9 empirical audit: technical wins vs pedagogy failure modes

Date: 2026-12-07
Device: Pixel 10 Pro (`com.lix.app`, `gemini-4-live`, `speechConfig.languageCode = "cmn-CN"`, Day 1 Mandarin)
Duration: 209.65 seconds (3m 30s), 41 transcript entries

## 1. Technical systems verification (pass)

Session 9 validated the entire Phase 1-3 audio and persistence stack:

- **Turn finalization latency:** `realtimeInput.audioStreamEnd = true` triggered server `ACTIVITY_END` consistently in 63 ms to 231 ms across 20 user turns, with zero dead-air freezes.
- **UI responsiveness:** Zero `Choreographer` skipped frames during the call and on hang-up (down from 50-86 skipped frames prior to off-main-thread teardown).
- **Audio playback stability:** Only 1 `AudioTrack: restartIfDisabled` event across the entire 3.5-minute session (down from 12 per 2-minute session).
- **Async learner memory:** `GeminiPostSessionAnalyzer` completed cleanly via `gemini-flash-lite-latest`, extracting 17 Hanzi + Pinyin phrases, 2 struggle points, and a next scenario (`Ordering food and drinks at a cafe`) into SQLite without touching live call latency.

## 2. Observed pedagogy failure modes

Reading the 41-turn transcript reveals why the learner felt the session was harder to remember despite clean audio and natural pacing.

### Failure 1: Vocabulary firehose (17 new phrases in 209 seconds)
The tutor introduced roughly one new phrase every 12 seconds (`你好`, `谢谢`, `不客气`, `对不起`, `没关系`, `再见`, `你好吗`, `我很好，你呢`, `我也很好`, `你呢`, `我不好`, `为什么`, `因为`, `因为我累了`, `你还好吗`, `我还可以`, `你叫什么名字`).

- At turn 8, the tutor introduced `没关系`. At turn 9, the learner asked `"Can you repeat that?"`.
- At turn 14, only 25 seconds after introducing `对不起` and `没关系`, the tutor tested recall (`"imagine you made a mistake and say 'Sorry. It doesn't matter.'"`). At turn 15, the learner replied `"I don't remember."`

### Failure 2: Echo-parrot drills instead of active retrieval
16 of 20 tutor turns followed a mechanical immediate-imitation template (`"Say, X."` / `"Repeat that."` / `"Give that a try."`). Immediate phonological repetition stays in short-term working memory for roughly 15 to 20 seconds and does not build durable retrieval pathways.

### Failure 3: Unscaffolded Hanzi in live transcripts for a Day 1 learner
Enabling `speechConfig.languageCode = "cmn-CN"` switched Gemini Live's `outputAudioTranscription` from Pinyin to raw Simplified Hanzi (`对不起`, `没关系`, `因为我累了`). Without Pinyin or tone cues on screen, glancing at the transcript gave a Day 1 learner zero phonological anchor and added extraneous visual load instead of reinforcing spoken recall.

### Failure 4: Missed learner error (sycophantic / permissive pass)
- Turn 36 (Tutor): `"Now ask back, 'Are you okay?' which is 你还好吗？"`
- Turn 37 (User): `你好吗？` (dropped `还`, changing `"Are you okay?"` back to `"How are you?"`)
- Turn 38 (Tutor): `"Clear. Respond by saying 'I'm okay,' or 我还可以."`

The live S2S model rubber-stamped an omitted word and immediately piled on another new phrase.

### Failure 5: Phrasebook pacing instead of embodied immersion
No shared situation, narrative stakes, or combinatorial reuse. The tutor moved down a flat greeting checklist instead of keeping the learner inside one concrete micro-scene where 3 to 4 words get recombined across multiple genuine exchanges.

## 3. Core engineering conclusion

Prompting a single end-to-end voice model to simultaneously act as a friendly conversation partner, curriculum governor, spaced-retrieval scheduler, phonetic grader, and script annotator fails systematically. Release-grade spoken language acquisition requires separating the **real-time Voice Actor** from a deterministic / side-channel **Pedagogical Director** and pairing audio-first immersion with research-backed retrieval intervals and progressive script scaffolding.
