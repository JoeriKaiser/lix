#!/usr/bin/env python3
"""Pulls lix_sessions.db and recent logcat from a connected adb device and prints a call scorecard."""

import re
import sqlite3
import subprocess
import sys
import tempfile


STAGE0_BACKCHANNEL_HANZI = set("好的对是没问题吧吗呢了这那一二三四五六七八九十块元茶请给有很")


def compute_tutor_l2_stats(
    lang: str,
    transcript_rows: list[tuple[int, str, str]],
    known_scripts: list[str],
) -> str | None:
    tutor_turns = [txt for _, spk, txt in transcript_rows if spk == "TUTOR"]
    if not tutor_turns:
        return None
    if lang == "zh-CN":
        pattern = re.compile(r"[\u4e00-\u9fff]")
    elif lang == "ja-JP":
        pattern = re.compile(r"[\u3040-\u30ff\u4e00-\u9fff]")
    else:
        return None
    turns_with_l2 = sum(1 for t in tutor_turns if pattern.search(t))
    all_l2_chars = [ch for t in tutor_turns for ch in pattern.findall(t)]
    total_l2_chars = len(all_l2_chars)
    pct = (turns_with_l2 / len(tutor_turns)) * 100.0
    warn = "  [WARN: below Stage 0 L2 floor]" if pct < 50.0 else ""

    vocab_suffix = ""
    if lang == "zh-CN" and total_l2_chars > 0:
        known_hanzi = STAGE0_BACKCHANNEL_HANZI | {ch for s in known_scripts for ch in pattern.findall(s)}
        in_vocab = sum(1 for ch in all_l2_chars if ch in known_hanzi)
        in_vocab_pct = (in_vocab / total_l2_chars) * 100.0
        vocab_warn = " [WARN: untaught overflow]" if in_vocab_pct < 70.0 else ""
        vocab_suffix = f" | {in_vocab_pct:.0f}% known-vocab{vocab_warn}"

    return f"{turns_with_l2}/{len(tutor_turns)} turns ({pct:.0f}%, {total_l2_chars} chars{vocab_suffix}){warn}"


def adb(args: list[str], binary: bool = False):
    cmd = ["adb"] + args
    return subprocess.check_output(cmd) if binary else subprocess.check_output(cmd, text=True)


def main() -> int:
    db_bytes = adb(["exec-out", "run-as com.lix.app cat databases/lix_sessions.db"], binary=True)
    with tempfile.NamedTemporaryFile(suffix=".db") as f:
        f.write(db_bytes)
        f.flush()
        conn = sqlite3.connect(f.name)

        session = conn.execute(
            "SELECT id, language_code, level_id, (ended_at_ms - started_at_ms)/1000.0, annotated_summary "
            "FROM sessions ORDER BY id DESC LIMIT 1"
        ).fetchone()
        if not session:
            print("No saved sessions found.")
            return 0

        sid, lang, level, dur_s, notes = session
        print(f"=== LIX CALL SCORECARD (Session #{sid} | {lang} | {level} | {dur_s:.1f}s) ===")

        card = conn.execute(
            "SELECT new_items_count, max_new_items_budget, retrieval_turns, intro_turns, "
            "user_floor_share, auditor_catches, cold_recalls_passed, avg_onset_ms "
            "FROM session_scorecards WHERE session_id = ?",
            (sid,),
        ).fetchone()
        if card:
            new_c, max_b, retr, intro, floor, catches, cold, onset = card
            ratio = retr / intro if intro > 0 else float(retr)
            print(f"  New items budget : {new_c}/{max_b}  (target <= {max_b})")
            print(f"  Retrieval:Intro  : {ratio:.1f}:1 ({retr} retrieval / {intro} intro, target >= 3:1)")
            print(f"  Learner floor    : {floor * 100:.0f}%  (target >= 40%)")
            print(f"  Auditor catches  : {catches}")
            print(f"  Cold recalls     : {cold}")
            print(f"  Avg onset latency: {onset} ms")
        else:
            print("  (No v3 scorecard saved for this session)")

        transcript_rows = conn.execute(
            "SELECT seq, speaker, text FROM transcript_entries WHERE session_id = ? ORDER BY seq",
            (sid,),
        ).fetchall()

        known_scripts = [
            r[0]
            for r in conn.execute(
                "SELECT target_script FROM skill_items WHERE language_code = ? AND mastery_stage != 'NEW'",
                (lang,),
            ).fetchall()
        ]
        l2_stats = compute_tutor_l2_stats(lang, transcript_rows, known_scripts)
        if l2_stats:
            print(f"  Tutor L2 presence: {l2_stats}")

        skills = conn.execute(
            "SELECT mastery_stage, COUNT(*) FROM skill_items WHERE language_code = ? GROUP BY mastery_stage",
            (lang,),
        ).fetchall()
        print("  Skill graph      :", ", ".join(f"{st}={cnt}" for st, cnt in skills))

        if notes:
            print("\n=== ANNOTATED NOTES ===")
            print(notes)

        print("\n=== TRANSCRIPT ===")
        for seq, spk, txt in transcript_rows:
            print(f"  [{seq:02d}] {spk:6s}: {txt}")

    try:
        pid = adb(["shell", "pidof", "com.lix.app"]).strip()
        if pid:
            logs = adb(["logcat", "-d", f"--pid={pid}"])
            jank = sum(1 for l in logs.splitlines() if "Choreographer: Skipped" in l)
            underruns = sum(1 for l in logs.splitlines() if "AudioTrack: restartIfDisabled" in l)
            directives = sum(1 for l in logs.splitlines() if "Injected silent [DIRECTOR]" in l)
            audio_audits = sum(1 for l in logs.splitlines() if "Blind audio audit" in l)
            disconnect_lines = [l for l in logs.splitlines() if "Disconnecting transport" in l]
            director_lines = [
                l.split("LixDirector: ", 1)[1]
                for l in logs.splitlines()
                if "LixDirector: " in l
            ]
            injected_lines = [
                l.split("Injected silent [DIRECTOR] ", 1)[1]
                for l in logs.splitlines()
                if "Injected silent [DIRECTOR] " in l
            ]
            replay_lines = [l.split("ReplayFix: ", 1)[1] for l in logs.splitlines() if "ReplayFix: " in l]
            print(f"\n=== RUNTIME TELEMETRY (PID {pid}) ===")
            print(f"  Choreographer jank events : {jank}")
            print(f"  AudioTrack underruns      : {underruns}")
            print(f"  Silent [DIRECTOR] cues    : {directives}")
            print(f"  Blind audio audits        : {audio_audits}")
            if disconnect_lines:
                print(f"  Transport stats           : {disconnect_lines[-1].split('Disconnecting transport ')[-1]}")
            if director_lines:
                print("\n=== DIRECTOR DECISIONS ===")
                for line in director_lines[-30:]:
                    print(f"  {line}")
            if injected_lines:
                print("\n=== INJECTED [DIRECTOR] CUES ===")
                for line in injected_lines[-20:]:
                    print(f"  {line}")
            if replay_lines:
                print("\n=== REPLAY & FIX CONTOURS ===")
                for line in replay_lines:
                    print(f"  {line}")
    except Exception as exc:
        print(f"\n(Skipped logcat telemetry: {exc})")

    return 0


if __name__ == "__main__":
    sys.exit(main())
