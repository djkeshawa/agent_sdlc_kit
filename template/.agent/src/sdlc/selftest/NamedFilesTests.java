package sdlc.selftest;

import static sdlc.selftest.Asserts.check;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.Map;
import java.util.stream.Stream;

import sdlc.check.Check;
import sdlc.core.Config;
import sdlc.core.Ctx;
import sdlc.core.Trusted;
import sdlc.util.Proc;

// Obligation 2 counts the files a file of the list names: the setup files of a Vitest or Vite configuration, and the parent and module POMs a
// pom.xml names under another name.
final class NamedFilesTests {
    private NamedFilesTests() {}

    private static final String MANDATE = "{\"mandate\":\"v0\",\"id\":\"m\",\"intent\":\"Change one thing\",\"scope\":{\"paths\":[\"**\"]},"
            + "\"oracle\":{\"scenarios\":[\"test/KeepTest.java\"]}}\n";

    interface Step {
        void on(Path repo) throws IOException;
    }

    static void run() throws IOException {
        Path savedRoot = Ctx.root;
        Config savedCfg = Ctx.cfg;
        Path vitest = Files.createTempDirectory("sdlc-setupfiles").toRealPath();
        Path maven = Files.createTempDirectory("sdlc-parentpoms").toRealPath();
        Path deep = Files.createTempDirectory("sdlc-deeppoms").toRealPath();
        try {
            Trusted.env = name -> null;
            vitest(vitest);
            maven(maven);
            deep(deep);
        } finally {
            Trusted.env = System::getenv;
            Ctx.root = savedRoot;
            Ctx.cfg = savedCfg;
            delete(vitest);
            delete(maven);
            delete(deep);
        }
    }

    private static void base(Path repo) throws IOException {
        write(repo, "test/KeepTest.java", "class KeepTest {}\n");
        write(repo, "docs/mandates/m.json", MANDATE);
        write(repo, "src/app.txt", "app\n");
    }

