package sdlc.selftest;

import static sdlc.selftest.Asserts.check;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

import sdlc.check.Runners;
import sdlc.util.Proc;

// The Gradle runner of sdlc check against a stand-in for Gradle: which file it owns, where it starts, the command it gives, how it reads what came back.
final class GradleTests {
    private GradleTests() {}

    private static final String STAND_IN = """
            #!/bin/sh
            # stands in for Gradle: writes down how it was called, puts the report it is given in place, says what Gradle would, exits as told
            g='GIVEN'
            if [ "$1" = --version ]; then exit 0; fi
            echo BY > "$g/by"
            : > "$g/args"
            prev=
            for a in "$@"; do
              printf '%s\\n' "$a" >> "$g/args"
              if [ "$prev" = --init-script ] && [ -f "$a" ]; then
                while IFS= read -r line || [ -n "$line" ]; do printf '%s\\n' "$line"; done < "$a" > "$g/init-copy"
              fi
              prev=$a
            done
            if [ -f "$g/hang" ]; then echo $$ > "$g/pid"; ( while :; do :; done ) & echo $! > "$g/child"; wait; fi
            if [ -f "$g/report.xml" ]; then
              read -r to < "$g/report-to"
              if [ -f "$g/link" ]; then ln -s "$g/report.xml" "$to"
              else while IFS= read -r line || [ -n "$line" ]; do printf '%s\\n' "$line"; done < "$g/report.xml" > "$to"; fi
            fi
            if [ -f "$g/says" ]; then while IFS= read -r line || [ -n "$line" ]; do printf '%s\\n' "$line"; done < "$g/says" >&2; fi
            read -r code < "$g/exit"
            exit "$code"
            """;

    private static final String FILE = "core/src/test/java/demo/ATest.java";
    private static final String NO_TESTS = "* What went wrong:\nExecution failed for task ':core:test'.\n> No tests found for given includes: [demo.ATest](--tests filter)\n";
    private static final String FAILING = "* What went wrong:\nExecution failed for task ':core:test'.\n> There were failing tests. See the report at: file:///x/index.html\n";

    static void run() throws IOException {
        if (Proc.WINDOWS) return;
        Path t = Files.createTempDirectory("sdlc-gradletest").toRealPath();
        try {
            owners(t.resolve("own"));
            roots(t.resolve("roots"));
            runs(t);
            launchers(t);
            alone();
        } finally {
            Runners.gradleOnPath("gradle");
            delete(t);
        }
    }

