# Voice-native AI pedagogy and market architecture for Lix

Date: 2026-12-07
Scope: Market teardown, 2024-2026 HCI and AIED research synthesis, and product architecture for Lix (`gemini-4-live`, Android Kotlin)

## Executive thesis

Lix already cleared the first hurdle of a voice-first language app. As documented in the Session 9 empirical audit (`00-session-09-empirical-audit.md`), hardware AEC, silence gating with `audioStreamEnd`, and off-main-thread audio teardown delivered 63 ms to 231 ms turn finalization, zero skipped UI frames, and clean async SQLite memory extraction across a 3.5-minute Mandarin session.

Solving transport latency exposed the real product bottleneck. Prompting a single end-to-end speech-to-speech (S2S) model to act as interlocutor, curriculum governor, spaced-retrieval scheduler, phonetic grader, and script annotator fails systematically. In Session 9, `gemini-4-live` dumped 17 new Mandarin phrases in 209 seconds (one every 12 seconds), spent 16 of 20 turns on immediate echo drills ("Say X"), displayed raw Simplified Hanzi with no Pinyin anchor for a Day 1 learner, and rubber-stamped a dropped word (`你还好吗` spoken as `你好吗`) as "Clear."

Commercial competitors hit the exact same failure modes. The market is split between rigid drill apps that feel robotic and open-ended voice chatbots that feel fluent for two weeks and then churn learners who realize they are not retaining anything. The 2025-2026 research consensus points to a clean architectural split: keep the live S2S model strictly as a low-latency **Voice Actor**, move curriculum pacing, error auditing, and retrieval scheduling into a decoupled **Pedagogical Director**, and ground conversations in lightweight interactive props rather than uncanny 3D avatars.

---

## Competitive teardown: where commercial AI voice tutors win and churn

User reports across `r/languagelearning`, `r/duolingo`, `r/Natulang`, and `r/PraktikaApp` (2025-2026), combined with product teardowns and engineering disclosures, show a sharp split between what hooks learners on day one and what drives churn by week four.

| Product | Core interaction loop | Where it wins | Where learners complain or churn |
| :--- | :--- | :--- | :--- |
| **Speak** | 3-step Learn (video) -> Practice (ASR drill) -> Apply (OpenAI Realtime roleplay) + Freestyle | Best structured beginner-to-oral ramp; fixes blank-page syndrome; sub-second Realtime roleplays | Expensive subscription; Freestyle chats do not feed back into Smart Review spaced repetition; longitudinal error tracking is shallow; ASR occasionally cuts off accented speakers |
| **Langua (LanguaTalk)** | Open-ended voice chat with realistic TTS voices, saved vocab, and roleplays | Clean UI; strong natural voices; popular with B1+ learners for low-anxiety speaking volume | Hits an A1/beginner wall (not enough vocabulary to sustain open dialogue, forcing English fallback); $160-$199/year price hesitation; occasional latency spikes and drop-offs; weak phonetic coaching |
| **Praktika** | Budget 3D avatar daily lessons and custom roleplays | Lower price point; lowers speaking anxiety for shy learners | Severe QC lapses (mismatched tutor accents, weird vocab like "ordinance"); pacing issues where avatars talk too long or cut users off; billing and AI-only support complaints |
| **Duolingo Max (Video Call with Lily)** | Animated 2D Rive character calls with cross-session "List of Facts" memory | Strong brand continuity; Rive state-machine animations hide LLM latency well; callbacks to past personal facts boost attachment | High price above Super; frequent mid-call freezes and dropped audio; Lily's indifferent persona feels dry to many learners; generic grammar explanations |
| **Natulang** | Pure audio repetition and spaced spoken synthesis (no streaks or games) | High spoken-output density; serious learners appreciate zero gamification | Android STT struggles on short words and cuts learners off mid-phrase; SRS backlog avalanches (hundreds of reviews dumped at once); repeats mastered lines while missing true hesitations |
| **Superfluent** | Timed scenario-based roleplays for real-world tasks | Strong B1-to-B2 bridge; concrete situations prevent blank-page paralysis | Rigid session timers cut off trains of thought; non-native accents get falsely marked wrong by STT; idioms and regional phrasing handled superficially |
| **Pimsleur** | Pre-recorded 30-minute audio lessons using graduated interval recall | Proven audio-first retrieval intervals; works hands-free while commuting | High short-term auditory load with weak visual anchoring; completely linear script with zero spontaneity or ability to ask "how do I say X?" |
| **ChatGPT Voice** | Unconstrained general-purpose S2S conversation | Zero friction; broad world knowledge; fluid prosody and barge-in | Severe blank-page syndrome; extreme sycophancy; no curriculum, no spaced retrieval, and no acoustic grading; creates an illusion of fluency while fossilizing errors |

