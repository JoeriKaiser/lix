"""Advisory comparison of verification changes. Read blobs from Git, never run PR code."""
import argparse
from collections import Counter
import json
import re
import subprocess


def git(*args):
    return subprocess.check_output(["git", *args], stderr=subprocess.DEVNULL)


def signals(path, text):
    test = "/test/" in path or "/androidTest/" in path or "/sharedTest/" in path or path.startswith("scripts/test_")
    if "/resources/specs/" in path and path.endswith(".json"):
        try:
            cases = json.loads(text)
            for case in cases:
                yield 1, "spec expectation", json.dumps(case, sort_keys=True)
        except (ValueError, TypeError):
            yield 1, "malformed spec", ""
        return
    for line, raw in enumerate(text.splitlines(), 1):
        value = re.sub(r"\s+", "", raw)
        if test:
            if re.search(r"@Test\b|\bdef test_", raw):
                yield line, "test", value
            if re.search(r"\bassert\w*\s*\(", raw):
                yield line, "assertion", value
            if re.search(r"@Ignore\b|@Disabled\b|@(?:unittest\.)?skip|assumeTrue\(", raw):
                yield line, "disabled test", value
            match = re.search(r"for\(seedin(\d+)\.\.(\d+)\)", value)
            if match:
                yield line, "seeds", int(match[2]) - int(match[1]) + 1
        if path.endswith(".kt") and re.search(r"@(?:file:)?Suppress(?:Lint)?\b", raw):
            yield line, "suppression", value
        if path.endswith("lint.xml") and 'severity="ignore"' in value or (
            path.endswith(".gradle.kts") and re.search(r"(warningsAsErrors|abortOnError)=false", value)
        ):
            yield line, "lint relaxed", value
        if path.startswith(".github/workflows/") or path == "Makefile":
            if re.search(r"make (check|android-test)|testDebugUnitTest|lintDebug|unittest discover|emulator_test.sh", raw):
                yield line, "CI check", value


def warnings(before, after):
    def collect(files):
        return [(p, *signal) for p, text in files.items() for signal in signals(p, text)]

    old, new = collect(before), collect(after)
    for source, target, added in [(old, new, False), (new, old, True)]:
        counts = Counter((kind, key) for _, _, kind, key in target)
        for path, line, kind, key in source:
            if counts[kind, key]:
                counts[kind, key] -= 1
                continue
            if kind == "seeds":
                if not added and not any(k == kind and size >= key for _, _, k, size in target):
                    yield path, line, "simulation range reduced or removed"
            elif added == (kind in {"disabled test", "suppression", "lint relaxed", "malformed spec"}):
                yield path, line, kind + (" added" if added else " removed or changed")


def main(base, head):
    try:
        ancestor = git("merge-base", base, head).decode().strip()
        paths = git("diff", "--no-renames", "--name-only", "-z", ancestor, head).split(b"\0")
        snapshots = []
        for revision in (ancestor, head):
            files = {}
            for raw in paths:
                if raw.endswith((b".kt", b".kts", b".py", b".json", b".xml", b".yml", b".yaml", b"Makefile")):
                    path = raw.decode(errors="replace")
                    try:
                        files[path] = git("show", f"{revision}:{path}").decode(errors="replace")
                    except subprocess.CalledProcessError:
                        continue  # Added or deleted file.
            snapshots.append(files)
    except subprocess.CalledProcessError:
        print("Integrity comparison unavailable. Check base and history.")
        return
    for path, line, reason in warnings(*snapshots):
        print(f"Review {ascii(path)}:{line} {reason}")


def parse_args(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "base",
        nargs="?",
        default="main",
        help="Base Git revision to compare against (default: main)",
    )
    parser.add_argument(
        "head",
        nargs="?",
        default="HEAD",
        help="Head Git revision to inspect (default: HEAD)",
    )
    return parser.parse_args(argv)


if __name__ == "__main__":
    args = parse_args()
    main(args.base, args.head)
