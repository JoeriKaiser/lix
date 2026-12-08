# Tonal phonetics, pitch-accent training, and script progression for Lix

Date: 2026-12-07
Context: Follow-up research to [00-session-09-empirical-audit.md](00-session-09-empirical-audit.md) (Pixel 10 Pro, Gemini 4 Live, `speechConfig.languageCode = "cmn-CN"`, Day 1 Mandarin)

## 1. Executive verdict on Session 9's open questions

Three concrete product questions surfaced during Session 9 live dogfooding. The empirical literature answers all three directly.

1. **Does showing raw Simplified Hanzi during Day 1 spoken practice hurt recall?** Yes. On Day 1, characters like `对不起`, `没关系`, and `因为我累了` carry zero phonological information for an alphabetic L1 reader. Looking at them drains visual working memory without anchoring syllable sounds or tones, which slows spoken recall (Sweller, 1988; Packard, 1990; Ye, 2013). At the same time, keeping always-on Pinyin visible during live listening creates a reading crutch that weakens independent listening recall (Diao, Chandler, & Sweller, 2007). The right Day 1 UI is audio-first with on-demand tap-to-peek tone-marked Pinyin plus an explicit pitch contour mark, delaying Hanzi display to post-turn review or a separate literacy track.
2. **Why did Gemini Live bleed an English accent during code-switching, and is one voice enough?** Multilingual speech-to-speech (S2S) models condition audio generation on the running bilingual context, so switching between English instructions and Mandarin phrases pulls English stress-timed prosody into the target syllables. Even with a clean single voice, learners need multiple native talkers over time to form speaker-independent tone categories (Wang, Spence, Jongman, & Sereno, 1999). Lix should decouple live bilingual tutoring from native reference playback, using a dedicated native TTS voice bank for model pronunciations, staged from single-talker blocked drills to multi-talker variety (Perrachione, Lee, Ha, & Wong, 2011).
3. **Can a conversational S2S model grade Mandarin tones or Japanese pitch accent strictly?** No. Conversational S2S models optimize for cooperative intent recovery. In Session 9 Turn 37, the learner dropped an entire character (`你好吗` instead of `你还好吗`), and Gemini Live praised it as `"Clear."` and moved on. Reliable tone and pitch-accent grading requires acoustic F0 extraction normalized to the speaker's vocal range, tone-sandhi pre-processing, and forced-alignment phoneme/omission scoring outside the live S2S dialogue loop.

---

## 2. Script and orthography effects on early spoken learning

### 2.1 Cognitive load theory and the L2 caption paradox

Under Cognitive Load Theory (Sweller, 1988), working memory has strict limits across auditory and visual channels. Standard multimedia design warns against identical spoken and written text (the Redundancy Principle), yet second-language (L2) research reveals a sharper boundary condition.

- **Immediate comprehension improves with transparent text.** Mayer, Lee, and Peebles (2014) and Lee and Mayer (2018) showed that for L2 learners processing unfamiliar speech, same-language captions can act as a boundary exception to the Redundancy Principle. When speech segmentation is hard, synchronized readable text helps learners parse word boundaries and understand the message.
- **Listening automation and unassisted recall suffer if text stays always-on.** Diao, Chandler, and Sweller (2007) compared EFL learners trained with audio-only, full written scripts, and synchronized captions. Script and caption groups scored higher on the *immediate* passage, then performed *worse* than the audio-only group on a subsequent audio-only test. Always-on readable text shifts processing into the reading channel and starves auditory schema formation.

For Lix on Day 1 Mandarin, raw Simplified Hanzi delivers the worst of both worlds. Because the learner cannot decode Hanzi phonologically, it gives none of the word-segmentation help found by Lee and Mayer (2018). Because it still sits on screen as complex logographic glyphs during an active speaking turn, it imposes pure extraneous visual load while the learner tries to hold new syllable strings and pitch contours in working memory.

### 2.2 Orthographic interference in Mandarin and Japanese

Hayes-Harb and Barrios (2021) synthesized L2 orthography-phonology research into four moderating variables: **systematicity** (whether the script consistently encodes a contrast), **familiarity** (whether the learner knows the symbols from L1), **congruence** (whether L1 and L2 map those symbols to the same sounds), and **perceptibility** (whether the learner can hear the contrast independently).