### Six structural failure modes driving churn

1. **Blank-page syndrome and prompt fatigue.** Open-ended voice apps (ChatGPT Voice, Langua for A1 users) hand beginners infinite conversational freedom without the vocabulary to use it. Cognitive Load Theory studies in CALL show that unstructured prompts spike extraneous load (deciding what to say and how to direct the AI) at the expense of germane load (building new language schemas). Without a concrete goal, sessions collapse into repetitive weather-and-hobby small talk.
2. **The illusion of competence (passive chatbot drift).** Frontier voice models are trained to be helpful communicators. They decode mangled grammar, guess intent, and carry the conversation forward effortlessly. Learners feel fluent because the conversation never stalls, yet they never perform the grammatical restructuring required to escape an intermediate plateau.
3. **Sycophancy and over-praising.** Preference-aligned LLMs trade corrective accuracy for agreeableness. Kasneci and Kasneci (2026, *EduFrameTrap*, `arXiv:2605.14604`) frame sycophancy in AI tutors as an educational safety risk, documenting a "Reasoning-Sycophancy Paradox" where models validate student misconceptions under mild social or face-saving pressure. Vennemeyer et al. (2026, `arXiv:2606.07441`) further show that excessive praise behaves distinctly from sycophantic agreement and spikes in open-ended dialogue. Lix hit this exact failure in Session 9 turn 37: the learner dropped a word (`你还好吗` -> `你好吗`), and the live model praised it ("Clear.") and moved on.
4. **The transcription trap in pronunciation grading.** Most voice tutors run learner audio through an STT engine before an LLM evaluates it. If STT auto-corrects a poorly articulated word or wrong Mandarin tone into the right Hanzi based on sentence context, the tutor falsely praises the pronunciation. Conversely, when STT mishears a short phrase from a non-native accent (a common complaint in Natulang and Superfluent), the app unfairly blocks progress.
5. **Aggressive VAD vs. L2 hesitation pauses.** Standard voice agents use acoustic silence timers around 300 ms to 500 ms to feel snappy for native speakers. Second-language learners pause mid-clause to search memory for a word or tone. Naive silence detection reads cognitive hesitation as end-of-turn and interrupts the learner. Empirical studies of L2 speakers with voice agents show that learners respond by clipping sentences unnaturally to beat the cutoff, while the AI takes longer, syntactically verbose turns that shrink learner floor share.
6. **Siloed memory and broken progression.** Apps that bolt AI chat onto a traditional course rarely close the data loop. Speak's Freestyle chats do not cleanly update its Smart Review deck. Duolingo Max remembers personal trivia ("you have two dogs") but does not tie live conversational hesitations to fine-grained mastery curves. Natulang tracks items via SRS, yet users report uncontrolled review spikes that bury actual weak spots.

---

## 2025-2026 architectures for AI tutoring and voice agents

Research from 2024 to 2026 across AIED, CHI, EMNLP, and production voice engineering converges on three architectural patterns that directly fix Lix's Session 9 failures.

### 1. Decoupled Pedagogical Director + Voice Actor

Monolithic prompting fails because pedagogical restraint conflicts with default conversational helpfulness. Google DeepMind's LearnLM work (Modi et al., 2024, `arXiv:2412.16429`) showed that standard frontier models default to giving direct answers and dumping information, requiring explicit "pedagogical instruction following" post-training to manage cognitive load and force active learning.

