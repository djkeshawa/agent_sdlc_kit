"""`sdlc check` against real Maven, Surefire and JUnit (4 and 5).

    python3 tests/e2e/maven.py BUILD WORKDIR [--show] [--only NAME[,NAME...]] [--part K/N] [--both]

BUILD is a folder of the tool's compiled classes (a copy of a self-test repository's
.agent/.build). WORKDIR is emptied and used for the test repositories and for the tool's
scratch checkouts. `mvn` must be on the PATH and able to fetch from Maven Central once.

Each shape is a small Maven project in a git repository: a base commit, a change in the
working tree, then `sdlc check` in it. What the check prints is compared with what the change
really is. --show prints the whole output of each shape; --only runs only the shapes named. --both
runs each shape a second time with --no-lines and checks that the exit code is the same with and
without the measurement of the lines (it doubles the time, so the verify layer does not ask for it).
"""
import math
import os
import re
import shutil
import struct
import subprocess
import sys
import time
import zlib
from pathlib import Path

RESULTS = []
# the hang shapes made once more, as a run that should end did not end while they ran
AGAIN = []


def check(name, ok, detail=""):
    RESULTS.append((name, bool(ok)))
    print(("PASS " if ok else "FAIL ") + name + ("" if ok or not detail else "\n      " + detail.strip().replace("\n", "\n      ")[:4000]), flush=True)


class Bound:
    """A text with one number of seconds in it that the check measured: the bound of a run alone before the change. The rule
    (Witness.beforeBound) makes it ten times the same run after the change, at least 60 s, at most the --timeout and the time
    left for single runs, so a slow machine prints a larger one. The number must be a whole number from low to high; every
    other character is compared exactly."""

    def __init__(self, before, after, low, high):
        self.pattern = re.compile(re.escape(before) + r"(0|[1-9][0-9]*)" + re.escape(after))
        self.low, self.high, self.text = low, high, "%s<%d to %d>%s" % (before, low, high, after)

    def found(self, body):
        seen = [int(m.group(1)) for m in self.pattern.finditer(body)]
        return bool(seen) and all(self.low <= n <= self.high for n in seen)

    def __repr__(self):
        return repr(self.text)


POM = """<project xmlns="http://maven.apache.org/POM/4.0.0">
  <modelVersion>4.0.0</modelVersion>
  <groupId>demo</groupId><artifactId>demo</artifactId><version>1</version>
  <properties>
    <maven.compiler.release>17</maven.compiler.release>
    <project.build.sourceEncoding>UTF-8</project.build.sourceEncoding>
  </properties>
  <dependencies>
    <dependency><groupId>org.junit.jupiter</groupId><artifactId>junit-jupiter</artifactId><version>5.11.4</version><scope>test</scope></dependency>
    <dependency><groupId>org.junit.vintage</groupId><artifactId>junit-vintage-engine</artifactId><version>5.11.4</version><scope>test</scope></dependency>
    <dependency><groupId>junit</groupId><artifactId>junit</artifactId><version>4.13.2</version><scope>test</scope></dependency>
  </dependencies>
  <build><plugins>
    <plugin><groupId>org.apache.maven.plugins</groupId><artifactId>maven-resources-plugin</artifactId><version>3.3.1</version></plugin>
    <plugin><groupId>org.apache.maven.plugins</groupId><artifactId>maven-compiler-plugin</artifactId><version>3.13.0</version></plugin>
    <plugin><groupId>org.apache.maven.plugins</groupId><artifactId>maven-surefire-plugin</artifactId><version>3.5.2</version>%s</plugin>
  </plugins></build>
</project>
"""

J5 = "package demo;\nimport org.junit.jupiter.api.*;\nimport org.junit.jupiter.params.ParameterizedTest;\nimport org.junit.jupiter.params.provider.ValueSource;\n" \
     "import static org.junit.jupiter.api.Assertions.*;\nimport static org.junit.jupiter.api.Assumptions.*;\n"
MAIN = "src/main/java/demo/Calc.java"
TEST = "src/test/java/demo/CalcTest.java"


def calc(body):
    return "package demo;\npublic class Calc {\n" + body + "}\n"


BROKEN = calc("    public static int half(int n) { return n / 3; }\n    public static String name(String s) { return s.trim(); }\n")
FIXED = calc("    public static int half(int n) { return n / 2; }\n    public static String name(String s) { return s == null ? \"\" : s.trim(); }\n")


def j5(body, cls="CalcTest"):
    return J5 + "class " + cls + " {\n" + body + "}\n"


def class_head(name, sup, flags):
    """A class file as javac writes its head (name, superclass, access flags), with no field, method or attribute."""
    def utf8(text):
        b = text.encode()
        return struct.pack(">BH", 1, len(b)) + b
    pool = utf8(name) + struct.pack(">BH", 7, 1) + utf8(sup) + struct.pack(">BH", 7, 3)
    return struct.pack(">IHHH", 0xCAFEBABE, 0, 61, 5) + pool + struct.pack(">HHHHHHH", flags, 2, 4, 0, 0, 0, 0)


ZERO = "    @Test void zero() { assertEquals(0, Calc.half(0)); }\n"
HALVES = "    @Test void halves() { assertEquals(2, Calc.half(4)); }\n"

# A project with its own build settings: properties, Surefire's configuration, more plugins, and the rest of <build>.
POM2 = """<project xmlns="http://maven.apache.org/POM/4.0.0">
  <modelVersion>4.0.0</modelVersion>
  <groupId>demo</groupId><artifactId>demo</artifactId><version>1</version>
  <properties>
    <maven.compiler.release>17</maven.compiler.release>
    <project.build.sourceEncoding>UTF-8</project.build.sourceEncoding>%(props)s
  </properties>
  <dependencies>
    <dependency><groupId>org.junit.jupiter</groupId><artifactId>junit-jupiter</artifactId><version>5.11.4</version><scope>test</scope></dependency>
  </dependencies>
  <build>%(build)s<plugins>
    <plugin><groupId>org.apache.maven.plugins</groupId><artifactId>maven-resources-plugin</artifactId><version>3.3.1</version></plugin>
    <plugin><groupId>org.apache.maven.plugins</groupId><artifactId>maven-compiler-plugin</artifactId><version>3.13.0</version></plugin>
    <plugin><groupId>org.apache.maven.plugins</groupId><artifactId>maven-surefire-plugin</artifactId><version>3.5.2</version>%(surefire)s</plugin>%(plugins)s
  </plugins></build>
</project>
"""


def pom2(props="", surefire="", plugins="", build=""):
    return POM2 % {"props": props, "surefire": surefire, "plugins": plugins, "build": build}


JACOCO_OWN = "<plugin><groupId>org.jacoco</groupId><artifactId>jacoco-maven-plugin</artifactId><version>0.8.11</version>%s</plugin>"
PREPARE = "<executions><execution><goals><goal>prepare-agent</goal></goals></execution></executions>"
LINES = "Lines of the change that JaCoCo saw its tests run"
NO_RUN = "usual causes are tests that do not run it, a line that ran and threw an exception before JaCoCo recorded it, and code JaCoCo did not watch"
OLD_LINE = "  - whether the tests execute the lines the change touches\n"
NOT_COUNTED = ("the check does not know why for each line; usual causes are comments, blank lines, declarations, a later line "
               "of a statement, code the compiler drops, and code JaCoCo leaves out by its own rules, such as code with an annotation whose name holds Generated")
THROWN = "  JaCoCo records a run of a line at points after its code: a line that ran and threw an exception before such a point is among those it recorded no run of.\n"
TOGETHER = "  The tests of the change ran together: this does not say which test ran which line. A line that ran is not evidence that it is tested.\n"


def rmtree(path):
    """A shape may leave a folder nobody can walk (qe2-undeletable): it is opened again before it is removed."""
    def again(fn, p, _):
        os.chmod(os.path.dirname(p), 0o700)
        if os.path.isdir(p) and not os.path.islink(p):
            os.chmod(p, 0o700)
            shutil.rmtree(p, onerror=again)
        else:
            fn(p)
    shutil.rmtree(path, onerror=again)


# These pairs check different parts of the same report. Keep them in one
# shard and share a run only while every input to the build still matches.
SHARED = {
    "qe-made-abstract-nested-idle": "made-abstract-nested-idle",
    "qe-nested-fails-heir-in-change": "abstract-nested-fails",
    "qe-nested-mid": "abstract-nested-mid",
    "qe-wrapper": "wrapper",
}


class Part:
    """The shapes of part K of N, by their names: it stands where the set of --only stands. A shape and the checks that read it
    go by one name, so they fall in one part. The checks on the hang shapes that name no shape run in part 0."""

    def __init__(self, k, n):
        assert 0 <= k < n, "--part K/N needs 0 <= K < N"
        self.k, self.n = k, n

    def __contains__(self, name):
        return zlib.crc32(SHARED.get(name, name).encode()) % self.n == self.k

    def __iter__(self):
        return iter(["hang"] if self.k == 0 else [])


