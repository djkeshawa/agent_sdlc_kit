package sdlc.selftest;

import static sdlc.selftest.Asserts.check;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import sdlc.check.Change;
import sdlc.check.Check;
import sdlc.check.Finding;
import sdlc.check.Finding.Level;
import sdlc.check.Integrity;
import sdlc.core.Config;
import sdlc.core.Ctx;
import sdlc.core.Trusted;
import sdlc.util.Proc;

// Gradle build logic that obligation 2 of a mandate's verdict and the text check count as build files: by its name, and in included builds.
final class BuildLogicTests {
    private BuildLogicTests() {}

    private static final String MANDATE = "{\"mandate\":\"v0\",\"id\":\"m\",\"intent\":\"Change one thing\",\"scope\":{\"paths\":[\"**\"]},"
            + "\"oracle\":{\"scenarios\":[\"test/KeepTest.java\"]}}\n";

    private static final String SETTINGS = """
            rootProject.name = 'demo'
            pluginManagement {
                includeBuild 'build-logic'
            }
            includeBuild('libs/plugins') // plugins of the libraries
            // includeBuild 'commented-out'
            /* includeBuild 'blocked-out' */
            println "includeBuild 'in-a-string'"
            settings.includeBuild(file("tools/conventions"))
            includeBuild "$rootDir/more-logic"
            includeBuild("${settingsDir}/braced/")
            includeBuild('../outside-the-repository')
            include 'app'
            """;

    static void run() throws IOException {
        Path savedRoot = Ctx.root;
        Config savedCfg = Ctx.cfg;
        Path literal = Files.createTempDirectory("sdlc-buildlogic").toRealPath();
        Path unread = Files.createTempDirectory("sdlc-buildlogic-unread").toRealPath();
        try {
            Trusted.env = name -> null;
            literal(literal);
            unread(unread);
        } finally {
            Trusted.env = System::getenv;
            Ctx.root = savedRoot;
            Ctx.cfg = savedCfg;
            delete(literal);
            delete(unread);
        }
    }