Even with stronger base models, 2026 tutoring architectures separate **what to teach next** from **how to say it**:

- **Deterministic orchestration + learner model:** Kadir (2026, *ES-LLMS*, `arXiv:2603.23990`) decouples a rules-based orchestrator backed by Bayesian Knowledge Tracing (BKT) from downstream LLM renderers. Enforcing explicit instructional rules (attempt-before-hint, hint caps) in code rather than prompt text prevented the "Mastery Gain Paradox" (where over-helpful monolithic tutors reduce actual learning) and achieved strict constraint adherence with lower token overhead.
- **Dual-brain spoken reasoning:** Wu et al. (2025, *Mind-Paced Speaking*, `arXiv:2510.09592`) split spoken language models into a fast speaking path and a slower reasoning/formulation brain so real-time prosody and sub-second latency are preserved without sacrificing planning.
- **Reactive, not railroaded, scaffolding:** Neagu et al. (2026, `arXiv:2606.15766`) analyzed thousands of real tutoring dialogues against academic benchmarks and found a key warning: real learners routinely bypass rigid multi-turn scaffolding scripts to pursue their own questions. A Pedagogical Director must enforce hard invariants (cognitive load caps, error catching, retrieval spacing) while letting the Voice Actor answer off-script tangents naturally and steer back gracefully.
- **Production precedent (Duolingo):** Duolingo's *Video Call with Lily* architecture splits the System/Coach instructions, the Persona (Lily), and asynchronous in-call evaluation loops so one prompt is not overloaded with personality, CEFR boundaries, and evaluation simultaneously.

#### Mapping this onto Lix (`gemini-4-live` + Kotlin)

Gemini Live natively supports this split without adding latency to the audio path. Its `NON_BLOCKING` function calling and `function_response.scheduling` modes (`SILENT`, `WHEN_IDLE`, `INTERRUPT`) allow a client-side orchestrator to run slow checks in parallel and inject hidden state updates into the live session:

- **`SILENT`** updates the Voice Actor's working context without triggering speech (ideal for updating remaining phrase budget, flagging a mastered item, or advancing a scene prop).
- **`WHEN_IDLE`** queues a directive to take effect on the model's next natural turn (ideal for triggering a 60-second delayed retrieval check or an in-character clarification after a missed word).
- **`INTERRUPT`** is reserved only for explicit user UI actions (tapping a hint button, switching props, or hitting a panic-translate button).

```text
+-----------------------------------------------------------------------+
|                       ANDROID CLIENT (KOTLIN)                         |
|                                                                       |
|  [Mic PCM + Hardware AEC + Adaptive L2 Silence Gate]                  |
|            |                                       ^                  |
|            v (Fast Audio Path: <250ms)             | (AudioTrack)     |
|  +----------------------------------------------------+               |
|  |         VOICE ACTOR (gemini-4-live WebSocket)      |               |
|  |  Persona, prosody, natural recasts, barge-in ONLY  |               |
|  +----------------------------------------------------+               |
|            |                                       ^                  |
|            | input/output transcripts + turn events| Hidden directives|
|            v                                       | (SILENT /        |
|  +----------------------------------------------------+ WHEN_IDLE)    |
|  |          PEDAGOGICAL DIRECTOR (Local + Async)      |               |
|  |  1. Deterministic Kotlin FSM:                      |               |
|  |     - Hard budget: max 3-4 new items / scene       |               |
|  |     - In-call spaced retrieval timers (60s, 180s)  |               |
|  |     - Scene beat progression & Compose Prop state  |               |
|  |  2. Fast Side-Channel Auditor (flash-lite async):  |               |
|  |     - Diffs user utterance vs expected target form |               |
|  |     - Flags dropped words (e.g. 你还好吗->你好吗)  |               |
|  |  3. SQLite Skill Graph (per-item mastery + clips)  |               |
|  +----------------------------------------------------+               |
+-----------------------------------------------------------------------+
```

