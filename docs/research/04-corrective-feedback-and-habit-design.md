# Oral corrective feedback, L1 tapering, and habit design for Lix

Live dogfooding of Lix in Session 9 (Day 1 Mandarin on Gemini Live) exposed two linked pedagogical failures that prompt-only voice tutors exhibit by default:

1. **Sycophantic rubber-stamping.** At turn 36, the tutor asked the learner to say `你还好吗` ("Are you okay?"). At turn 37, the learner dropped `还` and said `你好吗` ("How are you?"). At turn 38, the tutor replied `"Clear."` and introduced another new phrase. On earlier Mandarin and Japanese calls, the model routinely praised incomplete or English-mixed turns with `"Spot on! Perfect!"` and ignored English fallbacks like `"Thanks."` minutes after teaching `谢谢`.
2. **Flow-breaking overcorrection risk.** Tightening a raw system prompt to "correct every mistake" swings to the opposite failure: interrupting mid-utterance, lecturing on grammar rules, and spiking speaking anxiety.

This report synthesizes second language acquisition (SLA) meta-analyses, L1-use research, foreign language anxiety studies, and Self-Determination Theory (SDT) into two buildable specifications for Lix: a **Corrective Feedback Policy Matrix** and an **L1-to-L2 Tapering Schedule**, designed for Lix's split architecture (a real-time Voice Actor governed by a deterministic Pedagogical Director and SQLite learner memory).

---

## 1. Oral corrective feedback taxonomy and empirical evidence

### 1.1 The six feedback moves and the recast paradox

Lyster and Ranta (1997) analyzed 18.3 hours of interaction in primary-level French immersion classrooms and classified teacher oral corrective feedback (OCF) into six moves. They also tracked **uptake** (an immediate learner utterance reacting to the feedback) and **repair** (whether the learner actually corrected the error).

| Feedback type | Mechanism | Share of teacher moves (Lyster & Ranta, 1997) | Learner uptake rate | Primary cognitive effect |
| :--- | :--- | :--- | :--- | :--- |
| **Recast** | Reformulate the error implicitly while keeping meaning | 55% | 31% | Models the target form without breaking flow; often missed as mere confirmation |
| **Elicitation** | Prompt learner to complete or self-repair (`"How do we say...?"`, strategic pause) | 14% | 100% | Forces active retrieval and self-repair |
| **Clarification request** | Signal non-comprehension (`"Sorry?"`, `"Say that again?"`) | 11% | 88% | Signals communicative breakdown; pushes output modification |
| **Metalinguistic feedback** | Give a hint or question about form without supplying the answer (`"One syllable missing"`) | 8% | 86% | Directs conscious attention to a specific form gap |
| **Explicit correction** | State an error occurred and supply the correct form directly | 7% | 50% | Eliminates ambiguity; supplies negative evidence, lower self-repair demand |
| **Repetition** | Repeat the learner's erroneous utterance with stressed rising intonation | 7% | 78% | Isolates the exact error slot without giving away the answer |

Lyster and Ranta's core finding is the **recast paradox**. Teachers reached for recasts 55% of the time because recasts feel polite and keep conversation moving, yet recasts produced the lowest learner uptake (31%). Because recasts supply the corrected form while preserving conversational meaning, learners routinely interpret them as agreement with what they said rather than correction of how they said it.

Two foundational SLA mechanisms explain why Lix's Session 9 rubber-stamping produced poor recall:

- **Noticing Hypothesis (Schmidt, 1990).** Learners cannot convert input into stored intake without consciously registering a gap between their output and the target form. A sycophantic `"Clear."` or `"Perfect!"` actively suppresses noticing.
- **Output Hypothesis (Swain, 1995).** Speaking drives acquisition through three functions: noticing gaps when trying to express meaning, testing hypotheses against interlocutor feedback, and examining language form explicitly. Passive repetition (`"Repeat after me"`) and unchallenged English fallbacks bypass all three functions.

### 1.2 Meta-analytic effect sizes and proficiency interactions

Three major quantitative syntheses resolve which feedback move actually produces durable spoken gains, and for whom.

**Classroom meta-analysis (Lyster & Saito, 2010).** Synthesizing 15 classroom studies (N = 827), Lyster and Saito found strong, durable overall effects for oral corrective feedback (mean between-group d = 0.74). Broken down by move:

