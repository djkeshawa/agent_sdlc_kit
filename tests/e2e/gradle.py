"""`sdlc check` against real Gradle and JUnit (4 and 5).

    python3 tests/e2e/gradle.py BUILD WORKDIR [--show] [--only NAME]

BUILD is a folder of the tool's compiled classes (a copy of a self-test repository's .agent/.build). WORKDIR is emptied
and used for the test projects and for the tool's scratch checkouts. `gradle` must be on the PATH and able to fetch from
Maven Central once; where the machine has no Gradle, verify/run.sh puts a stand-in there that runs it in a container.

Two kinds of checks. The runner's own: a small program calls the check's Gradle runner on a project and prints what it
gave, for each state the runner tells apart. The check's: a project in a git repository, a base commit, a change in the
working tree, then `sdlc check` (or `sdlc check --mandate`) in it, compared with what the change really is. --show prints
the whole output of each; --only runs the one check whose name it gives (a shape of sdlc check, or a runner check).

Set by verify/run.sh:
  SDLC_VERIFY_LABEL                with Gradle in a container: the label of this run's containers; none may outlive a run
                                   that the check stopped at its time bound
  SDLC_VERIFY_GRADLE_IMAGE         with Gradle in a container: its image, and the Gradle user home the stand-in uses. The
  SDLC_VERIFY_GRADLE_HOME          check is then also run inside one such container, where every process of a run is seen
  SDLC_VERIFY_GRADLE_WRAPPER_HOME  the Gradle user home of the runs through a Gradle wrapper (default: one in WORKDIR)

Every wait has a bound: a run of the runner 900 s, of sdlc check 3600 s, of docker, gradle, git or ps 300 s or less.
"""
import hashlib
import os
import re
import shlex
import shutil
import subprocess
import sys
import time
import zipfile
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
import conformance  # noqa: E402  (its replay of a mandate case is used as it is)

RESULTS = []


def check(name, ok, detail=""):
    RESULTS.append((name, bool(ok)))
    print(("PASS " if ok else "FAIL ") + name + ("" if ok or not detail else "\n      " + str(detail).strip().replace("\n", "\n      ")[:4000]), flush=True)


BUILD_GRADLE = """plugins { id 'java' }
repositories { mavenCentral() }
dependencies {
    testImplementation 'org.junit.jupiter:junit-jupiter:5.11.4'
    testImplementation 'junit:junit:4.13.2'
    testRuntimeOnly 'org.junit.vintage:junit-vintage-engine:5.11.4'
    testRuntimeOnly 'org.junit.platform:junit-platform-launcher:1.11.4'
}
test { useJUnitPlatform() }
%s"""

BUILD_KTS = """plugins { java }
repositories { mavenCentral() }
dependencies {
    testImplementation("org.junit.jupiter:junit-jupiter:5.11.4")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher:1.11.4")
}
tasks.test { useJUnitPlatform() }
"""

# a multi-project build: core, its child core:extra, a project named service in modules/svc, a project with no build file of
# its own (plain), a buildSrc, and an included build (lib) with its own settings
MULTI_SETTINGS = "rootProject.name = 'multi'\ninclude 'core', 'core:extra', 'service', 'plain'\nproject(':service').projectDir = file('modules/svc')\nincludeBuild('lib')\n"
MULTI_ROOT = BUILD_GRADLE.replace("plugins { id 'java' }\n", "subprojects {\n    apply plugin: 'java'\n").replace("test { useJUnitPlatform() }\n%s", "test { useJUnitPlatform() }\n}\n")

J5 = "package demo;\nimport org.junit.jupiter.api.*;\nimport org.junit.jupiter.params.ParameterizedTest;\nimport org.junit.jupiter.params.provider.ValueSource;\n" \
     "import static org.junit.jupiter.api.Assertions.*;\n"
MAIN = "src/main/java/demo/Calc.java"
TEST = "src/test/java/demo/CalcTest.java"


def calc(body):
    return "package demo;\npublic class Calc {\n" + body + "}\n"


BROKEN = calc("    public static int half(int n) { return n / 3; }\n")
FIXED = calc("    public static int half(int n) { return n / 2; }\n")
HANGS = calc("    public static int half(int n) { return n / 3; }\n    public static int locked() { while (true) { try { Thread.sleep(1000); } catch (InterruptedException e) { } } }\n")
MENDED = calc("    public static int half(int n) { return n / 2; }\n    public static int locked() { return 1; }\n")


def j5(body, cls="CalcTest"):
    return J5 + "class " + cls + " {\n" + body + "}\n"


ZERO = "    @Test void zero() { assertEquals(0, Calc.half(0)); }\n"
HALVES = "    @Test void halves() { assertEquals(2, Calc.half(4)); }\n"

PROBE = """import java.nio.file.Path;
import java.util.List;

// Calls the Gradle runner of sdlc check and prints what it gave: run DIR FILE[,FILE] SECONDS | alone DIR FILE FILTER SECONDS | forget DIR FILE
public class Probe {
    public static void main(String[] a) {
        Path dir = Path.of(a[1]);
        switch (a[0]) {
            case "run" -> System.out.println(String.join("\\n", sdlc.check.Runners.gradleRun(dir, List.of(a[2].split(",")), Integer.parseInt(a[3]))));
            case "alone" -> System.out.println(sdlc.check.Runners.gradleRunAlone(dir, a[2], a[3], Integer.parseInt(a[4])));
            case "forget" -> sdlc.check.Runners.gradleForget(dir, a[2]);
            default -> throw new IllegalArgumentException(a[0]);
        }
    }
}
"""