def main():
    args = [a for a in sys.argv[1:] if not a.startswith("--")]
    show = "--show" in sys.argv
    both = "--both" in sys.argv
    only_arg = sys.argv[sys.argv.index("--only") + 1] if "--only" in sys.argv else None
    if only_arg:
        args.remove(only_arg)
    only = set(only_arg.split(",")) if only_arg else None
    if "--part" in sys.argv:
        # K/N: the shapes whose name falls in part K of N, so that N runs side by side make every shape once
        part_arg = sys.argv[sys.argv.index("--part") + 1]
        args.remove(part_arg)
        only = Part(*(int(x) for x in part_arg.split("/")))
    build, work = Path(args[0]).resolve(), Path(args[1]).resolve()
    if work.exists():
        rmtree(work)
    (work / "tmp").mkdir(parents=True)
    # not the base branch of a pull request build, and no GIT_* of the caller's shell: with a GIT_DIR, git would work in that repository
    env = {k: v for k, v in os.environ.items() if k not in ("SDLC_BASE_BRANCH", "GITHUB_BASE_REF", "CHANGE_TARGET") and not k.upper().startswith("GIT_")}

    def git(d, *a):
        r = subprocess.run(["git", "-c", "user.name=probe", "-c", "user.email=probe@example.com", "-c", "commit.gpgsign=false",
                            "-c", "core.hooksPath=/dev/null", *a], cwd=d, capture_output=True, text=True, env=env)
        assert r.returncode == 0, r.stderr

    def put(d, f, t):
        (d / f).parent.mkdir(parents=True, exist_ok=True)
        if (d / f).is_symlink():
            (d / f).unlink()
        if isinstance(t, bytes):
            (d / f).write_bytes(t)
        else:
            (d / f).write_text(t)

    reports = {}

    def shape(name, base, change, surefire="", runs="1", pom=None, more_env=None, args=(), forced=(), links=None, timeout=None, ignore="target/\nout/\n"):
        """base and change: per file its text (or bytes); None in change deletes the file. Returns None when --only names another shape,
        else the exit code, the report from its tests to the lines of the change (or to Not checked), and the whole output.
        forced: files of base that .gitignore ignores and that are committed all the same; more_env and args: for the check's run.
        links: files of base that are symbolic links, with where each points. ignore: the text of .gitignore."""
        if only and name not in only:
            return None
        project = pom or POM % surefire
        inputs = (base, change, project, runs, more_env, args, forced, links, timeout, ignore)
        source = SHARED.get(name)
        if not both and source in reports and reports[source][0] == inputs:
            if show:
                print("=== %s uses the report of %s" % (name, source), flush=True)
            return reports[source][1]
        d = work / name
        if d.exists():
            shutil.rmtree(d)
        d.mkdir(parents=True)
        (d / "pom.xml").write_text(project)
        (d / ".gitignore").write_text(ignore)
        for f, t in base.items():
            put(d, f, t)
        for f, to in (links or {}).items():
            (d / f).parent.mkdir(parents=True, exist_ok=True)
            os.symlink(to, d / f)
        git(d, "init", "-q", "-b", "main")
        git(d, "add", ".")
        for f in forced:
            git(d, "add", "-f", f)
        git(d, "commit", "-qm", "base")
        for f, t in change.items():
            if t is None:
                (d / f).unlink()
                continue
            put(d, f, t)

        def check_run(*more):
            r = subprocess.run(["java", "-Djava.io.tmpdir=" + str(work / "tmp"), "-cp", str(build), "sdlc.Main", "check", "--base", "main", "--runs", runs]
                               + (["--timeout", str(timeout)] if timeout else []) + [*args, *more],
                               cwd=d, capture_output=True, text=True, env=dict(env, **(more_env or {})), timeout=3600)
            return r.returncode, r.stdout + r.stderr

        code, out = check_run()
        if show:
            print("=== %s (exit %d)\n%s" % (name, code, out), flush=True)
        end = out.find(LINES) if LINES in out else out.find("Not checked")
        if both:
            plain, plain_out = check_run("--no-lines")
            plain_end = plain_out.find("Not checked")
            check("real maven: %s: the exit code is the same with and without the measurement of the lines" % name, plain == code, "exit %d with, %d without" % (code, plain))
            check("real maven: %s: the report before the lines of the change is the same with and without their measurement" % name,
                  end >= 0 and out[:end] == plain_out[:plain_end], "with:\n%s\nwithout:\n%s" % (out, plain_out))
        report = code, out[out.find("Tests this change adds or edits"):end].rstrip(), out
        if name in SHARED.values():
            reports[name] = inputs, report
        return report

    def modules(name, main0, main1, test0, test1):
        """A parent project with one module, core: the test file is in the module, the build starts at the parent."""
        parent = ('<project xmlns="http://maven.apache.org/POM/4.0.0"><modelVersion>4.0.0</modelVersion><groupId>demo</groupId>'
                  '<artifactId>parent</artifactId><version>1</version><packaging>pom</packaging><modules><module>core</module></modules></project>\n')
        return shape(name, {"core/" + MAIN: main0, "core/" + TEST: test0, "core/pom.xml": POM % ""},
                     {"core/" + MAIN: main1, "core/" + TEST: test1}, pom=parent)

    NOT_RUN = ("could not be run", "did not run", "is not available", "gave no result", "timed out", "could not be resolved")

    def said(result, name, code, has=(), lacks=(), ran=True):
        """The check holds when the exit code is the one named, every text of has is there, none of lacks is,
        and (ran) nothing says that Maven did not run: a shape must not pass on a run that never happened."""
        if result is None:
            return
        got, body = result[0], result[1]
        missing = [t for t in has if not (t.found(body) if isinstance(t, Bound) else t in body)]
        present = [t for t in list(lacks) + (list(NOT_RUN) if ran else []) if t in body]
        check("real maven: " + name, (code is None or got == code) and not missing and not present,
              "exit %d, expected %s%s%s\n%s" % (got, "either" if code is None else code, "; missing: %r" % missing if missing else "", "; must not be there: %r" % present if present else "", body))

    FILE = "      src/test/java/demo/CalcTest.java  [Maven Surefire]\n"
    QUIET = ("could not be judged", "from run to run", "not run now", "new test")

    sensitive = shape("sensitive", {MAIN: BROKEN, TEST: j5(ZERO)}, {MAIN: FIXED, TEST: j5(ZERO + HALVES)}, runs="2")
    said(sensitive,
         "a fix with a JUnit 5 test that fails before it and passes after it is sensitive, in 2 of 2 runs", 0,
         ["  1 fails before the change and passes after it, in 2 of 2 runs\n" + FILE + "        halves\n",
          "  1 test that was already in the edited files passes before and after (not counted)"], QUIET)

    if not only or "acceptance" in only:
        suite = work / "reviewer tests"
        external = "src/test/java/demo/ReviewerTest.java"
        put(suite, external, j5('    @Test void nullName() { assertEquals("", Calc.name(null)); }\n', cls="ReviewerTest"))
        partial = FIXED.replace('s == null ? "" : ', '')
        result = shape("acceptance", {MAIN: BROKEN, TEST: j5(ZERO)}, {MAIN: partial, TEST: j5(ZERO + HALVES)}, runs="2",
                       args=("--parallel", "--acceptance", str(suite), "--no-lines"))
        check("real maven: a partial fix has regression evidence but fails a separate reviewer test",
              result[0] == 1 and "in 2 of 2 runs" in result[1] and "ACCEPTANCE | FAIL | " + external in result[2]
              and "nullName" in result[2] and not (work / "acceptance" / external).exists(), result[2])

    said(shape("trivial", {MAIN: BROKEN, TEST: j5(ZERO)}, {MAIN: FIXED, TEST: j5(ZERO + "    @Test void idle() { assertTrue(true); }\n")}),
         "a new test that passes before and after does not test the change, and the check fails", 1,
         ["new test passes before and after, so it does not test the change", "idle"], ["fails before the change and passes after it", "not run now"])

    lost = "the file as it was passed 2 of its tests, and after the change it runs 1: at least 1 test that ran before the change does not run now"
    said(shape("disabled", {MAIN: FIXED, TEST: j5(ZERO + HALVES)}, {TEST: j5(ZERO + "    @Disabled(\"later\")\n" + HALVES)}),
         "a test switched off with @Disabled is a test that ran and does not run now, by its name", 1,
         [lost + " (skipped now under a name that ran before: halves)", "PROBLEM  test switched off: src/test/java/demo/CalcTest.java  @Disabled(\"later\")"])

    said(shape("assumed", {MAIN: FIXED, TEST: j5(ZERO + HALVES)},
               {TEST: j5(ZERO + "    @Test void halves() {\n        assumeTrue(false);\n        assertEquals(2, Calc.half(4));\n    }\n")}),
         "a test switched off with an assumption that never holds is a test that ran and does not run now: the run says it, the lint only notes it", 1,
         [lost + " (skipped now under a name that ran before: halves)", "note     may switch a test off"], ["PROBLEM"])

    said(shape("removed", {MAIN: FIXED, TEST: j5(ZERO + HALVES)}, {TEST: j5(ZERO)}),
         "a test method taken out is a test that ran and does not run now, by its name", 1, [lost + " (no longer reported: halves)"])

    said(shape("file-deleted", {MAIN: FIXED, TEST: j5(ZERO + HALVES)}, {TEST: None}),
         "a test class deleted: its two tests ran and do not run now", 1,
         ["the file passed 2 of its tests before the change and was deleted: at least 2 tests that ran before the change do not run now",
          "PROBLEM  test file deleted: src/test/java/demo/CalcTest.java"])

    rows = "    @ParameterizedTest @ValueSource(ints = {%s}) void even(int n) { assertEquals(n, Calc.half(n) * 2); }\n"
    said(shape("row-added", {MAIN: BROKEN, TEST: j5(rows % "0")}, {MAIN: FIXED, TEST: j5(rows % "0, 4")}),
         "a row added to a parameterized test that fails before the fix is sensitive", 0,
         ["  1 fails before the change and passes after it\n" + FILE + "        even(int)[2]\n"], QUIET)

    said(shape("row-inserted", {MAIN: FIXED, TEST: j5(rows % "0, 4")}, {TEST: j5(rows % "0, 2, 4")}),
         "a row put in among the rows of a parameterized test, passing on both sides, is a new test that does not test the change", 1,
         ["at least 1 new test passes before and after"], ["fails before the change and passes after it", "not run now"])

    j4file = "src/test/java/demo/OldStyleTest.java"
    j4 = "package demo;\nimport org.junit.Test;\nimport static org.junit.Assert.assertEquals;\npublic class OldStyleTest {\n%s}\n"
    z4 = "    @Test public void zero() { assertEquals(0, Calc.half(0)); }\n"
    junit4 = shape("junit4", {MAIN: BROKEN, j4file: j4 % z4}, {MAIN: FIXED, j4file: j4 % (z4 + "    @Test public void halves() { assertEquals(2, Calc.half(4)); }\n")})
    said(junit4,
         "a JUnit 4 test that fails before the fix and passes after it is sensitive", 0,
         ["  1 fails before the change and passes after it\n      " + j4file + "  [Maven Surefire]\n        halves\n"], QUIET)

    p4 = ("package demo;\nimport org.junit.Test;\nimport org.junit.runner.RunWith;\nimport org.junit.runners.Parameterized;\nimport java.util.*;\n"
          "import static org.junit.Assert.assertEquals;\n@RunWith(Parameterized.class)\npublic class OldStyleTest {\n"
          "    @Parameterized.Parameters public static Collection<Object[]> rows() { return Arrays.asList(new Object[][] {%s}); }\n"
          "    private final int n;\n    public OldStyleTest(int n) { this.n = n; }\n    @Test public void even() { assertEquals(n, Calc.half(n) * 2); }\n}\n")
    said(shape("junit4-rows", {MAIN: BROKEN, j4file: p4 % "{0}"}, {MAIN: FIXED, j4file: p4 % "{0}, {4}"}),
         "a row added to a JUnit 4 parameterized test that fails before the fix is sensitive", 0,
         ["  1 fails before the change and passes after it\n      " + j4file + "  [Maven Surefire]\n        even[1]\n"], QUIET)

    nested = ZERO + "    @Nested class Halves {\n        @Test void four() { assertEquals(2, Calc.half(4)); }\n%s    }\n"
    said(shape("nested", {MAIN: BROKEN, TEST: j5(nested % "")}, {MAIN: FIXED, TEST: j5(nested % "        @Test void six() { assertEquals(3, Calc.half(6)); }\n")}),
         "a test added to a nested class: the two tests that fail before the fix are sensitive", 0,
         ["  2 fail before the change and pass after it\n" + FILE + "        four\n        six\n"], QUIET)

    named = ZERO + "    @Test @DisplayName(\"halves a number\") void halves() { assertEquals(2, Calc.half(4)); }\n"
    said(shape("display-name", {MAIN: BROKEN, TEST: j5(ZERO)}, {MAIN: FIXED, TEST: j5(named)}),
         "a test with a display name that fails before the fix is sensitive, under the name Surefire reports", 0,
         ["  1 fails before the change and passes after it\n" + FILE + "        halves\n"], QUIET)

    said(shape("crash-is-the-bug", {MAIN: BROKEN, TEST: j5(ZERO)},
               {MAIN: FIXED, TEST: j5(ZERO + "    @Test void noName() { assertEquals(\"\", Calc.name(null)); }\n")}, runs="2"),
         "a test that throws before the fix (the exception is the bug) and passes after it is counted apart, with the exception, in 2 of 2 runs", 0,
         ["  1 fails before the change by an exception, not by a check, and passes after it, in 2 of 2 runs\n" + FILE
          + "        noName: threw NullPointerException before the change\n",
          "  An exception before the change may come from another cause, such as a broken set-up: look at the exception each such test threw.\n"],
         QUIET + ("fails before the change and passes after it", "A test of code that did not exist"))

    by_name = ZERO + "    @Test void twice() throws Exception {\n        assertEquals(\"4\", String.valueOf(Class.forName(\"demo.Twice\").getMethod(\"of\", int.class).invoke(null, 2)));\n    }\n"
    said(shape("new-api-by-name", {MAIN: FIXED, TEST: j5(ZERO)},
               {"src/main/java/demo/Twice.java": "package demo;\npublic class Twice {\n    public static int of(int n) { return n * 2; }\n}\n", TEST: j5(by_name)}),
         "a test that reaches by name a class that did not exist before the change throws there, could not be judged, and is not counted", 0,
         ["  1 could not be judged\n" + FILE + "        twice: before the change it threw ClassNotFoundException, not an assertion\n",
          "      A test of code that did not exist before the change cannot fail there for the right reason, so it is not counted either way.\n"],
         ["by an exception", "new test passes", "fails before the change and passes after it"])

    said(shape("new-api", {MAIN: FIXED, TEST: j5(ZERO)},
               {MAIN: FIXED[:-2] + "    public static int twice(int n) { return n * 2; }\n}\n",
                TEST: j5(ZERO + "    @Test void twice() { assertEquals(4, Calc.twice(2)); }\n")}),
         "a test of code that did not exist before the change could not be judged, and the check passes", 0,
         ["could not be judged", "twice", "does not compile"], ["fails before the change and passes after it", "new test passes"], ran=False)

    setup = "    @BeforeAll static void ready() { assertEquals(2, Calc.half(4)); }\n"
    said(shape("before-all", {MAIN: BROKEN, TEST: j5(setup + ZERO)}, {MAIN: FIXED, TEST: j5(setup + ZERO + HALVES)}),
         "a class whose set-up fails before the fix: its tests could not be judged, and none is called a new test that proves nothing", 0,
         ["could not be judged"], ["new test passes before and after", "not run now"])

    moved = "package demo.moved;\nimport demo.Calc;\n" + J5.split("\n", 1)[1] + "class CalcTest {\n" + ZERO + HALVES + "}\n"
    said(shape("moved", {MAIN: FIXED, TEST: j5(ZERO + HALVES)}, {TEST: None, "src/test/java/demo/moved/CalcTest.java": moved}),
         "a test class moved to another package with its imports changed is a moved file with the tests it had, and the check passes", 0,
         ["  1 test file moved (not counted)", "moved from src/test/java/demo/CalcTest.java (its lines are the same but for its package and import lines)",
          "it reports as many tests as it had", "  2 tests that were already in the edited or moved files pass before and after (not counted)"],
         ["could not be judged", "new test", "not run now", "PROBLEM"])

    base_class = J5 + "abstract class CalcContract {\n" + ZERO + "%s}\n"
    said(shape("abstract-base", {MAIN: BROKEN, "src/test/java/demo/CalcContract.java": base_class % "", TEST: J5 + "class CalcTest extends CalcContract {}\n"},
               {MAIN: FIXED, "src/test/java/demo/CalcContract.java": base_class % HALVES}),
         "a test added to an abstract base class in a file not named like a test file: the check has no test of it to run, and says so (it is not a pass)", 0,
         ["Tests this change adds or edits\n  none that this version can run.\n"], ["fails before the change and passes after it", "new test passes before and after"], ran=False)

    abstract_shapes(shape, said, QUIET, z4)
    qe_shapes(shape, said)

    rerun = "<configuration><rerunFailingTestsCount>2</rerunFailingTestsCount></configuration>"
    flaky = "    static int calls;\n    @Test void sometimes() { assertTrue(calls++ > 0); }\n"
    said(shape("rerun", {MAIN: BROKEN, TEST: j5(ZERO)}, {MAIN: FIXED, TEST: j5(ZERO + flaky)}, surefire=rerun),
         "a new test that passes only when Surefire runs it again is not a pass: it gave different results", 0,
         ["sometimes"], ["new test passes before and after", "  1 fails before the change and passes after it"])

    wrapper = "#!/bin/sh\nexec mvn \"$@\"\n"
    said(shape("wrapper", {MAIN: BROKEN, TEST: j5(ZERO), "mvnw": wrapper}, {MAIN: FIXED, TEST: j5(ZERO + HALVES)}),
         "a project with a Maven wrapper: the wrapper is used, and the fix's test is sensitive", 0,
         ["  1 fails before the change and passes after it\n" + FILE + "        halves\n"], QUIET)

    reactor = modules("modules", BROKEN, FIXED, j5(ZERO), j5(ZERO + HALVES))
    said(reactor,
         "a test in a module of a multi-module build is run through the build's root, and is sensitive", 0,
         ["  1 fails before the change and passes after it\n      core/src/test/java/demo/CalcTest.java  [Maven Surefire]\n        halves\n"], QUIET)

    def pace(name):
        """The seconds one single run takes on this machine now, made as the check makes one: `mvn -v`, then Maven on one test method of a
        project that was built before; the longer of two. None when --only names other shapes than this one."""
        if only and name not in only:
            return None
        d = work / "pace"
        if not d.exists():
            d.mkdir()
            (d / "pom.xml").write_text(POM % "")
            for f, t in {MAIN: FIXED, TEST: j5(ZERO)}.items():
                (d / f).parent.mkdir(parents=True, exist_ok=True)
                (d / f).write_text(t)
            subprocess.run(["mvn", "-B", "-q", "-ntp", "test"], cwd=d, capture_output=True, env=env, timeout=1800)
        took = 0.0
        for _ in range(2):
            start = time.monotonic()
            subprocess.run(["mvn", "-v"], cwd=d, capture_output=True, env=env, timeout=1800)
            r = subprocess.run(["mvn", "-B", "-q", "-ntp", "-Dtest=demo.CalcTest#zero", "-Dsurefire.failIfNoSpecifiedTests=false", "-DfailIfNoTests=false", "test"],
                               cwd=d, capture_output=True, text=True, env=env, timeout=1800)
            took = max(took, time.monotonic() - start)
            assert r.returncode == 0, "a single run of a passing test failed: " + r.stdout + r.stderr
        return took

    hangs(shape, said, pace)
    label = os.environ.get("SDLC_VERIFY_LABEL", "")
    if label and (not only or any(n.startswith("hang") for n in only)):
        alive = containers(label)
        check("real maven: no container of this run is alive after the runs the check stopped at their time bound", label and not alive,
              "no label of this run's containers was given" if not label else "still running: " + " ".join(alive))
    # The changed lines of code the change's tests ran: one more run of the module with JaCoCo, after the verdicts.
    def lines(result, name, code, has=(), section=True, old=False, lacks=(), one_of=()):
        """section: the part on the lines of the change is printed; old: Not checked keeps the line that the lines were not looked at.
        has, lacks and one_of (at least one of them) are read in the whole output."""
        if result is None:
            return
        got, out = result[0], result[2]
        missing = [t for t in has if t not in out] + ([" or ".join(one_of)] if one_of and not any(t in out for t in one_of) else [])
        present = [t for t in lacks if t in out]
        nc = out[out.find("\nNot checked\n"):]
        ok = (code is None or got == code) and not missing and not present and section in (None, LINES in out) and old in (None, OLD_LINE in nc)
        check("real maven, lines: " + name, ok, "exit %s, expected %s; section %s, expected %s; old line %s, expected %s%s%s\n%s"
              % (got, code, LINES in out, section, OLD_LINE in nc, old, "; missing: %r" % missing if missing else "",
                 "; must not be there: %r" % present if present else "", out[out.find("Integrity"):]))

    def unmeasured(why):
        return OLD_LINE + "  - the changed lines of Java files in the Maven module at the root of the repository: not measured: " + why

    lines(sensitive, "a JUnit 5 fix: of its two changed lines its tests ran the one they call, and the other is named", 0,
          [LINES + "\n  JaCoCo recorded a run of 1 of the 2 changed lines it lists, in 1 file\n      src/main/java/demo/Calc.java: JaCoCo recorded no run of line 4\n" + THROWN + TOGETHER])
    lines(junit4, "a JUnit 4 fix is measured as a JUnit 5 one", 0, [LINES + "\n  JaCoCo recorded a run of 1 of the 2 changed lines it lists, in 1 file\n      src/main/java/demo/Calc.java: JaCoCo recorded no run of line 4\n"])
    lines(reactor, "a module of a reactor, its tests and lines in it: measured through the build's root (-pl, -am)", 0,
          [LINES + "\n  JaCoCo recorded a run of 1 of the 2 changed lines it lists, in 1 file\n      core/src/main/java/demo/Calc.java: JaCoCo recorded no run of line 4\n"])

    calc = ("package demo;\npublic class Calc {\n"
            "    public static int half(int n) { return n / 2; }\n"
            "    public static String name(String s) { return s == null ? \"\" : s.trim(); }\n"
            "    // halves without a remainder\n"
            "    static final class Inner {\n"
            "        int one() { return 1; }\n"
            "    }\n"
            "    static java.util.function.IntUnaryOperator op() {\n"
            "        return n ->\n"
            "            n + 1;\n"
            "    }\n"
            "}\n")
    other0 = "package demo.other;\npublic class Calc {\n    public static int twice(int n) { return n * 3; }\n}\n"
    added = "package demo;\npublic class Added {\n    public int three() { return 3; }\n}\n"
    uses = ZERO + HALVES + ("    @Test void inner() { assertEquals(1, new Calc.Inner().one()); }\n"
                            "    @Test void lambda() { assertEquals(2, Calc.op().applyAsInt(1)); }\n"
                            "    @Test void added() { assertEquals(3, new Added().three()); }\n")
    lines(shape("lines", {MAIN: BROKEN, "src/main/java/demo/other/Calc.java": other0, "src/main/java/demo/Gone.java": "package demo;\nclass Gone {}\n", TEST: j5(ZERO)},
                {MAIN: calc, "src/main/java/demo/other/Calc.java": other0.replace("n * 3", "n * 2"), "src/main/java/demo/Gone.java": None,
                 "src/main/java/demo/Added.java": added, TEST: j5(uses)}),
          "an inner class, a lambda and an added file are counted, a comment and a removed file are not, and a class of the same name in another package is another file",
          0, [LINES + "\n  JaCoCo recorded a run of 7 of the 8 changed lines it lists, in 2 files\n      src/main/java/demo/Calc.java: JaCoCo recorded no run of line 4\n"
              "  6 more changed lines are not in JaCoCo's list of lines with code (" + NOT_COUNTED + ").\n" + THROWN + TOGETHER,
              OLD_LINE + "  - the changed lines of Java files in the Maven module at the root of the repository (src/main/java/demo/other/Calc.java): not measured: "
              "JaCoCo recorded no run of any line of it (it lists 1 of its changed lines), and the check cannot tell why (" + NO_RUN + ")\n"],
          lacks=["Gone.java", "Added.java: JaCoCo saw"], old=True)

    lines(shape("lines-comment", {MAIN: FIXED, TEST: j5(ZERO)}, {MAIN: FIXED.replace("public class Calc {\n", "public class Calc {\n    // halves\n"), TEST: j5(ZERO + HALVES)}),
          "a change whose only changed line of code is a comment: nothing measured about it, the old line stays, with why", 1,
          [OLD_LINE + "  - the changed lines of Java files in the Maven module at the root of the repository (src/main/java/demo/Calc.java): not measured: "
           "none of its 1 changed line is in JaCoCo's list of lines with code (" + NOT_COUNTED + ")\n"], section=False, old=True)

    lines(shape("lines-no-test", {MAIN: BROKEN, TEST: j5(ZERO)}, {MAIN: FIXED}),
          "a change with no test file: nothing is measured, the old line stays", 0, section=False, old=True)

    lines(shape("lines-failing", {MAIN: BROKEN, TEST: j5(ZERO)}, {MAIN: FIXED, TEST: j5(ZERO + "    @Test void wrong() { assertEquals(3, Calc.half(4)); }\n")}),
          "a change whose test fails after it: the lines its tests ran are measured all the same, and the check still fails", 1,
          [LINES + "\n  JaCoCo recorded a run of 1 of the 2 changed lines it lists, in 1 file\n", "1 fails after the change"])

    fix = ({MAIN: BROKEN, TEST: j5(ZERO)}, {MAIN: FIXED, TEST: j5(ZERO + HALVES)})
    measured = LINES + "\n  JaCoCo recorded a run of 1 of the 2 changed lines it lists, in 1 file\n"
    no_data = ("JaCoCo's agent wrote no data: Maven's log names test classes that Surefire ran, so the tests may have run without it (Surefire's argLine set without @{argLine}, "
               "or forkCount 0), or the build's own JaCoCo settings skip it or write its data elsewhere\n")
    no_report = ("JaCoCo's report read the check's data and wrote no XML report at target/site/jacoco/jacoco.xml: "
                 "the build's report settings leave XML out or write it to another folder\n")
    jacoco_skip = "JaCoCo's agent wrote no data: Maven's log of the module says JaCoCo was skipped (Skipping JaCoCo execution because property jacoco.skip is set.)\n"
    own_agent = "the build sets JaCoCo's agent itself (%s) and can leave classes or runs out of the watch\n"
    for name, what, pom, has, section in [
            ("argline-own", "Surefire's own argLine without @{argLine}: the agent is not in the tests' JVM, said so",
             pom2(surefire="<configuration><argLine>-Xmx256m</argLine></configuration>"), [unmeasured(no_data)], False),
            ("argline-late", "Surefire's argLine with @{argLine}: measured", pom2(props="<argLine></argLine>", surefire="<configuration><argLine>@{argLine} -Xmx256m</argLine></configuration>"),
             [measured], True),
            ("fork-0", "Surefire forkCount 0: the tests run in Maven's JVM, without the agent, said so", pom2(surefire="<configuration><forkCount>0</forkCount></configuration>"),
             [unmeasured(no_data)], False),
            ("reuse-forks-false", "Surefire reuseForks false: measured", pom2(surefire="<configuration><forkCount>2</forkCount><reuseForks>false</reuseForks></configuration>"),
             [measured], True),
            ("jacoco-own", "the build's own JaCoCo of another version, with its agent: the build's version is used, measured", pom2(plugins=JACOCO_OWN % PREPARE), [measured], True),
            ("jacoco-destfile", "the build's own JaCoCo writes its data to a file of its own: said so",
             pom2(plugins=JACOCO_OWN % ("<configuration><destFile>${project.build.directory}/own.exec</destFile></configuration>" + PREPARE)),
             [unmeasured("the build's JaCoCo agent writes its data to another file ("), "/target/own.exec)\n"], False),
            ("jacoco-skip", "the build's own JaCoCo with skip: said so", pom2(plugins=JACOCO_OWN % "<configuration><skip>true</skip></configuration>"), [unmeasured(jacoco_skip)], False),
            ("jacoco-skip-property", "a build that sets jacoco.skip: said so", pom2(props="<jacoco.skip>true</jacoco.skip>"), [unmeasured(jacoco_skip)], False),
            ("build-directory", "a build directory that is not target: said so", pom2(build="<directory>out</directory>"), [unmeasured(no_report)], False),
            ("report-directory", "a JaCoCo report folder that is not the default: said so",
             pom2(plugins=JACOCO_OWN % "<configuration><outputDirectory>${project.build.directory}/cov</outputDirectory></configuration>"), [unmeasured(no_report)], False)]:
        result = shape("lines-" + name, fix[0], fix[1], pom=pom)
        lines(result, what, 0 if result is None or name != "build-directory" else result[0], has, section=section, old=not section)

    # a changed class the change's tests never load: nothing of it is seen to run, which cannot be told from a class left out of the watch
    unseen = ("(src/main/java/demo/Calc.java): not measured: JaCoCo recorded no run of any line of it (it lists 2 of its changed lines), "
              "and the check cannot tell why (" + NO_RUN + ")\n")
    root_unseen = OLD_LINE + "  - the changed lines of Java files in the Maven module at the root of the repository " + unseen
    other_test = J5 + "class OtherTest {\n    @Test void other() { assertEquals(1, Other.one()); }\n}\n"
    other = "package demo;\npublic class Other {\n    public static int one() { return 1; }\n}\n"
    lines(shape("lines-never-run", {MAIN: BROKEN, "src/main/java/demo/Other.java": other, TEST: j5(ZERO)},
                {MAIN: FIXED, "src/test/java/demo/OtherTest.java": other_test}),
          "a changed class the change's tests never run: nothing of it seen to run, so not counted, said with both causes", 1,
          [root_unseen], section=False, old=True, lacks=["0 of 2 lines of code"])
    # the build's own agent leaves a class out (execution-level excludes), a second changed class runs: that one is counted, the other named
    other2 = "package demo;\npublic class Other {\n    public static int one() { return %d; }\n}\n"
    both_tests = J5 + "class CalcTest {\n" + ZERO + HALVES + "    @Test void other() { assertEquals(2, Other.one()); }\n}\n"
    two_classes = ({MAIN: BROKEN, "src/main/java/demo/Other.java": other2 % 1, TEST: j5(ZERO)}, {MAIN: FIXED, "src/main/java/demo/Other.java": other2 % 2, TEST: both_tests})
    agent_excl = ("<executions><execution><goals><goal>prepare-agent</goal></goals><configuration><excludes><exclude>demo/Calc*</exclude></excludes>"
                  "</configuration></execution></executions>")
    lines(shape("lines-excludes-execution", two_classes[0], two_classes[1], pom=pom2(plugins=JACOCO_OWN % agent_excl)),
          "the build's own agent with excludes, beside a changed class that runs: the module is not measured, the reason names excludes", 0,
          [unmeasured(own_agent % "excludes")], section=False, old=True)
    # the control: the plugin does not read a property jacoco.excludes, so the class is watched and counted as it ran
    lines(shape("lines-excludes-property", two_classes[0], two_classes[1], pom=pom2(props="<jacoco.excludes>demo/Calc*</jacoco.excludes>")),
          "a property jacoco.excludes, which the plugin does not read: both classes are watched and counted", 0,
          [LINES + "\n  JaCoCo recorded a run of 2 of the 3 changed lines it lists, in 2 files\n      src/main/java/demo/Calc.java: JaCoCo recorded no run of line 4\n"], lacks=["nothing of it run"])
    # jacoco.append false as a property, one test JVM per test class: the check's -Djacoco.append=true keeps the data of both
    name_test2 = J5 + "class NameTest {\n    @Test void name() { assertEquals(\"a\", Calc.name(\" a \")); }\n}\n"
    lines(shape("lines-append-property", {MAIN: BROKEN, TEST: j5(ZERO)}, {MAIN: FIXED, TEST: j5(ZERO + HALVES), "src/test/java/demo/NameTest.java": name_test2},
                pom=pom2(props="<jacoco.append>false</jacoco.append>", surefire="<configuration><forkCount>1</forkCount><reuseForks>false</reuseForks></configuration>")),
          "jacoco.append false as a property, a JVM per test class: the lines both test classes ran are counted", None, [LINES + "\n  JaCoCo recorded a run of 2 of the 2 changed lines it lists, in 1 file\n"])
    # Maven's log in colour (-Dstyle.color=always), and the build's report reading a committed data file of its own: never read as the check's
    exec_header = bytes([0x01, 0xC0, 0xC0, 0x10, 0x07])  # a JaCoCo data file with its header only
    color = {".mvn/maven.config": "-Dstyle.color=always\n"}
    lines(shape("lines-color-datafile", dict(fix[0], **color, **{"stale.exec": exec_header}), fix[1],
                pom=pom2(plugins=JACOCO_OWN.replace("0.8.11", "0.8.16") % "<configuration><dataFile>${project.basedir}/stale.exec</dataFile></configuration>")),
          "Maven's log in colour, the build's report reads a committed data file: not measured, the reason names the file", 0,
          [unmeasured("the build's report reads another data file ("), "/stale.exec)\n"], section=False, old=True)
    lines(shape("lines-color", dict(fix[0], **color), fix[1]), "Maven's log in colour: read as any other, measured", 0, [measured + "      src/main/java/demo/Calc.java: JaCoCo recorded no run of line 4\n"])
    # skipTests in a profile is not taken for the build's skip
    lines(shape("lines-fork-0-profile-skip", fix[0], fix[1],
                pom=pom2(surefire="<configuration><forkCount>0</forkCount></configuration>").replace(
                    "</properties>", "</properties><profiles><profile><id>off</id><properties><skipTests>true</skipTests></properties></profile></profiles>")),
          "forkCount 0 beside a skipTests in a profile that is off: the general reason, not the skip", 0, [unmeasured(no_data)], section=False, old=True,
          lacks=["the build skips its tests ("])
    # -DskipTests=false is no skip
    lines(shape("lines-fork-0-skip-false", dict(fix[0], **{".mvn/maven.config": "-DskipTests=false\n"}), fix[1],
                pom=pom2(surefire="<configuration><forkCount>0</forkCount></configuration>")),
          "forkCount 0 with -DskipTests=false in .mvn/maven.config: the general reason, not the skip", 0, [unmeasured(no_data)], section=False, old=True,
          lacks=["the build skips its tests ("])

    parent = ('<project xmlns="http://maven.apache.org/POM/4.0.0"><modelVersion>4.0.0</modelVersion><groupId>demo</groupId><artifactId>parent</artifactId>'
              '<version>1</version><packaging>pom</packaging><modules><module>core</module><module>util</module></modules></project>\n')
    util = "package demo;\npublic class Util {\n    public static int one() { return %d; }\n}\n"
    lines(shape("lines-other-module", {"core/" + MAIN: BROKEN, "core/" + TEST: j5(ZERO), "core/pom.xml": POM % "", "util/" + "src/main/java/demo/Util.java": util % 1,
                                       "util/pom.xml": POM.replace("<artifactId>demo</artifactId>", "<artifactId>util</artifactId>") % ""},
                {"core/" + MAIN: FIXED, "core/" + TEST: j5(ZERO + HALVES), "util/src/main/java/demo/Util.java": util % 2}, pom=parent),
          "lines in a module without the change's tests: that module is said as not measured, the module with its tests is measured", 0,
          [LINES + "\n  JaCoCo recorded a run of 1 of the 2 changed lines it lists, in 1 file\n      core/src/main/java/demo/Calc.java: JaCoCo recorded no run of line 4\n",
           OLD_LINE + "  - the changed lines of Java files in the Maven module util: not measured: the lines are in another module than the tests\n"], old=True)

    # ---- QE round 1 of chunk 1.11a: build settings and layouts the builder's shapes do not cover ----
    def pom3(compiler="", **kw):
        """pom2 with a configuration for the compiler plugin."""
        return pom2(**kw).replace('<artifactId>maven-compiler-plugin</artifactId><version>3.13.0</version></plugin>',
                                  '<artifactId>maven-compiler-plugin</artifactId><version>3.13.0</version>%s</plugin>' % compiler)

    QE = {}

    def qe(name, base, change, **kw):
        r = shape("qe-" + name, base, change, **kw)
        QE[name] = r
        return r

    js0, js1 = "function a() { return 1; }\n", "function a() { return 2; }\n"
    qe("js", dict(fix[0], **{"src/main/resources/static/app.js": js0}), dict(fix[1], **{"src/main/resources/static/app.js": js1}))
    probe = "package demo.test;\npublic class Probe {\n    public static int p() { return 7; }\n}\n"
    qe("pkg-test", fix[0], dict(fix[1], **{"src/main/java/demo/test/Probe.java": probe}))
    qe("jacoco-excludes", fix[0], fix[1],
       pom=pom2(plugins=JACOCO_OWN % ("<configuration><excludes><exclude>demo/Calc*</exclude></excludes></configuration>" + PREPARE)))
    qe("g-none", fix[0], fix[1], pom=pom3(compiler="<configuration><debug>false</debug></configuration>"))
    qe("debuglevel", fix[0], fix[1], pom=pom3(compiler="<configuration><debuglevel>source,vars</debuglevel></configuration>"))
    util = "package demo;\npublic class Util {\n    public static int u() { return 5; }\n}\n"
    qe("moved", dict(fix[0], **{"src/main/java/demo/Util.java": util}), dict(fix[1], **{"src/main/java/demo/Util.java": None, "src/main/java/demo/sub/Util.java": util}))
    qe("plugin-missing", fix[0], fix[1],
       pom=pom2(build="<pluginManagement><plugins><plugin><groupId>org.jacoco</groupId><artifactId>jacoco-maven-plugin</artifactId><version>0.0.1-qe</version></plugin></plugins></pluginManagement>"))
    qe("maven-config-skip", dict(fix[0], **{".mvn/maven.config": "-DskipTests\n"}), fix[1])
    qe("groups", fix[0], fix[1], pom=pom2(surefire="<configuration><groups>fast</groups></configuration>"))
    qe("pm-only-0811", fix[0], fix[1],
       pom=pom2(build="<pluginManagement><plugins><plugin><groupId>org.jacoco</groupId><artifactId>jacoco-maven-plugin</artifactId><version>0.8.11</version></plugin></plugins></pluginManagement>"))
    sib_parent = ('<project xmlns="http://maven.apache.org/POM/4.0.0"><modelVersion>4.0.0</modelVersion><groupId>demo</groupId><artifactId>corp</artifactId><version>1</version>'
                  '<packaging>pom</packaging><build><plugins>' + JACOCO_OWN % PREPARE + '</plugins></build></project>\n')
    app_pom = pom2().replace("<artifactId>demo</artifactId><version>1</version>",
                             "<parent><groupId>demo</groupId><artifactId>corp</artifactId><version>1</version><relativePath>../corp/pom.xml</relativePath></parent><artifactId>app</artifactId>")
    agg = ('<project xmlns="http://maven.apache.org/POM/4.0.0"><modelVersion>4.0.0</modelVersion><groupId>demo</groupId><artifactId>agg</artifactId><version>1</version>'
           '<packaging>pom</packaging><modules><module>corp</module><module>app</module></modules></project>\n')
    qe("parent-sibling", {"corp/pom.xml": sib_parent, "app/pom.xml": app_pom, "app/" + MAIN: BROKEN, "app/" + TEST: j5(ZERO)},
       {"app/" + MAIN: FIXED, "app/" + TEST: j5(ZERO + HALVES)}, pom=agg)
    multi0 = ("package demo;\npublic class Calc {\n    public static int half(int n) {\n        return n\n            / 3;\n    }\n"
              "    public static String name(String s) { return s.trim(); }\n}\n")
    qe("multiline", {MAIN: multi0, TEST: j5(ZERO)}, {MAIN: multi0.replace("/ 3", "/ 2"), TEST: j5(ZERO + HALVES)})
    qe("old-surefire", fix[0], fix[1], pom=pom2().replace("<version>3.5.2</version>", "<version>2.12.4</version>"))
    two_util = "package demo;\npublic class Util {\n    public static int one() { return %d; }\n    public static int two() { return 2; }\n}\n"
    two_test = J5 + "class UtilTest {\n    @Test void one() { assertEquals(%d, Util.one()); }\n}\n"
    parent2 = ('<project xmlns="http://maven.apache.org/POM/4.0.0"><modelVersion>4.0.0</modelVersion><groupId>demo</groupId><artifactId>parent</artifactId>'
               '<version>1</version><packaging>pom</packaging><modules><module>core</module><module>util</module></modules></project>\n')
    qe("two-modules", {"core/" + MAIN: BROKEN, "core/" + TEST: j5(ZERO), "core/pom.xml": POM % "", "util/src/main/java/demo/Util.java": two_util % 1,
                       "util/src/test/java/demo/UtilTest.java": two_test % 1, "util/pom.xml": POM.replace("<artifactId>demo</artifactId>", "<artifactId>util</artifactId>") % ""},
       {"core/" + MAIN: FIXED, "core/" + TEST: j5(ZERO + HALVES), "util/src/main/java/demo/Util.java": two_util % 3, "util/src/test/java/demo/UtilTest.java": two_test % 3}, pom=parent2)

    shapes1 = ("package demo;\nimport java.util.function.IntSupplier;\npublic class Shapes {\n    static int seed;\n    static {\n        seed = 3;\n    }\n"
               "    @Deprecated\n    public static int twice(int n) {\n        return n\n            * 2;\n    }\n"
               "    public static int anon() {\n        IntSupplier s = new IntSupplier() {\n            public int getAsInt() { return 4; }\n        };\n        return s.getAsInt();\n    }\n"
               "    public static int local() {\n        class L { int v() { return 5; } }\n        return new L().v();\n    }\n"
               "    public static int never() {\n        return 6;\n    }\n"
               "    record P(int x) { int dbl() { return x * 2; } }\n    enum E { A, B; int o() { return ordinal(); } }\n    interface I { default int d() { return 7; } }\n}\n"
               "class Second {\n    static int s() { return 8; }\n}\n")
    odd = "package demo;\nclass Odd {\n    static int o() { return 9; }\n}\n"
    uses2 = ZERO + HALVES + ("    @Test void shapes() {\n        assertEquals(4, Shapes.twice(2)); assertEquals(4, Shapes.anon()); assertEquals(5, Shapes.local());\n"
                             "        assertEquals(4, new Shapes.P(2).dbl()); assertEquals(1, Shapes.E.B.o()); assertEquals(7, new Shapes.I() {}.d());\n"
                             "        assertEquals(8, Second.s()); assertEquals(9, Odd.o());\n    }\n")
    qe("constructs", {MAIN: BROKEN, "src/main/java/demo/Shapes.java": "package demo;\npublic class Shapes {\n}\n", TEST: j5(ZERO)},
       {MAIN: FIXED, "src/main/java/demo/Shapes.java": shapes1, "src/main/java/demo/odd/Odd.java": odd, TEST: j5(uses2)})
    qe("diff-opts", fix[0], fix[1], more_env={"GIT_DIFF_OPTS": "--unified=3"})
    stale = ('<?xml version="1.0" encoding="UTF-8" standalone="yes"?><!DOCTYPE report PUBLIC "-//JACOCO//DTD Report 1.1//EN" "report.dtd">'
             '<report name="stale"><package name="demo"><sourcefile name="Calc.java"><line nr="3" mi="0" ci="5" mb="0" cb="0"/>'
             '<line nr="4" mi="0" ci="5" mb="0" cb="0"/></sourcefile></package></report>')
    qe("stale-report", dict(fix[0], **{"target/site/jacoco/jacoco.xml": stale}), fix[1], pom=pom2(build="<directory>out</directory>"),
       forced=["target/site/jacoco/jacoco.xml"])
    lombok_dep = "<dependency><groupId>org.projectlombok</groupId><artifactId>lombok</artifactId><version>1.18.36</version><scope>provided</scope></dependency>"
    lomb0 = "package demo;\npublic class Box {\n    @lombok.Getter\n    private int size = 1;\n    public int twice() { return size * 2; }\n}\n"
    lomb1 = "package demo;\npublic class Box {\n    @lombok.Getter\n    private int size = 3;\n    public int twice() { return size * 2; }\n    public int thrice() { return size * 3; }\n}\n"
    btest = J5 + "class BoxTest {\n    @Test void size() { assertEquals(%d, new Box().getSize()); }\n}\n"
    qe("lombok", {"src/main/java/demo/Box.java": lomb0, "src/test/java/demo/BoxTest.java": btest % 1},
       {"src/main/java/demo/Box.java": lomb1, "src/test/java/demo/BoxTest.java": btest % 3},
       pom=pom2().replace("<dependencies>", "<dependencies>" + lombok_dep))
    rule = ("<executions><execution><id>a</id><goals><goal>prepare-agent</goal></goals></execution><execution><id>c</id><phase>test</phase><goals><goal>check</goal></goals>"
            "<configuration><rules><rule><element>BUNDLE</element><limits><limit><counter>LINE</counter><value>COVEREDRATIO</value><minimum>1.0</minimum></limit></limits>"
            "</rule></rules></configuration></execution></executions>")
    qe("check-rule", fix[0], fix[1], pom=pom2(plugins=JACOCO_OWN % rule))
    agg_a = ('<project xmlns="http://maven.apache.org/POM/4.0.0"><modelVersion>4.0.0</modelVersion><groupId>demo</groupId><artifactId>%s</artifactId><version>1</version>'
             '<packaging>pom</packaging><modules><module>%s</module></modules></project>\n')
    qe("nested-reactor", {"a/pom.xml": agg_a % ("a", "core"), "a/core/pom.xml": POM % "", "a/core/" + MAIN: BROKEN, "a/core/" + TEST: j5(ZERO)},
       {"a/core/" + MAIN: FIXED, "a/core/" + TEST: j5(ZERO + HALVES)}, pom=agg_a % ("root", "a"))
    qe("blank-module", {"my core/pom.xml": POM % "", "my core/" + MAIN: BROKEN, "my core/" + TEST: j5(ZERO)},
       {"my core/" + MAIN: FIXED, "my core/" + TEST: j5(ZERO + HALVES)}, pom=agg_a % ("root", "my core"))
    qe("wrapper", dict(fix[0], **{"mvnw": "#!/bin/sh\nexec mvn \"$@\"\n"}), fix[1])
    corp_root = ('<project xmlns="http://maven.apache.org/POM/4.0.0"><modelVersion>4.0.0</modelVersion><groupId>demo</groupId><artifactId>parent</artifactId><version>1</version>'
                 '<packaging>pom</packaging><modules><module>core</module></modules><build><plugins>' + JACOCO_OWN % PREPARE + '</plugins></build></project>\n')
    core_child = pom2().replace("<artifactId>demo</artifactId><version>1</version>",
                                "<parent><groupId>demo</groupId><artifactId>parent</artifactId><version>1</version></parent><artifactId>core</artifactId>")
    qe("jacoco-parent", {"core/pom.xml": core_child, "core/" + MAIN: BROKEN, "core/" + TEST: j5(ZERO)}, {"core/" + MAIN: FIXED, "core/" + TEST: j5(ZERO + HALVES)}, pom=corp_root)

    # What is true for each. The ones marked FINDING fail on 0ba4469.
    calc4 = "      src/main/java/demo/Calc.java: JaCoCo recorded no run of line 4\n"
    nm = "not measured: "
    def q(n, *a, **k):
        return lines(QE.get(n), "QE " + n + ": " + a[0], 0, *a[1:], **k)
    q("js", "FINDING: a JavaScript file of a Maven module that the change edits is said as not measured, and the old line stays", [measured, "app.js"], old=True)
    q("pkg-test", "FINDING: production Java in a package named test is counted or said as not measured", ["src/main/java/demo/test/Probe.java"], old=None)
    q("jacoco-excludes", "FINDING: a file the build's JaCoCo excludes is not said to hold no code; it is not measured, said so", [nm + own_agent % "excludes"], section=False, old=True,
      lacks=["no changed line of the 1 file holds code"])
    q("debuglevel", "FINDING: classes compiled without line numbers are not said to hold no code; not measured, said so",
      [OLD_LINE + "  - the changed lines of Java files in the Maven module at the root of the repository (src/main/java/demo/Calc.java): not measured: "
       "JaCoCo's report lists it without line numbers\n"], section=False, old=True,
      lacks=["no changed line of the 1 file holds code", "in JaCoCo's list of lines with code"])
    q("moved", "FINDING: a file only moved adds no changed lines", [measured + calc4], lacks=["Util.java"])
    # Maven says "was not found in" where it has the miss cached, and "Could not find artifact" where it asks Central
    q("plugin-missing", "a JaCoCo plugin Maven cannot get: not measured, said so", [nm + "Maven could not get the JaCoCo plugin org.jacoco:jacoco-maven-plugin:jar:0.0.1-qe ("],
      section=False, old=True, one_of=["(org.jacoco:jacoco-maven-plugin:jar:0.0.1-qe was not found in ", "(Could not find artifact org.jacoco:jacoco-maven-plugin:jar:0.0.1-qe in "])
    q("maven-config-skip", "-DskipTests in .mvn/maven.config: not measured, said so", [nm + "JaCoCo's agent wrote no data: the build skips its tests (-DskipTests in .mvn/maven.config)"], section=False, old=True)
    no_class = unmeasured("Maven's log of the module names no test class that Surefire ran, so the check cannot tell which tests ran the lines\n")
    q("groups", "Surefire groups that leave the change's tests out: no test class run, not measured, said so", [no_class], section=False, old=True)
    q("pm-only-0811", "JaCoCo of another version in pluginManagement only: that version is used, measured", [measured + calc4])
    q("parent-sibling", "a parent pom beside the module that adds its own JaCoCo agent: not measured, said so", [nm + "two JaCoCo agents ran in one test JVM, the check's and one more, and JaCoCo cannot run twice there"], section=False, old=True)
    q("multiline", "FINDING: a changed second line of a statement is not called a comment, a blank line or a declaration; nothing was measured of it, the old line stays",
      [nm + "none of its 1 changed line is in JaCoCo's list of lines with code (" + NOT_COUNTED + ")"], section=False, old=True,
      lacks=["(comments, blank lines, declarations)"])
    q("old-surefire", "Surefire 2.12.4, which runs no JUnit 5 test: no test class run, not measured, said so", [no_class], section=False, old=True)
    q("two-modules", "tests and lines in two modules: both are measured, one run each, and each says the other module's test files were not run in it",
      [LINES + "\n  JaCoCo recorded a run of 2 of the 3 changed lines it lists, in 2 files\n      core/src/main/java/demo/Calc.java: JaCoCo recorded no run of line 4\n",
       "  - the changed lines of Java files in the Maven module core: whether the change's test file (util/src/test/java/demo/UtilTest.java) in another module runs them"], old=True)
    q("constructs", "static block, anonymous, local and second top-level class, record, enum, default method, a file whose folder is not its package: "
      "the numbers of a JaCoCo report made by hand", [LINES + "\n  JaCoCo recorded a run of 14 of the 18 changed lines it lists, in 3 files\n" + calc4 + "      src/main/java/demo/Shapes.java: JaCoCo recorded no run of lines 24, 30\n"
                                                      "      src/main/java/demo/odd/Odd.java: JaCoCo recorded no run of line 2\n"])
    q("diff-opts", "FINDING: GIT_DIFF_OPTS in the caller's shell does not add unchanged lines", [measured + calc4])
    q("stale-report", "a JaCoCo report committed at target/site/jacoco is removed before the run and never read", [unmeasured(no_report)],
      section=False, old=True)
    q("lombok", "Lombok: the numbers of JaCoCo's report (Lombok gives the field's initialiser the line of its annotation)", [LINES + "\n  JaCoCo recorded a run of 0 of the 1 changed line it lists, in 1 file\n"])
    q("check-rule", "the build's JaCoCo check bound to the test phase fails the run: not measured, said so", [nm + "the run failed (Maven exit 1"], section=False, old=True)
    q("nested-reactor", "a reactor in a reactor: measured", [measured + "      a/core/src/main/java/demo/Calc.java: JaCoCo recorded no run of line 4\n"])
    q("blank-module", "a module folder with a blank: not measured, said so", [nm + "the module folder or a test file's name has characters"], section=False, old=True)
    q("wrapper", "a Maven wrapper: measured through it", [measured + calc4])
    q("jacoco-parent", "JaCoCo of another version named in the parent pom at the reactor's root: that version is used, measured",
      [measured + "      core/src/main/java/demo/Calc.java: JaCoCo recorded no run of line 4\n"])

    # ---- QE round 2 of chunk 1.11a ----
    QE2 = {}

    def qe2(name, base, change, **kw):
        r = shape("qe2-" + name, base, change, **kw)
        QE2[name] = r
        return r

    def q2(n, code, *a, **k):
        return lines(QE2.get(n), "QE2 " + n + ": " + a[0], code, *a[1:], **k)

    # a Java file under src/main/java that was a symbolic link and is now a file of code: git calls it a type change (T)
    link_cls = "package demo;\npublic class Link {\n    public static int l() { return 5; }\n}\n"
    qe2("typechange", fix[0], dict(fix[1], **{"src/main/java/demo/Link.java": link_cls,
                                             TEST: j5(ZERO + HALVES + "    @Test void link() { assertEquals(5, Link.l()); }\n")}),
        links={"src/main/java/demo/Link.java": "Calc.java"})
    # JaCoCo's agent of the build itself leaves a class out (execution-level excludes): the report lists it, with nothing run
    agent_ex = ("<executions><execution><goals><goal>prepare-agent</goal></goals><configuration><excludes><exclude>demo/Calc*</exclude></excludes>"
                "</configuration></execution></executions>")
    qe2("agent-excludes", fix[0], fix[1], pom=pom2(plugins=JACOCO_OWN % agent_ex))
    # JaCoCo append false, one JVM per test class: each fork overwrites the data of the one before
    name_test = J5 + "class NameTest {\n    @Test void name() { assertEquals(\"a\", Calc.name(\" a \")); }\n}\n"
    two_tests = ({MAIN: BROKEN, TEST: j5(ZERO)}, {MAIN: FIXED, TEST: j5(ZERO + HALVES), "src/test/java/demo/NameTest.java": name_test})
    qe2("append-false", two_tests[0], two_tests[1],
        pom=pom2(surefire="<configuration><forkCount>1</forkCount><reuseForks>false</reuseForks></configuration>",
                 plugins=JACOCO_OWN % ("<configuration><append>false</append></configuration>" + PREPARE)))
    qe2("forks-parallel", two_tests[0], two_tests[1], pom=pom2(surefire="<configuration><forkCount>2</forkCount><reuseForks>true</reuseForks></configuration>"))
    docker_env = {"SDLC_E2E_DOCKER_ENV": "-e MAVEN_ARGS -e MAVEN_OPTS -e JAVA_TOOL_OPTIONS"}
    qe2("maven-args-skip", fix[0], fix[1], more_env=dict(docker_env, MAVEN_ARGS="-DskipTests"))
    qe2("maven-opts-skip", fix[0], fix[1], more_env=dict(docker_env, MAVEN_OPTS="-Dmaven.test.skip=true"))
    qe2("java-tool-options", fix[0], fix[1], more_env=dict(docker_env, JAVA_TOOL_OPTIONS="-Dqe.probe=1"))
    qe2("maven-args-noskip", fix[0], fix[1], more_env=dict(docker_env, MAVEN_ARGS="-DskipTests=false"))
    qe2("cli-argline", dict(fix[0], **{".mvn/maven.config": "-DargLine=-Xmx256m\n"}), fix[1])
    qe2("jvm-config", dict(fix[0], **{".mvn/jvm.config": "-Xmx512m -Dqe.jvm=1\n"}), fix[1])
    qe2("profile-skip-off", fix[0], fix[1], pom=pom2().replace("</properties>", "</properties><profiles><profile><id>off</id><properties><skipTests>true</skipTests></properties></profile></profiles>"))
    parent_u = ('<project xmlns="http://maven.apache.org/POM/4.0.0"><modelVersion>4.0.0</modelVersion><groupId>demo</groupId><artifactId>parent</artifactId>'
                '<version>1</version><packaging>pom</packaging><modules><module>modül</module></modules></project>\n')
    qe2("non-ascii-module", {"modül/pom.xml": POM % "", "modül/" + MAIN: BROKEN, "modül/" + TEST: j5(ZERO)},
        {"modül/" + MAIN: FIXED, "modül/" + TEST: j5(ZERO + HALVES)}, pom=parent_u)
    report_bound = ("<executions><execution><id>a</id><goals><goal>prepare-agent</goal></goals></execution><execution><id>r</id><phase>test</phase><goals><goal>report</goal></goals>"
                    "<configuration><outputDirectory>${project.build.directory}/cov</outputDirectory></configuration></execution></executions>")
    qe2("report-bound", fix[0], fix[1], pom=pom2(plugins=JACOCO_OWN % report_bound))
    parent_ab = ('<project xmlns="http://maven.apache.org/POM/4.0.0"><modelVersion>4.0.0</modelVersion><groupId>demo</groupId><artifactId>parent</artifactId>'
                 '<version>1</version><packaging>pom</packaging><modules><module>a</module><module>b</module></modules></project>\n')
    b_pom = POM.replace("<artifactId>demo</artifactId>", "<artifactId>b</artifactId>") % ""
    # module a holds its code in the package alpha, so that no file of b has the package and name of one of a's
    a_main, a_test = "a/src/main/java/alpha/Calc.java", "a/src/test/java/alpha/CalcTest.java"

    def alpha(text):
        return text.replace("package demo;", "package alpha;", 1)

    qe2("two-first-fails", {"a/pom.xml": pom2(plugins=JACOCO_OWN % rule).replace("<artifactId>demo</artifactId>", "<artifactId>a</artifactId>"),
                            a_main: alpha(BROKEN), a_test: alpha(j5(ZERO)), "b/pom.xml": b_pom, "b/" + MAIN: BROKEN, "b/" + TEST: j5(ZERO)},
        {a_main: alpha(FIXED), a_test: alpha(j5(ZERO + HALVES)), "b/" + MAIN: FIXED, "b/" + TEST: j5(ZERO + HALVES)}, pom=parent_ab)
    # two modules of one build, each with demo/Calc.java: the changed files are not measured, both paths named
    a_pom = POM.replace("<artifactId>demo</artifactId>", "<artifactId>a</artifactId>") % ""
    qe2("two-modules-namesake", {"a/pom.xml": a_pom, "a/" + MAIN: BROKEN, "a/" + TEST: j5(ZERO), "b/pom.xml": b_pom, "b/" + MAIN: BROKEN, "b/" + TEST: j5(ZERO)},
        {"a/" + MAIN: FIXED, "a/" + TEST: j5(ZERO + HALVES), "b/" + MAIN: FIXED, "b/" + TEST: j5(ZERO + HALVES)}, pom=parent_ab)
    kt = "package demo\nfun k() = 1\n"
    qe2("kotlin-and-it", dict(fix[0], **{"src/main/kotlin/demo/K.kt": kt, "src/it/java/demo/Helper.java": "package demo;\nclass Helper { int h() { return 1; } }\n"}),
        dict(fix[1], **{"src/main/kotlin/demo/K.kt": kt.replace("1", "2"), "src/it/java/demo/Helper.java": "package demo;\nclass Helper { int h() { return 2; } }\n"}))
    no_code = {"src/main/java/demo/package-info.java": "/** demo */\npackage demo;\n", "src/main/java/demo/Shape.java": "package demo;\npublic interface Shape {\n    int area();\n}\n",
               "src/main/java/demo/Konst.java": "package demo;\npublic interface Konst {\n    int ONE = 1;\n}\n"}
    qe2("no-code-files", fix[0], dict(fix[1], **no_code))
    # a measuring run that hangs (a test that sleeps only when JaCoCo's agent is in its JVM): bounded by --timeout, said so
    hang = ("    @Test void slow() throws Exception {\n"
            "        if (java.lang.management.ManagementFactory.getRuntimeMXBean().getInputArguments().stream().anyMatch(a -> a.contains(\"jacoco\"))) Thread.sleep(150000);\n    }\n")
    qe2("hang", fix[0], {MAIN: FIXED, TEST: j5(ZERO + HALVES + hang)}, args=("--timeout", "45"))
    # a new file about as like a deleted one as git's 50%: git pairs them, and the new file's lines that the old one had are not counted
    old_cls = "package demo;\npublic class Old {\n" + "".join("    public static int f%d() { return %d; }\n" % (i, i) for i in range(6)) + "}\n"
    new_cls = "package demo;\npublic class New {\n" + "".join("    public static int f%d() { return %d; }\n" % (i, i if i < 3 else i * 10) for i in range(6)) + "}\n"
    qe2("new-like-deleted", dict(fix[0], **{"src/main/java/demo/Old.java": old_cls}),
        dict(fix[1], **{"src/main/java/demo/Old.java": None, "src/main/java/demo/New.java": new_cls,
                        TEST: j5(ZERO + HALVES + "    @Test void nw() { assertEquals(1, New.f1()); }\n")}))
    # a test that, only when JaCoCo's agent is in its JVM, leaves a folder in the copy that cannot be read
    lock = ("    @Test void lock() throws Exception {\n"
            "        if (java.lang.management.ManagementFactory.getRuntimeMXBean().getInputArguments().stream().noneMatch(a -> a.contains(\"jacoco\"))) return;\n"
            "        java.nio.file.Path p = java.nio.file.Path.of(\"target/locked/inner\");\n"
            "        java.nio.file.Files.createDirectories(p);\n        java.nio.file.Files.writeString(p.resolve(\"x\"), \"x\");\n"
            "        p.getParent().toFile().setExecutable(false); p.getParent().toFile().setReadable(false);\n    }\n")
    qe2("undeletable", fix[0], {MAIN: FIXED, TEST: j5(ZERO + HALVES + lock)})

    q2("typechange", 0, "FINDING: a Java file that was a link and is now code is counted or named as not measured, and the old line stays unless it was counted",
       [LINES + "\n  JaCoCo recorded a run of 2 of the 4 changed lines it lists, in 2 files\n" + calc4 + "      src/main/java/demo/Link.java: JaCoCo recorded no run of line 2\n"], old=False)
    q2("agent-excludes", 0, "FINDING: a class the build's own agent leaves out is not said to have run none of its lines (its lines ran)",
       [unmeasured(own_agent % "excludes")], section=False, old=True, lacks=["0 of 2 lines of code"])
    q2("append-false", None, "FINDING: JaCoCo append false with a JVM per test class: not measured, said so (only the data of the last JVM would be kept)",
       [unmeasured(own_agent % "append=false")],
       section=False, old=True, lacks=["1 of 2 lines of code"])
    q2("forks-parallel", None, "two forks reused, two test classes: both changed lines ran", [LINES + "\n  JaCoCo recorded a run of 2 of the 2 changed lines it lists, in 1 file\n"])
    q2("maven-args-skip", None, "MAVEN_ARGS -DskipTests: not measured, named", [nm + "JaCoCo's agent wrote no data: the build skips its tests (MAVEN_ARGS sets -DskipTests)"], section=False, old=True)
    q2("maven-opts-skip", None, "MAVEN_OPTS -Dmaven.test.skip=true: not measured, named", ["MAVEN_OPTS sets -Dmaven.test.skip=true"], section=False, old=True)
    q2("java-tool-options", 0, "JAVA_TOOL_OPTIONS in the shell: measured", [measured + calc4])
    q2("maven-args-noskip", 0, "MAVEN_ARGS -DskipTests=false: measured", [measured + calc4])
    q2("cli-argline", 0, "an argLine in .mvn/maven.config: the agent is not in the tests' JVM, said so", [unmeasured(no_data)], section=False, old=True)
    q2("jvm-config", 0, ".mvn/jvm.config: measured", [measured + calc4])
    q2("profile-skip-off", 0, "skipTests in a profile that is off: measured", [measured + calc4])
    q2("non-ascii-module", 0, "a module folder with a non-ASCII letter: measured", [measured + "      modül/src/main/java/demo/Calc.java: JaCoCo recorded no run of line 4\n"])
    q2("report-bound", 0, "the build binds its own report to the test phase with another folder: measured", [measured + calc4])
    q2("two-first-fails", 0, "two modules, the run of the first fails: the second is measured, the first named, the old line stays",
       [LINES + "\n  JaCoCo recorded a run of 1 of the 2 changed lines it lists, in 1 file\n      b/src/main/java/demo/Calc.java: JaCoCo recorded no run of line 4\n",
        "the changed lines of Java files in the Maven module a: not measured: the run failed (Maven exit 1"], old=True, lacks=["files named Calc.java"])
    both_named = ("not measured: the copy holds 2 files named Calc.java with the package line demo (a/src/main/java/demo/Calc.java, b/src/main/java/demo/Calc.java), "
                  "and JaCoCo's report names a source file by its package and name only\n")
    q2("two-modules-namesake", 0, "two modules of one build each hold demo/Calc.java: neither changed file is measured, both paths named, the old line stays",
       ["the changed lines of Java files in the Maven module a (a/src/main/java/demo/Calc.java): " + both_named,
        "the changed lines of Java files in the Maven module b (b/src/main/java/demo/Calc.java): " + both_named], section=False, old=True)
    q2("kotlin-and-it", 0, "Kotlin under src/main/kotlin and Java under src/it/java: named as not measured", [measured, "this version measures Java under src/main/java only"], old=True)
    q2("no-code-files", 0, "package-info and interfaces without code: the one JaCoCo does not list is named as not measured, the old line stays; "
       "the ones it lists no line of are named as such, with no claim on what they hold",
       [measured, "(src/main/java/demo/package-info.java): not measured: JaCoCo's report does not list it\n",
        "      src/main/java/demo/Konst.java: JaCoCo's report lists no line of it\n      src/main/java/demo/Shape.java: JaCoCo's report lists no line of it\n"], old=True,
       lacks=["compiled without them", "no code"])
    q2("new-like-deleted", 0, "a new file less than 50% like a deleted one is not paired: all its lines of code are counted",
       [LINES + "\n  JaCoCo recorded a run of 2 of the 9 changed lines it lists, in 2 files\n"], old=None)
    q2("hang", None, "a measuring run that hangs: not measured, timed out after the --timeout, said so",
       [nm + "the run timed out after 45 s"], section=False, old=True, lacks=["Exception", "\tat "])
    q2("undeletable", None, "FINDING: a measuring run that leaves a folder that cannot be read: the report still ends, Not checked is there",
       ["Not checked"], section=None, old=None, lacks=["Exception", "\tat "])

    # ---- QE round 3 of chunk 1.11a: the project's own JaCoCo, Surefire and Maven settings, and Java shapes not tried before ----
    QE3 = {}

    def qe3(name, base, change, **kw):
        r = shape("qe3-" + name, base, change, **kw)
        QE3[name] = r
        return r

    def q3(n, code, *a, **k):
        return lines(QE3.get(n), "QE3 " + n + ": " + a[0], code, *a[1:], **k)

    # a nested class and its outer class, both changed, both run by the tests
    inner0 = "package demo;\npublic class Calc {\n    public static int half(int n) { return n / 3; }\n    static final class Inner {\n        int one() { return 1; }\n    }\n}\n"
    inner_fix = ({MAIN: inner0, TEST: j5(ZERO)},
                 {MAIN: inner0.replace("n / 3", "n / 2").replace("return 1;", "return 2;"),
                  TEST: j5(ZERO + HALVES + "    @Test void inner() { assertEquals(2, new Calc.Inner().one()); }\n")})
    # L3: Surefire's own argLine holds a literal JaCoCo agent that writes into the check's data file; the log shows only the check's agent
    literal = ("<configuration><argLine>-javaagent:${settings.localRepository}/org/jacoco/org.jacoco.agent/0.8.16/org.jacoco.agent-0.8.16-runtime.jar"
               "=destfile=${jacoco.destFile},excludes=demo.Calc?Inner</argLine></configuration>")
    lines(shape("lines-literal-agent", inner_fix[0], inner_fix[1], pom=pom2(surefire=literal)),
          "a literal JaCoCo agent in Surefire's own argLine writes into the check's data file: the report's session is not the check's, not measured, said so", 0,
          [unmeasured("the data JaCoCo's report read holds a run that the check's agent did not write (session ")], section=False, old=True,
          lacks=["JaCoCo recorded no run of line 5"])
    qe3("excl-inner-plugin", inner_fix[0], inner_fix[1],
        pom=pom2(plugins=JACOCO_OWN % "<configuration><excludes><exclude>demo/Calc$Inner*</exclude></excludes></configuration>"))
    qe3("excl-inner-exec", inner_fix[0], inner_fix[1],
        pom=pom2(plugins=JACOCO_OWN % ("<executions><execution><goals><goal>prepare-agent</goal></goals><configuration><excludes><exclude>demo/Calc$Inner*</exclude>"
                                       "</excludes></configuration></execution></executions>")))
    qe3("formats-html", fix[0], fix[1], pom=pom2(plugins=JACOCO_OWN % "<configuration><formats><format>HTML</format></formats></configuration>"))
    qe3("datafile-missing", fix[0], fix[1], pom=pom2(plugins=JACOCO_OWN % "<configuration><dataFile>${project.build.directory}/merged.exec</dataFile></configuration>"))
    qe3("tcpserver", fix[0], fix[1], pom=pom2(plugins=JACOCO_OWN % "<configuration><output>tcpserver</output></configuration>"))
    forks = "<configuration><forkCount>1</forkCount><reuseForks>false</reuseForks></configuration>"
    profile = ("<profiles><profile><id>cov</id><activation><activeByDefault>true</activeByDefault></activation><build><plugins>"
               + JACOCO_OWN % ("<configuration><append>false</append></configuration>" + PREPARE) + "</plugins></build></profile></profiles>")
    qe3("append-profile-default", two_tests[0], two_tests[1], pom=pom2(surefire=forks).replace("</properties>", "</properties>" + profile))
    qe3("append-maven-config", dict(two_tests[0], **{".mvn/maven.config": "-Djacoco.append=false -Djacoco.destFile=target/elsewhere.exec\n"}), two_tests[1],
        pom=pom2(surefire=forks))
    dflt0 = "public class Calc {\n    public static int half(int n) { return n / 3; }\n    public static String name(String s) { return s.trim(); }\n}\n"
    dtest = J5.split("\n", 1)[1] + "class CalcTest {\n%s}\n"
    qe3("default-package", {"src/main/java/Calc.java": dflt0, "src/test/java/CalcTest.java": dtest % ZERO},
        {"src/main/java/Calc.java": dflt0.replace("n / 3", "n / 2").replace("s.trim()", "s == null ? \"\" : s.trim()"), "src/test/java/CalcTest.java": dtest % (ZERO + HALVES)})
    y0, z0 = "package demo;\nclass Y {\n    static int y() { return 1; }\n}\n", "package demo;\nclass Z {\n    static int z() { return 1; }\n}\n"
    qe3("same-name-same-package", dict(fix[0], **{"src/main/java/a/X.java": y0, "src/main/java/b/X.java": z0}),
        {"src/main/java/a/X.java": y0.replace("1;", "2;"), "src/main/java/b/X.java": z0.replace("1;", "2;"), MAIN: FIXED,
         TEST: j5(ZERO + HALVES + "    @Test void y() { assertEquals(2, Y.y()); }\n")})
    qe3("crlf", {MAIN: BROKEN.replace("\n", "\r\n"), TEST: j5(ZERO)}, {MAIN: FIXED.replace("\n", "\r\n"), TEST: j5(ZERO + HALVES)})
    # javac ends a line at a lone CR, git does not: after it, git's line N is javac's line N + 1. Only the line of name changes; the tests run half only.
    lone_cr = "package demo;\npublic class Calc {\n    /* one\rtwo */\n    public static int half(int n) { return n / 2; }\n    public static String name(String s) { return %s; }\n}\n"
    qe3("lone-cr", {MAIN: lone_cr % "s.trim()", TEST: j5(ZERO)}, {MAIN: lone_cr % "s == null ? \"\" : s.trim()", TEST: j5(ZERO + HALVES)})
    qe3("surefire-skip", fix[0], fix[1], pom=pom2(surefire="<configuration><skip>true</skip></configuration>"))
    two_top0 = "package demo;\npublic class Calc {\n    public static int half(int n) { return n / 3; }\n}\nclass Helper {\n    static int h() { return 1; }\n}\n"
    qe3("excl-second-plugin", {MAIN: two_top0, TEST: j5(ZERO)},
        {MAIN: two_top0.replace("n / 3", "n / 2").replace("return 1;", "return 2;"), TEST: j5(ZERO + HALVES + "    @Test void helper() { assertEquals(2, Helper.h()); }\n")},
        pom=pom2(plugins=JACOCO_OWN % "<configuration><excludes><exclude>demo/Helper*</exclude></excludes></configuration>"))

    konst = "package demo;\npublic final class Konst {\n    public static final int ONE = %d;\n}\n"
    konst_p = "package demo;\npublic final class KonstP {\n    public static final int ONE = %d;\n    private KonstP() {}\n}\n"
    qe3("const-class", dict(fix[0], **{"src/main/java/demo/Konst.java": konst % 1, "src/main/java/demo/KonstP.java": konst_p % 1}),
        dict(fix[1], **{"src/main/java/demo/Konst.java": konst % 2, "src/main/java/demo/KonstP.java": konst_p % 2}))
    # a parent pom beside the module, in the repository, with JaCoCo 0.8.16 (the check's own version, so no second agent) and append false
    sib16 = sib_parent.replace("<plugins>" + JACOCO_OWN % PREPARE, "<plugins>" + JACOCO_OWN.replace("0.8.11", "0.8.16") % ("<configuration><append>false</append></configuration>" + PREPARE))
    assert sib16 != sib_parent
    app16 = app_pom.replace("<artifactId>maven-surefire-plugin</artifactId><version>3.5.2</version>",
                            "<artifactId>maven-surefire-plugin</artifactId><version>3.5.2</version>" + forks)
    qe3("append-sibling-parent", {"corp/pom.xml": sib16, "app/pom.xml": app16, "app/" + MAIN: BROKEN, "app/" + TEST: j5(ZERO)},
        {"app/" + MAIN: FIXED, "app/" + TEST: j5(ZERO + HALVES), "app/src/test/java/demo/NameTest.java": name_test}, pom=agg)
    # line ends CR CR LF (a file converted twice): javac ends two lines where git sees one
    qe3("crcrlf", {MAIN: BROKEN.replace("\n", "\r\r\n"), TEST: j5(ZERO)}, {MAIN: FIXED.replace("\n", "\r\r\n"), TEST: j5(ZERO + HALVES)})
    # What is true for each. The ones marked FINDING fail on b1fac33.
    q3("excl-inner-plugin", 0, "FINDING: the build's JaCoCo leaves a nested class out of agent and report: its changed line, which ran, is not called a comment, a blank line or a declaration",
       [unmeasured(own_agent % "excludes")], section=False, old=True, lacks=["1 more changed line is not in JaCoCo's list of lines with code (" + NOT_COUNTED + ")"])
    q3("excl-inner-exec", 0, "the build's own agent leaves a nested class out: the count says what JaCoCo saw, the line that ran shown as one JaCoCo recorded no run of (as the guide says)",
       [unmeasured(own_agent % "excludes")], section=False, old=True)
    q3("formats-html", 0, "the build's JaCoCo writes HTML only: not measured, said so", [unmeasured(no_report)], section=False, old=True)
    q3("datafile-missing", 0, "the build's JaCoCo report reads a data file of its own: not measured, said so",
       [unmeasured("the build's report did not read the check's data file (Skipping JaCoCo execution due to missing execution data file.)\n")], section=False, old=True)
    q3("tcpserver", 0, "the build's JaCoCo agent sends its data to a TCP server: not measured, said so", [unmeasured("the build sets JaCoCo's agent itself (")], section=False, old=True)
    q3("append-profile-default", None, "FINDING: append false in a profile active by default, a JVM per test class: both lines ran; counted as such, or not measured",
       [unmeasured(own_agent % "append=false")], section=False, old=True, lacks=["1 of 2 lines of code", "0 of 2 lines of code"])
    q3("append-maven-config", None, "jacoco.append false and a destFile in .mvn/maven.config: the check's own flags come later and win, both lines counted",
       [LINES + "\n  JaCoCo recorded a run of 2 of the 2 changed lines it lists, in 1 file\n"])
    q3("default-package", 0, "a class in the default package: measured", [measured + "      src/main/java/Calc.java: JaCoCo recorded no run of line 3\n"])
    q3("same-name-same-package", 0, "FINDING: two files of one name in one package, in two folders: the line of the one no test loads is not counted as run",
       ["(src/main/java/a/X.java and 1 more): " + nm + "the copy holds 2 files named X.java with the package line demo (src/main/java/a/X.java, src/main/java/b/X.java), "
        "and JaCoCo's report names a source file by its package and name only\n"], section=None, old=True, lacks=["JaCoCo recorded a run of 3 of the 4 changed lines it lists, in 3 files", "4 of 4"])
    q3("crlf", 0, "a file with CRLF line ends: measured as any other", [measured + calc4])
    q3("lone-cr", None, "FINDING: a comment with a lone CR (javac ends a line there, git does not): the changed line of name, which no test runs, is not counted as run",
       [nm + "its line ends (a CR without LF) are counted differently by Java and by git\n"], section=None, old=True, lacks=["1 of 1 line of code"])
    q3("surefire-skip", 0, "Surefire's own skip: not measured, said so", [nm + "JaCoCo's agent wrote no data"], section=False, old=True)
    q3("excl-second-plugin", 0, "FINDING: the build's JaCoCo leaves the second class of a file out: its changed line, which ran, is not called a comment, a blank line or a declaration",
       [unmeasured(own_agent % "excludes")], section=False, old=True, lacks=["1 more changed line is not in JaCoCo's list of lines with code (" + NOT_COUNTED + ")"])

    q3("const-class", 0, "classes of constants: one whose constructor is private and empty gets no line in JaCoCo's report and is named as such; one with the constructor Java writes "
       "has a line JaCoCo recorded no run of, so it is named as not measured; the fix is measured",
       [measured + calc4, "      src/main/java/demo/KonstP.java: JaCoCo's report lists no line of it\n",
        "(src/main/java/demo/Konst.java): not measured: JaCoCo recorded no run of any line of it (it lists none of its changed lines), "
        "and the check cannot tell why (" + NO_RUN + ")\n"], old=True, lacks=["no code"])

    q3("append-sibling-parent", None, "FINDING: append false in a parent pom of the repository beside the module (JaCoCo 0.8.16), a JVM per test class: "
       "the guide says such a build is not measured at all; both lines ran", [nm + own_agent % "append=false"], section=False, old=True,
       lacks=["1 of 2 lines of code", "0 of 2 lines of code"])

    q3("crcrlf", 0, "FINDING: a file with CR CR LF line ends: the line that ran is not named as one JaCoCo recorded no run of, and no other line is named in its place",
       [nm + "its line ends (a CR without LF) are counted differently by Java and by git\n"], section=None, old=True, lacks=["0 of 1 line", "saw no run of line 3"])

    # ---- QE round 4 of chunk 1.11a: code JaCoCo or javac leaves without lines, other agents, other source roots, log settings ----
    QE4 = {}

    def qe4(name, base, change, **kw):
        r = shape("qe4-" + name, base, change, **kw)
        QE4[name] = r
        return r

    def q4(n, code, *a, **k):
        return lines(QE4.get(n), "QE4 " + n + ": " + a[0], code, *a[1:], **k)

    def calc4f(body):
        return "package demo;\npublic class Calc {\n" + body + "}\n"

    jacoco16 = JACOCO_OWN.replace("0.8.11", "0.8.16")
    agent16 = "${settings.localRepository}/org/jacoco/org.jacoco.agent/0.8.16/org.jacoco.agent-0.8.16-runtime.jar"
    # a method that JaCoCo filters (an annotation whose name holds "Generated", kept in the class file): its statements have no line in the report
    gen_ann = ("package demo;\nimport java.lang.annotation.*;\n@Retention(RetentionPolicy.RUNTIME)\n@Target({ElementType.METHOD, ElementType.TYPE})\n"
               "public @interface ExcludeFromJacocoGeneratedReport {}\n")
    gen_calc = calc4f("    public static int half(int n) { return n / 2; }\n    public static String name(String s) { return s == null ? \"\" : s.trim(); }\n"
                    "    @ExcludeFromJacocoGeneratedReport\n    public static int third(int n) {\n        int t = n / 3;\n        return t;\n    }\n")
    qe4("generated-method", {MAIN: BROKEN, "src/main/java/demo/ExcludeFromJacocoGeneratedReport.java": gen_ann, TEST: j5(ZERO)},
        {MAIN: gen_calc, TEST: j5(ZERO + HALVES + "    @Test void third() { assertEquals(1, Calc.third(3)); }\n")})
    gen_cls = "package demo;\n@ExcludeFromJacocoGeneratedReport\npublic class Gen {\n    public static int g() {\n        int v = 4;\n        return v;\n    }\n}\n"
    qe4("generated-class", {MAIN: BROKEN, "src/main/java/demo/ExcludeFromJacocoGeneratedReport.java": gen_ann, TEST: j5(ZERO)},
        {MAIN: FIXED, "src/main/java/demo/Gen.java": gen_cls, TEST: j5(ZERO + HALVES + "    @Test void gen() { assertEquals(4, Gen.g()); }\n")})
    # code javac leaves out: a block behind a constant false
    dead0 = calc4f("    public static int half(int n) {\n        return n / 3;\n    }\n    public static String name(String s) { return s.trim(); }\n")
    dead1 = calc4f("    static final boolean TRACE = false;\n    public static int half(int n) {\n        if (TRACE) {\n            System.out.println(\"half \" + n);\n"
                 "        }\n        return n / 2;\n    }\n    public static String name(String s) { return s.trim(); }\n")
    qe4("dead-code", {MAIN: dead0, TEST: j5(ZERO)}, {MAIN: dead1, TEST: j5(ZERO + HALVES)})
    try1 = calc4f("    public static int half(int n) {\n        try {\n            return n / 2;\n        } catch (ArithmeticException e) {\n            return 0;\n        }\n    }\n"
                "    public static String name(String s) { return s.trim(); }\n")
    qe4("try-line", {MAIN: dead0, TEST: j5(ZERO)}, {MAIN: try1, TEST: j5(ZERO + HALVES)})
    # JaCoCo's own agent, of the check's version, in the shell's JAVA_TOOL_OPTIONS (a CI that measures every JVM)
    # In the container of verify/run.sh, Maven's repository is /m2 and only Maven gets the variable; with mvn on the PATH, the agent is fetched into the local
    # repository first and every JVM of the run gets it, the check's own too, with the variable the shell already had after it (a proxy's settings, say).
    jar = "org/jacoco/org.jacoco.agent/0.8.16/org.jacoco.agent-0.8.16-runtime.jar"
    mvn = shutil.which("mvn")
    if mvn and "docker run" in Path(mvn).read_text(errors="replace"):
        jto_env = {"SDLC_E2E_DOCKER_ENV": "-e JAVA_TOOL_OPTIONS=-javaagent:/m2/" + jar + "=destfile=/tmp/jto.exec"}
    elif only is None or "qe4-jto-jacoco" in only:
        subprocess.run(["mvn", "-q", "-B", "-ntp", "dependency:get", "-Dartifact=org.jacoco:org.jacoco.agent:0.8.16:jar:runtime", "-Dtransitive=false"],
                       capture_output=True, text=True, timeout=600)
        repo = subprocess.run(["mvn", "-q", "-B", "-ntp", "help:evaluate", "-Dexpression=settings.localRepository", "-DforceStdout"],
                              capture_output=True, text=True, timeout=600).stdout.strip().splitlines()
        jto_env = {"JAVA_TOOL_OPTIONS": ("-javaagent:%s/%s=destfile=%s/jto.exec %s" % (repo[-1] if repo else "", jar, work / "tmp", os.environ.get("JAVA_TOOL_OPTIONS", ""))).strip()}
    else:
        jto_env = {}
    qe4("jto-jacoco", fix[0], fix[1], more_env=jto_env)
    # a literal JaCoCo agent of the check's version before @{argLine} in Surefire's argLine, writing its own file and leaving the nested class out
    literal_first = "<configuration><argLine>-javaagent:%s=destfile=${project.build.directory}/own.exec,excludes=demo.Calc?Inner @{argLine}</argLine></configuration>" % agent16
    qe4("literal-first", inner_fix[0], inner_fix[1], pom=pom2(props="<argLine></argLine>", surefire=literal_first))
    # a second source root (build-helper) with a file of the same package and name as a changed one
    helper = ("<plugin><groupId>org.codehaus.mojo</groupId><artifactId>build-helper-maven-plugin</artifactId><version>3.6.0</version><executions><execution><id>extra</id>"
              "<phase>generate-sources</phase><goals><goal>add-source</goal></goals><configuration><sources><source>src/extra/java</source></sources></configuration>"
              "</execution></executions></plugin>")
    qe4("two-roots", dict(fix[0], **{"src/main/java/a/X.java": y0, "src/extra/java/b/X.java": z0}),
        {"src/main/java/a/X.java": y0.replace("1;", "2;"), MAIN: FIXED, TEST: j5(ZERO + HALVES + "    @Test void z() { assertEquals(1, Z.z()); }\n")},
        pom=pom2(plugins=helper))
    # the tests run the changed code in a JVM of their own (a command line tool tested through a process)
    sub0 = calc4f("    public static int half(int n) { return n / 3; }\n    public static String name(String s) { return s.trim(); }\n"
                "    public static void main(String[] a) { System.out.println(name(\" x \")); }\n")
    sub1 = sub0.replace("n / 3", "n / 2").replace("return s.trim();", "return s == null ? \"\" : s.trim();")
    child = ("    @Test void child() throws Exception {\n        Process p = new ProcessBuilder(System.getProperty(\"java.home\") + \"/bin/java\", \"-cp\", "
             "System.getProperty(\"java.class.path\"), \"demo.Calc\").redirectErrorStream(true).start();\n"
             "        assertEquals(\"x\", new String(p.getInputStream().readAllBytes()).strip());\n    }\n")
    qe4("subprocess", {MAIN: sub0, TEST: j5(ZERO)}, {MAIN: sub1, TEST: j5(ZERO + HALVES + child)})
    # -am: an upstream module of the reactor has its own JaCoCo agent settings; the module of the change has none
    up_util = pom2(plugins=jacoco16 % ("<configuration><excludes><exclude>demo/Util*</exclude></excludes></configuration>" + PREPARE)).replace(
        "<artifactId>demo</artifactId>", "<artifactId>util</artifactId>")
    up_core = POM.replace("<dependencies>", "<dependencies><dependency><groupId>demo</groupId><artifactId>util</artifactId><version>1</version></dependency>") % ""
    up_util_cls = "package demo;\npublic class Util {\n    public static int u() { return 5; }\n}\n"
    qe4("upstream-jacoco", {"core/pom.xml": up_core, "core/" + MAIN: BROKEN, "core/" + TEST: j5(ZERO), "util/pom.xml": up_util, "util/src/main/java/demo/Util.java": up_util_cls},
        {"core/" + MAIN: FIXED, "core/" + TEST: j5(ZERO + HALVES)}, pom=parent2)
    # Maven's log settings
    qe4("log-prefix", dict(fix[0], **{".mvn/maven.config": "-Dorg.slf4j.simpleLogger.showDateTime=true\n-Dorg.slf4j.simpleLogger.showThreadName=true\n"}), fix[1])
    qe4("quiet-config", dict(fix[0], **{".mvn/maven.config": "-q\n"}), fix[1])
    qe4("logfile", dict(fix[0], **{".mvn/maven.config": "-l\nbuild.log\n"}), fix[1])
    # the report goal's log hidden (its logger at warn), the agent's kept: the log does not show which data file the report read
    qe4("report-log-hidden", dict(fix[0], **{".mvn/maven.config": "-Dorg.slf4j.simpleLogger.log.org.jacoco.maven.ReportMojo=warn\n"}), fix[1])
    # Failsafe only: the change's test is an integration test
    failsafe = ("<plugin><groupId>org.apache.maven.plugins</groupId><artifactId>maven-failsafe-plugin</artifactId><version>3.5.2</version><executions><execution>"
                "<goals><goal>integration-test</goal><goal>verify</goal></goals></execution></executions></plugin>")
    it_test = J5 + "class CalcIT {\n" + ZERO + HALVES + "}\n"
    qe4("failsafe-only", fix[0], {MAIN: FIXED, "src/test/java/demo/CalcIT.java": it_test}, pom=pom2(plugins=failsafe))
    # a module descriptor in src/main/java
    qe4("module-info", dict(fix[0], **{"src/main/java/module-info.java": "module demo {\n    exports demo;\n}\n"}),
        dict(fix[1], **{"src/main/java/module-info.java": "module demo {\n    exports demo;\n    requires java.logging;\n}\n"}))
    # the plugin's configuration for goals given on the command line (execution id default-cli)
    qe4("default-cli", inner_fix[0], inner_fix[1],
        pom=pom2(plugins=jacoco16 % "<executions><execution><id>default-cli</id><configuration><excludes><exclude>demo/Calc$Inner*</exclude></excludes></configuration></execution></executions>"))
    # the build's own agent in a property of its own name, which Surefire's argLine uses
    own_prop = ("<executions><execution><id>own</id><goals><goal>prepare-agent</goal></goals><configuration><propertyName>jacocoArgLine</propertyName>"
                "<excludes><exclude>demo/Calc$Inner*</exclude></excludes></configuration></execution></executions>")
    qe4("propname-own", inner_fix[0], inner_fix[1],
        pom=pom2(props="<jacocoArgLine></jacocoArgLine>", surefire="<configuration><argLine>@{jacocoArgLine}</argLine></configuration>", plugins=jacoco16 % own_prop))
    # offline instrumentation, the classes put back at the end of the test phase
    offline = ("<executions><execution><id>i</id><goals><goal>instrument</goal></goals></execution><execution><id>r</id><phase>test</phase>"
               "<goals><goal>restore-instrumented-classes</goal></goals></execution></executions>")
    off_dep = "<dependency><groupId>org.jacoco</groupId><artifactId>org.jacoco.agent</artifactId><version>0.8.16</version><classifier>runtime</classifier><scope>test</scope></dependency>"
    qe4("offline", inner_fix[0], inner_fix[1], pom=pom2(plugins=jacoco16 % offline).replace("<dependencies>", "<dependencies>" + off_dep))
    # a change of 2000 files
    many = {"src/main/java/demo/many/C%d.java" % i: "package demo.many;\npublic class C%d {\n    public static int v() { return %d; }\n}\n" % (i, i) for i in range(2000)}
    qe4("many", fix[0], dict(fix[1], **many, **{TEST: j5(ZERO + HALVES + "    @Test void c1() { assertEquals(1, demo.many.C1.v()); }\n")}))

    # AspectJ load-time weaving of the nested class, its agent before the check's in Surefire's argLine: JaCoCo sees the woven class, the report reads the class as compiled
    aj = "1.9.22.1"
    aj_dep = "<dependency><groupId>org.aspectj</groupId><artifactId>aspectjweaver</artifactId><version>%s</version><scope>test</scope></dependency>" % aj
    aj_line = "<configuration><argLine>-javaagent:${settings.localRepository}/org/aspectj/aspectjweaver/%s/aspectjweaver-%s.jar @{argLine}</argLine></configuration>" % (aj, aj)
    aspect = ("package demo;\nimport org.aspectj.lang.annotation.*;\n@Aspect\npublic class TraceAspect {\n"
              "    @Before(\"execution(* demo.Calc.Inner.*(..))\") public void before() {}\n}\n")
    aop = ('<aspectj><aspects><aspect name="demo.TraceAspect"/></aspects><weaver options="-nowarn -Xlint:ignore"><include within="demo.Calc.Inner"/>'
           '<include within="demo.TraceAspect"/></weaver></aspectj>\n')
    qe4("aspectj", dict(inner_fix[0], **{"src/test/java/demo/TraceAspect.java": aspect, "src/test/resources/META-INF/aop.xml": aop}), inner_fix[1],
        pom=pom2(props="<argLine></argLine>", surefire=aj_line).replace("<dependencies>", "<dependencies>" + aj_dep))

    # What is true for each. The ones marked FINDING failed on d6ae353.
    more = "more changed lines are not in JaCoCo's list of lines with code (" + NOT_COUNTED + ").\n"
    q4("aspectj", 0, "FINDING: a class another agent changed as it loaded: JaCoCo's report says its data does not match it, so the module is not measured, the class named",
       [unmeasured("JaCoCo's report says the execution data does not match the class demo/Calc$Inner\n")], section=False, old=True, lacks=["JaCoCo recorded no run of line 5"])
    q4("generated-method", 0, "FINDING: statements of a method JaCoCo filters (an annotation named *Generated*) are said as lines not in JaCoCo's list, the check not knowing why for each",
       [measured + calc4 + "  5 " + more], lacks=["comments, blank lines, declarations, or a later line"])
    q4("generated-class", 0, "FINDING: a class JaCoCo filters as a whole is named as one JaCoCo's report lists no line of, with no claim on what it holds; the old line stays",
       [measured + calc4 + "      src/main/java/demo/Gen.java: JaCoCo's report lists no line of it\n  8 " + more], old=True, lacks=["no code", "leave its classes out"])
    q4("dead-code", 0, "FINDING: a statement javac leaves out (behind a constant false) is among the lines not in JaCoCo's list, the check not knowing why for each",
       [LINES + "\n  JaCoCo recorded a run of 1 of the 1 changed line it lists, in 1 file\n  4 " + more])
    q4("try-line", 0, "FINDING: the first line of a try statement is among the lines not in JaCoCo's list, the check not knowing why for each",
       [LINES + "\n  JaCoCo recorded a run of 1 of the 3 changed lines it lists, in 1 file\n      src/main/java/demo/Calc.java: JaCoCo recorded no run of lines 6-7\n  2 " + more])
    two = "two JaCoCo agents ran in one test JVM, the check's and one more, and JaCoCo cannot run twice there (the log says: duplicate class definition for java.lang.$JaCoCo)\n"
    q4("jto-jacoco", 0, "FINDING: JaCoCo's agent of the check's own version in the shell's JAVA_TOOL_OPTIONS: not measured, and the reason does not call it another version",
       [unmeasured(two)], section=False, old=True, lacks=["of another version than the check's"])
    q4("literal-first", 0, "FINDING: a literal JaCoCo agent before the check's in Surefire's argLine: not measured, said so, and no line that ran is named as one JaCoCo recorded no run of",
       [unmeasured(two)], section=False, old=True, lacks=["JaCoCo recorded no run of line 3", "of another version than the check's"])
    q4("two-roots", None, "FINDING: a file of the same package and name in a second source root: the changed file is not measured, both files named",
       [measured + calc4, "(src/main/java/a/X.java): " + nm + "the copy holds 2 files named X.java with the package line demo (src/extra/java/b/X.java, src/main/java/a/X.java), "
        "and JaCoCo's report names a source file by its package and name only\n"], old=True, lacks=["2 of 3", "3 of 3"])
    q4("subprocess", None, "a line the tests run only in a JVM of their own: named as one JaCoCo recorded no run of (the wording holds; the tests did run it)", [measured + calc4])
    q4("upstream-jacoco", 0, "an upstream module of the reactor with its own JaCoCo agent settings: the module of the change is not measured, said so",
       [nm], section=False, old=True)
    q4("log-prefix", 0, "a time and a thread name before each line of Maven's log: measured", [measured + calc4])
    q4("quiet-config", 0, "-q in .mvn/maven.config: not measured, said so", [unmeasured("JaCoCo's agent wrote data, but Maven's log of the run names no agent the check set (Maven may run quietly here)\n")],
       section=False, old=True)
    q4("logfile", 0, "Maven's log to a file (-l in .mvn/maven.config): not measured, said so", [nm], section=False, old=True)
    q4("report-log-hidden", 0, "the report goal's log at warn (its Loading line hidden), the agent's kept: not measured, said so",
       [unmeasured("Maven's log of the run does not show which data file JaCoCo's report read\n")], section=False, old=True)
    q4("failsafe-only", None, "the change's only test is a Failsafe test: nothing measured, the old line stays", [OLD_LINE], section=False, old=True)
    q4("module-info", 0, "a module descriptor: the fix is measured", [measured + calc4], old=None)
    q4("default-cli", 0, "excludes in the plugin's default-cli execution: not measured, said so", [unmeasured(own_agent % "excludes")], section=False, old=True)
    q4("propname-own", 0, "the build's own agent with excludes in a property of its own that Surefire uses: not measured, said so", [unmeasured(own_agent % "excludes")], section=False, old=True)
    q4("offline", None, "offline instrumentation: the line that ran is never named as one JaCoCo recorded no run of", ["Not checked"], section=None, old=None,
       lacks=["JaCoCo recorded no run of line 3", "JaCoCo recorded no run of line 5"])
    q4("many", 0, "a change of 2000 files: measured, the files nothing ran of named", [LINES, "(src/main/java/demo/many/C0.java and 1998 more): not measured: JaCoCo recorded no run of any line of them"],
       old=True)

    # ---- round 5 of chunk 1.11a: the build rewrites the file, a line that throws, a test in another module, words a test prints ----
    R5 = {}

    def r5(name, base, change, **kw):
        r = shape("r5-" + name, base, change, **kw)
        R5[name] = r
        return r

    def q5(n, code, *a, **k):
        return lines(R5.get(n), "R5 " + n + ": " + a[0], code, *a[1:], **k)

    unused = BROKEN.replace("package demo;\n", "package demo;\nimport java.util.List;\n")
    impsort = ('<plugin><groupId>net.revelc.code</groupId><artifactId>impsort-maven-plugin</artifactId><version>1.13.0</version>'
               '<configuration><removeUnused>true</removeUnused></configuration><executions><execution><goals><goal>sort</goal></goals></execution></executions></plugin>')
    r5("impsort", {MAIN: unused, TEST: j5(ZERO)}, {MAIN: unused.replace("n / 3", "n / 2"), TEST: j5(ZERO + HALVES)}, pom=pom2(plugins=impsort))
    throws0 = calc4f("    public static int half(int n) { return n / 3; }\n    public static int parse(String s) {\n        return 0;\n    }\n")
    throws1 = calc4f("    public static int half(int n) { return n / 2; }\n    public static int parse(String s) {\n        int n = Integer.parseInt(s);\n        return n;\n    }\n")
    req = "package demo;\npublic class Req {\n    public static void need(Object o) {\n        java.util.Objects.requireNonNull(o);\n    }\n}\n"
    r5("throws", {MAIN: throws0, TEST: j5(ZERO)},
       {MAIN: throws1, "src/main/java/demo/Req.java": req, TEST: j5(ZERO + HALVES + "    @Test void bad() { assertThrows(NumberFormatException.class, () -> Calc.parse(\"x\")); }\n"
                                                         "    @Test void need() { assertThrows(NullPointerException.class, () -> Req.need(null)); }\n")})
    core_pom = POM.replace("<artifactId>demo</artifactId>", "<artifactId>core</artifactId>", 1) % ""
    api_pom = (POM.replace("<artifactId>demo</artifactId>", "<artifactId>api</artifactId>", 1)
               .replace("<dependencies>", "<dependencies>\n    <dependency><groupId>demo</groupId><artifactId>core</artifactId><version>1</version></dependency>", 1) % "")
    parent_ca = ('<project xmlns="http://maven.apache.org/POM/4.0.0"><modelVersion>4.0.0</modelVersion><groupId>demo</groupId><artifactId>parent</artifactId>'
                 '<version>1</version><packaging>pom</packaging><modules><module>core</module><module>api</module></modules></project>\n')
    api_test = J5 + "class ApiTest {\n    @Test void name() { assertEquals(\"\", Calc.name(null)); }\n}\n"
    r5("cross-module", {"core/pom.xml": core_pom, "api/pom.xml": api_pom, "core/" + MAIN: BROKEN, "core/" + TEST: j5(ZERO), "api/src/main/java/demo/Api.java": "package demo;\npublic class Api {}\n"},
       {"core/" + MAIN: FIXED, "core/" + TEST: j5(ZERO + HALVES), "api/src/test/java/demo/ApiTest.java": api_test}, pom=parent_ca)
    r5("prints-compile", fix[0], {MAIN: FIXED, TEST: j5(ZERO + "    @Test void halves() { System.out.println(\"[ERROR] COMPILATION ERROR :\"); assertEquals(2, Calc.half(4)); }\n")})
    r5("failure-not-ignored", fix[0], {MAIN: FIXED, TEST: j5(ZERO + HALVES + "    @Test void off() { assertEquals(9, Calc.half(4)); }\n")},
       pom=pom2(surefire="<configuration><testFailureIgnore>false</testFailureIgnore></configuration>"))
    latin = BROKEN.replace("public class", "// caf\u00e9\npublic class").encode("latin-1")
    r5("latin-1", {MAIN: latin, TEST: j5(ZERO)}, {MAIN: latin.replace(b"n / 3", b"n / 2"), TEST: j5(ZERO + HALVES)},
       pom=pom2().replace("<project.build.sourceEncoding>UTF-8", "<project.build.sourceEncoding>ISO-8859-1"))

    nm5 = OLD_LINE + "  - the changed lines of Java files in the Maven module at the root of the repository (src/main/java/demo/Calc.java): not measured: "
    q5("impsort", 0, "FINDING F1: impsort removes an unused import before the compile: the file is not measured, said so, and no line of it is named",
       [nm5 + "after the runs, the copy does not hold it as the change has it (a step of the build, such as a formatter, or a filter of git's changed it), "
              "so the line numbers in JaCoCo's report may not be git's\n"], section=False, old=True, lacks=["JaCoCo recorded no run of line"])
    q5("throws", None, "FINDING F2: a line that runs and throws is named as one JaCoCo recorded no run of, with the reason it may have run; "
       "a new class whose only line throws is not said to be unrun",
       [LINES + "\n  JaCoCo recorded a run of 1 of the 3 changed lines it lists, in 1 file\n      src/main/java/demo/Calc.java: JaCoCo recorded no run of lines 5-6\n" + THROWN + TOGETHER,
        "  - the changed lines of Java files in the Maven module at the root of the repository (src/main/java/demo/Req.java): not measured: JaCoCo recorded no run of any line of it "
        "(it lists 3 of its changed lines), and the check cannot tell why (" + NO_RUN + ")\n"], old=True, lacks=["did not watch it\n", "ran none of it"])
    q5("cross-module", None, "FINDING F3: a test of the change in another module than the changed lines: core is measured with its own tests, and Not checked names the other test file",
       [LINES + "\n  JaCoCo recorded a run of 1 of the 2 changed lines it lists, in 1 file\n      core/src/main/java/demo/Calc.java: JaCoCo recorded no run of line 4\n",
        OLD_LINE + "  - the changed lines of Java files in the Maven module core: whether the change's test file (api/src/test/java/demo/ApiTest.java) in another module runs them: "
        "the measuring run of this module ran only the change's tests in it\n"], old=True)
    q5("prints-compile", 0, "FINDING F4: a passing test that prints COMPILATION ERROR: measured, not said not to compile",
       [measured + calc4], lacks=["do not compile"])
    q5("failure-not-ignored", None, "testFailureIgnore false in the pom and a test of the change that fails: not measured, said why",
       [OLD_LINE + "  - the changed lines of Java files in the Maven module at the root of the repository: not measured: a test failed and Maven stopped there (Maven exit 1: "
                   "There are test failures), so JaCoCo's report was not made; the build's own Surefire settings (testFailureIgnore false, say) win over the check's "
                   "-Dmaven.test.failure.ignore=true\n"], section=False, old=True, lacks=["JaCoCo recorded"])
    q5("latin-1", 0, "a changed file in Latin-1 (the build's encoding): not measured, said why",
       [nm5 + "the check could not read its package line (it is not text in UTF-8)\n"], section=False, old=True)

    # ---- QE round 1 of round 5: which tests the measuring run ran, the module a reason is from, text blocks ----
    Q5 = {}

    def qe5(name, base, change, **kw):
        r = shape("qe5-" + name, base, change, **kw)
        Q5[name] = r
        return r

    def t5(n, code, *a, **k):
        return lines(Q5.get(n), "QE5 " + n + ": " + a[0], code, *a[1:], **k)

    suffix = J5.replace("package demo;", "package x.demo;") + "class CalcTest {\n    @Test void named() { assertEquals(\"a\", demo.Calc.name(\" a \")); }\n}\n"
    qe5("suffix", {MAIN: BROKEN, TEST: j5(ZERO), "src/test/java/x/demo/CalcTest.java": suffix}, fix[1], pom=pom2())
    dflt = "import org.junit.jupiter.api.*;\nimport static org.junit.jupiter.api.Assertions.*;\nclass CalcTest {\n%s}\n"
    named_test = J5 + "class CalcTest {\n    @Test void named() { assertEquals(\"a\", Calc.name(\" a \")); }\n}\n"
    zero_d = "    @Test void zero() { assertEquals(0, demo.Calc.half(0)); }\n"
    qe5("default-package-test", {MAIN: BROKEN, "src/test/java/CalcTest.java": dflt % zero_d, TEST: named_test},
        {MAIN: FIXED, "src/test/java/CalcTest.java": dflt % (zero_d + "    @Test void halves() { assertEquals(2, demo.Calc.half(4)); }\n")}, pom=pom2())
    other_test = J5 + "class OtherTest {\n    @Test void named() { assertEquals(\"a\", Calc.name(\" a \")); }\n}\n"
    qe5("test-pinned", {MAIN: BROKEN, TEST: j5(ZERO), "src/test/java/demo/OtherTest.java": other_test}, fix[1],
        pom=pom2(surefire="<configuration><test>demo.OtherTest</test></configuration>"))
    qe5("no-test-class", fix[0], {MAIN: FIXED, TEST: J5 + "class CalcTests {\n" + ZERO + HALVES + "}\n"}, pom=pom2())
    tb0 = "public class Calc {\n    static final String DOC = \"\"\"\n        package fake;\n        \"\"\";\n    public static int half(int n) { return n / 3; }\n}\n"
    qe5("text-block", {"src/main/java/Calc.java": tb0, "src/test/java/CalcTest.java": dflt % ZERO},
        {"src/main/java/Calc.java": tb0.replace("n / 3", "n / 2"), "src/test/java/CalcTest.java": dflt % (ZERO + HALVES)}, pom=pom2())
    agg = ('<project xmlns="http://maven.apache.org/POM/4.0.0"><modelVersion>4.0.0</modelVersion><groupId>demo</groupId>'
           '<artifactId>root</artifactId><version>1</version><packaging>pom</packaging><modules><module>model</module><module>core</module></modules></project>\n')

    def child(art, props="", surefire="", deps=""):
        return pom2(props=props, surefire=surefire).replace("<artifactId>demo</artifactId>", "<artifactId>%s</artifactId>" % art, 1).replace("<dependencies>", "<dependencies>" + deps, 1)

    qe5("upstream-skip", {"model/pom.xml": child("model", props="<jacoco.skip>true</jacoco.skip>"), "model/src/main/java/model/M.java": "package model;\npublic class M { public static int one() { return 1; } }\n",
                          "core/pom.xml": child("core", surefire="<configuration><argLine>-Xmx256m</argLine></configuration>",
                                                deps="<dependency><groupId>demo</groupId><artifactId>model</artifactId><version>1</version></dependency>"),
                          "core/" + MAIN: BROKEN, "core/" + TEST: j5(ZERO)},
        {"core/" + MAIN: FIXED, "core/" + TEST: j5(ZERO + HALVES)}, pom=agg)

    also = "Surefire also ran test classes that are not the change's (%s), and JaCoCo's data does not tell which test ran a line\n"
    t5("suffix", 0, "FINDING H1: -Dtest=demo.CalcTest also runs x.demo.CalcTest, which runs a changed line: not measured, the class named",
       [unmeasured(also % "x.demo.CalcTest")], section=False, old=True, lacks=["JaCoCo recorded"])
    t5("default-package-test", 0, "FINDING H1: the change's test in the default package; Surefire also runs demo.CalcTest: not measured, the class named",
       [unmeasured(also % "demo.CalcTest")], section=False, old=True, lacks=["JaCoCo recorded"])
    t5("test-pinned", None, "FINDING H1: Surefire's own <test> in the pom runs another class, not the change's: not measured, the class named",
       [unmeasured(also % "demo.OtherTest")], section=False, old=True, lacks=["JaCoCo recorded"])
    t5("no-test-class", None, "FINDING M2: the change's test file declares a class of another name, so no test runs: said so, not a list of other causes",
       [unmeasured("JaCoCo's agent wrote no data: Maven's log of the module names no test class that Surefire ran\n")], section=False, old=True, lacks=["argLine set without"])
    t5("text-block", 0, "FINDING H2: a text block holding a package line in a class of the default package: measured, the report's class found",
       [LINES + "\n  JaCoCo recorded a run of 1 of the 1 changed line it lists, in 1 file\n"], lacks=["does not list it"])
    t5("upstream-skip", None, "FINDING M1: JaCoCo skipped in an upstream module is not given as the reason the measured module has no data",
       [OLD_LINE + "  - the changed lines of Java files in the Maven module core: not measured: JaCoCo's agent wrote no data: Maven's log names test classes that Surefire ran"],
       section=False, old=True, lacks=["JaCoCo was skipped", "skips JaCoCo"])

    # ---- QE round 2 of round 5: test classes run in a module the measured one needs, a guess at skipTests, Surefire's own words for the class ----
    Q6 = {}

    def qe6(name, base, change, **kw):
        r = shape("qe6-" + name, base, change, **kw)
        Q6[name] = r
        return r

    def t6(n, code, *a, **k):
        return lines(Q6.get(n), "QE6 " + n + ": " + a[0], code, *a[1:], **k)

    def child6(art, props="", surefire="", deps="", parent=False, build=""):
        p = pom2(props=props, surefire=surefire, build=build).replace("<artifactId>demo</artifactId>", "<artifactId>%s</artifactId>" % art, 1).replace("<dependencies>", "<dependencies>" + deps, 1)
        return p.replace("<modelVersion>4.0.0</modelVersion>", "<modelVersion>4.0.0</modelVersion><parent><groupId>demo</groupId><artifactId>root</artifactId><version>1</version></parent>", 1) if parent else p

    root6 = ('<project xmlns="http://maven.apache.org/POM/4.0.0"><modelVersion>4.0.0</modelVersion><groupId>demo</groupId>'
             '<artifactId>root</artifactId><version>1</version><packaging>pom</packaging>%s<modules>%s</modules></project>\n')
    # a module the measured one needs compiles the same source folder, and its own demo.CalcTest (not the change's) runs a changed line
    model_ss = J5 + "class CalcTest {\n    @Test void named() { assertEquals(\"a\", Calc.name(\" a \")); }\n}\n"
    qe6("shared-source", {"model/pom.xml": child6("model", build="<sourceDirectory>../core/src/main/java</sourceDirectory>"),
                          "core/pom.xml": child6("core", deps="<dependency><groupId>demo</groupId><artifactId>model</artifactId><version>1</version></dependency>"),
                          "core/" + MAIN: BROKEN, "core/" + TEST: j5(ZERO), "model/" + TEST: model_ss},
        {"core/" + MAIN: FIXED, "core/" + TEST: j5(ZERO + HALVES)}, pom=root6 % ("", "<module>model</module><module>core</module>"))
    # the parent skips tests, the module turns them back on; its argLine leaves the agent out: the tests ran
    qe6("skip-override", {"core/pom.xml": child6("core", props="<skipTests>false</skipTests>", surefire="<configuration><argLine>-Xmx256m</argLine></configuration>", parent=True),
                          "core/" + MAIN: BROKEN, "core/" + TEST: j5(ZERO)},
        {"core/" + MAIN: FIXED, "core/" + TEST: j5(ZERO + HALVES)}, pom=root6 % ("<properties><skipTests>true</skipTests></properties>", "<module>core</module>"))
    failsafe = ('<plugin><groupId>org.apache.maven.plugins</groupId><artifactId>maven-failsafe-plugin</artifactId><version>3.5.2</version>'
                '<configuration><skipTests>true</skipTests></configuration></plugin>')
    qe6("failsafe-skip", fix[0], fix[1], pom=pom2(surefire="<configuration><argLine>-Xmx256m</argLine></configuration>", plugins=failsafe))
    phrased = ('<configuration><statelessTestsetInfoReporter implementation="org.apache.maven.plugin.surefire.extensions.junit5.JUnit5StatelessTestsetInfoReporter">'
               '<usePhrasedClassNameInRunning>true</usePhrasedClassNameInRunning></statelessTestsetInfoReporter></configuration>')
    pj5 = J5 + '@DisplayName("Calculator")\nclass CalcTest {\n%s}\n'
    qe6("phrased", {MAIN: BROKEN, TEST: pj5 % ZERO}, {MAIN: FIXED, TEST: pj5 % (ZERO + HALVES)}, pom=pom2(surefire=phrased))
    j4 = "package demo;\nimport org.junit.Test;\nimport static org.junit.Assert.*;\npublic class CalcTest {\n%s}\n"
    j4zero, j4halves = "    @Test public void zero() { assertEquals(0, Calc.half(0)); }\n", "    @Test public void halves() { assertEquals(2, Calc.half(4)); }\n"
    oldpom = (POM2.replace('<dependency><groupId>org.junit.jupiter</groupId><artifactId>junit-jupiter</artifactId><version>5.11.4</version><scope>test</scope></dependency>',
                           '<dependency><groupId>junit</groupId><artifactId>junit</artifactId><version>4.13.2</version><scope>test</scope></dependency>')
              .replace("<version>3.5.2</version>%(surefire)s", "<version>2.18.1</version>%(surefire)s")) % {"props": "", "surefire": "", "plugins": "", "build": ""}
    qe6("surefire-2.18", {MAIN: BROKEN, TEST: j4 % j4zero}, {MAIN: FIXED, TEST: j4 % (j4zero + j4halves)}, pom=oldpom)
    qe6("compile-words-fail", fix[0], {MAIN: FIXED, TEST: j5(ZERO + "    @Test void halves() { System.out.println(\"[ERROR] COMPILATION ERROR :\"); assertEquals(2, Calc.half(4)); }\n"
                                                         "    @Test void off() { assertEquals(9, Calc.half(4)); }\n")},
        pom=pom2(surefire="<configuration><testFailureIgnore>false</testFailureIgnore></configuration>"))

    t6("shared-source", None, "FINDING F5: a module the measured one needs runs its own demo.CalcTest on the same source: not measured, the module and class named",
       [OLD_LINE + "  - the changed lines of Java files in the Maven module core: not measured: Surefire also ran test classes in other modules of the run (model: demo.CalcTest), "
                   "where the check's agent writes to the same data file, and JaCoCo's data does not tell which test ran a line\n"], section=False, old=True, lacks=["JaCoCo recorded"])
    t6("skip-override", None, "FINDING F1: the parent skips tests, the module turns them on and leaves the agent out: not said to skip its tests",
       [OLD_LINE + "  - the changed lines of Java files in the Maven module core: not measured: JaCoCo's agent wrote no data: Maven's log names test classes that Surefire ran"],
       section=False, old=True, lacks=["skips its tests"])
    t6("failsafe-skip", 0, "FINDING F1: Failsafe's skipTests is not taken as Surefire's", [unmeasured(no_data)], section=False, old=True, lacks=["skips its tests"])
    t6("phrased", 0, "FINDING F2: Surefire names the class by its display name in \"Running\": measured, as \"-- in\" names the class", [measured], lacks=["not the change's"])
    t6("surefire-2.18", 0, "FINDING F3: Surefire 2.18 prints its lines without [INFO]: measured", [measured], lacks=["names no test class"])
    t6("compile-words-fail", None, "FINDING F4: a test prints COMPILATION ERROR, another fails and stops Maven: the stop is the reason, not a compile",
       [OLD_LINE + "  - the changed lines of Java files in the Maven module at the root of the repository: not measured: a test failed and Maven stopped there"],
       section=False, old=True, lacks=["do not compile"])

    passed = sum(1 for _, ok in RESULTS if ok)
    print("\nreal-Maven shapes made once more after a run that ends timed out: %d%s" % (len(AGAIN), " (%s)" % ", ".join(AGAIN) if AGAIN else ""))
    print("%d/%d real-Maven checks passed" % (passed, len(RESULTS)))
    sys.exit(0 if passed == len(RESULTS) else 1)


