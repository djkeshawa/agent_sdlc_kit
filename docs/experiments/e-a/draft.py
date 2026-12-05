#!/usr/bin/env python3
"""The drafting step of experiment E-A (protocol.md, step 2): a model writes the mandate, the tool finishes it.

    python3 docs/experiments/e-a/draft.py draft      --prepared DIR --classes DIR [--drafter-cmd CMD] [--replace]
    python3 docs/experiments/e-a/draft.py self-check [--classes DIR] [--keep]

draft      copies drafter/checkout of a task that harness.py prepare made into a new temporary folder, project/ in a
           folder of its own, outside the work folder: no relative path from there reaches anything else of the task.
           The drafter runs there, with prompts/drafter.md and the request (drafter/instruction.md) on stdin. Its
           answer must be one JSON object and nothing else; an answer with text or a code fence around it is refused
           with a fixed message, never mended. The answer is written as docs/mandates/change.json of repo/ on the
           branch main (the base commit), and `sdlc mandate draft change` finishes it there. When the tool refuses it,
           the same prompt goes to the drafter again, a new call, with prompts/drafter-repair.md after it: the last
           answer and the message word for word. At most two repairs; still refused after them is "no mandate".
           The id is always "change", so nothing of the task's id reaches the drafter through the tool's words.
           Saved under draft/: per attempt (attempt-1/ ...) prompt.md, stream.jsonl (what the drafter printed),
           stderr.txt, answer.txt, tool.txt (the tool's message, or the fixed one) and attempt.json; draft.json (the
           outcome, the repairs, the model the CLI names, turns, cost and seconds as it reports them, the command,
           every path a tool call named outside the run folder); and the finished mandate as mandate.json, for
           harness.py check --mandate.
self-check runs draft on the made-up task in sample/ with stub drafters and compares; exit code 1 on a difference.

The drafter command must print what `claude -p --output-format stream-json --verbose` prints: one JSON event per line,
the tool calls in the assistant events and the answer in the result event. --drafter-cmd puts any such command in
place of the model, for tests. Nothing here approves: no approval record is written and `mandate approve` is never run.

Exit codes: 0 a mandate; 1 a self-check differs; 2 no mandate (recorded); 3 a wrong input, or the drafter or the tool
failed (recorded as "not drafted" when the drafter did). Needs what harness.py needs, and the claude CLI for a real run.
"""
import argparse
import contextlib
import io
import json
import os
import re
import shlex
import shutil
import subprocess
import sys
import tempfile
import time
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import harness as h  # noqa: E402

HERE = h.HERE
PROMPT = HERE / "prompts" / "drafter.md"
REPAIR = HERE / "prompts" / "drafter-repair.md"
MANDATE_ID = "change"
REPAIRS = 2
# the drafter of the protocol: Opus, effort high, read-only tools. The other flags keep out what is the user's own and
# not the task's: settings files and hooks (--restricted, which also keeps the file tools in the run folder), CLAUDE.md,
# skills and plugins (--safe-mode), MCP servers, slash commands, a saved transcript of the session, and permission prompts
DRAFTER = ("claude", "-p", "--model", "opus", "--effort", "high", "--tools", "Read,Grep,Glob", "--strict-mcp-config", "--restricted", "--safe-mode",
           "--disable-slash-commands", "--no-session-persistence", "--permission-prompts", "none", "--output-format", "stream-json", "--verbose")
NOT_ONE_OBJECT = "The answer is not a JSON object alone: there is other text or a code fence around it, or it is not JSON. Nothing was written."
READ_TOOLS = ("Glob", "Grep", "Read")
WILD = re.compile(r"[*?\[{]")


class DrafterFailed(Exception):
    """The drafter command gave no answer: no result event, an error, or a time-out."""


def fill(template, values):
    """Each {name} of the template, in one pass: a value that holds "{name}" is not filled again."""
    return re.sub(r"\{(%s)\}" % "|".join(values), lambda m: values[m.group(1)], template)