- **Prompts** (elicitation, clarification requests, metalinguistic clues, and error repetition grouped together because they withhold the answer and demand self-repair): **d = 0.83**
- **Explicit correction:** **d = 0.84** (high point estimate, though confidence intervals overlapped both prompts and recasts due to smaller sample counts)
- **Recasts:** **d = 0.53**

In within-group contrasts, prompts outperformed recasts significantly. Feedback effects were also largest on free constructed spoken responses rather than controlled judgment tests.

**Broader SLA meta-analysis (Li, 2010).** Synthesizing 33 experimental and quasi-experimental studies published between 1988 and 2007, Li compared implicit feedback (primarily recasts) against explicit feedback (explicit correction and metalinguistic feedback):

- **Explicit feedback** produced larger immediate gains (effect sizes roughly 0.69 to 0.87 across models and sub-categories).
- **Implicit feedback** produced smaller initial gains but maintained steady medium effects (roughly 0.44 to 0.54) on short- and long-term delayed post-tests.

**Implicit vs. explicit knowledge transfer (Ellis, Loewen, & Erlam, 2006).** Testing low-intermediate ESL learners on the English regular past tense `-ed`, Ellis et al. compared recasts against metalinguistic explanations across three tests (oral imitation for implicit knowledge; untimed grammaticality judgment and metalinguistic knowledge for explicit knowledge) one day and two weeks post-treatment. Metalinguistic feedback outperformed recasts on both explicit tests and on the delayed oral imitation test, refuting the assumption that implicit recasts are automatically better at building implicit spoken skill.

**Proficiency changes the optimal move (Ammar & Spada, 2006).** Ammar and Spada directly tested whether feedback effectiveness depends on baseline proficiency ("One size fits all?"). Prompts beat recasts overall, but the advantage came almost entirely from **low-proficiency learners**, who gained substantially more from prompts than recasts. **High-proficiency learners** benefited equally from both prompts and recasts because they already had enough internal representation of the language to spot what a recast changed.

**Implication for Lix:** Recasts are not a valid primary correction tool for Day 1 to A2 learners when the error hits an active target word, a dropped syllable (`你还好吗` -> `你好吗`), or an English fallback on a known phrase. Beginners lack the linguistic bandwidth to decode an implicit reformulation. Lix should default to **prompts** (especially elicitation, rising-stress repetition, and short in-character clarification requests) for known or active target items, and reserve **recasts** for non-target errors, high-proficiency fluency turns, and high-anxiety recovery.

### 1.3 Feedback timing: immediate vs. delayed

SLA timing studies test whether feedback works better during communicative interaction (immediate) or after the task finishes (delayed):

- **Li, Zhu, and Ellis (2016)** taught EFL learners the English past passive through communicative oral tasks and compared immediate feedback (a prompt followed by a recast if needed during the task) against delayed feedback (the same feedback delivered after task completion). Both conditions beat the control group, but **immediate feedback held a clear advantage** on explicit knowledge gains. Short temporal distance lets learners compare their utterance against the target while their original wording is still active in working memory, and lets them reuse the repaired form in later turns of the same task.
- **Quinn (2014)** compared immediate and delayed oral feedback on English passives and found **no statistically significant difference** between the two timings, showing that deferred review remains effective when immediate interruption would overload working memory or break narrative flow.

**Timing rule for Lix:** Separate *mid-utterance* interruption from *turn-end* immediate feedback.

1. **Never interrupt mid-sentence.** Wait for server `ACTIVITY_END` (63 ms to 231 ms in Session 9) before evaluating or responding.
2. **Use turn-end immediate feedback** (within the very next conversational turn) for meaning-breaking errors, dropped syllables on the current session's 3-5 target phrases, and L1 fallbacks on known words.
3. **Use delayed post-call feedback** (saved by `GeminiPostSessionAnalyzer` to SQLite and surfaced on the post-call review card) for secondary grammar errors outside the active target set, recurring tone or phonetic patterns that need slow isolated listening, and explicit explanations longer than one sentence.

---

## 2. Strategic L1 bridge and tapering schedule

### 2.1 Principled L1 use vs. Day 1 immersion dogma

Childhood school immersion works over thousands of hours paired with physical pointing, classroom routines, and peers. An adult on a 3-to-5-minute phone call with zero visual props and zero words in Mandarin or Japanese faces a completely different information bottleneck.

Macaro (2001) mapped three pedagogical stances on first language (L1) use:

- **Virtual position:** Exclude L1 completely to mirror monolingual immersion.
- **Maximal position:** Treat L2-only as the ideal and view any L1 fallback as a guilty compromise.
- **Optimal position:** Use L1 deliberately when evidence shows it speeds comprehension or form-meaning mapping, while protecting L2 input and output volume.

Empirical studies consistently back the optimal position for beginners, paired with strict upper bounds:

- **Efficient meaning mapping (Nation, 2003; Tian & Macaro, 2012).** Nation (2003) divides a course into four balanced strands: meaning-focused input, meaning-focused output, language-focused learning, and fluency development. He argues that L1 belongs inside *language-focused learning* because a one-second L1 gloss conveys exact meaning far more accurately than convoluted L2 circumlocution, freeing time for L2 practice. Tian and Macaro (2012) tested this directly with 80 Chinese university EFL learners in a lexical focus-on-form experiment: teacher codeswitching to L1 translation equivalents produced better immediate vocabulary learning than strictly L2-only explanations. Notably, that advantage held primarily on the immediate post-test, confirming that L1 glossing accelerates initial encoding but still requires subsequent L2 retrieval to stick.
- **Affective floor vs. target-language ceiling (Levine, 2003; Turnbull, 2001; Littlewood & Yu, 2011; ACTFL, 2010).** Levine (2003) documented that rigid target-language-only policies raise anxiety for early-stage learners when instructions or meanings become opaque. Littlewood and Yu (2011) recommended restricting L1 to bounded support functions (clarifying complex meaning, quick comprehension checks, brief task setup) while keeping L2 as the primary medium of communication. Turnbull (2001) warned that unprincipled L1 use easily balloons and starves learners of L2 input. At the ceiling, the ACTFL (2010) position statement sets **90%+ target language use** as the standard benchmark once learners can sustain communication inside the L2.

### 2.2 Lexical coverage thresholds drive the taper

Tapering L1 by arbitrary week numbers fails because learners study at different paces and languages differ sharply in cognate overlap (a Dutch/English speaker learning French starts with hundreds of cognates; the same learner in Mandarin or Japanese starts near zero). The right control variable is **verified spoken lexical coverage**:

- **Nation (2006)** calculated from British National Corpus frequency lists that unassisted listening at **98% lexical coverage** (one unknown word per 50) requires roughly **6,000 to 7,000 word families** (8,000 to 9,000 for reading).
- **van Zeeland and Schmitt (2013)** tested actual L2 listening comprehension across coverage levels and found that **95% lexical coverage** is enough for adequate comprehension of informal spoken narratives, lowering the vocabulary target to roughly **2,000 to 3,000 word families**.

Inside a constrained Lix micro-scene (ordering coffee, checking into a hotel), the Pedagogical Director does not need 2,000 words to hit 95% scene coverage. It only needs the tutor's L2 turns to stay within the learner's known words plus 1-2 new target items per scene. Early on, L1 bridges the gap outside those 3-5 active scene words so the learner always understands the stakes of the conversation. As the learner's SQLite count of **cold-recalled items** grows, the Director systematically removes L1 permissions.

### 2.3 Lix L1-to-L2 tapering schedule

Lix should bind L1 tapering to **verified cold-recall mastery** (items retrieved unprompted at least 24 hours after introduction), while enforcing one invariant from Turn 1 onward: **asymmetric L1 tolerance**. The tutor may use brief L1 to introduce a new phrase or rescue a breakdown, but once an item is in the active session set or marked `mastered`, the tutor never silently accepts an L1 substitute from the learner.

