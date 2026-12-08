# Lix pedagogy and systems research library

This folder captures the empirical dogfooding audits and peer-reviewed research that govern Lix's product and architecture decisions. Every major design choice in the app should trace back to observed device telemetry or cited SLA, cognitive psychology, and HCI evidence.

## Documents

1. [00-session-09-empirical-audit.md](00-session-09-empirical-audit.md)
   Real-device audit of Session 9 (Pixel 10 Pro, `gemini-4-live`, `cmn-CN`, 209.65 s, 41 turns). Confirms our Phase 1-3 audio transport wins while documenting five prompt-only tutoring failures: 17 new phrases in 3.5 minutes, 16/20 echo-parrot turns, raw unscaffolded Hanzi on Day 1, a missed omitted syllable (`你还好吗` -> `你好吗`) praised as `"Clear."`, and zero situational stakes.
2. [01-sla-spoken-immersion-and-retrieval.md](01-sla-spoken-immersion-and-retrieval.md)
   Working memory limits (Cowan 2001; Baddeley et al. 1975), retrieval practice vs immediate echo (Karpicke & Roediger 2007, 2008; Bjork & Bjork 1992; Rowland 2014), thematic vs taxonomic clustering (Tinkham 1997; Nation 2000), within-session graduated recall (Pimsleur 1967; Nakata 2015, 2017), and spoken FSRS-5 adaptation (Ye, Su, & Cao 2022; Laufer & Goldstein 2004).
3. [02-tonal-phonetics-and-script-scaffolding.md](02-tonal-phonetics-and-script-scaffolding.md)
   Direct evidence on Day 1 Hanzi vs Pinyin cognitive load (Sweller 1988; Packard 1990; Diao, Chandler, & Sweller 2007; Lee & Mayer 2018; Chung 2002), Pinyin spelling traps (Bassetti 2006, 2007), why explicit pitch contours beat arbitrary tone colors (Godfroid, Lin, & Ryu 2017), staged blocked-to-HVPT voice training (Wang et al. 1999, 2003; Perrachione et al. 2011), sandhi-aware Chao T-value scoring, and on-device SwiftF0 ONNX pitch tracking (Nieradzik 2025).
4. [03-voice-native-ai-pedagogy-and-market.md](03-voice-native-ai-pedagogy-and-market.md)
   Competitive teardown of Speak, Langua, Praktika, Duolingo Max, Natulang, Superfluent, Pimsleur, and ChatGPT Voice; 2024-2026 AIED/CHI architectures (LearnLM, ES-LLMS, Mind-Paced Speaking, EduFrameTrap, ConversAR, Game-Master TBLT); decoupled Voice Actor + Pedagogical Director orchestration via Gemini Live `NON_BLOCKING` directives; and interactive Compose scene props.
5. [04-corrective-feedback-and-habit-design.md](04-corrective-feedback-and-habit-design.md)
   Oral corrective feedback meta-analyses (Lyster & Ranta 1997; Lyster & Saito 2010; Li 2010; Ammar & Spada 2006; Li, Zhu, & Ellis 2016), anxiety circuit breakers (Rassaei 2015; Wang et al. 2024), why sycophantic praise fails (Hattie & Timperley 2007), lexical-coverage-driven L1-to-L2 tapering (Nation 2003, 2006; van Zeeland & Schmitt 2013), and anti-streak habit design (Deci et al. 1999; Lally et al. 2010; Silverman & Barasch 2023; Sailer & Homner 2020; Gollwitzer 1999).

## Non-negotiable design invariants

Every v2 architecture change in Lix must obey these eight evidence-backed constraints:

1. **Decouple pedagogy from the voice model.** Never ask `gemini-4-live` to manage pacing, spaced retrieval, or mastery state via a monolithic prompt. Enforce budgets, intervals, and error policies in a deterministic Kotlin `PedagogicalDirector` backed by SQLite and an async auditor.
2. **Hard working-memory budget.** Cap new items at 3 to 4 chunks per 5-minute Mandarin/Japanese call (4 to 6 for Spanish), each <= 2.0 s spoken, grouped thematically rather than taxonomically, spaced >= 45 s apart.
3. **3:1 retrieval-to-intro ratio.** Immediate `T0` echo is a motor check only and never counts as retrieval. Every new chunk must clear `R1` (20-35 s), `R2` (90-150 s recombined), and `R3` (240-300 s cold exit roleplay), plus 2 cross-session unassisted cold recalls (onset <= 3.0 s) before graduating in FSRS-5.
4. **Audio-first, progressively faded script.** Blur or hide live streaming text while the tutor speaks on Stages 0-1. Tap-to-peek reveals tone-marked Pinyin + explicit pitch contour glyphs (not rainbow color legends), fading into Hanzi + Ruby and then Hanzi-only per-item as SQLite mastery rises.
5. **Prompt-first feedback with a 2-retry anxiety circuit breaker.** Never interrupt mid-sentence. Use turn-end prompts (not recasts) on active target omissions and known L1 slips, cap at 1 error per turn, ban self-level praise (`"Perfect!"`, `"Spot on!"`), and downgrade to a warm recast after 2 failed retries.
6. **Grounded micro-scenes with real friction.** Replace open small talk and 3D avatars with lightweight Compose scene props (menus, receipts, maps) containing one concrete snag per 4-minute episode.
7. **Dual-track native audio and acoustic verification.** Keep Gemini Live for fluid dialogue; use cached native TTS clips (blocked single-talker early -> 4-6 voice HVPT later) and local SwiftF0 + sandhi-normalized pitch overlays for post-call 30-second Replay & Fix drills.
8. **Competence over streaks.** Bind L1-to-L2 tapering to verified cold-recall mastery count, and replace zero-resetting streaks with cold-recall wins, episodic stories, user-chosen cue anchors, and a non-punitive 28-day rolling rhythm.

See [pedagogy-v2-blueprint.md](../architecture/pedagogy-v2-blueprint.md) for the concrete Kotlin and Android implementation plan built from this library.
