"""Run the same two-rule change through the full CLI and pilot. No downloads."""
import argparse
import os
import subprocess
import tempfile
import time
from pathlib import Path

JAVA = """class Shipping {
    static int standard(int total) { return total > 50 ? 0 : 5; }

    static int express(int total) { return total >= 50 ? 0 : 10; }
}
"""
NODE = """exports.standard = total => total > 50 ? 0 : 5;
exports.express = total => total >= 50 ? 0 : 10;
"""


def fixture(repo, java, strong):
    src = repo / ("Shipping.java" if java else "shipping.cjs")
    test = repo / ("ShippingTest.java" if java else "shipping.test.cjs")
    original = JAVA if java else NODE
    if not src.exists():
        src.write_text(original, encoding="utf-8")
        return
    src.write_text(original.replace("> 50", ">= 50").replace("total >= 50 ? 0 : 10", "10"), encoding="utf-8")
    if java:
        body = "assert Shipping.standard(50) == 0;"
        if strong:
            body += " assert Shipping.express(60) == 10;"
        code = "class ShippingTest { public static void main(String[] args) { " + body + " } }\n"
    else:
        code = """const assert = require('node:assert/strict');
const shipping = require('./shipping.cjs');
assert.equal(shipping.standard(50), 0);
"""
        if strong:
            code += "assert.equal(shipping.express(60), 10);\n"
    test.write_text(code, encoding="utf-8")


def replacements(repo, jvm, run, commands):
    # Restoring just the declaration creates dead code. Restoring just the
    # comparison leaves LIMIT undefined. The original two lines work together.
    if jvm:
        source, test, lines = "Shipping.java", "ShippingTest.java", "2-3"
        declaration = "static final int LIMIT = 50;"
        original = "class Shipping {\n    " + declaration + "\n    static boolean free(int n) { return n > LIMIT; }\n}"
        assertion = "class ShippingTest { public static void main(String[] args) { assert Shipping.free(50); } }"
    else:
        source, test, lines = "shipping.cjs", "shipping.test.cjs", "1-2"
        declaration = "const LIMIT = 50;"
        original = declaration + "\nexports.free = n => n > LIMIT;"
        assertion = "require('node:assert/strict').equal(require('./shipping.cjs').free(50), true);"
    src = repo / source
    src.write_text(original, encoding="utf-8")
    # Stage executable bits in the index so this works on filesystems without them.
    run(["git", "config", "core.filemode", "false"])
    modes = [f"A{i}{src.suffix}" for i in range(8)]
    for name in modes:
        (repo / name).write_text("// unchanged\n", encoding="utf-8")
    run(["git", "add", source, *modes])
    run(["git", "-c", "user.name=Fixture", "-c", "user.email=test@example.invalid", "commit", "-qm", "named threshold"])
    src.write_text(original.replace(declaration, "// Inclusive threshold.").replace("> LIMIT", ">= 50"), encoding="utf-8")
    (repo / test).write_text(assertion, encoding="utf-8")
    for name in ("full", "pilot"):
        if name == "pilot":
            # Eight permission-only paths sort before the real edit. It also
            # changes mode, but its content change must still be sampled.
            run(["git", "update-index", "--chmod=+x", *modes, source])
        staged = run(["git", "diff", "--cached", "--raw"])
        assert staged.count(":100644 100755 ") == (len(modes) + 1 if name == "pilot" else 0), staged
        report = run(commands[name] + ["--isolate"])
        rows = [line for line in report.splitlines() if line.startswith("ISOLATE |")]
        assert len(rows) == 1 and f"DETECTED | {source}:{lines} |" in rows[0], report
        assert "1 of 1 edits across 1 readable modified source file." in report and "Isolation skipped" not in report, report
        assert staged == run(["git", "diff", "--cached", "--raw"])