    private static void vitest(Path repo) throws IOException {
        base(repo);
        write(repo, "package.json", "{\"type\":\"module\",\"main\":\"src/index.js\",\"devDependencies\":{\"vitest\":\"3.2.4\"}}\n");
        write(repo, "vitest.config.js", """
                import { defineConfig } from 'vitest/config';
                const plain = /`/; // a regular expression with a quote in it
                // setupFiles: ['./src/old.js'],
                export default defineConfig({
                  test: {
                    include: ['src/**/*.test.js'],
                    setupFiles: ['./src/setup.js', '/src/slash.js', 'src/bare.js'],
                    globalSetup: './env/global.js',
                    coverage: { reportsDirectory: './cov' },
                  },
                });
                """);
        for (String f : new String[] {"src/setup.js", "src/slash.js", "src/bare.js", "env/global.js", "src/old.js", "src/index.js", "src/other.js", "src/app.test.js"})
            write(repo, f, "export {};\n");
        write(repo, "web/vite.config.ts", """
                export default {
                  test: { 'setupFiles': `tests-setup/setup`, globalSetup: [fileURLToPath(new URL('./g.ts', import.meta.url)), '/g2.ts'] },
                };
                """);
        write(repo, "web/tests-setup/setup.ts", "export {};\n");
        write(repo, "web/g.ts", "export {};\n");
        write(repo, "web/g2.ts", "export {};\n");
        write(repo, "g2.ts", "export {};\n");
        write(repo, "rooted/vitest.config.mjs", "export default { root: 'app', test: { setupFiles: ['./setup.js'] } };\n");
        write(repo, "rooted/app/setup.js", "export {};\n");
        write(repo, "rooted/setup.js", "export {};\n");
        write(repo, "here/vitest.config.js", "export default { root: __dirname, test: { setupFiles: 'h.js' } };\n");
        write(repo, "here/h.js", "export {};\n");
        write(repo, "dyn/vitest.config.js", "const setups = ['./a.js'];\nexport default { test: { setupFiles: setups } };\n");
        write(repo, "dyn/src/x.js", "export {};\n");
        write(repo, "spread/vitest.config.js", "export default { test: { setupFiles: [...shared, './a.js'] } };\n");
        write(repo, "spread/a.js", "export {};\n");
        write(repo, "called/vitest.config.js", "export default { test: { globalSetup: list() } };\n");
        write(repo, "called/a.js", "export {};\n");
        write(repo, "tmpl/vitest.config.js", "export default { test: { setupFiles: [`./${name}.js`] } };\n");
        write(repo, "tmpl/a.js", "export {};\n");
        write(repo, "assigned/vitest.config.js", "const config = { test: {} };\nconfig.test.setupFiles = ['./as.js'];\nexport default config;\n");
        write(repo, "assigned/as.js", "export {};\n");
        write(repo, "joined/vitest.config.js", "import { resolve } from 'node:path';\nexport default { test: { setupFiles: [resolve(__dirname, 'support', 'setup.js')] } };\n");
        write(repo, "joined/support/setup.js", "export {};\n");
        write(repo, "cfa/vitest.config.js", """
                export default {
                  root: 'app',
                  resolve: { alias: { '@db': './src/fake-db.js' } },
                  test: { include: ['src/**/*.test.js'], coverage: { include: ['src/cov.js'], reportsDirectory: './cov' } },
                };
                """);
        for (String f : new String[] {"cfa/src/fake-db.js", "cfa/src/cov.js", "cfa/app/main.js", "cfa/src/a.test.js"}) write(repo, f, "export {};\n");
        git(repo, "init", "-q", "-b", "main");
        commit(repo, "base");
        Ctx.init(repo);

        String setup = said(repo, r -> write(r, "src/setup.js", "vi.mock('./db.js');\n"));
        check("setup files: a change to a file the Vitest configuration names with setupFiles violates obligation 2, with the file and the configuration",
                setup.startsWith("violated") && setup.contains("src/setup.js (a setup file that vitest.config.js names with setupFiles)"));
        check("setup files: and one it names with globalSetup", said(repo, r -> write(r, "env/global.js", "x\n")).contains("env/global.js (a setup file that vitest.config.js names with globalSetup)"));
        check("setup files: a leading / is read from the project's folder", said(repo, r -> write(r, "src/slash.js", "x\n")).contains("src/slash.js (a setup file that"));
        check("setup files: a path without ./ is read from the configuration's folder", said(repo, r -> write(r, "src/bare.js", "x\n")).contains("src/bare.js (a setup file that"));
        check("setup files: a setup file the change deletes", said(repo, r -> Files.delete(r.resolve("src/setup.js"))).contains("src/setup.js (a setup file that"));
        check("setup files: a file named only before the change counts: the change drops the key and edits the file", said(repo, r -> {
            write(r, "vitest.config.js", "export default {};\n");
            write(r, "src/setup.js", "x\n");
        }).contains("src/setup.js (a setup file that vitest.config.js names with setupFiles)"));
        check("setup files: a file named only after the change counts", said(repo, r -> {
            write(r, "vitest.config.js", "export default { test: { setupFiles: ['./src/other.js'] } };\n");
            write(r, "src/other.js", "x\n");
        }).contains("src/other.js (a setup file that vitest.config.js names with setupFiles)"));
        check("setup files: a key in quotes, a template with no ${} and a name with no extension, which Vite reads with one, in a Vite configuration",
                said(repo, r -> write(r, "web/tests-setup/setup.ts", "x\n")).contains("web/tests-setup/setup.ts (a setup file that web/vite.config.ts names with setupFiles)"));
        check("setup files: the string in a call, read from the configuration's folder",
                said(repo, r -> write(r, "web/g.ts", "x\n")).contains("web/g.ts (a setup file that web/vite.config.ts names with globalSetup)"));
        check("setup files: a leading / in a configuration below the root is read from its project's folder, not from the repository's",
                said(repo, r -> write(r, "web/g2.ts", "x\n")).contains("web/g2.ts (a setup file that web/vite.config.ts names with globalSetup)")
                        && said(repo, r -> write(r, "g2.ts", "x\n")).startsWith("satisfied"));
        check("setup files: and the strings of a call joined as a path", said(repo, r -> write(r, "joined/support/setup.js", "x\n")).contains("joined/support/setup.js (a setup file that"));
        check("setup files: a key given by an assignment", said(repo, r -> write(r, "assigned/as.js", "x\n")).contains("assigned/as.js (a setup file that assigned/vitest.config.js names"));
        check("setup files: a path read from the folder root names", said(repo, r -> write(r, "rooted/app/setup.js", "x\n")).contains("rooted/app/setup.js (a setup file that"));
        check("setup files: a root of __dirname is the configuration's folder", said(repo, r -> write(r, "here/h.js", "x\n")).contains("here/h.js (a setup file that"));
        check("setup files: past a regular expression with a quote in it, the key is read",
                said(repo, r -> write(r, "src/setup.js", "x\n")).contains("src/setup.js (a setup file that vitest.config.js names with setupFiles)"));

        String commented = said(repo, r -> write(r, "src/old.js", "x\n"));
        check("setup files: a file a key in a comment names makes obligation 2 unknown, not satisfied", commented.startsWith("unknown")
                && commented.contains("src/old.js (vitest.config.js names it with setupFiles where this check reads a comment or a string)"));
        String dyn = said(repo, r -> write(r, "dyn/src/x.js", "x\n"));
        check("setup files: a value that is a name makes obligation 2 unknown for a change in the project, with the key and the file",
                dyn.startsWith("unknown") && dyn.contains("dyn/src/x.js (in the folder of dyn/vitest.config.js, whose setupFiles this check cannot read: it may name this file)"));
        check("setup files: and a spread", said(repo, r -> write(r, "spread/a.js", "x\n")).startsWith("unknown"));
        check("setup files: and a call with no string in it", said(repo, r -> write(r, "called/a.js", "x\n")).contains("called/a.js (in the folder of called/vitest.config.js, whose globalSetup"));
        check("setup files: and a template with ${} in it", said(repo, r -> write(r, "tmpl/a.js", "x\n")).startsWith("unknown"));
        check("setup files: a change outside a project whose key this check cannot read is not unknown for it", said(repo, r -> write(r, "src/other.js", "x\n")).startsWith("satisfied"));

        check("setup files: an ordinary change in a project with setupFiles that leaves the setup files alone is satisfied", said(repo, r -> {
            write(r, "src/other.js", "x\n");
            write(r, "src/app.test.js", "x\n");
        }).startsWith("satisfied"));
        check("setup files: the file a root key names is not a setup file, nor one beside the configuration that the root moves away from",
                said(repo, r -> write(r, "rooted/setup.js", "x\n")).startsWith("satisfied"));
        check("setup files: strings of include, root, alias and coverage make no file runner configuration", said(repo, r -> {
            for (String f : new String[] {"cfa/src/fake-db.js", "cfa/src/cov.js", "cfa/app/main.js", "cfa/src/a.test.js"}) write(r, f, "x\n");
        }).startsWith("satisfied"));
        check("setup files: nor does the main of package.json", said(repo, r -> write(r, "src/index.js", "x\n")).startsWith("satisfied"));

        if (!linksMade(repo)) return;
        write(repo, "real/setup.js", "export {};\n");
        link(repo, "lnk", "real");
        write(repo, "linked/vitest.config.js", "export default { test: { setupFiles: ['../lnk/setup.js'] } };\n");
        commit(repo, "linked");
        check("setup files: a setup file reached through a link counts under the name the configuration gives it", said(repo, r -> write(r, "real/setup.js", "x\n"))
                .contains("real/setup.js (read as lnk/setup.js through the link lnk): lnk/setup.js is a setup file that linked/vitest.config.js names with setupFiles"));
        check("setup files: and the link the change points elsewhere", said(repo, r -> {
            Files.delete(r.resolve("lnk"));
            link(r, "lnk", "src");
        }).startsWith("violated"));

        write(repo, "a/real/setup.js", "export {};\n");
        write(repo, "b/real/setup.js", "export {};\n");
        link(repo, "mid", "a");
        link(repo, "lnk2", "mid/real");
        write(repo, "moved/vitest.config.js", "export default { test: { setupFiles: ['../lnk2/setup.js'] } };\n");
        commit(repo, "a link in the middle");
        String moved = said(repo, r -> {
            Files.delete(r.resolve("mid"));
            link(r, "mid", "b");
        });
        check("setup files: a link the change leaves as it is while a link on its way moves counts for the setup file it then puts at the name",
                moved.startsWith("violated") && moved.contains("lnk2 (a link: it puts ") && moved.contains("/real/setup.js at lnk2/setup.js; the change moves where it leads through mid): "
                        + "lnk2/setup.js is a setup file that moved/vitest.config.js names with setupFiles"));
        check("setup files: and a change beside it that moves no link is satisfied", said(repo, r -> write(r, "b/real/other.js", "x\n")).startsWith("satisfied"));

        write(repo, "real2/setup.js", "export {};\n");
        link(repo, "abs", repo + "/real2");
        write(repo, "absolute/vitest.config.js", "export default { test: { setupFiles: ['../abs/setup.js'] } };\n");
        commit(repo, "a link this check cannot read");
        String unread = said(repo, r -> write(r, "real2/setup.js", "x\n"));
        check("setup files: a setup file reached only through a link this check cannot read leaves obligation 2 unknown, not satisfied",
                unread.startsWith("unknown") && unread.contains("abs (a link to " + repo + "/real2, in the working folder"));
    }

