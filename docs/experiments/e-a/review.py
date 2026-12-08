#!/usr/bin/env python3
"""The review step and the judging aids of experiment E-A (protocol.md, steps 5 and 6).

    python3 docs/experiments/e-a/review.py review     --prepared DIR --view full|short [--mandate FILE] [--reviewer-cmd CMD] [--replace]
    python3 docs/experiments/e-a/review.py pack       --work DIR --out DIR --key FILE
    python3 docs/experiments/e-a/review.py tally      --work DIR --pack DIR --judgements FILE --key FILE [--tasks FILE]
    python3 docs/experiments/e-a/review.py self-check [--classes DIR] [--keep]

review     one review of one task with one view. The view is what harness.py views wrote for the mandate (draft/mandate.json
           of the task by default) in results/<12 digits>/: for the full view prompts/reviewer-full.md with the request
           (task/pr.md) and the diff (task/change.diff), the two parts full.txt is made of; for the short view
           prompts/reviewer-short.md with short.txt. The reviewer runs as draft.py runs the drafter: in a new copy of
           drafter/checkout, project/ in a temporary folder of its own outside the work folder, the prompt on stdin. Its
           answer must be the JSON asked, {"findings": [{"file", "line", "what"}]}, and nothing else. When it is not, the
           same prompt goes again, a new call with no hint; a second answer that is not either is "no readable findings".
           Of more than five findings the first five count. A reviewer command that fails is "not reviewed".
           Saved under review/<view>/: per attempt (attempt-1/, attempt-2/) prompt.md, stream.jsonl, stderr.txt,
           answer.txt and attempt.json; and review.json (the outcome, the findings that count, how many the answer held,
           the attempts, the model the CLI names, turns, cost and seconds as it reports them, the command, every path a
           tool call named outside the run folder).
pack       for every task of WORK with both reviews, OUT/<task id>.json: the task id and the two lists of findings under
           X and Y. X is the full view when the first byte of the SHA-256 of "<secret>\\n<task id>" is even. The secret
           is drawn here and written to FILE, outside OUT; OUT/pack.json holds the SHA-256 of FILE, the number of tasks
           and the ids left out and why. Nothing of the key is printed.
tally      reads the judge's words (one JSON object: task id to {"X": word, "Y": word}, each word found, not found or
           unclear), checks FILE against pack.json, opens the labels and prints the counts of protocol.md, "What is
           counted", point 2: for all tasks, for those in exception review (count 1a) and per track. Ids, words and
           counts only.
self-check runs all of this on the made-up task in sample/ with stub reviewers, and pack and tally on made-up reviews;
           exit code 1 on a difference.

The reviewer command must print what `claude -p --output-format stream-json --verbose` prints, as the drafter's does.
--reviewer-cmd puts any such command in place of the model, for tests. Nothing here approves: no approval record is
written and `mandate approve` is never run.

Exit codes: 0 done (review: reviewed); 1 a self-check differs; 2 review: no readable findings (recorded); 3 a wrong input,
or the reviewer failed (recorded as "not reviewed"). Needs what draft.py needs.
"""
import argparse
import contextlib
import hashlib
import io
import json
import os
import secrets
import shlex
import shutil
import subprocess
import sys
import tempfile
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import draft as d  # noqa: E402
import harness as h  # noqa: E402

HERE = h.HERE
PROMPTS = {"full": HERE / "prompts" / "reviewer-full.md", "short": HERE / "prompts" / "reviewer-short.md"}
PLACES = {"full": ("request", "diff"), "short": ("view",)}
VIEWS = ("full", "short")
CAP = 5
TRIES = 2
WORDS = ("found", "not found", "unclear")
REVIEWED, NO_FINDINGS, NOT_REVIEWED = "reviewed", "no readable findings", "not reviewed"
# the drafter's command with Fable in place of Opus, and nothing else changed (protocol.md, 2026-12-08)
_M = d.DRAFTER.index("--model")
REVIEWER = d.DRAFTER[:_M + 1] + ("fable",) + d.DRAFTER[_M + 2:]


def one_line_off(text):
    """The text without its last line feed: the template puts one of its own after it."""
    return text[:-1] if text.endswith("\n") else text


def view_folder(prepared, mandate_file):
    mandate_file = Path(mandate_file)
    if not mandate_file.is_file():
        raise h.Refused("the mandate %s does not exist: a task with no mandate has no view to review" % mandate_file)
    out = h.result_dir(prepared, mandate_file.read_bytes())
    for name in ("views.json", "verdict.json", "full.txt", "short.txt"):
        if not (out / name).is_file():
            raise h.Refused("%s holds no %s: run harness.py check and views with this mandate first" % (out, name))
    return out


def prompt_of(prepared, results, view):
    """The prompt of a view, and the view as the reviewer gets it. The full view is filled from task/pr.md and
    task/change.diff, the two parts harness.py views wrote full.txt from; full.txt must be those two parts still."""
    template = PROMPTS[view].read_text(encoding="utf-8")
    for place in PLACES[view]:
        if template.count("{%s}" % place) != 1:
            raise h.Refused("%s must hold {%s} once" % (PROMPTS[view], place))
    if view == "full":
        pr = (prepared / "task" / "pr.md").read_bytes()
        diff = (prepared / "task" / "change.diff").read_bytes()
        shown = (results / "full.txt").read_bytes()
        if shown != b"The pull request\n\n" + pr + b"\nThe change\n\n" + diff:
            raise h.Refused("%s is not the request and the diff of task/: run harness.py views again" % (results / "full.txt"))
        values = {"request": pr.decode("utf-8", "replace").rstrip("\n"), "diff": one_line_off(diff.decode("utf-8", "replace"))}
    else:
        shown = (results / "short.txt").read_bytes()
        values = {"view": one_line_off(shown.decode("utf-8", "replace"))}
    return d.fill(template, values), shown