    private static void literal(Path repo) throws IOException {
        write(repo, "settings.gradle", SETTINGS);
        write(repo, "build.gradle", "plugins { id 'java' }\n");
        write(repo, "sample/settings.gradle", "includeBuild '..'\nincludeBuild('../shared')\n");
        write(repo, "kotlin/settings.gradle.kts", "pluginManagement {\n    includeBuild(\"kbuild\")\n}\n");
        write(repo, "build-logic/src/main/java/Conventions.java", "class Conventions {}\n");
        write(repo, "test/KeepTest.java", "class KeepTest {}\n");
        write(repo, "docs/mandates/m.json", MANDATE);
        base(repo);

        check("build logic: a change to no build file leaves obligation 2 satisfied", obligation2(repo, "app/src/main/java/App.java").equals("satisfied"));
        for (String named : List.of("buildSrc/src/main/groovy/TestConventions.groovy", "app/buildSrc/build.gradle.kts", "ci/tests.gradle", "conventions/java.gradle.kts",
                "logic/demo.tests.gradle.dcl", "gradle/libs.versions.toml", "catalogs/deps.versions.toml", "src/main/resources/x.gradle")) {
            check("build logic: " + named + " is a build file by its name", obligation2(repo, named).equals("violated"));
        }
        for (String lookalike : List.of("notes/buildSrc.md", "mybuildSrc/A.java", "buildSrcs/A.java", "notes/x.gradle.md", "notes/versions.toml")) {
            check("build logic: " + lookalike + " is not a build file", obligation2(repo, lookalike).equals("satisfied"));
        }
        for (String inBuild : List.of("build-logic/src/main/java/Conventions.java", "libs/plugins/src/main/groovy/Plugin.groovy", "tools/conventions/src/A.java",
                "more-logic/src/B.java", "braced/src/B.java", "shared/src/C.java", "kotlin/kbuild/src/main/kotlin/D.kt")) {
            check("build logic: " + inBuild + " is in a build that a settings file includes", obligation2(repo, inBuild).equals("violated"));
        }
        for (String not : List.of("commented-out/E.java", "blocked-out/E.java", "in-a-string/F.java", "sample/src/H.java", "kotlin/src/main/kotlin/K.kt", "build-logic-old/A.java")) {
            check("build logic: " + not + " is in no included build", obligation2(repo, not).equals("satisfied"));
        }

        write(repo, "build-logic/src/main/java/Conventions.java", "class Conventions { int skip; }\n");
        String edited = verdict(repo, true);
        check("build logic: a file of an included build is listed with the settings file that includes it",
                edited.contains("build-logic/src/main/java/Conventions.java (in build-logic, a build that settings.gradle includes)") && code == 1);
        write(repo, "settings.gradle", SETTINGS.replace("    includeBuild 'build-logic'\n", ""));
        String removed = verdict(repo, true);
        check("build logic: the settings file is read as it was before the change: a change that stops including a build and edits it lists the edit",
                removed.contains("violated  build files and test configuration are unchanged") && removed.contains("build-logic/src/main/java/Conventions.java (in build-logic"));
        reset(repo);
        write(repo, "settings.gradle", SETTINGS + "includeBuild 'new-logic'\n");
        write(repo, "new-logic/src/N.java", "class N {}\n");
        check("build logic: and as it is after the change: a change that includes a new build lists its files", verdict(repo, true).contains("new-logic/src/N.java (in new-logic"));
        reset(repo);

        write(repo, "gradlew", "#!/bin/sh\nexec java -jar gradle/wrapper/gradle-wrapper.jar \"$@\"\n");
        write(repo, "gradle/wrapper/gradle-wrapper.properties", "distributionUrl=https\\://example.com/gradle.zip\n");
        write(repo, "buildSrc/src/main/groovy/TestConventions.groovy", "class TestConventions {}\n");
        write(repo, "ci/tests.gradle", "test {\n    ignoreFailures = true\n}\n");
        write(repo, "build-logic/src/main/kotlin/Tests.kt", "fun tests(t: Test) { t.apply { ignoreFailures = true } }\n");
        write(repo, "app/src/main/java/App.java", "class App {}\n");
        List<Finding> found = Integrity.scan(Change.of(null));
        for (String file : List.of("gradlew", "gradle/wrapper/gradle-wrapper.properties", "buildSrc/src/main/groovy/TestConventions.groovy", "ci/tests.gradle")) {
            check("build logic: the text check says " + file + " is build configuration", only(found, Level.NOTE, "build configuration changed", file, "added"));
        }
        check("build logic: and a file of an included build, with the settings file that includes it",
                only(found, Level.NOTE, "build configuration changed", "build-logic/src/main/kotlin/Tests.kt", "added, in build-logic, a build that settings.gradle includes"));
        check("build logic: a source of the project is not build configuration", found.stream().noneMatch(f -> f.path().equals("app/src/main/java/App.java")));
        check("build logic: test failures ignored in a script plugin outside gradle/ are a problem",
                only(found, Level.PROBLEM, "test failures ignored by the build", "ci/tests.gradle", "ignoreFailures = true"));
        check("build logic: and in a plugin of an included build", only(found, Level.PROBLEM, "test failures ignored by the build", "build-logic/src/main/kotlin/Tests.kt", "ignoreFailures"));
        reset(repo);
    }

    private static void unread(Path repo) throws IOException {
        write(repo, "settings.gradle", "rootProject.name = 'u'\ndef logic = 'build-logic'\nincludeBuild(logic)\ninclude 'app'\n");
        write(repo, "build.gradle", "plugins { id 'java' }\n");
        write(repo, "app/build.gradle", "plugins { id 'java' }\n");
        write(repo, "build-logic/build.gradle", "plugins { id 'groovy-gradle-plugin' }\n");
        write(repo, "more-logic/settings.gradle", "rootProject.name = 'more-logic'\n");
        write(repo, "test/KeepTest.java", "class KeepTest {}\n");
        write(repo, "docs/mandates/m.json", MANDATE);
        base(repo);

        for (String maybe : List.of("build-logic/src/main/java/P.java", "app/src/main/java/App.java", "more-logic/src/Q.java")) {
            check("build logic: " + maybe + " may be in a build that a settings file includes where the check cannot read the folder", obligation2(repo, maybe).equals("unknown"));
        }
        for (String not : List.of("src/main/java/Root.java", "docs/readme.md", "tools/x.txt")) {
            check("build logic: " + not + " is in no folder with a build of its own, so in no included build", obligation2(repo, not).equals("satisfied"));
        }
        write(repo, "build-logic/src/main/java/P.java", "class P {}\n");
        String maybe = verdict(repo, false);
        check("build logic: where the build may have changed, the tests' results are unknown and the command does not fail",
                maybe.contains("unknown   build files and test configuration are unchanged") && maybe.contains("includeBuild(logic)")
                && maybe.contains("unknown   scenarios found, ran and passed") && maybe.contains("the build may have changed, so no test result of this run can be relied on") && code == 0);
        List<Finding> found = Integrity.scan(Change.of(null));
        check("build logic: the text check says the file may be build configuration",
                only(found, Level.NOTE, "build configuration may have changed", "build-logic/src/main/java/P.java", "may be the build that settings.gradle includes with includeBuild(logic)"));
        write(repo, "ci/tests.gradle", "test { }\n");
        check("build logic: a changed build file makes it violated, not unknown", obligation2(repo, null).equals("violated"));
        reset(repo);

        for (String form : List.of("includeBuild('/work/build-logic')", "includeBuild('build-$name')", "includeBuild(\"build-${name}\")", "includeBuild('build' + '-logic')",
                "includeBuild('''build-logic''')", "includeBuild('..\\\\build-logic')", "includeBuild ''", "includeBuild 'build-logic', 'x'", "includeBuild(file('build-logic').parentFile)")) {
            write(repo, "settings.gradle", "rootProject.name = 'u'\n" + form + "\n");
            commit(repo, form);
            check("build logic: " + form + " names a folder the check cannot read", obligation2(repo, "build-logic/src/main/java/P.java").equals("unknown"));
        }
        write(repo, "settings.gradle", "rootProject.name = 'u'\nincludeBuild('build-logic') { name = 'logic' }\n");
        commit(repo, "a plain path with a block after it");
        check("build logic: a block after the call leaves its plain path read", obligation2(repo, "build-logic/src/main/java/P.java").equals("violated")
                && obligation2(repo, "app/src/main/java/App.java").equals("satisfied"));

        write(repo, "settings.gradle", "rootProject.name = 'u'\napply from: 'gradle/more.gradle'\ninclude 'app'\n");
        write(repo, "gradle/more.gradle", "includeBuild 'more-logic'\n");
        commit(repo, "includes in a script the settings file applies");
        check("build logic: a build included by a script that is not a settings file is read as a place the check cannot read",
                obligation2(repo, "more-logic/src/Q.java").equals("unknown") && obligation2(repo, "app/src/main/java/App.java").equals("unknown"));
        check("build logic: a folder with no build of its own is still in no included build", obligation2(repo, "tools/x.txt").equals("satisfied"));
    }