    private static final String JUNIT = "<dependencies><dependency><groupId>org.junit.jupiter</groupId><artifactId>junit-jupiter</artifactId></dependency></dependencies>\n";

    private static String pom(String inner) {
        return "<project xmlns=\"http://maven.apache.org/POM/4.0.0\">\n  <modelVersion>4.0.0</modelVersion>\n" + inner + "</project>\n";
    }

    private static void maven(Path repo) throws IOException {
        base(repo);
        write(repo, "pom.xml", pom("""
                  <parent><groupId>demo</groupId><artifactId>parent</artifactId><version>1</version><relativePath>build/parent.xml</relativePath></parent>
                  <!-- <modules><module>old.xml</module></modules> -->
                  <modules><module>mods/app.xml</module><module>lib</module></modules>
                  <profiles><profile><id>ci</id><modules><module>prof.xml</module></modules></profile></profiles>
                  <build><plugins><plugin><configuration><parent><relativePath>plugin.xml</relativePath></parent></configuration></plugin></plugins></build>
                """ + JUNIT));
        write(repo, "build/parent.xml", pom("  <parent><relativePath>../base/root.xml</relativePath></parent>\n"));
        write(repo, "base/root.xml", pom("  <packaging>pom</packaging>\n"));
        write(repo, "mods/app.xml", pom("  <artifactId>app</artifactId>\n"));
        write(repo, "lib/pom.xml", pom("  <parent><relativePath>../parentdir</relativePath></parent>\n"));
        write(repo, "parentdir/pom.xml", pom("  <parent>\n    <relativePath>\n      pp.xml\n    </relativePath>\n  </parent>\n"));
        write(repo, "parentdir/pp.xml", pom(""));
        write(repo, "prof.xml", pom(""));
        write(repo, "old.xml", pom(""));
        write(repo, "plugin.xml", pom(""));
        write(repo, "away/pom.xml", pom("  <parent><relativePath>../../outside/x.xml</relativePath></parent>\n"));
        write(repo, "outside/x.xml", pom(""));
        write(repo, "empty/pom.xml", pom("  <parent><relativePath/></parent>\n"));
        write(repo, "plain/pom.xml", pom("  <parent><groupId>demo</groupId><artifactId>parent</artifactId><version>1</version></parent>\n"));
        write(repo, "plain/other.xml", pom(""));
        write(repo, "cdata/pom.xml", pom("  <parent><relativePath><![CDATA[c.xml]]></relativePath></parent>\n"));
        write(repo, "cdata/c.xml", pom(""));
        write(repo, "four/pom.xml", pom("  <subprojects><subproject>a&amp;b&#x2F;s.xml</subproject></subprojects>\n"));
        write(repo, "four/a&b/s.xml", pom(""));
        git(repo, "init", "-q", "-b", "main");
        commit(repo, "base");
        Ctx.init(repo);

        String parent = said(repo, r -> write(r, "build/parent.xml", pom("<build><testResources/></build>\n")));
        check("parent poms: a change to the file a pom.xml names as its parent by relativePath violates obligation 2, with the file and the pom.xml",
                parent.startsWith("violated") && parent.contains("build/parent.xml (the parent POM that pom.xml names with relativePath)"));
        check("parent poms: and to the parent that parent names, from its own folder",
                said(repo, r -> write(r, "base/root.xml", pom("x"))).contains("base/root.xml (the parent POM that build/parent.xml names with relativePath)"));
        check("parent poms: a relativePath that names a folder means its pom.xml, whose own parent counts",
                said(repo, r -> write(r, "parentdir/pp.xml", pom("x"))).contains("parentdir/pp.xml (the parent POM that parentdir/pom.xml names with relativePath)"));
        check("parent poms: a module that names a file", said(repo, r -> write(r, "mods/app.xml", pom("x"))).contains("mods/app.xml (a module POM that pom.xml names with module)"));
        check("parent poms: and a module of a profile", said(repo, r -> write(r, "prof.xml", pom("x"))).contains("prof.xml (a module POM that pom.xml names with module)"));
        check("parent poms: the text of a CDATA section is read as text", said(repo, r -> write(r, "cdata/c.xml", pom("x"))).contains("cdata/c.xml (the parent POM that"));
        check("parent poms: a subproject, as Maven 4 writes it, with the entities of XML read",
                said(repo, r -> write(r, "four/a&b/s.xml", pom("x"))).contains("four/a&b/s.xml (a module POM that four/pom.xml names with subproject)"));
        check("parent poms: a file deleted counts too", said(repo, r -> Files.delete(r.resolve("build/parent.xml"))).contains("build/parent.xml (the parent POM that"));
        check("parent poms: a module in a comment is not read", said(repo, r -> write(r, "old.xml", pom("x"))).startsWith("satisfied"));
        check("parent poms: nor a relativePath outside the parent of the project", said(repo, r -> write(r, "plugin.xml", pom("x"))).startsWith("satisfied"));
        check("parent poms: a pom.xml with no relativePath changes nothing", said(repo, r -> write(r, "plain/other.xml", pom("x"))).startsWith("satisfied"));
        check("parent poms: an ordinary change beside them is satisfied", said(repo, r -> write(r, "src/app.txt", "more\n")).startsWith("satisfied"));
        check("parent poms: a relativePath that leaves the repository names no file in it", said(repo, r -> write(r, "outside/x.xml", pom("x"))).startsWith("satisfied"));
        check("parent poms: a module the change adds at the file a pom.xml names", said(repo, r -> {
            write(r, "away/pom.xml", pom("  <modules><module>added.xml</module></modules>\n"));
            write(r, "away/added.xml", pom(""));
        }).contains("away/added.xml (a module POM that away/pom.xml names with module)"));

        if (!linksMade(repo)) return;
        write(repo, "buildreal/p.xml", pom(""));
        link(repo, "bl", "buildreal");
        write(repo, "linked/pom.xml", pom("  <parent><relativePath>../bl/p.xml</relativePath></parent>\n"));
        commit(repo, "linked");
        check("parent poms: a parent reached through a link counts under the name the pom.xml gives it", said(repo, r -> write(r, "buildreal/p.xml", pom("x")))
                .contains("buildreal/p.xml (read as bl/p.xml through the link bl): bl/p.xml is the parent POM that linked/pom.xml names with relativePath"));

        write(repo, "pa/p.xml", pom(""));
        write(repo, "pb/p.xml", pom(""));
        link(repo, "pmid", "pa");
        link(repo, "pl", "pmid");
        write(repo, "lp/pom.xml", pom("  <parent><relativePath>../pl/p.xml</relativePath></parent>\n"));
        commit(repo, "a link in the middle");
        String moved = said(repo, r -> {
            Files.delete(r.resolve("pmid"));
            link(r, "pmid", "pb");
        });
        check("parent poms: a link the change leaves as it is while a link on its way moves counts for the parent it then puts at the name",
                moved.startsWith("violated") && moved.contains("the change moves where it leads through pmid): pl/p.xml is the parent POM that lp/pom.xml names with relativePath"));
    }

