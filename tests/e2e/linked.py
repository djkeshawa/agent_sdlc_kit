"""Run linked replays and caller-supplied array examples against real Java and Node."""
import os
import subprocess
import sys
import tempfile
from pathlib import Path

JAVA = """class Counter {
    static int previous(int n) { return n == 0 ? 0 : n - 1; }
    // The middle change must stay in a joint probe.
    static int version() { return 1; }

    static int tick(int n) { return previous(n); }
}"""
JS = """const display = cents => `value ${cents / 100} ${String(cents).padStart(2, "0")}`;
function previous(n) { return n === 0 ? 0 : n - 1; }
// The middle change must stay in a joint probe.
exports.version = () => 1;
const note = "advance(n)";
exports.tick = n => previous(n);"""


def run(root, cmd, status=0):
    env = {k: v for k, v in os.environ.items() if not k.upper().startswith("GIT_") and k not in ("SDLC_BASE_BRANCH", "GITHUB_BASE_REF", "CHANGE_TARGET", "NODE_OPTIONS")}
    env.update(GIT_CONFIG_GLOBAL=os.devnull, GIT_CONFIG_NOSYSTEM="1")
    p = subprocess.run(cmd, cwd=root, capture_output=True, text=True, env=env, timeout=180)
    if p.returncode != status:
        raise AssertionError(f"{cmd} gave {p.returncode}, expected {status}\n{p.stdout}\n{p.stderr}")
    return p.stdout


def linked(repo, java, full, pilot):
    repo.mkdir()
    src = repo / ("Counter.java" if java else "counter.cjs")
    test = repo / ("CounterTest.java" if java else "counter.test.cjs")
    original = JAVA if java else JS
    run(repo, ["git", "init", "-b", "main", "--template=", "-q"])
    run(repo, ["git", "config", "core.autocrlf", "false"])
    src.write_bytes(original.replace("\n", "\r\n").encode())
    run(repo, ["git", "add", "."])
    run(repo, ["git", "-c", "user.name=trial", "-c", "user.email=trial@example.invalid", "commit", "-qm", "base"])
    changed = original.replace("previous", "advance").replace("n - 1", "n + 1").replace("return 1;", "return 2;").replace("=> 1;", "=> 2;")
    src.write_bytes(changed.replace("\n", "\r\n").encode())
    base = run(repo, ["git", "rev-parse", "HEAD"])
    for cmd, strong in ((full + ["check", "--base", "HEAD", "--no-lines"], True), (pilot + ["check", "HEAD"], False)):
        value = 1 if strong else 0
        if java:
            body = ("class CounterTest { public static void main(String[] args) { "
                    f"assert Counter.tick({value}) == {value * 2}; assert Counter.version() == 2; " + "} }")
        else:
            body = ("const assert=require('node:assert/strict'); const c=require('./counter.cjs');\n"
                    f"assert.equal(c.tick({value}), {value * 2}); assert.equal(c.version(), 2);\n")
        test.write_text(body, encoding="utf-8")
        original_files = {p.name: p.read_bytes() for p in (src, test, repo / ".git/index")}
        report = run(repo, cmd + ["--standalone", "--isolate", "--linked", "--parallel"])
        singles = [s for s in report.splitlines() if s.startswith("ISOLATE |")]
        joint = [s for s in report.splitlines() if s.startswith("LINKED |")]
        assert [s.split(" | ")[1] for s in singles] == ["INCONCLUSIVE", "DETECTED", "INCONCLUSIVE"], report
        assert "1 detected, 0 survived, 2 inconclusive" in report, report
        assert ("missing symbol advance" if java else "ReferenceError") in singles[0], report
        expected = "DETECTED" if strong else "SURVIVED"
        assert len(joint) == 1 and f"LINKED | {expected} | {src.name}:" in joint[0] and "(advance)" in joint[0] and "2 runs" in joint[0], report
        assert original_files == {p.name: p.read_bytes() for p in (src, test, repo / ".git/index")}
        assert run(repo, ["git", "rev-parse", "HEAD"]) == base
    for cmd in (full + ["check", "--base", "HEAD"], pilot + ["check", "HEAD"]):
        for flags in (["--linked"], ["--isolate", "--linked", "--linked"], ["--isolate", "--linked", "true"]):
            run(repo, cmd + flags, 3)
    # New API tests may lack evidence on the baseline. Explain the failure
    # even if there are no eligible edits, keeping the same incomplete exit.
    src.write_bytes(original.replace("\n", "\r\n").encode())
    if java:
        (repo / "Shift.java").write_text("class Shift { static int plus(int n) { return n + 1; } }")
        test.write_text("class CounterTest { public static void main(String[] args) { assert Shift.plus(1) == 2; } }")
        hint = "The baseline cannot resolve Shift. This is expected if the patch introduces it."
    else:
        src.write_bytes(src.read_bytes() + b"\r\nexports.plus = n => n + 1;")
        test.write_text("require('node:assert/strict').equal(require('./counter.cjs').plus(1), 2);")
        hint = "TypeError. Check that the test can call the baseline API before comparing behavior."
    report = run(repo, pilot + ["check", "HEAD", "--standalone", "--isolate", "--parallel"], 2)
    assert "Baseline hint | " + hint in report.splitlines(), report
    assert ("Isolation sample | 0 of 0" if java else "ISOLATE | INCONCLUSIVE") in report, report
    print(f"PASS {src.name} joint assertion, equivalent observation, separate witnesses, unchanged index and sources", flush=True)


