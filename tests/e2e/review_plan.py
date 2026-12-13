"""Exercise reviewer plans with actual Maven/JUnit and Jest in disposable projects."""
import json
import os
import subprocess
import sys
import tempfile
from pathlib import Path

JAVA_SOURCE = "src/main/java/Allocation.java"
JAVA_REVIEW = "src/test/java/AllocationReviewerTest.java"
BASE = """class Allocation {
    static long[] allocate(long budget, long[] weights, long[] caps) {
        return new long[] {1, 1, 0};
    }
}
"""
AFTER = """import java.util.Arrays;

class Allocation {
    static long[] allocate(long budget, long[] weights, long[] caps) {
        return allocate(budget, weights, caps, new int[weights.length]);
    }

    static long[] allocate(long budget, long[] weights, long[] caps, int[] priorities) {
        // The fixture uses uncapped, small inputs to isolate the overload's tie break.
        long total = Arrays.stream(weights).sum(), left = budget;
        var order = new Integer[weights.length];
        var result = new long[weights.length];
        for (int i = 0; i < weights.length; i++) {
            order[i] = i;
            result[i] = budget * weights[i] / total;
            left -= result[i];
        }
        Arrays.sort(order, (i, j) -> {
            int fraction = Long.compare(budget * weights[j] % total, budget * weights[i] % total);
            int priority = Integer.compare(priorities[j], priorities[i]);
            return fraction != 0 ? fraction : priority != 0 ? priority : Integer.compare(i, j);
        });
        for (int i = 0; i < left; i++) result[order[i]]++;
        return result;
    }
}
"""
CORRECT = "fraction != 0 ? fraction : priority != 0 ? priority"
PARTIAL = "priority != 0 ? priority : fraction != 0 ? fraction"
POM = """<project xmlns="http://maven.apache.org/POM/4.0.0">
  <modelVersion>4.0.0</modelVersion>
  <groupId>fixture</groupId><artifactId>allocation</artifactId><version>1.0.0</version>
  <properties><maven.compiler.release>21</maven.compiler.release><project.build.sourceEncoding>UTF-8</project.build.sourceEncoding></properties>
  <dependencies><dependency><groupId>org.junit.jupiter</groupId><artifactId>junit-jupiter</artifactId><version>5.11.4</version><scope>test</scope></dependency></dependencies>
  <build><plugins><plugin><groupId>org.apache.maven.plugins</groupId><artifactId>maven-surefire-plugin</artifactId><version>3.5.2</version></plugin></plugins></build>
</project>
"""


def write(root, name, source):
    target = root / name
    target.parent.mkdir(parents=True, exist_ok=True)
    target.write_text(source, encoding="utf-8")
    return target