def parts(text):
    return sorted(text.split("; "))


def write(d, files):
    for f, t in files.items():
        (d / f).parent.mkdir(parents=True, exist_ok=True)
        (d / f).write_text(t)


def main():
    args = [a for a in sys.argv[1:] if not a.startswith("--")]
    show = "--show" in sys.argv
    only = sys.argv[sys.argv.index("--only") + 1] if "--only" in sys.argv else None
    if only:
        args.remove(only)
    build, work = Path(args[0]).resolve(), Path(args[1]).resolve()
    if work.exists():
        shutil.rmtree(work)
    for d in ("tmp", "probe", "runner", "repos", "dist"):
        (work / d).mkdir(parents=True)
    (work / "probe" / "Probe.java").write_text(PROBE)
    # not the base branch of a pull request build, and no GIT_* of the caller's shell: with a GIT_DIR, git would work in that repository
    env = {k: v for k, v in os.environ.items() if k not in ("SDLC_BASE_BRANCH", "GITHUB_BASE_REF", "CHANGE_TARGET") and not k.upper().startswith("GIT_")}
    image, home = os.environ.get("SDLC_VERIFY_GRADLE_IMAGE", ""), os.environ.get("SDLC_VERIFY_GRADLE_HOME", "")
    label = os.environ.get("SDLC_VERIFY_LABEL", "")
    wrapper_home = Path(os.environ.get("SDLC_VERIFY_GRADLE_WRAPPER_HOME") or work / "wrapper-home").resolve()
    java = ["java", "-Djava.io.tmpdir=" + str(work / "tmp")]

    def wanted(name):
        return not only or only == name

    def probe(*a, timeout=900, env_more=None):
        e = dict(env, **(env_more or {}))
        # Compile the driver once per fresh work folder. Each call still starts
        # a new JVM and the same real Gradle build as before.
        driver = work / "probe"
        if not (driver / "Probe.class").is_file():
            subprocess.run(java + ["-m", "jdk.compiler/com.sun.tools.javac.Main", "-cp", str(build), str(driver / "Probe.java")],
                           cwd=work, env=env, timeout=300, check=True)
        r = subprocess.run(java + ["-cp", os.pathsep.join((str(driver), str(build))), "Probe", *a], cwd=work, capture_output=True, text=True, env=e, timeout=timeout)
        if show:
            print("=== probe %s\n%s%s" % (" ".join(a), r.stdout, r.stderr), flush=True)
        return r.stdout.strip() if r.returncode == 0 else "probe failed (exit %d): %s" % (r.returncode, (r.stdout + r.stderr).strip()[-2000:])

    def project(name, files, build_file=BUILD_GRADLE % "", settings="rootProject.name = 'demo'\n"):
        d = work / "runner" / name
        files = dict(files)
        files.setdefault("build.gradle", build_file)
        if settings is not None:
            files.setdefault("settings.gradle", settings)
        write(d, {k: v for k, v in files.items() if v is not None})
        return d

    runner_checks(wanted, probe, project, work, image, home, label, wrapper_home, java, build, env, show)
    witness_checks(wanted, work, build, env, java, show)

    if label and wanted("hang") and image:
        alive = containers(label)
        check("real gradle: no container of this run is alive after the runs the check stopped at their time bound", not alive, "still running: " + " ".join(alive))

    passed = sum(1 for _, ok in RESULTS if ok)
    print("\n%d/%d real-Gradle checks passed" % (passed, len(RESULTS)))
    sys.exit(0 if passed == len(RESULTS) and RESULTS else 1)


