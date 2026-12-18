#!/usr/bin/env python3
"""Read the most recent saved Lix call and its logcat events from a connected device."""

import argparse
import os
import re
import sqlite3
import subprocess
import sys
import tempfile
from collections import Counter
from contextlib import closing
from typing import NamedTuple


UNAVAILABLE = "unavailable"
LOG_TAGS = ("LixCall", "LixDirector", "ReplayFix", "GeminiLiveTransport", "GeminiTurnAuditor",
            "Choreographer", "AudioTrack")
# adb logcat -v threadtime: date, time, PID, TID, priority, tag and message.
LOG_LINE = re.compile(r"^\s*\S+\s+\S+\s+([0-9]+)\s+[0-9]+\s+[VDIWEF]\s+(\w+)\s*:\s*(.*)$")
LOG_VALUE = re.compile(r"[A-Za-z0-9_.+-]+(?:[/:][A-Za-z0-9_.-]+)?")
CALL_BOUNDARIES = ("start", "end")
TIMING_FIELDS = (
    "entry", "serverOnsetMs", "localOnsetMs", "gradedOnsetMs", "reason", "localReason", "route",
)
TIMING_STATUS_FIELDS = ("source", "reason", "gate", "overlaps", "muted", "focus", "reconnects", "interrupted")
REPLAY_FIELDS = (
    "session", "item", "attempt", "outcome", "match", "voice", "cal", "shapeErr", "regShift",
    "userClips", "nativeClips", "userVoiced", "nativeVoiced", "spanFloor", "reason", "heightReason",
)
REPLAY_OUTCOMES = ("INSUFFICIENT", "SHAPE_MISMATCH", "SHAPE_ONLY", "HEIGHT_DIFFERENCE", "AGREEMENT")


class Event(NamedTuple):
    pid: str
    tag: str
    message: str


def fields(message: str) -> dict[str, str]:
    values = {}
    for part in message.split():
        key, sep, value = part.partition("=")
        if sep and LOG_VALUE.fullmatch(value):
            values.setdefault(key, value)
    return values


def render_fields(values: dict[str, str], keys: tuple[str, ...]) -> str:
    # Historical messages can contain speech, request payloads or exception text.
    # Only emit known fields, never echo a logcat line.
    return " ".join(f"{key}={display(values[key])}" for key in keys if key in values)


def count(value: str | None) -> int | None:
    return int(value) if value is not None and value.isascii() and value.isdecimal() else None


def display(value) -> str:
    return UNAVAILABLE if value in (None, "na") else str(value)


def print_scorecard(card: dict) -> None:
    if not card:
        print("  Scorecard: unavailable (no score saved for this session)")
        return

    version = card.get("scoring_version", 1)
    legacy = version == 1
    print(f"  Scoring version: {version}" + (" (legacy, not verified)" if legacy else ""))
    print(f"  New items: {card['new_items_count']} / budget {display(card.get('max_new_items_budget'))}")
    retrievals, intros = card["retrieval_turns"], card["intro_turns"]
    if intros:
        print(f"  Retrieval:Intro: {retrievals / intros:.1f}:1 ({retrievals} retrieval turns, {intros} introductions, target >= 3:1)")
    else:
        print(f"  Retrieval turns: {retrievals} (no introductions)")
    floor = card["user_floor_share"]
    share = f"{floor:.0%}" if floor is not None and floor >= 0 else UNAVAILABLE
    print(f"  Learner floor: {share}")
    print(f"  Auditor catches: {card['auditor_catches']}")
    onset = card["avg_onset_ms"]
    print("  Average onset:", f"{onset} ms" if onset else UNAVAILABLE)
    if legacy:
        print(f"  Legacy cold recall count: {card['cold_recalls_passed']}")
        print("  Independent targets, assistance, outside-plan reuse and cross-session wins: unavailable")
    else:
        print(f"  Independent targets: {display(card.get('independent_target_count'))} / planned {display(card.get('planned_target_count'))}")
        print(f"  Assisted turns: {display(card.get('assisted_turns'))}")
        print(f"  Outside-plan skills reused: {display(card.get('outside_plan_reuse_count'))}")
        print(f"  Verified cold wins: {card['cold_recalls_passed']}")
        print(f"  Cross-session wins: {display(card.get('cross_session_wins'))}")


