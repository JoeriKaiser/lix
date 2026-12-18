import io
import sqlite3
import unittest
from contextlib import redirect_stdout

from scripts.audit_last_call import audit_last_call, list_sessions


def log(tag, message, pid=410):
    return f"12-15 12:00:00.001 {pid:5d}   411 I {tag:<20}: {message}"


def call(message, pid=410):
    return log("LixCall", message, pid)


def replay(message, pid=410):
    return log("ReplayFix", message, pid)


class AuditLastCallTest(unittest.TestCase):
    def setUp(self):
        self.db = sqlite3.connect(":memory:")
        self.addCleanup(self.db.close)
        self.db.executescript("""
            CREATE TABLE sessions (
                id INTEGER PRIMARY KEY, language_code TEXT, level_id TEXT,
                started_at_ms INTEGER, ended_at_ms INTEGER, summary TEXT
            );
            CREATE TABLE transcript_entries (session_id INTEGER, seq INTEGER, speaker TEXT, text TEXT);
            INSERT INTO sessions VALUES (52, 'zh-CN', 'stage0', 1000, 3500, 'older notes');
            INSERT INTO sessions VALUES (29, 'zh-CN', 'stage0', 4200, 131400, 'latest notes');
            INSERT INTO transcript_entries VALUES (52, 1, 'user', 'older saved speech');
            INSERT INTO transcript_entries VALUES (29, 1, 'user', 'latest saved speech');
        """)

    def install_v3_scorecard(self):
        self.db.executescript("""
            ALTER TABLE sessions ADD COLUMN annotated_summary TEXT NOT NULL DEFAULT '';
            CREATE TABLE session_scorecards (
                session_id INTEGER PRIMARY KEY, new_items_count INTEGER NOT NULL,
                max_new_items_budget INTEGER NOT NULL, retrieval_turns INTEGER NOT NULL,
                intro_turns INTEGER NOT NULL, user_floor_share REAL NOT NULL, auditor_catches INTEGER NOT NULL,
                cold_recalls_passed INTEGER NOT NULL, avg_onset_ms INTEGER NOT NULL
            );
            INSERT INTO session_scorecards VALUES (29, 0, 4, 4, 0, -1.0, 0, 2, 0);
        """)

    def migrate_v4_scorecard(self):
        self.db.executescript("""
            ALTER TABLE session_scorecards ADD COLUMN scoring_version INTEGER NOT NULL DEFAULT 1;
            ALTER TABLE session_scorecards ADD COLUMN planned_target_count INTEGER;
            ALTER TABLE session_scorecards ADD COLUMN independent_target_count INTEGER;
            ALTER TABLE session_scorecards ADD COLUMN assisted_turns INTEGER;
            ALTER TABLE session_scorecards ADD COLUMN outside_plan_reuse_count INTEGER;
            ALTER TABLE session_scorecards ADD COLUMN cross_session_wins INTEGER;
        """)

    def report(self, *logs):
        output = io.StringIO()
        with redirect_stdout(output):
            audit_last_call(self.db, "\n".join(logs))
        return output.getvalue()

    def test_pre_scorecard_schemas_read_latest_session_without_regrading(self):
        for version in (1, 2):
            if version == 2:
                self.db.execute("ALTER TABLE sessions ADD COLUMN annotated_summary TEXT")
                self.db.execute("UPDATE sessions SET annotated_summary = 'saved coaching' WHERE id = 29")
            with self.subTest(version=version):
                result = self.report()
                self.assertIn("Session #29", result)
                self.assertIn("127.2s", result)
                self.assertIn("Scorecard: unavailable", result)
                self.assertIn("latest saved speech", result)
                self.assertNotIn("older saved speech", result)
                self.assertNotIn("Verified cold wins", result)
                if version == 2:
                    self.assertIn("saved coaching", result)

    def test_legacy_scorecards_keep_counts_but_not_verified_wins_or_ratio(self):
        self.install_v3_scorecard()
        for schema in (3, 4):
            if schema == 4:
                self.migrate_v4_scorecard()
            with self.subTest(schema=schema):
                result = self.report()
                self.assertIn("Scoring version: 1 (legacy, not verified)", result)
                self.assertIn("Legacy cold recall count: 2", result)
                self.assertIn("Retrieval turns: 4 (no introductions)", result)
                self.assertIn("Learner floor: unavailable", result)
                self.assertIn("Average onset: unavailable", result)
                self.assertNotIn("Retrieval:Intro:", result)
                self.assertNotIn("Verified cold wins", result)

    def test_version_two_scorecard_distinguishes_zero_from_unknown(self):
        self.install_v3_scorecard()
        self.migrate_v4_scorecard()
        self.db.execute("""
            UPDATE session_scorecards SET scoring_version = 2, intro_turns = 2, user_floor_share = 0.0,
                cold_recalls_passed = 1, planned_target_count = 4, independent_target_count = 0,
                assisted_turns = NULL, outside_plan_reuse_count = 2, cross_session_wins = 0
        """)
        result = self.report()
        self.assertIn("Retrieval:Intro: 2.0:1", result)
        self.assertIn("Learner floor: 0%", result)
        self.assertIn("Independent targets: 0 / planned 4", result)
        self.assertIn("Assisted turns: unavailable", result)
        self.assertIn("Outside-plan skills reused: 2", result)
        self.assertIn("Verified cold wins: 1", result)
        self.assertIn("Cross-session wins: 0", result)

    def test_live_events_are_bounded_by_saved_token_and_pid_despite_delayed_save(self):
        result = self.report(
            call("start call=old"),
            log("LixDirector", "[coverage] covered=20 total=20 unknown=0 gloss=true exposed=5"),
            call("end call=old framesSent=999 framesDropped=100"),
            call("saved call=old session=52"),
            call("start call=selected"),
            call("start call=selected", 500),
            log("LixDirector", "[coverage] covered=10 total=10 unknown=0 gloss=true exposed=8", 500),
            log("LixDirector", "[coverage] covered=3 total=4 unknown=1 gloss=false exposed=1"),
            log("LixDirector", "[coverage] covered=2 total=4 unknown=1 gloss=true exposed=0"),
            log("Choreographer", "Skipped 75 frames!"),
            log("AudioTrack", "restartIfDisabled", 500),
            call("end call=selected framesSent=800 framesDropped=90", 500),
            call("end call=selected framesSent=204 framesDropped=0"),
            call("start call=next"),
            log("LixDirector", "[coverage] covered=8 total=8 unknown=0 gloss=true exposed=8"),
            call("saved call=selected session=29"),
            call("end call=next framesSent=100 framesDropped=45"),
        )
        self.assertIn("CALL TELEMETRY (PID 410)", result)
        self.assertIn("framesSent=204 framesDropped=0", result)
        self.assertIn("Mandarin coverage: 5/8 Hanzi (62%) across 2 logged turns", result)
        self.assertIn("Unfamiliar phrases: 2 | answer exposures: 1", result)
        self.assertIn("without a possible gloss: 1 / 2 (review flag)", result)
        self.assertIn("Choreographer jank events: 1", result)
        self.assertIn("AudioTrack underruns: unavailable", result)

    def test_partial_or_mixed_process_boundaries_do_not_guess_live_metrics(self):
        for markers in (
            (call("start call=selected"), call("end call=selected", 500), call("saved call=selected session=29")),
            (call("start call=selected", 500), call("end call=selected"), call("saved call=selected session=29")),
            (call("start call=selected"), call("start call=next"), call("end call=selected"), call("saved call=selected session=29")),
            (call("start call=selected"), call("end call=selected"), call("saved call= session=29")),
            (call("start call=selected"), call("end call=selected")),
        ):
            with self.subTest(markers=markers):
                result = self.report(*markers, replay("[initial] session=29 outcome=AGREEMENT"))
                self.assertIn("Unavailable: missing call boundaries or save marker", result)
                self.assertNotIn("framesSent=", result)
                if markers[-1].endswith("saved call=selected session=29"):
                    self.assertIn("Recorded comparisons: AGREEMENT=1", result)
                else:
                    self.assertNotIn("Recorded comparisons:", result)

    def test_replay_is_a_separate_session_and_process_interval(self):
        result = self.report(
            call("start call=selected"),
            replay("[retry] session=29 attempt=99 outcome=AGREEMENT"),
            call("end call=selected"),
            replay("[retry] session=29 attempt=98 outcome=AGREEMENT"),
            call("saved call=selected session=29"),
            replay("[retry] session=52 attempt=97 outcome=AGREEMENT"),
            replay("[retry] session=29 attempt=96 outcome=AGREEMENT", 500),
            replay("[retry] attempt=95 outcome=AGREEMENT"),
            replay("[initial] session=29 item=zh-CN:weishenme voice=Aoede cal=utterance "
                   "userClips=1 nativeClips=2 shapeErr=0.76 regShift=na userVoiced=37 nativeVoiced=45 "
                   "spanFloor=false/true outcome=SHAPE_MISMATCH reason=none heightReason=no_shared_bounds attempt=0"),
            call("start call=unrelated", 500),
            replay("[retry] session=29 item=zh-CN:weishenme shapeErr=0.28 regShift=+1.23 "
                   "outcome=HEIGHT_DIFFERENCE attempt=1"),
            call("start call=next"),
            replay("[retry] session=29 attempt=94 outcome=AGREEMENT"),
        )
        live, replay_report = result.split("=== REPLAY & FIX", 1)
        self.assertNotIn("shapeErr=", live)
        self.assertIn("pitch height is advisory", replay_report)
        self.assertIn("regShift=unavailable", replay_report)
        self.assertIn("heightReason=no_shared_bounds", replay_report)
        self.assertIn("spanFloor=false/true", replay_report)
        self.assertIn("regShift=+1.23", replay_report)
        self.assertIn("Recorded comparisons: SHAPE_MISMATCH=1, HEIGHT_DIFFERENCE=1", replay_report)

    def test_delayed_save_does_not_open_replay_in_a_later_live_call(self):
        result = self.report(
            call("start call=selected"),
            call("end call=selected framesSent=24 framesDropped=0"),
            call("start call=next"),
            call("saved call=selected session=29"),
            replay("[retry] session=29 outcome=AGREEMENT"),
        )
        self.assertIn("framesSent=24 framesDropped=0", result)
        self.assertNotIn("Recorded comparisons:", result)

    def test_timing_keeps_clock_pairs_and_reliability_separate(self):
        result = self.report(
            call("start call=selected"),
            call("timing call=selected entry=14 serverOnsetMs=3200 localOnsetMs=2900 "
                 "gradedOnsetMs=3200 reason=ok localReason=ok route=speaker"),
            call("timing call=selected entry=16 serverOnsetMs=1800 localOnsetMs=-10 "
                 "gradedOnsetMs=na reason=queued localReason=overlap route=other"),
            call("timing call=selected entry=18 serverOnsetMs=na localOnsetMs=2200 "
                 "gradedOnsetMs=na reason=missing_context localReason=ok route=other"),
            call("disruption call=selected reason=focus"),
            log("LixDirector", "[observe] turn=1 item=zh-CN:weishenme stage=R1 result=correct onsetMs=3200 timing=slow clock=server"),
            log("LixDirector", "[intro] totals scheduled=1 observed=0 unconfirmed=1"),
            log("LixDirector", "[pace] missed item=zh-CN:weishenme stage=R2"),
            log("LixDirector", "[opportunity] item=zh-CN:weishenme result=elicited"),
            call("end call=selected framesSent=105 framesDropped=0"),
            call("start call=next"),
            call("totals call=selected serverUserMs=1300 serverTutorMs=700 serverCombinedMs=2000 "
                 "localUserMs=900 localTutorMs=na localCombinedMs=na source=server reason=missing_playback "
                 "gate=true overlaps=1 muted=0 focus=1 reconnects=0 interrupted=1"),
            call("totals call=next serverUserMs=2400 serverTutorMs=1 serverCombinedMs=2401"),
            call("totals call=selected serverUserMs=1700 serverTutorMs=1 serverCombinedMs=1701", 500),
            call("saved call=selected session=29"),
        )
        self.assertIn("framesSent=105 framesDropped=0", result)
        self.assertIn("Server (legacy): learner=1300 tutor=700 floor=65%", result)
        self.assertIn("Local (voice / playback): learner=900 tutor=unavailable floor=unavailable", result)
        self.assertIn("source=server reason=missing_playback", result)
        self.assertIn("localOnsetMs=2900 gradedOnsetMs=3200 reason=ok", result)
        self.assertIn("localOnsetMs=-10 gradedOnsetMs=unavailable reason=queued localReason=overlap", result)
        self.assertIn("serverOnsetMs=unavailable localOnsetMs=2200 gradedOnsetMs=unavailable", result)
        self.assertIn("disruption reason=focus", result)
        self.assertIn("timing=slow clock=server", result)
        self.assertIn("[intro] totals scheduled=1 observed=0 unconfirmed=1", result)
        self.assertIn("[pace] missed item=zh-CN:weishenme stage=R2", result)
        self.assertIn("[opportunity] item=zh-CN:weishenme result=elicited", result)

    def test_local_and_server_shares_stay_distinct_when_local_is_the_source(self):
        result = self.report(
            call("start call=selected"),
            call("end call=selected"),
            call("totals call=selected serverUserMs=2000 serverTutorMs=2000 serverCombinedMs=4000 "
                 "localUserMs=1000 localTutorMs=1500 localCombinedMs=2500 source=local reason=ok"),
            call("saved call=selected session=29"),
        )
        self.assertIn("Server (legacy): learner=2000 tutor=2000 floor=50%", result)
        self.assertIn("Local (voice / playback): learner=1000 tutor=1500 floor=40%", result)
        self.assertIn("source=local reason=ok", result)
        self.assertIn("Mandarin coverage: unavailable", result)

    def test_empty_timing_denominator_and_non_mandarin_coverage(self):
        self.db.execute("UPDATE sessions SET language_code = 'ja-JP' WHERE id = 29")
        result = self.report(
            call("start call=selected"),
            call("totals call=selected serverUserMs=0 serverTutorMs=0 serverCombinedMs=0 "
                 "localUserMs=0 localTutorMs=0 localCombinedMs=0 source=server reason=empty"),
            log("LixDirector", "[coverage] covered=2 total=3 unknown=1 gloss=true exposed=0"),
            call("end call=selected"),
            call("saved call=selected session=29"),
        )
        self.assertEqual(result.count("learner=0 tutor=0 floor=unavailable"), 2)
        self.assertNotIn("Mandarin coverage", result)
        self.assertNotIn("[coverage]", result)
        self.assertIn("Onset comparison: unavailable", result)

    def test_report_does_not_echo_private_log_payloads(self):
        private = "PRIVATE_CONTENT"
        result = self.report(
            call("start call=selected"),
            log("LixDirector", f"[observe] failure item=zh-CN:yinwei missing={private}"),
            log("LixDirector", f"[steer] emit kind=repair directive={private}"),
            log("GeminiLiveTransport", f"Injected silent [DIRECTOR] ok=true payload={private}"),
            log("GeminiTurnAuditor", "Blind audio audit started"),
            log("GeminiTurnAuditor", f"Blind audio result status=transcribed transcript={private}"),
            call(f"totals call=selected source=server detail={private}"),
            call(f"timing call=selected entry=4 reason=ok debug={private}"),
            log("AudioTrack", f"restartIfDisabled {private}"),
            call("end call=selected framesSent=305 framesDropped=0"),
            call("saved call=selected session=29"),
            replay(f"[retry] session=29 outcome=INSUFFICIENT reason=short_retry transcript={private}"),
        )
        self.assertNotIn(private, result)
        self.assertIn("latest saved speech", result)
        self.assertIn("Blind audio audits: 1", result)
        self.assertIn("Blind audit results: transcribed=1", result)
        self.assertIn("Silent cues sent: 1", result)
        self.assertIn("AudioTrack underruns: 1", result)
        self.assertIn("Recorded comparisons: INSUFFICIENT=1", result)

    def test_select_specific_session_and_list_recent_sessions(self):
        self.install_v3_scorecard()
        self.migrate_v4_scorecard()
        self.db.executescript("""
            CREATE TABLE episode_progress (
                episode_id TEXT PRIMARY KEY, language_code TEXT NOT NULL,
                status TEXT NOT NULL, completed_count INTEGER NOT NULL,
                last_played_ms INTEGER NOT NULL, npc_memory_json TEXT NOT NULL DEFAULT '{}'
            );
            CREATE TABLE practice_days (
                date_iso TEXT NOT NULL, language_code TEXT NOT NULL,
                cold_recalls INTEGER NOT NULL, repaired_errors INTEGER NOT NULL,
                spoken_seconds INTEGER NOT NULL, PRIMARY KEY (date_iso, language_code)
            );
            INSERT INTO episode_progress VALUES ('zh_ep01_cafe_order', 'zh-CN', 'COMPLETED', 2, 9000, '{}');
            INSERT INTO practice_days VALUES ('2026-12-18', 'zh-CN', 3, 1, 95);
        """)

        listed = io.StringIO()
        with redirect_stdout(listed):
            list_sessions(self.db)
        self.assertIn("RECENT LIX SESSIONS (last 2)", listed.getvalue())
        self.assertIn("#29", listed.getvalue())
        self.assertIn("#52", listed.getvalue())

        older = io.StringIO()
        with redirect_stdout(older):
            audit_last_call(self.db, "", session_id=52)
        self.assertIn("Session #52", older.getvalue())
        self.assertIn("older saved speech", older.getvalue())
        self.assertIn("Completed episodes: zh_ep01_cafe_order=2", older.getvalue())
        self.assertIn("Latest practice day (2026-12-18): cold=3 repaired=1 spoken=95s", older.getvalue())

        missing = io.StringIO()
        with redirect_stdout(missing):
            audit_last_call(self.db, "", session_id=999)
        self.assertIn("Session #999 not found.", missing.getvalue())


if __name__ == "__main__":
    unittest.main()