def prompts(request):
    first = PROMPT.read_text(encoding="utf-8")
    if first.count("{request}") != 1:
        raise h.Refused("%s must hold {request} once" % PROMPT)
    repair = REPAIR.read_text(encoding="utf-8")
    if repair.count("{answer}") != 1 or repair.count("{message}") != 1:
        raise h.Refused("%s must hold {answer} and {message} once each" % REPAIR)
    return fill(first, {"request": request.rstrip("\n")}), repair


# ---- what the drafter did ----

def read_stream(raw):
    """The init event, the result event and every tool call of a stream-json output."""
    init, result, calls = None, None, []
    # cut at "\n" only: a line separator of Unicode may stand unescaped inside a JSON text
    for line in h.text(raw).split("\n"):
        try:
            event = json.loads(line)
        except ValueError:
            continue
        if not isinstance(event, dict):
            continue
        if event.get("type") == "system" and event.get("subtype") == "init":
            init = event
        elif event.get("type") == "result":
            result = event
        elif event.get("type") == "assistant":
            content = (event.get("message") or {}).get("content")
            for block in content if isinstance(content, list) else []:
                if isinstance(block, dict) and block.get("type") == "tool_use":
                    calls.append({"tool": block.get("name"), "input": block.get("input") if isinstance(block.get("input"), dict) else {}})
    return init, result, calls


def fixed_part(pattern):
    """A glob's folders before its first wildcard: what it can reach is under them."""
    parts = []
    for part in pattern.split("/"):
        if WILD.search(part):
            break
        parts.append(part)
    return "/".join(parts) or ("/" if pattern.startswith("/") else ".")


def named_paths(call):
    """Every path a call of a file tool names: the file or folder, and the folder a Glob pattern or a Grep glob starts in."""
    args, out = call["input"], []
    where = args.get("path") if isinstance(args.get("path"), str) else ""
    for key in ("file_path", "path", "notebook_path"):
        if isinstance(args.get(key), str):
            out.append(args[key])
    pattern = args.get("pattern") if call["tool"] == "Glob" else args.get("glob") if call["tool"] == "Grep" else None
    if isinstance(pattern, str):
        out.append(os.path.join(os.path.expanduser(where), os.path.expanduser(fixed_part(pattern))))
    return out


def outside(run, named):
    """True when the path, taken from the run folder as the drafter's tools take it and with links followed, is not in it."""
    run = os.path.realpath(run)
    real = os.path.realpath(os.path.join(run, os.path.expanduser(named)))
    return not (real == run or real.startswith(run + os.sep))


# ---- one call of the drafter ----

def run_folder(checkout, work):
    """A copy of the checkout as project/ in a new temporary folder that holds nothing else, outside the work folder and
    outside every checkout of the kit."""
    top = Path(tempfile.mkdtemp(prefix="e-a-draft-")).resolve()
    try:
        h.outside_the_kit(top, "the temporary folder")
        if top == work or work in top.parents:
            raise h.Refused("the temporary folder %s is inside the work folder: set TMPDIR to a folder outside it" % top)
        run = top / "project"
        shutil.copytree(checkout, run, symlinks=True)
    except BaseException:
        shutil.rmtree(top, ignore_errors=True)
        raise
    return top, run