Applying those four variables explains why Pinyin and Romaji are double-edged tools:

- **Pinyin helps encode lexical tone from Day 1.** Showalter and Hayes-Harb (2013) trained English speakers with zero Mandarin background on novel tonal words using Pinyin with tone diacritics versus unmarked Pinyin. The tone-marked group significantly outperformed the unmarked group on both word-meaning matching and sound-to-symbol recall. Even unfamiliar diacritics (`mā, má, mǎ, mà`) help adults bind pitch to lexical entries because the mapping is systematic and carries no conflicting English L1 habit.
- **Pinyin distorts segmental pronunciation where spelling hides acoustics or clashes with English.** Bassetti (2006, 2007) documented a persistent spelling-induced error in Mandarin learners. After an initial consonant, Pinyin omits the central vowel in three rimes: `/iou/` is spelled `-iu` (`diu, jiu, liu`), `/uei/` is spelled `-ui` (`dui, gui, tui`), and `/uən/` is spelled `-un` (`dun, gun, lun`), even though standalone syllables spell them out (`you, wei, wen`). In phoneme-counting tasks with beginners (Bassetti, 2006) and character reading-aloud tasks with intermediate and final-year learners (Bassetti, 2007), learners mentally dropped and physically failed to pronounce those omitted main vowels while producing them accurately in `you, wei, wen`. Separate incongruence traps hit English readers on unaspirated/aspirated voiceless stops (`b/p`, `d/t`, `g/k`) and palatal/retroflex initials (`q, x, zh, c`).
- **Japanese Romaji vs Hiragana and Kanji.** Romaji carries the same L1 congruence penalty as Pinyin: English readers map `u` to rounded `/u/` instead of compressed Japanese `/ɯ/`, `r` to an English approximant instead of the alveolar tap `/ɾ/`, and lose moraic timing (for example, treating double consonants or long vowels as English stress). Hiragana is a shallow, high-systematicity, unfamiliar syllabary (one symbol per mora), so moving learners onto Hiragana early clears out Romaji interference once the initial symbol-learning hump passes. Kanji sits at the opposite extreme: morphosyllabic characters with context-dependent *on'yomi* and *kun'yomi* readings provide no direct pronunciation cue on Day 1. Furigana (small kana ruby above Kanji) restores phonological access and aids lexical retention, yet permanent furigana invites learners to read only the ruby text and skip encoding the Kanji form itself.

### 2.3 Delayed character introduction and presentation order

Two separate research threads are often conflated in Mandarin app design. Keeping them separate avoids a major UX mistake.

1. **Curriculum timing for oral proficiency (Packard, 1990; Ye, 2013; Knell & West, 2017).** Packard (1990) tested a 3-week time lag before introducing Chinese characters in university Mandarin. Students in the delayed-character group achieved higher oral fluency and sound discrimination, and caught up in reading and writing later without a long-term literacy penalty. Ye (2013) reviewed delayed character instruction and noted that immediate logographic memorization spikes early cognitive load and learner attrition. Knell and West (2017) found that secondary students given immediate character instruction scored higher on end-of-year reading and writing tests, though subsequent re-analysis noted the immediate group simply logged more total instructional hours on characters. For a voice-first app whose primary Day 1 goal is spoken recall rather than handwriting, delaying Hanzi in the *live speaking view* aligns directly with Packard's oral-fluency advantage.
2. **Presentation order when teaching characters (Chung, 2002, 2007).** Chung tested how to present Hanzi, Pinyin, and English translations when the goal is *learning to read Chinese characters*. Presenting the Chinese character first, followed after a 5-second delay by Pinyin and English prompts, outperformed simultaneous presentation by preventing split-attention where learners stare only at the Latin text (Chung, 2002). Adding color-coded prompts further improved acquisition speed and 2-week retention (Chung, 2007).

The trap is copying Chung's character-first layout into a live speaking conversation. Chung's learners were memorizing character orthography. Lix's Day 1 learner is training auditory-motor recall of spoken phrases. Showing Hanzi first during live speech forces the learner to stare at opaque glyphs while trying to speak, directly causing the friction observed in Session 9.

### 2.4 Evidence-based visual transcript progression for Lix

