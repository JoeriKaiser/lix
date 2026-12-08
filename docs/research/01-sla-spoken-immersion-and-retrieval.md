# Spoken immersion, working memory, and retrieval practice for Lix

## Failure analysis: why Session 9 broke down

In Lix dogfooding Session 9 on Gemini 4 Live, a 3.5-minute Day 1 Mandarin call introduced 17 new phrases, averaging one new item every 12 seconds. Most turns used immediate echo repetition ("Say X. Good. Now say Y."). Within 25 seconds, the learner failed to recall two prior phrases ("I don't remember").

Four cognitive mechanisms explain why that session failed:

1. **Working memory overflow.** Introducing 17 unchunked, non-cognate items in 210 seconds exceeds human focus-of-attention capacity (roughly 4 chunks; Cowan, 2001) by more than 4x.
2. **Phonological buffer overwrite.** Speech enters a temporary phonological store that decays in roughly 2 seconds without rehearsal (Baddeley, Thomson, & Buchanan, 1975). Each new phrase flushed the previous one before long-term encoding occurred.
3. **Zero retrieval difficulty.** Repeating a phrase 1 second after hearing it reads directly from the active acoustic trace. Performance looks high during the call, yet storage strength barely moves (Bjork & Bjork, 1992; Karpicke & Roediger, 2008).
4. **High acoustic and semantic interference.** Mandarin offers zero English cognates and adds lexical tone. Stacking unfamiliar, phonologically novel items back to back degrades retention far faster than in a cognate language (Papagno & Vallar, 1992; Tinkham, 1997).

Session 9 operated as a high-speed acoustic parrot drill. Below is the empirical evidence from cognitive psychology and second language acquisition (SLA) that defines what Lix must do instead, followed by concrete quantitative constraints for the tutor engine and scheduler.

---

## 1. Working memory limits and new-item budgets

### Capacity limits: Cowan's 4 beats Miller's 7

George Miller (1956) proposed a short-term memory span of 7 +/- 2 chunks. That figure is often misapplied to beginners learning a new language. Nelson Cowan (2001) re-examined short-term storage under conditions that block subvocal rehearsal and long-term memory chunking. When learners cannot group inputs using prior knowledge, pure working memory capacity drops to **4 +/- 1 chunks** (Cowan, 2001).

A Day 1 learner of Mandarin or Japanese has almost no long-term lexical network in the target language to compress incoming syllables into larger chunks. To a beginner, a four-syllable Mandarin phrase can behave like four raw elements rather than one chunk. Spanish provides more long-term memory support through Latinate cognates and familiar phonotactics, which lets learners compress some phrases more quickly. Even then, unassisted focus-of-attention capacity stays bounded near 4 new units at a time.

### The phonological loop and the 2-second rule

In Baddeley's working memory model, verbal input passes through the **phonological loop**, composed of a passive phonological store and an active articulatory rehearsal process (Baddeley, 2003). Two findings directly constrain spoken tutoring:

- **The 2-second temporal window.** Baddeley, Thomson, and Buchanan (1975) demonstrated the word-length effect: immediate memory span equals roughly the amount of speech a person can articulate in **2 seconds**. Unfamiliar foreign phrases that take longer than 2 seconds to say exceed a single rehearsal cycle and lose syllables before the learner can stabilize them.
- **The loop as a language learning device.** Baddeley, Gathercole, and Papagno (1998) synthesized developmental, adult, and neuropsychological evidence showing that the phonological loop's primary function is holding unfamiliar sound patterns long enough to construct permanent long-term phonological representations.
- **Phonological similarity and item length penalties.** Papagno and Vallar (1992) showed that phonological similarity and long item length severely impair learning of novel foreign words while barely affecting familiar native words. Ellis and Beaton (1993) confirmed that phonological short-term memory span strongly predicts foreign vocabulary acquisition and that active spoken repetition outperforms imagery mnemonics when the goal is producing the foreign word form.

### Semantic clustering interference

Textbooks routinely group beginner words into taxonomic sets (five colors, six drinks, seven family members). Tinkham (1997) tested semantic clustering (items sharing a tight category, such as shirt, jacket, sweater) against thematic clustering (items linked by a real-world scene, such as frog, green, hop, pond) and unrelated sets. Semantic clusters consistently slowed acquisition and increased confusion because closely related items compete during encoding and retrieval. Nation (2000) corroborated this finding, noting that semantic interference hits beginners hardest when all items in the set are newly introduced or weakly established.