def runner_checks(wanted, probe, project, work, image, home, label, wrapper_home, java, build, env, show):
    if wanted("states"):
        calc_test = j5(ZERO + "    @Test void fails() { assertEquals(3, Calc.half(4)); }\n    @Test void throwsIt() { throw new IllegalStateException(\"boom\"); }\n"
                       + "    @Nested class Inner { @Test void four() { assertEquals(2, Calc.half(4)); } }\n")
        d = project("states", {MAIN: FIXED, TEST: calc_test, "src/test/java/demo/EmptyTest.java": "package demo;\nclass EmptyTest {}\n"})
        got = probe("run", str(d), TEST, "300")
        check("real gradle: a passing test, a failing test (an assertion), an erroring test and a nested class's test, each as such",
              parts(got) == ["ERRORED throwsIt", "FAILED fails", "PASSED four", "PASSED zero"], got)
        got = probe("run", str(d), "src/test/java/demo/EmptyTest.java", "300")
        check("real gradle: a class with no test: Gradle's 'No tests found for given includes' is 'ran, no tests'", got == "ran, no tests", got)
        got = probe("alone", str(d), TEST, "demo.CalcTest.zero", "300")
        check("real gradle: one test run alone (--tests Class.method) reports that test only", got == "PASSED zero", got)
        got = probe("alone", str(d), TEST, "demo.CalcTest$Inner.four", "300")
        check("real gradle: and one of a nested class", got == "PASSED four", got)

        names = j5("    @Test @DisplayName(\"halves a number\") void named() { assertEquals(2, Calc.half(4)); }\n"
                   "    @ParameterizedTest @ValueSource(ints = {0, 4}) void even(int n) { assertEquals(n, Calc.half(n) * 2); }\n"
                   "    @ParameterizedTest @ValueSource(ints = {0, 4}) void whole(int n) { assertEquals(n / 2, Calc.half(n)); }\n", cls="NamesTest")
        old = "package demo;\nimport org.junit.Test;\nimport static org.junit.Assert.*;\npublic class OldStyleTest {\n    @Test public void zero() { assertEquals(0, Calc.half(0)); }\n}\n"
        write(d, {"src/test/java/demo/NamesTest.java": names, "src/test/java/demo/OldStyleTest.java": old})
        got = probe("run", str(d), "src/test/java/demo/NamesTest.java,src/test/java/demo/OldStyleTest.java", "300").split("\n")
        check("real gradle: each test is named by its method, as Surefire names it: one with a display name, the runs of two parameterized methods with the same rows "
              "(Gradle's report gives their display names only), a JUnit 4 test", len(got) == 2
              and parts(got[0]) == ["PASSED even(int)[1]", "PASSED even(int)[2]", "PASSED named", "PASSED whole(int)[1]", "PASSED whole(int)[2]"]
              and got[1] == "PASSED zero", got)
        got = probe("alone", str(d), "src/test/java/demo/NamesTest.java", "demo.NamesTest.named", "300")
        check("real gradle: a test with a display name is run alone by its method", got == "PASSED named", got)
        got = probe("alone", str(d), "src/test/java/demo/NamesTest.java", "demo.NamesTest.even", "300")
        check("real gradle: and the runs of a parameterized test, by theirs", parts(got) == ["PASSED even(int)[1]", "PASSED even(int)[2]"], got)

        d = project("test-broken", {MAIN: FIXED, TEST: j5(ZERO), "src/test/java/demo/OtherTest.java": "package demo;\nclass OtherTest { int x = \"s\"; }\n"})
        got = probe("run", str(d), TEST, "300")
        check("real gradle: test code that does not compile: the file does not compile", got == "broken: does not compile", got)
        d = project("main-broken", {MAIN: calc("    public static int half(int n) { return n / 2 }\n"), TEST: j5(ZERO)})
        got = probe("run", str(d), TEST, "300")
        check("real gradle: main code that does not compile: the file does not compile", got == "broken: does not compile", got)

    if wanted("junit4"):
        # JUnit 4 run by Gradle's own runner (useJUnit()), not the vintage engine: a failed @BeforeClass is one failed case "classMethod" in place of the tests,
        # a failed @AfterClass one beside them, and a test method may be named so
        j4 = "package demo;\nimport org.junit.*;\nimport static org.junit.Assert.*;\npublic class %s {\n%s}\n"
        files = {"src/test/java/demo/PlainTest.java": j4 % ("PlainTest", "    @Test public void zero() { assertEquals(0, Calc.half(0)); }\n"),
                 "src/test/java/demo/SetUpTest.java": j4 % ("SetUpTest", "    @BeforeClass public static void ready() { assertEquals(1, Calc.half(4)); }\n"
                                                            "    @Test public void zero() { assertEquals(0, Calc.half(0)); }\n"),
                 "src/test/java/demo/AfterTest.java": j4 % ("AfterTest", "    @AfterClass public static void done() { assertEquals(1, Calc.half(4)); }\n"
                                                            "    @Test public void zero() { assertEquals(0, Calc.half(0)); }\n"),
                 "src/test/java/demo/MethodTest.java": j4 % ("MethodTest", "    @Test public void classMethod() { assertEquals(3, Calc.half(4)); }\n")}
        build_j4 = "plugins { id 'java' }\nrepositories { mavenCentral() }\ndependencies { testImplementation 'junit:junit:4.13.2' }\ntest { useJUnit() }\n"
        d = project("junit4", dict(files, **{MAIN: FIXED}), build_file=build_j4)
        got = probe("run", str(d), ",".join(files), "600").split("\n")
        check("real gradle: JUnit 4 run by Gradle's own runner (useJUnit()): a test by its name; a class whose @BeforeClass failed (Gradle: one failed classMethod) "
              "as JUnit 4 names a class it could not set up; a failed @AfterClass as a failed case beside the tests; a failing test method named classMethod as itself",
              len(got) == 4 and got[0] == "PASSED zero" and got[1] == "FAILED initializationError" and parts(got[2]) == ["FAILED classMethod", "PASSED zero"]
              and got[3] == "FAILED classMethod", got)

    if wanted("fresh"):
        counts = j5("    @Test void counts() throws Exception {\n        java.nio.file.Files.writeString(java.nio.file.Path.of(\"runs.txt\"), \"ran\\n\", "
                    "java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);\n    }\n")
        d = project("fresh", {MAIN: FIXED, TEST: counts, "gradle.properties": "org.gradle.caching=true\norg.gradle.configuration-cache=true\n"})
        first, second = probe("run", str(d), TEST, "300"), probe("run", str(d), TEST, "300")
        ran = (d / "runs.txt").read_text().count("ran") if (d / "runs.txt").exists() else 0
        check("real gradle: a second run with nothing changed runs the test again, with the build cache and the configuration cache on, and gives its own result",
              first == second == "PASSED counts" and ran == 2, "%s / %s; the test ran %d times" % (first, second, ran))

    if wanted("moved"):
        elsewhere = "test { reports.junitXml.outputLocation.set(layout.buildDirectory.dir('elsewhere')) }\n"
        d = project("moved", {MAIN: FIXED, TEST: j5(ZERO)}, build_file=BUILD_GRADLE % elsewhere)
        got = probe("run", str(d), TEST, "300")
        check("real gradle: a build that writes its reports elsewhere gives no result, with the reason, not 'ran, no tests'",
              got.startswith("no result: gave no result: Gradle ended without an error but wrote no test report in build/test-results/test"), got)
        d = project("moved-failing", {MAIN: BROKEN, TEST: j5(HALVES)}, build_file=BUILD_GRADLE % elsewhere)
        got = probe("run", str(d), TEST, "300")
        check("real gradle: and so when its tests fail", got.startswith("no result: gave no result: Gradle says tests failed but wrote no test report"), got)
        d = project("build-dir", {MAIN: FIXED, TEST: j5(ZERO)}, build_file=BUILD_GRADLE % "layout.buildDirectory.set(file('out'))\n")
        got = probe("run", str(d), TEST, "300")
        check("real gradle: so does a build that moved its build folder", got.startswith("no result: gave no result: Gradle ended without an error but wrote no test report"), got)

    if wanted("multi"):
        lib = j5("    @Test void lib() { assertTrue(true); }\n", cls="LibTest")
        d = project("multi", {
            "core/build.gradle": "", "core/src/test/java/demo/CoreTest.java": j5("    @Test void core() { assertTrue(true); }\n", cls="CoreTest"),
            # a class of the same name below core: it leaves a mark where it runs
            "core/extra/build.gradle": "", "core/extra/src/test/java/demo/CoreTest.java": j5("    @Test void below() throws Exception { java.nio.file.Files.writeString("
            "java.nio.file.Path.of(\"ran-below.txt\"), \"ran\"); }\n", cls="CoreTest"),
            "modules/svc/build.gradle": "", "modules/svc/src/test/java/demo/SvcTest.java": j5("    @Test void svc() { assertTrue(true); }\n", cls="SvcTest"),
            "plain/src/test/java/demo/PlainTest.java": j5("    @Test void plain() { assertTrue(true); }\n", cls="PlainTest"),
            "buildSrc/build.gradle": "",
            "lib/settings.gradle": "rootProject.name = 'lib'\n", "lib/build.gradle": BUILD_GRADLE % "", "lib/src/test/java/demo/LibTest.java": lib},
            build_file=MULTI_ROOT, settings=MULTI_SETTINGS)
        for f, said, what in (
                ("core/src/test/java/demo/CoreTest.java", "PASSED core", "a module's own tests run, not those of a project below it (a class of the same name there does not run)"),
                ("modules/svc/src/test/java/demo/SvcTest.java", "PASSED svc", "a project whose name is not its folder's is found by its folder"),
                ("plain/src/test/java/demo/PlainTest.java", "PASSED plain", "a project with no build file of its own is found by the folder of its src/test/java"),
                ("lib/src/test/java/demo/LibTest.java", "PASSED lib", "a test in an included build with its own settings runs in that build")):
            got = probe("run", str(d), f, "600")
            below = (d / "core" / "extra" / "ran-below.txt").exists()
            check("real gradle: multi-project, with a buildSrc and an included build: " + what, got == said and not below, got + ("; the class below core ran" if below else ""))

    if wanted("kotlin-dsl"):
        d = project("kotlin-dsl", {MAIN: FIXED, TEST: j5(ZERO), "settings.gradle.kts": "rootProject.name = \"demo\"\n"}, build_file=None, settings=None)
        write(d, {"build.gradle.kts": BUILD_KTS})
        got = probe("run", str(d), TEST, "600")
        check("real gradle: a Kotlin DSL build (build.gradle.kts, settings.gradle.kts)", got == "PASSED zero", got)
        d = project("no-settings", {MAIN: FIXED, TEST: j5(ZERO)}, settings=None)
        got = probe("run", str(d), TEST, "600")
        check("real gradle: a build with no settings file runs in its project's folder", got == "PASSED zero", got)

    if wanted("forget"):
        a_text = j5("    @Test void same() { assertEquals(0, Calc.half(0)); }\n")
        b_text = a_text.replace("assertEquals(0,", "assertEquals(1,")
        d = project("forget", {MAIN: FIXED, TEST: a_text})
        first = probe("run", str(d), TEST, "300")
        stamp = (d / TEST).stat()
        (d / TEST).write_text(b_text)
        os.utime(d / TEST, ns=(stamp.st_atime_ns, stamp.st_mtime_ns))
        probe("forget", str(d), TEST)
        second = probe("run", str(d), TEST, "300")
        (d / TEST).write_text(a_text)
        os.utime(d / TEST, ns=(stamp.st_atime_ns, stamp.st_mtime_ns))
        probe("forget", str(d), TEST)
        third = probe("run", str(d), TEST, "300")
        check("real gradle: a test file swapped for one of the same size and time is compiled again after the check forgets what was built, both ways",
              first == "PASSED same" and second.startswith("FAILED same") and third == "PASSED same", "%s / %s / %s" % (first, second, third))

    if wanted("hang"):
        hang = j5("    @Test void hangs() { assertEquals(1, Calc.locked()); }\n", cls="HangTest")
        d = project("hang", {MAIN: HANGS, TEST: j5(ZERO), "src/test/java/demo/HangTest.java": hang})
        probe("run", str(d), TEST, "300")  # compiled once, so that the bound below is spent in the test
        start = time.monotonic()
        got = probe("run", str(d), "src/test/java/demo/HangTest.java", "30")
        took = time.monotonic() - start
        check("real gradle: a test that does not end is stopped at the bound of its run", got == "no result: timed out after 30 s" and took < 120, "%s (%.0f s)" % (got, took))
        if image:
            said, left = in_container(image, home, label, build, work, d, "src/test/java/demo/HangTest.java")
            check("real gradle: run inside one container, the run stopped at its bound leaves no process of it (no Gradle, no daemon, no test JVM)",
                  said == "no result: timed out after 20 s" and not left, "%s; left: %s" % (said, left))

    if wanted("wrapper"):
        wrapper_checks(probe, project, work, image, label, build, wrapper_home, env, show)