One counterintuitive finding deserves emphasis before designing the UI: **do not assume tone-colored Pinyin is the best visual cue.** Godfroid, Lin, and Ryu (2017) compared five multimodal tone-training formats for novice English learners of Mandarin over three weeks: tone numbers (`1-4`), pitch contour graphics, arbitrary color-coding, color + number, and color + pitch contour. All five formats worked, yet **explicit structural cues (pitch contours and tone numbers) outperformed color coding alone**, and **stacking two visual cues (such as color + pitch contour) yielded zero additive gain over a single clear cue** due to visual redundancy.

Color can still act as a subtle secondary aesthetic highlight if kept quiet, yet the primary visual cue on Pinyin should be an explicit structural representation of pitch trajectory (diacritic plus clean pitch contour shape or 5-level tone trace), not a rainbow palette learners must decode from an arbitrary color legend.

| Stage | Learner readiness trigger | Live call display (during speaking) | Tap-to-peek / retry card | Post-session review card |
| :--- | :--- | :--- | :--- | :--- |
| **Stage 0: Audio-first (Day 1 to ~Week 2)** | Default for true novices | Collapsed/blurred text while tutor speaks; English intent hint only if stuck | Tone-marked Pinyin + minimal pitch contour line (Mandarin); Romaji-free audio replay or Hiragana + downstep mark `＼` (Japanese, once kana unlocked) | Tone-marked Pinyin (primary) with Hanzi muted underneath; Kanji muted under Hiragana |
| **Stage 1: Delayed phonetic reveal** | Basic spoken turn comfort; ~30-50 active phrases | Hidden during audio playback; auto-reveals phonetic line 1.5 s *after* tutor turn ends only if learner hesitates or taps | Tone-marked Pinyin or Hiragana + explicit pitch contour comparison on errors | Hanzi/Kanji shown first for 3-5 s before tapping to reveal Pinyin/Furigana (applying Chung, 2002 to literacy review only) |
| **Stage 2: Target script + Ruby** | Learner opts into reading track or passes ~100 spoken phrases | Hidden while speaking; post-turn transcript shows Hanzi + Ruby Pinyin (Mandarin) or Kanji + Furigana + pitch bar (Japanese) | Ruby highlighted on failed syllables only | Target script with Ruby on new/missed words only |
| **Stage 3: Progressive fading** | Item-level mastery in SQLite memory (e.g., 3 clean recalls) | Transcript collapsed by default; target script without Ruby on mastered words, Ruby retained only on novel/missed words | Phonetic cue + F0 trace shown only on acoustic mismatch | Raw Hanzi / Kanji-Kana |

Two rules keep this progression honest across all stages:
- **Never show live streaming text while the tutor is still speaking on Stage 0-1.** Keep listening and reading separated in time so the learner's ear does the primary decoding (Diao et al., 2007).
- **Surface Pinyin spelling warnings just-in-time.** Whenever a new phrase contains Bassetti's (2007) omitted-vowel rimes (`-iu`, `-ui`, `-un`) or English-clash initials (`q`, `x`, `zh`, `c`), attach a one-line acoustic note on the review card (for example, `duì -> pronounce the 'e' glide: d-w-e-i`, directly relevant to Session 9's `对不起 duìbuqǐ`).

---

## 3. Mandarin tone and Japanese pitch-accent acquisition

### 3.1 High variability phonetic training (HVPT) and the aptitude boundary

A single tutor voice teaches a learner how *that one voice* sounds, not the abstract pitch category.

