package sdlc.selftest;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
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

    // Windows: its temporary folder is a path such as C:\Users\...\Temp, which is no Unix path, and git reads a link's target back with / for \.
    private static final boolean WINDOWS = Proc.WINDOWS;

    private static final String ABSOLUTE = "an absolute target, which the test runs read on their machine, not in the commit";
    private static final String OF_WINDOWS = "a target written as a path of Windows, with a drive letter or a \\, which the test runs read on their machine, "
            + "not in the commit";

    interface Step {
        void on(Path repo) throws IOException;
    }

    static void run() throws IOException {
        Path savedRoot = Ctx.root;
        Config savedCfg = Ctx.cfg;
        Path vitest = Files.createTempDirectory("sdlc-setupfiles").toRealPath();
        Path maven = Files.createTempDirectory("sdlc-parentpoms").toRealPath();
        Path deep = Files.createTempDirectory("sdlc-deeppoms").toRealPath();
        Path reach = Files.createTempDirectory("sdlc-vitestreach").toRealPath();
        Path gate = Files.createTempDirectory("sdlc-vitestgate").toRealPath();
        Path config = Files.createTempDirectory("sdlc-mavenconfig").toRealPath();
        try {
            Trusted.env = name -> null;
            vitest(vitest);
            maven(maven);
            mavenConfig(config);
            deep(deep);
            reach(reach);
            gate(gate);
        } finally {
            Trusted.env = System::getenv;
            Ctx.root = savedRoot;
            Ctx.cfg = savedCfg;
            delete(vitest);
            delete(maven);
            delete(deep);
            delete(reach);
            delete(gate);
            delete(config);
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

        String dyn = alone(repo, "dyn/vitest.config.js", "const setups = ['./a.js'];\nexport default { test: { setupFiles: setups } };\n", r -> write(r, "src/other.js", "x\n"));
        check("setup files: a value that is a name makes obligation 2 unknown for every changed file, in one line with the configuration and the key",
                dyn.equals("unknown   build files and test configuration are unchanged   [read from git]\n"
                        + "dyn/vitest.config.js (this check cannot read its setupFiles, which may name any file of the change)\n"));
        check("setup files: and the value it is given by its own name is read", dyn.contains("its setupFiles, which") && !dyn.contains("dyn/a.js"));
        String[][] unreadValues = {
            {"a spread", "spread/vitest.config.js", "export default { test: { setupFiles: [...shared, './a.js'] } };\n", "setupFiles"},
            {"a call with no string in it", "called/vitest.config.js", "export default { test: { globalSetup: list() } };\n", "globalSetup"},
            {"a template with ${} in it", "tmpl/vitest.config.js", "export default { test: { setupFiles: [`./${name}.js`] } };\n", "setupFiles"},
            {"a key in a comment", "comment/vitest.config.js", "// setupFiles: ['./src/old.js'],\nexport default {};\n", "setupFiles"},
            {"a key in a comment before an =", "comment2/vitest.config.js", "const x /* setupFiles */ = ['./a.js'];\nexport default {};\n", "setupFiles"},
            {"a key in a string of another key", "string/vitest.config.js", "export default { test: { include: ['globalSetup/**'] } };\n", "globalSetup"},
            {"a computed key", "computed/vitest.config.js", "export default { test: { ['setupFiles']: ['./a.js'] } };\n", "setupFiles"},
            {"a key set with brackets", "bracket/vitest.config.js", "const c = { test: {} };\nc.test['setupFiles'] = ['./a.js'];\nexport default c;\n", "setupFiles"},
            {"a key held in a name", "named/vitest.config.js", "const K = 'setupFiles';\nexport default { test: { [K]: ['./a.js'] } };\n", "setupFiles"},
            {"a key in a list of entries", "entries/vitest.config.js", "export default { test: Object.fromEntries([['setupFiles', ['./a.js']]]) };\n", "setupFiles"},
            {"a key in what is read as a regular expression", "regex/vitest.config.js",
                "const s = { in: 8 };\nconst h = s.in / 2; const l = `/`;\nexport default { test: {\n  setupFiles:\n    ['./a.js'] } };\n", "setupFiles"},
            {"a key used with no value given", "short/vitest.config.js", "import setupFiles from './list.js';\nexport default { test: { setupFiles } };\n", "setupFiles"},
            {"an array that an operator goes on with", "op/vitest.config.js", "export default { test: { setupFiles: ['./a.js'].concat(more) } };\n", "setupFiles"},
            {"an array that goes on with a call on the next line", "opnl/vitest.config.js", "export default { test: { setupFiles: ['./a.js']\n  .map((f) => f) } };\n", "setupFiles"},
            {"an array as const", "asconst/vitest.config.ts", "export default { test: { setupFiles: ['./a.js'] as const } };\n", "setupFiles"},
            {"a name written with a \\ escape", "escape/vitest.config.js", "export default { test: { setup\\u0046iles: ['./a.js'] } };\n", "names written with a \\ escape"},
            {"an import whose path holds a \\ escape", "impesc/vitest.config.js", "import s from './vitest\\u002eshared.js';\nexport default s;\n", "import"},
        };
        for (String[] u : unreadValues) {
            String got = alone(repo, u[1], u[2], r -> write(r, "src/other.js", "x\n"));
            check("setup files: " + u[0] + " makes obligation 2 unknown for every changed file, with the configuration and what it cannot read",
                    got.startsWith("unknown") && got.contains(u[1] + " (this check cannot read its " + u[3] + ", which may name any file of the change)"));
        }
        check("setup files: a value read on the next line, after a statement, is still read", alone(repo, "nl/vitest.config.js",
                "const c = { test: {} };\nc.test.setupFiles = ['./a.js']\nexport default c;\n", r -> write(r, "nl/a.js", "x\n")).contains("nl/a.js (a setup file that nl/vitest.config.js names"));
        check("setup files: the words in a file of the list with none of them read change nothing else", said(repo, r -> write(r, "src/other.js", "x\n")).startsWith("satisfied"));

        check("setup files: an ordinary change in a project with setupFiles that leaves the setup files alone is satisfied", said(repo, r -> {
            write(r, "src/other.js", "x\n");
            write(r, "src/app.test.js", "x\n");
        }).startsWith("satisfied"));
        String beside = said(repo, r -> write(r, "rooted/setup.js", "x\n"));
        check("setup files: one beside a configuration with a root may be a setup file, as the root key may not be Vitest's: unknown, not violated",
                beside.startsWith("unknown") && beside.contains("rooted/setup.js (a setup file that rooted/vitest.config.mjs names with setupFiles if it reads it from rooted, "
                        + "one of the folders it may read it from)"));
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
                unread.startsWith("unknown") && unread.contains("abs (") && (WINDOWS ? (unread.contains(ABSOLUTE) || unread.contains(OF_WINDOWS)) && code == 0
                        : unread.contains("an absolute target")));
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
        write(repo, "four2/pom.xml", pom("  <profiles><profile><id>p</id><subprojects><subproject>ps.xml</subproject></subprojects></profile></profiles>\n"));
        write(repo, "four2/ps.xml", pom(""));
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
        check("parent poms: and a subproject of a profile", said(repo, r -> write(r, "four2/ps.xml", pom("x"))).contains("four2/ps.xml (a module POM that four2/pom.xml names with subproject)"));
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

    // .mvn/maven.config gives Maven arguments: the file it names with -f is the POM, read as a pom.xml is, and any other file it names is a build
    // file; what this check cannot read for sure there makes obligation 2 unknown.
    private static void mavenConfig(Path repo) throws IOException {
        base(repo);
        write(repo, ".mvn/maven.config", "# the build of the project\n-f\nproject.xml\n-s\nci/settings.xml\n-Dsuite=ci/suite.txt\n-T 1C\n-P\ntest\n-pl\nsrc\n-fae\n");
        write(repo, "project.xml", pom("  <parent><relativePath>build/parent.xml</relativePath></parent>\n"));
        write(repo, "build/parent.xml", pom(""));
        write(repo, "ci/settings.xml", "<settings/>\n");
        write(repo, "ci/suite.txt", "all\n");
        write(repo, "b/.mvn/maven.config", "-fapp.xml\n-gsglobal.xml\n");
        write(repo, "b/app.xml", pom(""));
        write(repo, "b/global.xml", "<settings/>\n");
        write(repo, "c/.mvn/maven.config", "--file=c.xml\n");
        write(repo, "c/c.xml", pom(""));
        write(repo, "d/.mvn/maven.config", "--file d.xml\n");
        write(repo, "d/d.xml", pom(""));
        write(repo, "e/.mvn/maven.config", "-f\nsub\n");
        write(repo, "e/sub/pom.xml", pom("  <modules><module>m.xml</module></modules>\n"));
        write(repo, "e/sub/m.xml", pom(""));
        git(repo, "init", "-q", "-b", "main");
        commit(repo, "base");
        Ctx.init(repo);

        String pomOf = said(repo, r -> write(r, "project.xml", pom("<build><testResources/></build>\n")));
        check("maven.config: a change to the file .mvn/maven.config names with -f violates obligation 2, with the file and why",
                pomOf.startsWith("violated") && pomOf.contains("project.xml (the POM that .mvn/maven.config names with -f)"));
        check("maven.config: that file is read as a pom.xml is: its parent counts",
                said(repo, r -> write(r, "build/parent.xml", pom("x"))).contains("build/parent.xml (the parent POM that project.xml names with relativePath)"));
        check("maven.config: a settings file it names counts", said(repo, r -> write(r, "ci/settings.xml", "x\n")).contains("ci/settings.xml (a file that .mvn/maven.config names)"));
        check("maven.config: and a file a property names", said(repo, r -> write(r, "ci/suite.txt", "x\n")).contains("ci/suite.txt (a file that .mvn/maven.config names)"));
        check("maven.config: -fX, read from the folder that holds .mvn", said(repo, r -> write(r, "b/app.xml", pom("x"))).contains("b/app.xml (the POM that b/.mvn/maven.config names with -f)"));
        check("maven.config: -gsX", said(repo, r -> write(r, "b/global.xml", "x\n")).contains("b/global.xml (a file that b/.mvn/maven.config names)"));
        check("maven.config: --file=X", said(repo, r -> write(r, "c/c.xml", pom("x"))).contains("c/c.xml (the POM that c/.mvn/maven.config names with --file)"));
        check("maven.config: --file X on one line", said(repo, r -> write(r, "d/d.xml", pom("x"))).contains("d/d.xml (the POM that d/.mvn/maven.config names with --file)"));
        check("maven.config: -f with a folder means its pom.xml, whose modules count",
                said(repo, r -> write(r, "e/sub/m.xml", pom("x"))).contains("e/sub/m.xml (a module POM that e/sub/pom.xml names with module)"));
        check("maven.config: an ordinary change beside them is satisfied (-fae, -T 1C, profiles and projects name no file)",
                said(repo, r -> write(r, "src/app.txt", "more\n")).startsWith("satisfied"));

        String gone = alone(repo, "u/.mvn/maven.config", "-f\ngone.xml\n", r -> write(r, "src/app.txt", "more\n"));
        check("maven.config: an -f the commit does not hold makes obligation 2 unknown for every change",
                gone.startsWith("unknown") && gone.contains("src/app.txt (u/.mvn/maven.config names gone.xml with -f, which the commit does not hold as a file: it may name this file)"));
        String quoted = alone(repo, "q/.mvn/maven.config", "-Dx=\"a b\"\n", r -> write(r, "src/app.txt", "more\n"));
        check("maven.config: a line with quotes is not read for sure", quoted.startsWith("unknown")
                && quoted.contains("src/app.txt (q/.mvn/maven.config holds a line this check cannot read for sure: it may name this file)"));
        check("maven.config: nor one with a $", alone(repo, "q/.mvn/maven.config", "-Drevision=${env.REV}\n", r -> write(r, "src/app.txt", "more\n")).startsWith("unknown"));
        String bare = alone(repo, "q/.mvn/maven.config", "-f\n", r -> write(r, "src/app.txt", "more\n"));
        check("maven.config: an -f with no file after it", bare.startsWith("unknown") && bare.contains("q/.mvn/maven.config gives -f no file"));
        write(repo, "q/repo/lib.jar", "jar\n");
        String folder = alone(repo, "q/.mvn/maven.config", "-Dmaven.repo.local=repo\n", r -> write(r, "q/repo/lib.jar", "x\n"));
        check("maven.config: a folder it names makes obligation 2 unknown", folder.startsWith("unknown") && folder.contains("q/.mvn/maven.config names the folder q/repo"));

        if (!linksMade(repo)) return;
        write(repo, "real/maven.config", "-f\nlinked.xml\n");
        link(repo, "l/.mvn", "../real");
        write(repo, "l/linked.xml", pom(""));
        commit(repo, "a linked .mvn");
        check("maven.config: one in a .mvn that is a link is read too",
                said(repo, r -> write(r, "l/linked.xml", pom("x"))).contains("l/linked.xml (the POM that l/.mvn/maven.config names with -f)"));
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

    // A Vitest configuration is the file of the list and what it reaches: its imports, what it extends, the configurations its projects name.
    private static void reach(Path repo) throws IOException {
        base(repo);
        write(repo, "package.json", "{\"type\":\"module\",\"devDependencies\":{\"vitest\":\"3.2.4\"}}\n");
        write(repo, "stray/vitest.config.js", """
                import { defineConfig } from 'vitest/config';
                const paths = { root: './dist' };
                export default defineConfig({ build: { outDir: paths.root }, test: { setupFiles: ['./src/setup.js'] } });
                """);
        write(repo, "proj/vitest.config.js", """
                import { defineConfig, defineProject } from 'vitest/config';
                export default defineConfig({
                  test: {
                    projects: ['./vitest.unit.config.js', 'pkgs/*/unit.config.{js,ts}', '<rootDir>/other', '!pkgs/skip/**',
                      { test: { name: 'inline' } }, defineProject({ test: { name: 'called' } })],
                  },
                });
                """);
        write(repo, "proj/vitest.unit.config.js", "export default { test: { name: 'unit', setupFiles: ['./setup/unit.js'] } };\n");
        write(repo, "ws/vitest.workspace.ts", "import { defineWorkspace } from 'vitest/config';\nexport default defineWorkspace(['./e2e.config.mjs', { test: { name: 'x' } }]);\n");
        write(repo, "ws/e2e.config.mjs", "export default { test: { globalSetup: './global.mjs' } };\n");
        write(repo, "ext/vitest.config.js", "export default { test: { projects: [{ extends: './shared.js', test: { name: 'u' } }, { extends: true, test: { name: 'v' } }] } };\n");
        write(repo, "ext/shared.js", "export default { test: { setupFiles: ['./s.js'] } };\n");
        write(repo, "imp/vitest.config.ts", """
                import { mergeConfig } from 'vitest/config';
                import { join } from 'node:path';
                import shared from './shared';
                import './side.js';
                import data from './data.json';
                const cjs = require('./cjs.cjs');
                const later = await import('./later.js');
                export { x } from './re.js';
                // import old from './old.js';
                export default mergeConfig(shared, { test: { name: 'imp' } });
                """);
        write(repo, "imp/shared.ts", "import { more } from './more.js';\nexport default { test: { setupFiles: ['./s.ts'] } };\n");
        write(repo, "mono/vitest.config.js", "import './mid.js';\nexport default {};\n");
        write(repo, "mono/mid.js", "import base from './vitest.shared.js';\nexport default base;\n");
        write(repo, "mono/lib/inner.js", "export const inner = { test: { globalSetup: './in-setup.js' } };\n");
        write(repo, "mono/packages/a/vitest.config.js", "import base from '../../vitest.shared.js';\nexport default base;\n");
        write(repo, "mono/vitest.shared.js", "import './lib/inner.js';\nexport default { test: { setupFiles: ['./setup.js'], projects: ['./p.config.js'] } };\n");
        write(repo, "plain/vitest.config.js", "import { defineConfig } from 'vitest/config';\nexport default defineConfig({ test: { setupFiles: ['./setup.js'] } });\n");
        write(repo, "plain/setup.js", "import './helper.js';\n");
        write(repo, "json/vitest.config.js", "import opts from './test/options.json' with { type: 'json' };\nimport top from './top.json';\nexport default { test: opts.test };\n");
        write(repo, "json/test/options.json", "{ \"test\": { \"setupFiles\": [\"./src/setup.js\"] } }\n");
        write(repo, "json/top.json", "{ \"globalSetup\": \"./g.js\" }\n");
        write(repo, "ends/vitest.config.js", "import s from './vitest.shared';\nexport default s;\n");
        write(repo, "ends/vitest.shared.js", "export default { test: {} };\n");
        write(repo, "ends/vitest.shared.ts", "export default { test: { setupFiles: ['./s.js'] } };\n");
        write(repo, "vp/vitest.projects.js", "export default [{ test: { name: 'u', setupFiles: ['./s.js'] } }];\n");
        for (String f : new String[] {"stray/src/setup.js", "stray/dist/src/setup.js", "proj/setup/unit.js", "proj/pkgs/a/unit.config.ts", "proj/pkgs/a/a-setup.ts",
                "proj/pkgs/a/src.ts", "proj/pkgs/skip/unit.config.js", "proj/other/x.js", "ws/global.mjs", "dynp/x.js", "globq/y.js", "ext/s.js", "imp/more.ts", "imp/s.ts",
                "imp/side.js", "imp/data.json", "imp/cjs.cjs", "imp/later.js", "imp/re.js", "imp/old.js", "mono/setup.js", "mono/packages/a/setup.js", "mono/in-setup.js", "mono/p.config.js",
                "plain/helper.js", "plain/src/a.js", "json/src/setup.js", "json/test/src/setup.js", "json/g.js", "ends/s.js", "vp/s.js", "mono/pimp.js"})
            write(repo, f, "export {};\n");
        write(repo, "proj/pkgs/a/unit.config.ts", "export default { test: { setupFiles: 'a-setup.ts' } };\n");
        write(repo, "mono/p.config.js", "import './pimp.js';\nexport default {};\n");
        git(repo, "init", "-q", "-b", "main");
        commit(repo, "base");
        Ctx.init(repo);

        String stray = said(repo, r -> write(r, "stray/src/setup.js", "x\n"));
        check("vitest reach: a root key that may not be Vitest's makes the setup file beside the configuration unknown, not satisfied", stray.startsWith("unknown")
                && stray.contains("stray/src/setup.js (a setup file that stray/vitest.config.js names with setupFiles if it reads it from stray, one of the folders it may read it from)"));
        check("vitest reach: and the one the root names stays certain", said(repo, r -> write(r, "stray/dist/src/setup.js", "x\n"))
                .contains("stray/dist/src/setup.js (a setup file that stray/vitest.config.js names with setupFiles)"));

        String project = said(repo, r -> write(r, "proj/setup/unit.js", "x\n"));
        check("vitest reach: a setup file that a configuration of any name names, which a configuration names with projects, violates obligation 2",
                project.startsWith("violated") && project.contains("proj/setup/unit.js (a setup file that proj/vitest.unit.config.js names with setupFiles)"));
        check("vitest reach: and a change to that configuration itself", said(repo, r -> write(r, "proj/vitest.unit.config.js", "export default {};\n"))
                .contains("proj/vitest.unit.config.js (a configuration that proj/vitest.config.js names with projects)"));
        check("vitest reach: a configuration a glob of projects names, with * and {a,b}", said(repo, r -> write(r, "proj/pkgs/a/unit.config.ts", "export default {};\n"))
                .contains("proj/pkgs/a/unit.config.ts (a configuration that proj/vitest.config.js names with projects)"));
        check("vitest reach: and its setup file, from its own folder", said(repo, r -> write(r, "proj/pkgs/a/a-setup.ts", "x\n"))
                .contains("proj/pkgs/a/a-setup.ts (a setup file that proj/pkgs/a/unit.config.ts names with setupFiles)"));
        check("vitest reach: a negated glob, a folder with no configuration and projects written in place name no file", said(repo, r -> {
            write(r, "proj/pkgs/a/src.ts", "x\n");
            write(r, "proj/other/x.js", "x\n");
        }).startsWith("satisfied"));
        check("vitest reach: a configuration that a vitest.workspace file lists, and its globalSetup", said(repo, r -> write(r, "ws/global.mjs", "x\n"))
                .contains("ws/global.mjs (a setup file that ws/e2e.config.mjs names with globalSetup)")
                && said(repo, r -> write(r, "ws/e2e.config.mjs", "x\n")).contains("ws/e2e.config.mjs (a configuration that ws/vitest.workspace.ts names as a project)"));
        String dynp = alone(repo, "dynp/vitest.config.js", "const list = ['./a.config.js'];\nexport default { test: { projects: list } };\n", r -> write(r, "plain/src/a.js", "x\n"));
        check("vitest reach: projects this check cannot read make every changed file unknown",
                dynp.startsWith("unknown") && dynp.contains("dynp/vitest.config.js (this check cannot read its projects, which may name any file of the change)"));
        check("vitest reach: and a glob with a sign this check does not read", alone(repo, "globq/vitest.config.js", "export default { test: { projects: ['pkgs/?/c.js'] } };\n",
                r -> write(r, "plain/src/a.js", "x\n")).contains("globq/vitest.config.js (this check cannot read its projects"));
        check("vitest reach: and a list of projects that an operator goes on with", alone(repo, "opp/vitest.config.js",
                "export default { test: { projects: ['./a.config.js'].concat(more) } };\n", r -> write(r, "plain/src/a.js", "x\n")).contains("opp/vitest.config.js (this check cannot read its projects"));

        check("vitest reach: a setup file that a file a project extends names", said(repo, r -> write(r, "ext/s.js", "x\n"))
                .contains("ext/s.js (a setup file that ext/shared.js names with setupFiles)"));
        check("vitest reach: and the file it extends", said(repo, r -> write(r, "ext/shared.js", "export default {};\n"))
                .contains("ext/shared.js (a configuration that ext/vitest.config.js names with extends)"));

        check("vitest reach: a setup file that a file the configuration imports names, with Vite's endings and a .ts file for a .js path",
                said(repo, r -> write(r, "imp/s.ts", "x\n")).contains("imp/s.ts (a setup file that imp/shared.ts names with setupFiles)"));
        check("vitest reach: the file it imports", said(repo, r -> write(r, "imp/shared.ts", "export default {};\n")).contains("imp/shared.ts (a file that imp/vitest.config.ts imports)"));
        check("vitest reach: and what that file imports in turn", said(repo, r -> write(r, "imp/more.ts", "x\n")).contains("imp/more.ts (a file that imp/shared.ts imports)"));
        String forms = said(repo, r -> {
            for (String f : new String[] {"imp/side.js", "imp/data.json", "imp/cjs.cjs", "imp/later.js", "imp/re.js"}) write(r, f, "x\n");
        });
        check("vitest reach: an import with no name, a JSON file, require( ), import( ) and export from", forms.contains("imp/side.js (a file that imp/vitest.config.ts imports)")
                && forms.contains("imp/data.json (a file") && forms.contains("imp/cjs.cjs (a file") && forms.contains("imp/later.js (a file") && forms.contains("imp/re.js (a file"));
        check("vitest reach: an import in a comment is not read", said(repo, r -> write(r, "imp/old.js", "x\n")).startsWith("satisfied"));
        String dyn = alone(repo, "imp2/vitest.config.js", "const m = await import(name);\nexport default {};\n", r -> write(r, "plain/src/a.js", "x\n"));
        check("vitest reach: an import( ) of a name makes every changed file unknown",
                dyn.startsWith("unknown") && dyn.contains("imp2/vitest.config.js (this check cannot read its import, which may name any file of the change)"));

        String mono = said(repo, r -> write(r, "mono/setup.js", "x\n"));
        check("vitest reach: a setup path in a file two configurations of different folders import may be read from either: unknown, not violated", mono.startsWith("unknown")
                && mono.contains("mono/setup.js (a setup file that mono/vitest.shared.js names with setupFiles if it reads it from mono, one of the folders it may read it from)"));
        check("vitest reach: and so for the other folder", said(repo, r -> write(r, "mono/packages/a/setup.js", "x\n"))
                .contains("mono/packages/a/setup.js (a setup file that mono/vitest.shared.js names with setupFiles if it reads it from mono/packages/a"));
        check("vitest reach: the file they import is certain", said(repo, r -> write(r, "mono/vitest.shared.js", "export default {};\n")).startsWith("violated"));
        String inner = said(repo, r -> write(r, "mono/in-setup.js", "x\n"));
        check("vitest reach: a file it imports in turn may read its paths from the folders of every configuration that reaches it, also one read after it",
                inner.startsWith("unknown") && inner.contains("mono/in-setup.js (a setup file that mono/lib/inner.js names with globalSetup if it reads it from mono, one of"));
        String may = said(repo, r -> write(r, "mono/p.config.js", "x\n"));
        check("vitest reach: a configuration that such a file names with projects from one of its folders is unknown, not violated", may.startsWith("unknown")
                && may.contains("mono/p.config.js (a configuration that mono/vitest.shared.js names with projects if it reads it from mono, one of the folders it may read it from)"));

        String pimp = said(repo, r -> write(r, "mono/pimp.js", "x\n"));
        check("vitest reach: a file that a file this check is not certain Vitest reads imports is not certain either",
                pimp.startsWith("unknown") && pimp.contains("mono/pimp.js (a file that mono/p.config.js imports, and this check is not certain that Vitest reads mono/p.config.js)"));

        String json = said(repo, r -> write(r, "json/src/setup.js", "x\n"));
        check("vitest reach: a JSON file the configuration imports is read for its keys, its paths from the configuration's folder, as JSON names no folder of its own",
                json.startsWith("violated") && json.contains("json/src/setup.js (a setup file that json/test/options.json names with setupFiles)"));
        check("vitest reach: and not from the folder of the JSON file", said(repo, r -> write(r, "json/test/src/setup.js", "x\n")).startsWith("satisfied"));
        check("vitest reach: a key at the top of a JSON file", said(repo, r -> write(r, "json/g.js", "x\n")).contains("json/g.js (a setup file that json/top.json names with globalSetup)"));
        check("vitest reach: an import with no ending names every file Vite may take for it, the .ts beside the .js",
                said(repo, r -> write(r, "ends/s.js", "x\n")).contains("ends/s.js (a setup file that ends/vitest.shared.ts names with setupFiles)"));
        check("vitest reach: a vitest.projects file is a configuration of the list, and its projects are read",
                said(repo, r -> write(r, "vp/s.js", "x\n")).contains("vp/s.js (a setup file that vp/vitest.projects.js names with setupFiles)"));
        check("vitest reach: a vitest.projects file the change adds is a build file by its name", said(repo, r -> write(r, "vp2/vitest.projects.ts", "export default [];\n"))
                .startsWith("violated"));

        check("vitest reach: what a setup file imports is not followed, nor a package a configuration imports", said(repo, r -> {
            write(r, "plain/helper.js", "x\n");
            write(r, "plain/src/a.js", "x\n");
        }).startsWith("satisfied"));

        write(repo, "chain/vitest.config.js", "import './m1.js';\nexport default {};\n");
        for (int i = 1; i <= REACH_DEEP; i++) write(repo, "chain/m" + i + ".js", "import './m" + (i + 1) + ".js';\n");
        write(repo, "chain/m" + (REACH_DEEP + 1) + ".js", "export {};\n");
        commit(repo, "a chain of imports");
        check("vitest reach: the 16th file of a chain of imports is read", said(repo, r -> write(r, "chain/m16.js", "x\n")).contains("chain/m16.js (a file that chain/m15.js imports)"));
        String past = said(repo, r -> write(r, "chain/m17.js", "x\n"));
        check("vitest reach: one past it makes obligation 2 unknown", past.startsWith("unknown") && past.contains("chain/m17.js (chain/vitest.config.js reaches files by imports, "
                + "extends and projects more than 16 deep: this check does not read past that, and one it does not read may name this file)"));
    }

    private static final int REACH_DEEP = 16;

    // The line of obligation 2 for a change over the base with one more file of the list, which then goes again.
    // Where the only doubt of obligation 2 is a value of a Vitest configuration that this check cannot read, the tests still run and each of their
    // lines says what it rests on; any other doubt, and a changed build file, stop them.
    private static void gate(Path repo) throws IOException {
        write(repo, "docs/mandates/g.json", "{\"mandate\":\"v0\",\"id\":\"g\",\"intent\":\"Change one thing\",\"scope\":{\"paths\":[\"**\"]},"
                + "\"oracle\":{\"scenarios\":[\"tests/g.t\"]}}\n");
        write(repo, "vitest.config.js", "const setups = ['./a.js'];\nexport default { test: { setupFiles: setups } };\n");
        write(repo, "r/vitest.config.js", "export default { root: './x', test: { setupFiles: ['./s.js'] } };\n");
        write(repo, "r/s.js", "export {};\n");
        write(repo, "prod.txt", "old\n");
        git(repo, "init", "-q", "-b", "main");
        commit(repo, "base");
        Ctx.init(repo);
        Map<String, String> run = Map.of("mandate", "g", "selftest-runner", "true", "runs", "1");
        String rests = "              this result rests on a Vitest configuration that this check cannot read (see the line of build files and test configuration)\n";

        write(repo, "tests/g.t", "g: needs fixed\n");
        write(repo, "prod.txt", "fixed\n");
        String ran = verdict(run);
        check("vitest gate: where obligation 2 is unknown only for a value this check cannot read, the tests run and each line of the run says what it rests on",
                ran.contains("unknown   build files and test configuration are unchanged") && ran.contains("vitest.config.js (this check cannot read its setupFiles")
                && ran.contains("satisfied scenarios found, ran and passed: 1 of 1   [from the change's own test run]\n" + rests)
                && ran.contains("satisfied the change's own tests: 1 fails before it and passes after it") && ran.split(java.util.regex.Pattern.quote(rests), -1).length == 3
                && !ran.contains("no test result of this run") && code == 0);
        reset(repo);

        write(repo, "tests/g.t", "g: needs fixed\n");
        String broken = verdict(run);
        check("vitest gate: a scenario that fails there is violated, and the command fails",
                broken.contains("violated  scenarios found, ran and passed: 0 of 1") && broken.contains(rests) && code == 1);
        String quiet = verdict(Map.of("mandate", "g", "no-run", "true"));
        check("vitest gate: asked to run no test, the lines of the run are not run, with no note",
                quiet.contains("not run   scenarios found, ran and passed") && !quiet.contains("this result rests on") && code == 0);
        reset(repo);

        Map<String, Step> stops = new java.util.LinkedHashMap<>();
        stops.put("a setup file whose folder is not certain", r -> write(r, "r/s.js", "{}\n"));
        stops.put("a changed build file", r -> write(r, "package.json", "{}\n"));
        boolean links = linksMade(repo);
        if (links) stops.put("a link the change adds", r -> link(r, "docs/prod.txt", "../prod.txt"));
        for (Map.Entry<String, Step> stop : stops.entrySet()) gateStops(repo, run, stop.getKey(), stop.getValue());
        if (!links) return;
        link(repo, "abs", "/tmp/sdlc-gate-elsewhere");
        commit(repo, "a link whose target the commit does not hold");
        gateStops(repo, run, "a link of the tree whose target the commit does not hold for sure", r -> {});
    }

    private static void gateStops(Path repo, Map<String, String> run, String what, Step step) throws IOException {
        step.on(repo);
        write(repo, "tests/g.t", "g: needs fixed\n");
        write(repo, "prod.txt", "fixed\n");
        String stopped = verdict(run);
        check("vitest gate: " + what + " beside the value this check cannot read stops the tests",
                stopped.contains("unknown   scenarios found, ran and passed   [") && stopped.contains("no test result of this run can be relied on")
                && !stopped.contains("this result rests on"));
        reset(repo);
    }

    private static String alone(Path repo, String config, String text, Step step) throws IOException {
        write(repo, config, text);
        commit(repo, "one more configuration");
        String out = said(repo, step);
        Files.delete(repo.resolve(config));
        commit(repo, "without it");
        return out;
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
        said = said.startsWith("violated") == (code == 1) ? said : "(exit " + code + ") " + said;
        heard(out.length() == 0 ? said + "\n" + verdict : said);
        return said;
    }

    // What obligation 2 said since the checks before (its line, or all the check printed where a check reads all of it), printed under a check
    // that fails, so that a run on another system shows it.
    private static final List<String> HEARD = new ArrayList<>();
    private static boolean checked;

    private static void heard(String said) {
        if (checked) HEARD.clear();
        checked = false;
        HEARD.add(said);
    }

    private static void check(String name, boolean ok) {
        int failed = Asserts.failed;
        Asserts.check(name, ok);
        if (Asserts.failed > failed) for (String s : HEARD) System.out.println("     said: " + s.strip().replace("\n", "\n           "));
        checked = true;
    }

    private static String verdict() {
        return printed(Map.of("mandate", "m", "no-run", "true"));
    }

    private static String verdict(Map<String, String> opt) {
        String all = printed(opt);
        heard(all);
        return all;
    }

    private static String printed(Map<String, String> opt) {
        PrintStream out = System.out;
        ByteArrayOutputStream sink = new ByteArrayOutputStream();
        System.setOut(new PrintStream(sink, true, StandardCharsets.UTF_8));
        try {
            code = Check.run(opt);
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