    // Parents are followed 16 files deep: the 16th is read, and one past it makes obligation 2 unknown.
    private static void deep(Path repo) throws IOException {
        base(repo);
        write(repo, "pom.xml", pom("  <parent><relativePath>c1.xml</relativePath></parent>\n"));
        for (int i = 1; i <= 16; i++) write(repo, "c" + i + ".xml", pom("  <parent><relativePath>c" + (i + 1) + ".xml</relativePath></parent>\n"));
        write(repo, "c17.xml", pom(""));
        git(repo, "init", "-q", "-b", "main");
        commit(repo, "base");
        Ctx.init(repo);
        check("parent poms: the 16th parent is read", said(repo, r -> write(r, "c16.xml", pom("x"))).contains("c16.xml (the parent POM that c15.xml names with relativePath)"));
        String past = said(repo, r -> write(r, "c17.xml", pom("x")));
        check("parent poms: one past the 16th makes obligation 2 unknown", past.startsWith("unknown")
                && past.contains("c17.xml (pom.xml names parent or module POMs more than 16 deep: this check does not read past that, and one it does not read may name this file)"));
        check("parent poms: and so for every other change there", said(repo, r -> write(r, "src/app.txt", "x\n")).startsWith("unknown"));
    }

    private static boolean linksMade(Path repo) {
        try {
            link(repo, "probe", "x");
            Files.delete(repo.resolve("probe"));
            return true;
        } catch (UnsupportedOperationException | IOException e) {
            System.out.println("(the self tests of named files through links were not run: this file system makes no link: " + e.getMessage() + ")");
            return false;
        }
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