| Stage | Verified cold-recall items (SQLite) | Tutor L2 speech share | Permitted tutor L1 functions | Learner L1 fallback policy | Example tutor move (Mandarin / Japanese) |
| :--- | :--- | :--- | :--- | :--- | :--- |
| **Stage 0: Zero-base onboarding** (Day 1-3, non-cognate L2) | 0-30 | 35-45% | Scene setup (1 sentence), exact gloss of each new target phrase, concise phonetic/tone cue | **Active target / known word:** Immediate gentle elicitation. **Unknown word:** Supply target phrase + ask learner to use it in the turn. | User says `"Thanks."` after learning `谢谢`. Tutor: `"Try that in Mandarin for the barista. How do you say thank you?"` |
| **Stage 1: Survival micro-scenes** (A1-low) | 31-120 | 55-70% | Brief gloss of new word only; 1-line grammar contrast if learner fails twice | **Known word:** In-character clarification or short L1 nudge (`"In Mandarin?"`). **Unknown word:** Supply L2 word, elicit full L2 phrase. | User says `"One coffee, please"` in English after learning `一杯咖啡`. Tutor: `"听不懂英文哦. How do you ask for one coffee?"` |
| **Stage 2: Scene builder** (A1-high to A2-low) | 121-350 | 75-85% | Single-word L1 gloss inside an L2 sentence (sandwich method: L2 -> L1 gloss -> L2); emergency confusion rescue | **Known word:** L2-only prompt (`"用中文说？"` / `"日本語で？"`). **Unknown word:** Explain in simple L2 first; fall back to 1-word L1 gloss only after 1 failed check. | User slips into `"Because I'm tired"` after knowing `累`. Tutor stays in L2: `"用中文怎么说？因为你...？"` |
| **Stage 3: Conversational** (A2-high to B1) | 351-900 | 90-95% (ACTFL target) | Explicit opt-in rescue (`"How do you say X?"`) or rare abstract nuance | **Known word:** Stay fully in-character in L2; feign polite confusion or prompt in L2. **Unknown word:** Paraphrase in known L2 words first. | Tutor stays 100% in L2; provides L1 gloss only if learner explicitly triggers help or fails two L2 paraphrases. |
| **Stage 4: Immersion** (B1+) | 900+ | 98-100% | Post-call review card only (zero live L1 unless user toggles help) | Full in-character L2 negotiation of meaning and circumlocution prompts. | Fully natural L2 conversation; subtle errors logged to post-call review rather than breaking scene. |

**Why the sandwich method beats split sentences in Stages 1-2.** When L1 glosses are needed, wrapping the gloss inside L2 (`"冰的，iced，冰美式"`) anchors the phonological form at both ends of working memory and prevents the conversation from drifting back into an English chat.

---

## 3. Foreign language speaking anxiety, sycophancy, and habit psychology

### 3.1 Speaking anxiety and the AI voice tutor advantage

Horwitz, Horwitz, and Cope (1986) defined **Foreign Language Classroom Anxiety** as a situation-specific construct distinct from general trait anxiety, measured by the 33-item Foreign Language Classroom Anxiety Scale (FLCAS). It has three components:

1. **Communication apprehension** (discomfort speaking or being understood).
2. **Test anxiety** (fear of failing formal evaluation).
3. **Fear of negative evaluation** (worry about social judgment from peers or teachers).

Anxiety directly alters how learners process corrective feedback:

- **Sheen (2008)** found that learners with lower language anxiety produced more modified output and gained more from recasts than high-anxiety learners, showing that anxiety consumes the working-memory capacity needed to notice a correction.
- **Rassaei (2015)** studied 101 EFL learners split into high- and low-anxiety groups receiving either recasts or metalinguistic feedback. Low-anxiety learners gained more from metalinguistic feedback, whereas **high-anxiety learners gained significantly more from recasts** because implicit reformulations carry lower face threat and lower affective load.

Recent empirical work on voice-capable AI tutors shows a structural advantage that Lix can exploit:

- **Tai and Chen (2024, *Computer Assisted Language Learning*)** found that speaking practice with an intelligent personal assistant lowered adolescent EFL learners' fear of mistakes and improved speaking proficiency.
- **Tai and Chen (2024, *Computers & Education*)** found that generative AI chatbot speaking sessions created a low-anxiety practice environment that boosted confidence and willingness to speak.
- **Wang, Zou, Du, and Wang (2024, *System*)** ran a controlled study with Chinese university EFL learners comparing classroom-only practice against voice/text generative AI chatbots. Learners using the avatar-supported voice chatbot showed statistically significant gains in **Willingness to Communicate (WTC)** and **Self-Perceived Communicative Competence (SPCC)** alongside reduced **Foreign Language Speaking Anxiety (FLSA)**. Short-term objective speaking test scores, however, did **not** differ significantly across groups.

That last result is the exact trap Lix must avoid. An AI voice tutor removes fear of social judgment out of the box, which makes calls feel pleasant. Without structured corrective prompts and active retrieval, pleasant calls produce confidence without real acquisition. At the same time, Rassaei (2015) sets the safety valve: when the Pedagogical Director detects acute learner frustration or high-anxiety signals (two failed retries on the same turn, repeated `"I don't know"`, or long silence), it must immediately downgrade from prompts to a warm recast and move the scene forward.

