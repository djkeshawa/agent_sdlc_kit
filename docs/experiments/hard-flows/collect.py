"""Capture finished, unmodified submissions and grade preserved code apart from its workflow."""
import argparse
import hashlib
import json
import os
import shutil
from pathlib import Path

from assignment import names
from grade import grade
from prepare import git, plan, write


BASE = Path.cwd()


def lines(p):
    return p.read_text().splitlines() if p.is_file() else []


def capture(row):
    name, task, lang, route = [row[k] for k in ("run", "task", "language", "route")]
    src = Path(os.environ["ARENA"]) / "agent" / name
    proto = json.loads((BASE / "public" / (name + ".json")).read_text())
    gitdir = src / ".git"
    finish = gitdir / "finish-utc"
    if not finish.is_file():
        return None
    dest = BASE / "archive" / name
    out = BASE / "results" / (name + ".json")
    if out.exists():
        return None
    prod, driver, smoke = names(task, lang)
    files = set(git(src, "diff", "--name-only", proto["base"]).splitlines())
    files.update(git(src, "ls-files", "--others", "--exclude-standard").splitlines())
    artifacts = {f: (src / f).stat().st_size for f in sorted(files) if (src / f).is_file() and not (src / f).is_symlink()}
    retained = [prod, driver, "REVIEW.md", "WORKFLOW.md", "TASK.md", smoke, "docs/test-links/PAY-100.md"]
    for f in retained:
        if (src / f).is_file() and not (src / f).is_symlink():
            (dest / f).parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(src / f, dest / f)
    for f in (smoke, "TASK.md", "test"):
        assert hashlib.sha256((src / f).read_bytes()).hexdigest() == proto["inputs"][f]
    elapsed = int(finish.read_text()) - int((gitdir / "start-utc").read_text())
    commands = lines(gitdir / ("pilot-commands" if route == "local" else "openspec-commands"))
    receipt = {**row, "start": int((gitdir / "start-utc").read_text()), "finish": int(finish.read_text()),
               "seconds": elapsed, "artifacts": artifacts, "commands": commands, "test_calls": len(lines(gitdir / "test-calls")),
               "branch": git(src, "branch", "--show-current"), "head": git(src, "rev-parse", "HEAD"),
               "test_links": (src / "docs/test-links/PAY-100.md").is_file(),
               "verified": (src / ".sdlc/verify.json").is_file()}
    if route == "jira":
        for log in sorted((src / ".sdlc/logs").glob("*")):
            if log.is_file() and "verify" in log.name.lower():
                receipt["verify_log"] = lines(log)[-5:]
    write(dest / "receipt.json", json.dumps(receipt, indent=2)+"\n")
    if not ((dest / prod).exists() and (dest / driver).exists()):
        print("INCOMPLETE", name, list(artifacts)[:10], flush=True)
        return None
    result = grade(dest, task, lang)
    write(out, json.dumps(result, indent=2)+"\n")
    b, t = result["behavior"], result["testing"]
    print(name, route, task, lang, elapsed, "s", result["suite"][:35], b["passed"], b["total"], b["fatal"][:35],
          t["control"][:2], t["score"], {k: v[0] for k, v in t["faults"].items() if v[0] != "assertion"}, flush=True)
    return result


if __name__ == "__main__":
    ap = argparse.ArgumentParser()
    ap.add_argument("runs", nargs="*")
    opts = ap.parse_args()
    for r in plan():
        if not opts.runs or r["run"] in opts.runs:
            capture(r)