    private static int code;

    private static String obligation2(Path repo, String file) throws IOException {
        if (file != null) write(repo, file, "changed\n");
        String said = verdict(repo, true);
        if (file != null) reset(repo);
        for (String line : said.split("\n")) {
            if (line.endsWith("build files and test configuration are unchanged   [read from git]")) return line.strip().split("\\s+")[0];
        }
        return "(no line)";
    }

    private static String verdict(Path repo, boolean noRun) {
        PrintStream out = System.out;
        ByteArrayOutputStream sink = new ByteArrayOutputStream();
        System.setOut(new PrintStream(sink, true, StandardCharsets.UTF_8));
        try {
            code = Check.run(noRun ? Map.of("mandate", "m", "no-run", "true") : Map.of("mandate", "m", "selftest-runner", "true", "runs", "1"));
        } finally {
            System.setOut(out);
        }
        return sink.toString(StandardCharsets.UTF_8).replace("\r\n", "\n");
    }

    private static boolean only(List<Finding> all, Level level, String kind, String path, String detail) {
        List<Finding> hits = all.stream().filter(f -> f.kind().equals(kind) && f.path().equals(path)).toList();
        boolean ok = hits.size() == 1 && hits.get(0).level() == level && hits.get(0).detail().contains(detail);
        if (!ok) System.out.println("    integrity findings: " + all);
        return ok;
    }

    private static void base(Path repo) throws IOException {
        git(repo, "init", "-q", "-b", "main");
        commit(repo, "base");
        Ctx.init(repo);
    }

    private static void commit(Path repo, String subject) {
        git(repo, "add", "-A");
        git(repo, "-c", "user.name=selftest", "-c", "user.email=selftest@example.com", "-c", "commit.gpgsign=false", "-c", "core.hooksPath=/dev/null", "commit", "-q", "-m", subject);
    }

    private static void reset(Path repo) {
        git(repo, "reset", "-q", "--hard");
        git(repo, "clean", "-fdq");
    }

    private static void write(Path repo, String rel, String text) throws IOException {
        Path f = repo.resolve(rel);
        sdlc.util.Fs.makeParent(f);
        Files.writeString(f, text);
    }

    private static void git(Path repo, String... args) {
        String[] cmd = new String[args.length + 1];
        cmd[0] = "git";
        System.arraycopy(args, 0, cmd, 1, args.length);
        Proc p = Proc.run(repo, cmd);
        if (!p.ok()) throw new IllegalStateException("git " + String.join(" ", args) + ": " + p.err());
    }

    private static void delete(Path dir) throws IOException {
        try (Stream<Path> s = Files.walk(dir)) {
            for (Path p : s.sorted(Comparator.reverseOrder()).toList()) {
                p.toFile().setWritable(true);
                Files.deleteIfExists(p);
            }
        }
    }
}