def call_drafter(command, prompt, checkout, work, out):
    """One call of the drafter in a fresh copy. The paths its tool calls named are judged while the copy is there, so that
    a link in it is followed to where it leads; the copy is removed on every way out."""
    out.mkdir(parents=True)
    (out / "prompt.md").write_text(prompt, encoding="utf-8")
    env = {k: v for k, v in os.environ.items() if not k.upper().startswith("GIT_")}
    top, run = run_folder(checkout, work)
    started = time.monotonic()
    try:
        try:
            r = h.run(command, cwd=run, env=env, data=prompt.encode("utf-8"), timeout=1800)
        except subprocess.TimeoutExpired as e:
            raise DrafterFailed("the drafter did not end within %d seconds" % e.timeout) from e
        wall = round(time.monotonic() - started, 1)
        (out / "stream.jsonl").write_bytes(r.stdout)
        (out / "stderr.txt").write_bytes(r.stderr)
        init, result, calls = read_stream(r.stdout)
        reads = [{"tool": c["tool"], "path": p, "outside": outside(run, p)} for c in calls for p in named_paths(c)]
    finally:
        shutil.rmtree(top, ignore_errors=True)
    if r.returncode != 0 or result is None or result.get("is_error") or not isinstance(result.get("result"), str):
        raise DrafterFailed("the drafter gave no answer: exit code %d, %s" % (
            r.returncode, "no result event" if result is None else "result %s" % (result.get("subtype") or "with an error")))
    answer = result["result"]
    (out / "answer.txt").write_text(answer, encoding="utf-8")
    usage = result.get("modelUsage")
    denials = result.get("permission_denials")
    return answer, {
        "model": (init or {}).get("model"), "models_used": sorted(usage) if isinstance(usage, dict) else [],
        "turns": result.get("num_turns"), "cost_usd": result.get("total_cost_usd"),
        "seconds": result["duration_ms"] / 1000 if isinstance(result.get("duration_ms"), (int, float)) else None, "wall_seconds": wall,
        "tool_calls": [{"tool": c["tool"], "input": c["input"]} for c in calls], "named_paths": reads,
        "permission_denials": denials if isinstance(denials, list) else [], "permission_denials_count": len(denials) if isinstance(denials, list) else None,
        "drafter_had": {k: (init or {}).get(k) for k in ("tools", "mcp_servers", "skills", "slash_commands", "permissionMode")} | {
            "plugins": [p.get("name") for p in (init or {}).get("plugins") or [] if isinstance(p, dict)],
            "cwd_was_the_run_folder": (init or {}).get("cwd") == str(run)}}


def one_object(answer):
    try:
        return isinstance(json.loads(answer), dict)
    except ValueError:
        return False


# ---- the tool's finishing step, at the base ----

def finish(repo, env, command, answer):
    """The answer as docs/mandates/change.json at the base commit, and `sdlc mandate draft change` on it. Returns the
    tool's exit code, its message and the finished file (None when it refused)."""
    h.git(repo, "checkout", "-q", "-f", "main", "--", env=env)
    try:
        h.git(repo, "reset", "-q", "--hard", "main", "--", env=env)
        h.git(repo, "clean", "-q", "-f", "-d", "-x", env=env)
        (repo / h.MANDATES).mkdir(parents=True, exist_ok=True)
        target = repo / h.MANDATES / (MANDATE_ID + ".json")
        target.write_text(answer, encoding="utf-8")
        r = h.run_tool(command, ["mandate", "draft", MANDATE_ID], repo, env)
        finished = target.read_bytes() if r.returncode == 0 else None
    finally:
        h.reset(repo, env)
    said = h.text(r.stdout) + "".join(line + "\n" for line in h.text(r.stderr).split("\n") if line.strip() and not line.startswith("Picked up "))
    if r.returncode not in (0, 1):
        raise RuntimeError("sdlc mandate draft ended with exit code %d: %s" % (r.returncode, said.strip()[-600:]))
    return r.returncode, said.rstrip("\n"), finished


def approval_record(repo, env):
    return (repo / h.git(repo, "rev-parse", "--git-path", "sdlc/mandate-approvals.json", env=env)).exists()


def draft(prepared, classes, command=DRAFTER, replace=False):
    prepared, record, repo, env = h.scratch(prepared)
    tool, _ = h.tool(classes)
    command = [str(c) for c in command]
    out = prepared / "draft"
    if out.exists():
        if not replace:
            raise h.Refused("%s is there already: remove it, or give --replace" % out)
        shutil.rmtree(out)
    first, repair = prompts((prepared / "drafter" / "instruction.md").read_text(encoding="utf-8"))
    checkout = prepared / "drafter" / "checkout"
    out.mkdir()
    result = {"task": record["task"], "outcome": None, "repairs": 0, "command": command, "mandate_id": MANDATE_ID, "base": record["main"], "attempts": []}
    prompt, finished, n = first, None, 0
    try:
        for n in range(1, REPAIRS + 2):
            folder = out / ("attempt-%d" % n)
            answer, seen = call_drafter(command, prompt, checkout, prepared.parent, folder)
            if one_object(answer):
                code, said, finished = finish(repo, env, tool, answer)
            else:
                code, said = None, NOT_ONE_OBJECT
            (folder / "tool.txt").write_text(said + "\n", encoding="utf-8")
            seen = {"attempt": n, "one_object": code is not None, "tool_exit_code": code, "accepted": finished is not None} | seen
            h.write_json(folder / "attempt.json", seen)
            result["attempts"].append(seen)
            if finished is not None:
                break
            if n <= REPAIRS:
                prompt = first + fill(repair, {"answer": answer, "message": said})
        result["repairs"] = len(result["attempts"]) - 1
        result["outcome"] = "mandate" if finished is not None else "no mandate"
    except DrafterFailed as e:
        result.update(outcome="not drafted", reason="attempt %d: %s" % (n, e), repairs=n - 1)
    tally(result)
    result["approval_record_present"] = approval_record(repo, env)
    if finished is not None:
        (out / "mandate.json").write_bytes(finished)
        result["mandate_blob"] = h.blob_id(finished)
    h.write_json(out / "draft.json", result)
    return result, out


