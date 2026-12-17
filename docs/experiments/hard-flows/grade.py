"""Offline, isolated grading of trusted solutions and assertion sensitivity. No installs.

Example: python3 grade.py PATH_WITH_SOURCE_AND_DRIVER leases java result.json
Do not use on untrusted code. A separate process and temporary directory are not a sandbox.
"""
import argparse
import base64
import hashlib
import json
import os
import re
import shutil
import signal
import subprocess
import tempfile
from collections import Counter
from functools import lru_cache
from pathlib import Path

from assignment import HERE, JAVA, METHOD, inputs, names
from corpus import cases
from reference import FAULTS, answer

SAMPLES = HERE / "probes"
CALL = {"leases": "Leases.replay((int[])a[0], (String[])a[1])", "frames": "Frames.decode((byte[][])a[0])",
        "dispatch": "Dispatch.assign((long[][])a[0])"}
EVALUATE = {
    "leases": r'''String reply = ask("[" + Arrays.toString(stock) + ",[" +
            String.join(",", Arrays.stream(events).map(e -> "\"" + e + "\"").toList()) + "]]");
        if (write) stock[0] ^= 1;
        return strings(reply);''',
    "dispatch": r'''String reply = ask("[" + Arrays.deepToString(costs) + "]");
        if (write) for (long[] row : costs) if (row.length > 0) { row[0] ^= 1; break; }
        if (reply.equals("[]")) return new int[0];
        return Arrays.stream(reply.substring(1, reply.length() - 1).split(",")).mapToInt(Integer::parseInt).toArray();''',
    "frames": r'''StringJoiner parts = new StringJoiner(",", "[[", "]]");
        for (byte[] b : chunks) parts.add("\"" + Base64.getEncoder().encodeToString(b) + "\"");
        String reply = ask(parts.toString());
        if (write) for (byte[] b : chunks) if (b.length > 0) { b[0] ^= 1; break; }
        return strings(reply);''',
}


def b64(raw):
    return base64.b64encode(raw).decode("ascii")


def compact(obj):
    return json.dumps(obj, separators=(",", ":"))


def wire(task, lang, args):
    if lang == "js":
        return compact(args)
    a = args[0]
    if task == "leases":
        return "|".join([",".join(map(str, a)), *args[1]])
    if task == "frames":
        return "|".join("B" + b64(bytes(d)) for d in a)
    if a is None:
        return "N"
    return "|".join("N" if row is None else "R" + ",".join(map(str, row)) for row in a)


def encode(task, lang, expected):
    if expected is None:
        return "!reject"
    if lang == "js" or task == "dispatch":
        return compact(expected)
    return "|".join("S" + b64(s.encode("utf-8")) for s in expected)


def expand(name, task):
    content = (SAMPLES / (name + ".in")).read_text()
    return (content.replace("@TASK@", task).replace("@CALL@", CALL[task]).replace("@METHOD@", METHOD[task])
            .replace("@CLASS@", task.title()).replace("@SIGNATURE@", JAVA[task]).replace("@EVALUATE@", EVALUATE[task]))


def build(folder, lang):
    if lang == "java":
        result = subprocess.run(["javac", "-proc:none", "-encoding", "UTF-8", *sorted(p.name for p in folder.glob("*.java"))],
                                cwd=folder, capture_output=True, timeout=45, text=True)
        if result.returncode:
            return result.stderr[:500]
    return ""


def command(name, lang):
    return ["java", "-ea", "-cp", ".", name.removesuffix(".java")] if lang == "java" else ["node", name]


@lru_cache(maxsize=6)
def panel(task, lang):
    return tuple(cases(task, lang))


def compare(task, lang, actual, expected):
    if actual.startswith("!"):
        return actual == "!reject" and expected is None
    if expected is None:
        return False
    if lang == "java" and task != "dispatch":
        return actual == encode(task, lang, expected)
    try:
        return compact(json.loads(actual)) == compact(expected)
    except ValueError:
        return False


def behavior(src, task, lang):
    impl = names(task, lang)[0]
    examples = panel(task, lang)
    errors = {}
    passes, total = Counter(), Counter(x[0] for x in examples)
    fatal = None
    with tempfile.TemporaryDirectory() as work:
        base = Path(work)
        shutil.copyfile(src / impl, base / impl)
        name = "Behavior.java" if lang == "java" else "behavior.cjs"
        (base / name).write_text(expand(name, task))
        fatal = build(base, lang)
        if not fatal:
            data = "".join(wire(task, lang, args) + "\n" for _, args, _ in examples)
            try:
                r = subprocess.run(command(name, lang), cwd=base, input=data.encode(), capture_output=True, timeout=60)
                lines = [s[2:] for s in r.stdout.decode("utf-8", "replace").split("\n") if s.startswith("::")]
                if r.returncode or len(lines) != len(examples):
                    fatal = f"exit {r.returncode}, {len(lines)}/{len(examples)} outputs: " + r.stderr[:240].decode(errors="replace")
                else:
                    for i, ((kind, args, want), line) in enumerate(zip(examples, lines, strict=True)):
                        if compare(task, lang, line, want):
                            passes[kind] += 1
                        elif kind not in errors:
                            errors[kind] = dict(index=i, args=args, want=want, observed=line[:512])
            except subprocess.TimeoutExpired:
                fatal = "timeout"
    return dict(passed=sum(passes.values()), total=sum(total.values()), groups={k: [passes[k], n] for k, n in total.items()},
                errors=errors, fatal=fatal or "")