def wrapper_checks(probe, project, work, image, label, build, wrapper_home, env, show):
    """A real Gradle wrapper in the repository (gradlew, gradle/wrapper/gradle-wrapper.jar and .properties), made by `gradle wrapper`
    with a distribution zipped from the Gradle at hand: nothing is downloaded for it. With Gradle on the PATH it runs on this machine;
    with Gradle in a container, the check runs in one (where gradle is on the PATH too, so only the wrapper's unpacked distribution
    tells that the wrapper was used), as this machine's java need not be a JDK that Gradle can compile with."""
    dist = distribution(work, image, env)
    if dist is None:
        check("real gradle: a Gradle wrapper of the repository is used", False, "the distribution could not be made")
        return
    hang = j5("    @Test void hangs() { assertEquals(1, Calc.locked()); }\n", cls="HangTest")
    d = project("wrapper", {MAIN: HANGS, TEST: j5(ZERO), "src/test/java/demo/HangTest.java": hang})
    r = subprocess.run(["gradle", "--no-daemon", "-q", "wrapper", "--gradle-distribution-url", dist.as_uri()], cwd=d, capture_output=True, text=True, env=env, timeout=300)
    if r.returncode != 0 or not (d / "gradlew").is_file() or not (d / "gradle" / "wrapper" / "gradle-wrapper.jar").is_file():
        check("real gradle: a Gradle wrapper of the repository is used", False, "gradle wrapper failed: " + (r.stdout + r.stderr)[-2000:])
        return
    where = "in a container" if image else "on this machine"
    # what a wrapper unpacked before is taken away, so that its distribution unpacked again tells that this run used it
    shutil.rmtree(wrapper_home / "wrapper" / "dists", ignore_errors=True)
    wrapper_home.mkdir(parents=True, exist_ok=True)
    if image:
        got, _ = in_container(image, wrapper_home, label, build, work, d, TEST, bound=900)
    else:
        got = probe("run", str(d), TEST, "900", env_more={"GRADLE_USER_HOME": str(wrapper_home)})
    unpacked = list((wrapper_home / "wrapper" / "dists").glob("*/*/*.ok"))
    check("real gradle: a Gradle wrapper of the repository is used, " + where, got == "PASSED zero" and unpacked, "%s; unpacked: %s" % (got, unpacked))
    if image:
        got, left = in_container(image, wrapper_home, label, build, work, d, "src/test/java/demo/HangTest.java", bound=30)
    else:
        got = probe("run", str(d), "src/test/java/demo/HangTest.java", "30", env_more={"GRADLE_USER_HOME": str(wrapper_home)})
        left = processes([str(wrapper_home), str(d)])
    check("real gradle: through the wrapper " + where + ", a run stopped at its bound leaves no process of it (no Gradle, no daemon, no test JVM)",
          got == "no result: timed out after 30 s" and not left, "%s; left: %s" % (got, left))