- **Perception-to-production transfer.** Bradlow, Pisoni, Akahane-Yamada, and Tohkura (1997) showed that multi-talker HVPT on English `/r/-/l/` improved Japanese adults' speech *production* without explicit production drills, and Bradlow et al. (1999) confirmed those perception and production gains held 3 months later with no extra training.
- **Mandarin tone HVPT benchmarks.** Wang, Spence, Jongman, and Sereno (1999) trained American English learners over just 8 sessions in 2 weeks using multiple male and female native Mandarin talkers. Accuracy rose **21%** on trained items, generalized **+18%** to novel words and **+25%** to novel talkers and words, and stayed at **+21%** six months later. In a follow-up study, Wang, Jongman, and Sereno (2003) confirmed that perceptual tone training transferred to tone production (**+18%** improvement in native-listener identification), while noting an asymmetry: learners mastered **pitch contour** (shape/slope) faster than **pitch height** (register relative to speaker range).
- **The critical novice caveat (blocked before intermixed).** Perrachione, Lee, Ha, and Wong (2011) demonstrated that intermixed multi-talker HVPT is not universally optimal. High-aptitude listeners (measured by baseline non-speech pitch discrimination) thrived with trial-by-trial talker switching, whereas **low-aptitude learners performed worse** under intermixed multi-talker training because constant vocal-tract normalization overloaded working memory. Those learners needed single-talker or **talker-blocked** training first before graduating to randomized multi-talker HVPT.
- **Japanese pitch-accent asymmetry.** Shport (2015) examined Tokyo Japanese pitch-accent contrasts in naive English listeners versus native Japanese speakers. Although English listeners physically detected pitch changes, they did not weight the sharp post-accented mora F0 fall the way native Japanese listeners do. Multi-talker perceptual training shifts cue weighting toward the accentual fall, though transfer to unfamiliar talkers remains more fragile than in Mandarin and benefits from explicit visual highlighting of the downstep location.

### 3.2 Visual F0 pitch contour feedback

Spoken pitch is transient. Turning F0 into a visual trajectory gives non-tonal learners an external reference they can inspect and match.

- **Foundations and generalization.** Chun (1998) established design requirements for signal-analysis pitch displays in L2 prosody instruction, emphasizing comparison against native speaker models in discourse context rather than isolated artificial tones. Hardison (2004) validated 3-week real-time visual pitch-contour training (L2 French prosody), proving generalization to untrained sentences alongside measurable gains in segmental accuracy.
- **Mandarin visual contour gains.** Liu, Wang, Perfetti, Brubaker, Wu, and MacWhinney (2011) showed in an in vivo experiment that pairing Pinyin and audio with graphical pitch contours accelerated Mandarin tone learning over audio-Pinyin alone via dual coding. Chun, Jiang, Meyr, and Yang (2015) tracked 35 Mandarin learners over 9 weeks who generated their own Praat pitch curves and compared them directly against native models; both acoustic measurements and native raters confirmed stronger separation of the notoriously confusable Tone 2 (rising) and Tone 3 (dipping) contours.
- **Japanese pitch and duration gains.** Hirata (2004) trained native English speakers on Japanese lexical pitch-accent and moraic duration contrasts using real-time F0 contour feedback. Learners improved in both perception and production, including words embedded inside full sentences.

The combined lesson from Liu et al. (2011), Chun et al. (2015), Hirata (2004), and Godfroid et al. (2017) is clear: **speaker-normalized F0 curves overlaid against a native model beat static tone labels and arbitrary color schemes**, especially for Tone 2 vs Tone 3 in Mandarin and accentual downsteps in Japanese.

### 3.3 Acoustic pronunciation assessment vs general conversational S2S LLMs

Why did Gemini Live pass `你好吗` for `你还好吗` in Session 9, and why do general S2S LLMs routinely forgive flattened tones?