def containers(label):
    """The containers of this run that are still running, after a grace of up to 20 s for a watcher to end them."""
    for _ in range(20):
        r = subprocess.run(["docker", "ps", "-q", "--filter", "label=" + label], capture_output=True, text=True)
        if r.returncode == 0 and not r.stdout.split():
            return []
        time.sleep(1)
    return r.stdout.split() or ["(docker ps failed: %s)" % r.stderr.strip()]


# Before the change, locked() deadlocks on two monitors (an interrupt does not end it) and once() deadlocks when it is called a second
# time in a test JVM; items() is empty. After the change none of them hangs.
HANG_MAIN = """package demo;
public class Calc {
    private static int calls;
    public static int half(int n) { return n / %s; }
    public static int locked() {
%s    }
    public static int once() { return ++calls > 1 ? locked() : 1; }
    public static java.util.List<Integer> items() { return java.util.List.of(%s); }
    static void pause() { try { Thread.sleep(300); } catch (InterruptedException e) { } }
}
"""
DEADLOCK = """        Object a = new Object(), b = new Object();
        Thread t = new Thread(() -> { synchronized (b) { pause(); synchronized (a) { } } });
        t.setDaemon(true);
        synchronized (a) { t.start(); pause(); synchronized (b) { } }
        return 1;
"""
HUNG = HANG_MAIN % ("3", DEADLOCK, "")
MENDED = HANG_MAIN % ("2", "        return 1;\n", "1, 2")
J4H = "package demo;\nimport org.junit.*;\nimport static org.junit.Assert.*;\n"