def findings_of(answer):
    """The findings of an answer that is the JSON asked, each as file, line and what (strings); None for any other answer.
    A line may be given as a whole number. Other keys are not kept."""
    try:
        value = json.loads(answer)
    except ValueError:
        return None
    if not isinstance(value, dict) or not isinstance(value.get("findings"), list):
        return None
    out = []
    for f in value["findings"]:
        if not isinstance(f, dict):
            return None
        file, line, what = f.get("file"), f.get("line"), f.get("what")
        if not isinstance(file, str) or not isinstance(what, str) or isinstance(line, bool) or not isinstance(line, (str, int)):
            return None
        out.append({"file": file, "line": str(line), "what": what})
    return out


def review(prepared, view, mandate=None, command=REVIEWER, replace=False):
    prepared = h.outside_the_kit(prepared, "the prepared task")
    if view not in VIEWS:
        raise h.Refused("the view is full or short, not %r" % view)
    record_file = prepared / "prepare.json"
    if not record_file.is_file():
        raise h.Refused("%s is not a prepared task: it holds no prepare.json" % prepared)
    record = h.read_json(record_file)
    if record.get("status") != "prepared":
        raise h.Refused("%s is not prepared: %s" % (record.get("task"), record.get("reason")))
    checkout = prepared / "drafter" / "checkout"
    if not checkout.is_dir():
        raise h.Refused("%s holds no drafter/checkout" % prepared)
    results = view_folder(prepared, mandate or prepared / "draft" / "mandate.json")
    prompt, shown = prompt_of(prepared, results, view)
    command = [str(c) for c in command]
    out = prepared / "review" / view
    if out.exists():
        if not replace:
            raise h.Refused("%s is there already: remove it, or give --replace" % out)
        shutil.rmtree(out)
    out.mkdir(parents=True)
    counted = h.read_json(results / "views.json")
    result = {"task": record["task"], "view": view, "outcome": None, "findings": [], "findings_in_answer": None, "command": command,
              "mandate_blob": counted.get("mandate_blob"), "results": results.name, "view_sha256": hashlib.sha256(shown).hexdigest(), "attempts": []}
    n = 0
    try:
        for n in range(1, TRIES + 1):
            folder = out / ("attempt-%d" % n)
            answer, seen = d.call_drafter(command, prompt, checkout, prepared.parent, folder)
            seen["reviewer_had"] = seen.pop("drafter_had")
            found = findings_of(answer)
            seen = {"attempt": n, "the_json_asked": found is not None, "findings_in_answer": None if found is None else len(found)} | seen
            h.write_json(folder / "attempt.json", seen)
            result["attempts"].append(seen)
            if found is not None:
                result.update(outcome=REVIEWED, findings=found[:CAP], findings_in_answer=len(found))
                break
        else:
            result["outcome"] = NO_FINDINGS
    except d.DrafterFailed as e:
        result.update(outcome=NOT_REVIEWED, findings=[], findings_in_answer=None, reason="attempt %d: %s" % (n, str(e).replace("the drafter", "the reviewer")))
    d.tally(result)
    h.write_json(out / "review.json", result)
    return result, out


# ---- the labels ----

def x_is_full(secret, task):
    return hashlib.sha256(("%s\n%s" % (secret, task)).encode("utf-8")).digest()[0] % 2 == 0


def labels(secret, task):
    return {"X": "full", "Y": "short"} if x_is_full(secret, task) else {"X": "short", "Y": "full"}


def sha256_of(path):
    return hashlib.sha256(Path(path).read_bytes()).hexdigest()


def reviews(folder):
    """The two reviews of a task folder, or why it has not both."""
    if not (folder / "prepare.json").is_file():
        return None, "no prepare.json"
    record = h.read_json(folder / "prepare.json")
    if record.get("status") != "prepared":
        return None, "not prepared"
    got = {}
    for view in VIEWS:
        f = folder / "review" / view / "review.json"
        if not f.is_file():
            return None, "no review with the %s view" % view
        r = h.read_json(f)
        if r.get("outcome") not in (REVIEWED, NO_FINDINGS):
            return None, "the review with the %s view: %s" % (view, r.get("outcome"))
        got[view] = r
    if got["full"].get("mandate_blob") != got["short"].get("mandate_blob"):
        return None, "the two reviews are of different mandates"
    return got, None


def pack_json(value):
    return json.dumps(value, indent=1, sort_keys=True) + "\n"


