"""Offline: python3 tests/e2e/standalone.py /path/to/sdlc-pilot.jar /path/to/full/classes"""
import json
import os
import subprocess
import sys
import tempfile
from pathlib import Path


def test(work, jar, classes):
    repo = work / "project with spaces"
    repo.mkdir()
    temp = work / "scratch space"
    temp.mkdir()
    env = {k: v for k, v in os.environ.items() if not k.upper().startswith("GIT_")
           and k not in ("SDLC_BASE_BRANCH", "GITHUB_BASE_REF", "CHANGE_TARGET", "NODE_OPTIONS")}
    env.update(GIT_CONFIG_GLOBAL=os.devnull, GIT_CONFIG_NOSYSTEM="1", MARK=str(work / "ran"))
    java = ["java", f"-Djava.io.tmpdir={temp}"]
    pilot = java + ["-jar", jar]
    check = pilot + ["check", "HEAD"]
    opt = check + ["--standalone"]
    full = java + ["-cp", classes, "sdlc.Main", "check", "--base", "HEAD", "--runs", "1", "--standalone"]

    def run(cmd, code=0, text="", **extra):
        p = subprocess.run(cmd, cwd=repo, env={**env, **extra}, text=True, capture_output=True, timeout=150)
        out = p.stdout + p.stderr
        assert "PRIVATE_MARKER" not in out
        if p.returncode != code or text not in out:
            raise RuntimeError(f"{cmd} expected {code}, {text}, got {p.returncode}\n{out}")
        assert not list(temp.glob("sdlc-*")), list(temp.iterdir())
        if cmd[0] == "java":
            print("PASS", cmd[3:], code, text, flush=True)
        return out

    def base():
        run(["git", "add", "-A"])
        run(["git", "-c", "user.name=Test", "-c", "user.email=test@example.test", "commit", "-qm", "fixture"])

    run(["git", "init", "-q"])
    js = repo / "value.cjs"
    jt = repo / "value with spaces.test.cjs"
    src = repo / "Value.java"
    jt_java = repo / "ValueTest.java"
    js.write_text("module.exports = 1;\n")
    src.write_text("class Value { static int get() { return 1; } }\n")
    base()
    js.write_text("module.exports = 2;\n")
    src.write_text("class Value { static int get() { return 2; } }\n")
    node = """const assert = require('node:assert/strict');
require('node:fs').writeFileSync(process.env.MARK, 'ran');
assert.equal(require('./value.cjs'), 2);
"""
    main = "class ValueTest { public static void main(String[] args) { assert Value.get() == 2; } }\n"
    jt.write_text(node)
    jt_java.write_text(main)
    before = {p.name: p.read_bytes() for p in repo.iterdir() if p.is_file()}
    head = run(["git", "rev-parse", "HEAD"])
    run(check, 2, "No supported runner")
    run(full[:-1], 0, "none that this version can run")
    run(pilot + ["scan", "HEAD"], 0, "SCAN ONLY")
    run(full[:-1] + ["--no-run"], 0, "not run")
    run(opt, 3, "locally", GITHUB_BASE_REF="main")
    for mode in ("scan", "doctor"):
        run(pilot + [mode, "HEAD", "--standalone"], 3)
    for flag in ("--no-run", "--pr-report", "--landed", "--stop-hook", "--since"):
        run(full + [flag], 3)
    run(full, 3, "local", CHANGE_TARGET="main")
    assert not Path(env["MARK"]).exists()
    run(opt, 0, "EVIDENCE | 2 test files")
    assert Path(env["MARK"]).is_file()
    run(full, 0, "2 fail before")
    run(full, 0, "2 fail before", JAVA_HOME="")
    run(full, 0, "cannot start javac", JAVA_HOME=str(work / "missing-jdk"))
    assert before == {p.name: p.read_bytes() for p in repo.iterdir() if p.is_file()}
    assert head == run(["git", "rev-parse", "HEAD"])
    assert not run(["git", "diff", "--cached", "--name-only"])
    assert len(run(["git", "worktree", "list"]).splitlines()) == 1

    # Keep a sensitive candidate test so the pilot can distinguish reviewer failures from no evidence.
    jt_java.unlink()
    suite = work / "review files"
    suite.mkdir()
    reviewer = suite / "ReviewTest.java"
    script = suite / "review.test.cjs"
    for cmd in (opt, full):
        accept = cmd + ["--acceptance", suite]
        for expected, code, verdict in [(2, 0, "PASS"), (3, 1, "FAIL")]:
            reviewer.write_text(main.replace("ValueTest", "ReviewTest").replace("== 2", f"== {expected}"))
            script.write_text(f"require('node:assert/strict').equal(require('./value.cjs'), {expected});")
            report = run(accept, code, f"ACCEPTANCE | {verdict} | {reviewer.name}")
            assert f"ACCEPTANCE | {verdict} | {script.name}" in report
        reviewer.write_text(main.replace("ValueTest", "ReviewTest").replace("Value.get()", "PRIVATE_MARKER.get()"))
        script.write_text("require('node:assert'); require('./absent.cjs');")
        report = run(accept, 1, "ACCEPTANCE | INCOMPLETE | ReviewTest.java")
        assert "ACCEPTANCE | INCOMPLETE | review.test.cjs" in report and "MODULE_NOT_FOUND" in report
        assert not (repo / reviewer.name).exists() and not (repo / script.name).exists()
    # Both CLIs observe whole files and use the same reviewer-driven fault controls.
    reviewer.write_text(main.replace("ValueTest", "ReviewTest"))
    script.write_text("require('node:assert/strict').equal(require('./value.cjs'), 2);")
    plan = work / "review.json"
    requirements = {
        "JAVA-1": {"file": reviewer.name, "knownFault": {"file": src.name, "find": "return 2;", "replace": "return 3;"}},
        "NODE-1": {"file": script.name, "knownFault": {"file": js.name, "find": "= 2;", "replace": "= 3;"}},
    }

    def write_plan():
        plan.write_text(json.dumps({"version": 1, "requirements": requirements}), encoding="utf-8")

    write_plan()
    for cmd in (opt, full):
        args = cmd + ["--acceptance", suite, "--review-plan", plan]
        report = run(args, 0, "REQUIREMENT | PASS | JAVA-1")
        assert "REQUIREMENT | PASS | NODE-1" in report and report.count("known fault DETECTED") == 2
        for entry, case in [("JAVA-1", "main"), ("NODE-1", "whole file")]:
            requirements[entry]["case"] = case
            write_plan()
            Path(env["MARK"]).unlink(missing_ok=True)
            run(args, 3, "whole-file runner, omit case")
            assert not Path(env["MARK"]).exists()
            del requirements[entry]["case"]
            write_plan()

    mandate = repo / "docs/mandates/standalone.json"
    mandate.parent.mkdir(parents=True)
    mandate.write_text(json.dumps({"mandate": "v0", "id": "standalone", "intent": "Raise value",
                                   "scope": {"paths": [js.name, src.name, jt.name]},
                                   "oracle": {"scenarios": [jt.name]}}), encoding="utf-8")
    Path(env["MARK"]).unlink(missing_ok=True)
    run(full + ["--mandate", "standalone"], 1, "Project tests were not started")
    assert not Path(env["MARK"]).exists()
    mandate.unlink()
    reviewer.unlink()
    script.write_text("console.log('unsupported')")
    Path(env["MARK"]).unlink(missing_ok=True)
    run(opt + ["--acceptance", suite], 3, "No supported runner")
    assert not Path(env["MARK"]).exists()
    script.rename(suite / jt.name)
    run(opt + ["--acceptance", suite], 3, "would replace")
    (suite / jt.name).unlink()
    if os.name != "nt":
        script.symlink_to(jt)
        run(full + ["--acceptance", suite], 3, "regular acceptance test")
    assert jt.read_text() == node
    jt.unlink()
    jt_java.write_text(main.replace("== 2", "== 3"))
    run(opt, 1, "Failed after")
    jt_java.write_text("class ValueTest { }\n")
    run(opt, 2, "No supported runner")
    jt_java.write_text(main.replace("get()", "added()"))
    src.write_text(src.read_text().replace("get()", "added()"))
    report = run(opt, 2, "compilation")
    assert "Candidate only" in report and "CAUGHT |" not in report and "EVIDENCE |" not in report
    jt_java.unlink()
    for bad, why in [("assert.equal(;", "syntax"), ("process.exit(1);", "exit"),
                     ("console.error('PRIVATE_MARKER'); throw Error('AssertionError [ERR_ASSERTION]');", "exit"),
                     ("require('./absent.cjs');", "MODULE_NOT_FOUND")]:
        jt.write_text(node.split("assert.equal")[0] + bad)
        run(opt, 2, why)
    jt.write_text(node + "setInterval(() => {}, 1000);\n")
    run(full + ["--timeout", "1"], 0, "timed out")
    jt.write_text(node)
    js.unlink()
    run(opt, 2, "MODULE_NOT_FOUND")
    js.write_text("module.exports = 2;\n")
    for name in ("pom.xml", "build.gradle.kts", "package.json", "module-info.java", "nested/package.json"):
        path = repo / name
        path.parent.mkdir(exist_ok=True)
        path.write_text("{}")
        run(opt, 2, "No supported runner")
        path.unlink()
    jt.rename(repo / "nested/value.test.cjs")
    run(opt, 2, "No supported runner")
    (repo / "nested/value.test.cjs").unlink()
    js.write_text("throw new Error('broken baseline');\n")
    base()
    js.write_text("module.exports = 2;\n")
    jt.write_text(node)
    run(opt, 2, "exit")
    jt.unlink()
    src.write_text("class Value { static int get() { throw new IllegalStateException(\"PRIVATE_MARKER\"); } }")
    base()
    src.write_text("class Value { static int get() { return 2; } }")
    jt_java.write_text(main)
    run(opt, 2, "uncaught Java exception")
    jt_java.unlink()
    (repo / "package.json").write_text('{"devDependencies":{"jest":"1","vitest":"1"},"scripts":{"test":"jest && vitest"}}')
    base()
    jt.write_text(node)
    run(opt, 2, "This package names both Jest and Vitest")
    # Inspect ownership without invoking any project build, package script or download.
    probe = work / "Owners.java"
    probe.write_text(r"""package sdlc.check;
import java.nio.file.*;
class Owners {
    public static void main(String[] args) throws Exception {
        var defaults = Runners.local();
        var extended = Standalone.appendTo(defaults);
        if (defaults.size() != 6 || !extended.subList(0, 6).equals(defaults)) throw new AssertionError();
        for (String[] row : new String[][] {
            {"pom.xml", "", "src/test/java/ValueTest.java", "Maven Surefire"},
            {"build.gradle", "", "src/test/java/ValueTest.java", "Gradle test"},
            {"package.json", "jest", "value.test.cjs", "Jest"},
            {"package.json", "vitest", "value.test.cjs", "Vitest"},
            {"package.json", "mocha", "value.test.cjs", "Mocha"}}) {
            Path root = Files.createDirectory(Path.of(args[0], row[3]));
            Files.writeString(root.resolve(row[0]), "{\"dependencies\":{\"" + row[1] + "\":\"1\"}}");
            Files.createDirectories(root.resolve(row[2]).getParent());
            Files.writeString(root.resolve(row[2]), "describe('value', () => {});");
            var owner = extended.stream().filter(r -> r.runs(root, row[2])).findFirst().orElseThrow();
            if (!owner.name().equals(row[3])) throw new AssertionError(row[3]);
        }
    }
}
""")
    run(["javac", "-proc:none", "-cp", classes, "-d", work, probe])
    run(java + ["-cp", str(classes) + os.pathsep + str(work), "sdlc.check.Owners", work])


if __name__ == "__main__":
    with tempfile.TemporaryDirectory() as folder:
        test(Path(folder), *[Path(x).resolve() for x in sys.argv[1:]])