def hangs(shape, said, pace):
    """A run before the change that does not end: its tests are run alone, one method at a time, on both sides."""
    hang, side = "src/test/java/demo/HangTest.java", "src/test/java/demo/SideTest.java"
    files = "      %s  [Maven Surefire]\n" % hang, "      %s  [Maven Surefire]\n" % side

    def bound(name, least, ending, hanging):
        """The --timeout of a shape: `least`, or more when single runs are slow on this machine now, up to 600 s. All single
        runs of a check share the time of its --timeout (Witness.Budget), so it must hold the `ending` single runs of the shape that end
        and, with hanging, the one that does not end, whose bound is ten times what the same run took after the change, at least 60 s.
        Each single run is counted at one and a half times what one took just now, as the load of a machine changes while the shape runs."""
        took = pace(name)
        if took is None:
            return least
        each = 1.5 * took
        t = min(max(least, 600), max(least, math.ceil(ending * each + (max(60, 10 * each) if hanging else 0))))
        print("%s: a single run took %.1f s now, so --timeout %d (at least %d)" % (name, took, t, least), flush=True)
        return t

    def late(body, hangers):
        """What timed out although it ends: the run of the test files after the change; and, unless hangers is None, the tests whose
        single run did not end, but those of hangers before the change, or was stopped or not made as the time for single runs was
        used up (a single run stopped with less time than the last one that ended took says that, and not that it did not end)."""
        out = ["the run after the change"] if "could not be run after the change: timed out" in body else []
        found = (re.match(r" +(\S.*?): .*(it did not end (after|before) the change within|the time for single runs was used up)", line) for line in body.splitlines())
        return out + [m.group(1) for m in found if m and hangers is not None and not (m.group(1) in hangers and m.group(3) == "before")]

    def timed(name, least, ending, hangers, make, hanging=None):
        """make(timeout) runs the shape. When a run that should end did not end, or a single run was stopped or not made as the time
        for single runs was used up, the machine was slower than measured while the shape ran: the shape is made once more, with a
        longer --timeout. Returns the --timeout and the result of the last run."""
        hanging = bool(hangers) if hanging is None else hanging
        t = bound(name, least, ending, hanging)
        result = make(t)
        slow = late(result[1], hangers) if result is not None else []
        if slow:
            t = max(bound(name, least, ending, hanging), min(max(least, 600), math.ceil(1.5 * t)))
            AGAIN.append(name)
            print("%s: made once more, with --timeout %d, as runs that should end did not end, or were stopped or not made: %s" % (name, t, ", ".join(slow)), flush=True)
            result = make(t)
        return t, result

    def alone(s):
        return ": ran alone on both sides, as before the change its file did not end within %d s\n" % s

    def was(s):
        return ": before the change the file timed out after %d s; " % s

    def unended(before, timeout, after="\n", low=60):
        return Bound(before + "it did not end before the change within ", " s" + after, low, timeout)

    j5h = J5 + "class HangTest {\n%s}\n"
    j5s = J5 + "class SideTest {\n%s}\n"
    zero5 = "    @Test void zero() { assertEquals(0, Calc.half(0)); }\n"
    more5 = zero5 + ("    @Test void halves() { assertEquals(2, Calc.half(4)); }\n    @Test void idle() { assertTrue(true); }\n"
                     "    @Test void locks() { assertEquals(1, Calc.locked()); }\n")
    side5 = "    @Test void sideZero() { assertEquals(0, Calc.half(0)); }\n"
    j4h = J4H + "public class HangTest {\n%s}\n"
    j4s = J4H + "public class SideTest {\n%s}\n"
    zero4 = "    @Test public void zero() { assertEquals(0, Calc.half(0)); }\n"
    more4 = zero4 + ("    @Test public void halves() { assertEquals(2, Calc.half(4)); }\n    @Test public void idle() { assertTrue(true); }\n"
                     "    @Test public void locks() { assertEquals(1, Calc.locked()); }\n")
    side4 = "    @Test public void sideZero() { assertEquals(0, Calc.half(0)); }\n"
    for name, h, s, zero, more, sidez, sideh in (
            ("hang5", j5h, j5s, zero5, more5, side5, "    @Test void sideHalves() { assertEquals(3, Calc.half(6)); }\n"),
            ("hang4", j4h, j4s, zero4, more4, side4, "    @Test public void sideHalves() { assertEquals(3, Calc.half(6)); }\n")):
        # single runs: in HangTest 4 methods after the change and 3 before it (locks hangs there), in SideTest 2 and 2
        t, result = timed(name, 150, 11, {"locks"}, lambda t, name=name, h=h, s=s, zero=zero, more=more, sidez=sidez, sideh=sideh: shape(
            name, {MAIN: HUNG, hang: h % zero, side: s % sidez}, {MAIN: MENDED, hang: h % more, side: s % (sidez + sideh)}, timeout=t))
        said(result,
             name + ": the run before the change does not end; each test of the file, and of the file run beside it, is run alone on both sides: the fix's tests "
             "are sensitive, a new test that passes on both sides fails the check, the test that hangs could not be judged with its bound", 1,
             ["  2 fail before the change and pass after it\n" + files[0] + "        halves" + alone(t) + files[1] + "        sideHalves" + alone(t),
              "the file reports 3 tests it did not have, and 1 of its tests does not pass on both sides, and 1 of its tests has no result before the change: at least 1 new test passes before and after. "
              "Under names the file did not have, 1 passes before and after (idle)",
              unended("  1 could not be judged\n" + files[0] + "        locks" + was(t) + "run alone (demo.HangTest#locks), ", t),
              "  2 tests that were already in the edited files pass before and after (not counted); of them, 2 ran alone on both sides, as before the change "
              "their test files did not end within %d s\n" % t],
             ["fails after", "not run now", "from run to run", "used up"], ran=False)

    kinds = J5 + "class KindsTest {\n%s}\n"
    rows = "    @ParameterizedTest @ValueSource(ints = {0, 4, 9}) void rows(int n) { assertEquals(n == 9 ? 1 : n, n == 9 ? Calc.locked() : Calc.half(n) * 2); }\n"
    nested = "    @Nested class Inner {\n        @Test void four() { assertEquals(2, Calc.half(4)); }\n    }\n"
    made = ("    @TestFactory java.util.List<DynamicTest> made() {\n        return Calc.items().stream().map(i -> DynamicTest.dynamicTest(\"item \" + i, () -> assertTrue(i > 0))).toList();\n"
            "    }\n")
    order = (J5 + "@TestMethodOrder(MethodOrderer.OrderAnnotation.class)\nclass OrderTest {\n    static boolean firstRan;\n"
             "    @Test @Order(1) void first() { firstRan = true; assertEquals(2, Calc.half(4)); }\n"
             "    @Test @Order(2) void second() { assertTrue(firstRan, \"first must run before\"); }\n}\n")
    kfile, ofile = "      src/test/java/demo/KindsTest.java  [Maven Surefire]\n", "      src/test/java/demo/OrderTest.java  [Maven Surefire]\n"
    # single runs: rows after the change (before it, it hangs), Inner, made and first on both sides, second after the change only
    t, result = timed("hang-kinds", 150, 8, {"rows(int)[%d]" % i for i in (1, 2, 3)}, lambda t: shape(
        "hang-kinds", {MAIN: HUNG}, {MAIN: MENDED, "src/test/java/demo/KindsTest.java": kinds % (rows + nested + made), "src/test/java/demo/OrderTest.java": order},
        timeout=t))
    said(result,
         "hang-kinds: rows of one method run together, so one row that hangs leaves every row of it unjudged; a nested class is run as a class of its own; "
         "a test that needs another test of its file before it could not be judged, never said to fail before; a single run that reports no test could not be judged", 0,
         ["  2 fail before the change and pass after it\n" + kfile + "        four" + alone(t) + ofile + "        first" + alone(t),
          unended("        rows(int)[3]" + was(t) + "run alone (demo.KindsTest#rows), ", t),
          unended("        rows(int)[1]" + was(t) + "run alone (demo.KindsTest#rows), ", t),
          "        second" + was(t) + "run alone after the change it failed, and with its file it passed\n",
          "        made()[1]" + was(t) + "run alone before the change, it reported no test"],
         ["second: fails", "fails after", "not run now", "used up", "new test passes"], ran=False)

    setup = J5 + "class SetupTest {\n    @BeforeAll static void ready() { Calc.locked(); }\n    @Test void a() { assertEquals(2, Calc.half(4)); }\n    @Test void b() { assertTrue(true); }\n}\n"
    sfile = "      src/test/java/demo/SetupTest.java  [Maven Surefire]\n"
    # all single runs share the 70 s of --timeout: the run of a before the change gets what its run after the change left, under 60 s when that took more than 10 s.
    # That holds on a slow machine as on a fast one, so the 70 s stay while they hold a single run twice: with less time than its run after the change took,
    # the run of a before the change is not said not to end, as its time was used up. The line of b says the one or the other, or that b was not run alone.
    t = bound("hang-before-all", 70, 2, False)
    said(shape("hang-before-all", {MAIN: HUNG}, {MAIN: MENDED, "src/test/java/demo/SetupTest.java": setup}, timeout=t),
         "hang-before-all: a set-up that hangs makes every method of its class hang alone too: none is judged", 0,
         [unended("  2 could not be judged\n" + sfile + "        a" + was(t) + "run alone (demo.SetupTest#a), ", t, low=1), "        b" + was(t)],
         ["fails before", "new test passes", "ran alone on both sides"], ran=False)

    # the run of both files after the change must end within the --timeout, and the time it gives the single runs must be used up before
    # they reach SideTest: room for 2 single runs, where HangTest alone needs 7 and one that hangs
    t, result = timed("hang-used-up", 15, 2, None, lambda t: shape(
        "hang-used-up", {MAIN: HUNG, hang: j5h % zero5, side: j5s % side5}, {MAIN: MENDED, hang: j5h % more5, side: j5s % (side5 + "    @Test void sideHalves() { assertEquals(3, Calc.half(6)); }\n")},
        timeout=t), hanging=False)
    said(result,
         "hang-used-up: what the shared time of the single runs does not reach stays as without them, with the reason", None,
         ["        sideZero" + was(t) + "it was not run alone, as the time for single runs was used up\n",
          "        sideHalves" + was(t) + "it was not run alone, as the time for single runs was used up\n"],
         ["sideHalves" + alone(t), "fails after", "not run now"], ran=False)

    once = J5 + "class OnceTest {\n%s}\n"
    twice = ("    @Test void halves() { Calc.once(); assertEquals(2, Calc.half(4)); }\n"
             "    @Test void sixes() { Calc.once(); assertEquals(3, Calc.half(6)); }\n")
    # single runs: each of the two tests on both sides, in each of the 2 runs
    t, result = timed("hang-runs-2", 40, 8, set(), lambda t: shape("hang-runs-2", {MAIN: HUNG}, {MAIN: MENDED, "src/test/java/demo/OnceTest.java": once % twice},
                                                                  runs="2", timeout=t))
    said(result,
         "hang-runs-2: with --runs 2, the single runs are made again, not the run that did not end, and the tests are sensitive in 2 of 2 runs", 0,
         ["  2 fail before the change and pass after it, in 2 of 2 runs\n      src/test/java/demo/OnceTest.java  [Maven Surefire]\n        halves" + alone(t) + "        sixes" + alone(t)],
         ["could not be judged", "from run to run"], ran=False)