1. **Language-prior auto-repair.** Conversational S2S models process audio tokens through a massive language prior trained to maximize helpful dialogue continuation. When a learner says `ma` with flat English intonation in a context expecting `mā` (mother) or `mǎ` (horse), or drops a grammatical particle (`还`), the model recovers the probable meaning and responds cooperatively. That is a strength for natural conversation and a failure mode for phonetic grading.
2. **Structured diagnostic weakness.** Recent audio LLM benchmarks (such as AudioBench and IFEval-Audio) show that general end-to-end audio LLMs lag behind cascaded acoustic-plus-LLM pipelines when required to output calibrated, syllable-level diagnostic scores and rigid JSON error breakdowns.
3. **What acoustic tonal grading actually requires.**
   - **Speaker-independent F0 normalization.** Raw Hertz cannot be compared across speakers (adult males commonly speak around 100-150 Hz; females and children around 200-300 Hz). Standard CAPT pipelines normalize F0 logarithmically either into **semitones** relative to speaker baseline (`12 * log2(F0 / f_ref)`) or onto Chao's (1930) 5-point tone scale using log **T-values** (formalized by Shi and acoustic phoneticians in the 1980s):
     `T = 5 * (log(F0) - log(F_min)) / (log(F_max) - log(F_min))`
     Mapping onto 1-5 directly compares a 115 Hz male learner against a 240 Hz female native reference (`T1 = 55`, `T2 = 35`, `T3 = 214` or half-third `21`, `T4 = 51`).
   - **Mandatory tone-sandhi rules before scoring.** Scoring connected Mandarin against dictionary citation tones flags native-like speech as wrong. An evaluator must rewrite expected target contours for at least four rules before comparing F0:
     - **Third-Tone sandhi:** `T3 + T3 -> T2 + T3` (e.g., `你好 nǐ hǎo -> ní hǎo`; `你还好吗` has `nǐ hái hǎo` with no adjacent T3 on `nǐ`, whereas `我也很好 wǒ yě hěn hǎo` triggers chained sandhi).
     - **Half-Third tone:** A non-final Tone 3 in normal speech drops to low `[21]` without the full `[214]` citation rise. Penalizing a missing tail rise teaches robotic textbook speech.
     - **`不` (*bù*) sandhi:** Changes from T4 to T2 before another T4 (`不对 bù duì -> bú duì`, `不客气 bù kèqi -> bú kèqi`).
     - **`一` (*yī*) sandhi:** Citation T1 becomes T4 before T1/T2/T3 and T2 before T4.
   - **Phoneme/omission alignment (GOP and commercial APIs).** Traditional Goodness of Pronunciation (GOP) computes forced-aligned frame posteriors to detect missing syllables, wrong initials/finals, and tone mismatches. Among production cloud APIs, **Azure AI Speech Pronunciation Assessment** accepts 16 kHz mono PCM and returns word accuracy, `Omission`/`Insertion`/`Mispronunciation` flags, and SAPI phoneme+tone labels for `zh-CN` (for example, `n` + `i3`), as well as word/phoneme accuracy for `ja-JP`. One major constraint: Azure's multidimensional `ProsodyScore` is currently scoped to `en-US`, so Azure alone cannot drive Japanese pitch-accent downstep visualization or fine-grained Mandarin F0 contour overlays. Combining local F0 contour extraction with optional cloud GOP/omission verification covers both gaps cleanly.

---

## 4. Concrete engineering recommendations for Lix

Session 9 proved Lix's Android audio pipeline can hit 63-231 ms turn finalization with 0 `Choreographer` skipped frames. Every addition below preserves that low-latency core by keeping heavy analysis off the main thread and out of the synchronous Gemini Live audio path.

### 4.1 Live transcript UI and progressive script state machine

Do not render Gemini Live's raw `outputAudioTranscription` directly to a Day 1 learner.

1. **Client-side script metadata layer.** Keep `speechConfig.languageCode = "cmn-CN"` (and `"ja-JP"`) for superior target-language accent. Run an on-device lightweight lexicon/converter (for Mandarin, a compact bundled Hanzi-to-Pinyin table + deterministic tone-sandhi engine for `3+3`, `不`, `一`; for Japanese, morphological tokenization + pitch-accent dictionary lookup such as UniDic/Kanjium accent indices) on each finalized transcript turn.
2. **Per-learner `ScriptStage` state machine in SQLite.** Store `scriptStage` (`STAGE_0_AUDIO_FIRST`, `STAGE_1_DELAYED_PHONETIC`, `STAGE_2_RUBY`, `STAGE_3_TARGET_SCRIPT`) plus per-phrase mastery counts in the existing Room/SQLite database.
3. **Call-screen rendering rules (Jetpack Compose):**
   - While Gemini audio is streaming (`isTutorSpeaking == true`), mask or blur the current turn bubble on Stages 0 and 1. Show a minimal waveform and a single `Peek` affordance.
   - Tapping `Peek` reveals tone-marked Pinyin with a small inline 5-level pitch contour vector per syllable (no arbitrary color legend; respect Godfroid et al., 2017). Keep raw Hanzi collapsed behind a secondary toggle on Stage 0 so curious users can inspect characters without getting hit by them during active recall.
   - For Japanese, show audio-first -> Hiragana with standard Tokyo pitch-accent bar/downstep mark (`は＼し` vs `はし＼`) -> Kanji with Furigana Ruby -> Kanji only. Never default to Romaji beyond a brief onboarding bridge if the user does not yet read Hiragana; trigger a short Hiragana unlock track early to avoid Romaji fossilization.