def tally(result):
    attempts = result["attempts"]

    def total(key):
        values = [a[key] for a in attempts if isinstance(a.get(key), (int, float))]
        return round(sum(values), 6) if values else None

    result.update(model=sorted({a["model"] for a in attempts if a.get("model")}), models_used=sorted({m for a in attempts for m in a["models_used"]}),
                  turns=total("turns"), cost_usd=total("cost_usd"), seconds=total("seconds"), wall_seconds=total("wall_seconds"),
                  permission_denials=total("permission_denials_count"),
                  outside_reads=[{"attempt": a["attempt"], "tool": r["tool"], "path": r["path"]} for a in attempts for r in a["named_paths"] if r["outside"]],
                  tools_called=sorted({c["tool"] for a in attempts for c in a["tool_calls"] if isinstance(c["tool"], str)}))
    result["flagged"] = bool(result["outside_reads"]) or any(t not in READ_TOOLS for t in result["tools_called"])


# ---- self-check ----

STUB = r'''
import json, os, sys
mode, notes = sys.argv[1], sys.argv[2]
prompt = sys.stdin.read()
repairing = "<<<ANSWER" in prompt
here = os.getcwd()
with open(notes, "a") as f:
    f.write(json.dumps({"cwd": here, "beside": sorted(os.listdir(os.path.dirname(here))), "prompt": prompt, "repairing": repairing,
                        "links": sorted(n for n in os.listdir(here) if os.path.islink(n)),
                        "files": sorted(os.path.relpath(os.path.join(d, n), here) for d, _, ns in os.walk(here) if ".git" not in os.path.relpath(d, here).split(os.sep) for n in ns)}) + "\n")
if mode == "fail":
    print(json.dumps({"type": "system", "subtype": "init", "model": "stub"}))
    sys.exit(1)
good = json.dumps({"intent": "A tally reports the mean of its numbers, and the report line shows it",
                   "scope": {"paths": ["src/main/java/com/example/tally/**", "src/test/java/com/example/tally/**"]},
                   "oracle": {"scenarios": ["src/test/java/com/example/tally/TallyTest.java#meanOfThreeNumbers"]},
                   "mustStayTrue": [{"is": "The sum of a tally is what it was", "test": "src/test/java/com/example/tally/TallyTest.java"}]}, indent=1)
holds_fails_if = json.dumps({"intent": "A tally reports its mean", "failsIf": "the mean is wrong",
                             "scope": {"paths": ["src/**"]}, "oracle": {"scenarios": ["src/test/java/com/example/tally/TallyTest.java"]}})
linked = json.dumps({"intent": "A holds a number", "scope": {"paths": ["main/**"]}, "oracle": {"scenarios": ["main/ATest.java"]}})
answer = {"accept": good, "outside": good, "links": linked, "refuse-once": good if repairing else holds_fails_if, "refuse-always": holds_fails_if,
          "fence": good if repairing else "```json\n" + good + "\n```", "prose": "Here is the mandate:\n" + good}[mode]
calls = [{"name": "Read", "input": {"file_path": "pom.xml"}}, {"name": "Read", "input": {"file_path": os.path.join(here, "README.md")}},
         {"name": "Glob", "input": {"pattern": "src/**/*.java"}}, {"name": "Grep", "input": {"pattern": "mean", "path": "src", "glob": "**/*.java"}}]
if mode == "outside":
    calls += [{"name": "Read", "input": {"file_path": "../../x/task.toml"}}, {"name": "Glob", "input": {"pattern": "/etc/*"}},
              {"name": "Grep", "input": {"pattern": "x", "path": "~"}}, {"name": "Grep", "input": {"pattern": "x", "glob": "../*"}}]
if mode == "links":
    calls = [{"name": "Read", "input": {"file_path": "abs/hostname"}}, {"name": "Read", "input": {"file_path": os.path.join(here, "up", "x")}},
             {"name": "Read", "input": {"file_path": "here/A.java"}}, {"name": "Glob", "input": {"pattern": "**/*.java", "path": "abs"}}]
print(json.dumps({"type": "system", "subtype": "init", "cwd": here, "model": "stub-model", "tools": ["Glob", "Grep", "Read"], "mcp_servers": []}))
print("a line that is not JSON")
print(json.dumps({"type": "assistant", "message": {"content": [dict(c, type="tool_use") for c in calls]}}))
print(json.dumps({"type": "assistant", "message": {"content": [{"type": "text", "text": answer}]}}))
print(json.dumps({"type": "result", "subtype": "success", "is_error": False, "result": answer, "num_turns": 3, "total_cost_usd": 0.25,
                  "duration_ms": 1500, "modelUsage": {"stub-model": {}}, "permission_denials": [{"tool_name": "Read"}] if mode == "links" else []}))
'''


