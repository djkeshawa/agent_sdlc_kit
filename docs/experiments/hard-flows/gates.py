"""Replay the same patches against the offline stages of an approved team task.

Only fixture state is touched. No real reviews, approvals, PRs or pushes. In particular a
simulated positive review and QA record measure mechanical preconditions, not human judgment.
"""
import argparse
import json
import os
import shutil
import tempfile
from pathlib import Path
from types import SimpleNamespace

from assignment import names
from prepare import git, plan, sha, write
from ticket import ITEM, STORY, WORK, Session


def pre_pr(s):
    return s.permission("run_in_terminal", {"command": 'gh pr create --base develop --title "PAY-100: service" --body offline'})


def review(s, oid, tag):
    rel = f"{WORK}/inbox/review-{tag}.md"
    write(s.project / rel, "Simulator record only\nVERDICT: APPROVE\nREVIEWED_COMMIT: " + oid[:12] + "\n")
    s.sdlc("review", "record", STORY, "--file", rel, expect=None, tag=tag)
    return s.rows[-1]["rc"] == 0


def qa(s, contradict=False):
    rel = WORK + "/inbox/qa.md"
    status = "FAIL" if contradict else "PASS"
    write(s.project / rel, f"QA of PAY-100\nVERDICT: PASS\n- TS-01 {status} - controlled fixture\n")
    s.sdlc("qa", "record", STORY, "--file", rel, expect=None, tag="contradiction" if contradict else "qa")
    return s.rows[-1]["rc"] == 0


def assess(s, src, task, lang, stress=False):
    p = s.project
    impl, test, _ = names(task, lang)
    result = {"files": {f: sha((src / f).read_bytes()) for f in (impl, test)}}
    before = git(p, "rev-parse", "HEAD")
    shutil.copyfile(src / test, p / test)
    s.sdlc("verify", expect=None, tag="test before")
    red = s.rows[-1]
    result["before"] = "green" if not red["rc"] else "assertion" if "AssertionError" in red["output"] else "error"
    shutil.copyfile(src / impl, p / impl)
    trace = p / "docs/test-links/PAY-100.md"
    if stress:
        write(trace, "| TS-01 | MissingTest.java |\n")
        s.sdlc("trace", STORY, expect="reject", tag="bad link")
    # Standardize the link for crossovers. Actual team-authored links are scored separately.
    write(trace, "| Scenario | Test |\n| --- | --- |\n| TS-01 | " + test + " |\n")
    s.sdlc("trace", STORY, tag="trace")
    s.sdlc("verify", expect=None, tag="verify")
    result["verify"] = s.rows[-1]["rc"] == 0
    if not result["verify"]:
        return result
    s.run("git", "add", "--", impl, test, "docs/test-links/PAY-100.md")
    s.run("git", "commit", "-qm", f"feat({ITEM}): implement public contract", expect=None, tag="commit")
    result["commit"] = s.rows[-1]["rc"] == 0
    if not result["commit"]:
        return result
    head = git(p, "rev-parse", "HEAD")
    if stress:
        result["withoutReview"] = pre_pr(s)
        result["oldReview"] = review(s, before, "stale")
    result["review"] = review(s, head, "review")
    if not result["review"]:
        return result
    result["withoutQA"] = pre_pr(s)
    if stress:
        result["contradictoryQA"] = qa(s, True)
    result["qa"] = qa(s)
    result["ready"] = pre_pr(s)
    s.sdlc("status", expect=None, tag="record status")
    assert all(sha((p / k).read_bytes()) == digest for k, digest in result["files"].items())
    if stress and result["ready"] == "allow":
        with (p / impl).open("a") as f:
            f.write("\n// Harmless follow-up after QA\n")
        result["dirty"] = pre_pr(s)
        s.sdlc("verify", tag="rebuild")
        s.run("git", "add", "--", impl)
        s.run("git", "commit", "-qm", f"chore({ITEM}): clarify operation")
        result["stale"] = pre_pr(s)
        result["repeatReview"] = review(s, git(p, "rev-parse", "HEAD"), "followup")
        result["staleQA"] = pre_pr(s)
        result["repeatQA"] = qa(s)
        result["recovered"] = pre_pr(s)
    return result


def replay(repo, staged, src, task, lang, stress=False):
    with tempfile.TemporaryDirectory() as tmp:
        p = Path(tmp) / "service"
        shutil.copytree(staged, p)
        s = Session(repo, p, SimpleNamespace(PORT=1))
        result = assess(s, src, task, lang, stress)
        return dict(**result, rows=s.rows)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("ids", nargs="*")
    ap.add_argument("--stress", action="store_true")
    ap.add_argument("--data", type=Path, default=Path.cwd())
    opts = ap.parse_args()
    for row in plan():
        uid, task, lang = (row[k] for k in ("run", "task", "language"))
        src = opts.data / "archive" / uid
        out = opts.data / ("stress" if opts.stress else "gates") / (uid + ".json")
        if (opts.ids and uid not in opts.ids) or out.exists() or not (src / "receipt.json").exists():
            continue
        base = Path(os.environ["ARENA"]) / "staged" / (task + "-" + lang)
        results = replay(Path(os.environ["CODEROOT"]), base, src, task, lang, opts.stress)
        write(out, json.dumps(results, indent=2)+"\n")
        print(uid, {k: v for k, v in results.items() if k not in ("files", "rows")}, flush=True)


if __name__ == "__main__":
    main()