def verify(full_classes, pilot_jar, modules, out, work):
    out.mkdir(parents=True, exist_ok=True)
    env = {k: v for k, v in os.environ.items() if not k.startswith("GIT_")
           and k not in ("GITHUB_BASE_REF", "CHANGE_TARGET")}
    env.update(GIT_CONFIG_GLOBAL=os.devnull, GIT_CONFIG_NOSYSTEM="1")
    pilot = ["java", "-jar", pilot_jar]
    full = ["java", "-cp", full_classes, "sdlc.Main", "check", "--base", "HEAD", "--runs", "1", "--no-lines"]

    def run(label, repo, command, expected=0, contains=(), excludes=(), **extra):
        p = subprocess.run(command, cwd=repo, env={**env, **extra}, text=True, capture_output=True, timeout=240)
        output = p.stdout + p.stderr
        if label:
            write(out, label + ".log", f"exit {p.returncode}\n{output}")
        if p.returncode != expected or any(s not in output for s in contains) or any(s in output for s in excludes):
            raise AssertionError(f"{label}: expected exit {expected}, included {contains}, excluded {excludes}\n{output}")
        if label:
            print("PASS", label, flush=True)

    def base(repo):
        run("", repo, ["git", "init", "-q", "-b", "main", "--template="])
        run("", repo, ["git", "add", "."])
        run("", repo, ["git", "-c", "user.name=fixture", "-c", "user.email=fixture@example.invalid", "commit", "-qm", "base"])

    def plan(file, case, fault=None, budget=None):
        spec = {"file": file, "case": case}
        if fault:
            source, literal, replacement = fault
            spec["knownFault"] = {"file": source, "find": literal, "replace": replacement}
        if budget:
            spec["medianBudgetMs"] = budget
        return write(work, "review.json", json.dumps({"version": 1, "requirements": {
            "BILL-401" if file == JAVA_REVIEW else "SHIP-402": spec
        }}))

    java, review_java = work / "java", work / "review-java"
    write(java, ".gitignore", "target/\n")
    write(java, "pom.xml", POM)
    test = """import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;

class AllocationTest {
    @Test void oldApi() {
        assertArrayEquals(new long[]{1,1,0}, Allocation.allocate(2, new long[]{1,1,1}, new long[]{5,5,5}));
    }
%s
}
"""
    write(java, JAVA_SOURCE, BASE)
    name = "src/test/java/AllocationTest.java"
    write(java, name, test % "")
    base(java)
    source = write(java, JAVA_SOURCE, AFTER)
    write(java, name, test % """    @Test void equalRemaindersUsePriority() {
        assertArrayEquals(new long[]{0,1,1},
                Allocation.allocate(2, new long[]{1,1,1}, new long[]{5,5,5}, new int[]{-1,7,7}));
    }""")
    write(review_java, JAVA_REVIEW, """import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;

class AllocationReviewerTest {
    @Test void largerExactRemainderBeatsHigherPriority() {
        assertArrayEquals(new long[]{1,1,0},
                Allocation.allocate(2, new long[]{2,3,1}, new long[]{7,7,7},
                        new int[]{Integer.MIN_VALUE,0,Integer.MAX_VALUE}));
    }
}
""")
    case = "largerExactRemainderBeatsHigherPriority"
    options = ["--acceptance", review_java, "--review-plan", plan(JAVA_REVIEW, case, (JAVA_SOURCE, CORRECT, PARTIAL))]
    run("bill-401-pilot", java, [*pilot, "check", "HEAD", *options], 2,
        ("Candidate only", "baseline did not compile", "REQUIREMENT | PASS | BILL-401", "known fault DETECTED", "INCOMPLETE |"),
        ("CAUGHT |", "EVIDENCE |"))
    run("bill-401-full-strict", java, [*full, "--standalone", "--strict-review", *options], 0,
        ("Candidate only", "baseline did not compile", "REQUIREMENT | PASS | BILL-401", "known fault DETECTED"))
    plan(JAVA_REVIEW, case, (JAVA_SOURCE, CORRECT, "invalid Java"))
    run("bill-401-compile-error-in-control", java, [*full, "--strict-review", *options], 1,
        ("REQUIREMENT | INCOMPLETE | BILL-401", "known fault INCONCLUSIVE", "does not compile"), ("known fault DETECTED",))
    source.write_text(AFTER.replace(CORRECT, PARTIAL), encoding="utf-8")
    run("bill-401-partial", java, [*pilot, "check", "HEAD", "--acceptance", review_java,
                                 "--review-plan", plan(JAVA_REVIEW, case)], 1,
        ("Candidate only", "REQUIREMENT | FAIL | BILL-401", "ACCEPTANCE | FAIL", "REVIEW |"), ("EVIDENCE |",))
    assert not (java / JAVA_REVIEW).exists()

    js, review_js = work / "js", work / "review-js"
    write(js, ".gitignore", "node_modules/\n")
    write(js, "package.json", '{"devDependencies":{"jest":"30.2.0"}}\n')
    (js / "node_modules").symlink_to(modules, target_is_directory=True)
    price = "shipping.cjs"
    write(js, price, "module.exports = n => n > 50;\n")
    base(js)
    write(js, price, "module.exports = n => n >= 50;\n")
    write(js, "shipping.test.cjs", "test('threshold', () => expect(require('./shipping.cjs')(50)).toBe(true));\n")
    reviewer = "review.test.cjs"
    review_path = write(review_js, reviewer,
                        "test('at threshold', () => expect(require('./shipping.cjs')(50)).toBe(true));\n"
                        "test('below threshold', () => expect(require('./shipping.cjs')(49)).toBe(false));\n")
    args = ["--acceptance", review_js, "--review-plan", work / "review.json"]
    plan(reviewer, "at threshold", (price, ">= 50", "> 50"), 30_000)
    run("jest-fault-and-budget", js, [*pilot, "check", "HEAD", "--standalone", "--strict-review", *args], 0,
        ("REQUIREMENT | PASS | SHIP-402", "known fault DETECTED", "ms (3 samples)", "EVIDENCE |"))
    plan(reviewer, "below threshold", (price, ">= 50", "> 50"))
    run("jest-unrelated-failure", js, [*full, *args], 1, ("REQUIREMENT | INCOMPLETE", "known fault INCONCLUSIVE"))
    plan(reviewer, "at threshold", (price, ">= 50", ">= 49"))
    run("jest-other-assertion", js, [*full, *args], 1, ("REQUIREMENT | INCOMPLETE", "known fault INCONCLUSIVE"))
    plan(reviewer, "at threshold", (price, ">= 50", "not valid js"))
    run("jest-invalid-fault-code", js, [*full, "--strict-review", *args], 1, ("known fault INCONCLUSIVE",), ("known fault DETECTED",))
    plan(reviewer, "at threshold", (price, ">= 50", ">= 50.0"))
    run("jest-surviving-fault", js, [*full, "--strict-review", *args], 1, ("REQUIREMENT | FAIL", "known fault SURVIVED"))
    plan(reviewer, "at threshold", (price, "missing", "> 50"))
    run("missed-substitution", js, [*pilot, "check", "HEAD", *args], 3,
        ("exactly one literal match",), ("Checking changed tests",))
    plan(reviewer, "missing case")
    run("missing-case", js, [*full, *args], 1, ("ACCEPTANCE | PASS", "REQUIREMENT | INCOMPLETE", "not found"))
    plan(reviewer, "at threshold")
    other = write(review_js, "other.test.cjs", "test('known failure', () => expect(false).toBe(true));\n")
    run("unlisted-acceptance-failure", js, [*full, *args], 1, ("ACCEPTANCE | FAIL | other.test.cjs", "REQUIREMENT | PASS"))
    other.unlink()
    run("unplanned-acceptance", js, [*pilot, "check", "HEAD", "--acceptance", review_js], 0,
        ("ACCEPTANCE | PASS", "EVIDENCE |"), ("REQUIREMENT |", "known fault", "samples"))
    run("full-plan-without-acceptance", js, [*full, *args[2:]], 3, ("needs --acceptance",))
    run("pilot-plan-without-acceptance", js, [*pilot, "check", "HEAD", *args[2:]], 3, ("needs --acceptance",))
    run("pilot-scan-gate", js, [*pilot, "scan", "HEAD", *args], 3, ("Unexpected or incomplete option",))
    for context in ["no-run", "stop-hook", "pr-report", "landed", "since"]:
        run("full-gate-" + context, js, [*full, *args[2:], "--" + context], 3, (), ("REQUIREMENT |", "ACCEPTANCE |"))
    run("full-ci-plan-gate", js, [*full, *args], 3, ("local check",), GITHUB_BASE_REF="main")
    write(js, "docs/mandates/ship.json", json.dumps({"mandate": "v0", "id": "ship", "intent": "Shipping threshold",
          "scope": {"paths": [price, "shipping.test.cjs"]}, "oracle": {"scenarios": ["shipping.test.cjs#threshold"]}}))
    run("unsigned-mandate-gate", js, [*full, *args, "--mandate", "ship"], 1,
        ("AMENDED", "Project tests were not started"), ("REQUIREMENT |", "ACCEPTANCE |"))
    plan(reviewer, "at threshold", (price, ">= 50", "> 50"))
    run("mandate-fault-gate", js, [*full, *args, "--mandate", "ship"], 3,
        ("known faults are unavailable",), ("REQUIREMENT |", "ACCEPTANCE |"))
    link = work / "linked.json"
    link.symlink_to(args[3])
    run("symlink-plan", js, [*pilot, "check", "HEAD", *args[:3], link], 3, ("review plan must not be a symbolic link",))
    directory_link = work / "linked-acceptance"
    directory_link.symlink_to(review_js, target_is_directory=True)
    run("symlink-acceptance", js, [*pilot, "check", "HEAD", "--acceptance", directory_link, *args[2:]],
        3, ("acceptance directory must not be a symbolic link",))
    # A link in a folder above the reviewer's files is their own layout (macOS /tmp, a linked work folder).
    run("link-before-plan-parent", js,
        [*pilot, "check", "HEAD", *args[:3], directory_link / ".." / args[3].name],
        0, ("REQUIREMENT | PASS | SHIP-402", "known fault DETECTED"))
    run("link-before-acceptance-parent", js,
        [*pilot, "check", "HEAD", "--acceptance", directory_link / ".." / review_js.name, *args[2:]],
        0, ("REQUIREMENT | PASS | SHIP-402", "known fault DETECTED"))
    linked_work = work / "linked-work"
    linked_work.symlink_to(work, target_is_directory=True)
    run("linked-work-folder", js,
        [*full, "--strict-review", "--acceptance", linked_work / review_js.name, "--review-plan", linked_work / args[3].name],
        0, ("REQUIREMENT | PASS | SHIP-402", "known fault DETECTED"))
    stray = write(js, "stray.cjs", "module.exports = 50;\n")
    stray.unlink()
    stray.symlink_to(price)
    plan(reviewer, "at threshold", ("stray.cjs", ">= 50", "> 50"))
    run("symlink-source", js, [*pilot, "check", "HEAD", *args], 3, ("must not use symbolic links",))
    run("pilot-help", js, [*pilot, "help"], 0, ("--review-plan FILE", "--acceptance DIR"))
    run("full-help", js, ["java", "-cp", full_classes, "sdlc.Main", "help"], 0, ("--review-plan FILE", "--acceptance DIR"))
    # This marker would appear if preflight started even the changed project test.
    original_test = (js / "shipping.test.cjs").read_text(encoding="utf-8")
    marker = work / "project-started"
    write(js, "shipping.test.cjs", "require('fs').writeFileSync(process.env.REVIEW_MARK, 'started');\n" + original_test)
    outside = write(review_js, "uncovered.test.cjs", "test('extra', () => expect(true).toBe(true));\n")
    plan(reviewer, "at threshold", (price, ">= 50", "> 50"))
    for name, command in (("full", full), ("pilot", [*pilot, "check", "HEAD"])):
        strict = [*command, "--strict-review"]
        run(f"{name}-strict-uncovered", js, [*strict, *args], 3,
            ("every acceptance test file",), ("ACCEPTANCE |",), REVIEW_MARK=str(marker))
        run(f"{name}-strict-no-plan", js, [*strict, "--acceptance", review_js], 3,
            ("needs --acceptance DIR and --review-plan FILE",), REVIEW_MARK=str(marker))
    outside.unlink()
    plan(reviewer, "at threshold")
    run("strict-no-fault", js, [*full, "--strict-review", *args], 3,
        ("requires a known fault",), ("ACCEPTANCE |",), REVIEW_MARK=str(marker))
    run("strict-mandate", js, [*full, "--mandate", "ship", "--strict-review", *args], 3,
        ("known faults are unavailable",), ("ACCEPTANCE |",), REVIEW_MARK=str(marker))
    run("strict-scan", js, [*pilot, "scan", "HEAD", "--strict-review"], 3, ("Unexpected or incomplete option",))
    run("strict-no-run", js, [*full, "--no-run", "--strict-review"], 3, ("require test execution",))
    run("strict-ci", js, [*full, "--strict-review", *args], 3, ("local check",), GITHUB_BASE_REF="main")
    run("strict-value", js, [*full, "--strict-review", "true", *args], 3, ("takes no value",))
    assert not marker.exists()
    write(js, "shipping.test.cjs", original_test)
    assert review_path.is_file() and not (js / reviewer).exists()
    assert source.read_text(encoding="utf-8") == AFTER.replace(CORRECT, PARTIAL)


if __name__ == "__main__":
    classes, jar, jest, evidence = (Path(arg).resolve() for arg in sys.argv[1:])
    with tempfile.TemporaryDirectory(prefix="sdlc-review-plan-") as directory:
        verify(classes, jar, jest, evidence, Path(directory))