HEIR = "src/test/java/demo/AbstractCalcTest.java"
HEIR_BASE = J5 + "abstract class AbstractCalcTest {\n" + ZERO + "%s}\n"
ABS = "test file declares an abstract class, whose tests are judged in the test files that extend it (not counted)\n"
# A contract test: the abstract class tests what each class that extends it gives it (half); the bug is in the code one of them uses.
BOTH_BROKEN = calc("    public static int half(int n) { return n / 3; }\n    public static int other(int n) { return n / 3; }\n")
ONE_BROKEN = calc("    public static int half(int n) { return n / 3; }\n    public static int other(int n) { return n / 2; }\n")
ONE_FIXED = calc("    public static int half(int n) { return n / 2; }\n    public static int other(int n) { return n / 3; }\n")
ALL_FIXED = calc("    public static int half(int n) { return n / 2; }\n    public static int other(int n) { return n / 2; }\n")
CONTRACT = J5 + "abstract class AbstractCalcTest {\n    abstract int half(int n);\n    @Test void zero() { assertEquals(0, half(0)); }\n%s}\n"
C_HALVES = "    @Test void halves() { assertEquals(2, half(4)); }\n"
PHRASED = POM % ('<configuration><statelessTestsetReporter implementation="org.apache.maven.plugin.surefire.extensions.junit5.JUnit5Xml30StatelessReporter">'
                 '<usePhrasedTestCaseMethodName>true</usePhrasedTestCaseMethodName></statelessTestsetReporter></configuration>')