def distribution(work, image, env):
    """A zip of the Gradle at hand, as a Gradle distribution: one folder with bin/ and lib/. None when it cannot be made."""
    if image:
        dist = work / "dist" / ("gradle-%s.zip" % hashlib.sha256(image.encode()).hexdigest()[:12])
        r = subprocess.run(["docker", "run", "--rm", "-u", "%d:%d" % (os.getuid(), os.getgid()), "-v", "%s:%s" % (work, work), "--entrypoint", "jar", image,
                            "--create", "--no-manifest", "--file", str(dist), "-C", "/opt", "gradle"], capture_output=True, text=True, env=env, timeout=300)
        return dist if r.returncode == 0 and dist.is_file() else None
    found = shutil.which("gradle")
    if not found:
        return None
    gradle_home = Path(found).resolve().parent.parent
    if not (gradle_home / "lib").is_dir():
        return None
    dist = work / "dist" / ("gradle-%s.zip" % hashlib.sha256(str(gradle_home).encode()).hexdigest()[:12])
    # with an entry for each folder, before its files: the wrapper makes a folder only from its own entry, and cannot unzip a file below one it has not made
    with zipfile.ZipFile(dist, "w", zipfile.ZIP_DEFLATED) as z:
        z.write(gradle_home, "gradle/")
        for p in sorted(gradle_home.rglob("*")):
            if p.is_file() or p.is_dir():
                z.write(p, "gradle/" + p.relative_to(gradle_home).as_posix() + ("/" if p.is_dir() else ""))
    return dist


