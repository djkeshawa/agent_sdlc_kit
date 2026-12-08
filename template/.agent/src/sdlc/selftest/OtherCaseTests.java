package sdlc.selftest;

import static sdlc.selftest.Asserts.check;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import sdlc.check.Check;
import sdlc.core.Config;
import sdlc.core.Ctx;
import sdlc.core.Trusted;
import sdlc.util.Proc;

// Obligation 2 for a changed path that is a build file only when letter case is ignored: unknown, as a file system that ignores letter case reads it
// as the build file and the check cannot tell which machine runs the tests.
final class OtherCaseTests {
    private OtherCaseTests() {}

    private static final String MANDATE = "{\"mandate\":\"v0\",\"id\":\"m\",\"intent\":\"Change one thing\",\"scope\":{\"paths\":[\"**\"]},"
            + "\"oracle\":{\"scenarios\":[\"test/KeepTest.java\"]}}\n";
    private static final String OTHER = "a name of the list of build files in another letter case: a machine whose file system ignores letter case reads it as "
            + "the build file, and this check cannot tell which machine runs the tests";
    private static final String EXTENSION = "org.junit.jupiter.api.extension.Extension";

    interface Step {
        void on(Path repo) throws IOException;
    }

    static void run() throws IOException {
        Path savedRoot = Ctx.root;
        Config savedCfg = Ctx.cfg;
        Path repo = Files.createTempDirectory("sdlc-othercase").toRealPath(), probe = Files.createTempDirectory("sdlc-casefs").toRealPath();
        try {
            Trusted.env = name -> null;
            names(repo, probe);
        } finally {
            Trusted.env = System::getenv;
            Ctx.root = savedRoot;
            Ctx.cfg = savedCfg;
            delete(repo);
            delete(probe);
        }
    }

    private static void names(Path repo, Path probe) throws IOException {
        boolean unix = File.separatorChar == '/', links = unix && linksMade(repo);
        write(repo, "test/KeepTest.java", "class KeepTest {}\n");
        write(repo, "docs/mandates/m.json", MANDATE);
        write(repo, "src/app.txt", "app\n");
        write(repo, "old/TSConfig.json/README.md", "notes\n");
        write(repo, "real/README.txt", "packages\n");
        write(repo, "real2/README.txt", "packages\n");
        if (links) {
            link(repo, "vendor/Node_Modules", "../real");
            link(repo, "vendor2/node_modules", "../real2");
        }
        git(repo, "init", "-q", "-b", "main");
        commit(repo, "base");
        Ctx.init(repo);

        Files.writeString(probe.resolve("Package.json"), "{}\n");
        boolean ignores = Files.exists(probe.resolve("package.json"));
        System.out.println("(the file system of this machine " + (ignores ? "ignores letter case: it reads Package.json as package.json"
                : "keeps letter case apart: Package.json is not package.json here") + ")");
        String here = said(repo, r -> write(r, "Package.json", "{}\n"));
        check("other letter case: Package.json leaves obligation 2 unknown and fails nothing, whichever way this machine's file system reads the name",
                here.startsWith("unknown") && here.contains("\nPackage.json (" + OTHER + ")\n") && code == 0);

        for (String f : List.of("web/POM.XML", "Node_Modules/pkg/index.js", "web/.ENV", "app/Vitest.Config.ts", "src/test/resources/Meta-Inf/services/" + EXTENSION,
                "src/main/java/Org/JUnit/jupiter/api/Assertions.java", "web/TsConfig.App.json", ".MVN/maven.config", "web/Yarn.Lock")) {
            String one = said(repo, r -> write(r, f, "x\n"));
            check("other letter case: " + f + " is a build file only when letter case is ignored: obligation 2 is unknown, names it and says why, and nothing fails",
                    one.startsWith("unknown") && one.contains("\n" + f + " (" + OTHER + ")\n") && code == 0);
        }
        for (String f : List.of("package.json", "web/pom.xml", "node_modules/pkg/index.js")) {
            String one = said(repo, r -> write(r, f, "x\n"));
            check("other letter case: " + f + ", written as the list has it, still violates obligation 2", one.startsWith("violated") && one.contains("\n" + f + "\n") && code == 1);
        }
        String both = said(repo, r -> {
            write(r, "Package.json", "{}\n");
            write(r, "web/pom.xml", "<project/>\n");
        });
        check("other letter case: beside a build file written as the list has it, the obligation is violated, not unknown, and names that file",
                both.startsWith("violated") && both.contains("\nweb/pom.xml\n") && !both.contains("Package.json") && code == 1);
        String alike = said(repo, r -> {
            for (String f : List.of("package.json5", "my-package.json", "Packages.json", "web/POM.XML.bak", "Node_Modules.txt", "docs/Node_Modules_notes/x.md", "web/ENV",
                    "src/main/java/com/acme/Org/JUnit/Helper.java")) write(r, f, "x\n");
        });
        check("other letter case: names that only look like a build file in another letter case leave obligation 2 satisfied", alike.startsWith("satisfied") && code == 0);
        String gradle = said(repo, r -> write(r, "Build.Gradle.kts", "\n"));
        check("other letter case: a name of Gradle build logic in another letter case violates obligation 2, as before", gradle.startsWith("violated") && gradle.contains("\nBuild.Gradle.kts\n"));

        String ignoring = ", where Vite and Vitest look for a file of the list on a machine whose file system ignores letter case)\n";
        String added = said(repo, r -> write(r, "src/TSConfig.json/x.ts", "export {}\n"));
        check("other letter case: a change that adds a folder src/TSConfig.json leaves obligation 2 unknown, with the folder",
                added.startsWith("unknown") && added.contains("\nsrc/TSConfig.json (the change adds a folder of this name" + ignoring) && code == 0);
        String removed = said(repo, r -> {
            Files.delete(r.resolve("old/TSConfig.json/README.md"));
            Files.delete(r.resolve("old/TSConfig.json"));
        });
        check("other letter case: a change that removes a folder old/TSConfig.json leaves obligation 2 unknown, with the folder",
                removed.startsWith("unknown") && removed.contains("\nold/TSConfig.json (the change removes a folder of this name" + ignoring) && code == 0);
        check("other letter case: an edit inside a folder TSConfig.json that both commits hold leaves obligation 2 satisfied",
                said(repo, r -> write(r, "old/TSConfig.json/README.md", "more notes\n")).startsWith("satisfied"));

        if (unix && !ignores && named(repo, "package.jſon") && named(repo, "pacKage.json")) {
            for (String f : List.of("package.jſon", "pacKage.json")) {
                String one = said(repo, r -> write(r, f, "{}\n"));
                check("other letter case: " + f + ", with a letter whose upper or lower case is a plain letter, leaves obligation 2 unknown",
                        one.startsWith("unknown") && one.contains("\n" + f + " (" + OTHER + ")\n") && code == 0);
            }
        } else System.out.println("(the self tests of a name with a long s or a Kelvin sign were not run on this system: it makes no file of such a name, its file system ignores letter case and reads the name as package.json, or it is not Unix)");
        if (links) {
            String linked = said(repo, r -> write(r, "real/pkg/index.js", "x\n"));
            check("other letter case: a changed file that an unchanged link reads as vendor/Node_Modules/pkg/index.js leaves obligation 2 unknown, with the name and the link",
                    linked.startsWith("unknown") && linked.contains("\nreal/pkg/index.js (read as vendor/Node_Modules/pkg/index.js through the link vendor/Node_Modules, " + OTHER + ")\n")
                            && code == 0);
            String exact = said(repo, r -> write(r, "real2/pkg/index.js", "x\n"));
            check("other letter case: beside it, a changed file that a link reads as vendor2/node_modules/pkg/index.js still violates obligation 2",
                    exact.startsWith("violated") && exact.contains("\nreal2/pkg/index.js (read as vendor2/node_modules/pkg/index.js through the link vendor2/node_modules)\n"));
        } else System.out.println("(the self tests of a link named in another letter case were not run: this system makes no link the tests can use)");
    }