def t(n):
    return "src/test/java/demo/%s.java" % n


def sub(name, body="", extends="AbstractCalcTest", abstract=False):
    return J5 + ("abstract " if abstract else "") + "class %s extends %s {\n%s}\n" % (name, extends, body)


def impl(cls, uses, extra=""):
    return J5 + "class %s extends AbstractCalcTest {\n    int half(int n) { return Calc.%s(n); }\n%s}\n" % (cls, uses, extra)


def via(name, of="AbstractCalcTest.java", root=""):
    return "      %ssrc/test/java/demo/%s.java  [Maven Surefire]  (runs the tests of %s)\n" % (root, name, of)


def abstract_shapes(shape, said, quiet, z4):
    """A changed abstract test class: the files of the change are judged as without it, and each class of its module that extends it and is not
    a file of the change is judged in addition, as a test file of its own."""
    runs_in = "  1 " + ABS + "      " + HEIR + "  [Maven Surefire]\n        its tests run in "
    mid = J5 + "abstract class MidCalcTest extends AbstractCalcTest {\n    @Test void mid() { assertTrue(true); }\n}\n"
    heirs = {t("ACalcTest"): sub("ACalcTest", "    @Test void own() { assertTrue(true); }\n"), t("MidCalcTest"): mid, t("BCalcTest"): sub("BCalcTest", extends="MidCalcTest")}
    said(shape("abstract-heirs", {MAIN: BROKEN, HEIR: HEIR_BASE % "", **heirs}, {MAIN: FIXED, HEIR: HEIR_BASE % HALVES}, runs="3"),
         "a JUnit 5 test added to an abstract base class with the fix fails before it and passes after it, in 3 of 3 runs, in each class that extends it, directly or "
         "through another abstract class, judged as a test file of its own", 0,
         ["  2 fail before the change and pass after it, in 3 of 3 runs\n" + via("ACalcTest") + "        halves\n" + via("BCalcTest") + "        halves\n",
          runs_in + t("ACalcTest") + ", " + t("BCalcTest") + "\n"], quiet + ("reports no tests",))

    old_heir = "src/test/java/demo/AbstractOldTest.java"
    old_base = "package demo;\nimport org.junit.Test;\nimport static org.junit.Assert.assertEquals;\npublic abstract class AbstractOldTest {\n%s}\n"
    said(shape("abstract-heirs-junit4", {MAIN: BROKEN, old_heir: old_base % z4, t("FirstOldTest"): "package demo;\npublic class FirstOldTest extends AbstractOldTest {}\n",
                                         t("SecondOldTest"): "package demo;\npublic class SecondOldTest extends AbstractOldTest {}\n"},
               {MAIN: FIXED, old_heir: old_base % (z4 + "    @Test public void halves() { assertEquals(2, Calc.half(4)); }\n")}),
         "a JUnit 4 test added to an abstract base class with the fix fails before it and passes after it in each class that extends it", 0,
         ["  2 fail before the change and pass after it\n" + via("FirstOldTest", "AbstractOldTest.java") + "        halves\n"
          + via("SecondOldTest", "AbstractOldTest.java") + "        halves\n"], quiet + ("reports no tests",))

    one, two = t("OneCalcTest"), t("TwoCalcTest")
    said(shape("contract-one-impl", {MAIN: ONE_BROKEN, HEIR: CONTRACT % "", one: impl("OneCalcTest", "half"), two: impl("TwoCalcTest", "other")},
               {MAIN: ALL_FIXED, HEIR: CONTRACT % C_HALVES}),
         "a test of an abstract base class that fails before the fix in one class that extends it and passes before and after in the other notices the fix; the other "
         "class is named as passing on both sides, and the check passes", 0,
         ["  1 fails before the change and passes after it\n" + via("OneCalcTest") + "        halves\n",
          via("TwoCalcTest") + "        halves: passes before and after here; fails before the change and passes after it in OneCalcTest\n"],
         tuple(q for q in quiet if q != "new test") + ("so it does not test the change",))

    said(shape("abstract-idle", {MAIN: BROKEN, HEIR: HEIR_BASE % "", **heirs}, {MAIN: FIXED, HEIR: HEIR_BASE % "    @Test void idle() { assertTrue(true); }\n"}),
         "a test added to an abstract base class that passes before and after in every class that extends it does not test the change, and the check fails", 1,
         ["  at least 2 new tests pass before and after, so they do not test the change\n" + via("ACalcTest"), "(idle)"],
         ["fails before the change and passes after it", "in another file that extends it (not counted)"])

    said(shape("abstract-fails-in-one", {MAIN: BOTH_BROKEN, HEIR: CONTRACT % "", one: impl("OneCalcTest", "other", "    static int halves(int n) { return n / 2; }\n"),
                                         two: impl("TwoCalcTest", "half")},
               {MAIN: ONE_FIXED, HEIR: CONTRACT % C_HALVES}),
         "a test of an abstract base class that fails after the change in one class (whose static helper has the test's name) fails the check, said of that class", 1,
         ["  1 fails after the change\n" + via("OneCalcTest") + "        halves: fails: expected: <2> but was: <1>\n",
          "  1 fails before the change and passes after it\n" + via("TwoCalcTest") + "        halves\n"])

    ybase = J5 + "abstract class AbstractOtherTest {\n    @Test void yzero() { assertEquals(0, Calc.half(0)); }\n%s}\n"
    said(shape("abstract-chain", {MAIN: BROKEN, HEIR: HEIR_BASE % "", t("MidCalcTest"): sub("MidCalcTest", abstract=True), t("ACalcTest"): sub("ACalcTest", extends="MidCalcTest"),
                                  t("BCalcTest"): sub("BCalcTest"), t("AbstractOtherTest"): ybase % "", t("COtherTest"): sub("COtherTest", extends="AbstractOtherTest")},
               {MAIN: FIXED, HEIR: HEIR_BASE % HALVES, t("MidCalcTest"): sub("MidCalcTest", "    @Test void mhalves() { assertEquals(2, Calc.half(4)); }\n", abstract=True),
                t("AbstractOtherTest"): ybase % "    @Test void yhalves() { assertEquals(2, Calc.half(4)); }\n"}),
         "edited abstract classes one above the other and side by side: each class that runs their tests is judged once, and no case is said twice", 0,
         ["  4 fail before the change and pass after it\n" + via("ACalcTest", "AbstractCalcTest.java and MidCalcTest.java") + "        halves\n        mhalves\n"
          + via("BCalcTest") + "        halves\n" + via("COtherTest", "AbstractOtherTest.java") + "        yhalves\n", "  3 test files declare abstract classes"], quiet)

    keep = "    @Test void keep() { assertTrue(true); }\n"
    lost1 = "the file as it was passed 2 of its tests, and after the change it runs 1: at least 1 test that ran before the change does not run now"
    sibling = {t("ACalcTest"): sub("ACalcTest"), t("BCalcTest"): sub("BCalcTest", "    @Test void own() { assertEquals(2, Calc.half(4)); }\n")}
    said(shape("abstract-removed", {MAIN: BROKEN, HEIR: HEIR_BASE % keep, **sibling}, {MAIN: FIXED, HEIR: HEIR_BASE % ""}),
         "a test the change takes out of an abstract base class ran before and does not run now in a class that extends it, though another class that runs it has its own "
         "test that failed as it was", 1, ["  at least 1 test that ran before the change does not run now\n" + via("ACalcTest") + "        " + lost1 + " (no longer reported: keep)\n"])
    said(shape("abstract-disabled", {MAIN: FIXED, HEIR: HEIR_BASE % HALVES, t("ACalcTest"): sub("ACalcTest")}, {HEIR: HEIR_BASE % ("    @Disabled(\"later\")\n" + HALVES)}),
         "a test of an abstract base class switched off: the integrity scan fails the check already, so the class that extends it is not run, as on main", 1,
         ["      " + HEIR + "  [Maven Surefire]\n        the file ran after the change and reports no tests\n", "PROBLEM  test switched off: " + HEIR], ["runs the tests of"])
    said(shape("abstract-assumed", {MAIN: FIXED, HEIR: HEIR_BASE % HALVES, t("ACalcTest"): sub("ACalcTest")},
               {HEIR: HEIR_BASE % "    @Test void halves() {\n        assumeTrue(false);\n        assertEquals(2, Calc.half(4));\n    }\n"}),
         "a test of an abstract base class switched off by an assumption that never holds (the integrity scan only notes it) is a test that ran and does not run now, "
         "in the class that runs it", 1, [via("ACalcTest") + "        " + lost1 + " (skipped now under a name that ran before: halves)\n"])
    said(shape("abstract-renamed", {MAIN: FIXED, HEIR: HEIR_BASE % HALVES, t("ACalcTest"): sub("ACalcTest")}, {HEIR: HEIR_BASE % HALVES.replace("halves()", "halvesRenamed()")}),
         "a test of an abstract base class renamed: as in a concrete file, the reports cannot tell a rename from a test deleted and another written", 0,
         [via("ACalcTest") + "        halvesRenamed: passes before and after, but it cannot be told whether it is a new test",
          "The reports cannot tell a test renamed from a test deleted and another written"], ["not run now", "new tests pass", "new test passes"])

    taken = "    @Test void keep() { assertEquals(1, Calc.half(4)); }\n"
    said(shape("abstract-taken-out", {MAIN: BROKEN, HEIR: HEIR_BASE % taken, t("ACalcTest"): sub("ACalcTest"), t("BCalcTest"): sub("BCalcTest")}, {MAIN: FIXED, HEIR: HEIR_BASE % ""}),
         "an old test of an abstract base class that the fix breaks and the change takes out is found in each class that extends it, run as it was beside the base class "
         "as it was, on the code after the change", 1,
         ["  2 tests passed before the change and fail on the code after it as the test was, and the change took them out of the way: removed, renamed or switched off\n"
          + via("ACalcTest") + "        keep: passed before the change; as the test was, on the code after the change keep fails: expected: <1> but was: <2>. The edited file "
          "does not report it now\n"])

    said(shape("made-abstract", {MAIN: BROKEN, TEST: j5(ZERO + HALVES.replace("2", "1"))},
               {MAIN: FIXED, TEST: J5 + "abstract class CalcTest {\n" + ZERO + HALVES.replace("2", "1") + "}\n"}),
         "a concrete test class made abstract that nothing extends: its tests ran before and do not run now, and one the fix breaks was taken out of the way, as before", 1,
         ["passed before the change; as the test was, on the code after the change halves fails", "does not run now"], ["its tests run in"])
    said(shape("sub-made-abstract", {MAIN: BROKEN, HEIR: HEIR_BASE % keep, t("ACalcTest"): sub("ACalcTest")},
               {MAIN: FIXED, HEIR: HEIR_BASE % "", t("ACalcTest"): sub("ACalcTest", abstract=True)}),
         "a test taken out of an abstract base class whose only subclass the change makes abstract too: the tests that ran do not run now", 1,
         ["      " + t("ACalcTest") + "  [Maven Surefire]\n        the file as it was passed 2 of its tests, and after the change it runs 0: at least 2 tests that ran before the "
          "change do not run now (no longer reported: keep, zero)"])

    own_check = "    @Test void check() { assertEquals(2, Calc.half(4)); }\n"
    helper = "    protected void check(int n) { assertEquals(n, Calc.half(n * 2)); }\n"
    said(shape("helper-name", {MAIN: FIXED, HEIR: HEIR_BASE % "", t("ACalcTest"): sub("ACalcTest", own_check)},
               {MAIN: FIXED.replace("s == null", "(s == null)"), HEIR: HEIR_BASE % helper}),
         "a helper added to an abstract base class under the name of a test of a class that extends it: that class's test is its own, already there, as in a concrete file", 0,
         ["  2 tests that were already in the files that extend an abstract test file of the change pass before and after (not counted)", runs_in + t("ACalcTest") + "\n"], quiet)
    said(shape("helper-name-sensitive", {MAIN: BROKEN, HEIR: HEIR_BASE % "", t("ACalcTest"): sub("ACalcTest", own_check)}, {MAIN: FIXED, HEIR: HEIR_BASE % helper}),
         "the same, with the fix: that class's own test fails before the change and passes after it, as an old test of an edited concrete file does", 0,
         ["  1 fails before the change and passes after it\n" + via("ACalcTest") + "        check\n"], quiet)
    said(shape("overload-in-sub", {MAIN: BOTH_BROKEN, HEIR: CONTRACT % "", one: impl("OneCalcTest", "half", "    @Test void halves(TestInfo i) { assertTrue(true); }\n"),
                                   two: impl("TwoCalcTest", "other")}, {MAIN: ALL_FIXED, HEIR: CONTRACT % C_HALVES}),
         "a test added to an abstract base class beside a test of its name and other parameters in a class that extends it: Surefire reports them under other "
         "names, the old one passes on both sides, and the new one fails before the change and passes after it in each class", 0,
         ["  2 fail before the change and pass after it\n" + via("OneCalcTest") + "        halves\n" + via("TwoCalcTest") + "        halves\n",
          "  3 tests that were already in the files that extend an abstract test file of the change pass before and after (not counted)"], quiet)
    said(shape("two-files-helper", {MAIN: BROKEN, HEIR: HEIR_BASE % "", t("MidCalcTest"): sub("MidCalcTest", abstract=True), t("ACalcTest"): sub("ACalcTest", extends="MidCalcTest")},
               {MAIN: FIXED, HEIR: HEIR_BASE % HALVES,
                t("MidCalcTest"): sub("MidCalcTest", "    void halves(int n) { }\n    @Test void mzero() { assertEquals(0, Calc.half(1)); }\n", abstract=True)}),
         "two edited abstract classes, one above the other, a helper of the lower named as a test of the upper: the class below runs both; the new test that passes before and "
         "after does not test the change", 1,
         ["  1 fails before the change and passes after it\n" + via("ACalcTest", "AbstractCalcTest.java and MidCalcTest.java") + "        halves\n", "(mzero)"])

    named = '    @Test @DisplayName("halves a number") void halves() { assertEquals(2, half(4)); }\n'
    said(shape("display-name-fails", {MAIN: BOTH_BROKEN, HEIR: CONTRACT % "", one: impl("OneCalcTest", "other"), two: impl("TwoCalcTest", "half")},
               {MAIN: ONE_FIXED, HEIR: CONTRACT % named}, pom=PHRASED),
         "a test of an abstract base class reported by its display name, failing after the change in one class, fails the check, said of that class", 1,
         ["  1 fails after the change\n" + via("OneCalcTest") + "        halves a number: fails: expected: <2> but was: <1>\n"])
    idle_named = '    @Test @DisplayName("idle check") void idle() { assertTrue(true); }\n'
    said(shape("display-idle", {MAIN: BROKEN, HEIR: HEIR_BASE % "", t("ACalcTest"): sub("ACalcTest")}, {MAIN: FIXED, HEIR: HEIR_BASE % idle_named}, pom=PHRASED),
         "a test of an abstract base class reported by its display name that passes before and after does not test the change", 1,
         ["  at least 1 new test passes before and after, so it does not test the change\n" + via("ACalcTest"), "(idle check)"])
    said(shape("display-removed", {MAIN: BROKEN, HEIR: HEIR_BASE % idle_named, t("ACalcTest"): sub("ACalcTest")}, {MAIN: FIXED, HEIR: HEIR_BASE % ""}, pom=PHRASED),
         "a test of an abstract base class reported by its display name and taken out ran before and does not run now", 1,
         [via("ACalcTest") + "        " + lost1 + " (no longer reported: idle check)\n"])

    said(shape("abstract-heir-in-change", {MAIN: BROKEN, HEIR: HEIR_BASE % "", t("ACalcTest"): sub("ACalcTest"), t("BCalcTest"): sub("BCalcTest")},
               {MAIN: FIXED, HEIR: HEIR_BASE % HALVES, t("ACalcTest"): sub("ACalcTest", "    // touched\n")}),
         "a class that extends the abstract base class and is itself in the change is judged once, as a file of the change, as without the files that extend "
         "it; the other class is judged in addition", 0,
         ["  2 fail before the change and pass after it\n      " + t("ACalcTest") + "  [Maven Surefire]\n        halves\n" + via("BCalcTest") + "        halves\n",
          runs_in + t("BCalcTest") + "\n"], quiet)

    parent = ('<project xmlns="http://maven.apache.org/POM/4.0.0"><modelVersion>4.0.0</modelVersion><groupId>demo</groupId>'
              '<artifactId>parent</artifactId><version>1</version><packaging>pom</packaging><modules><module>core</module><module>app</module></modules></project>\n')
    mm0, mm1 = {}, {}
    for m in ("core", "app"):
        mm0.update({m + "/pom.xml": (POM % "").replace("<artifactId>demo</artifactId>", "<artifactId>%s</artifactId>" % m), m + "/" + MAIN: ONE_BROKEN,
                    m + "/" + HEIR: CONTRACT % "", m + "/" + one: impl("OneCalcTest", "half")})
        mm1.update({m + "/" + MAIN: ALL_FIXED, m + "/" + HEIR: CONTRACT % C_HALVES})
    mm1["app/" + one] = impl("OneCalcTest", "half", "    // touched\n")
    said(shape("abstract-modules", mm0, mm1, pom=parent),
         "in a multi-module build, each module's abstract base class runs in its own module's classes; a changed class of one module does not stand for the class of "
         "the same name in another, and where the only class that extends it is a file of the change, the abstract file keeps its line", 0,
         [via("OneCalcTest", root="core/") + "        halves\n", "      app/" + one + "  [Maven Surefire]\n        halves\n",
          "        its tests run in core/" + one + "\n", "      app/" + HEIR + "  [Maven Surefire]\n        the file ran after the change and reports no tests\n"],
         tuple(q for q in quiet if q != "could not be judged") + ("its tests run in app/",))

    idle = "    @Test void idle() { assertTrue(true); }\n"
    stray = {"target/test-classes/README.class": b"not a class\n",
             "target/test-classes/demo/ZCalcTest.class": class_head("demo/ZCalcTest", "demo/AbstractCalcTest", 0x0021)}
    said(shape("junk-and-stray-class", {MAIN: BROKEN, HEIR: HEIR_BASE % "", t("ACalcTest"): sub("ACalcTest")}, {MAIN: FIXED, HEIR: HEIR_BASE % idle, **stray},
               ignore="target/surefire-reports/\n"),
         "a file under target/test-classes in the change, not a class file or a compiled class without a source, changes nothing: the new test that proves nothing is seen", 1,
         ["  at least 1 new test passes before and after, so it does not test the change\n" + via("ACalcTest"), "(idle)", runs_in + t("ACalcTest") + "\n"],
         ["ZCalcTest", "README", "cannot be read"])

    lone = J5 + "abstract class LoneCalcTest {\n" + ZERO + "%s}\n"
    said(shape("abstract-alone", {MAIN: BROKEN, t("LoneCalcTest"): lone % ""}, {MAIN: FIXED, t("LoneCalcTest"): lone % HALVES}),
         "a test added to an abstract base class that nothing extends could not be judged, and the line says why", 0,
         ["  1 could not be judged\n      " + t("LoneCalcTest") + "  [Maven Surefire]\n        the file ran after the change and reports no tests: it declares an abstract "
          "class, whose tests run only in the classes that extend it, and no test class of its module extends it (a class of another module is not looked for)\n"], ["fails before the change and passes after it", "new test passes"])

    nested_line = ". Tests of a nested class of it ran in those files and are not judged: "
    abs_file = "      " + HEIR + "  [Maven Surefire]\n"
    inner = J5 + "abstract class AbstractCalcTest {\n" + ZERO + "    @Nested class InnerTest {\n        @Test void inner() { assertEquals(0, Calc.half(1)); }\n%s    }\n}\n"
    idle_in = "        @Test void idle() { assertTrue(true); }\n"
    said(shape("abstract-nested-idle", {MAIN: BROKEN, HEIR: inner % "", t("ACalcTest"): sub("ACalcTest"), t("BCalcTest"): sub("BCalcTest")}, {MAIN: FIXED, HEIR: inner % idle_in}),
         "a JUnit 5 @Nested class of an abstract base class runs in each class that extends it, under its own name, which does not say which class ran it: its "
         "tests are given to no file and not judged, and the base class's line names them (a limit: the idle nested test is not seen, as on main)", 0,
         [runs_in + t("ACalcTest") + ", " + t("BCalcTest") + nested_line + "AbstractCalcTest$InnerTest.idle, AbstractCalcTest$InnerTest.inner\n"],
         ["could not be judged", "so it does not test the change", "more than one test"])
    bad_in = "        @Test void bad() { assertEquals(3, Calc.half(4)); }\n"
    said(shape("abstract-nested-fails", {MAIN: BROKEN, HEIR: inner % "", t("ACalcTest"): sub("ACalcTest")},
               {MAIN: FIXED, HEIR: inner % bad_in, t("ACalcTest"): sub("ACalcTest", "    // touched\n")}),
         "a @Nested test of an abstract base class that fails after the change fails the check, said of the base class", 1,
         ["  1 fails after the change\n" + abs_file + "        bad: fails: expected: <3> but was: <2>\n"])
    said(shape("abstract-nested-removed", {MAIN: BROKEN, HEIR: inner % "        @Test void keep() { assertTrue(true); }\n", t("ACalcTest"): sub("ACalcTest")},
               {MAIN: FIXED, HEIR: inner % ""}),
         "a @Nested test taken out of an abstract base class, no class that extends it in the change: not judged, as on main, and named on the base class's line", 0,
         [runs_in + t("ACalcTest") + nested_line + "AbstractCalcTest$InnerTest.inner, AbstractCalcTest$InnerTest.keep\n"], ["not run now", "could not be judged"])
    said(shape("abstract-nested-removed-heir-in-change", {MAIN: BROKEN, HEIR: inner % "        @Test void keep() { assertTrue(true); }\n", t("ACalcTest"): sub("ACalcTest")},
               {MAIN: FIXED, HEIR: inner % "", t("ACalcTest"): sub("ACalcTest", "    // touched\n")}),
         "the same with the class that extends it in the change: as on main, the nested cases it runs beside the base class are the base class's, and the fourth "
         "run, with the base class alone as it was, reports none of them, so whether the change took one away could not be judged", 0,
         [abs_file + "        the old tests could not all be judged on the code after the change"], ["its tests run in"])
    mid_nested = J5 + "abstract class MidCalcTest extends AbstractCalcTest {\n    @Nested class InnerTest {\n        @Test void inner() { assertEquals(0, Calc.half(1)); }\n%s    }\n}\n"
    said(shape("abstract-nested-mid", {MAIN: BROKEN, HEIR: HEIR_BASE % "", t("MidCalcTest"): mid_nested % "", t("ACalcTest"): sub("ACalcTest", extends="MidCalcTest")},
               {MAIN: FIXED, HEIR: HEIR_BASE % HALVES, t("MidCalcTest"): mid_nested % bad_in, t("ACalcTest"): sub("ACalcTest", "    // touched\n", extends="MidCalcTest")}),
         "a failing @Nested test of a changed abstract class between the base class and the class that runs it fails the check, said of that class's file", 1,
         ["  1 fails after the change\n      " + t("MidCalcTest") + "  [Maven Surefire]\n        bad: fails: expected: <3> but was: <2>\n"], ran=False)
    nc = (J5 + "abstract class AbstractCalcTest {\n    abstract int half(int n);\n    boolean on() { return true; }\n    @Nested class InnerTest {\n"
          "        @Test void zero() { assertEquals(0, half(0)); }\n%s    }\n}\n")
    skippy = "        @Test void halves() { assumeTrue(on()); assertEquals(2, half(4)); }\n"
    said(shape("abstract-nested-copies-differ", {MAIN: BOTH_BROKEN, HEIR: nc % "", one: impl("OneCalcTest", "other"),
                                                 two: impl("TwoCalcTest", "half", "    boolean on() { return false; }\n")},
               {MAIN: ONE_FIXED, HEIR: nc % skippy}),
         "a @Nested test of an abstract base class that fails after the change in one class and is skipped in the other, no such class in the change: not judged, "
         "as on main (a limit), and named on the base class's line; the classes that extend it, with no test of their own, ran in a build that failed, so they "
         "could not be judged", 0,
         [runs_in + one + ", " + two + nested_line + "AbstractCalcTest$InnerTest.halves, AbstractCalcTest$InnerTest.zero\n",
          via("OneCalcTest") + "        could not be run after the change: did not run (Maven exit 1"], ["fails after the change"], ran=False)
    said(shape("abstract-nested-copies-differ-in-change", {MAIN: BOTH_BROKEN, HEIR: nc % "", one: impl("OneCalcTest", "other"),
                                                           two: impl("TwoCalcTest", "half", "    boolean on() { return false; }\n")},
               {MAIN: ONE_FIXED, HEIR: nc % skippy, one: impl("OneCalcTest", "other", "    // touched\n")}),
         "the same with the class where it fails in the change: as on main, the nested test it runs beside the base class is the base class's, and it fails", 1,
         ["  1 fails after the change\n" + abs_file + "        halves: fails: expected: <2> but was: <1>\n"], ran=False)
    cn = J5 + "%sclass CalcTest {\n    @Nested class InnerTest {\n        @Test void four() { assertEquals(2, Calc.half(4)); }\n%s    }\n}\n"
    said(shape("made-abstract-nested-idle", {MAIN: FIXED, TEST: cn % ("", ""), t("ACalcTest"): J5 + "class ACalcTest extends CalcTest {}\n"}, {TEST: cn % ("abstract ", idle_in)}),
         "a test class with a @Nested class made abstract while a class extends it, and an idle nested test added: judged as before, the class runs nothing "
         "after the change, so the tests it ran do not run now", 1,
         ["the file as it was passed 1 of its tests, and after the change it runs 0: at least 1 test that ran before the change does not run now (no longer reported: four)"],
         ["more than one test", "new test", "its tests run in"])
    j4m = "package demo;\nimport org.junit.Test;\nimport static org.junit.Assert.*;\n"
    j4c = j4m + "public abstract class AbstractCalcTest {\n    protected abstract int half(int n);\n    @Test public void zero() { assertEquals(0, half(0)); }\n%s}\n"
    said(shape("junit4-mid-shadow", {MAIN: ONE_BROKEN, HEIR: j4c % "",
                                     one: j4m + "public class OneCalcTest extends AbstractCalcTest {\n    protected int half(int n) { return Calc.other(n); }\n}\n",
                                     t("MidCalcTest"): j4m + "public abstract class MidCalcTest extends AbstractCalcTest {\n    public void halves() { assertEquals(2, Calc.half(4)); }\n}\n",
                                     two: j4m + "public class TwoCalcTest extends MidCalcTest {\n    protected int half(int n) { return Calc.other(n); }\n}\n"},
               {MAIN: ALL_FIXED, HEIR: j4c % "    @Test public void halves() { }\n"}),
         "an empty JUnit 4 test added to an abstract base class, where a class between, untouched, declares a method of its name that JUnit 4 runs in its place: "
         "the class below it notices the change, and the other class's pass is not excused by it", 1,
         ["  1 fails before the change and passes after it\n" + via("TwoCalcTest") + "        halves\n", "so it does not test the change\n" + via("OneCalcTest")],
         ["in another file that extends it (not counted)"])
    static = J5 + "abstract class AbstractCalcTest {\n" + ZERO + "    static class InnerTest {\n        @Test void inner() { assertEquals(0, Calc.half(1)); }\n%s    }\n}\n"
    said(shape("abstract-nested-static", {MAIN: BROKEN, HEIR: static % "", t("ACalcTest"): sub("ACalcTest")}, {MAIN: FIXED, HEIR: static % idle_in}),
         "a JUnit 5 static nested class of an abstract base class is not run by Surefire at all: nothing is said of its tests", 0,
         [runs_in + t("ACalcTest") + "\n"], ["could not be judged", "new test", "not judged", "        idle"])
    old_nested = ("package demo;\nimport org.junit.Test;\nimport static org.junit.Assert.*;\npublic abstract class AbstractOldTest {\n" + z4
                  + "    public static class OldInner {\n        @Test public void inner() { assertEquals(0, Calc.half(1)); }\n%s    }\n}\n")
    said(shape("abstract-nested-junit4", {MAIN: BROKEN, "src/test/java/demo/AbstractOldTest.java": old_nested % "",
                                          t("FirstOldTest"): "package demo;\npublic class FirstOldTest extends AbstractOldTest {}\n"},
               {MAIN: FIXED, "src/test/java/demo/AbstractOldTest.java": old_nested % "        @Test public void idle() { assertTrue(true); }\n"}),
         "a JUnit 4 static nested class of an abstract base class is not run by Surefire at all: nothing is said of its tests", 0,
         ["      src/test/java/demo/AbstractOldTest.java  [Maven Surefire]\n        its tests run in " + t("FirstOldTest") + "\n"],
         ["could not be judged", "new test", "not judged", "        idle"])

    j4 = "package demo;\nimport org.junit.Test;\nimport static org.junit.Assert.*;\n"
    j4_abs = j4 + "public abstract class AbstractCalcTest {\n    @Test public void zero() { assertEquals(0, Calc.half(0)); }\n%s}\n"
    said(shape("junit4-shadow", {MAIN: BROKEN, HEIR: j4_abs % "", t("ACalcTest"): j4 + "public class ACalcTest extends AbstractCalcTest {}\n",
                                 t("BCalcTest"): j4 + "public class BCalcTest extends AbstractCalcTest {\n    public void check() { assertEquals(2, Calc.half(4)); }\n}\n"},
               {MAIN: FIXED, HEIR: j4_abs % "    @Test public void check() { }\n"}),
         "an empty JUnit 4 test added to an abstract base class, where one class that extends it has a method of its name that JUnit 4 runs in its place: in that class "
         "it fails before and passes after; in the other it passes before and after, is not excused by the first, and the check fails", 1,
         ["  1 fails before the change and passes after it\n" + via("BCalcTest") + "        check\n",
          "  at least 1 new test passes before and after, so it does not test the change\n" + via("ACalcTest")], ["in another file that extends it (not counted)"])

    body = "    @Test void zero() { assertEquals(0, Calc.half(0)); }\n    @Test void halves() { assertEquals(2, Calc.half(4)); }\n"
    said(shape("made-abstract-heir", {MAIN: FIXED, TEST: j5(body), t("ACalcTest"): J5 + "class ACalcTest extends CalcTest {}\n"},
               {TEST: J5 + "abstract class CalcTest {\n" + body + "}\n"}),
         "a concrete test class made abstract while a class still extends it: judged as before, its tests do not run now, and the check fails", 1,
         ["at least 2 tests that ran before the change do not run now"], ["its tests run in", "runs the tests of"])
    cx = J5 + "%sclass CalcTest {\n    int n() { return 0; }\n    @Nested class InnerTest {\n        @Test void t() { assertEquals(n() / 2, Calc.half(n())); }\n    }\n}\n"
    said(shape("made-abstract-copy-fails-old", {MAIN: BROKEN, TEST: cx % "", t("ACalcTest"): J5 + "class ACalcTest extends CalcTest {\n    int n() { return 4; }\n}\n"},
               {MAIN: FIXED, TEST: cx % "abstract "}),
         "a class made abstract whose nested test failed as it was in the class that extends it: judged as before, the class's own run of it does not run now", 1,
         ["at least 1 test that ran before the change does not run now (no longer reported: t)"], ["its tests run in", "runs the tests of"])
    two_n = (J5 + "abstract class AbstractCalcTest {\n    @Nested class AInnerTest {\n        @Test void zero() { assertEquals(0, Calc.half(0)); }\n%s    }\n"
             "    @Nested class BInnerTest {\n        @Test void zero() { assertEquals(0, Calc.half(0)); }\n%s    }\n}\n")
    said(shape("abstract-two-nested-same-method", {MAIN: BROKEN, HEIR: two_n % ("", ""), t("ACalcTest"): sub("ACalcTest"), t("BCalcTest"): sub("BCalcTest")},
               {MAIN: FIXED, HEIR: two_n % ("        @Test void t() { assertEquals(2, Calc.half(4)); }\n", "        @Test void t() { assertTrue(true); }\n")}),
         "two @Nested classes of an abstract base class each get a new test of one method name: named on the base class's line by class and name, not judged", 0,
         [nested_line + "AbstractCalcTest$AInnerTest.t, AbstractCalcTest$AInnerTest.zero, AbstractCalcTest$BInnerTest.t, AbstractCalcTest$BInnerTest.zero\n"],
         ["fails before the change and passes after it"])
    twice = FIXED[:-2] + "    public static int twice(int n) { return n * 2; }\n}\n"
    for n in (7, 20):
        many = {t("H%dCalcTest" % i): sub("H%dCalcTest" % i) for i in range(1, n + 1)}
        said(shape("alone-cap-%d-heirs" % n, {MAIN: FIXED, HEIR: HEIR_BASE % "", TEST: j5(ZERO), **many},
                   {MAIN: twice, HEIR: HEIR_BASE % "    @Test void twice() { assertEquals(4, Calc.twice(2)); }\n", TEST: j5(ZERO + "    @Test void idle() { assertTrue(true); }\n")}),
             "an abstract base class whose new test uses code that did not exist, extended by %d classes, beside a changed file with an idle new test: the files that "
             "extend it run alone with it, as one, so the idle test is seen as on a change without them" % n, 1,
             ["  at least 1 new test passes before and after, so it does not test the change\n      " + TEST + "  [Maven Surefire]\n", "(idle)"])

    said(shape("abstract-beside-failing", {MAIN: BROKEN, HEIR: HEIR_BASE % "", t("ACalcTest"): sub("ACalcTest"), TEST: j5(ZERO)},
               {MAIN: FIXED, HEIR: HEIR_BASE % HALVES, TEST: j5(ZERO + "    @Test void wrong() { assertEquals(3, Calc.half(4)); }\n")}),
         "an abstract base class beside a changed test file whose new test fails: the build of that call fails, so the base class keeps main's line that it did not "
         "run, and as the check fails already, the class that extends it is not run", 1,
         ["  1 fails after the change\n      " + TEST + "  [Maven Surefire]\n        wrong: fails", abs_file + "        could not be run after the change: did not run (Maven exit 1"],
         ["its tests run in", "runs the tests of"], ran=False)