def self_check(classes=None, keep=False):
    work = h.outside_the_kit(tempfile.mkdtemp(prefix="e-a-draft-self-check-"), "the temporary folder")
    results = []

    def expect(what, got, want=True):
        results.append(got == want)
        print("%s %s%s" % ("PASS" if got == want else "FAIL", what, "" if got == want else "\n     got  %r\n     want %r" % (got, want)), flush=True)

    try:
        classes = Path(classes).resolve() if classes else h.build_tool(work / "classes")
        base, full, _ = h.sample_clone(work / "clones")
        code, _ = h.cli(["prepare", "--task", str(h.SAMPLE / "task" / h.SAMPLE_ID), "--clone", str(full), "--work", str(work / "w")])
        p = work / "w" / h.SAMPLE_ID
        repo, own = p / "repo", h.own_env(work)
        record = h.read_json(p / "prepare.json")
        stub = work / "stub" / "drafter.py"
        stub.parent.mkdir()
        stub.write_text(STUB, encoding="utf-8")
        request = (p / "drafter" / "instruction.md").read_text(encoding="utf-8")
        first = fill(PROMPT.read_text(encoding="utf-8"), {"request": request.rstrip("\n")})
        base_blob = h.git(repo, "rev-parse", "--verify", "main:" + h.TEST, env=own)

        ran = []

        def run(mode, *more, p=p):
            """draft with a stub drafter; ran is then the tool's calls of this run"""
            before = len(h.TOOL_CALLS)
            notes = work / "stub" / (mode + ".jsonl")
            command = shlex.join([sys.executable, str(stub), mode, str(notes)])
            code, said = cli(["draft", "--prepared", str(p), "--classes", str(classes), "--drafter-cmd", command, "--replace", *more])
            seen = [json.loads(line) for line in notes.read_text().split("\n") if line] if notes.is_file() else []
            got = h.read_json(p / "draft" / "draft.json") if (p / "draft" / "draft.json").is_file() else None
            ran[:] = h.TOOL_CALLS[before:]
            return code, said, got, seen

        expect("the sample is prepared", (code, base), (0, h.SAMPLE_BASE))

        # accepted at once
        code, said, d, seen = run("accept")
        mandate = p / "draft" / "mandate.json"
        finished = h.read_json(mandate) if mandate.is_file() else {}
        expect("accepted at once: exit code 0, a mandate, no repair, one attempt, not flagged",
               (code, d["outcome"], d["repairs"], len(d["attempts"]), d["flagged"], d["outside_reads"], said.startswith(h.SAMPLE_ID + ": a mandate")), (0, "mandate", 0, 1, False, [], True))
        expect("draft.json: the model, turns, cost and seconds as the drafter reported them, and the exact command",
               (d["model"], d["models_used"], d["turns"], d["cost_usd"], d["seconds"], d["command"][1:3], d["tools_called"]), (["stub-model"], ["stub-model"], 3, 0.25, 1.5, [str(stub), "accept"], list(READ_TOOLS)))
        expect("the drafter ran in a copy of the checkout: the files of the base, and nothing beside its folder",
               (seen[0]["files"], seen[0]["beside"], Path(seen[0]["cwd"]).name), (h.SAMPLE_FILES, ["project"], "project"))
        cwd = Path(seen[0]["cwd"])
        expect("that copy is outside the work folder and the kit, and it is gone after the run",
               (work in cwd.parents, h.ROOT in cwd.parents, cwd.exists(), cwd.parent.exists()), (False, False, False, False))
        expect("the drafter got the prompt with the request in it, and that prompt is saved",
               (seen[0]["prompt"], (p / "draft" / "attempt-1" / "prompt.md").read_text(encoding="utf-8")), (first, first))
        expect("the prompt holds the title and the description, and nothing of the task's id, the diff or task.toml",
               ("Report the mean of a tally" in first, "- One new test.\nREQUEST" in first,
                [m for m in (h.SAMPLE_ID, "fix4", "induce", "SAMPLE-GROUND-TRUTH", "SAMPLE-LINES", "@@ -", "tally.mean()") if m in first]), (True, True, []))
        expect("the finished mandate: the version and the id added, and the test that must stay true locked at its blob of the base, not of the change",
               (finished.get("mandate"), finished.get("id"), finished.get("oracle", {}).get("locked"), base_blob != h.git(repo, "rev-parse", "--verify", "change:" + h.TEST, env=own)),
               ("v0", MANDATE_ID, {h.TEST: base_blob}, True))
        expect("draft.json names the finished mandate by its blob, and draft/ holds what the brief asks",
               (d["mandate_blob"], sorted(x.name for x in (p / "draft").iterdir()), sorted(x.name for x in (p / "draft" / "attempt-1").iterdir())),
               (h.blob_id(mandate.read_bytes()), ["attempt-1", "draft.json", "mandate.json"], ["answer.txt", "attempt.json", "prompt.md", "stderr.txt", "stream.jsonl", "tool.txt"]))
        expect("the tool's message of an accepted draft is saved: the card, and that it is not approved",
               ((p / "draft" / "attempt-1" / "tool.txt").read_text().startswith("Mandate change\n"), "This is a draft. It is not approved." in (p / "draft" / "attempt-1" / "tool.txt").read_text()),
               (True, True))
        expect("the repository is the change again after the draft, with no mandate left in it",
               (h.git(repo, "rev-parse", "--abbrev-ref", "HEAD", env=own), h.git(repo, "status", "--porcelain", "--ignored", env=own), h.git(repo, "rev-parse", "HEAD", env=own)),
               ("change", "", record["change"]))
        code, said = h.cli(["check", "--prepared", str(p), "--mandate", str(mandate), "--classes", str(classes)])
        v = h.read_json(h.result_dir(p, mandate.read_bytes()) / "verdict.json")
        expect("the finished mandate is ready for harness.py check: a verdict, and the locked test the change edits is violated",
               (code, v["judged"], v["mandate_id"], v["scope"], [(o["number"], o["state"]) for o in v["obligations"]][:2]), (0, True, MANDATE_ID, "AMENDED", [(1, "violated"), (2, "satisfied")]))

        # refused once, then accepted
        code, said, d, seen = run("refuse-once")
        told = (p / "draft" / "attempt-1" / "tool.txt").read_text(encoding="utf-8").rstrip("\n")
        answer = (p / "draft" / "attempt-1" / "answer.txt").read_text(encoding="utf-8")
        expect("refused once then accepted: a mandate after 1 repair, two calls of the tool",
               (code, d["outcome"], d["repairs"], [a["tool_exit_code"] for a in d["attempts"]], len(ran), len(seen)), (0, "mandate", 1, [1, 0], 2, 2))
        expect("the tool's refusal is its own message: the file, the failsIf it holds, nothing written",
               (told.startswith("docs/mandates/change.json holds \"failsIf\"."), told.endswith("Nothing was written."), "fix" in told), (True, True, False))
        expect("the repair is the same prompt, then the last answer and the tool's message word for word, as prompts/drafter-repair.md has it",
               (seen[1]["prompt"], (p / "draft" / "attempt-2" / "prompt.md").read_text(encoding="utf-8")),
               (first + fill(REPAIR.read_text(encoding="utf-8"), {"answer": answer, "message": told}),) * 2)
        expect("the drafter got the repair in a fresh copy", (seen[0]["cwd"] != seen[1]["cwd"], seen[1]["files"]), (True, h.SAMPLE_FILES))

        # refused three times
        code, said, d, seen = run("refuse-always")
        expect("refused three times: no mandate, 2 repairs, 3 calls of the drafter and of the tool, exit code 2, no mandate.json",
               (code, d["outcome"], d["repairs"], len(seen), len(ran), (p / "draft" / "mandate.json").exists(), "mandate_blob" in d), (2, "no mandate", 2, 3, 3, False, False))
        expect("the third prompt holds the second answer and the second message",
               seen[2]["prompt"], first + fill(REPAIR.read_text(encoding="utf-8"), {"answer": (p / "draft" / "attempt-2" / "answer.txt").read_text(encoding="utf-8"),
                                                                                     "message": (p / "draft" / "attempt-2" / "tool.txt").read_text(encoding="utf-8").rstrip("\n")}))

        # answers that are not one JSON object
        code, said, d, seen = run("fence")
        expect("an answer in a code fence: refused with the fixed message and never given to the tool, then a repair",
               (code, d["outcome"], d["repairs"], [a["one_object"] for a in d["attempts"]], (p / "draft" / "attempt-1" / "tool.txt").read_text(), len(ran),
                NOT_ONE_OBJECT in seen[1]["prompt"]), (0, "mandate", 1, [False, True], NOT_ONE_OBJECT + "\n", 1, True))
        code, said, d, seen = run("prose")
        expect("an answer with text before the object, three times: no mandate after 2 repairs, and the tool never called",
               (code, d["outcome"], d["repairs"], len(seen), ran), (2, "no mandate", 2, 3, []))

        # tool calls that name paths outside the run folder
        code, said, d, seen = run("outside")
        expect("reads outside the run folder: the draft is kept, and flagged with each path",
               (code, d["outcome"], d["flagged"], [(r["tool"], r["path"]) for r in d["outside_reads"]], "flagged" in said),
               (0, "mandate", True, [("Read", "../../x/task.toml"), ("Glob", "/etc"), ("Grep", "~"), ("Grep", "..")], True))
        linked = work / "linked"
        linked.mkdir()
        (linked / "away").symlink_to(work / "stub", target_is_directory=True)
        (linked / "here").symlink_to(linked, target_is_directory=True)
        expect("a path through a link is judged by where the link leads", (outside(linked, "away/drafter.py"), outside(linked, "here/x"), outside(linked, "a/../b")),
               (True, False, False))
        task_l, clone_l, _ = h.made_up_task(work, "linked", {"main/A.java": b"class A {}\n", "change/B.java": b"class B {}\n"}, {"main/A.java": b"class A { int x; }\n"},
                                            links=[("abs", "/etc"), ("up", "../.."), ("here", "main")])
        code, _ = h.cli(["prepare", "--task", str(task_l), "--clone", str(clone_l), "--work", str(work / "w")])
        q = work / "w" / "linked"
        code, said, d, seen = run("links", p=q)
        d, up = d or {}, os.path.join(seen[0]["cwd"], "up", "x") if seen else None
        expect("a base commit with links, and folders named main and change: the drafter's copy keeps the links, and each path through one that leads out is flagged",
               (code, d.get("outcome"), seen[0]["links"] if seen else None, [(r["tool"], r["path"]) for r in d.get("outside_reads", [])], d.get("flagged")),
               (0, "mandate", ["abs", "here", "up"], [("Read", "abs/hostname"), ("Read", up), ("Glob", "abs"), ("Glob", "abs/.")], True))
        expect("the drafter's permission denials are counted, per attempt and in all",
               ([a["permission_denials_count"] for a in d.get("attempts", [])], d.get("permission_denials")), ([1], 1))
        expect("its repository is the change again after the draft",
               (h.git(q / "repo", "rev-parse", "--abbrev-ref", "HEAD", env=own), h.git(q / "repo", "status", "--porcelain", "--ignored", env=own)), ("change", ""))

        # a drafter that fails
        code, said, d, seen = run("fail")
        expect("a drafter that gives no answer: not drafted, exit code 3, the reason recorded, no mandate.json",
               (code, d["outcome"], "exit code 1" in d["reason"], (p / "draft" / "mandate.json").exists()), (3, "not drafted", True, False))

        # inputs that are refused
        code, said = cli(["draft", "--prepared", str(p), "--classes", str(classes), "--drafter-cmd", shlex.join([sys.executable, str(stub), "accept", str(work / "n")])])
        expect("a draft/ that is there already is kept without --replace", (code, "--replace" in said, (work / "n").exists()), (3, True, False))
        inside = HERE / "work-of-a-test"
        code, said = cli(["draft", "--prepared", str(inside), "--classes", str(classes)])
        expect("a prepared task inside the kit's repository is refused", (code, "inside the kit" in said, inside.exists()), (3, True, False))

        expect("no approval: no record in the repository, and the tool was asked for mandate draft, and by harness.py check for check and show, never approve",
               (approval_record(repo, own), list(p.rglob("mandate-approvals.json")), d["approval_record_present"], sorted({" ".join(c[:2]) for c in h.TOOL_CALLS})),
               (False, [], False, ["check --mandate", "mandate draft", "mandate show"]))
        expect("the real drafter: Opus at effort high, read-only tools, no settings, no MCP, stream-json",
               [f for f in ("--model opus", "--effort high", "--tools Read,Grep,Glob", "--strict-mcp-config", "--restricted", "--safe-mode", "--output-format stream-json --verbose")
                if f not in " ".join(DRAFTER)], [])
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
    ap = argparse.ArgumentParser(description="The drafting step of experiment E-A: a model writes the mandate, the tool finishes it. Never approves.")
    sub = ap.add_subparsers(dest="command", required=True)
    c = sub.add_parser("draft", help="have the drafter write the mandate of a prepared task, and finish it with the tool at the base")
    c.add_argument("--prepared", required=True, help="the task's folder that harness.py prepare made")
    c.add_argument("--classes", required=True, help="the compiled tool, from harness.py tool")
    c.add_argument("--drafter-cmd", help="a command in place of the model, as one string; it must print stream-json as claude -p does")
    c.add_argument("--replace", action="store_true", help="remove the draft/ of an earlier run")
    c = sub.add_parser("self-check", help="run draft on the made-up sample with stub drafters and compare")
    c.add_argument("--classes", help="the compiled tool; compiled afresh from this checkout by default")
    c.add_argument("--keep", action="store_true", help="keep the work folder")
    args = ap.parse_args(argv)
    try:
        if args.command == "self-check":
            return self_check(args.classes, args.keep)
        command = shlex.split(args.drafter_cmd) if args.drafter_cmd else DRAFTER
        if not command:
            raise h.Refused("--drafter-cmd is empty")
        d, out = draft(args.prepared, args.classes, command, args.replace)
        if d["outcome"] == "not drafted":
            print("%s: not drafted: %s" % (d["task"], d["reason"]), file=sys.stderr)
            print("saved in %s" % out)
            return 3
        print("%s: %s after %d repairs%s; %s turns, %s USD, %s s as the drafter reported" % (
            d["task"], "a mandate" if d["outcome"] == "mandate" else "no mandate", d["repairs"], "; flagged: %d paths outside the run folder" % len(d["outside_reads"]) if d["flagged"] else "",
            d["turns"], d["cost_usd"], d["seconds"]))
        print("saved in %s" % out)
        return 0 if d["outcome"] == "mandate" else 2
    except (h.Refused, RuntimeError, subprocess.TimeoutExpired, OSError) as e:
        print("draft: %s" % e, file=sys.stderr)
        return 3


if __name__ == "__main__":
    sys.exit(main())