For Lix, a 5-minute coffee-shop call should teach a **thematic** set ("I want", "coffee", "hot", "please") rather than a **taxonomic** set ("coffee", "tea", "milk", "water", "juice").

### Required encounters for vocabulary acquisition

Vocabulary learning is incremental. Nation (2001, 2013) divides word knowledge across form, meaning, and use in both receptive and productive modes. Empirical studies show that single or double exposures rarely produce durable recall:

- **Webb (2007)** tested Japanese learners encountering unknown L2 words 1, 3, 7, or 10 times in context across multiple knowledge dimensions (orthography, syntax, meaning, association). Substantial gains across dimensions required **10 encounters**, and full productive mastery required more.
- **Uchihara, Webb, and Yanagisawa (2019)** meta-analyzed 26 studies (45 effect sizes) on repetition in incidental vocabulary learning and found a medium positive correlation (**r = .34**). Retention rose steadily with repetition frequency, with larger gains pushing toward **10 to 20 encounters** depending on input mode, learner level, and spacing.

Audio-only speech is transient. Learners cannot glance back at a printed word on a page. That means a 5-minute spoken call cannot afford to introduce 10+ new items and touch each once. It must budget a tiny set of new chunks (3 to 4 for Mandarin/Japanese; 4 to 6 for Spanish) and recycle them heavily.

---

## 2. Active retrieval practice vs immediate echo repetition

### The testing effect in foreign language vocabulary

Passive restudy and immediate repetition feel productive while producing weak delayed memory.

- **Roediger and Karpicke (2006)** showed that taking memory tests produces far higher long-term retention than spending equivalent time restudying, even when restudy produces equal or slightly better immediate scores.
- **Karpicke and Roediger (2008)** tested college students learning Swahili-English word pairs across four study-test schedules. Once a learner recalled a word pair once, continuing to restudy it without testing produced almost no additional retention one week later (**36%** and **33%** recall). Continuing to actively retrieve those items raised 1-week retention to **~80%**, even when restudy trials were dropped after initial recall. Notably, learners' own predictions did not track this gain: they expected repeated studying to work better.
- **Rowland (2014)** synthesized 61 studies (159 effect sizes) comparing testing to restudy and found an overall random-effects Hedges' **g = 0.50** (95% CI [0.42, 0.58]). Three moderators from Rowland (2014) directly govern Lix's live tutor behavior:
  1. **Feedback multiplies the gain.** Testing with feedback achieved **g = 0.73**, nearly double testing without feedback (**g = 0.39**).
  2. **Initial recall success matters.** Without feedback, retrieval practice produced a strong effect when initial recall exceeded 75% (**g = 0.56**), but collapsed (**g = 0.03**) when initial recall fell to 50% or below. If the tutor waits too long or overloads the learner so recall collapses, retrieval practice stops working unless paired with prompt corrective feedback and a quick re-test.
  3. **Production beats recognition.** Free-recall and cued-recall practice produced larger retention gains than multiple-choice recognition tests.

### Storage strength, retrieval strength, and desirable difficulties

Robert and Elizabeth Bjork's **New Theory of Disuse** (Bjork & Bjork, 1992) separates memory into two variables:

- **Storage strength.** How deeply entrenched and interconnected a memory is. It accumulates over time and does not decay.
- **Retrieval strength.** How accessible the memory is right now, driven by recency and immediate context. It decays rapidly.

In Bjork (1994), **desirable difficulties** (spacing, interleaving, generation, retrieval practice) intentionally let retrieval strength drop slightly before prompting recall. The gain in storage strength from a successful retrieval is inversely related to current retrieval strength: retrieving an item that is already sitting in working memory produces almost zero gain in storage strength, whereas retrieving an item right before it is forgotten produces a large storage gain.

This explains Session 9's core flaw. Immediate echo repetition ("Say ni hao." -> "Ni hao.") tests the learner at maximum retrieval strength, 1 second after hearing the audio. It confirms the learner's mouth can approximate the sounds, which has motor value, but it does almost nothing for memory consolidation. **Lix must separate motor verification (immediate echo) from retrieval practice (delayed recall after interfering speech).**

### Early retrieval lags and within-session retrieval counts

Two SLA-specific studies bridge lab psychology to L2 vocabulary practice:

- **Barcroft (2007)** tested native English speakers learning Spanish words paired with pictures. Adding a simple **6-second delay** between showing the picture and displaying the word, giving learners a chance to attempt retrieval before seeing the answer, produced significantly higher recall immediately, after 2 days, and after 1 week compared to simultaneous presentation.
- **Nakata (2017)** tested 98 Japanese learners of English practicing word pairs with **1, 3, 5, or 7 within-session retrievals** and measured delayed retention more than 2 weeks later. Higher retrieval counts (5 and 7) produced significantly higher absolute retention than 1 or 3 retrievals. When controlling for time-on-task, 1 retrieval yielded the largest gain per minute, reflecting diminishing returns per extra trial within a single day. For a 5-minute spoken call, aiming for **3 to 4 spaced productive retrievals per new item** captures most of the within-session consolidation benefit without stalling the conversation into a monotonous drill, leaving further consolidation to cross-session spacing.

### Productive spoken recall vs flashcard recognition

Vocabulary knowledge is asymmetric across direction and retrieval type. Laufer and Goldstein (2004) validated a four-level hierarchy of vocabulary strength across 435 L2 learners, ordered from easiest to hardest:

1. Passive recognition (L2 form -> choose L1 meaning)
2. Active recognition (L1 meaning -> choose L2 form)
3. Passive recall (L2 form -> supply L1 meaning)
4. **Active recall (L1 meaning / communicative intent -> produce L2 form)**

Speaking sits at level 4. Mondria and Wiersma (2004) and Webb (2005) showed that receptive practice (L2 -> L1 or reading) builds breadth quickly, while productive practice requires more cognitive effort and time per item but builds stronger form-meaning precision and syntactic command.

DeKeyser's (2007) **Skill Acquisition Theory** adds a second constraint: proceduralization is **skill-specific**. Explicit knowledge ("declarative knowledge") converts into automatic spoken fluency ("procedural knowledge") only through practice that matches the target skill. Listening to an AI tutor or tapping recognition flashcards transfers poorly to speaking under real-time conversational pressure. Lix must require meaning-to-spoken-form active recall inside communicative turns.

---

## 3. Within-session graduated interval recall and cross-session SRS for speech

### Within-session spacing: Pimsleur, expanding retrieval, and equal spacing

Paul Pimsleur (1967) introduced **Graduated Interval Recall** for audio language learning with an exponential schedule:

- **Within-session.** 5 seconds, 25 seconds, 2 minutes, 10 minutes.
- **Cross-session.** 1 hour, 5 hours, 1 day, 5 days, 25 days, 4 months, 2 years.

Cognitive researchers later tested whether expanding intervals (Landauer & Bjork, 1978) actually outperform equal intervals:

- **Karpicke and Roediger (2007)** compared expanding retrieval against equally spaced retrieval for vocabulary pairs. Expanding schedules produced better retention at a 10-minute short-term test, but **equally spaced schedules produced superior retention 2 days later**. Their Experiment 3 isolated why: the decisive factor was delaying the *first* retrieval long enough to clear short-term memory and make retrieval effortful.
- **Nakata (2015)** tested expanding vs equal spacing specifically on L2 English-Japanese word pairs in *Studies in Second Language Acquisition*. Expanding spacing showed a small but statistically significant advantage over equal spacing, and both massively outperformed massed practice.

Why do these two results diverge slightly, and what does that mean for spoken audio? Karpicke and Roediger (2007) used written word pairs with college students who could handle an immediate medium delay without failing completely. In spoken Day 1 Mandarin, jumping straight from first exposure to a 2-minute delay causes retrieval failure rates above 50%, hitting Rowland's (2014) collapse zone and spiking learner frustration.

A hybrid schedule solves both problems:

1. **T0 (0 to 5 seconds): Articulation check, not counted as retrieval.** Learner repeats once immediately to verify phonetic/tonal execution and engage motor memory.
2. **R1 (20 to 35 seconds, after 1 to 2 intervening turns): First delayed retrieval.** Enough intervening speech occurs to clear the 2-second phonological loop (satisfying Karpicke & Roediger's delay requirement) while staying inside Pimsleur's ~25-second survival window so success stays near 80%.
3. **R2 (90 to 150 seconds): Recombined retrieval.** The chunk returns inside a slightly different phrase or communicative prompt, matching Pimsleur's ~2-minute mark.
4. **R3 (240 to 300 seconds): Cold exit retrieval.** Before the 5-minute call ends, the learner produces the chunk from meaning or conversational context with zero phonetic cue.

### Cross-session spacing: Cepeda et al. and FSRS

For multi-day retention, two bodies of work set the quantitative foundation:

- **Cepeda, Pashler, Vul, Wixted, and Rohrer (2006)** meta-analyzed 317 experiments across 184 articles (839 treatment assessments) on distributed verbal recall. Spaced practice reliably beat massed practice, and the optimal interstudy interval (ISI) scaled upward with the desired retention interval (RI).
- **Cepeda et al. (2008)** mapped the exact "temporal ridgeline" across retention intervals up to 1 year. While absolute optimal gaps grow with longer target retention, the optimal lag-to-retention-interval ratio shrinks: roughly **20% to 40%** of the test delay for short retention intervals (around 1 week), dropping to **5% to 10%** for a 1-year retention interval (roughly 3 weeks). Missing slightly long hurts less than reviewing way too soon, up to the point where recall drops too low.
- **FSRS (Ye, Su, & Cao, 2022).** Developed from 220 million learner memory logs from the MaiMemo vocabulary app and published at ACM KDD 2022, the Free Spaced Repetition Scheduler models memory via three state variables (the **DSR model**):
  - **Difficulty (D).** Intrinsic complexity of an item for this learner.
  - **Stability (S).** Time in days for recall probability to decay from 100% to 90%.
  - **Retrievability (R).** Current predicted probability of recall at elapsed time `t`.
  FSRS frames scheduling as a **Stochastic Shortest Path (SSP)** problem, minimizing total review count while keeping recall probability at a target Desired Retention (commonly 90%).
- **FSRS-5 same-day short-term stability.** Earlier FSRS versions ignored intra-day reviews. FSRS-5 incorporated same-day review outcomes into short-term stability (`S_short`) calculations, recognizing that a card lapsed three times on Day 0 has lower initial durability than a card passed cleanly on the first attempt.

### Adapting FSRS from flashcards to spoken recall

Standard FSRS assumes discrete visual flashcards with self-graded buttons. Spoken conversation breaks four of those assumptions and requires explicit adaptation in Lix:

1. **Lower initial stability (`S0`) for spoken productive recall.** Because active spoken recall sits at the hardest tier of Laufer and Goldstein's (2004) hierarchy, an item learned in a 5-minute call decays faster overnight than a recognized flashcard. Day 0 graduation should schedule the first cross-session review at **16 to 24 hours** (not multi-day jumps), and non-cognate tonal items (Mandarin) should initialize with higher starting Difficulty (`D0`) than Spanish cognates.
2. **Automated behavioral grading instead of self-report buttons.** Learners misjudge their own memory (Karpicke & Roediger, 2008). Lix can infer FSRS grades directly from call telemetry and transcript/audio evaluation:
   - `Again` (1): Failed recall, silence timeout, or required the tutor to supply the target phrase.
   - `Hard` (2): Recalled only after a hint/prompt, delayed onset (>3 seconds), or intelligible with a major tone/pronunciation error.
   - `Good` (3): Unassisted cold spoken recall within <=3 seconds with intelligible pronunciation/tones.
   - `Easy` (4): Spontaneous, unprompted reuse of the item in a novel utterance without the tutor targeting it.
3. **Multi-item utterance credit assignment.** A single spoken turn ("Wo yao re kafei" / "I want hot coffee") exercises multiple lexical items and a syntactic frame simultaneously. The scheduler should log a retrieval event for every target chunk actively produced in that utterance, while distinguishing *primed* reuse (the tutor just said the word in the prior turn, which counts only as a weak input/echo touch) from *unprimed* cold recall (which updates FSRS stability).
4. **Desired Retention tuned for conversational flow.** Setting FSRS Desired Retention too low (e.g., 0.75) causes constant mid-conversation breakdowns and hits Rowland's low-success trap. Setting it too high (e.g., 0.97) bloats review load and leaves no room for new items. A target **Desired Retention of 0.85 to 0.90** keeps spoken turns fluid while maintaining desirable difficulty.

---

## 4. Spoken immersion theory and combinatorial sentence building

Spacing and retrieval explain how memory traces harden, but they do not explain what kind of spoken interaction builds communicative competence. Five SLA frameworks define how Lix's live calls should run.

### The four interactionist pillars

1. **Comprehensible Input (Krashen, 1985).** Learners acquire language by understanding messages slightly beyond their current level (`i + 1`) under a low affective filter (low anxiety). Pure incomprehensible immersion fails because noise does not become intake; pure translation drills fail because they remove communicative meaning.
2. **Interaction Hypothesis (Long, 1996).** Input becomes comprehensible most effectively through two-way **negotiation for meaning** (clarification requests, confirmation checks, rephrasing) when communication bends or breaks. Interactive adjustments connect comprehensible input, learner attention, and corrective feedback in real time.
3. **Output Hypothesis (Swain, 1985, 1995).** Comprehension lets listeners cheat by relying on keywords and world knowledge, skipping grammar and phonology. Speaking forces syntactic and phonological assembly. Swain (1995) identified three functions of output:
   - **Noticing the gap.** Attempting to speak exposes exactly what the learner cannot yet express.
   - **Hypothesis testing.** Each spoken utterance tests a lexical or grammatical hypothesis against the interlocutor's response.
   - **Metalinguistic reflection.** Briefly reflecting on a form consolidates the rule or pattern.
4. **Noticing Hypothesis (Schmidt, 1990).** Conscious attention to a surface linguistic form (**noticing**) is required to convert ambient input into learnable **intake**. Subliminal exposure to background speech does not build accurate phonology, tones, or morphology. The tutor must draw brief, explicit attention to a new chunk's meaning and sound before recycling it in conversation.

### Oral corrective feedback: prompts beat recasts

When a learner makes a spoken error, AI tutors default to polite **recasts** ("Yes, *wo yao kafei*! Now let's..."). Lyster and Saito (2010) meta-analyzed 15 classroom SLA studies (N = 827) on oral corrective feedback and found two results that directly counter default LLM habits:

- **Prompts significantly outperformed recasts.** Prompts include elicitation ("How do we say 'hot' again?"), clarification requests ("Wait, hot or cold?"), and brief metalinguistic hints ("Watch the falling tone on *yao*"). Prompts work better because recasts are ambiguous (learners often hear a recast as agreement on meaning) whereas prompts force **self-repair** and pushed output.
- **Largest gains appeared on free constructed spoken responses.** Oral feedback during communicative speech transfers directly to real speaking, aligning with transfer-appropriate processing.

### TBLT, TPRS, formulaic chunks, and combinatorial recycling

Modern spoken pedagogy converges on combining high-frequency chunks inside small communicative tasks rather than lecturing grammar rules:

- **Task-Based Language Teaching (Ellis, 2003; Long, 2015).** Organize each session around a concrete real-world communicative task with a non-linguistic outcome (ordering a drink, checking into a hotel, asking for the bill), using reactive focus on form only when needed to complete the task.
- **TPRS and input-based circling (Lichtman, 2018).** Beginner sessions restrict active vocabulary to a tiny set of high-frequency structures and ask rapid, personalized yes/no, either/or, and open questions ("Do you want hot coffee or iced coffee?") to deliver 10+ meaningful exposures in minutes with low anxiety.
- **Formulaic sequences (Wray, 2002).** Fluent speakers store and retrieve multi-word chunks ("I'd like...", "How much is...") whole rather than assembling every utterance word by word from abstract grammar rules. Teaching productive multi-word frames cuts working memory load inside the 2-second phonological loop.
- **Nation's Four Strands (Nation, 2007).** Across a full curriculum, time should balance across four equal strands (25% each): meaning-focused input, meaning-focused output, language-focused learning (deliberate attention to pronunciation, tones, and chunks), and fluency development (fast, smooth production using 100% known items).

### Why combinatorial sentence building works best

Take 4 Day 1 Mandarin chunks:
1. `wo yao` (I want)
2. `bu yao` (don't want)
3. `kafei` (coffee)
4. `re de` (hot one)

With just those 4 items (staying strictly inside Cowan's 4-chunk limit and Tinkham's thematic coherence), a 5-minute call can generate a dozen distinct, meaningful communicative exchanges:
- "Do you want coffee?" -> "I want coffee."
- "Hot coffee?" -> "I want hot coffee."
- "I don't want coffee."
- "Do you want a hot one?" -> "I don't want a hot one."
- Roleplay twist: waiter brings the wrong drink -> learner rejects it ("Bu yao!") and re-orders ("Wo yao re kafei!").

Combinatorial recycling satisfies every constraint simultaneously: zero working-memory overload, 8 to 12 spaced spoken encounters per item, forced active productive recall across varied contexts, genuine communicative meaning, and real-time proceduralization (DeKeyser, 2007).

---

## 5. Quantitative design constraints for Lix

The table and rules below translate the research above into hard engineering specifications for Lix's session planner, Gemini Live tutor system prompt/state machine, and FSRS scheduler.

### Session-level numeric budgets (5-minute default call)

| Parameter | Mandarin / Japanese | Spanish | Empirical basis |
| --- | --- | --- | --- |
| Max new chunks per 5-min call | **3 to 4** (hard cap: 4) | **4 to 6** (hard cap: 6) | Cowan (2001) 4 +/- 1 pure WM limit; lower bound for non-cognate / tonal phonological load (Papagno & Vallar, 1992) |
| Max spoken duration per new chunk | **<= 2.0s** (2 to 4 syllables) | **<= 2.0s** (2 to 6 syllables) | Baddeley, Thomson, & Buchanan (1975) ~2s phonological loop window |
| Due review chunks interleaved per call | **2 to 3** | **3 to 4** | Keeps total active working set <= 6-8 items; reinforces cross-session spacing |
| Minimum new-item spacing before next intro | **>= 45 to 60s** | **>= 35 to 45s** | Prevents Session 9's 12-second flush; guarantees at least 1 delayed retrieval of item N before introducing item N+1 |
| Target spoken encounters per new chunk | **6 to 10** (input + output) | **6 to 10** (input + output) | Webb (2007); Uchihara, Webb, & Yanagisawa (2019) |
| Target delayed productive retrievals per new chunk | **3 to 4** (excluding T0 echo) | **3 to 4** (excluding T0 echo) | Nakata (2017) efficiency vs retention curve; Karpicke & Roediger (2008) |
| Turn-type ratio (Intro : Retrieval/Combo : Setup) | **<=20% : >=60% : ~20%** | **<=20% : >=60% : ~20%** | Minimum **3:1** retrieval-to-introduction turn ratio; Nation (2007) output + fluency weighting |
| Target retrieval success rate during call | **75% to 90%** | **75% to 90%** | Rowland (2014) >75% recall moderator; Bjork (1994) desirable difficulty sweet spot |
| Max consecutive echo turns | **1** (T0 motor check only) | **1** (T0 motor check only) | Immediate echo does not build storage strength (Bjork & Bjork, 1992) |

### Within-session chunk state machine

Every new chunk introduced in a 5-minute call must traverse four explicit states tracked by the orchestrator (not left to LLM improvisation):

1. **`T0_INTRO` (0s to 5s):** Tutor presents the chunk in brief communicative context, draws explicit noticing to sound/tone and meaning (Schmidt, 1990), and requests one immediate echo to verify articulation. **This does NOT count as a retrieval.**
2. **`R1_DELAYED` (+20s to +35s, after >=1 intervening turn):** Tutor switches away for 1 to 2 turns (reviewing an older chunk or asking a brief contextual question) to flush the 2-second phonological buffer, then triggers the first meaning-to-speech retrieval with no phonetic hint. (Adapts Pimsleur's 25s interval and Karpicke & Roediger's initial delay requirement.)
3. **`R2_RECOMBINED` (+90s to +150s):** Tutor elicits the chunk combined with at least one other active or known chunk inside a micro-task or choice question (e.g., TPRS either/or -> open question). (Adapts Pimsleur's 2-minute interval + Swain's syntactic output.)
4. **`R3_COLD_EXIT` (+240s to +300s, final 60s of call):** Tutor runs a short, unscripted mini-roleplay (2 to 3 exchanges) requiring the learner to produce all 3 to 4 new chunks cold from communicative intent with zero L2 prompting.

If a learner fails at `R1`, `R2`, or `R3`:
- Run the 2-step corrective feedback ladder (Lyster & Saito, 2010):
  1. **Prompt for self-repair (3 to 4s wait):** Give a semantic, contextual, or first-syllable/tone cue rather than immediately giving the answer ("Wait, how did we say *hot*? Starts with *r-*...").
  2. **Model + reset:** If still unable to produce, model the chunk cleanly once, run a 1-second motor echo, and schedule a **recovery retrieval in 20 to 30 seconds** before advancing the chunk's state. Never move on silently without feedback (Rowland, 2014).

### Interference guards for curriculum and prompt generation

- **Enforce thematic grouping, ban taxonomic sets.** Every 5-minute call maps to one real-world task (cafe order, greeting a host, taking a taxi) containing mixed parts of speech (1 frame/verb + 1-2 nouns + 1 modifier/politeness marker) that immediately combine into sentences (Tinkham, 1997; Nation, 2000).
- **Phonological collision check.** Do not introduce two new chunks in the same session that share confusingly similar syllables, minimal-pair consonants, or identical syllable segments differing only by tone (e.g., do not introduce *mai3* "buy" and *mai4* "sell" in the same beginner call; Papagno & Vallar, 1992).
- **No unrequested vocabulary drift.** The Gemini Live tutor prompt must strictly forbid introducing unbudgeted "bonus" phrases during praise or side-comments. Any incidental filler used by the tutor stays outside the active test set and must remain comprehensible (`i + 1`).

### Cold-recall graduation criteria and FSRS-5 integration

A chunk is **not** learned because the user repeated it in one call. Lix should enforce four mastery states backed by FSRS-5:

1. **`NEW`:** Unseen in any session.
2. **`LEARNING` (Session 0):** Passed `R1`, `R2`, and `R3_COLD_EXIT` within its intro call. Enters FSRS-5 with short-term stability (`S_short`) penalized if the learner lapsed during `R1`-`R3`, scheduling its first cross-session test at **16 to 24 hours** (Day 1).
3. **`CONSOLIDATING` (Cross-session verification):** Must pass an **unassisted cold spoken retrieval** in a *subsequent* session at least 16 hours later, with onset latency <= 3.0 seconds, zero phonetic hint from the tutor, and intelligible phonology/tones.
4. **`GRADUATED` (Long-term FSRS maintenance):** Triggered only after passing **2 separate cross-session cold spoken retrievals** (e.g., Day 1 and Day 3-4) inside novel combinatorial utterances. Once graduated, FSRS governs intervals using `Desired Retention = 0.88` (tunable 0.85 to 0.90), interleaving due items naturally into future roleplay calls rather than isolating them in flashcard drills.

**Fluency strand checkpoint (Nation, 2007):** Every 4th or 5th session should run a **0-new-item fluency call** built strictly from `CONSOLIDATING` and `GRADUATED` chunks, pushing faster conversational tempo and novel task twists to drive automatization (DeKeyser, 2007).

---

## References

- Baddeley, A. D. (2003). Working memory and language: An overview. *Journal of Communication Disorders*, 36(3), 189-208.
- Baddeley, A. D., Gathercole, S. E., & Papagno, C. (1998). The phonological loop as a language learning device. *Psychological Review*, 105(1), 158-173.
- Baddeley, A. D., Thomson, N., & Buchanan, M. (1975). Word length and the structure of short-term memory. *Journal of Verbal Learning and Verbal Behavior*, 14(6), 575-589.
- Barcroft, J. (2007). Effects of opportunities for word retrieval during second language vocabulary learning. *Language Learning*, 57(1), 35-56.
- Bjork, R. A. (1994). Memory and metamemory considerations in the training of human beings. In J. Metcalfe & A. P. Shimamura (Eds.), *Metacognition: Knowing about knowing* (pp. 185-205). Cambridge, MA: MIT Press.
- Bjork, R. A., & Bjork, E. L. (1992). A new theory of disuse and an old theory of stimulus fluctuation. In A. F. Healy, S. M. Kosslyn, & R. M. Shiffrin (Eds.), *From learning processes to cognitive processes: Essays in honor of William K. Estes* (Vol. 2, pp. 35-67). Hillsdale, NJ: Erlbaum.
- Cepeda, N. J., Pashler, H., Vul, E., Wixted, J. T., & Rohrer, D. (2006). Distributed practice in verbal recall tasks: A review and quantitative synthesis. *Psychological Bulletin*, 132(3), 354-380.
- Cepeda, N. J., Vul, E., Rohrer, D., Wixted, J. T., & Pashler, H. (2008). Spacing effects in learning: A temporal ridgeline of optimal retention. *Psychological Science*, 19(11), 1095-1102.
- Cowan, N. (2001). The magical number 4 in short-term memory: A reconsideration of mental storage capacity. *Behavioral and Brain Sciences*, 24(1), 87-114.
- DeKeyser, R. M. (2007). Skill acquisition theory. In B. VanPatten & J. Williams (Eds.), *Theories in second language acquisition: An introduction* (pp. 97-113). Mahwah, NJ: Erlbaum.
- Ellis, N. C., & Beaton, A. (1993). Factors affecting the learning of foreign language vocabulary: Imagery keyword mediators and phonological short-term memory. *The Quarterly Journal of Experimental Psychology: Section A*, 46(3), 533-558.
- Ellis, R. (2003). *Task-based language learning and teaching*. Oxford: Oxford University Press.
- Karpicke, J. D., & Roediger, H. L. (2007). Expanding retrieval practice promotes short-term retention, but equally spaced retrieval enhances long-term retention. *Journal of Experimental Psychology: Learning, Memory, and Cognition*, 33(4), 704-719.
- Karpicke, J. D., & Roediger, H. L. (2008). The critical importance of retrieval for learning. *Science*, 319(5865), 966-968.
- Krashen, S. D. (1985). *The Input Hypothesis: Issues and implications*. London: Longman.
- Landauer, T. K., & Bjork, R. A. (1978). Optimum rehearsal patterns and name learning. In M. M. Gruneberg, P. E. Morris, & R. N. Sykes (Eds.), *Practical aspects of memory* (pp. 625-632). London: Academic Press.
- Laufer, B., & Goldstein, Z. (2004). Testing vocabulary knowledge: Size, strength, and computer adaptiveness. *Language Learning*, 54(3), 399-436.
- Lichtman, K. (2018). *Teaching Proficiency Through Reading and Storytelling (TPRS): An input-based approach to second language instruction*. New York: Routledge.
- Long, M. H. (1996). The role of the linguistic environment in second language acquisition. In W. C. Ritchie & T. K. Bhatia (Eds.), *Handbook of second language acquisition* (pp. 413-468). San Diego, CA: Academic Press.
- Long, M. H. (2015). *Second language acquisition and task-based language teaching*. Malden, MA: Wiley-Blackwell.
- Lyster, R., & Saito, K. (2010). Oral feedback in classroom SLA: A meta-analysis. *Studies in Second Language Acquisition*, 32(2), 265-302.
- Miller, G. A. (1956). The magical number seven, plus or minus two: Some limits on our capacity for processing information. *Psychological Review*, 63(2), 81-97.
- Mondria, J.-A., & Wiersma, B. (2004). Receptive, productive, and receptive + productive L2 vocabulary learning: What difference does it make? In P. Bogaards & B. Laufer (Eds.), *Vocabulary in a second language: Selection, acquisition, and testing* (pp. 79-100). Amsterdam: John Benjamins.
- Nakata, T. (2015). Effects of expanding and equal spacing on second language vocabulary learning: Does gradually increasing spacing increase vocabulary learning? *Studies in Second Language Acquisition*, 37(4), 677-711.
- Nakata, T. (2017). Does repeated practice make perfect? The effects of within-session repeated retrieval on second language vocabulary learning. *Studies in Second Language Acquisition*, 39(4), 653-679.
- Nation, I. S. P. (2000). Learning vocabulary in lexical sets: Dangers and guidelines. *TESOL Journal*, 9(2), 6-10.
- Nation, I. S. P. (2001). *Learning vocabulary in another language*. Cambridge: Cambridge University Press.
- Nation, I. S. P. (2007). The four strands. *Innovation in Language Learning and Teaching*, 1(1), 2-13.
- Nation, I. S. P. (2013). *Learning vocabulary in another language* (2nd ed.). Cambridge: Cambridge University Press.
- Papagno, C., & Vallar, G. (1992). Phonological short-term memory and the learning of novel words: The effect of phonological similarity and item length. *The Quarterly Journal of Experimental Psychology: Section A*, 44(1), 47-67.
- Pimsleur, P. (1967). A memory schedule. *The Modern Language Journal*, 51(2), 73-75.
- Roediger, H. L., & Karpicke, J. D. (2006). Test-enhanced learning: Taking memory tests improves long-term retention. *Psychological Science*, 17(3), 249-255.
- Rowland, C. A. (2014). The effect of testing versus restudy on retention: A meta-analytic review of the testing effect. *Psychological Bulletin*, 140(6), 1432-1463.
- Schmidt, R. W. (1990). The role of consciousness in second language learning. *Applied Linguistics*, 11(2), 129-158.
- Swain, M. (1985). Communicative competence: Some roles of comprehensible input and comprehensible output in its development. In S. M. Gass & C. G. Madden (Eds.), *Input in second language acquisition* (pp. 235-253). Rowley, MA: Newbury House.
- Swain, M. (1995). Three functions of output in second language learning. In G. Cook & B. Seidlhofer (Eds.), *Principle and practice in applied linguistics: Studies in honour of H. G. Widdowson* (pp. 125-144). Oxford: Oxford University Press.
- Tinkham, T. (1997). The effects of semantic and thematic clustering on the learning of second language vocabulary. *Second Language Research*, 13(2), 138-163.
- Uchihara, T., Webb, S., & Yanagisawa, A. (2019). The effects of repetition on incidental vocabulary learning: A meta-analysis of correlational studies. *Language Learning*, 69(3), 559-599.
- Webb, S. (2005). Receptive and productive vocabulary learning: The effects of reading and writing on word knowledge. *Studies in Second Language Acquisition*, 27(1), 33-52.
- Webb, S. (2007). The effects of repetition on vocabulary knowledge. *Applied Linguistics*, 28(1), 46-65.
- Wray, A. (2002). *Formulaic language and the lexicon*. Cambridge: Cambridge University Press.
- Ye, J., Su, J., & Cao, Y. (2022). A stochastic shortest path algorithm for optimizing spaced repetition scheduling. In *Proceedings of the 28th ACM SIGKDD Conference on Knowledge Discovery and Data Mining* (pp. 4381-4390). New York: ACM.