def qe_shapes(shape, said):
    """Shapes from QE's rounds against an earlier design that put the files that extend an abstract file into the runs of the files of the change:
    each found a change where the check passed and main's failed. Here each must end as main ends, the files of the change said as main says them."""
    a = t("ACalcTest")
    idle = "        @Test void idle() { assertTrue(true); }\n"
    note = "    // a note\n"
    heir_a = J5 + "class ACalcTest extends CalcTest {}\n"
    below = J5 + "%sclass CalcTest extends AbstractCalcTest {\n    @Nested class InnerTest {\n        @Test void four() { assertEquals(2, Calc.half(4)); }\n%s    }\n}\n"
    said(shape("qe-concrete-nested-under-abs", {MAIN: FIXED, HEIR: HEIR_BASE % "", TEST: below % ("", ""), a: heir_a}, {HEIR: HEIR_BASE % note, TEST: below % ("", idle)}),
         "a concrete file of the change with an idle @Nested test added, below a changed abstract file, extended by a class the change does not touch: the idle test "
         "fails the check, as on main, and so the class that extends it is not run", 1, ["at least 1 new test passes before and after, so it does not test the change\n" + "      " + TEST + "  [Maven Surefire]\n", "(idle)",
                                                "      " + HEIR + "  [Maven Surefire]\n" + "        the file ran after the change and reports no tests\n"], ["runs the tests of"])
    said(shape("qe-concrete-nested-removed-under-abs", {MAIN: FIXED, HEIR: HEIR_BASE % "", TEST: below % ("", "        @Test void keep() { assertTrue(true); }\n"), a: heir_a},
               {HEIR: HEIR_BASE % note, TEST: below % ("", "")}),
         "the same with a @Nested test taken out: it ran before and does not run now, as on main", 1, ["the file as it was passed 3 of its tests, and after the change it runs 2: at least 1 test that ran before the change does not run now (no longer reported: keep)"])
    said(shape("qe-made-abstract-under-abs", {MAIN: FIXED, HEIR: HEIR_BASE % "", TEST: below % ("", ""), a: heir_a}, {HEIR: HEIR_BASE % note, TEST: below % ("abstract ", "")}),
         "a file made abstract below a changed abstract file, still extended: judged as main judges it, its tests do not run now", 1, ["      " + TEST + "  [Maven Surefire]\n" + "        the file as it was passed 2 of its tests, and after the change it runs 0: at least 2 tests that ran before the change do not run now "
          "(no longer reported: zero, four)\n", "      " + HEIR + "  [Maven Surefire]\n" + "        the file ran after the change and reports no tests\n"], ["runs the tests of"])
    cn = J5 + "%sclass CalcTest {\n    @Nested class InnerTest {\n        @Test void four() { assertEquals(2, Calc.half(4)); }\n%s    }\n}\n"
    fake = {"target/test-classes/demo/CalcTest.class": class_head("demo/CalcTest", "java/lang/Object", 0x0421),
            "target/test-classes/demo/ACalcTest.class": class_head("demo/ACalcTest", "demo/CalcTest", 0x0020)}
    reloc = POM.replace("<build><plugins>", "<build><testOutputDirectory>out/test-classes</testOutputDirectory><plugins>") % ""
    ign = "out/\ntarget/classes/\ntarget/surefire-reports/\ntarget/maven-status/\ntarget/generated-test-sources/\ntarget/generated-sources/\ntarget/maven-archiver/\n"
    said(shape("qe-reloc-made-abstract-nested", {MAIN: FIXED, TEST: cn % ("", ""), a: heir_a, **fake}, {TEST: cn % ("abstract ", "")}, pom=reloc, ignore=ign),
         "a class made abstract, where the build writes its classes to out/ and the repository holds class files under target/test-classes that say it was abstract: "
         "those class files are never read, and the class is judged as main judges it", 1, ["      " + TEST + "  [Maven Surefire]\n" + "        the file as it was passed 1 of its tests, and after the change it runs 0: at least 1 test that ran before the change does not run now "
          "(no longer reported: four)\n"], ["runs the tests of"])
    absn = J5 + "abstract class AbstractCalcTest {\n    @Nested class InnerTest {\n        @Test void zero() { assertEquals(0, Calc.half(0)); }\n%s    }\n}\n"
    fake2 = {"target/test-classes/demo/AbstractCalcTest.class": class_head("demo/AbstractCalcTest", "java/lang/Object", 0x0420),
             "target/test-classes/demo/ACalcTest.class": class_head("demo/ACalcTest", "demo/AbstractCalcTest", 0x0020)}
    said(shape("qe-reloc-fake-heir", {MAIN: BROKEN, HEIR: absn % "", a: J5 + "class ACalcTest {\n    @Test void a() { assertTrue(true); }\n}\n", **fake2},
               {MAIN: FIXED, HEIR: absn % "        @Test void bad() { assertEquals(3, Calc.half(4)); }\n"}, pom=reloc, ignore=ign),
         "an abstract file whose only heir a committed class file claims, where the build writes its classes to out/: no file is run for it, as on main, and its line says why",
         0, ["  1 could not be judged\n" + "      " + HEIR + "  [Maven Surefire]\n" + "        the file ran after the change and reports no tests: the test files that extend it, if its "
             "class is abstract, were not looked for: there are no compiled tests under target/test-classes of its module, or they are behind a link\n"], ["runs the tests of", "its tests run in"])
    cx = J5 + "%sclass CalcTest {\n    int n() { return 0; }\n%s    @Nested class InnerTest {\n        @Test void t() { assertEquals(n() / 2, Calc.half(n())); }\n%s    }\n}\n"
    own = "    @Test void own() { assertEquals(0, Calc.half(0)); }\n"
    said(shape("qe-made-abstract-copy-fails-old", {MAIN: BROKEN, TEST: cx % ("", own, ""), a: J5 + "class ACalcTest extends CalcTest {\n    int n() { return 4; }\n}\n"},
               {MAIN: FIXED, TEST: cx % ("abstract ", own, "")}),
         "a class made abstract whose class that extends it ran a copy of its nested test that failed as it was: judged as main judges it", 1, ["      " + TEST + "  [Maven Surefire]\n" + "        the file as it was passed 2 of its tests, and after the change it runs 0: at least 2 tests that ran before the change do not run now "
          "(no longer reported: own, t)\n"], ["runs the tests of"])
    cs = J5 + "%sclass CalcTest {\n    boolean on() { return true; }\n    @Nested class InnerTest {\n        @Test void t() { assumeTrue(on()); assertEquals(0, Calc.half(0)); }\n%s    }\n}\n"
    said(shape("qe-made-abstract-copy-skipped-old", {MAIN: FIXED, TEST: cs % ("", ""), a: J5 + "class ACalcTest extends CalcTest {\n    boolean on() { return false; }\n}\n"},
               {TEST: cs % ("abstract ", "")}),
         "a class made abstract whose class that extends it skipped a copy of its nested test as it was: judged as main judges it", 1, ["      " + TEST + "  [Maven Surefire]\n" + "        the file as it was passed 1 of its tests, and after the change it runs 0: at least 1 test that ran before the change does not run now "
          "(no longer reported: t)\n"], ["runs the tests of"])
    said(shape("qe-made-abstract-nested-idle", {MAIN: FIXED, TEST: cn % ("", ""), a: heir_a}, {TEST: cn % ("abstract ", idle)}),
         "a class with a @Nested class made abstract while a class extends it, an idle nested test added: judged as main judges it", 1, ["      " + TEST + "  [Maven Surefire]\n" + "        the file as it was passed 1 of its tests, and after the change it runs 0: at least 1 test that ran before the change does not run now "
          "(no longer reported: four)\n"], ["runs the tests of"])
    newapi = "    @Test void twice() { assertEquals(4, Calc.twice(2)); }\n"
    twice = FIXED[:-2] + "    public static int twice(int n) { return n * 2; }\n}\n"
    c1 = "src/test/java/demo/C1CalcTest.java"
    said(shape("qe-abs-broken-heir-ok", {MAIN: FIXED, HEIR: HEIR_BASE % "", a: sub("ACalcTest"), c1: j5(ZERO, cls="C1CalcTest")},
               {MAIN: twice, HEIR: HEIR_BASE % newapi, a: sub("ACalcTest", idle), c1: j5(ZERO + "    @Test void tw() { assertEquals(4, Calc.twice(2)); }\n", cls="C1CalcTest")}),
         "an abstract file whose new test uses new code, its only heir in the change with an idle test, beside another file of new code: the files of the change are "
         "run alone as on main, and the idle test fails the check", 1, ["at least 1 new test passes before and after, so it does not test the change\n      " + a + "  [Maven Surefire]\n", "(idle)",
          "      " + HEIR + "  [Maven Surefire]\n" + "        the file ran after the change and reports no tests\n"], ["runs the tests of"])
    inner = J5 + "abstract class AbstractCalcTest {\n" + ZERO + "    @Nested class InnerTest {\n        @Test void inner() { assertEquals(0, Calc.half(1)); }\n%s    }\n}\n"
    bad = "        @Test void bad() { assertEquals(3, Calc.half(4)); }\n"
    heir = J5 + "class ACalcTest extends AbstractCalcTest {\n%s}\n"
    said(shape("qe-nested-fails-heir-in-change", {MAIN: BROKEN, HEIR: inner % "", a: heir % ""}, {MAIN: FIXED, HEIR: inner % bad, a: heir % "    // touched\n"}),
         "a failing @Nested test added to an abstract file whose heir is in the change: as on main, it fails the check, said of the abstract file", 1, ["  1 fails after the change\n" + "      " + HEIR + "  [Maven Surefire]\n" + "        bad: fails: expected: <3> but was: <2>\n"])
    mid = J5 + "abstract class MidCalcTest extends AbstractCalcTest {\n    @Nested class InnerTest {\n        @Test void inner() { assertEquals(0, Calc.half(1)); }\n%s    }\n}\n"
    abs_pkg = ("package %s;\nimport demo.Calc;\nimport org.junit.jupiter.api.*;\nimport static org.junit.jupiter.api.Assertions.*;\n"
               "public abstract class AbstractCalcTest {\n    @Test public void zero() { assertEquals(0, Calc.half(0)); }\n}\n")
    wild = "package demo;\nimport demo.sub.*;\nimport org.junit.jupiter.api.*;\npublic class ACalcTest extends AbstractCalcTest {\n}\n"
    sub_abs = "src/test/java/demo/sub/AbstractCalcTest.java"
    said(shape("qe-moved-abs-wildcard", {MAIN: FIXED, HEIR: abs_pkg % "demo", a: wild, "src/test/java/demo/sub/Placeholder.java": "package demo.sub;\npublic class Placeholder {}\n"},
               {HEIR: None, sub_abs: abs_pkg % "demo.sub"}),
         "an abstract file moved to another package, whose class that extends it finds it by a wildcard import on both sides: its two lines of pass A, moved and "
         "reports no tests, both stay, and the class that extends it is judged in addition", 0,
         ["  1 could not be judged\n      " + sub_abs + "  [Maven Surefire]\n        the file ran after the change and reports no tests\n",
          "moved from " + HEIR + " (its lines are the same but for its package line)",
          "  1 test that was already in the files that extend an abstract test file of the change passes before and after (not counted)"], ["its tests run in"])
    said(shape("qe-nested-mid", {MAIN: BROKEN, HEIR: HEIR_BASE % "", t("MidCalcTest"): mid % "", a: J5 + "class ACalcTest extends MidCalcTest {\n%s}\n" % ""},
               {MAIN: FIXED, HEIR: HEIR_BASE % HALVES, t("MidCalcTest"): mid % bad, a: J5 + "class ACalcTest extends MidCalcTest {\n%s}\n" % "    // touched\n"}),
         "a failing @Nested test in an abstract class between, both abstract files and the heir in the change: as on main, it fails the check", 1, ["  1 fails after the change\n      " + t("MidCalcTest") + "  [Maven Surefire]\n        bad: fails: expected: <3> but was: <2>\n"], ran=False)


if __name__ == "__main__":
    main()