def processes(texts):
    """The processes of this machine whose command line holds one of the texts, after a grace of up to 20 s for them to end."""
    left = []
    for _ in range(20):
        r = subprocess.run(["ps", "-e", "-o", "pid=,args="], capture_output=True, text=True, timeout=60)
        left = [line.strip()[:300] for line in r.stdout.splitlines() if any(t in line for t in texts) and not line.strip().startswith(str(os.getpid()) + " ")]
        if r.returncode == 0 and not left:
            return []
        time.sleep(1)
    return left or ["(ps failed)"]


def in_container(image, home, label, build, work, d, test, bound=20):
    """The check's runner, run inside one container that has Gradle on its PATH, with home as its Gradle user home: after the run
    (of a test that does not end: stopped at its bound), every process still in the container is listed (but the shell that lists them)."""
    script = "java -Djava.io.tmpdir=%s -cp %s %s run %s %s %d; sleep 3; echo PROCESSES; ps -eo pid=,args=" % (
        *(shlex.quote(str(x)) for x in (work / "tmp", build, work / "probe" / "Probe.java", d, test)), bound)
    cmd = ["docker", "run", "--rm", "-u", "%d:%d" % (os.getuid(), os.getgid()), "-e", "HOME=/tmp/home", "-e", "GRADLE_USER_HOME=/gradle-home",
           "-v", "%s:/gradle-home" % home, "-v", "%s:%s" % (work, work), "-v", "%s:%s:ro" % (build, build), "-w", str(work)]
    if label:
        cmd += ["--label", label]
    r = subprocess.run(cmd + ["--entrypoint", "sh", image, "-c", script], capture_output=True, text=True, timeout=bound + 600)
    out = r.stdout
    said = out.split("PROCESSES")[0].strip() if "PROCESSES" in out else "no list of processes: " + (out + r.stderr)[-1500:]
    listed = out.split("PROCESSES", 1)[1].splitlines() if "PROCESSES" in out else []
    left = [line.strip() for line in listed if line.strip() and not re.match(r"1 ", line.strip()) and "ps -eo" not in line]
    return said, left


def containers(label):
    """The containers of this run that are still running, after a grace of up to 20 s for a watcher to end them."""
    r = None
    for _ in range(20):
        r = subprocess.run(["docker", "ps", "-q", "--filter", "label=" + label], capture_output=True, text=True, timeout=60)
        if r.returncode == 0 and not r.stdout.split():
            return []
        time.sleep(1)
    return r.stdout.split() or ["(docker ps failed: %s)" % r.stderr.strip()]


