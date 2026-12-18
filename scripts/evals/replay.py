"""Replay trusted Lix snapshots without switching branches or using developer settings."""
import argparse
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
import time
import xml.etree.ElementTree as ET

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
CONFIG = json.loads((HERE / "cases.json").read_text())


def git(*args):
    return subprocess.check_output(["git", *args], cwd=ROOT)


def export(revision, work):
    archive = git("archive", revision, "app", "gradle", "gradlew", "build.gradle.kts",
                  "settings.gradle.kts", "gradle.properties")
    subprocess.run(["tar", "-x", "-C", work], input=archive, check=True)


def capture_adapter(work):
    # Compile a test-only copy with deterministic substitutes for Android hardware.
    path = "java/com/lix/app/audio"
    source = (work / "app/src/main" / path / "AndroidAudioCapture.kt").read_text()
    source = source.replace("class AndroidAudioCapture", "private class ReplayCapture")
    source = source.replace("import android.media.AudioRecord", "").replace("AudioRecord", "ScriptedRecord")
    source = re.sub(r"(?m)^\s*(?:Log\.\w+|Process.setThreadPriority|attachHardwareEffects)\(.*$", "", source)
    source = re.sub(r"(?m)^\s*import android\.(os.Process|util.Log)$", "", source)
    test = (HERE / "CaptureReplayTest.kt").read_text()
    imports, body = test.split("// Only injected")
    source = source.replace("package com.lix.app.audio", imports)
    dest = work / "app/src/test" / path / "CaptureReplayTest.kt"
    dest.parent.mkdir(parents=True, exist_ok=True)
    dest.write_text(source + "\n// Only injected" + body)


def inject(case, work):
    if case["runner"] == "api29":
        dest = work / "app/src/androidTest/java/com/lix/app/data"
        dest.mkdir(parents=True, exist_ok=True)
        shutil.copy(HERE / "ProgressReplayTest.kt", dest)
    elif "CaptureReplayTest" in case["tests"]:
        capture_adapter(work)
    else:
        for name in case["tests"]:
            path, = [
                p for p in git("ls-tree", "-r", "--name-only", case["fix"], "app/src/test")
                .decode().splitlines() if p.endswith("/" + name + ".kt")]
            text = git("show", case["fix"] + ":" + path).decode()
            if name == "TranscriptSanitizerTest":
                source = next(work.glob("app/src/main/**/TranscriptRichContent.kt")).read_text()
                if "fun sanitizeMandarinDisplayText(text: String):" in source:
                    text = re.sub(r",\s*phonetics,?", "", text)
            (work / path).write_text(text)


def run(case, work, full=False):
    env = {k: os.environ[k] for k in ("PATH", "JAVA_HOME", "ANDROID_HOME", "HOME", "LANG")
           if k in os.environ}
    if case["runner"] == "api29":
        # Only the current trusted launcher may select a device.
        command = ["bash", HERE.parent / "emulator_test.sh", "29", "google_apis_playstore"]
        env["LIX_REPLAY"] = "1"
    else:
        command = ["./gradlew", "--offline", "--build-cache", "--max-workers=3", "testDebugUnitTest"]
        if not full:
            for name in case["tests"]:
                command.extend(["--tests", "*." + name])
    started = time.monotonic()
    proc = subprocess.run(command, cwd=work, env=env, stdout=subprocess.PIPE,
                          stderr=subprocess.STDOUT, text=True, timeout=900)
    failed = []
    count = 0
    if case["runner"] == "jvm":
        for path in work.glob("app/build/test-results/testDebugUnitTest/TEST-*.xml"):
            suite = ET.parse(path).getroot()
            for test in suite.findall("testcase"):
                if test.find("skipped") is not None:
                    continue
                count += 1
                error = test.find("failure")
                if error is not None:
                    failed.append((test.get("classname").split(".")[-1], test.get("name"), error.get("type")))
    else:
        count = int("ProgressReplayTest.accumulates" in proc.stdout or "PASS completed=1 " in proc.stdout)
        if count and proc.returncode:
            failed.append(("ProgressReplayTest", "accumulates", "instrumentation"))
    status = "blocked"
    if not proc.returncode and count and not failed:
        status = "green"
    elif failed and all(f[0] in case["tests"] for f in failed):
        status = "red"
    if status == "blocked":
        print(proc.stdout[-1800:], flush=True)
    return dict(status=status, tests=count, failures=failed, seconds=round(time.monotonic() - started, 1))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("prefix", nargs="*", help="Fix IDs. Defaults to JVM controls.")
    args = parser.parse_args()
    cases = [case for case in CONFIG["cases"] if
             (any(case["fix"].startswith(p) for p in args.prefix) if args.prefix else case["runner"] == "jvm")]
    if not cases:
        parser.error("No cases selected")
    success = True
    for case in cases:
        with tempfile.TemporaryDirectory() as folder:
            work = Path(folder)
            for side, expected in (("parent", "red"), ("fix", "green")):
                export(case[side], work)
                inject(case, work)
                result = run(case, work)
                print(json.dumps(dict(id=case["fix"][:7], side=side, **result)), flush=True)
                success &= result["status"] == expected
    return int(not success)


if __name__ == "__main__":
    raise SystemExit(main())