### 4.2 On-device F0 pitch tracking and contour overlay

Lix already captures clean 16 kHz mono PCM from `AudioRecord`. Extracting F0 locally avoids round-trip latency and lets the user see their exact pitch curve immediately after a drill attempt.

| Estimator | Type | Footprint / speed | Noise resilience & voicing | Fit for Lix Android |
| :--- | :--- | :--- | :--- | :--- |
| **YIN** (de Cheveigné & Kawahara, 2002) | Time-domain DSP | Tiny C++/Kotlin (<10 KB), <1 ms per frame | Prone to octave jumps and jagged tracks in noisy rooms without smoothing | Good zero-dependency fallback |
| **pYIN** (Mauch & Dixon, 2014) | Probabilistic YIN + HMM | Small C++ port, low CPU | Much smoother voicing and fewer octave errors than YIN | Solid DSP fallback if avoiding ONNX binary size |
| **CREPE** (Kim et al., 2018) | Deep CNN | ~22M parameters, heavy CPU/battery | High accuracy | Too heavy for mobile real-time |
| **SwiftF0** (Nieradzik, 2025) | Compact neural F0 | **95,842 parameters** (`model.onnx`), ~42x faster than CREPE on CPU | 91.80% harmonic mean at 10 dB SNR; smooth continuous contour | **Primary recommendation** via `onnxruntime-android` |

**Implementation pipeline (off main thread, Kotlin coroutine `Dispatchers.Default`):**
1. **Extract F0 on utterance end.** Run SwiftF0 (`model.onnx` via ONNX Runtime Android) on the buffered 16 kHz PCM of the user's turn (typically 1-4 seconds, completing in tens of milliseconds on Pixel-class ARM CPUs) and on the pre-generated native reference audio clip.
2. **Calibrate speaker pitch range automatically.** Maintain a rolling SQLite/in-memory distribution of voiced F0 frames per user (ignoring unvoiced frames and creaky-voice outliers below the 5th or above the 95th percentile). Compute `log_F_min = P5` and `log_F_max = P95` to transform raw Hz into Chao T-values (1.0-5.0) for Mandarin, and semitone offsets from utterance-initial mora baseline for Japanese.
3. **Align and score contour shape.** Apply simple Dynamic Time Warping (DTW) over voiced syllable segments between the user's normalized curve and the sandhi-adjusted native reference curve. Flag two distinct failure modes separately:
   - **Contour error** (wrong slope or turning point, e.g., flat T1 instead of rising T2, or rising T2 instead of dipping/low T3).
   - **Register/height error** (right shape, shifted too low or high, targeting the height lag identified by Wang, Jongman, & Sereno, 2003).
4. **Show the overlay sparingly.** Do not render a twitchy live oscilloscope during conversational flow. Render the dual-line Compose `Canvas` overlay (dashed native reference curve + solid user curve on a 1-5 pitch grid) only inside a post-turn correction sheet or dedicated retry drill card.

### 4.3 Dual-model native reference audio, HVPT rotation, and async grading

Keep Gemini Live as the conversational partner and orchestrator, while offloading reference audio and strict phonetic checks to specialist components.

```text
[User Mic 16kHz PCM]
   |--(real-time)--> Gemini Live S2S (dialogue flow, meaning, low latency)
   |--(on turn end, async on-device)--> SwiftF0 ONNX + T-value + sandhi contour check
   |--(on drill turn end, async cloud)--> Azure Speech Pronunciation Assessment (zh-CN / ja-JP)
                                             |
                                             v
                              Compact error struct (omission, tone/pitch mismatch)
                                             |
                              Injected into next tutor turn context / review queue

[Native Reference Audio & HVPT Bank]
   Isolated drill phrase / vocab replay --> Native TTS API (CosyVoice 2 / Qwen3-TTS / Seed-TTS)
                                            Cached locally as 16kHz PCM + precomputed F0 curve
```