def witness_checks(wanted, work, build, env, java, show):
    def git(d, *a):
        r = subprocess.run(["git", "-c", "user.name=probe", "-c", "user.email=probe@example.com", "-c", "commit.gpgsign=false",
                            "-c", "core.hooksPath=/dev/null", *a], cwd=d, capture_output=True, text=True, env=env, timeout=300)
        assert r.returncode == 0, r.stderr

    def shape(name, base, change, runs="1", timeout=None, build_file=BUILD_GRADLE % "", settings="rootProject.name = 'demo'\n"):
        """base and change: per file its text; None in change deletes the file. Returns None when --only names another shape."""
        if not wanted(name):
            return None
        d = work / "repos" / name
        d.mkdir(parents=True)
        write(d, {"build.gradle": build_file, "settings.gradle": settings, ".gitignore": "build/\n.gradle/\n"})
        write(d, base)
        git(d, "init", "-q", "-b", "main")
        git(d, "add", ".")
        git(d, "commit", "-qm", "base")
        for f, t in change.items():
            if t is None:
                (d / f).unlink()
            else:
                write(d, {f: t})
        r = subprocess.run(java + ["-cp", str(build), "sdlc.Main", "check", "--base", "main", "--runs", runs] + (["--timeout", str(timeout)] if timeout else []),
                           cwd=d, capture_output=True, text=True, env=env, timeout=3600)
        out = r.stdout + r.stderr
        if show:
            print("=== %s (exit %d)\n%s" % (name, r.returncode, out), flush=True)
        return r.returncode, out[out.find("Tests this change adds or edits"):].rstrip()

    NOT_RUN = ("could not be run", "did not run", "is not available", "gave no result", "timed out", "could not be resolved")

    def said(result, name, code, has=(), lacks=(), ran=True):
        if result is None:
            return
        got, body = result
        missing = [t for t in has if t not in body]
        present = [t for t in list(lacks) + (list(NOT_RUN) if ran else []) if t in body]
        check("real gradle: " + name, (code is None or got == code) and not missing and not present,
              "exit %d, expected %s%s%s\n%s" % (got, "either" if code is None else code, "; missing: %r" % missing if missing else "", "; must not be there: %r" % present if present else "", body))

    FILE = "      src/test/java/demo/CalcTest.java  [Gradle test]\n"
    QUIET = ("could not be judged", "from run to run", "not run now", "new test")

    said(shape("sensitive", {MAIN: BROKEN, TEST: j5(ZERO)}, {MAIN: FIXED, TEST: j5(ZERO + HALVES)}, runs="2"),
         "the witness: a fix with a test that fails before it and passes after it is sensitive, in 2 of 2 runs", 0,
         ["  1 fails before the change and passes after it, in 2 of 2 runs\n" + FILE + "        halves\n",
          "  1 test that was already in the edited files passes before and after (not counted)",
          "and tests of Gradle test tasks other than test (such as an integration test task)",
          "  - whether the tests execute the lines the change touches\n  - the changed files of code in Gradle builds (src/main/java/demo/Calc.java): not measured: "
          "this version measures the lines of Maven builds only\n"], QUIET + ("Lines of the change that JaCoCo",))

    said(shape("trivial", {MAIN: BROKEN, TEST: j5(ZERO)},
               {MAIN: FIXED, TEST: j5(ZERO + "    @Test void idle() { assertTrue(true); }\n"), "src/test/kotlin/demo/CalcKtTest.kt": "package demo\nclass CalcKtTest\n"}),
         "the witness: a new test that passes before and after fails the check; a Kotlin test file has no runner", 1,
         ["new test passes before and after, so it does not test the change", "idle",
          "the test file src/test/kotlin/demo/CalcKtTest.kt: no runner for it in this version (Maven Surefire, Gradle test and Vitest are supported)"],
         ["fails before the change and passes after it", "not run now"])

    said(shape("modules", {"core/build.gradle": "", "core/" + MAIN: BROKEN, "core/" + TEST: j5(ZERO)}, {"core/" + MAIN: FIXED, "core/" + TEST: j5(ZERO + HALVES)},
               build_file=MULTI_ROOT, settings="rootProject.name = 'multi'\ninclude 'core'\n"),
         "the witness in a module of a multi-project build", 0,
         ["  1 fails before the change and passes after it\n      core/src/test/java/demo/CalcTest.java  [Gradle test]\n        halves\n"], QUIET)

    # The changes of collide and replace-param were given to Maven too (its answers are the texts below, with [Maven Surefire]): the Gradle runner
    # must give the same, as both now name a test by its method.
    ms = J5 + "import org.junit.jupiter.params.provider.MethodSource;\nimport java.util.stream.Stream;\nimport static org.junit.jupiter.api.Assumptions.*;\n"
    collide = ms + ("class CalcTest {\n" + ZERO + "    static Stream<Integer> srcA() { return Stream.of(Calc.half(4)); }\n"
                    "    static Stream<Integer> srcB() { return Stream.of(Calc.half(6)); }\n"
                    "    @ParameterizedTest @MethodSource(\"srcA\") void a(int n) { assertTrue(n >= 0); }\n"
                    "    @ParameterizedTest @MethodSource(\"srcB\") void b(int n) { assumeTrue(n != 3); fail(\"b fails where it is not skipped\"); }\n}\n")
    said(shape("collide", {MAIN: BROKEN, TEST: ms + "class CalcTest {\n" + ZERO + "}\n"}, {MAIN: FIXED, TEST: collide}),
         "the witness: two parameterized methods whose rows come from the code and whose display names meet across the change ([1] 2) are not paired: as Maven says, "
         "a new test passes before and after, and a skip could not be judged", 1,
         ["  at least 1 new test passes before and after, so it does not test the change\n" + FILE + "        the file reports 2 tests it did not have, and 1 of its tests "
          "does not pass on both sides: at least 1 new test passes before and after. Under names the file did not have, 1 passes before and after (a(int)[1]); ",
          "  1 could not be judged\n" + FILE + "        the file runs 2 of its tests where it ran 1 before the change, and skips 1 where it skipped 0 (skipped under a name "
          "the file did not report before: b(int)[1])"],
         ["fails before the change and passes after it"])
    old = "    @ParameterizedTest @ValueSource(ints = {0}) void a(int n) { assertEquals(0, Calc.half(n)); }\n"
    new = "    @ParameterizedTest @ValueSource(ints = {0}) void b(int n) { assertTrue(Calc.half(n) >= 0); }\n" + HALVES
    said(shape("replace-param", {MAIN: BROKEN, TEST: j5(old)}, {MAIN: FIXED, TEST: j5(new)}),
         "the witness: a parameterized method replaced by another with the same row is not taken for the old one: as Maven says", 0,
         ["  1 fails before the change and passes after it\n" + FILE + "        halves\n",
          "        b(int)[1]: passes before and after, but it cannot be told whether it is a new test: the file reports 2 tests it did not have and no longer reports 1 it had",
          "        the file no longer reports 1 test under the name it had (a(int)[1]), and reports 2 under names it did not have (b(int)[1], halves)."],
         ["[1] 0"])

    # a file that reports a failure after the change and runs fewer tests than passed as it was: the line names Gradle's way of stopping after a failure
    said(shape("fewer-failing", {MAIN: FIXED, TEST: j5(ZERO + HALVES)}, {TEST: j5("    @Test void zero() { assertEquals(1, Calc.half(0)); }\n")}),
         "the witness: tests that ran and do not run now, beside a failure, name Gradle's failFast, not Surefire's skipAfterFailureCount", 1,
         ["After the change the file reports failures, and a build that stops after a failure (Gradle's failFast) skips the tests after it"],
         ["skipAfterFailureCount"], ran=False)

    hang = "src/test/java/demo/HangTest.java"
    more = ZERO + HALVES + "    @Test void locks() { assertEquals(1, Calc.locked()); }\n"
    said(shape("hang-alone", {MAIN: HANGS, hang: j5(ZERO, cls="HangTest")}, {MAIN: MENDED, hang: j5(more, cls="HangTest")}, timeout=150),
         "the witness: the run before the change does not end, so each test is run alone (--tests Class.method) on both sides: the fix's test is sensitive, "
         "the test that hangs could not be judged", None,
         ["  1 fails before the change and passes after it\n      %s  [Gradle test]\n        halves: ran alone on both sides, as before the change its file did not end within 150 s\n" % hang,
          "        locks: before the change the file timed out after 150 s; run alone (demo.HangTest.locks), it did not end before the change within "],
         ["fails after", "not run now"], ran=False)

    satisfied = {k: "satisfied" for k in conformance.OBLIGATIONS}
    if wanted("mandate"):
        mandate(work, build, env, show, "gradle-mandate", "halves", HALVES, satisfied,
                "sdlc check --mandate on a Gradle project: a scenario found, ran and passed, a locked test that must stay true passes before and after, "
                "and the witness (1 sensitive): every obligation satisfied")
    if wanted("mandate-display-name"):
        named = "    @Test @DisplayName(\"halves a number\") void named() { assertEquals(2, Calc.half(4)); }\n"
        mandate(work, build, env, show, "gradle-display-name", "named", named, satisfied,
                "sdlc check --mandate: a scenario that names by its method a test Gradle reports by its display name is found, ran and passed")