    private static void delete(Path dir) throws IOException {
        if (!Files.exists(dir, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return;
        try (Stream<Path> s = Files.walk(dir)) {
            for (Path p : s.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(p); // a link is removed, never followed
        }
    }

    private static void write(Path file, String text) throws IOException {
        sdlc.util.Fs.makeParent(file);
        Files.writeString(file, text);
    }

    private static void owners(Path own) throws IOException {
        for (String f : List.of("a/build.gradle", "k/build.gradle.kts", "both/pom.xml", "both/build.gradle", "m/pom.xml", "m/g/build.gradle", "a/inner/pom.xml", "s/settings.gradle")) write(own.resolve(f), "");
        String[][] shapes = {
                {"a/src/test/java/demo/ATest.java", "Gradle test"},
                {"k/src/test/java/demo/KTest.java", "Gradle test"},
                {"both/src/test/java/demo/BTest.java", "Maven Surefire"},
                {"m/src/test/java/demo/MTest.java", "Maven Surefire"},
                {"m/g/src/test/java/demo/GTest.java", "Gradle test"},
                {"a/inner/src/test/java/demo/ITest.java", "Maven Surefire"},
                {"a/src/test/kotlin/demo/KtTest.kt", ""},
                {"a/src/test/java/demo/Helper.java", ""},
                {"a/src/main/java/demo/ATest.java", ""},
                {"s/src/test/java/demo/STest.java", ""}};
        List<String> wrong = new java.util.ArrayList<>(), twice = new java.util.ArrayList<>();
        for (String[] s : shapes) {
            List<String> by = Runners.owners(own, s[0]);
            if (by.size() > 1) twice.add(s[0]);
            if (!String.join(",", by).equals(s[1])) wrong.add(s[0] + " -> " + by);
        }
        check("gradle: a Java test under src/test/java below build.gradle or build.gradle.kts is Gradle's, one below a pom.xml Maven's, by the nearer build file; "
                + "a folder with both is Maven's" + (wrong.isEmpty() ? "" : ": " + wrong), wrong.isEmpty());
        check("gradle: no file is run by both Maven and Gradle" + (twice.isEmpty() ? "" : ": " + twice), twice.isEmpty());
        check("gradle: Gradle takes no other file: not a Kotlin test, not a class not named as a test, not one outside src/test/java, not one below settings.gradle alone",
                Runners.owners(own, "a/src/test/kotlin/demo/KtTest.kt").isEmpty() && Runners.owners(own, "s/src/test/java/demo/STest.java").isEmpty());
    }

    private static void roots(Path r) throws IOException {
        write(r.resolve("settings.gradle"), "");
        write(r.resolve("x/settings.gradle.kts"), "");
        write(r.resolve("solo/build.gradle"), "");
        check("gradle: Gradle starts at the nearest folder at or above the module with settings.gradle or settings.gradle.kts",
                Runners.gradleRootOf(r, "core").isEmpty() && Runners.gradleRootOf(r, "x/y").equals("x") && Runners.gradleRootOf(r, "x").equals("x"));
        Path none = r.resolve("none");
        write(none.resolve("app/build.gradle"), "");
        check("gradle: with no settings file, at the module itself", Runners.gradleRootOf(none, "app").equals("app") && Runners.gradleRootOf(none, "").isEmpty());
    }

    // A checkout with a settings file at its top, a module core, and the stand-in as its gradlew; the stand-in's files are in given.
    private static Path repo(Path t, Path given) throws IOException {
        Path repo = t.resolve("repo");
        write(repo.resolve("settings.gradle"), "include 'core'\n");
        write(repo.resolve("build.gradle"), "");
        write(repo.resolve("core/build.gradle.kts"), "");
        write(repo.resolve(FILE), "package demo;\nclass ATest {}\n");
        Files.createDirectories(repo.resolve("core/build/test-results/test"));
        Files.createDirectories(given);
        write(repo.resolve("gradlew"), STAND_IN.replace("GIVEN", given.toString()).replace("BY", "wrapper"));
        write(given.resolve("report-to"), repo.resolve("core/build/test-results/test/TEST-given.xml") + "\n");
        return repo;
    }

    private static void given(Path g, int exit, String says, String report) throws IOException {
        for (String f : List.of("says", "report.xml", "hang", "link", "args", "by", "init-copy")) Files.deleteIfExists(g.resolve(f));
        Files.writeString(g.resolve("exit"), exit + "\n");
        if (says != null) Files.writeString(g.resolve("says"), says);
        if (report != null) Files.writeString(g.resolve("report.xml"), report);
    }

    private static List<String> args(Path g) throws IOException {
        return Files.exists(g.resolve("args")) ? Files.readAllLines(g.resolve("args")) : List.of();
    }

    private static final String CASES = """
            <testsuite name="demo.ATest">
              <testcase name="works()" classname="demo.ATest"/>
              <testcase name="fails()" classname="demo.ATest"><failure message="expected: &lt;1&gt; but was: &lt;2&gt;" type="org.opentest4j.AssertionFailedError">x</failure></testcase>
              <testcase name="throwsIt()" classname="demo.ATest"><failure message="java.lang.IllegalStateException: boom" type="java.lang.IllegalStateException">x</failure></testcase>
              <testcase name="four()" classname="demo.ATest$Inner"/>
              <testcase name="other()" classname="demo.ATestOther"/>
            </testsuite>
            """;

    private static void runs(Path t) throws IOException {
        Path g = t.resolve("given");
        Path repo = repo(t, g);
        Path reports = repo.resolve("core/build/test-results/test");

        given(g, 0, null, CASES);
        String got = Runners.gradleRun(repo, FILE, 60);
        check("gradle: the cases of the file's class and of a class nested in it are read; a failure that is not an assertion is an error; another class is not read",
                got.equals("PASSED works(); FAILED fails(); ERRORED throwsIt(); PASSED four()"));
        List<String> a = args(g);
        Path init = a.size() > 5 ? Path.of(a.get(5)) : Path.of("none");
        check("gradle: the command: no daemon, plain console, quiet, no build cache, the check's init script, the module by -p, the task test, the class by --tests",
                a.size() == 11 && a.subList(0, 5).equals(List.of("--no-daemon", "--console=plain", "-q", "--no-build-cache", "--init-script"))
                        && a.subList(6, 11).equals(List.of("-p", "core", "test", "--tests", "demo.ATest")) && "wrapper".equals(by(g)));
        check("gradle: the init script is there during the run, as the check wrote it, and is gone after it",
                Files.exists(g.resolve("init-copy")) && Files.readString(g.resolve("init-copy")).strip().equals(Runners.gradleInit().strip()) && !Files.exists(init));
        String script = Runners.gradleInit();
        check("gradle: the init script runs the task test of the project in the folder asked for, by its path, and acts in the build Gradle was started for only",
                script.contains("gradle.startParameter.currentDir") && script.contains("(project.path == ':' ? '' : project.path) + ':test'") && script.contains("if (gradle.parent == null)")
                        && script.contains("throw new GradleException(\"sdlc check: no project of this build is in the folder \""));
        check("gradle: a file under src/test is test support, one under src/main is not",
                Runners.gradleSupport("core/src/test/resources/a.json") && Runners.gradleSupport(FILE) && !Runners.gradleSupport("core/src/main/java/demo/A.java"));

        Files.writeString(reports.resolve("TEST-old.xml"), "<testsuite name=\"demo.ATest\"><testcase name=\"works()\" classname=\"demo.ATest\"/></testsuite>");
        given(g, 0, null, null);
        got = Runners.gradleRun(repo, FILE, 60);
        check("gradle: an old report is removed before the run, and a run that ends well with no report gives no result, never 'ran, no tests'",
                got.equals("no result: gave no result: Gradle ended without an error but wrote no test report in core/build/test-results/test, where the check reads it "
                        + "(a build that writes its test reports elsewhere, or not as JUnit XML, is not read)") && !Files.exists(reports.resolve("TEST-old.xml")));

        given(g, 0, null, "<testsuite name=\"demo.OtherTest\"><testcase name=\"x()\" classname=\"demo.OtherTest\"/></testsuite>");
        check("gradle: a run that ends well with a report of another class only: the file ran and has no tests", Runners.gradleRun(repo, FILE, 60).equals("ran, no tests"));

        given(g, 1, NO_TESTS, null);
        check("gradle: Gradle's failure for a filter that matched no test, alone, is 'ran, no tests'", Runners.gradleRun(repo, FILE, 60).equals("ran, no tests"));

        given(g, 1, NO_TESTS + "\n" + "* What went wrong:\nA problem occurred configuring project ':core'.\n> boom\n", null);
        got = Runners.gradleRun(repo, FILE, 60);
        check("gradle: beside another failure it is not taken for no tests", got.startsWith("no result: did not run (Gradle exit 1: Execution failed for task ':core:test'."));

        given(g, 1, FAILING, null);
        check("gradle: failing tests with no report give no result, with the reason",
                Runners.gradleRun(repo, FILE, 60).startsWith("no result: gave no result: Gradle says tests failed but wrote no test report in core/build/test-results/test"));

        given(g, 1, FAILING, "<testsuite name=\"demo.OtherTest\"><testcase name=\"x()\" classname=\"demo.OtherTest\"><failure type=\"java.lang.AssertionError\"/></testcase></testsuite>");
        check("gradle: failing tests of another class only: this one ran and has no tests", Runners.gradleRun(repo, FILE, 60).equals("ran, no tests"));

        for (String where : List.of(":compileJava", ":core:compileTestJava")) {
            given(g, 1, "x.java:3: error: ';' expected\n\n* What went wrong:\nExecution failed for task '" + where + "'.\n> Compilation failed; see the compiler output below.\n", null);
            check("gradle: Gradle's words for code that does not compile (" + where + ") make the file not compile", Runners.gradleRun(repo, FILE, 60).equals("broken: does not compile"));
        }

        given(g, 127, "gradlew: 1: exec: java: not found\n", null);
        check("gradle: a launcher that cannot start says so", Runners.gradleRun(repo, FILE, 60).equals("no result: Gradle could not be started (gradlew: 1: exec: java: not found)"));

        given(g, 1, "* What went wrong:\nA problem occurred evaluating root project 'repo'.\n> " + "y".repeat(400) + "\n\n* Try:\n> Run with --stacktrace\n", null);
        got = Runners.gradleRun(repo, FILE, 60);
        check("gradle: any other failure is no result, with the first thing Gradle says went wrong, bounded",
                got.startsWith("no result: did not run (Gradle exit 1: A problem occurred evaluating root project 'repo'. > yyy") && got.endsWith("...)") && !got.contains("Try")
                        && got.length() < 330);
        given(g, 3, "something odd\nat the end\n", null);
        check("gradle: with no such block, the last lines of its output", Runners.gradleRun(repo, FILE, 60).equals("no result: did not run (Gradle exit 3: something odd at the end)"));

        if (Proc.run(t, "sh", "-c", "command -v ln").ok()) {
            given(g, 0, null, CASES);
            Files.writeString(g.resolve("link"), "");
            got = Runners.gradleRun(repo, FILE, 60);
            check("gradle: a report that is a link is not read", Files.isSymbolicLink(reports.resolve("TEST-given.xml"))
                    && got.startsWith("no result: gave no result: Gradle ended without an error but wrote no test report"));
        } else {
            System.out.println("(gradle: a report that is a link was not tried: ln is not on the PATH)");
        }

        given(g, 0, null, null);
        Files.writeString(g.resolve("hang"), "");
        long start = System.nanoTime();
        got = Runners.gradleRun(repo, FILE, 2);
        long took = (System.nanoTime() - start) / 1_000_000_000L;
        check("gradle: a run that does not end within its bound timed out", got.equals("no result: timed out after 2 s") && took < 30);
        check("gradle: and no process of it is left", gone(g.resolve("pid")) && gone(g.resolve("child")));

        given(g, 0, null, CASES);
        Runners.gradleRunAlone(repo, FILE, "demo.ATest$Inner.four", 60);
        check("gradle: a test run alone is passed by --tests Class.method, alone", args(g).subList(8, args(g).size()).equals(List.of("test", "--tests", "demo.ATest$Inner.four")));

        write(repo.resolve("core/src/test/java/demo/BTest.java"), "package demo;\nclass BTest {}\n");
        given(g, 0, null, CASES);
        List<String> both = Runners.gradleRun(repo, List.of(FILE, "core/src/test/java/demo/BTest.java"), 60);
        check("gradle: two files of one module are one run, each class by its own --tests",
                args(g).subList(8, args(g).size()).equals(List.of("test", "--tests", "demo.ATest", "--tests", "demo.BTest")) && both.get(1).equals("ran, no tests"));

        write(repo.resolve("my core/build.gradle"), "");
        write(repo.resolve("x/-core/build.gradle"), "");
        given(g, 0, null, CASES);
        check("gradle: a module folder that cannot be passed safely is refused, and Gradle is not started",
                Runners.gradleRun(repo, "my core/src/test/java/demo/ATest.java", 60).equals("no result: was not run: its module folder has characters that cannot be passed to Gradle safely")
                        && Runners.gradleRun(repo, "x/-core/src/test/java/demo/ATest.java", 60).equals("no result: was not run: its module folder has characters that cannot be passed to Gradle safely")
                        && args(g).isEmpty());
        check("gradle: so is a class name", Runners.gradleRun(repo, "core/src/test/java/demo/A Test.java", 60)
                .equals("no result: was not run: a test file's name has characters that cannot be passed to Gradle safely"));

        Path outside = t.resolve("outside");
        Files.createDirectories(outside);
        Files.writeString(outside.resolve("TEST-keep.xml"), "<testsuite/>");
        delete(reports);
        Files.createSymbolicLink(reports, outside);
        check("gradle: a report folder that is a link out of the checkout is not cleared through it, and nothing is run",
                Runners.gradleRun(repo, FILE, 60).equals("no result: was not run: old test reports could not be removed, so a new result could not be told from an old one")
                        && Files.exists(outside.resolve("TEST-keep.xml")));
        Files.delete(reports);
        Files.createDirectories(reports);

        write(repo.resolve("core/build/classes/java/test/demo/ATest.class"), "");
        write(repo.resolve("core/build/classes/java/main/demo/A.class"), "");
        Runners.gradleForget(repo, FILE);
        check("gradle: forgetting what was built removes the module's compiled tests, not its compiled code",
                !Files.exists(repo.resolve("core/build/classes/java/test")) && Files.exists(repo.resolve("core/build/classes/java/main/demo/A.class")));
        delete(repo.resolve("core/build/classes/java/test"));
        Files.createSymbolicLink(repo.resolve("core/build/classes/java/test"), outside);
        Runners.gradleForget(repo, FILE);
        check("gradle: and never through a link out of the checkout", Files.exists(outside.resolve("TEST-keep.xml")));
    }

    private static String by(Path g) throws IOException {
        return Files.exists(g.resolve("by")) ? Files.readString(g.resolve("by")).strip() : "";
    }

    // The process whose id the file holds has ended (within 10 s: the kill reaches it at once, its end is seen a moment later).
    private static boolean gone(Path pidFile) throws IOException {
        if (!Files.exists(pidFile)) return false;
        long pid = Long.parseLong(Files.readString(pidFile).strip());
        for (int i = 0; i < 100; i++) {
            if (ProcessHandle.of(pid).map(ph -> !ph.isAlive()).orElse(true) || zombie(pid)) return true;
            try {
                Thread.sleep(100);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return false;
    }

    // Linux: a process that ended and that no parent reaped yet, as where the self test is the first process of a container.
    private static boolean zombie(long pid) {
        try {
            String stat = Files.readString(Path.of("/proc", pid + "", "stat"));
            return stat.substring(stat.lastIndexOf(')') + 1).strip().startsWith("Z");
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    private static void launchers(Path t) throws IOException {
        Path g = t.resolve("given2");
        Files.createDirectories(g);
        Path bin = t.resolve("bin");
        write(bin.resolve("gradle"), STAND_IN.replace("GIVEN", g.toString()).replace("BY", "path"));
        if (!bin.resolve("gradle").toFile().setExecutable(true)) throw new IOException("cannot make the stand-in runnable");

        // a wrapper above the checkout is not the checkout's
        Path parent = t.resolve("parent"), repo = parent.resolve("repo");
        write(parent.resolve("gradlew"), STAND_IN.replace("GIVEN", g.toString()).replace("BY", "outside"));
        write(repo.resolve("build.gradle"), "");
        write(repo.resolve("src/test/java/demo/ATest.java"), "package demo;\nclass ATest {}\n");
        Files.createDirectories(repo.resolve("build/test-results/test"));
        write(g.resolve("report-to"), repo.resolve("build/test-results/test/TEST-given.xml") + "\n");
        String file = "src/test/java/demo/ATest.java";

        Runners.gradleOnPath("sdlc-selftest-no-such-gradle");
        given(g, 0, null, CASES);
        check("gradle: with no gradlew in the checkout and no gradle on the PATH, Gradle is not available, and a wrapper outside the checkout is not used",
                Runners.gradleRun(repo, file, 60).equals("no result: Gradle is not available (no gradlew in the repository, no gradle on the PATH)") && by(g).isEmpty());

        Runners.gradleOnPath(bin.resolve("gradle").toString());
        given(g, 0, null, CASES);
        String got = Runners.gradleRun(repo, file, 60);
        List<String> a = args(g);
        check("gradle: else gradle on the PATH; a module that is its own root is not named by -p",
                "path".equals(by(g)) && got.startsWith("PASSED works()") && !a.contains("-p") && a.subList(6, a.size()).equals(List.of("test", "--tests", "demo.ATest")));

        Path deep = t.resolve("deep");
        write(deep.resolve("gradlew"), STAND_IN.replace("GIVEN", g.toString()).replace("BY", "wrapper"));
        write(deep.resolve("x/settings.gradle"), "");
        write(deep.resolve("x/app/build.gradle"), "");
        write(deep.resolve("x/app/src/test/java/demo/ATest.java"), "package demo;\nclass ATest {}\n");
        Files.createDirectories(deep.resolve("x/app/build/test-results/test"));
        write(g.resolve("report-to"), deep.resolve("x/app/build/test-results/test/TEST-given.xml") + "\n");
        given(g, 0, null, CASES);
        got = Runners.gradleRun(deep, "x/app/src/test/java/demo/ATest.java", 60);
        a = args(g);
        check("gradle: a gradlew above the build's root, inside the checkout, is used, and the module is named from that root",
                "wrapper".equals(by(g)) && got.startsWith("PASSED works()") && a.subList(6, 8).equals(List.of("-p", "app")));
    }

    private static void alone() {
        String f = "src/test/java/demo/ATest.java";
        check("gradle: alone, a method is Class.method, in a nested class too, and a JUnit 4 name is the method's",
                Runners.gradleAlone(f, "demo.ATest", "zero()").equals("demo.ATest.zero") && Runners.gradleAlone(f, "demo.ATest$Inner", "four()").equals("demo.ATest$Inner.four")
                        && Runners.gradleAlone(f, "demo.ATest", "zero").equals("demo.ATest.zero"));
        check("gradle: a run of a parameterized test, as Gradle names it, names no method",
                Runners.gradleAlone(f, "demo.ATest", "[1] 0").equals("not alone: its reported name does not begin with the name of a method, so it names no method"));
        check("gradle: nor does a display name", Runners.gradleAlone(f, "demo.ATest", "halves a number").equals("not alone: it is reported by a display name, which names no method"));
        check("gradle: a name that cannot be passed safely, and another class, are refused with the reason",
                Runners.gradleAlone(f, "demo.ATest", "we-ird()").equals("not alone: its class or method name has characters that cannot be passed to Gradle safely")
                        && Runners.gradleAlone(f, "demo.OtherTest", "x()").startsWith("not alone: it is reported under the class demo.OtherTest"));
    }
}
