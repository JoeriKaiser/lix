"""Optional local feedback for changed production Kotlin, without an Android build plugin."""
import argparse
from collections import defaultdict
import hashlib
from pathlib import Path
import re
import subprocess
import tempfile
import urllib.request
import xml.etree.ElementTree as ET

VERSION = "2.0.0-alpha.8"
SHA256 = "ccd64e300167dea08270c51b67d5aee0cf1d5f89b1be9f03da8a9dfd4f7dcc4c"
URL = f"https://repo.maven.apache.org/maven2/dev/detekt/detekt-cli/{VERSION}/detekt-cli-{VERSION}-all.jar"
CONFIG = """complexity:
  CyclomaticComplexMethod:
    active: true
    allowedComplexity: 0
exceptions:
  SwallowedException:
    active: true
"""


def tool():
    jar = Path("build/quality") / f"detekt-{VERSION}.jar"
    jar.parent.mkdir(parents=True, exist_ok=True)
    if not jar.exists():
        urllib.request.urlretrieve(URL, jar)
    if hashlib.sha256(jar.read_bytes()).hexdigest() != SHA256:
        raise ValueError(f"Checksum mismatch for {jar}. Remove the incomplete download.")
    return jar.resolve()


def measures(report):
    result = {}
    occurrences = defaultdict(int)
    for file in report.findall("file"):
        for finding in file.findall("error"):
            message = finding.get("message")
            match = re.search(r"The function (.+?) appears .*\(complexity: (\d+)\)", message)
            name, complexity = (match[1], int(match[2])) if match else (finding.get("source"), None)
            key = (file.get("name"), name)
            occurrences[key] += 1
            result[(*key, occurrences[key])] = (int(finding.get("line")), complexity)
    return result


def compare(before, after):
    for key, (line, value) in after.items():
        path, name, _ = key
        old = before.get(key, (0, None))[1]
        if value is None and key not in before:
            yield f"{path}:{line} {name} Preserve the cause and propagate coroutine cancellation."
        elif value is not None and value != old and (old is not None or value > 1):
            yield f"{path}:{line} {name} complexity {old or 'new'} -> {value}. Review decision branches."


def analyze(base, head=None):
    root = "app/src/main/java"
    args = ["git", "diff", "--diff-filter=AM", "--no-renames", "--name-only", "-z", base]
    paths = subprocess.check_output(args + ([head] if head else []) + ["--", root]).decode().split("\0")
    paths = [p for p in paths if p.endswith(".kt")]
    if not paths:
        return []
    jar = tool()
    results = []
    with tempfile.TemporaryDirectory() as folder:
        work = Path(folder)
        (work / "rules.yml").write_text(CONFIG)
        for side, revision in (("before", base), ("after", head)):
            src = work / side
            src.mkdir()
            for path in paths:
                if revision:
                    blob = subprocess.run(["git", "show", f"{revision}:{path}"], capture_output=True)
                    if blob.returncode:
                        continue
                    data = blob.stdout
                else:
                    if Path(path).is_symlink():
                        continue
                    data = Path(path).read_bytes()
                (src / path).parent.mkdir(parents=True, exist_ok=True)
                (src / path).write_bytes(data)
            if not any(src.iterdir()):
                results.append({})
                continue
            subprocess.run(["java", "-jar", jar, "--analysis-mode", "light", "-i", ".",
                            "-c", "../rules.yml", "--report", "checkstyle:../report.xml",
                            "--fail-on-severity", "Never"], cwd=src, check=True, stdout=subprocess.DEVNULL)
            results.append(measures(ET.parse(work / "report.xml")))
    return compare(*results)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("base", nargs="?", default="HEAD")
    parser.add_argument("head", nargs="?")
    for notice in analyze(**vars(parser.parse_args())):
        print(notice)