def mandate(work, build, env, show, name, scenario, added, obligations, what):
    """`sdlc check --mandate` on a Gradle project, through the replay of spec/conformance (conformance.replay), with obligations 3 to 5
    run: a scenario in CalcTest, KeepTest that must stay true and is locked, and the witness on the test the change adds."""
    folder = work / ("case-" + name)
    keep = "package demo;\nimport org.junit.jupiter.api.*;\nimport static org.junit.jupiter.api.Assertions.*;\nclass KeepTest {\n" + ZERO + "}\n"
    files = {"build.gradle": BUILD_GRADLE % "", "settings.gradle": "rootProject.name = 'demo'\n", ".gitignore": "build/\n.gradle/\n",
             MAIN: BROKEN, TEST: j5(ZERO), "src/test/java/demo/KeepTest.java": keep}
    write(folder / "base", files)
    blob = subprocess.run(["git", "hash-object", str(folder / "base" / "src/test/java/demo/KeepTest.java")], capture_output=True, text=True, env=env, timeout=60).stdout.strip()
    mandate_json = ('{\n  "mandate": "v0",\n  "id": "%s",\n  "intent": "Halving a number gives its half, rounded down",\n'
                    '  "mustStayTrue": [{"is": "Half of zero is zero", "test": "src/test/java/demo/KeepTest.java"}],\n'
                    '  "scope": {"paths": ["src/**"]},\n'
                    '  "oracle": {"scenarios": ["src/test/java/demo/CalcTest.java#%s"], "locked": {"src/test/java/demo/KeepTest.java": "%s"}}\n}\n' % (name, scenario, blob))
    write(folder / "base", {"docs/mandates/%s.json" % name: mandate_json})
    write(folder / "change", {MAIN: FIXED, TEST: j5(ZERO + added)})
    case = {"mandate": name, "approval": "as-it-is", "runTests": True, "runner": "gradle",
            "expect": {"scope": "INSIDE", "outside": [], "obligations": obligations, "exit": 0, "sensitive": 1}}
    conformance.ENV = conformance.git_env(work)
    tool = ["java", "-Djava.io.tmpdir=" + str(work / "tmp"), "-cp", str(build), "sdlc.Main"]
    try:
        diffs, verdict, out = conformance.replay(folder, case, work / ("repo-" + name), tool, {})
    except (RuntimeError, subprocess.TimeoutExpired, OSError) as e:
        diffs, verdict, out = [str(e)], "", ""
    if show:
        print("=== %s\n%s" % (name, out), flush=True)
    check("real gradle: " + what, not diffs, "; ".join(diffs) + " (" + verdict + ")\n" + out)


if __name__ == "__main__":
    main()