    // Whether this system takes the name for a file: where Java writes file names in an encoding without the letter (a locale of ASCII,
    // as in the tool's image), it cannot.
    private static boolean named(Path repo, String name) {
        try {
            repo.resolve(name);
            return true;
        } catch (java.nio.file.InvalidPathException e) {
            return false;
        }
    }

    private static boolean linksMade(Path repo) {
        try {
            link(repo, "probe", "x");
            Files.delete(repo.resolve("probe"));
            return true;
        } catch (UnsupportedOperationException | IOException e) {
            return false;
        }
    }

    private static int code;

    // The line of obligation 2 and its details, for a change made over the base; the change is then taken back.
    private static String said(Path repo, Step step) throws IOException {
        step.on(repo);
        String verdict = verdict();
        git(repo, "reset", "-q", "--hard");
        git(repo, "clean", "-fdq");
        StringBuilder out = new StringBuilder();
        boolean in = false;
        for (String line : verdict.split("\n")) {
            if (line.endsWith("build files and test configuration are unchanged   [read from git]")) {
                in = true;
                out.append(line.strip()).append('\n');
            } else if (in && line.startsWith("              ")) out.append(line.strip()).append('\n');
            else if (in) break;
        }
        String said = out.length() == 0 ? "(no line)" : out.toString();
        return said.startsWith("violated") == (code == 1) ? said : "(exit " + code + ") " + said;
    }

    private static String verdict() {
        PrintStream out = System.out;
        ByteArrayOutputStream sink = new ByteArrayOutputStream();
        System.setOut(new PrintStream(sink, true, StandardCharsets.UTF_8));
        try {
            code = Check.run(Map.of("mandate", "m", "no-run", "true"));
        } finally {
            System.setOut(out);
        }
        return sink.toString(StandardCharsets.UTF_8).replace("\r\n", "\n");
    }

    private static void link(Path repo, String rel, String target) throws IOException {
        Path at = repo.resolve(rel);
        sdlc.util.Fs.makeParent(at);
        Files.createSymbolicLink(at, Path.of(target));
    }

    private static void commit(Path repo, String subject) {
        git(repo, "add", "-A");
        git(repo, "-c", "user.name=selftest", "-c", "user.email=selftest@example.com", "-c", "commit.gpgsign=false", "-c", "core.hooksPath=/dev/null", "commit", "-q", "-m", subject);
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