def money(repo, full, pilot):
    case = ["cases", "money", "100", "0.125"]
    output = run(repo, full + case)
    assert output == run(repo, pilot + case)
    assert ("Input (cents) | Exact charge (cents) | Rounded charge (currency units) | "
            "Total if added (currency units) | Total if deducted (currency units)") in output.splitlines(), output
    assert "100 | 12.500 | 0.13 | 1.13 | 0.87" in output.splitlines(), output
    print("PASS both CLIs label cent and currency amounts on each column", flush=True)


def reuse(repo, java, full, pilot):
    """Reversing twice restores the input. Require an assertion on the first call and on a rejected call."""
    name = "Flip.first" if java else "flip.cjs:first"
    invalid = "IllegalArgumentException" if java else "RangeError"
    case = ["cases", "arrays", "java" if java else "js", name, "[1,[3,2]]", "[3]", "[-1,[3,2]]", invalid]
    source = run(repo, full + case)
    assert source == run(repo, pilot + case)
    if java:
        assert source.count("static int[] checked(") == 1
        (repo / "ArrayExamplesTest.java").write_text(source, encoding="utf-8")
        (repo / "Flip.java").write_text("""
class Flip {
    static String mode;
    static int[] first(int n, int[] v) {
        if (n < 0) {
            if ("reject".equals(mode)) v[0]++;
            throw new IllegalArgumentException();
        }
        if ("twice".equals(mode)) v[0] ^= 1;
        return new int[]{v[0]};
    }
    public static void main(String[] args) {
        if (args[0].equals("reject")) mode = "reject";
        ArrayExamplesTest.main(args);
        mode = args[0];
        int[] v = {7, 9};
        ArrayExamplesTest.checked(1, v);
        ArrayExamplesTest.checked(1, v);
    }
}
""", encoding="utf-8")
        run(repo, ["javac", "-proc:none", "Flip.java", "ArrayExamplesTest.java"])
        cmd = ["java", "Flip"]
    else:
        (repo / "flip.cjs").write_text("""
exports.first = (n, v) => {
    if (n < 0) {
        if (process.argv[2] === 'reject') v[0]++;
        throw new RangeError();
    }
    if (process.argv[2] === 'twice' && v[1] === 9) v[0] ^= 1;
    return [v[0]];
};
""", encoding="utf-8")
        (repo / "again.cjs").write_text(source + "const v = [7, 9];\nchecked(1, v);\nchecked(1, v);\n", encoding="utf-8")
        cmd = ["node", "again.cjs"]
    run(repo, cmd + ["clean"])
    for fault in ("twice", "reject"):
        p = subprocess.run([*cmd, fault], cwd=repo, capture_output=True, text=True, timeout=30)
        assert p.returncode == 1 and "AssertionError" in p.stderr and "input1 modified" in p.stderr, p.stderr


def arrays(repo, java, full, pilot):
    repo.mkdir()
    name = "Numbers.sorted" if java else "numbers.cjs:sorted"
    case = ["cases", "arrays", "java" if java else "js", name, "[[2,1]]", "[1,2]", "[[]]", "IllegalArgumentException" if java else "RangeError"]
    repeated = '{"length":1031,"fill":7}'
    case += ["[" + repeated + "]", repeated]
    output = run(repo, full + case)
    assert output == run(repo, pilot + case)
    for malformed in ('{"length":-1,"fill":1}', '{"length":65537,"fill":1}', '{"length":5,"fill":2,"other":0}',
                      '{"length":3,"length":2,"fill":1}', '{"length":0,"fill":2147483648}', '{"length":1,"fill":"oops"}'):
        assert "Caller-supplied examples" not in run(repo, pilot + case + ["[[]]", malformed], 3)
    if java:
        run(repo, full + ["cases", "arrays", "java", "Numbers.new", "[[]]", "[]"], 3)
    assert not list(repo.iterdir())
    test = repo / ("ArrayExamplesTest.java" if java else "arrays.test.cjs")
    test.write_text(output, encoding="utf-8")
    for mutate in (False, True):
        if java:
            src = repo / "Numbers.java"
            copy = "v" if mutate else "v.clone()"
            src.write_text("class Numbers { static int[] sorted(int[] v) { if (v.length == 0) throw new IllegalArgumentException(); "
                           f"int[] a = {copy}; java.util.Arrays.sort(a); return a; " + "} }", encoding="utf-8")
            run(repo, ["javac", "-proc:none", test.name, src.name])
            command = ["java", "ArrayExamplesTest"]
        else:
            copy = "v" if mutate else "v.slice()"
            (repo / "numbers.cjs").write_text("exports.sorted = v => { if (!v.length) throw new RangeError(); return " + copy + ".sort(); };", encoding="utf-8")
            command = ["node", test.name]
        result = subprocess.run(command, cwd=repo, text=True, capture_output=True, timeout=30)
        assert result.returncode == int(mutate) and ("input0 modified" in result.stderr) == mutate, result.stderr
    reuse(repo, java, full, pilot)
    print(f"PASS {name} generated source detects writes on success, rejection and repeated calls", flush=True)


if __name__ == "__main__":
    with tempfile.TemporaryDirectory(prefix="linked test ") as folder:
        root = Path(folder)
        cli = ["java", "-cp", str(Path(sys.argv[1]).resolve()), "sdlc.Main"]
        jar = ["java", "-jar", str(Path(sys.argv[2]).resolve())]
        money(root, cli, jar)
        for jvm in (False, True):
            lang = "Java" if jvm else "JS"
            arrays(root / ("arrays " + lang), jvm, cli, jar)
            linked(root / ("linked " + lang), jvm, cli, jar)