def call_intervals(logcat: str, sid: int) -> tuple[list[Event], list[str]]:
    """Use the saving process, not pidof: the app may have restarted since this call."""
    events = [
        Event(*match.groups()) for line in logcat.splitlines()
        if (match := LOG_LINE.match(line)) and match[2] in LOG_TAGS
    ]
    session = str(sid)
    for saved in range(len(events) - 1, -1, -1):
        pid, tag, message = events[saved]
        if tag != "LixCall" or not message.startswith("saved "):
            continue
        values = fields(message)
        if values.get("session") == session and (token := values.get("call")):
            break
    else:
        return [], []

    # Saves can arrive after the next call starts. Find the matching end, then
    # require the preceding boundary in this process to be the matching start.
    start = end = None
    later_call_started = False
    for i in range(saved - 1, -1, -1):
        event = events[i]
        if event.pid != pid or event.tag != "LixCall":
            continue
        kind = event.message.partition(" ")[0]
        if kind not in CALL_BOUNDARIES:
            continue
        matches = fields(event.message).get("call") == token
        if end is None:
            if kind == "end" and matches:
                end = i
            elif kind == "start":
                if matches:
                    break  # Only the start of this call is still in the log.
                later_call_started = True
        else:
            if kind == "start" and matches:
                start = i
            break

    call = []
    if start is not None and end is not None:
        for i in range(start, end + 1):
            event = events[i]
            if event.pid != pid or event.tag == "ReplayFix":
                continue
            if event.tag == "LixCall" and fields(event.message).get("call") != token:
                continue
            call.append(event)
        # Speech totals wait for playback shutdown and can arrive after the end
        # marker. Only accept this keyed event outside the live interval.
        for i in range(end + 1, saved):
            event = events[i]
            if event.pid == pid and event.tag == "LixCall" and event.message.startswith("totals "):
                if fields(event.message).get("call") == token:
                    call.append(event)

    replay = []
    if not later_call_started:
        for i in range(saved + 1, len(events)):
            event = events[i]
            if event.pid != pid:
                continue
            if event.tag == "LixCall" and event.message.startswith("start "):
                break
            if event.tag == "ReplayFix" and event.message.startswith(("[initial] ", "[retry] ")):
                if fields(event.message).get("session") == session:
                    replay.append(event.message)
    return call, replay


def print_coverage(director: list[str]) -> None:
    turns = [fields(line) for line in director if line.startswith("[coverage] ")]
    required = ("covered", "total", "unknown", "exposed")
    if not turns or any(count(turn.get(key)) is None for turn in turns for key in required):
        print("  Mandarin coverage: unavailable")
        return
    covered, total, unknown, exposed = (sum(int(turn[key]) for turn in turns) for key in required)
    share = f"{covered}/{total} Hanzi ({covered / total:.0%})" if total else UNAVAILABLE
    print(f"  Mandarin coverage: {share} across {len(turns)} logged turns")
    print(f"  Unfamiliar phrases: {unknown} | answer exposures: {exposed}")
    unfamiliar = [turn.get("gloss") for turn in turns if int(turn["unknown"]) > 0]
    if unfamiliar:
        no_gloss = display(unfamiliar.count("false")) if all(flag in ("true", "false") for flag in unfamiliar) else UNAVAILABLE
        print(f"  Unfamiliar turns without a possible gloss: {no_gloss} / {len(unfamiliar)} (review flag)")


def print_timing(messages: list[str]) -> None:
    print("\n=== SPEECH TIMING (ms) ===")
    totals = next((fields(line) for line in reversed(messages) if line.startswith("totals ")), {})
    for clock, label in (("server", "Server (legacy)"), ("local", "Local (voice / playback)")):
        user = count(totals.get(clock + "UserMs"))
        tutor = count(totals.get(clock + "TutorMs"))
        combined = count(totals.get(clock + "CombinedMs"))
        share = f"{user / combined:.0%}" if user is not None and tutor is not None and combined else UNAVAILABLE
        print(f"  {label}: learner={display(user)} tutor={display(tutor)} floor={share}")
    status = render_fields(totals, TIMING_STATUS_FIELDS)
    if status:
        print(f"  {status}")
    timing = [render_fields(fields(line), TIMING_FIELDS) for line in messages if line.startswith("timing ")]
    if not any(timing):
        print("  Onset comparison: unavailable")
    for line in filter(None, timing):
        print(f"  timing {line}")
    for message in messages:
        if message.startswith("disruption "):
            reason = render_fields(fields(message), ("reason",))
            if reason:
                print(f"  disruption {reason}")


