# Lix

The speaking app that refuses to let you coast, catches your slips, and forces cold recall until you can actually talk.

Lix is a local-first, voice-native Android language tutor built in Kotlin and Jetpack Compose. Mandarin is the flagship language with offline word-level Pinyin, connected-speech tone sandhi, and pitch-contour scaffolding. Japanese and Spanish run through the same director, FSRS-5 skill graph, and episode engine.

## How it works

Most AI voice tutors wrap a single speech model in a prompt and let it dump vocabulary or rubber-stamp mistakes. Lix splits the runtime into four planes:

- **Audio and floor plane:** 16 kHz mono PCM capture with hardware AEC, 24 kHz low-latency playback with fast barge-in flush, Bluetooth hot-swap, and stage-adaptive silence gating (`1,400 ms` grace down to `700 ms`).
- **Voice actor plane:** `gemini-4-live` over WebSocket handles natural prosody, persona, and in-scene dialogue with zero authority over curriculum or mastery state.
- **Pedagogical director plane:** Deterministic Kotlin FSM (`PedagogicalDirector`), Spoken FSRS-5 scheduler, local CC-CEDICT Mandarin phonetics/sandhi engine, silent backstage `[DIRECTOR]` steering, and blind raw-audio turn auditing.
- **Audio-first UI plane:** Masked live tutor transcripts (tap to peek Pinyin and 5-level Chao contours), verbally self-sufficient scene props with mid-scene twists, and local Whisper Hints.

See [docs/architecture/pedagogy-v2-blueprint.md](docs/architecture/pedagogy-v2-blueprint.md) and [docs/research/README.md](docs/research/README.md) for the design specification and empirical call audits.

The [agent code quality roadmap](docs/architecture/agent-code-quality-roadmap.md) describes planned verification work and how to evaluate it.

## Quick start

Requirements: Java 21, Android SDK 36 (`minSdk 29`), and a Google AI Studio Gemini API key.

1. Copy [local.properties.example](local.properties.example) to `local.properties` and set your Android SDK path and `GEMINI_API_KEY` (or enter the key in the app's Settings sheet):

   ```bash
   cp local.properties.example local.properties
   ```

2. Build and run JVM tests, Android Lint and Python tooling tests (requires Python 3.10+).

   ```bash
   make check
   ```

3. Build and install on a connected Android device:

   ```bash
   make dev-install
   ```

## License and attributions

- Source code is licensed under [GPLv3](LICENSE).
- The bundled Mandarin lexicon (`app/src/main/assets/lexicon/mandarin_pinyin.tsv`) is derived from CC-CEDICT and remains licensed under CC BY-SA 4.0.
- On-device pitch detection uses [SwiftF0](https://github.com/lars76/swift-f0) (`app/src/main/assets/models/swift_f0.onnx`), licensed under MIT. See [NOTICE](NOTICE) for full attribution details.
