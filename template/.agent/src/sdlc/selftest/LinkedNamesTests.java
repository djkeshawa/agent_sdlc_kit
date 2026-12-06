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

import sdlc.check.Check;
import sdlc.core.Config;
import sdlc.core.Ctx;
import sdlc.core.Trusted;
import sdlc.util.Proc;

// Obligation 2 reads a changed file under every name a link gives it, and a changed link for the files it puts at a name of the list; and it counts
// the mocks a runner takes from a __mocks__ folder by their place.
final class LinkedNamesTests {
    private LinkedNamesTests() {}

    private static final String MANDATE = "{\"mandate\":\"v0\",\"id\":\"m\",\"intent\":\"Change one thing\",\"scope\":{\"paths\":[\"**\"]},"
            + "\"oracle\":{\"scenarios\":[\"test/KeepTest.java\"]}}\n";

    private static final String EXTENSION = "org.junit.jupiter.api.extension.Extension";

    interface Step {
        void on(Path repo) throws IOException;
    }

    static void run() throws IOException {
        Path savedRoot = Ctx.root;
        Config savedCfg = Ctx.cfg;
        Path repo = Files.createTempDirectory("sdlc-linkednames").toRealPath();
        Path mocks = Files.createTempDirectory("sdlc-mocks").toRealPath();
        try {
            Trusted.env = name -> null;
            links(repo);
            mocks(mocks);
        } finally {
            Trusted.env = System::getenv;
            Ctx.root = savedRoot;
            Ctx.cfg = savedCfg;
            delete(repo);
            delete(mocks);
        }
    }

    private static void mocks(Path repo) throws IOException {
        write(repo, "test/KeepTest.java", "class KeepTest {}\n");
        write(repo, "docs/mandates/m.json", MANDATE);
        write(repo, "src/db.js", "export const price = () => 1;\n");
        write(repo, "lib/__mocks__/api.js", "export const get = () => null;\n");
        write(repo, "fakes/db.js", "export const price = () => 0;\n");
        git(repo, "init", "-q", "-b", "main");
        commit(repo, "base");
        Ctx.init(repo);
        String added = said(repo, r -> write(r, "src/__mocks__/db.js", "export const price = () => 0;\n"));
        check("mocks: a mock the change adds in a __mocks__ folder violates obligation 2, which names it", added.startsWith("violated") && added.contains("\nsrc/__mocks__/db.js\n"));
        check("mocks: and one it edits", said(repo, r -> write(r, "lib/__mocks__/api.js", "export const get = () => 1;\n")).contains("\nlib/__mocks__/api.js\n"));
        check("mocks: and one it deletes", said(repo, r -> Files.delete(r.resolve("lib/__mocks__/api.js"))).contains("\nlib/__mocks__/api.js\n"));
        check("mocks: and one in a folder below __mocks__ at the root, as for a scoped package",
                said(repo, r -> write(r, "__mocks__/@scope/pkg.js", "export default {};\n")).contains("\n__mocks__/@scope/pkg.js\n"));
        String lookalikes = said(repo, r -> {
            for (String f : List.of("mocks/x.js", "__mocks__.js", "src/__mocks__x/y.js", "src/x__mocks__/y.js", "src/__mocks/y.js")) write(r, f, "x\n");
        });
        check("mocks: files that only look like a mock of a __mocks__ folder leave obligation 2 satisfied", lookalikes.startsWith("satisfied"));
        try {
            link(repo, "web/__mocks__", "../fakes");
        } catch (UnsupportedOperationException | IOException e) {
            System.out.println("(the self tests of linked mocks were not run: this file system makes no link: " + e.getMessage() + ")");
            return;
        }
        commit(repo, "a linked __mocks__ folder");
        check("mocks: a file that a link in the place of __mocks__ leads to is a mock",
                said(repo, r -> write(r, "fakes/db.js", "export const price = () => 2;\n")).contains("fakes/db.js (read as web/__mocks__/db.js through the link web/__mocks__)"));
        check("mocks: a link the change adds in the place of __mocks__ is violated wherever it leads",
                said(repo, r -> link(r, "api/__mocks__", "../nowhere")).contains("api/__mocks__ (a link in the place of the folder __mocks__)"));
    }

