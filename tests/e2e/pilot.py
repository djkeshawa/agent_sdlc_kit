"""Build and test the actual handoff ZIP against the same checkout as the full CLI."""
import hashlib
import json
import os
import re
import subprocess
import sys
import tempfile
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]


def rank_examples(command, work):
    """Exercise the generated pairs, including reversals, as executable Node assertions."""
    node = r"""
const assert = require('node:assert/strict');
const fs = require('node:fs');
const { ascending, examples } = JSON.parse(fs.readFileSync(0, 'utf8'));

function preferred(a, b, fold) {
    for (let i = 0; i < a.length; i++) {
        const x = fold && typeof a[i] === 'string' ? a[i].toLowerCase() : a[i];
        const y = fold && typeof b[i] === 'string' ? b[i].toLowerCase() : b[i];
        if (x !== y) return (x < y) === ascending[i] ? a : b;
    }
    return a;
}

let ordinaryMisses = 0;
let caseMisses = 0;
for (const {a, b, reversedWinner, forwardWinner, boundary} of examples) {
    for (const [left, right, winner] of [[b, a, reversedWinner], [a, b, forwardWinner]]) {
        const expected = winner === 'A' ? a : b;
        assert.strictEqual(preferred(left, right, false), expected);
        if (preferred(left, right, true) !== expected) {
            if (boundary) caseMisses++;
            else ordinaryMisses++;
        }
    }
}
console.log(JSON.stringify({ordinaryMisses, caseMisses}));
"""
    for route_order, id_order in [('lex-asc', 'lex-desc'), ('lex-desc', 'lex-asc')]:
        run = subprocess.run([*command, 'cases', 'rank', 'time:min', f'route:{route_order}', f'id:{id_order}'],
                             cwd=work, text=True, capture_output=True, check=True, timeout=20)
        assert 'exact adjacent integers' in run.stdout and 'shorter prefix' in run.stdout and 'Exact tie |' in run.stdout
        examples = []
        boundaries = {}
        for line in run.stdout.splitlines():
            row = re.fullmatch(r'(Case boundary for )?(time|route|id) \| A=\[([^]]+)\] B=\[([^]]+)\] \| B,A -> ([AB]) \| A,B -> ([AB])', line)
            if not row:
                continue
            boundary, field, left, right, reverse, forward = row.groups()
            a, b = [[int(values[0]), *values[1:]] for values in (left.split(', '), right.split(', '))]
            examples.append(dict(a=a, b=b, reversedWinner=reverse, forwardWinner=forward, boundary=bool(boundary)))
            if boundary:
                i = ['time', 'route', 'id'].index(field)
                assert a[:i] == b[:i] and a[i+1:] == b[i+1:]
                boundaries.setdefault(field, []).append((a[i], b[i], reverse, forward))
        result = subprocess.run(['node', '-e', node], cwd=work, input=json.dumps({
            'ascending': [True, route_order == 'lex-asc', id_order == 'lex-asc'], 'examples': examples,
        }), text=True, capture_output=True, check=True, timeout=20)
        misses = json.loads(result.stdout)
        assert misses == {'ordinaryMisses': 0, 'caseMisses': 6}, f'Node case-folding results: {misses}'
        for field, order in [('route', route_order), ('id', id_order)]:
            winner = 'A' if order == 'lex-asc' else 'B'
            assert boundaries[field] == [('Z', 'a', winner, winner), ('A', 'a', winner, winner)]
        print(f'PASS rank: route {route_order}, id {id_order}: Node assertions detect six case-folding misses')