def print_runtime(call: list[Event], language: str) -> None:
    if not call:
        print("\n=== CALL TELEMETRY ===\n  Unavailable: missing call boundaries or save marker")
        return
    print(f"\n=== CALL TELEMETRY (PID {call[0].pid}) ===")
    end = next(
        fields(event.message) for event in reversed(call)
        if event.tag == "LixCall" and event.message.startswith("end ")
    )
    print(f"  Transport: framesSent={display(count(end.get('framesSent')))} framesDropped={display(count(end.get('framesDropped')))}")
    messages = [event.message for event in call if event.tag == "LixCall"]
    director = [event.message for event in call if event.tag == "LixDirector"]
    if language == "zh-CN":
        print_coverage(director)

    # These are event logs, not hardware counters. Silence is not a measured zero.
    counts = Counter()
    audit_results = Counter()
    for _, tag, message in call:
        if tag == "Choreographer" and message.startswith("Skipped "):
            counts["Choreographer jank events"] += 1
        elif tag == "AudioTrack" and "restartIfDisabled" in message:
            counts["AudioTrack underruns"] += 1
        elif tag == "GeminiLiveTransport" and message.startswith("Injected silent [DIRECTOR] "):
            ok = fields(message).get("ok")
            if ok in ("true", "false"):
                counts["Silent cues sent" if ok == "true" else "Silent cues rejected"] += 1
        elif tag == "GeminiTurnAuditor":
            if message == "Blind audio audit started":
                counts["Blind audio audits"] += 1
            elif message.startswith("Blind audio result "):
                status = fields(message).get("status")
                if status in ("no_speech", "empty_transcript", "transcribed", "unavailable", "invalid_response"):
                    audit_results[status] += 1
    for label in ("Choreographer jank events", "AudioTrack underruns", "Silent cues sent", "Silent cues rejected", "Blind audio audits"):
        print(f"  {label}: {display(counts.get(label))}")

    if audit_results:
        print("  Blind audit results: " + ", ".join(f"{status}={n}" for status, n in audit_results.items()))
    print_timing(messages)
    print_director(director, include_coverage=language == "zh-CN")


def print_director(messages: list[str], include_coverage: bool) -> None:
    print("\n=== DIRECTOR DECISIONS ===")
    printed = False
    for message in messages:
        phase, _, rest = message.partition(" ")
        action = rest.partition(" ")[0]
        values = fields(rest)
        if phase == "[intro]" and action in ("scheduled", "observed", "unconfirmed", "totals"):
            prefix = f"{phase} {action}"
            keys = ("scheduled", "observed", "unconfirmed") if action == "totals" else ("item", "attempt", "deferred")
        elif phase == "[pace]" and action in ("missed", "release_t0"):
            prefix, keys = f"{phase} {action}", ("item", "stage")
        elif phase == "[steer]" and action in ("emit", "skip"):
            prefix, keys = f"{phase} {action}", ("kind", "reason", "item", "episode", "stage", "intro", "from", "to")
        elif phase == "[observe]" and count(values.get("turn")) is not None:
            prefix, keys = phase, ("turn", "item", "stage", "result", "onsetMs", "timing", "clock")
        elif phase == "[plan]":
            prefix, keys = phase, ("episode", "fluency")
        elif phase == "[opportunity]":
            prefix, keys = phase, ("item", "result")
        elif phase == "[coverage]" and include_coverage:
            prefix, keys = phase, ("covered", "total", "unknown", "gloss", "exposed")
        else:
            continue
        details = render_fields(values, keys)
        if details:
            print(f"  {prefix} {details}")
            printed = True
    if not printed:
        print("  unavailable")


def print_replay(replay: list[str]) -> None:
    print("\n=== REPLAY & FIX (post-call, pitch height is advisory) ===")
    if not replay:
        print("  unavailable")
        return
    outcomes = Counter()
    for message in replay:
        values = fields(message)
        if values.get("outcome") not in REPLAY_OUTCOMES:
            values["outcome"] = "na"
        phase = message.partition(" ")[0]
        print(f"  {phase} {render_fields(values, REPLAY_FIELDS)}")
        outcomes[display(values["outcome"])] += 1
    print("  Recorded comparisons: " + ", ".join(f"{outcome}={n}" for outcome, n in outcomes.items()))