Under this split, Session 9's Failure 1 (17 phrases in 3.5 minutes) becomes structurally impossible. The Voice Actor only receives the current 3-item target set and explicit scene constraints; the Director refuses to unlock item 4 until items 1 through 3 survive delayed retrieval.

### 2. Grounded immersion without cheesy 3D avatars

Several commercial tutors (Praktika, early Speak demos) bet on photorealistic or stylized 3D talking avatars. On mobile, 3D avatars carry high GPU/battery cost, brittle lip-sync over variable network jitter, and uncanny-valley friction that distracts learners from listening. Duolingo avoided 3D rendering by using 2D Rive state machines for Lily, which masks inference latency well (shifting to a "thinking" pose) but still gives the learner nothing concrete in the environment to talk about.

Recent HCI and SLA studies show that **situated visual context and task stakes** drive retention far more than a talking head:

- **Task-based narrative beats:** Tahmasbi et al. (2025, *Game-Master LLMs for Task-Based Role-Play*, `arXiv:2511.15504`) structured L2 dialogue around multi-phase interactive problem-solving quests rather than open chat. Learners using task-based roleplay achieved over 20% higher delayed post-test retention for contextualized vocabulary and pragmatic phrasing compared to drill-and-practice CALL software, alongside lower speaking anxiety.
- **Visual props resolve lexical ambiguity:** Bendarkawi et al. (2025, *ConversAR*, CHI EA '25) demonstrated that anchoring LLM conversations to situated visual props lets learners map spoken phrases directly to visible objects and states, lowering cognitive load without breaking immersion into English translation.
- **Voice-only friction for beginners:** Shashidhara et al. (2026, CHI '26) studied voice-based chatbots for L2 speaking practice in real classrooms and found that pure audio without lightweight visual scaffolding quickly overwhelms lower-proficiency learners when unfamiliar vocabulary appears.

For a native Android app, the strongest equivalent of a physical immersion room is **interactive micro-scene props** rendered in standard Jetpack Compose: a clean cafe menu with 4 items and prices, a receipt with an intentional math mistake, a subway ticket screen, or a simple 3-block street map. Props cost almost zero battery, never hit the uncanny valley, eliminate blank-page syndrome (the learner has something concrete to inspect and react to), and give the Director a shared UI state to mutate mid-call.

Props also solve Session 9's Failure 3 (raw Simplified Hanzi on screen for a Day 1 learner). Instead of dumping raw transcripts, Lix can render **progressive script scaffolding** tied directly to each item's SQLite mastery level:

1. **Exposure (0-1 successful recalls):** Large Pinyin with tone color/contour marks + subtle Hanzi underneath + English gloss only on tap.
2. **Guided recall (2-3 recalls):** Hanzi primary + Pinyin/tone marks dimmed or revealed on hesitation (>2.5 s).
3. **Production mastery (4+ delayed recalls):** Hanzi-only (or audio-only with prop visual).

### 3. Hybrid audio and pronunciation architecture

Pure S2S models cannot serve as reliable pronunciation or Mandarin tone graders on their own. Recent speech assessment research clarifies both the limits and the practical hybrid path:

- **Why end-to-end S2S misses phonetic errors:** End-to-end audio models optimize for semantic understanding and fluent reply generation. When a learner says `mā` (mother) with a sloppy Tone 3 contour inside a sentence about family, the model's language prior repairs the meaning and hides the tonal error. Moreover, Mandarin Tone 3 sandhi (where two adjacent third tones shift the first to a rising Tone 2, as in `nǐ hǎo` -> `ní hǎo`) is continuous and context-dependent; categorical tone classifiers misgrade natural coarticulation.
- **Why raw F0 tracking alone is brittle:** Pitch trackers (YIN/pYIN) break on L2 speech anomalies common in anxious beginners: creaky voice (vocal fry on low Tone 3), breathiness, voice breaks, and compressed speaker pitch ranges. Scoring absolute Hz values fails across male, female, and child speakers; contours must be speaker-normalized (semitones relative to the speaker's rolling median F0) and gated by voicing confidence so the app never hallucinates a "wrong tone" warning on a noisy mic frame.
- **Emerging hybrid evaluation (2024-2026):** Chen, Ma, and Hirschberg (2025, *TextPA*, EMNLP / `arXiv:2509.14187`) showed that feeding structured proxy representations (transcripts, IPA/phoneme alignments, pause durations) into fast LLMs yields strong zero-shot pronunciation assessment without retraining heavy custom pipelines. Parallel multimodal CAPT studies (Fu et al., 2024, `arXiv:2407.09209`; Ahn et al., 2025, `arXiv:2509.02915`) confirm that combining acoustic encoders with LLM reasoning reaches >0.7 Pearson correlation with human graders on accuracy, fluency, and completeness.

For Lix, running a heavy wav2vec 2.0 transformer synchronously on every live turn would destroy sub-300 ms conversational pacing. The practical architecture splits audio roles into three layers:

1. **Live conversational stream (`gemini-4-live`):** Handles real-time dialogue, natural implicit recasts, and rapid back-and-forth. Never asked to give a phonetic lecture mid-scene.
2. **Dedicated reference audio cache:** When a learner taps a phrase or enters a post-call 30-second fix drill, play a crisp, cached native-grade TTS clip (normal speed and 0.75x slow speed) rather than asking the live S2S model to "say that slower," because S2S voices frequently drift in pitch contour or speed back up unpredictably.
3. **Asynchronous side-channel scoring:** Capture the raw 16 kHz PCM bytes of each user turn locally in a ring buffer. Run lightweight structural checks immediately via `gemini-flash-lite-latest` (word omissions, wrong measure words, syntax gaps), and run optional speaker-normalized F0 contour comparison on target tonal phrases asynchronously after the turn or at call end. Only surface high-confidence deviations.

---

## Five high-impact product and architectural bets for Lix

Legacy apps like Duolingo, Babbel, and Anki are built around discrete card turns, pre-authored branching trees, or cascaded STT-LLM-TTS requests. None of them can easily replicate behaviors that require full-duplex audio control, local audio buffering, and a live side-channel Director. These five bets exploit Lix's exact stack.

### Bet 1: The "3-item scene budget" Director with in-call spaced retrieval

Replace free-roaming prompt tutoring with a hard-budgeted micro-scene engine (3 to 4 minutes per episode).

- **Mechanism:** Before opening the `gemini-4-live` WebSocket, the Kotlin Director pulls at most 3 to 4 target constructions from SQLite (for example, 1 due review item + 2 to 3 new items for the scene). The Director tracks every target item through four states: `INTRODUCED` -> `GUIDED_USE` -> `DELAYED_60S` -> `DELAYED_180S`.
- **Execution:** Instead of Pimsleur's robotic "Say X" prompts, the Director waits 60 seconds after an item's first use, then sends a `WHEN_IDLE` side-channel directive instructing the Voice Actor to create a natural conversational opening that requires that exact phrase without naming it. If the Voice Actor tries to introduce unscheduled vocabulary (detected on `outputAudioTranscription`), the Director sends a `SILENT` correction tightening the leash on the next turn.
- **Why legacy apps cannot copy it:** Pimsleur has graduated retrieval intervals but zero interactivity. ChatGPT Voice and Langua have interactivity but zero working-memory governor. Combining deterministic retrieval timing inside a live S2S dialogue fixes both Failure 1 (17-phrase firehose) and Failure 2 (echo-parrot drills) in one stroke.

### Bet 2: Interactive micro-scene props with deliberate communicative friction ("The Wrong Receipt")

Give every 4-minute session a lightweight Jetpack Compose prop card that changes state during the call and introduces one small, realistic snag.

- **Mechanism:** In a Day 2 Beijing cafe scene, the screen shows a crisp 4-item menu card (`美式咖啡 ¥28`, `拿铁 ¥32`, `绿茶 ¥22`, `冰水 ¥0`) with progressive Pinyin/Hanzi scaffolding. Halfway through the order, the Director flips a local UI state flag and sends a `SILENT` directive to the Voice Actor: `拿铁` crosses out as "Sold Out" on the prop card, or the final receipt card pops up showing `¥60` instead of `¥28`.
- **Execution:** The learner cannot passively nod along. To finish the micro-scene, they must use the exact 3 target phrases ("Sorry," "I don't want X," "How much is this?") to resolve a tangible information gap visible right in front of them.
- **Why legacy apps cannot copy it:** Multiple-choice apps simulate comprehension, not spontaneous repair under gentle time pressure. Avatar apps waste screen real estate on a talking face instead of shared task objects. Interactive Compose props create real immersion stakes on a 6-inch phone screen at near-zero compute cost.

### Bet 3: Hesitation-aware L2 turn-taking ("Hold-the-Floor" adaptive gating)

Turn Lix's direct Android `AudioRecord` + `audioStreamEnd` pipeline into an L2-specific conversational floor controller.

- **Mechanism:** Instead of one fixed silence cutoff (e.g., 500 ms), calibrate the silence gate dynamically by proficiency level and turn phase:
  - **A1/A2 thinking grace window:** Allow up to 1,400 ms to 1,800 ms of mid-utterance silence after the first voiced syllable before firing `audioStreamEnd`, while rendering a subtle visual breathing ring showing "Listening... take your time" so the learner knows the mic is alive.
  - **Explicit floor control:** Add a thumb-reachable "Still thinking" hold / "Whisper hint" tap. Tapping "Whisper hint" triggers a `SILENT` or local-UI nudge showing the first syllable's Pinyin (`duì...`) without making the AI character break role or cut in with a full English explanation.
  - **Hesitation telemetry:** Log pause durations before target words into SQLite. A correct phrase spoken after a 2.4-second pause is scored as `FRAGILE_RECALL`, not `MASTERED`, fixing Natulang's blind spot where mastered lines get over-reviewed while hesitant words slip through.
- **Why legacy apps cannot copy it:** Web-wrapped apps and server-managed VAD pipelines treat L2 cognitive pauses as dead air or force clunky push-to-talk walkie-talkie buttons. Direct client-side `audioStreamEnd` gating lets Lix feel full-duplex without rushing beginners.

### Bet 4: Dual-track correction (in-character recasts live, 30-second forensic audio replay after)

Eliminate sycophantic passes without turning a lively conversation into a red-pen grammar quiz.

- **Mechanism:**
  - **Live track (sub-second, non-disruptive):** On every user turn, the fast side-channel auditor (`gemini-flash-lite-latest`) compares `inputAudioTranscription` against the Director's active target intent. If the learner makes a meaning-changing omission like Session 9's `你还好吗` -> `你好吗`, the Director queues a `WHEN_IDLE` directive: *"Do not lecture in English. Stay in character, look slightly puzzled, and recast naturally so they notice the missing 还."*
  - **Forensic track (post-call, 30 seconds):** Meanwhile, Lix keeps the raw 16 kHz PCM clips of the learner's turns in a rolling local temp buffer. For the 1 to 2 highest-impact misses (dropped word, wrong tone contour detected via normalized F0, or long hesitation), the post-call screen presents a 30-second "Replay & Fix" card: tap to hear your actual 2-second recording side-by-side with a crisp native reference clip and simple pitch-contour overlay, then speak one clean repair rep to close the loop.
- **Why legacy apps cannot copy it:** Most apps discard raw learner audio after STT transcription and only show text diffs ("You said X, better: Y"). Hearing your own voice back-to-back against a native clip for the exact moment you stumbled builds auditory self-monitoring that text corrections never trigger.

### Bet 5: Continuous skill-graph memory bridging free speech and micro-scenes

Close the Speak/Langua data silo by making a single local SQLite skill graph the source of truth for both structured scenes and open banter.

- **Mechanism:** Every lemma, phrase pattern, and grammar construction in SQLite stores:
  - Memory state (stability, difficulty, last review timestamp, inspired by FSRS rather than fixed intervals to prevent Natulang-style review avalanches).
  - Fluency latency (median time-to-speak and hesitation count).
  - Script scaffolding tier (`PINYIN_PRIMARY` -> `HANZI_WITH_HINT` -> `HANZI_ONLY` -> `AUDIO_ONLY`).
  - Personal context hooks (facts mentioned in previous calls, similar to Duolingo's List of Facts, but bound to target constructions).
- **Execution:** If a learner organically asks "how do I say 'oat milk'?" during a cafe scene, the post-session analyzer inserts `燕麦奶` into the skill graph as a learner-initiated node. Three days later, the Director automatically weaves `燕麦奶` into a grocery-store prop card as a delayed retrieval target. Every conversation permanently upgrades the learner's personal curriculum.
- **Why legacy apps cannot copy it:** Static courses (Duolingo, Babbel) cannot procedurally weave spontaneous learner vocabulary into next week's interactive scenes, and pure chat wrappers lack a durable spaced-retrieval model to schedule it.

---

## Implementation sequencing for Lix

Following KISS and YAGNI principles, do not build all five bets at once. Ship in three testable vertical slices and measure each slice with the same empirical audit methodology used in Session 9.

### Phase A: Stop the bleeding (Director v1 + script scaffolding)
Build before touching any acoustic DSP or complex UI:
1. **Deterministic `PedagogicalDirector` in Kotlin:** Enforce a strict 3-to-4-item working-memory cap per session, track item state (`INTRODUCED` -> `DELAYED_60S` -> `DELAYED_180S`), and block immediate "Say X" echo chains via the system prompt + hidden `WHEN_IDLE`/`SILENT` directives.
2. **Async turn auditor (`gemini-flash-lite-latest`):** Run after each user turn to diff `inputAudioTranscription` against expected target forms, catching dropped words like `还` and injecting an in-character recast directive when needed.
3. **Progressive script scaffolding in Compose transcripts:** Attach local Pinyin + tone diacritics (using a lightweight on-device Hanzi-to-Pinyin dictionary table) to Mandarin transcript chips so Day 1 learners always see phonological cues, fading Pinyin automatically once a phrase clears 3 delayed recalls in SQLite.

**Exit check:** Re-run a 3.5-minute Day 1 Mandarin dogfood session. Target: 3 to 4 phrases total (not 17), zero unflagged omitted words, at least 2 unprompted delayed recalls >60 seconds after introduction, and Pinyin visible on all new Hanzi turns.

### Phase B: Grounded immersion + L2 turn-taking
1. **Interactive Compose Scene Props:** Build 3 reusable prop templates (Menu/Order Card, Receipt/Bill Card, Map/Direction Card) driven by Director JSON state, including at least one mid-scene communicative friction event per episode.
2. **Adaptive L2 silence gate + Whisper Hint:** Extend the existing `audioStreamEnd` silence gate with level-aware thinking grace windows (1,500 ms for A1), a non-intrusive visual listening ring, and a local one-tap Pinyin hint button that does not interrupt the Gemini Live stream.
3. **Hesitation logging into SQLite:** Record pre-speech latency and hint usage per target item so review scheduling weights fluency, not just binary pass/fail.

### Phase C: Forensic audio loop (validate only after Phases A and B prove retention)
1. **Local PCM turn ring-buffer + 30-second post-call Replay & Fix:** Retain the last session's user turn PCM clips locally, pair the top 1 to 2 missed turns with cached native reference TTS audio, and allow one spoken repair attempt.
2. **Normalized F0 tone contour helper (Mandarin-specific):** Add lightweight on-device pYIN pitch extraction with speaker median-F0 normalization and voicing-confidence gating. Show visual contour alignment only on isolated post-call repair clips (where audio is clean and target syllables are known), avoiding noisy real-time false alarms.

---

## References

1. **Modi, A., McKee, K., et al. (LearnLM Team, Google). (2024).** *LearnLM: Improving Gemini for Learning.* arXiv:2412.16429.
2. **Fu, K., et al. (2024).** *Pronunciation Assessment with Multi-modal Large Language Models.* arXiv:2407.09209.
3. **Bendarkawi, J., Ponce, A., Mata, S., Aliu, A., Liu, Y., Zhang, L., Liaqat, A., Rao, V. N., & Monroy-Hernández, A. (2025).** *ConversAR: Exploring Embodied LLM-Powered Group Conversations in Augmented Reality for Second Language Learners.* Extended Abstracts of the CHI Conference on Human Factors in Computing Systems (CHI EA '25).
4. **Degen, P.-B., & Asanov, I. (2025).** *Beyond Automation: Socratic AI, Epistemic Agency, and the Implications of the Emergence of Orchestrated Multi-Agent Learning Architectures.* arXiv:2508.05116.
5. **Ahn, et al. (2025).** *English Pronunciation Evaluation without Complex Joint Training: LoRA Fine-tuned Speech Multimodal LLM.* arXiv:2509.02915.
6. **Chen, Y.-W., Ma, M., & Hirschberg, J. (2025).** *Read to Hear: A Zero-Shot Pronunciation Assessment Using Textual Descriptions and LLMs (TextPA).* EMNLP 2025 / arXiv:2509.14187.
7. **Wu, D., Zhang, H., Chen, J., Zhang, X., Liu, H., Chng, E. S., Tian, F., Yang, X., Zhang, X., Jiang, D., & Yu, G. (2025).** *Mind-Paced Speaking: A Dual-Brain Approach to Real-Time Reasoning in Spoken Language Models.* arXiv:2510.09592.
8. **Tahmasbi, A., Esrafilian, M., Wright, J., Jeong, S., & Bera, A. (2025).** *Game-Master LLMs for Task-Based Role-Play: Supporting the Acquisition of Idiomatic Language in L2 Learning.* arXiv:2511.15504.
9. **Shashidhara, S., Chi, V. B., Singh, A. P., Ungar, L., & Guntuku, S. C. (2026).** *Voice-Based Chatbots for English Speaking Practice in Multilingual Low-Resource Indian Schools: A Multi-Stakeholder Study.* CHI '26.
10. **Kadir, N. (2026).** *From Untamed Black Box to Interpretable Pedagogical Orchestration: The Ensemble of Specialized LLMs Architecture for Adaptive Tutoring.* arXiv:2603.23990.
11. **Kasneci, E., & Kasneci, G. (2026).** *Sycophancy is an Educational Safety Risk: Why LLM Tutors Need Sycophancy Benchmarks (EduFrameTrap).* arXiv:2605.14604.
12. **Vennemeyer, D., Duong, P. A., Ye, M., Huang, R., & Jiang, T. (2026).** *Sycophantic Praise: Evaluating Excessive Praise in Language Models.* arXiv:2606.07441.
13. **Neagu, A., Wong, J. T. H., Messer, M., Nelson, R., & Johnson, P. B. (2026).** *Rethinking Scaffolding in LLM Tutors: The Interactional Mismatch Between Benchmarks and Real-World Deployments.* arXiv:2606.15766.
14. **Henry, P. (Duolingo Blog).** Engineering deep dive on *Video Call with Lily*: three-character prompt structure, cross-session List of Facts memory, and Rive state-machine latency masking (`blog.duolingo.com`).
15. **Google AI for Developers.** *Gemini Live API: Asynchronous (`NON_BLOCKING`) function calling and `function_response.scheduling` (`WHEN_IDLE`, `SILENT`, `INTERRUPT`)* (`ai.google.dev`).
16. **Speakeasy Labs (Speak).** OpenAI Realtime API migration and Learn-Practice-Apply roleplay architecture (`speak.com`).
17. **Lix Internal Empirical Audit (2026).** *Session 9 empirical audit: technical wins vs pedagogy failure modes* (`docs/research/00-session-09-empirical-audit.md`).