def test(build, modules, work):
    env = {k: v for k, v in os.environ.items() if not k.upper().startswith("GIT_") and k not in ("SDLC_BASE_BRANCH", "GITHUB_BASE_REF", "CHANGE_TARGET")}
    env.update(GIT_CONFIG_GLOBAL=os.devnull, GIT_CONFIG_NOSYSTEM="1")
    repo = work / "my checkout"
    repo.mkdir()
    jar = work / "sdlc-pilot.jar"
    pilot = ["java", "-jar", jar]
    full = ["java", "-cp", build, "sdlc.Main", "check", "--base", "HEAD"]
    count = 0

    def run(command, code=0, *lines, **extra):
        p = subprocess.run(command, cwd=repo, env={**env, **extra}, text=True, capture_output=True, timeout=180)
        out = p.stdout + p.stderr
        if p.returncode != code or any(line not in out for line in lines):
            raise RuntimeError(f"expected exit {code} and {lines} from {command}, got {p.returncode}\n{out}")
        return out

    def check(condition, label):
        nonlocal count
        if not condition:
            raise RuntimeError(label)
        count += 1
        print("PASS pilot:", label)

    run([sys.executable, "-I", ROOT / "packaging/pilot.py", "--out", work])
    digest = hashlib.sha256((work / "sdlc-pilot.zip").read_bytes()).hexdigest()
    check((work / "sdlc-pilot.zip.sha256").read_bytes() == f"{digest}  sdlc-pilot.zip\n".encode(), "checksum identifies the distributed ZIP")
    with zipfile.ZipFile(work / "sdlc-pilot.zip") as archive:
        check(sorted(archive.namelist()) == ["LICENSE", "START.md", "feedback.csv", jar.name], "only handoff files distributed")
        archive.extractall(work)
    review_classes = Path(tempfile.mkdtemp(prefix="review-classes-", dir=work))
    run(["javac", "-Xlint:all", "-Werror", "-cp", build, "-d", review_classes, ROOT / "tests/e2e/ReviewPlanTest.java"])
    review_classpath = os.pathsep.join((str(review_classes), str(build)))
    print(run(["java", "-cp", review_classpath, "sdlc.check.ReviewPlanTest"]), end="", flush=True)

    run(pilot + ["help"], 0, "doctor [base]", "check <base>", "--isolate", "--linked", "--strict-review", "review help")
    subprocess.run([sys.executable, "-I", ROOT / "tests/e2e/pilot_doctor.py", jar], check=True, timeout=180)
    # Generate edge cases offline, before a repository exists.
    rank_examples(pilot, repo)
    rank_examples(["java", "-cp", build, "sdlc.Main"], repo)
    run(pilot + ["cases", "minimum", "50"], 0, "49 | reject", "50 | accept", "51 | accept")
    run(pilot + ["cases", "maximum", "-2"], 0, "-3 | accept", "-2 | accept", "-1 | reject")
    run(pilot + ["cases", "minimum", "-9223372036854775808"], 0, "-9223372036854775809 | outside signed 64-bit range")
    for args in [["minimum"], ["split", "10"], ["quota", "7"], ["maximum", "9223372036854775808"],
                 ["unknown", "5"], ["minimum", "1.2"], ["maximum", "3", "--parallel"]]:
        run(pilot + ["cases", *args], 3)
    run(pilot + ["cases", "split", "9223372036854775808"], 3, "Use cases minimum|maximum N")
    check(not list(repo.iterdir()), "case suggestions cover limits and refuse unknown cases without project files")
    subprocess.run([sys.executable, "-I", ROOT / "tests/e2e/isolate.py", build, jar], check=True, timeout=240)
    subprocess.run([sys.executable, "-I", ROOT / "tests/e2e/linked.py", build, jar], check=True, timeout=240)
    subprocess.run([sys.executable, "-I", ROOT / "tests/e2e/standalone.py", jar, build], check=True, timeout=240)
    if os.name == "posix":
        subprocess.run([sys.executable, "-I", ROOT / "tests/e2e/maven_probe.py", jar], check=True, timeout=120)
    run(pilot + ["setup"], 3, "scan  <base>")
    run(pilot + ["scan", "HEAD"], 3, "Check that Git")
    check(list(repo.iterdir()) == [], "help, invalid command and missing repository leave the folder alone")

    def git(*args):
        return run(["git", *args])

    git("init", "-q", "-b", "main", "--template=")
    (repo / ".gitignore").write_text("node_modules\n")
    (repo / "node_modules").symlink_to(modules, target_is_directory=True)
    (repo / "package.json").write_text('{"type":"module","devDependencies":{"vitest":"3.2.4"}}\n')
    source = repo / "shipping.js"
    source.write_text("export const free = n => n > 50;\n")
    git("add", ".")
    git("-c", "user.name=trial", "-c", "user.email=trial@example.invalid", "commit", "-qm", "base")
    run(pilot + ["scan", "HEAD"], 2, "NO CHANGE")
    run(pilot + ["check", "missing"], 3, "share history")
    run(pilot + ["check", "HEAD"], 3, "outside a pull request job", GITHUB_BASE_REF="main")
    check(not git("status", "--porcelain"), "empty diff, missing base and CI context are explicit")

    def snapshot():
        return git("rev-parse", "HEAD"), (repo / ".git/index").read_bytes(), git("config", "--local", "--list"), {
            p.name: p.read_bytes() for p in repo.iterdir() if p.is_file()}

    source.write_text("export const free = n => n >= 50;\n")
    git("add", source.name)
    source.write_text(source.read_text() + "// unstaged\n")
    before = snapshot()
    run(pilot + ["demo"], 0, "REVIEW | ShippingTest.java | test switched off", "No blocking integrity findings", "Demo complete",
        GIT_DIR=str(repo / ".git"), GIT_WORK_TREE=str(repo), GITHUB_BASE_REF="main")
    check(snapshot() == before, "demo isolates inherited Git and CI settings")
    run(pilot + ["check", "HEAD"], 2, "INCOMPLETE", "No added or modified test recognized")
    check(snapshot() == before, "production edit alone gives no claim of test evidence")

    imp = "import {test, expect} from 'vitest'; import {free} from './shipping.js';\n"
    caught = "test('threshold', () => expect(free(50)).toBe(true));\n"
    guard = "test('below', () => expect(free(49)).toBe(false));\n"
    spec = repo / "shipping.test.js"
    spec.write_text(imp + caught + guard)
    before = snapshot()
    run(pilot + ["scan", "HEAD"], 0, "SCAN ONLY | No tests ran")
    run(pilot + ["check", "HEAD"], 0, "NOTE | shipping.test.js > below", "CAUGHT | shipping.test.js > threshold", "EVIDENCE")
    check(snapshot() == before and not (repo / ".sdlc").exists(), "supplementary boundary test stays visible, index and files unchanged")
    run(full, 1, "does not test the change", "below")
    run(full + ["--stop-hook"], 2, "passes with and without your change")
    check(snapshot() == before, "full CLI and Stop hook retain strict behavior")
    spec.write_text(imp + "test('paired', () => { expect(free(50)).toBe(true); expect(free(49)).toBe(false); });\n")
    paired = run(pilot + ["check", "HEAD", "--isolate"], 0, "ISOLATE | DETECTED | shipping.js:1-2 | shipping.test.js # paired", "Detected for changed tests: Vitest", "CAUGHT | shipping.test.js > paired", "EVIDENCE")
    check("REVIEW |" not in paired, "grouping the two assertions gives the same outcome")
    check("Setup |" not in paired, "an ignored installation is available without a tracked dependency warning")
    (repo / "node_modules").unlink()
    run(pilot + ["check", "HEAD"], 2, "No node_modules found", "INCOMPLETE")
    (repo / "node_modules").symlink_to(modules, target_is_directory=True)
    git("add", "-f", "node_modules")
    run(pilot + ["check", "HEAD"], 0, "snapshot includes node_modules")
    git("restore", "--staged", "node_modules")
    check("node_modules" not in git("ls-files"), "missing and tracked dependencies get setup guidance")
    suite = work / "external tests"
    suite.mkdir()
    independent = suite / "review.test.js"
    independent.write_text(imp + guard)
    run(pilot + ["check", "HEAD", "--acceptance", suite], 0, "Running reviewer tests", "ACCEPTANCE | PASS", "EVIDENCE |")
    independent.write_text(imp + "test('high', () => expect(free(51)).toBe(true));\n")
    source.write_text("export const free = n => n === 50;\n")
    partial = run(pilot + ["check", "HEAD", "--acceptance", suite], 1, "CAUGHT |", "ACCEPTANCE | FAIL", "REVIEW |")
    check("EVIDENCE |" not in partial and not (repo / independent.name).exists(), "reviewer tests catch an incomplete fix without entering the checkout")
    source.write_text("export const free = n => n >= 50;\n")
    run(full + ["--no-run", "--acceptance", suite], 3, "require test execution")
    run(full + ["--acceptance", repo], 3, "separate from the repository")
    run(full + ["--require-approval"], 3, "need --mandate")
    run(full + ["--pr-report", "--acceptance", suite], 3, "only with a local check")
    check(True, "incompatible enforcement flags and acceptance directories are refused")
    spec.write_text(imp + guard)
    run(pilot + ["check", "HEAD"], 1, "REVIEW | shipping.test.js > below")
    spec.write_text(imp + caught)
    other = repo / "other.test.js"
    other.write_text(imp + guard)
    split = run(pilot + ["check", "HEAD"], 1, "REVIEW | other.test.js > below", "CAUGHT | shipping.test.js > threshold")
    check("EVIDENCE |" not in split, "a sensitive assertion in another file cannot clear a finding")
    other.unlink()
    spec.write_text(imp + caught + "test('wrong', () => expect(free(49)).toBe(true));\n")
    broken = run(pilot + ["check", "HEAD"], 1, "Failed after the change")
    spec.write_text(imp + caught + "test.skip('off', () => {});\n")
    run(pilot + ["scan", "HEAD"], 1, "test switched off")
    run(full + ["--no-run"], 1, "test switched off")
    check("REVIEW | shipping.test.js > wrong" in broken, "a broken assertion and a switched-off test still prompt review")
    spec.write_text(imp + caught)
    (repo / "app.yml").write_text("password: exampleValueHere\n")
    run(pilot + ["scan", "HEAD"], 0, "No blocking integrity findings")
    fake = "TestValueForPilotOnly"
    (repo / "app.yml").write_text("password: " + fake + "\n")
    report = run(pilot + ["scan", "HEAD"], 1, "possible secret")
    run(full + ["--no-run"], 1, "possible secret")
    check(fake not in report, "same secret rule, no matched text in the pilot output")

    # The same change moves from a working diff to a feature branch during review.
    git("switch", "-q", "-c", "example-fix")
    git("add", source.name, spec.name)
    git("-c", "user.name=trial", "-c", "user.email=test@example.invalid", "commit", "-qm", "example fix")
    (repo / "app.yml").unlink()
    run(pilot + ["doctor", "main"], 0, "Includes committed changes", "Vitest | Local runner found")
    run(pilot + ["scan", "HEAD"], 2, "NO CHANGE")
    run(pilot + ["scan", "main"], 0, "2 changed files", "SCAN ONLY")
    check(not git("status", "--porcelain"), "a committed fix is visible against its target branch in a clean checkout")
    print(f"{count}/{count} pilot checks passed")


if __name__ == "__main__":
    with tempfile.TemporaryDirectory(prefix="sdlc pilot ") as folder:
        test(Path(sys.argv[1]).resolve(), Path(sys.argv[2]).resolve(), Path(folder))