def experiment(root, args):
    env = {k: v for k, v in os.environ.items() if not k.upper().startswith("GIT_")
           and k not in ("SDLC_BASE_BRANCH", "GITHUB_BASE_REF", "CHANGE_TARGET", "NODE_OPTIONS")}
    env.update(GIT_CONFIG_GLOBAL=os.devnull, GIT_CONFIG_NOSYSTEM="1")
    temp = root / "scratch space"
    temp.mkdir()
    java = ["java", f"-Djava.io.tmpdir={temp}"]
    full = ["sdlc.Main", "check", "--base", "HEAD", "--no-lines", "--standalone"]
    pilot = java + ["-jar", args.pilot, "check", "HEAD", "--standalone"]
    commands = {"full": java + ["-cp", args.classes, *full], "pilot": pilot}
    if args.baseline:
        commands = {"main": java + ["-cp", args.baseline, *full], **commands}

    def run(cmd, status=0, **extra):
        p = subprocess.run(cmd, cwd=repo, env={**env, **extra}, text=True, capture_output=True, timeout=180)
        if p.returncode != status:
            raise AssertionError(f"{cmd} expected {status}, got {p.returncode}\n{p.stdout}\n{p.stderr}")
        assert not list(temp.glob("sdlc-*")), list(temp.iterdir())
        return p.stdout

    for jvm in (False, True):
        language = "Java" if jvm else "Node"
        repo = root / (language + " project")
        repo.mkdir()
        run(["git", "init", "-q", "--template="])
        fixture(repo, jvm, False)
        run(["git", "add", "."])
        run(["git", "-c", "user.name=Fixture", "-c", "user.email=test@example.invalid", "commit", "-qm", "base"])
        if not jvm and not args.control_only:
            for flag in ("--no-run", "--pr-report", "--landed", "--stop-hook", "--since", "--mandate", "--isolate", "true", "x"):
                run(commands["full"] + ["--isolate", flag], 3)
            for name in ("full", "pilot"):
                run(commands[name] + ["--isolate"], 3, GITHUB_BASE_REF="main")
            run(pilot + ["--isolate", "--isolate"], 3)
            run(java + ["-jar", args.pilot, "scan", "HEAD", "--isolate"], 3)
        suite = root / (language + " review")
        suite.mkdir()
        if jvm:
            reviewer = suite / "ExpressTest.java"
            code = "class ExpressTest { public static void main(String[] args) { assert Shipping.express(60) == 10; } }"
        else:
            reviewer = suite / "express.test.cjs"
            code = "require('node:assert/strict').equal(require('./shipping.cjs').express(60), 10);"
        reviewer.write_text(code, encoding="utf-8")
        for strong in (False, True):
            fixture(repo, jvm, strong)
            before = {p.name: p.read_bytes() for p in repo.iterdir() if p.is_file()}
            head = run(["git", "rev-parse", "HEAD"])
            path, first, second = ("Shipping.java", 2, 4) if jvm else ("shipping.cjs", 1, 2)
            for name, cmd in commands.items():
                for isolate in ([False] if name == "main" or args.control_only else [False, True]):
                    start = time.monotonic()
                    flags = ["--isolate"] if isolate else []
                    if isolate and name == "pilot":
                        flags.append("--parallel")
                    report = run(cmd + flags)
                    elapsed = time.monotonic() - start
                    assert ("EVIDENCE | 1 test file" if name == "pilot" else "1 fails before") in report, report
                    lines = [line for line in report.splitlines() if line.startswith("ISOLATE |")]
                    if isolate:
                        assert len(lines) == 2, report
                        assert f"DETECTED | {path}:{first} |" in lines[0] and "whole file" in lines[0], report
                        expected = "DETECTED" if strong else "SURVIVED"
                        assert f"{expected} | {path}:{second} |" in lines[1], report
                    else:
                        assert not lines
                    mode = "parallel" if "--parallel" in flags else "isolate" if isolate else "ordinary"
                    print(language, "strong" if strong else "weak", name, mode, f"{elapsed:.2f}s", *lines, flush=True)
                    if args.baseline and isolate and name == "full":
                        start = time.monotonic()
                        paired = run(cmd + flags + ["--parallel"])
                        assert lines == [line for line in paired.splitlines() if line.startswith("ISOLATE |")], paired
                        print(language, "strong" if strong else "weak", name, "parallel", f"{time.monotonic() - start:.2f}s", flush=True)
            if not args.control_only:
                report = run(commands["full"] + ["--isolate", "--runs", "1", "--acceptance", suite])
                assert "ACCEPTANCE | PASS" in report
                rescued = [line for line in report.splitlines() if line.startswith("REVIEWER |")]
                if strong:
                    assert not rescued, report
                else:
                    assert len(rescued) == 1 and f"| DETECTED | {path}:{second} | {reviewer.name}" in rescued[0], report
                    assert f"ISOLATE | SURVIVED | {path}:{second} |" in report
                    assert "1 detected, 1 survived, 0 inconclusive. Reviewer tests caught 1 of the survivors." in report
                assert reviewer.read_text(encoding="utf-8") == code
            assert before == {p.name: p.read_bytes() for p in repo.iterdir() if p.is_file()}
            assert head == run(["git", "rev-parse", "HEAD"])
            assert not run(["git", "diff", "--cached", "--name-only"])

        if args.control_only:
            continue
        if not jvm:
            # A side effect outside the checkout makes the same rollback fail once
            # and then pass. The clean patch and original code stay deterministic.
            script = repo / "shipping.test.cjs"
            script.write_text("""const assert = require('node:assert/strict');
const fs = require('node:fs');
const {standard, express} = require('./shipping.cjs');
if (standard(50) && express(60)) {
    if (!fs.existsSync(process.env.MARK)) {
        fs.writeFileSync(process.env.MARK, 'first');
        assert.fail('PRIVATE_MARKER');
    }
} else assert.equal(standard(50), 0);
""", encoding="utf-8")
            report = run(pilot + ["--isolate"], MARK=str(root / "attempt"))
            assert "ISOLATE | INCONCLUSIVE | shipping.cjs:1 | Different results" in report, report
            assert "PRIVATE_MARKER" not in report
            # One failed acceptance assertion must retain its verdict and prevent
            # reviewer replay, even when the patch tests miss precisely that edit.
            fixture(repo, False, False)
            reviewer.write_text(code.replace(", 10)", ", 99)"), encoding="utf-8")
            report = run(pilot + ["--isolate", "--acceptance", suite], 1)
            assert "ACCEPTANCE | FAIL" in report and "ISOLATE | SURVIVED" in report
            assert "REVIEWER |" not in report and "EVIDENCE |" not in report
        # A coupled change compiles as a whole. Removing just the new API breaks the
        # candidate test, which must never count as a detecting assertion.
        src = repo / path
        test = repo / ("ShippingTest.java" if jvm else "shipping.test.cjs")
        if jvm:
            src.write_text(JAVA.replace("standard(", "quote(").replace("> 50", ">= 50"), encoding="utf-8")
            test.write_text("class ShippingTest { public static void main(String[] args) { assert Shipping.quote(50) == 0; } }", encoding="utf-8")
        else:
            src.write_text(NODE.replace("standard", "quote").replace("> 50", ">= 50"), encoding="utf-8")
            test.write_text("require('node:assert/strict').equal(require('./shipping.cjs').quote(50), 0);", encoding="utf-8")
        report = run(pilot + ["--isolate"], 2)
        assert "ISOLATE | INCONCLUSIVE" in report and "ISOLATE | DETECTED" not in report, report
        assert "EVIDENCE |" not in report
        replacements(repo, jvm, run, commands)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("classes", type=Path)
    parser.add_argument("pilot", type=Path)
    parser.add_argument("--baseline", type=Path)
    parser.add_argument("--control-only", action="store_true")
    options = parser.parse_args()
    options.classes = options.classes.resolve()
    options.pilot = options.pilot.resolve()
    if options.baseline:
        options.baseline = options.baseline.resolve()
    with tempfile.TemporaryDirectory() as folder:
        experiment(Path(folder), options)