def list_sessions(conn: sqlite3.Connection, limit: int = 10) -> None:
    cursor = conn.cursor()
    cursor.row_factory = sqlite3.Row
    tables = {row[0] for row in cursor.execute("SELECT name FROM sqlite_master WHERE type='table'")}
    has_cards = "session_scorecards" in tables
    rows = cursor.execute(
        "SELECT id, language_code, level_id, started_at_ms, ended_at_ms "
        "FROM sessions ORDER BY started_at_ms DESC, id DESC LIMIT ?",
        (limit,),
    ).fetchall()
    if not rows:
        print("No saved sessions found.")
        return
    print(f"=== RECENT LIX SESSIONS (last {len(rows)}) ===")
    for row in rows:
        sid = row["id"]
        duration = (row["ended_at_ms"] - row["started_at_ms"]) / 1000
        card = (
            dict(cursor.execute("SELECT * FROM session_scorecards WHERE session_id = ?", (sid,)).fetchone() or {})
            if has_cards
            else {}
        )
        if not card:
            metrics = "scorecard=unavailable"
        else:
            version = card.get("scoring_version", 1)
            floor = card["user_floor_share"]
            share = f"{floor:.0%}" if floor is not None and floor >= 0 else UNAVAILABLE
            intros, retrievals = card["intro_turns"], card["retrieval_turns"]
            pace = f"ratio={retrievals / intros:.1f}:1" if intros else f"retrievals={retrievals}"
            metrics = f"v{version} {pace} floor={share} cold={card['cold_recalls_passed']}"
        print(f"  #{sid:<4d} {row['language_code']} | {row['level_id']:<12s} | {duration:5.1f}s | {metrics}")


def audit_last_call(conn: sqlite3.Connection, logcat: str, session_id: int | None = None) -> None:
    cursor = conn.cursor()
    cursor.row_factory = sqlite3.Row
    if session_id is not None:
        session = cursor.execute("SELECT * FROM sessions WHERE id = ?", (session_id,)).fetchone()
        if not session:
            print(f"Session #{session_id} not found.")
            return
    else:
        session = cursor.execute("SELECT * FROM sessions ORDER BY started_at_ms DESC, id DESC LIMIT 1").fetchone()
        if not session:
            print("No saved sessions found.")
            return
    sid, lang = session["id"], session["language_code"]
    duration = (session["ended_at_ms"] - session["started_at_ms"]) / 1000
    print(f"=== LIX CALL SCORECARD (Session #{sid} | {lang} | {session['level_id']} | {duration:.1f}s) ===")
    tables = {row[0] for row in cursor.execute("SELECT name FROM sqlite_master WHERE type='table'")}
    card = None
    if "session_scorecards" in tables:
        card = cursor.execute("SELECT * FROM session_scorecards WHERE session_id = ?", (sid,)).fetchone()
    print_scorecard(dict(card) if card else {})
    if "skill_items" in tables:
        skills = cursor.execute(
            "SELECT mastery_stage, COUNT(*) FROM skill_items WHERE language_code = ? GROUP BY mastery_stage", (lang,)
        )
        print("  Current skill graph:", ", ".join(f"{stage}={count}" for stage, count in skills) or UNAVAILABLE)
    if "episode_progress" in tables:
        episodes = cursor.execute(
            "SELECT episode_id, completed_count FROM episode_progress "
            "WHERE language_code = ? AND completed_count > 0 ORDER BY last_played_ms DESC, episode_id",
            (lang,),
        ).fetchall()
        if episodes:
            summary = ", ".join(f"{row['episode_id']}={row['completed_count']}" for row in episodes)
            print(f"  Completed episodes: {summary}")
    if "practice_days" in tables:
        day = cursor.execute(
            "SELECT date_iso, cold_recalls, repaired_errors, spoken_seconds FROM practice_days "
            "WHERE language_code = ? ORDER BY date_iso DESC LIMIT 1",
            (lang,),
        ).fetchone()
        if day:
            print(
                f"  Latest practice day ({day['date_iso']}): "
                f"cold={day['cold_recalls']} repaired={day['repaired_errors']} spoken={day['spoken_seconds']}s"
            )

    if "annotated_summary" in session.keys() and session["annotated_summary"]:
        print("\n=== ANNOTATED NOTES ===")
        print(session["annotated_summary"])
    print("\n=== TRANSCRIPT ===")
    for seq, speaker, text in cursor.execute(
        "SELECT seq, speaker, text FROM transcript_entries WHERE session_id = ? ORDER BY seq", (sid,)
    ):
        print(f"  [{seq:02d}] {speaker:6s}: {text}")

    call, replay = call_intervals(logcat, sid)
    print_runtime(call, lang)
    print_replay(replay)