### 3.2 Why sycophantic praise damages learning and credibility

Hattie and Timperley (2007) synthesized 12 meta-analyses on educational feedback. Across all forms, feedback averaged a high effect size of **d = 0.79**. When broken into four levels (task, process, self-regulation, and self), **self-level praise** (`"Good job!"`, `"You're a natural!"`, `"Spot on! Perfect!"`) performed near the bottom at roughly **d = 0.12**, well below the typical baseline effect of a year of schooling (d = 0.40). Self-level praise carries no task information (how well the form matched) and no feed-forward guidance (what to adjust next).

In voice LLMs, RLHF-trained sycophancy adds a second failure mode: **false confirmation**. When an adult learner knows they stumbled over `你还好吗` and the tutor replies `"Clear."` or `"Perfect!"`, two things break simultaneously:

1. The learner misses the phonetic correction (zero noticing).
2. The learner stops trusting the tutor's evaluation, which destroys the competence signal when they genuinely get something right later.

**Lix rule on positive feedback:** Ban generic self-level praise (`"Perfect!"`, `"Amazing!"`, `"Spot on!"`, `"You're doing great!"`). Replace it with **task-level confirmation** and **in-scene consequence**:

- On a clean cold recall, confirm naturally inside the roleplay (`"好，一杯冰美式马上就好"`, where the barista acts on the order because you said it right) or give a brief, specific 2-to-4-word task check (`"对，四声很准"` / `"Got the 还好 this time"`).
- Real communicative success inside a scene is the cleanest competence signal available.

### 3.3 Self-Determination Theory and habit design without streak manipulation

Lix targets learners who want natural, cumulative progress rather than Duolingo-style streak anxiety. Self-Determination Theory (Ryan & Deci, 2000) and its SLA validation by Noels, Pelletier, Clément, and Vallerand (2000) show that sustained language learning relies on **intrinsic motivation** and **identified regulation** (personally valuing fluency), sustained by three psychological needs:

- **Autonomy:** Choosing what to practice, when to speak, and how hard to push.
- **Competence:** Feeling measurable, honest mastery over real communicative challenges.
- **Relatedness:** Feeling social connection inside meaningful interactions.

The empirical literature on gamification and streaks explains why conventional mobile-app mechanics erode those needs over time:

- **The undermining effect (Deci, Koestner, & Ryan, 1999).** Across 128 experiments, expected, tangible, performance-contingent extrinsic rewards consistently reduced free-choice intrinsic motivation once the reward became salient.
- **Leaderboards and badges backfire longitudinally (Hanus & Fox, 2015).** In a 16-week longitudinal classroom study, students assigned to a gamified course with badges and leaderboards showed lower intrinsic motivation, lower satisfaction, and lower final exam scores than the non-gamified control group, mediated by declining intrinsic motivation.
- **Narrative beats bare points (Sailer & Homner, 2020).** A meta-analysis of gamified learning found modest positive average effects (cognitive g = 0.49, motivational g = 0.36, behavioral g = 0.25), but highlighted that **game fiction and narrative framing** drove stronger behavioral and cognitive gains than isolated point/badge layers.
- **Streaks manufacture artificial churn (Silverman & Barasch, 2023; Lally et al., 2010).** Silverman and Barasch (2023) demonstrated that once a tracker highlights an unbroken streak, preserving the counter becomes an independent goal. When the streak breaks, especially when users blame themselves, motivation drops sharply and users frequently quit the activity altogether. Compare that with Lally, van Jaarsveld, Potts, and Wardle (2010), who tracked 96 people forming real-world daily habits: automaticity took a **median of 66 days** (range 18 to 254 days), and **missing a single day did not materially reduce habit formation**. A resetting streak counter punishes a biologically harmless one-day lapse by triggering a quitting spiral.

**Four evidence-backed habit mechanisms for Lix:**