def submitted(src, task, lang):
    impl, tests, smoke = names(task, lang)
    with tempfile.TemporaryDirectory() as work:
        base = Path(work)
        for f in [impl, tests]:
            shutil.copyfile(src / f, base / f)
        (base / smoke).write_text(inputs(task, lang)[smoke])
        problem = build(base, lang)
        if problem:
            return "compile " + problem
        for file in [smoke, tests]:
            try:
                r = subprocess.run(command(file, lang), cwd=base, capture_output=True, timeout=30)
                if r.returncode:
                    return f"{file} exit {r.returncode} " + r.stderr[:450].decode(errors="replace")
            except subprocess.TimeoutExpired:
                return "timeout " + file
    return "pass"


def timeout(signum, frame):
    raise TimeoutError()


def evaluate_driver(base, lang, task, tests, fault):
    # Standard input is the reply channel. A single reference process handles arbitrary
    # synchronous API calls, including calls generated by a test loop. No stored sample table.
    calls = 0
    with tempfile.TemporaryFile() as err, subprocess.Popen(
            command(tests, lang), cwd=base, stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=err,
            env=dict(os.environ, REFERENCE_VARIANT=fault)) as proc:
        old = signal.signal(signal.SIGALRM, timeout)
        signal.alarm(45)
        try:
            for raw in proc.stdout:
                if b"::CALL::" not in raw:
                    continue
                args = json.loads(raw.split(b"::CALL::", 1)[1])
                if lang == "java" and task == "frames":
                    args = [[base64.b64decode(x) for x in args[0]]]
                reply = answer(task, args, fault)
                proc.stdin.write((encode(task, lang, reply) + "\n").encode("ascii"))
                proc.stdin.flush()
                calls += 1
            code = proc.wait()
        except TimeoutError:
            proc.kill()
            return "timeout", calls, ""
        except Exception as exc:
            proc.kill()
            return "reference-error", calls, repr(exc)
        finally:
            signal.alarm(0)
            signal.signal(signal.SIGALRM, old)
        err.seek(0)
        if code == 0:
            return "pass", calls, ""
        trace = err.read().decode("utf-8", "replace")
        frame = re.search(re.escape(tests) + r":\d+", trace)
        marker = ('Exception in thread "main" java.lang.AssertionError' if lang == "java" else "AssertionError [ERR_ASSERTION]")
        status = "assertion" if calls and marker in trace and frame else "error"
        return status, calls, trace[:800] + (trace[-340:] if len(trace) > 800 else "")


def tests_on_variants(src, task, lang, good):
    impl, tests, _ = names(task, lang)
    with tempfile.TemporaryDirectory() as work:
        base = Path(work)
        shutil.copyfile(src / tests, base / tests)
        (base / impl).write_text(expand("Reference.java" if lang == "java" else "reference.cjs", task))
        problem = build(base, lang)
        if problem:
            return {"control": ["compile", 0, problem], "score": 0, "eligible": False, "faults": {}}
        control = evaluate_driver(base, lang, task, tests, "")
        eligible = good and control[0] == "pass" and control[1] > 0
        outcomes = {f: evaluate_driver(base, lang, task, tests, f) for f in FAULTS[task]}
        score = sum(v[0] == "assertion" for v in outcomes.values()) if eligible else 0
        return dict(control=control, score=score, eligible=eligible, faults=outcomes)


def grade(src, task, lang):
    impl, tests, _ = names(task, lang)
    files = {name: hashlib.sha256((src / name).read_bytes()).hexdigest() for name in [impl, tests]}
    own = submitted(src, task, lang)
    results = behavior(src, task, lang)
    mutations = tests_on_variants(src, task, lang, own == "pass")
    return dict(task=task, language=lang, files=files, suite=own, behavior=results, testing=mutations)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("project", type=Path)
    parser.add_argument("task", choices=FAULTS)
    parser.add_argument("language", choices=["java", "js"])
    parser.add_argument("result", type=Path)
    a = parser.parse_args()
    result = grade(a.project, a.task, a.language)
    a.result.write_text(json.dumps(result, indent=2) + "\n")
    print(result["suite"], result["behavior"]["passed"], result["testing"]["score"])
