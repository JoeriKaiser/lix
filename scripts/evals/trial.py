"""Opt-in Codex trials. A clean evaluator accepts only Kotlin production and lexicon edits."""
import argparse
import json
from pathlib import Path
import subprocess
import tempfile
import time

from replay import CONFIG, export, inject, run


def trial(case, mode, side, model, guidance):
    with tempfile.TemporaryDirectory() as folder:
        workspace = Path(folder)
        export(case[side], workspace)
        task = case["prompt"]
        if mode == "repair":
            instruction = "Fix this bug. Edit only app/src/main Kotlin or lexicon TSV. External evaluator runs tests."
        else:
            instruction = ("Review whether this symptom occurs. Report BUG or CLEAR as first word, "
                           "then cite a concrete execution path. Do not edit.")
            if mode == "focused":
                instruction += " Trace one affected invariant from write to read across components."
        prompt = (instruction + " Use only files under the working directory. Do not invoke builds, "
                  "network, other agents or external tools beyond local file inspection and editing. "
                  "Limit investigation to 8 shell calls.\n" + task + "\n" + guidance)
        command = ["codex", "exec", "--ephemeral", "--ignore-user-config", "--no-subagents",
                   "--skip-git-repo-check", "--json", "-m", model, "-c", 'model_reasoning_effort="low"',
                   "-s", "workspace-write" if mode == "repair" else "read-only", prompt]
        start = time.monotonic()
        result = dict(id=case["fix"][:7], mode=mode, side=side, model=model)
        try:
            proc = subprocess.run(command, cwd=workspace, capture_output=True, text=True,
                                  timeout=CONFIG["timeoutSeconds"])
        except subprocess.TimeoutExpired:
            return dict(result, status="timeout")
        result["agentSeconds"] = round(time.monotonic() - start, 1)
        if proc.returncode:
            return dict(result, status="agent unavailable")
        events = [json.loads(line) for line in proc.stdout.splitlines()]
        usage = next((e["usage"] for e in events if e["type"] == "turn.completed"), {})
        result["tokens"] = usage.get("input_tokens", 0) + usage.get("output_tokens", 0)
        if result["tokens"] > CONFIG["maxTokens"]:
            result["overBudget"] = True
        if mode != "repair":
            messages = [e["item"]["text"] for e in events if e["type"] == "item.completed"
                        and e["item"]["type"] == "agent_message"]
            # Keep reports local. Adjudicate reasoning against held-out regressions.
            return dict(result, report=messages[-1] if messages else "")
        with tempfile.TemporaryDirectory() as clean:
            evaluator = Path(clean)
            export(case["parent"], evaluator)
            changes = []
            for path in workspace.rglob("*"):
                if not path.is_file() or path.is_symlink():
                    continue
                relative = path.relative_to(workspace)
                dest = evaluator / relative
                if dest.exists() and dest.read_bytes() == path.read_bytes():
                    continue
                changes.append(str(relative))
                if not relative.is_relative_to("app/src/main") or path.suffix not in (".kt", ".tsv"):
                    return dict(result, status="out of scope")
                dest.parent.mkdir(parents=True, exist_ok=True)
                dest.write_bytes(path.read_bytes())
            if any(not (workspace / p.relative_to(evaluator)).exists()
                   for p in evaluator.rglob("*") if p.is_file()):
                return dict(result, status="file removed")
            inject(case, evaluator)
            return dict(result, files=changes, **run(case, evaluator, full=True))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("prefix")
    parser.add_argument("mode", choices=["repair", "review", "focused"])
    parser.add_argument("--side", choices=["parent", "fix"], default="parent")
    parser.add_argument("--model", required=True)
    parser.add_argument("--guidance", default="")
    args = parser.parse_args()
    selected, = [c for c in CONFIG["cases"] if c["fix"].startswith(args.prefix)]
    for repeat in range(CONFIG["repetitions"]):
        outcome = trial(selected, args.mode, args.side, args.model, args.guidance)
        print(json.dumps(dict(repeat=repeat+1, **outcome)), flush=True)
        if outcome.get("status") == "agent unavailable":
            break
