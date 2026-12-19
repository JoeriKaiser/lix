# Agent code quality roadmap

**Proposed on 2026-12-18 against `2a82df2`.** Implementation and pilot results are recorded below. Follow
[AGENTS.md](../../AGENTS.md) for today's commands and the
[blueprint](pedagogy-v2-blueprint.md) for runtime contracts.

The goal is to catch mistakes that change a learner's experience or saved progress
and to measure which checks help agents prevent them. Keep the existing Kotlin,
manual DI, SQLite and Gemini contracts. No schema migration, model change or
general refactoring is part of this work.

## Delivery order

Each row is a separately reviewable change. Its evidence belongs with the change.

| Step | Depends on | Completion evidence |
| --- | --- | --- |
| 1A. Local and CI verification | Current branch | Both run the same checks. A warm build catches changed inputs. |
| 1B. Android test runner | 1A | Disposable API 29 and 36 runs report actual test results, including a deliberate failure in isolation. |
| 1C. Repository and steering tests | 1A, 1B for SQLite | Shared cases agree on both implementations. Known bad behavior fails for the intended reason. |
| 1D. Review changes to checks | 1A | Fixture diffs demonstrate what triggers a warning and what stays quiet. |
| 2. Historical evaluation | 1C, 1D | Reproducible baseline, valid controls and a measured reviewer trial. |
| 3. Kotlin feedback | 2 | Paired results and a keep, revise or remove decision per tool. |
| 4. Runtime and UI verification | 1B, 1C | Device matrix, lifecycle traces and comparable audio measurements. Can run alongside 2 and 3. |

## 1. Make verification trustworthy

### 1A. One host check

- Record the current clean and warm results, elapsed time and toolchain. Use a
  checkout without secrets. Keep the debug build, JVM tests and zero-warning lint
  in [make check](../../Makefile), add the existing Python discovery command,
  and have [CI](../../.github/workflows/ci.yml) call that target. Keep device
  checks separate. Update help, the README, guide and blueprint with command changes.
- Declare the files read directly by JVM tests as Gradle inputs. Include the
  guide, Makefile, linked local paths, episode JSON, lexicon and the source files
  scanned by [RepoInvariantsTest](../../app/src/test/java/com/lix/app/architecture/RepoInvariantsTest.kt).
  Cover deletions as well as edits. Keep build outputs, personal files and backups out.
- In a temporary checkout, warm the cache, then independently break a guide link,
  rename a referenced Make target, invalidate an episode and alter a tested lexicon
  entry. Each must fail the relevant test without cleaning or forcing a rerun.
  Restore each input and verify green. Confirm a failing Python test fails CI too.

### 1B. Run the existing Android suite early

Provision fresh API 29 and 36 emulators in separate CI jobs. Pin each job to its
own emulator serial, check the API and use synthetic data with no Gemini key.
Retain the protected `make android-test` path and backups on physical devices.
Never enable the wipe override on a shared device or rely on historical build
scripts to enforce today's safety rules.

Validate instrumentation output as well as process status. Fail on failed tests,
a crashed runner, timeout, empty discovery or missing completion. Test that parser
with saved synthetic outputs, then prove a failing assertion makes the emulator
job red. On both APIs require passing migration, SQLite contract, preferences and
Compose suites. Keep sanitized counts and failed test IDs. Treat an emulator boot
failure as infrastructure failure and preserve the original result across retries.

### 1C. Prove the tests discriminate

**Session summaries.** Preserve the production fallback used at
[call startup](../../app/src/main/java/com/lix/app/session/VoiceSessionController.kt).
When structured memory is unavailable, use the most recent non-empty original
summary for that language by start time, or null. Annotations remain available in
history. Keep SQLite's existing `summary != ''` semantics. Equal start times have
no specified tie-break for this query, so avoid asserting one.

Run one set of test-only contract cases through JVM and instrumentation adapters.
Keep existing checks for transcripts, language isolation, counters, skills,
scorecards and data version. Use an isolated test database. Exercise this sequence
with different start times and out-of-order saves.

| State | Expected Mandarin fallback |
| --- | --- |
| Only Spanish sessions | null |
| Mandarin original A, later annotated B | A |
| Newer Mandarin original empty, annotation C | A |
| Newest Mandarin original D, older session saved last | D |