1. **Native TTS bank to eliminate English code-switch bleed.** Whenever Lix introduces a new target phrase, runs a minimal-pair drill, or plays a tap-to-hear reference clip, play audio synthesized by a native-strength Mandarin/Japanese TTS model rather than clipping Gemini Live's bilingual stream. **CosyVoice 2** (Du et al., 2024; 150-200 ms streaming first-packet latency, multi-speaker voices), **Qwen3-TTS** (Apache 2.0 open weights, low-latency streaming, multi-language), and **Seed-TTS** (Anastassiou et al., 2024) produce clean native prosody without English code-switching contamination. Cache each phrase's audio locally alongside its SwiftF0 reference curve so replays cost zero network latency.
   - **Japanese synthesis caveat:** Multilingual models with shared CJK vocabularies (including CosyVoice 2) can occasionally bleed Mandarin readings onto Japanese Kanji (Du et al., 2024). Always lock the explicit Japanese language tag and, where supported, pass kana or phoneme annotations for Japanese reference synthesis.
2. **Staged blocked-to-HVPT voice rotation.** Implement Perrachione et al.'s (2011) aptitude finding directly in the reference-audio scheduler:
   - **Sessions 1-5 (or until tone/pitch drill accuracy reaches ~80%):** Pin one consistent native voice per drill set (blocked talker) to avoid talker-normalization overload.
   - **After baseline stability:** Rotate across 4-6 distinct native voices (mixed gender and vocal register) on spaced-repetition replays and minimal-pair drills to trigger Wang et al.'s (1999) speaker-independent generalization.
3. **Catching dropped words and flattened tones without hurting call latency.** On targeted drill turns (where Lix knows the expected target phrase, e.g., `你还好吗`), run two asynchronous checks in parallel once `audioStreamEnd` fires:
   - Local SwiftF0 normalized pitch comparison against the sandhi-corrected reference curve.
   - Cloud **Azure Speech Pronunciation Assessment** (`zh-CN` / `ja-JP`, `enableMiscue = true`, phoneme granularity) to catch `Omission` (like Turn 37 dropping `还`) and segmental `Mispronunciation` that Gemini Live auto-repairs.
   - If a high-confidence omission or tone flip occurs, inject a concise system tool update or cue the retry UI card rather than trusting Gemini Live's ungrounded acoustic judgment.

---

## 5. References