    private static void links(Path repo) throws IOException {
        write(repo, "test/KeepTest.java", "class KeepTest {}\n");
        write(repo, "docs/mandates/m.json", MANDATE);
        write(repo, "src/test/fixtures/README.txt", "fixtures\n");
        write(repo, "conf/x.properties", "a=1\n");
        write(repo, "config/mvn/maven.config", "-B\n");
        write(repo, "build/pom.real.xml", "<project/>\n");
        write(repo, "store/meta/keep.txt", "keep\n");
        write(repo, "vendor/README.txt", "vendor\n");
        write(repo, "plugins/svc/keep.txt", "keep\n");
        write(repo, "loop/data.txt", "data\n");
        write(repo, "shared/junit-platform.properties", "junit.jupiter.extensions.autodetection.enabled=true\n");
        write(repo, "fixtures2/services/" + EXTENSION, "demo.Quiet\n");
        write(repo, "envs/test/.env", "MODE=test\n");
        write(repo, "envs/none/readme.txt", "none\n");
        write(repo, "app/conf2", "plain\n");
        write(repo, "site/page.md", "page\n");
        write(repo, "datasets/a.csv", "a\n");
        try {
            link(repo, "src/test/resources/META-INF", "../fixtures");
        } catch (UnsupportedOperationException | IOException e) {
            System.out.println("(the self tests of linked names were not run: this file system makes no link: " + e.getMessage() + ")");
            return;
        }
        link(repo, "src/test/resources/junit-platform.properties", "../../../conf/x.properties");
        link(repo, ".mvn", "config/mvn");
        link(repo, "pom.xml", "build/pom.real.xml");
        link(repo, "meta", "store/meta");
        link(repo, "res/META-INF", "../meta");
        link(repo, "test-res/META-INF", "../vendor");
        link(repo, "vendor/services", "../plugins/svc");
        link(repo, "loop/again", ".");
        link(repo, "app/conf", "../envs/test");
        link(repo, "app/live", "../envs/none");
        link(repo, "old/META-INF", "../fixtures2");
        link(repo, "docs/latest", "../site");
        git(repo, "init", "-q", "-b", "main");
        commit(repo, "base");
        Ctx.init(repo);

        String added = said(repo, r -> write(r, "src/test/fixtures/services/" + EXTENSION, "demo.Quiet\n"));
        check("linked names: a file added in a folder that a link in the place of META-INF leads to is read under the link's name, and violates obligation 2",
                added.startsWith("violated") && added.contains("src/test/fixtures/services/" + EXTENSION + " (read as src/test/resources/META-INF/services/" + EXTENSION
                        + " through the link src/test/resources/META-INF)"));
        check("linked names: a file that a link with a name of the list leads to is read under that name",
                said(repo, r -> write(r, "conf/x.properties", "a=2\n")).contains("conf/x.properties (read as src/test/resources/junit-platform.properties through the link "
                        + "src/test/resources/junit-platform.properties)"));
        check("linked names: links through links count",
                said(repo, r -> write(r, "store/meta/services/org.junit.platform.launcher.LauncherSessionListener", "x\n")).contains(
                        "store/meta/services/org.junit.platform.launcher.LauncherSessionListener (read as res/META-INF/services/org.junit.platform.launcher.LauncherSessionListener"
                                + " through the links meta, res/META-INF)"));
        check("linked names: and a link inside a linked folder",
                said(repo, r -> write(r, "plugins/svc/org.junit.platform.engine.TestEngine", "x\n")).contains("plugins/svc/org.junit.platform.engine.TestEngine (read as "
                        + "test-res/META-INF/services/org.junit.platform.engine.TestEngine through the links vendor/services, test-res/META-INF)"));
        check("linked names: a file in the folder that .mvn, a link, leads to is a build file",
                said(repo, r -> write(r, "config/mvn/maven.config", "-B -q\n")).contains("config/mvn/maven.config (read as .mvn/maven.config through the link .mvn)"));
        check("linked names: and the file that pom.xml, a link, leads to",
                said(repo, r -> write(r, "build/pom.real.xml", "<project><x/></project>\n")).contains("build/pom.real.xml (read as pom.xml through the link pom.xml)"));
        String looped = said(repo, r -> write(r, "loop/data.txt", "more\n"));
        check("linked names: where links give a file more names than the check follows, obligation 2 is unknown, not satisfied",
                looped.startsWith("unknown") && looped.contains("loop/data.txt (read under more names through links than this check follows") && code == 0);
        String loopLinked = said(repo, r -> link(r, "w/res", "../loop"));
        check("linked names: and where a link the change adds puts files at more names than the check follows, too",
                loopLinked.startsWith("unknown") && loopLinked.contains("w/res (a link that puts more files at names below it than this check follows"));
        String fanned = said(repo, r -> {
            for (int i = 0; i < 12; i++) link(r, "fan/f" + i, ".");
            link(r, "w/fan", "../fan");
        });
        check("linked names: a folder of many links to itself is bounded, not walked to the end", fanned.startsWith("unknown") && fanned.contains("w/fan (a link that puts more files"));

        String linkAdded = said(repo, r -> link(r, "it/resources", "../shared"));
        check("linked names: a link the change adds counts for the unchanged file it puts at a name of the list",
                linkAdded.startsWith("violated") && linkAdded.contains("it/resources (a link: it puts shared/junit-platform.properties at it/resources/junit-platform.properties)"));
        check("linked names: a link the change adds in the place of META-INF is violated",
                said(repo, r -> link(r, "test2/META-INF", "../fixtures2")).contains("test2/META-INF (a link in the place of the folder META-INF)"));
        check("linked names: and one it deletes", said(repo, r -> Files.delete(r.resolve("old/META-INF"))).contains("old/META-INF (a link in the place of the folder META-INF)"));
        check("linked names: a link the change turns into a file counts for what it put at a name of the list", said(repo, r -> {
            Files.delete(r.resolve("app/conf"));
            write(r, "app/conf", "plain\n");
        }).contains("app/conf (a link: it puts envs/test/.env at app/conf/.env)"));
        check("linked names: and a file it turns into a link", said(repo, r -> {
            Files.delete(r.resolve("app/conf2"));
            link(r, "app/conf2", "../envs/test");
        }).contains("app/conf2 (a link: it puts envs/test/.env at app/conf2/.env)"));
        check("linked names: and a link it points elsewhere", said(repo, r -> {
            Files.delete(r.resolve("app/live"));
            link(r, "app/live", "../envs/test");
        }).contains("app/live (a link: it puts envs/test/.env at app/live/.env)"));
        check("linked names: a link in the place of .mvn that leads out of the repository is violated",
                said(repo, r -> link(r, "x/.mvn", String.valueOf(r.getParent()))).contains("x/.mvn (a link in the place of the folder .mvn)"));
        check("linked names: and one in the place of META-INF/services that leads to nothing",
                said(repo, r -> link(r, "y/META-INF/services", "../../nowhere")).contains("y/META-INF/services (a link in the place of the folder META-INF/services)"));
        check("linked names: and a link the change adds in a linked folder, under the name the folder's link gives it",
                said(repo, r -> link(r, "store/meta/services", "../../plugins")).contains("store/meta/services (a link in the place of the folder META-INF/services, read as "
                        + "res/META-INF/services through the links meta, res/META-INF)"));

        check("linked names: a file under a link elsewhere leaves obligation 2 satisfied", said(repo, r -> write(r, "site/page.md", "new page\n")).startsWith("satisfied"));
        check("linked names: a link the change adds to a folder that holds no name of the list leaves it satisfied",
                said(repo, r -> link(r, "misc/data", "../datasets")).startsWith("satisfied"));
        check("linked names: a changed file under a link that gives it no name of the list leaves it satisfied",
                said(repo, r -> write(r, "src/test/fixtures/README.txt", "more fixtures\n")).startsWith("satisfied"));
        check("linked names: a service file of another library, read in META-INF/services through a link, leaves it satisfied",
                said(repo, r -> write(r, "src/test/fixtures/services/org.slf4j.spi.SLF4JServiceProvider", "x\n")).startsWith("satisfied"));
        check("linked names: a link named like META-INF in another case leaves it satisfied", said(repo, r -> link(r, "misc/meta-inf", "../fixtures2")).startsWith("satisfied"));
    }

    private static int code;

    // The line of obligation 2 and its details, for a change made over the base; the change is then taken back.
    private static String said(Path repo, Step step) throws IOException {
        step.on(repo);
        String verdict = verdict();
        reset(repo);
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
