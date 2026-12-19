"""Run AndroidJUnitRunner and expose only test identifiers and counts."""
import re
import subprocess
import sys


def summary(output: str, status: int) -> tuple[bool, str]:
    tests = []
    failed = []
    current = {}
    for line in output.splitlines():
        field = re.fullmatch(r"INSTRUMENTATION_STATUS: (class|test)=([\w.$]+)", line)
        if field:
            current[field[1]] = field[2]
        code = re.fullmatch(r"INSTRUMENTATION_STATUS_CODE: (-?\d+)", line)
        if code:
            if int(code[1]) <= 0:
                name = current.get("class", "?") + "." + current.get("test", "?")
                tests.append(name)
                if code[1] != "0":
                    failed.append(name)
            current.clear()
    totals = re.findall(r"^OK \((\d+) tests?\)\s*$", output, re.M)
    valid = (status == 0 and not failed and bool(tests) and totals == [str(len(tests))]
             and output.strip().endswith("INSTRUMENTATION_CODE: -1")
             and not re.search(r"FAILURES!!!|INSTRUMENTATION_FAILED|shortMsg=|Process crashed", output))
    return valid, f"completed={len(tests)} failed={len(failed)} " + " ".join(failed)


def main(replay: bool = False) -> int:
    try:
        proc = subprocess.run(
            ["adb", "shell", "am", "instrument", "-w", "-r",
             *(["-e", "class", "com.lix.app.data.ProgressReplayTest"] if replay else []),
             "com.lix.app.test/androidx.test.runner.AndroidJUnitRunner"],
            capture_output=True, text=True, timeout=600,
        )
    except subprocess.TimeoutExpired:
        print("Instrumentation timed out")
        return 1
    passed, counts = summary(proc.stdout, proc.returncode)
    print("PASS" if passed else "FAIL or incomplete", counts)
    return 0 if passed else 1


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:] == ["--progress-replay"]))