def adb_cmd(serial: str | None, *args: str) -> list[str]:
    base = ["adb"]
    if serial:
        base.extend(["-s", serial])
    base.extend(args)
    return base


def pull_database_files(serial: str | None, target_dir: str) -> str:
    main_path = os.path.join(target_dir, "lix_sessions.db")
    db_bytes = subprocess.check_output(
        adb_cmd(serial, "exec-out", "run-as", "com.lix.app", "cat", "databases/lix_sessions.db"),
        stderr=subprocess.PIPE,
    )
    if not db_bytes.startswith(b"SQLite format 3\x00"):
        raise RuntimeError("App database is missing or unreadable (start and finish one call first).")
    with open(main_path, "wb") as out:
        out.write(db_bytes)
    wal_magic = (b"\x37\x7f\x06\x82", b"\x37\x7f\x06\x83")
    has_wal = False
    try:
        wal = subprocess.check_output(
            adb_cmd(serial, "exec-out", "run-as", "com.lix.app", "cat", "databases/lix_sessions.db-wal"),
            stderr=subprocess.DEVNULL,
        )
        if len(wal) >= 32 and wal[:4] in wal_magic:
            with open(main_path + "-wal", "wb") as out:
                out.write(wal)
            has_wal = True
    except subprocess.CalledProcessError:
        pass
    if has_wal:
        try:
            shm = subprocess.check_output(
                adb_cmd(serial, "exec-out", "run-as", "com.lix.app", "cat", "databases/lix_sessions.db-shm"),
                stderr=subprocess.DEVNULL,
            )
            if len(shm) >= 32768:
                with open(main_path + "-shm", "wb") as out:
                    out.write(shm)
        except subprocess.CalledProcessError:
            pass
    return main_path


def parse_args(argv: list[str] | None = None) -> argparse.Namespace:
    parser = argparse.ArgumentParser(description="Inspect saved Lix call scorecards and logcat telemetry.")
    parser.add_argument("--serial", help="ADB device serial (when multiple devices are connected).")
    parser.add_argument("--session", type=int, help="Audit a specific saved session ID instead of the latest.")
    parser.add_argument("--list", action="store_true", help="List the 10 most recent saved sessions.")
    parser.add_argument("--db", help="Inspect a local SQLite database file instead of pulling from ADB.")
    return parser.parse_args(argv)


def main(argv: list[str] | None = None) -> None:
    args = parse_args(argv)
    if args.db:
        with closing(sqlite3.connect(args.db)) as conn:
            if args.list:
                list_sessions(conn)
            else:
                audit_last_call(conn, "", session_id=args.session)
        return

    with tempfile.TemporaryDirectory(prefix="lix-audit-") as tmpdir:
        try:
            db_path = pull_database_files(args.serial, tmpdir)
        except FileNotFoundError:
            print("Error: adb not found on PATH.", file=sys.stderr)
            raise SystemExit(1)
        except subprocess.CalledProcessError as exc:
            detail = exc.stderr.decode(errors="replace").strip() if exc.stderr else str(exc)
            print(f"Error pulling Lix database via adb: {detail or 'device unavailable'}", file=sys.stderr)
            raise SystemExit(1)
        except RuntimeError as exc:
            print(f"Error: {exc}", file=sys.stderr)
            raise SystemExit(1)

        logs = ""
        if not args.list:
            try:
                logs = subprocess.check_output(
                    adb_cmd(args.serial, "logcat", "-d", "-v", "threadtime", "-s", *LOG_TAGS),
                    text=True,
                    errors="replace",
                )
            except subprocess.CalledProcessError:
                logs = ""

        with closing(sqlite3.connect(db_path)) as conn:
            if args.list:
                list_sessions(conn)
            else:
                audit_last_call(conn, logs, session_id=args.session)


if __name__ == "__main__":
    main()
