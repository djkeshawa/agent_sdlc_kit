"""`sdlc check` against real Maven, Surefire and JUnit (4 and 5).

    python3 tests/e2e/maven.py BUILD WORKDIR [--show] [--only NAME[,NAME...]]

BUILD is a folder of the tool's compiled classes (a copy of a self-test repository's
.agent/.build). WORKDIR is emptied and used for the test repositories and for the tool's
scratch checkouts. `mvn` must be on the PATH and able to fetch from Maven Central once.

Each shape is a small Maven project in a git repository: a base commit, a change in the
working tree, then `sdlc check` in it. What the check prints is compared with what the change
really is. --show prints the whole output of each shape; --only runs only the shapes named.
"""
import math
import os
import re
import shutil
import struct
import subprocess
import sys
import time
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


def main():
    args = [a for a in sys.argv[1:] if not a.startswith("--")]
    show = "--show" in sys.argv
    only = sys.argv[sys.argv.index("--only") + 1] if "--only" in sys.argv else None
    if only:
        args.remove(only)
        only = set(only.split(","))
    build, work = Path(args[0]).resolve(), Path(args[1]).resolve()
    if work.exists():
        shutil.rmtree(work)
    (work / "tmp").mkdir(parents=True)
    # not the base branch of a pull request build, and no GIT_* of the caller's shell: with a GIT_DIR, git would work in that repository
    env = {k: v for k, v in os.environ.items() if k not in ("SDLC_BASE_BRANCH", "GITHUB_BASE_REF", "CHANGE_TARGET") and not k.upper().startswith("GIT_")}

    def git(d, *a):
        r = subprocess.run(["git", "-c", "user.name=probe", "-c", "user.email=probe@example.com", "-c", "commit.gpgsign=false",
                            "-c", "core.hooksPath=/dev/null", *a], cwd=d, capture_output=True, text=True, env=env)
        assert r.returncode == 0, r.stderr

    def put(d, f, t):
        (d / f).parent.mkdir(parents=True, exist_ok=True)
        if isinstance(t, bytes):
            (d / f).write_bytes(t)
        else:
            (d / f).write_text(t)

    def shape(name, base, change, surefire="", runs="1", pom=None, timeout=None, ignore="target/\n"):
        """base and change: per file its text (or bytes); None in change deletes the file. Returns None when --only names another shape."""
        if only and name not in only:
            return None
        d = work / name
        if d.exists():
            shutil.rmtree(d)
        d.mkdir(parents=True)
        (d / "pom.xml").write_text(pom or POM % surefire)
        (d / ".gitignore").write_text(ignore)
        for f, t in base.items():
            put(d, f, t)
        git(d, "init", "-q", "-b", "main")
        git(d, "add", ".")
        git(d, "commit", "-qm", "base")
        for f, t in change.items():
            if t is None:
                (d / f).unlink()
                continue
            put(d, f, t)
        r = subprocess.run(["java", "-Djava.io.tmpdir=" + str(work / "tmp"), "-cp", str(build), "sdlc.Main", "check", "--base", "main", "--runs", runs]
                           + (["--timeout", str(timeout)] if timeout else []), cwd=d, capture_output=True, text=True, env=env, timeout=3600)
        out = r.stdout + r.stderr
        if show:
            print("=== %s (exit %d)\n%s" % (name, r.returncode, out), flush=True)
        return r.returncode, out[out.find("Tests this change adds or edits"):out.find("Not checked")].rstrip()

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
        got, body = result
        missing = [t for t in has if not (t.found(body) if isinstance(t, Bound) else t in body)]
        present = [t for t in list(lacks) + (list(NOT_RUN) if ran else []) if t in body]
        check("real maven: " + name, (code is None or got == code) and not missing and not present,
              "exit %d, expected %s%s%s\n%s" % (got, "either" if code is None else code, "; missing: %r" % missing if missing else "", "; must not be there: %r" % present if present else "", body))

    FILE = "      src/test/java/demo/CalcTest.java  [Maven Surefire]\n"
    QUIET = ("could not be judged", "from run to run", "not run now", "new test")

    said(shape("sensitive", {MAIN: BROKEN, TEST: j5(ZERO)}, {MAIN: FIXED, TEST: j5(ZERO + HALVES)}, runs="2"),
         "a fix with a JUnit 5 test that fails before it and passes after it is sensitive, in 2 of 2 runs", 0,
         ["  1 fails before the change and passes after it, in 2 of 2 runs\n" + FILE + "        halves\n",
          "  1 test that was already in the edited files passes before and after (not counted)"], QUIET)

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
    said(shape("junit4", {MAIN: BROKEN, j4file: j4 % z4}, {MAIN: FIXED, j4file: j4 % (z4 + "    @Test public void halves() { assertEquals(2, Calc.half(4)); }\n")}),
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

    said(modules("modules", BROKEN, FIXED, j5(ZERO), j5(ZERO + HALVES)),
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