Demonstrate the failures in the [shared fake](../../app/src/test/java/com/lix/app/fakes/TestFakes.kt)
and the [controller test's private repository](../../app/src/test/java/com/lix/app/session/VoiceSessionControllerTest.kt).
Delegate ordinary reads and writes to the shared fake while retaining the controller
tests' suspended-save and failure controls. Verify structured memory still takes
precedence and history still displays annotations.

**Steering.** Add paired deterministic cases alongside the
[30 seeded simulations](../../app/src/test/java/com/lix/app/session/DirectorEventOrderSimulationTest.kt).
Start with a tutor turn that produces exactly one directive while idle. Replay
with learner speech active at `TurnComplete`. Run the collector before sending
`VoiceActivity(false)`. Assert the Director observed the tutor turn, no directive
was sent during speech and ending speech alone emitted none. Record the seed,
event types and virtual times on failure. Keep existing late-verdict and
once-only grading tests.

In an isolated copy allow steering during that overlap, then confirm the new
assertion fails. Restore the original code and rerun. A compilation error or a
test that always sees silence does not count. Use this same before/after proof
for reproducible bug fixes. For intermittent faults save a redacted trace,
attempt count and remaining uncertainty.

### 1D. Identify weakened checks

Compare against the PR merge base. Report file, line and reason for deleted or
disabled tests, removed assertions, changed human-owned expectations, fewer
simulation seeds, new suppressions, relaxed lint or missing CI checks. Run the
comparison from trusted base code with read-only permissions. Never print raw
diffs containing secrets. Report a missing base as unavailable.

Test each category plus clean additions, moves and formatting. Keep ambiguous
changes advisory. A reviewer should record the reason and replacement evidence
for intentional relaxations. Preserve existing required checks. Summarize the
behavior changed, checks run and unverified risks once in the PR.

## 2. Measure agents against Lix history

Build a versioned case manifest with the full parent and fix IDs, a symptom-only
prompt, environment, runner, time and cost budget, and independent assertions.
All six parent and fix pairs were replayed on 2026-12-18.

| Fix | Behavior to check | Preparation |
| --- | --- | --- |
| `b5b067a` | Assisted echo preserves cold recall and AGAIN preserves median onset | Replay both JVM cases |
| `9b51359` | Placement failure preserves level and skills, success sets script tier | Replay controller cases |
| `4697947` | Mandarin 一 before neutral 个 and in ordinals | Replay phonetics tests with each revision's lexicon |
| `282bbfb` | Preserve glosses while removing redundant Pinyin | Adapt the test invocation to the old one-argument sanitizer |
| `d39e00a` | Repeated practice and episode writes accumulate | Supply a held-out API 29 SQLite test. The fix included no tests. |
| `0768517` | Failed audio startup permits retry and persistent read errors stop | Supply controlled failure injection. The fix included no tests. |

1. Export a clean parent snapshot without Git history, future docs, answers,
   credentials or learner data. Keep the evaluator outside the agent workspace.
   Run identical expectations on parent and fix. Require a behavioral failure
   followed by a pass. Document any adapter and reject cases that only fail to
   build. Mark unreproducible cases blocked with a reason and report all six.
2. Freeze the validated cases before comparisons. Start with the four JVM
   candidates. Run each condition three times in fresh sessions with the same
   model version, effort, budget, tools and prompt. Change one intervention at
   a time. Inject only the guidance under evaluation and remove answer leakage.
3. Check each resulting patch against held-out cases and the applicable original
   suites. Record pass counts, unrelated regressions, weakened checks, elapsed
   time and available token or cost data. Separate infrastructure failures.
   Report individual outcomes and denominators. This small pilot is descriptive.
4. Compare ordinary review with a second reviewer tracing one invariant across
   components. Blind reviewers to known defective and corrected variants.
   Count additional confirmed defects, false alarms on correct controls and
   review time. Require reproducible evidence for findings. Keep review optional
   unless it catches additional consequential defects repeatably at acceptable
   cost. Record that cost decision with the results.

## 3. Give feedback while editing

Pilot a pinned Kotlin formatter and a separate static analyzer against the
[version catalog](../../gradle/libs.versions.toml) and Gradle configuration cache.
Evaluate Spotless with ktlint and Detekt first. Check compatibility before adding
plugins. Keep formatting isolated and opt-in during the trial. A second formatting
pass must produce an empty diff. CI only checks formatting.

Report complexity before and after for changed functions, with locations and
actionable explanations. Include relevant coroutine cancellation and exception
diagnostics. Inventory actual dependencies before adding a boundary rule.
Exercise each proposed rule with a violation and a legitimate neighboring case.
Inspect extra helper functions for real cohesion. Avoid whole-file size limits,
coverage quotas and sweeping baselines.

Compare each intervention with step 2. Retain advisory feedback only when it
finds actionable problems or reduces complexity without reducing verified
correctness. Report noise, build time and diff churn. Remove ineffective tools.
Promote only deterministic, reproducible checks after reviewing false positives.
Keep each integration independently reversible.

## 4. Verify the running app

- **Compose.** Extend existing home, history, debrief and Replay & Fix coverage
  with live script masking, Peek and hint interactions. Check accessible names,
  48 dp targets, 1.5× text, reduced motion and insets. Use synthetic previews
  and emulator assertions. Record manual TalkBack and contrast checks separately.
- **Lifecycle.** Replay startup failure and retry, focus loss, mute, barge-in,
  reconnect, hang-up during save and immediate restart. Check resource release,
  no stale audio or directives, one saved report per eligible session and no
  grading from unreliable timing. Verify route changes on speaker and Bluetooth
  hardware separately.
- **Audio.** Before optimizing, measure allocation per frame, callback and
  playback flush latency, dropped frames and underruns. Use a fixed synthetic
  signal, warm-up, equal run lengths and repeated paired runs on the same device,
  route and build type. Report median and p95 latency, sample counts and spread.
  Reuse and overwrite capture buffers immediately in tests. Verify byte ownership,
  frame order, bounded overflow and stream-end ordering under backpressure.
  Reject behavioral regressions. Claim improvement only beyond observed run
  variation. Keep hardware timing advisory until repeatable.

Use the existing audit workflow after authorized live calls. Store only IDs,
classifications, timings and counts. Keep recordings, transcripts, device
databases, local properties and credentials out of CI artifacts and evaluations.
Mark unavailable hardware checks pending. Close each step with its evidence,
including failed trials and any decision to remove a tool.

## Verification record, 2026-12-18

- Baseline on JDK 21, SDK 36 and Gradle 9.1.0 in a clean export without local
  properties took 150 seconds cold and 2.9 seconds warm. The updated JVM suite
  passed 183 tests. The Python suite passed 22. Injected guide, Make target,
  episode and lexicon errors invalidated warm tests. An injected Python failure
  failed the unified host target. Both old fakes failed the new summary sequence.
  Bypassing the overlap guard failed the paired steering test.
- A deliberately failing API 29 run returned failure with one identified test
  out of 16. The final instrumentation APK compiled. Full API 29 and 36 reruns
  were interrupted to relieve CPU pressure. Manual accessibility checks, hardware
  timing, routes and live calls remain pending. No performance claim is made.
- Run `python3 -B scripts/evals/replay.py` for JVM controls with a warm Gradle
  dependency cache. Supply `d39e00a` separately for the API 29 Play Store x86
  emulator. All six controls failed on the parent and passed on the fix. In
  b5b067a only the onset assertion failed on the parent. The audio adapter
  exercises capture startup and reads with simulated hardware.
- The optional [trial runner](../../scripts/evals/trial.py) invokes authenticated
  Codex sessions and consumes quota. Run one case at a time. With GPT-6.3-astra
  at low effort, ordinary and focused reviewers both identified b5b067a in 3/3
  attempts and cleared its fix in 3/3. No extra findings justified mandatory
  review. The 40,000-token reporting threshold was exceeded, including repeated
  input context. It is measured after each run, not enforced by the CLI.
  Before interruption, repairs passed 2/3 for 282bbfb, 1/1 for b5b067a and
  0/1 for 9b51359. No 4697947 repair completed. These are exploratory outcomes.
- Spotless 8.12.0 with ktlint 1.8.0 reported 21 lint errors on a copy. Relaxing
  four rules yielded an idempotent second pass but touched 59 files with 5,422
  additions and 4,012 deletions. Defer adoption. No bulk formatting was applied.
- Optional `python3 -B scripts/kotlin_feedback.py main` downloads a checksum-pinned
  Detekt CLI into the ignored build directory. It compares tracked Kotlin against
  a revision. It reported complexity increases in recall recording (20 to 25)
  and placement handling (24 to 27). This remains advisory. Overloads match by
  occurrence and light analysis cannot verify cancellation propagation.
  Paired tool trials remain incomplete. The only observed core import from data
  was StarterCurriculum. No new package restriction was added.
- Run `python3 -B scripts/check_integrity.py main HEAD` for advisory review of
  committed changes. CI requires the checker on the trusted base, so the first
  PR introducing it reports unavailable. Review findings in context, especially
  when moving tests into shared sources.
- On 2026-12-19, enabled `allWarningsAsErrors = true` on `kotlinc` (zero warnings
  across main, test, and androidTest), decoupled `SettingsSheet` from
  `transport.gemini` via `VoiceSessionConfig`, expanded `RepoInvariantsTest` with
  four-plane import walls, coroutine/empty-catch hygiene, zero-emoji UI, and
  dumping-ground filename checks, added `.editorconfig`, and wired opt-in
  `make compose-metrics` (all 41 composables skippable under StrongSkipping,
  247/248 lambdas memoized). Evaluated `com.slack.lint.compose:compose-lint-checks:1.6.1`
  and rejected it because AGP 9.0.1 fails it with `ObsoleteLintCustomCheck`
  (`KaFunctionCall#getValueArgumentMapping` K2 Analysis API mismatch).