1. **Cold-recall mastery proof (Competence + Testing Effect).** Roediger and Karpicke (2006) showed that active retrieval from memory drives far stronger long-term retention than restudy, even though restudy feels easier in the moment. Lix's post-call summary should never display arbitrary XP. Instead, show verified cold-recall wins from SQLite: `"3 phrases recalled unprompted after 24h: 对不起, 没关系, 你还好吗"` and `"1 repaired in-call: 你还好吗 (kept 还)"`.
2. **Short episodic narrative missions (Relatedness + Fiction).** Grounded in Sailer and Homner (2020), structure calls as 3-to-5-minute recurring episodes with concrete stakes and persistent characters (e.g., Episode 1: Order coffee at Lin's shop; Episode 2: Come back the next day, change your order because it is hot outside, apologize when you bump a chair). Finishing a concrete mission provides natural closure and anticipation for the next episode.
3. **Implementation-intention anchors (Autonomy).** Gollwitzer (1999) showed that simple if-then plans (`"After morning coffee, I do one 3-minute Lix call"`) shift behavior initiation from willpower to an environmental cue. During onboarding, let the learner pick one daily anchor (commute, walk, morning coffee) and tie a single quiet, user-controlled reminder to that cue rather than guilt-inducing notification escalations.
4. **Non-punitive rolling rhythm instead of zero-reset streaks.** Show a rolling 7-day or 28-day consistency rhythm (e.g., `"4 active days this week"` or a quiet 28-day dot grid) with zero streak-loss penalty. Missing Tuesday leaves Monday, Wednesday, and Thursday intact, aligning the UI with Lally et al. (2010) instead of Silverman and Barasch's (2023) broken-streak cliff.

---

## 4. Lix corrective feedback policy matrix

The table below translates Sections 1-3 into deterministic rules enforced by Lix's **Pedagogical Director** over the real-time **Voice Actor**.

| Error / turn class | Learner stage / state | Move selected | Timing | Voice Actor execution pattern | Pedagogical Director & SQLite action |
| :--- | :--- | :--- | :--- | :--- | :--- |
| **1. Active target omission or substitution** (e.g., `你还好吗` -> `你好吗`) | Stages 0-2, low/normal anxiety | **Prompt: repetition + metalinguistic clue** (Lyster & Saito d = 0.83) | Turn-end immediate (after `ACTIVITY_END`) | Isolate the missing/wrong element without sycophancy: `"Almost. You said 你好吗, which means 'How are you?' Try adding 还 in the middle: 你还好吗?"` Wait for learner retry. | Block `mastered` increment; mark `needs_repair`. Allow max 2 retries; if repaired, mark `repaired_in_call` and schedule cold-recall check 2-4 turns later. |
| **2. Unnudged L1 fallback on a known or active item** (e.g., `"Thanks."` after learning `谢谢`) | Stages 0-3 | **Prompt: elicitation** (100% uptake in Lyster & Ranta, 1997) | Turn-end immediate | Do not accept the English word as complete. Stage 0-1: `"How do you say that in Mandarin?"` Stage 2-3: `"用中文怎么说？"` | Increment `l1_slip_count` for that lexical item; force re-queuing inside the current scene within 3 turns. |
| **3. Lexical gap on an unknown word** (learner uses L1 or asks `"How do you say X?"`) | Stages 0-2 | **Explicit supply + immediate output push** (Tian & Macaro, 2012) | Turn-end immediate | Supply the L2 form concisely (Stage 0-1: 1-word L1 gloss; Stage 2: sandwich method), then ask the learner to use it in the live scene turn. | Add item to session candidate list only if active session budget (<= 4-5 new items) allows; otherwise treat as one-off gloss without adding to drill load. |
| **4. Meaning-breaking tone or pronunciation error** (e.g., Mandarin tone changes word meaning) | Stages 0-4 | **Prompt: clarification request -> explicit contrast if retry fails** | Turn-end immediate | Act slightly puzzled in character or flag contrast concisely: `"Wait, did you mean mǎi (buy) or mài (sell)? Try the falling tone: mài."` | Log phonetic/tone tag (`tone_3_vs_4`) to SQLite struggle profile; attach audio clip timestamp for post-call listen-and-compare card. |
| **5. Intelligible accent / minor phonetic drift** (meaning is fully clear, not the session focus) | Stages 0-4 | **No live interruption** (or light conversational recast at Stages 3-4) | Deferred to post-call review | Keep the conversation moving naturally. Do not break scene momentum. | Record silently in `GeminiPostSessionAnalyzer`; surface on post-call review card only if the same drift occurs >= 3 times across sessions. |
| **6. Non-target grammar error during fluent L2 turn** (e.g., wrong measure word or particle outside scene focus) | Stages 1-4 | **Conversational recast** (Li, 2010 durable effect; preserves flow) | Turn-end immediate (embedded in reply) + deferred log | Naturally fold the corrected form into the reply (`"好，给你一杯咖啡"`) without stopping the scene. | Log recurring error pattern (> 2 sessions) so Director can promote it to a future session's explicit target. |
| **7. Repeated stall or high-anxiety signal** (>= 2 failed prompts on one item, `"I don't know"`, hesitation) | Any stage, elevated anxiety (Rassaei, 2015) | **Downgrade to warm explicit model / recast + advance scene** | Turn-end immediate | Drop prompt pressure immediately: `"No worries, it's 没关系. You'll hear it again soon. So, back at the counter..."` | Reset retry counter; keep item status `learning` (never penalize); schedule a lower-friction recognition turn later in the call. |
| **8. Clean cold recall** (unprompted L2 production of an item introduced >= 2 turns or >= 24h ago) | Any stage | **Task-level confirmation / in-scene progress** (Hattie & Timperley, 2007) | Turn-end immediate | Respond authentically in scene so the learner sees their words work; optional 2-word task note (`"Clean 还好"`). Zero generic `"Perfect! Amazing!"` fluff. | Advance FSRS / spaced-retrieval interval in SQLite; record as a verified cold-recall win for the post-call summary card. |

### Architectural guardrails for Lix's Pedagogical Director

Prompting Gemini Live alone cannot enforce this matrix reliably (as Session 9 proved). Five deterministic rules belong in the Android / side-channel Pedagogical Director:

1. **One-error-per-turn ceiling.** If a learner makes three errors in one utterance, the Director selects the single highest-priority error (Priority order: active target omission > L1 fallback on known word > meaning-breaking tone/phonetics > non-target grammar) and defers the rest.
2. **Two-retry circuit breaker.** Never allow the Voice Actor to loop on the same word more than twice. On attempt 3, inject a directive to supply the form calmly and advance the narrative beat.
3. **Transcript-verified mastery.** Never let the Voice Actor's subjective `"Great!"` mark a phrase mastered. Compare the ASR transcript (normalized Pinyin/Kana/text + tone markers where available) against the active target item before advancing SQLite mastery state.
4. **Sycophancy denylist in Voice Actor system prompt.** Explicitly forbid empty self-level praise (`"Perfect!"`, `"Spot on!"`, `"Amazing job!"`, `"Nailed it!"`) and forbid acknowledging an error turn with `"Clear."` or `"Good."`.
5. **Active-item budget lock.** Cap new items per 3-to-5-minute call at 3 to 5 phrases (down from Session 9's 17 phrases in 209 seconds) so the Director actually has enough turns to run elicitation prompts and 2-to-4-turn delayed cold-recall checks inside the same scene.

---

## 5. References

- ACTFL. (2010). *Use of the target language in the classroom* [Position statement]. American Council on the Teaching of Foreign Languages.
- Ammar, A., & Spada, N. (2006). One size fits all? Recasts, prompts, and L2 learning. *Studies in Second Language Acquisition*, 28(4), 543-574.
- Deci, E. L., Koestner, R., & Ryan, R. M. (1999). A meta-analytic review of experiments examining the effects of extrinsic rewards on intrinsic motivation. *Psychological Bulletin*, 125(5), 627-668.
- Ellis, R., Loewen, S., & Erlam, R. (2006). Implicit and explicit corrective feedback and the acquisition of L2 grammar. *Studies in Second Language Acquisition*, 28(2), 339-368.
- Gollwitzer, P. M. (1999). Implementation intentions: Strong effects of simple plans. *American Psychologist*, 54(7), 493-503.
- Hanus, M. D., & Fox, J. (2015). Assessing the effects of gamification in the classroom: A longitudinal study on intrinsic motivation, social comparison, satisfaction, effort, and academic performance. *Computers & Education*.
- Hattie, J., & Timperley, H. (2007). The power of feedback. *Review of Educational Research*, 77(1), 81-112.
- Horwitz, E. K., Horwitz, M. B., & Cope, J. (1986). Foreign language classroom anxiety. *The Modern Language Journal*, 70(2), 125-132.
- Lally, P., van Jaarsveld, C. H. M., Potts, H. W. W., & Wardle, J. (2010). How are habits formed: Modelling habit formation in the real world. *European Journal of Social Psychology*, 40(6), 998-1009.
- Levine, G. S. (2003). Student and instructor beliefs and attitudes about target language use, first language use, and anxiety: Report of a questionnaire study. *The Modern Language Journal*, 87(3), 343-364.
- Li, S. (2010). The effectiveness of corrective feedback in SLA: A meta-analysis. *Language Learning*, 60(2), 309-365.
- Li, S., Zhu, Y., & Ellis, R. (2016). The effects of the timing of corrective feedback on the acquisition of a new linguistic structure. *The Modern Language Journal*, 100(1), 276-295.
- Littlewood, W., & Yu, B. (2011). First language and target language in the foreign language classroom. *Language Teaching*, 44(1), 64-77.
- Lyster, R., & Ranta, L. (1997). Corrective feedback and learner uptake: Negotiation of form in communicative classrooms. *Studies in Second Language Acquisition*, 19(1), 37-66.
- Lyster, R., & Saito, K. (2010). Oral feedback in classroom SLA: A meta-analysis. *Studies in Second Language Acquisition*, 32(2), 265-302.
- Macaro, E. (2001). Analysing student teachers' codeswitching in foreign language classrooms: Theories and decision making. *The Modern Language Journal*, 85(4), 531-548.
- Nation, I. S. P. (2003). The role of the first language in foreign language learning. *Asian EFL Journal*.
- Nation, I. S. P. (2006). How large a vocabulary is needed for reading and listening? *The Canadian Modern Language Review*, 63(1), 59-82.
- Noels, K. A., Pelletier, L. G., Clément, R., & Vallerand, R. J. (2000). Why are you learning a second language? Motivational orientations and self-determination theory. *Language Learning*, 50(1), 57-85.
- Quinn, P. (2014). *Delayed versus immediate corrective feedback on orally produced passive errors in English* [Doctoral dissertation, University of Toronto].
- Rassaei, E. (2015). Oral corrective feedback, foreign language anxiety and L2 development. *System*, 49, 98-109.
- Roediger, H. L., III, & Karpicke, J. D. (2006). Test-enhanced learning: Taking memory tests improves long-term retention. *Psychological Science*, 17(3), 249-255.
- Ryan, R. M., & Deci, E. L. (2000). Self-determination theory and the facilitation of intrinsic motivation, social development, and well-being. *American Psychologist*, 55(1), 68-78.
- Sailer, M., & Homner, L. (2020). The gamification of learning: A meta-analysis. *Educational Psychology Review*, 32(1), 77-112.
- Schmidt, R. (1990). The role of consciousness in second language learning. *Applied Linguistics*, 11(2), 129-158.
- Sheen, Y. (2008). Recasts, language anxiety, modified output, and L2 learning. *Language Learning*, 58(4), 835-874.
- Silverman, J., & Barasch, A. (2023). On or off track: How (broken) streaks affect consumer decisions. *Journal of Consumer Research*.
- Swain, M. (1995). Three functions of output in second language learning. In G. Cook & B. Seidlhofer (Eds.), *Principle and practice in applied linguistics: Studies in honour of H. G. Widdowson*. Oxford University Press.
- Tai, T.-Y., & Chen, H. H.-J. (2024). The impact of intelligent personal assistants on adolescent EFL learners' speaking proficiency. *Computer Assisted Language Learning*, 37(5-6), 1224-1251.
- Tai, T.-Y., & Chen, H. H.-J. (2024). Improving elementary EFL speaking skills with generative AI chatbots: Exploring individual and paired interactions. *Computers & Education*, 220, 105112.
- Tian, L., & Macaro, E. (2012). Comparing the effect of teacher codeswitching with English-only explanations on the vocabulary acquisition of Chinese university students: A lexical focus-on-form study. *Language Teaching Research*, 16(3), 367-391.
- Turnbull, M. (2001). There is a role for the L1 in second and foreign language teaching, but... *The Canadian Modern Language Review*, 57(4), 531-540.
- van Zeeland, H., & Schmitt, N. (2013). Lexical coverage in L1 and L2 listening comprehension: The same or different from reading comprehension? *Applied Linguistics*, 34(4), 457-479.
- Wang, C., Zou, B., Du, Y., & Wang, Z. (2024). The impact of different conversational generative AI chatbots on EFL learners: An analysis of willingness to communicate, foreign language speaking anxiety, and self-perceived communicative competence. *System*, 127, 103533.