- Anastassiou, P., Chen, J., et al. (2024). Seed-TTS: A family of high-quality versatile speech generation models. *arXiv:2406.02430*.
- Bassetti, B. (2006). Orthographic input and phonological representations in learners of Chinese as a foreign language. *Written Language and Literacy*, 9(1), 95-114.
- Bassetti, B. (2007). Effects of hanyu pinyin on pronunciation in learners of Chinese as a foreign language. In A. Guder, X. Jiang, & Y. Wan (Eds.), *The Cognition, Learning and Teaching of Chinese Characters* (pp. 155-179). Beijing Language and Culture University Press.
- Bradlow, A. R., Pisoni, D. B., Akahane-Yamada, R., & Tohkura, Y. (1997). Training Japanese listeners to identify English /r/ and /l/: IV. Some effects of perceptual learning on speech production. *The Journal of the Acoustical Society of America*, 101(4), 2299-2310.
- Bradlow, A. R., Akahane-Yamada, R., Pisoni, D. B., & Tohkura, Y. (1999). Training Japanese listeners to identify English /r/ and /l/: Long-term retention of learning in perception and production. *Perception & Psychophysics*, 61(5), 977-985.
- Chao, Y. R. (1930). A system of "tone-letters". *Le Maître Phonétique*, 45, 24-27.
- Chun, D. M. (1998). Signal analysis software for teaching discourse intonation. *Language Learning & Technology*, 2(1), 74-93.
- Chun, D. M., Jiang, Y., Meyr, J., & Yang, R. (2015). Acquisition of L2 Mandarin Chinese tones with learner-created tone visualizations. *Journal of Second Language Pronunciation*, 1(1), 86-114.
- Chung, K. K. H. (2002). Effective use of Hanyu pinyin and English translations as extra stimulus prompts on learning of Chinese characters. *Educational Psychology*, 22(2), 149-164.
- Chung, K. K. H. (2007). Presentation factors in the learning of Chinese characters: The order and position of Hanyu pinyin and English translations. *Educational Psychology*, 27(1), 1-20.
- de Cheveigné, A., & Kawahara, H. (2002). YIN, a fundamental frequency estimator for speech and music. *The Journal of the Acoustical Society of America*, 111(4), 1917-1930.
- Diao, Y., Chandler, P., & Sweller, J. (2007). The effect of written text on comprehension of spoken English as a foreign language. *The American Journal of Psychology*, 120(2), 237-261.
- Du, Z., Wang, Y., Chen, Q., Shi, X., Lv, X., Zhao, T., Gao, Z., Yang, Y., Gao, C., Wang, H., Yu, F., Liu, H., Sheng, Z., Gu, Y., Deng, C., Wang, W., Zhang, S., Yan, Z., & Zhou, J. (2024). CosyVoice 2: Scalable streaming speech synthesis with large language models. *arXiv:2412.10117*.
- Godfroid, A., Lin, C.-H., & Ryu, C. (2017). Hearing and seeing tone through color: An efficacy study of web-based, multimodal Chinese tone perception training. *Language Learning*, 67(4), 819-857.
- Hardison, D. M. (2004). Generalization of computer-assisted prosody training: Quantitative and qualitative findings. *Language Learning & Technology*, 8(1), 34-52.
- Hayes-Harb, R., & Barrios, S. L. (2021). The influence of orthography in second language phonological acquisition. *Language Teaching*, 54(3), 297-326.
- Hirata, Y. (2004). Computer assisted pronunciation training for native English speakers learning Japanese pitch and durational contrasts. *Computer Assisted Language Learning*, 17(3-4), 357-376.
- Kim, J. W., Salamon, J., Li, P., & Bello, J. P. (2018). CREPE: A convolutional representation for pitch estimation. *IEEE International Conference on Acoustics, Speech and Signal Processing (ICASSP)*.
- Knell, E., & West, H.-I. (2017). To delay or not to delay: The timing of Chinese character instruction for secondary learners. *Foreign Language Annals*, 50(3), 519-532.
- Lee, H., & Mayer, R. E. (2018). Fostering learning from instructional video in a second language. *Applied Cognitive Psychology*, 32(5), 648-654.
- Liu, Y., Wang, M., Perfetti, C. A., Brubaker, B., Wu, S., & MacWhinney, B. (2011). Learning a tonal language by attending to the tone: An in vivo experiment. *Language Learning*, 61(4), 1119-1141.
- Mauch, M., & Dixon, S. (2014). pYIN: A fundamental frequency estimator using probabilistic threshold distributions. *IEEE International Conference on Acoustics, Speech and Signal Processing (ICASSP)*, 659-663.
- Mayer, R. E., Lee, H., & Peebles, D. (2014). Multimedia learning in a second language: A cognitive load perspective. *Applied Cognitive Psychology*, 28(5), 653-660.
- Nieradzik, L. (2025). SwiftF0: Fast and accurate monophonic pitch detection. *arXiv:2508.18440*.
- Packard, J. L. (1990). Effects of time lag in the introduction of characters into the Chinese language curriculum. *The Modern Language Journal*, 74(2), 167-175.
- Perrachione, T. K., Lee, J., Ha, L. Y. Y., & Wong, P. C. M. (2011). Learning a novel phonological contrast depends on interactions between individual differences and training paradigm design. *The Journal of the Acoustical Society of America*, 130(1), 461-472.
- Showalter, C. E., & Hayes-Harb, R. (2013). Unfamiliar orthographic information and second language word learning: A novel lexicon study. *Second Language Research*.
- Shport, I. A. (2015). Perception of acoustic cues to Tokyo Japanese pitch-accent contrasts in native Japanese and naive English listeners. *The Journal of the Acoustical Society of America*, 138(1), 307-318.
- Sweller, J. (1988). Cognitive load during problem solving: Effects on learning. *Cognitive Science*, 12(2), 257-285.
- Wang, Y., Spence, M. M., Jongman, A., & Sereno, J. A. (1999). Training American listeners to perceive Mandarin tones. *The Journal of the Acoustical Society of America*, 106(6), 3649-3658.
- Wang, Y., Jongman, A., & Sereno, J. A. (2003). Acoustic and perceptual evaluation of Mandarin tone productions before and after perceptual training. *The Journal of the Acoustical Society of America*, 113(2), 1033-1043.
- Ye, L. (2013). Shall we delay teaching characters in teaching Chinese as a foreign language? *Foreign Language Annals*, 46(4), 610-627.