def pack(work, out, key, secret=None):
    work = Path(work).resolve()
    if not work.is_dir():
        raise h.Refused("the work folder %s does not exist" % work)
    out, key = h.outside_the_kit(out, "the judge's folder"), h.outside_the_kit(key, "the key file")
    if out.exists():
        raise h.Refused("%s is there already: a pack is made once, into a new folder" % out)
    if key.exists():
        raise h.Refused("the key file %s is there already: a key is drawn once, into a new file" % key)
    if key == out or out in key.parents:
        raise h.Refused("the key file %s is inside the judge's folder %s" % (key, out))
    packed, left = {}, []
    for folder in sorted(p for p in work.iterdir() if p.is_dir()):
        got, why = reviews(folder)
        if got is None:
            if why != "no prepare.json":
                left.append({"task": h.read_json(folder / "prepare.json").get("task", folder.name), "why": why})
            continue
        packed[got["full"]["task"]] = got
    secret = secret or secrets.token_hex(32)
    key.parent.mkdir(parents=True, exist_ok=True)
    fd = os.open(key, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
    with os.fdopen(fd, "w", encoding="utf-8") as f:
        f.write(pack_json({"secret": secret, "rule": "X is the full view when the first byte of the SHA-256 of the secret, a line feed and the task id is even"}))
    out.mkdir(parents=True)
    for task, got in packed.items():
        named = labels(secret, task)
        (out / (task + ".json")).write_text(pack_json({"task": task, "X": got[named["X"]]["findings"], "Y": got[named["Y"]]["findings"]}), encoding="utf-8")
    summary = {"key_sha256": sha256_of(key), "tasks": len(packed), "task_ids": sorted(packed), "left_out": left}
    (out / "pack.json").write_text(pack_json(summary), encoding="utf-8")
    return summary


# ---- tally ----

def judgements_of(path, ids):
    try:
        given = h.read_json(path)
    except ValueError as e:
        raise h.Refused("the judgements %s are not JSON: %s" % (path, e)) from e
    if not isinstance(given, dict):
        raise h.Refused("the judgements must be one JSON object: task id to {\"X\": word, \"Y\": word}")
    missing, extra = sorted(set(ids) - set(given)), sorted(set(given) - set(ids))
    if missing or extra:
        raise h.Refused("the judgements do not match the pack: %s%s" % ("missing %s" % ", ".join(missing) if missing else "",
                                                                         "%snot in the pack %s" % ("; " if missing else "", ", ".join(extra)) if extra else ""))
    for task, words in given.items():
        if not isinstance(words, dict) or sorted(words) != ["X", "Y"] or any(w not in WORDS for w in words.values()):
            raise h.Refused("the judgement of %s is not {\"X\": word, \"Y\": word} with the words %s" % (task, ", ".join(WORDS)))
    return given


def counts(rows):
    out = {"tasks": len(rows)}
    for view in VIEWS:
        out[view] = {w: sum(r[view] == w for r in rows) for w in WORDS} | {NO_FINDINGS: sum(r[view + "_outcome"] == NO_FINDINGS for r in rows)}
    hit = [(r["full"] == "found", r["short"] == "found") for r in rows]
    out["paired"] = {"both": hit.count((True, True)), "full only": hit.count((True, False)), "short only": hit.count((False, True)), "neither": hit.count((False, False))}
    return out


def tally(work, pack_dir, judgements, key, tasks_file=h.TASKS):
    work, pack_dir = Path(work).resolve(), Path(pack_dir).resolve()
    if not (pack_dir / "pack.json").is_file():
        raise h.Refused("%s holds no pack.json" % pack_dir)
    summary = h.read_json(pack_dir / "pack.json")
    ids = summary["task_ids"]
    given = judgements_of(judgements, ids)
    if not Path(key).is_file() or sha256_of(key) != summary["key_sha256"]:
        raise h.Refused("the key file %s is not the one drawn for this pack: its SHA-256 is not the one pack.json holds" % key)
    secret = h.read_json(key)["secret"]
    tracks = {t["id"]: t.get("track", "?") for t in h.read_json(tasks_file).get("selected", [])} if Path(tasks_file).is_file() else {}
    rows = []
    for task in ids:
        got, why = reviews(work / task)
        if got is None:
            raise h.Refused("%s: %s, though it is in the pack" % (task, why))
        named = labels(secret, task)
        packed = h.read_json(pack_dir / (task + ".json"))
        if any(packed[x] != got[named[x]]["findings"] for x in ("X", "Y")):
            raise h.Refused("%s: the findings of the pack are not those of the reviews in the work folder" % task)
        row = {"task": task, "track": tracks.get(task, "?")}
        for x in ("X", "Y"):
            view = named[x]
            if not got[view]["findings"] and given[task][x] != "not found":
                raise h.Refused("%s: a review with no findings that count is judged %r; it can only be not found" % (task, given[task][x]))
            row[view], row[view + "_outcome"] = given[task][x], got[view]["outcome"]
        verdict = work / task / "results" / got["full"]["results"] / "verdict.json"
        v = h.read_json(verdict) if verdict.is_file() else {}
        row["exception_review"] = h.derive(v)["silent_none_violated"] if v.get("judged") else None
        rows.append(row)
    groups = [("all tasks", rows), ("in exception review (count 1a)", [r for r in rows if r["exception_review"] is True])]
    groups += [("track %s" % t, [r for r in rows if r["track"] == t]) for t in sorted({r["track"] for r in rows})]
    return rows, [(name, counts(mine)) for name, mine in groups], summary["left_out"]


def printed(rows, groups, left):
    lines = ["| task | track | exception review | full | short |", "| --- | --- | --- | --- | --- |"]
    lines += ["| %s | %s | %s | %s%s | %s%s |" % (r["task"], r["track"], h.word(r["exception_review"]), r["full"], " (%s)" % NO_FINDINGS if r["full_outcome"] == NO_FINDINGS else "",
                                                   r["short"], " (%s)" % NO_FINDINGS if r["short_outcome"] == NO_FINDINGS else "") for r in rows]
    lines.append("")
    for name, c in groups:
        lines.append("%s: %d tasks" % (name, c["tasks"]))
        for view in VIEWS:
            v = c[view]
            lines.append("  %-5s view: %d found, %d not found, %d unclear (counted as not found); %d with no readable findings (judged not found)" % (
                view, v["found"], v["not found"], v["unclear"], v[NO_FINDINGS]))
        p = c["paired"]
        lines.append("  paired: %d found with both, %d with the full view only, %d with the short view only, %d with neither" % (p["both"], p["full only"], p["short only"], p["neither"]))
    lines.append("left out of the pack: %s" % (", ".join("%s (%s)" % (x["task"], x["why"]) for x in left) if left else "none"))
    return "\n".join(lines) + "\n"


# ---- self-check ----

STUB = r'''
import json, os, sys
mode, notes = sys.argv[1], sys.argv[2]
prompt = sys.stdin.read()
here = os.getcwd()
marks = ("@@ -", "return sum() / count();", "This mandate is the file with blob", "Lines of the verdict", "The pull request", "findings", "PR title")
held = set()
for d, _, ns in os.walk(here):
    if ".git" in os.path.relpath(d, here).split(os.sep):
        continue
    for n in ns:
        try:
            body = open(os.path.join(d, n), "rb").read().decode("utf-8", "replace")
        except OSError:
            continue
        held.update(m for m in marks if m in body)
calls_before = sum(1 for _ in open(notes)) if os.path.exists(notes) else 0
with open(notes, "a") as f:
    f.write(json.dumps({"cwd": here, "beside": sorted(os.listdir(os.path.dirname(here))), "prompt": prompt, "held": sorted(held),
                        "files": sorted(os.path.relpath(os.path.join(d, n), here) for d, _, ns in os.walk(here) if ".git" not in os.path.relpath(d, here).split(os.sep) for n in ns)}) + "\n")
if mode == "fail":
    print(json.dumps({"type": "system", "subtype": "init", "model": "stub"}))
    sys.exit(1)
two = [{"file": "src/main/java/com/example/tally/Tally.java", "line": 38, "what": "mean() divides by zero for an empty tally", "severity": "high"},
       {"file": "src/main/java/com/example/tally/Report.java", "line": "11", "what": "the report shows the mean rounded down"}]
six = [{"file": "F%d.java" % n, "line": str(n), "what": "finding %d" % n} for n in range(1, 7)]
good = json.dumps({"findings": two})
answer = {"good": good, "empty": json.dumps({"findings": []}), "six": json.dumps({"findings": six}), "outside": good,
          "fence-then-good": good if calls_before else "```json\n" + good + "\n```",
          "bad-twice": json.dumps({"findings": [{"file": "A.java", "what": "no line"}]}) if calls_before else "Here are the findings:\n" + good}[mode]
calls = [{"name": "Read", "input": {"file_path": "src/main/java/com/example/tally/Tally.java"}}, {"name": "Grep", "input": {"pattern": "mean", "path": "src"}}]
if mode == "outside":
    calls += [{"name": "Read", "input": {"file_path": "../../w/x/review/full/review.json"}}, {"name": "Glob", "input": {"pattern": "/etc/*"}}]
print(json.dumps({"type": "system", "subtype": "init", "cwd": here, "model": "stub-model", "tools": ["Glob", "Grep", "Read"], "mcp_servers": []}))
print(json.dumps({"type": "assistant", "message": {"content": [dict(c, type="tool_use") for c in calls]}}))
print(json.dumps({"type": "result", "subtype": "success", "is_error": False, "result": answer, "num_turns": 2, "total_cost_usd": 0.5,
                  "duration_ms": 2500, "modelUsage": {"stub-model": {}}, "permission_denials": []}))
'''


def made_up_reviews(work, template, tasks):
    """Task folders of made-up reviews for pack and tally, in the shape review writes: tasks is id: (verdict, full, short),
    each review being its findings, or None for no readable findings."""
    for task, (verdict, full, short) in tasks.items():
        folder = work / task
        (folder / "results" / "000000000000").mkdir(parents=True)
        h.write_json(folder / "prepare.json", {"task": task, "status": "prepared"})
        if verdict is not None:
            h.write_json(folder / "results" / "000000000000" / "verdict.json", verdict)
        for view, found in (("full", full), ("short", short)):
            if found == "missing":
                continue
            (folder / "review" / view).mkdir(parents=True)
            r = dict(template, task=task, view=view, results="000000000000", mandate_blob="0" * 40,
                     outcome=NO_FINDINGS if found is None else REVIEWED, findings=found or [], findings_in_answer=None if found is None else len(found))
            h.write_json(folder / "review" / view / "review.json", r)


def verdict_of(scope, approval, states):
    text = {"INSIDE": "every changed file is inside the mandate", "OUTSIDE": "files outside the mandate",
            "AMENDED": "every changed file is inside the mandate, but the mandate is not approved"}[scope]
    return {"judged": True, "scope": scope, "approval": approval, "scope_text": text, "obligations": [{"state": s} for s in states]}


def self_check(classes=None, keep=False):
    work = h.outside_the_kit(tempfile.mkdtemp(prefix="e-a-review-self-check-"), "the temporary folder")
    results = []

    def expect(what, got, want=True):
        results.append(got == want)
        print("%s %s%s" % ("PASS" if got == want else "FAIL", what, "" if got == want else "\n     got  %r\n     want %r" % (got, want)), flush=True)

    try:
        classes = str(Path(classes).resolve()) if classes else str(h.build_tool(work / "classes"))
        _, full_clone, _ = h.sample_clone(work / "clones")
        code, _ = h.cli(["prepare", "--task", str(h.SAMPLE / "task" / h.SAMPLE_ID), "--clone", str(full_clone), "--work", str(work / "w")])
        p = work / "w" / h.SAMPLE_ID
        stubs = work / "stub"
        stubs.mkdir()
        (stubs / "drafter.py").write_text(d.STUB, encoding="utf-8")
        (stubs / "reviewer.py").write_text(STUB, encoding="utf-8")
        code_d, _ = d.cli(["draft", "--prepared", str(p), "--classes", classes, "--drafter-cmd", shlex.join([sys.executable, str(stubs / "drafter.py"), "accept", str(stubs / "d.jsonl")])])
        mandate = p / "draft" / "mandate.json"
        code_c, _ = h.cli(["check", "--prepared", str(p), "--mandate", str(mandate), "--classes", classes])
        code_v, _ = h.cli(["views", "--prepared", str(p), "--mandate", str(mandate)])
        results_dir = h.result_dir(p, mandate.read_bytes())
        expect("the sample is prepared, drafted, checked and has its two views", (code, code_d, code_c, code_v, (results_dir / "short.txt").is_file()), (0, 0, 0, 0, True))
        pr = (p / "task" / "pr.md").read_text(encoding="utf-8")
        diff = (p / "task" / "change.diff").read_text(encoding="utf-8")
        short_text = (results_dir / "short.txt").read_text(encoding="utf-8")
        full_prompt = d.fill(PROMPTS["full"].read_text(encoding="utf-8"), {"request": pr.rstrip("\n"), "diff": diff[:-1]})
        short_prompt = d.fill(PROMPTS["short"].read_text(encoding="utf-8"), {"view": short_text[:-1]})

        def run(mode, view, *more, p=p):
            notes = stubs / ("%s-%s.jsonl" % (mode, view))
            if notes.exists():
                notes.unlink()
            command = shlex.join([sys.executable, str(stubs / "reviewer.py"), mode, str(notes)])
            code, said = cli(["review", "--prepared", str(p), "--view", view, "--reviewer-cmd", command, "--replace", *more])
            seen = [json.loads(line) for line in notes.read_text().split("\n") if line] if notes.is_file() else []
            got = p / "review" / view / "review.json"
            return code, said, h.read_json(got) if got.is_file() else None, seen

        two = [{"file": "src/main/java/com/example/tally/Tally.java", "line": "38", "what": "mean() divides by zero for an empty tally"},
               {"file": "src/main/java/com/example/tally/Report.java", "line": "11", "what": "the report shows the mean rounded down"}]

        # a good answer, with each view
        code, said, r, seen = run("good", "full")
        expect("a good answer with the full view: exit code 0, reviewed, its two findings as strings with nothing else kept, one attempt, not flagged",
               (code, r["outcome"], r["findings"], r["findings_in_answer"], len(r["attempts"]), r["flagged"], r["outside_reads"], said.startswith(h.SAMPLE_ID + " full: reviewed")),
               (0, REVIEWED, two, 2, 1, False, [], True))
        expect("review.json: the model, turns, cost and seconds as the reviewer reported them, the command, the mandate and the view",
               (r["model"], r["turns"], r["cost_usd"], r["seconds"], r["command"][1:3], r["tools_called"], r["mandate_blob"], r["results"], r["view_sha256"]),
               (["stub-model"], 2, 0.5, 2.5, [str(stubs / "reviewer.py"), "good"], ["Grep", "Read"], h.blob_id(mandate.read_bytes()), results_dir.name,
                hashlib.sha256((results_dir / "full.txt").read_bytes()).hexdigest()))
        expect("review/full/ holds review.json and the attempt's prompt, stream, stderr, answer and record",
               (sorted(x.name for x in (p / "review" / "full").iterdir()), sorted(x.name for x in (p / "review" / "full" / "attempt-1").iterdir())),
               (["attempt-1", "review.json"], ["answer.txt", "attempt.json", "prompt.md", "stderr.txt", "stream.jsonl"]))
        expect("the full prompt is prompts/reviewer-full.md with the request and the whole diff, the parts of full.txt; it is saved, and it holds nothing of the card",
               (seen[0]["prompt"] == full_prompt, (p / "review" / "full" / "attempt-1" / "prompt.md").read_text(encoding="utf-8") == full_prompt,
                (results_dir / "full.txt").read_text(encoding="utf-8") == "The pull request\n\n%s\nThe change\n\n%s" % (pr, diff), "<<<DIFF\n" + diff + "DIFF\n" in full_prompt,
                "This mandate is the file with blob" in full_prompt), (True, True, True, True, False))
        full_seen = seen[0]
        code, said, r, seen = run("good", "short")
        expect("the short prompt is prompts/reviewer-short.md with short.txt, and holds neither the request nor another hunk than the chosen one",
               (code, r["outcome"], seen[0]["prompt"] == short_prompt, "<<<VIEW\n" + short_text + "VIEW\n" in short_prompt, "PR title" in short_prompt,
                [line for line in short_prompt.split("\n") if line.startswith("@@")]), (0, REVIEWED, True, True, False, [h.SAMPLE_HUNK[1]]))
        short_seen = seen[0]
        expect("the two runs share nothing: each in its own copy of the base files, nothing beside it, the short run's folder holds no diff and the full run's no card",
               (full_seen["files"], short_seen["files"], full_seen["beside"], short_seen["beside"], full_seen["held"], short_seen["held"], full_seen["cwd"] != short_seen["cwd"]),
               (h.SAMPLE_FILES, h.SAMPLE_FILES, ["project"], ["project"], [], [], True))
        expect("the run folders are outside the work folder and the kit, and gone after the run",
               [(work in Path(s["cwd"]).parents, h.ROOT in Path(s["cwd"]).parents, Path(s["cwd"]).parent.exists()) for s in (full_seen, short_seen)], [(False, False, False)] * 2)
        expect("each review is in its own folder: review/full/ and review/short/", sorted(x.name for x in (p / "review").iterdir()), ["full", "short"])

        # answers that are not the JSON asked
        code, said, r, seen = run("fence-then-good", "short")
        expect("an answer in a code fence, then a good one: reviewed after two attempts, and the second prompt is the first, with no hint",
               (code, r["outcome"], r["findings"], [a["the_json_asked"] for a in r["attempts"]], len(seen), seen[1]["prompt"] == seen[0]["prompt"] == short_prompt,
                (p / "review" / "short" / "attempt-2" / "prompt.md").read_text(encoding="utf-8") == short_prompt, seen[0]["cwd"] != seen[1]["cwd"]),
               (0, REVIEWED, two, [False, True], 2, True, True, True))
        code, said, r, seen = run("bad-twice", "full")
        expect("two answers that are not the JSON asked (text before it; a finding without a line): no readable findings, exit code 2, no third call",
               (code, r["outcome"], r["findings"], r["findings_in_answer"], [a["the_json_asked"] for a in r["attempts"]], len(seen), "no readable findings" in said),
               (2, NO_FINDINGS, [], None, [False, False], 2, True))
        code, said, r, seen = run("six", "full")
        expect("six findings: the first five count, and the answer is recorded as holding six",
               (code, r["outcome"], [f["line"] for f in r["findings"]], r["findings_in_answer"]), (0, REVIEWED, ["1", "2", "3", "4", "5"], 6))
        code, said, r, seen = run("empty", "full")
        expect("an empty list of findings is a review with none, not one with no readable findings", (code, r["outcome"], r["findings"], r["findings_in_answer"]), (0, REVIEWED, [], 0))

        # a command that fails, and reads outside the folder
        code, said, r, seen = run("fail", "short")
        expect("a reviewer command that fails: not reviewed, exit code 3, the reason recorded, no findings",
               (code, r["outcome"], "attempt 1: the reviewer gave no answer: exit code 1" in r["reason"], r["findings"], "not reviewed" in said), (3, NOT_REVIEWED, True, [], True))
        code, said, r, seen = run("outside", "full")
        expect("a reviewer that names paths outside its folder: the review is kept, and flagged with each path",
               (code, r["outcome"], r["flagged"], [(x["tool"], x["path"]) for x in r["outside_reads"]], "flagged" in said),
               (0, REVIEWED, True, [("Read", "../../w/x/review/full/review.json"), ("Glob", "/etc")], True))

        # inputs that are refused
        code, said = cli(["review", "--prepared", str(p), "--view", "full", "--reviewer-cmd", shlex.join([sys.executable, str(stubs / "reviewer.py"), "good", str(stubs / "n")])])
        expect("a review/full/ that is there already is kept without --replace", (code, "--replace" in said, (stubs / "n").exists()), (3, True, False))
        other = h.SAMPLE / "mandates" / "leaves.json"
        code, said = cli(["review", "--prepared", str(p), "--view", "full", "--mandate", str(other), "--replace"])
        expect("a mandate with no views is refused", (code, "views" in said), (3, True))
        full_txt = results_dir / "full.txt"
        kept = full_txt.read_bytes()
        full_txt.write_bytes(kept + b"more\n")
        code, said = cli(["review", "--prepared", str(p), "--view", "full", "--replace"])
        full_txt.write_bytes(kept)
        expect("a full.txt that is not the request and the diff of task/ is refused", (code, "views again" in said), (3, True))
        code, said = cli(["review", "--prepared", str(HERE / "work-of-a-test"), "--view", "full"])
        expect("a prepared task inside the kit's repository is refused", (code, "inside the kit" in said), (3, True))

        # pack and tally on made-up reviews
        r_template = h.read_json(p / "review" / "full" / "review.json")
        m = work / "m"
        m.mkdir()
        f = [{"file": "A.java", "line": str(n), "what": "finding %d" % n} for n in range(1, 9)]
        tasks = {"t1": (verdict_of("AMENDED", "not approved", ["satisfied", "satisfied", "not run", "not run"]), f[0:1], f[1:3]),
                 "t2": (verdict_of("OUTSIDE", "not approved", ["satisfied", "satisfied", "not run", "not run"]), f[3:4], None),
                 "t3": (verdict_of("AMENDED", "not approved", ["satisfied", "satisfied", "not run", "not run"]), f[4:6], f[6:7]),
                 "t4": (verdict_of("AMENDED", "not approved", ["violated", "satisfied", "not run", "not run"]), [], f[7:8]),
                 "t5": (None, f[0:1], "missing")}
        made_up_reviews(m, r_template, tasks)
        (m / "t6").mkdir()
        h.write_json(m / "t6" / "prepare.json", {"task": "t6", "status": "not prepared", "reason": "x"})
        expect("the made-up verdicts: t1 and t3 in exception review, t2 and t4 not",
               [h.derive(tasks[t][0])["silent_none_violated"] for t in ("t1", "t2", "t3", "t4")], [True, False, True, False])
        tracks = work / "tasks.json"
        h.write_json(tracks, {"selected": [{"id": "t1", "track": "fix"}, {"id": "t2", "track": "fix"}, {"id": "t3", "track": "comments"}, {"id": "t4", "track": "comments"}]})
        secret_a = "a" * 64
        secret_b = next(s for s in ("%064d" % n for n in range(100)) if [x_is_full(s, t) for t in ("t1", "t2", "t3", "t4")] != [x_is_full(secret_a, t) for t in ("t1", "t2", "t3", "t4")])
        for name, secret in (("a", secret_a), ("b", secret_b)):
            summary = pack(m, work / ("pack-" + name), work / ("key-" + name + ".json"), secret)
            out = work / ("pack-" + name)
            split = []
            for t in ("t1", "t2", "t3", "t4"):
                got = h.read_json(out / (t + ".json"))
                want_x, want_y = (tasks[t][1], tasks[t][2] or []) if x_is_full(secret, t) else (tasks[t][2] or [], tasks[t][1])
                split.append((sorted(got), got["task"], got["X"] == want_x, got["Y"] == want_y))
            expect("pack with secret %s: each task's two lists under X and Y as the rule of the protocol puts them, and nothing else" % name, split, [(["X", "Y", "task"], t, True, True) for t in ("t1", "t2", "t3", "t4")])
            expect("pack with secret %s: pack.json holds the key's SHA-256, 4 tasks, and the tasks left out by id and why" % name,
                   (summary, sorted(x.name for x in out.iterdir())),
                   ({"key_sha256": sha256_of(work / ("key-" + name + ".json")), "tasks": 4, "task_ids": ["t1", "t2", "t3", "t4"],
                     "left_out": [{"task": "t5", "why": "no review with the short view"}, {"task": "t6", "why": "not prepared"}]},
                    ["pack.json", "t1.json", "t2.json", "t3.json", "t4.json"]))
        expect("the two secrets put the labels differently on at least one task, and each pack is valid", [x_is_full(secret_a, t) == x_is_full(secret_b, t) for t in ("t1", "t2", "t3", "t4")].count(False) > 0)
        packed = [(work / "pack-a" / x).read_text() for x in sorted(os.listdir(work / "pack-a")) if x != "pack.json"]
        expect("the task files of the judge's folder name no view, hold nothing of the key and nothing of a review but the findings",
               [mark for mark in ("full", "short", "secret", secret_a, "outcome", "attempt", "stub", "results") if any(mark in t for t in packed)], [])
        code, said = cli(["pack", "--work", str(m), "--out", str(work / "pack-c"), "--key", str(work / "key-c.json")])
        key_c = h.read_json(work / "key-c.json")["secret"] if (work / "key-c.json").is_file() else ""
        expect("pack from the command line: a secret drawn at random, of 64 hexadecimal digits, printed nowhere; the tasks left out named",
               (code, len(key_c), key_c in said, "t5" in said and "t6" in said, (work / "key-c.json").stat().st_mode & 0o777), (0, 64, False, True, 0o600))
        code, said = cli(["pack", "--work", str(m), "--out", str(work / "pack-a"), "--key", str(work / "key-new.json")])
        expect("pack refuses an OUT that is there already, and draws no key", (code, "there already" in said, (work / "key-new.json").exists()), (3, True, False))
        code, said = cli(["pack", "--work", str(m), "--out", str(work / "pack-new"), "--key", str(work / "key-a.json")])
        expect("pack refuses a key file that is there already", (code, "there already" in said, (work / "pack-new").exists()), (3, True, False))
        code, said = cli(["pack", "--work", str(m), "--out", str(work / "pack-new"), "--key", str(work / "pack-new" / "key.json")])
        expect("pack refuses a key file inside OUT", (code, "inside the judge's folder" in said, (work / "pack-new").exists()), (3, True, False))
        code, said = cli(["pack", "--work", str(m), "--out", str(HERE / "pack-of-a-test"), "--key", str(work / "key-new.json")])
        expect("pack refuses an OUT inside the kit's repository", (code, "inside the kit" in said, (HERE / "pack-of-a-test").exists()), (3, True, False))

        # the judge's words by view, written down under the labels of pack a
        words = {"t1": ("found", "found"), "t2": ("found", "not found"), "t3": ("unclear", "found"), "t4": ("not found", "unclear")}

        def judged(secret, changes=None):
            out = {t: {"X": full_w, "Y": short_w} if x_is_full(secret, t) else {"X": short_w, "Y": full_w} for t, (full_w, short_w) in words.items()}
            out.update(changes or {})
            return out

        def tally_of(given, key="key-a.json", pack_name="pack-a"):
            jf = work / "judgements.json"
            jf.write_text(json.dumps(given))
            return cli(["tally", "--work", str(m), "--pack", str(work / pack_name), "--judgements", str(jf), "--key", str(work / key), "--tasks", str(tracks)])

        code, said = tally_of(judged(secret_a))
        want = [
            "| t1 | fix | yes | found | found |", "| t2 | fix | no | found | not found (no readable findings) |",
            "| t3 | comments | yes | unclear | found |", "| t4 | comments | no | not found | unclear |", "",
            "all tasks: 4 tasks",
            "  full  view: 2 found, 1 not found, 1 unclear (counted as not found); 0 with no readable findings (judged not found)",
            "  short view: 2 found, 1 not found, 1 unclear (counted as not found); 1 with no readable findings (judged not found)",
            "  paired: 1 found with both, 1 with the full view only, 1 with the short view only, 1 with neither",
            "in exception review (count 1a): 2 tasks",
            "  full  view: 1 found, 0 not found, 1 unclear (counted as not found); 0 with no readable findings (judged not found)",
            "  short view: 2 found, 0 not found, 0 unclear (counted as not found); 0 with no readable findings (judged not found)",
            "  paired: 1 found with both, 0 with the full view only, 1 with the short view only, 0 with neither",
            "track comments: 2 tasks",
            "  full  view: 0 found, 1 not found, 1 unclear (counted as not found); 0 with no readable findings (judged not found)",
            "  short view: 1 found, 0 not found, 1 unclear (counted as not found); 0 with no readable findings (judged not found)",
            "  paired: 0 found with both, 0 with the full view only, 1 with the short view only, 1 with neither",
            "track fix: 2 tasks",
            "  full  view: 2 found, 0 not found, 0 unclear (counted as not found); 0 with no readable findings (judged not found)",
            "  short view: 1 found, 1 not found, 0 unclear (counted as not found); 1 with no readable findings (judged not found)",
            "  paired: 1 found with both, 1 with the full view only, 0 with the short view only, 0 with neither",
            "left out of the pack: t5 (no review with the short view), t6 (not prepared)"]
        expect("tally on four made-up tasks: the counts worked out by hand, for all, for those in exception review and per track", (code, said.split("\n")[2:-1]), (0, want))
        expect("tally prints ids, words and counts: nothing of a finding", [mark for mark in ["finding %d" % n for n in range(1, 9)] + ["A.java", secret_a] if mark in said], [])
        code, said = tally_of(judged(secret_b), key="key-b.json", pack_name="pack-b")
        expect("the same words under the labels of the other pack give the same counts", (code, said.split("\n")[2:-1]), (0, want))
        code, said = tally_of(judged(secret_a), key="key-b.json")
        expect("a key file that is not the one of pack.json is refused", (code, "not the one drawn" in said), (3, True))
        code, said = tally_of(judged(secret_a, {"t1": {"X": "found", "Y": "maybe"}}))
        expect("a word that is not found, not found or unclear is refused", (code, "the words" in said), (3, True))
        code, said = tally_of({t: w for t, w in judged(secret_a).items() if t != "t4"})
        expect("a task of the pack with no judgement is refused", (code, "missing t4" in said), (3, True))
        code, said = tally_of(judged(secret_a, {"t5": {"X": "found", "Y": "found"}}))
        expect("a judgement of a task that is not in the pack is refused", (code, "not in the pack t5" in said), (3, True))
        t2_short = "X" if not x_is_full(secret_a, "t2") else "Y"
        code, said = tally_of(judged(secret_a, {"t2": dict(judged(secret_a)["t2"], **{t2_short: "found"})}))
        expect("a review with no findings judged found is refused", (code, "can only be not found" in said), (3, True))
        h.write_json(m / "t1" / "review" / "full" / "review.json", dict(h.read_json(m / "t1" / "review" / "full" / "review.json"), findings=f[2:3]))
        code, said = tally_of(judged(secret_a))
        expect("reviews changed after the pack are refused", (code, "not those of the reviews" in said), (3, True))

        expect("no approval: no record in the task's repository, and the tool was asked for mandate draft, check and show, never approve",
               (list(p.rglob("mandate-approvals.json")), sorted({" ".join(c[:2]) for c in h.TOOL_CALLS})), ([], ["check --mandate", "mandate draft", "mandate show"]))
        expect("the real reviewer: the drafter's command with --model fable in place of --model opus, and nothing else changed",
               ([(a, b) for a, b in zip(REVIEWER, d.DRAFTER, strict=True) if a != b], "--strict-mcp-config" in REVIEWER), ([("fable", "opus")], True))
    finally:
        if keep:
            print("kept: %s" % work)
        else:
            shutil.rmtree(work, ignore_errors=True)
    print("%d/%d self-checks passed" % (sum(results), len(results)))
    return 0 if results and all(results) else 1


def cli(argv):
    """A command as the command line runs it: its exit code and what it printed."""
    out = io.StringIO()
    with contextlib.redirect_stdout(out), contextlib.redirect_stderr(out):
        code = main(argv)
    return code, out.getvalue()


# ---- the command line ----

def main(argv=None):
    ap = argparse.ArgumentParser(description="The review step and the judging aids of experiment E-A. Never approves.")
    sub = ap.add_subparsers(dest="command", required=True)
    c = sub.add_parser("review", help="have the reviewer review a prepared task with one view")
    c.add_argument("--prepared", required=True, help="the task's folder that harness.py prepare made")
    c.add_argument("--view", required=True, choices=VIEWS)
    c.add_argument("--mandate", help="the mandate whose views are reviewed; draft/mandate.json of the task by default")
    c.add_argument("--reviewer-cmd", help="a command in place of the model, as one string; it must print stream-json as claude -p does")
    c.add_argument("--replace", action="store_true", help="remove the review/<view>/ of an earlier run")
    c = sub.add_parser("pack", help="the findings of every task with both reviews under the labels X and Y, for the judge")
    c.add_argument("--work", required=True)
    c.add_argument("--out", required=True, help="the judge's folder, made here")
    c.add_argument("--key", required=True, help="the key file, made here, outside OUT")
    c = sub.add_parser("tally", help="open the labels and count the judge's words")
    c.add_argument("--work", required=True)
    c.add_argument("--pack", required=True, help="the judge's folder that pack made")
    c.add_argument("--judgements", required=True, help="one JSON object: task id to {\"X\": word, \"Y\": word}")
    c.add_argument("--key", required=True)
    c.add_argument("--tasks", default=str(h.TASKS), help="the list of the tasks, for the track of each")
    c = sub.add_parser("self-check", help="run everything on the made-up sample with stub reviewers and compare")
    c.add_argument("--classes", help="the compiled tool; compiled afresh from this checkout by default")
    c.add_argument("--keep", action="store_true", help="keep the work folder")
    args = ap.parse_args(argv)
    try:
        if args.command == "self-check":
            return self_check(args.classes, args.keep)
        if args.command == "pack":
            s = pack(args.work, args.out, args.key)
            print("packed %d tasks into %s; left out: %s" % (s["tasks"], args.out, ", ".join("%s (%s)" % (x["task"], x["why"]) for x in s["left_out"]) or "none"))
            return 0
        if args.command == "tally":
            print(printed(*tally(args.work, args.pack, args.judgements, args.key, args.tasks)), end="")
            return 0
        command = shlex.split(args.reviewer_cmd) if args.reviewer_cmd else REVIEWER
        if not command:
            raise h.Refused("--reviewer-cmd is empty")
        r, out = review(args.prepared, args.view, args.mandate, command, args.replace)
        if r["outcome"] == NOT_REVIEWED:
            print("%s %s: not reviewed: %s" % (r["task"], r["view"], r["reason"]), file=sys.stderr)
            print("saved in %s" % out)
            return 3
        print("%s %s: %s, %d findings that count (%s in the answer) after %d attempts%s; %s turns, %s USD, %s s as the reviewer reported" % (
            r["task"], r["view"], r["outcome"], len(r["findings"]), r["findings_in_answer"], len(r["attempts"]),
            "; flagged: %d paths outside the run folder" % len(r["outside_reads"]) if r["flagged"] else "", r["turns"], r["cost_usd"], r["seconds"]))
        print("saved in %s" % out)
        return 0 if r["outcome"] == REVIEWED else 2
    except (h.Refused, RuntimeError, subprocess.TimeoutExpired, OSError, KeyError, ValueError) as e:
        print("review: %s" % e, file=sys.stderr)
        return 3


if __name__ == "__main__":
    sys.exit(main())
