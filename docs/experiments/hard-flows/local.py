"""Measure the pilot on the same saved edits without framework-specific files."""
import argparse
import json
import os
import re
import shutil
import subprocess
import tempfile
import time
from pathlib import Path

from assignment import inputs, names
from prepare import git, plan, sha, write
from profile import child_env
from reviewer import reviewer


def snapshot(folder):
    return {p.name: sha(p.read_bytes()) for p in folder.iterdir() if p.is_file()}


def replay(src, task, lang, pilot, where):
    implementation, driver, _ = names(task, lang)
    root = where / "checkout"
    root.mkdir()
    git(root, "init", "--template=", "-qb", "main")
    for key, content in inputs(task, lang).items():
        write(root / key, content)
    git(root, "add", ".")
    git(root, "commit", "-qm", "Starter")
    head = git(root, "rev-parse", "HEAD")
    for f in [implementation, driver]:
        shutil.copyfile(src / f, root / f)
    before = snapshot(root)
    name, content = reviewer(task, lang)
    write(where / "independent" / name, content)
    write(where / "plan.json", json.dumps({"version": 1, "requirements": {"SERVICE-1": {"file": name}}}))
    args = ["check", "HEAD", "--standalone", "--isolate", "--linked", "--parallel"]
    review = ["--acceptance", "../independent", "--review-plan", "../plan.json"]
    runs = {}
    for label, cmd in [("doctor", ["doctor", "HEAD"]), ("scan", ["scan", "HEAD"]), ("local", args), ("independent", args + review)]:
        start = time.monotonic()
        result = subprocess.run(["java", "-jar", str(pilot), *cmd], cwd=root, capture_output=True, text=True, env=child_env(), timeout=360)
        out = result.stdout + result.stderr
        elapsed = round(time.monotonic() - start, 3)
        runs[label] = dict(rc=result.returncode, seconds=elapsed, output=out,
                           edits=re.findall(r"^ISOLATE \| (DETECTED|SURVIVED|INCONCLUSIVE) \| ([^|]+)", out, re.M),
                           linked=re.findall(r"^LINKED \| (DETECTED|SURVIVED|INCONCLUSIVE) \| ([^|]+)", out, re.M))
        assert git(root, "rev-parse", "HEAD") == head and git(root, "write-tree") == git(root, "rev-parse", "HEAD^{tree}")
        assert snapshot(root) == before
    return dict(files={k: before[k] for k in [implementation, driver]}, runs=runs)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("ids", nargs="*")
    ap.add_argument("--data", type=Path, default=Path.cwd())
    ap.add_argument("--pilot", type=Path, default=Path(os.environ.get("ARENA", ".")) / "pilot/kit/sdlc-pilot.jar")
    args = ap.parse_args()
    for row in plan():
        uid = row["run"]
        src, out = args.data / "archive" / uid, args.data / "local" / (uid+".json")
        if (args.ids and uid not in args.ids) or out.exists() or not (src / "receipt.json").is_file():
            continue
        with tempfile.TemporaryDirectory() as tmp:
            results = replay(src, row["task"], row["language"], args.pilot.resolve(), Path(tmp))
        write(out, json.dumps(results, indent=2)+"\n")
        calls = results["runs"]
        print(uid, [(k, v["rc"], len(v["edits"])) for k, v in calls.items()], flush=True)


if __name__ == "__main__":
    main()
