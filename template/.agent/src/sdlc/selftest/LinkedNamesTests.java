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

// Obligation 2 reads a changed file under every name a link gives it, and a changed link for the files it puts at a name of the list; and it counts
// the mocks a runner takes from a __mocks__ folder by their place.
final class LinkedNamesTests {
    private LinkedNamesTests() {}

    private static final String MANDATE = "{\"mandate\":\"v0\",\"id\":\"m\",\"intent\":\"Change one thing\",\"scope\":{\"paths\":[\"**\"]},"
            + "\"oracle\":{\"scenarios\":[\"test/KeepTest.java\"]}}\n";

    private static final String EXTENSION = "org.junit.jupiter.api.extension.Extension";

    // Windows: its temporary folder is a path such as C:\Users\...\Temp, which is no Unix path, and git writes a link with \ for / and reads its
    // target back with / for \.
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
        Path repo = Files.createTempDirectory("sdlc-linkednames").toRealPath();
        Path mocks = Files.createTempDirectory("sdlc-mocks").toRealPath(), folders = Files.createTempDirectory("sdlc-asfolders").toRealPath();
        List<Path> more = List.of(Files.createTempDirectory("sdlc-targets").toRealPath(), Files.createTempDirectory("sdlc-rootlink").toRealPath(),
                Files.createTempDirectory("sdlc-rounds").toRealPath(), Files.createTempDirectory("sdlc-fan").toRealPath(), Files.createTempDirectory("sdlc-entries").toRealPath(),
                Files.createTempDirectory("sdlc-unheld").toRealPath(), Files.createTempDirectory("sdlc-moved").toRealPath(),
                Files.createTempDirectory("sdlc-notutf8").toRealPath(), Files.createTempDirectory("sdlc-turns").toRealPath());
        try {
            Trusted.env = name -> null;
            links(repo);
            mocks(mocks);
            asFolders(folders);
            if (linksMade(more.get(0))) {
                targets(more.get(0));
                rootLink(more.get(1));
                rounds(more.get(2));
                fan(more.get(3));
                entries(more.get(4));
                unheld(more.get(5));
                moved(more.get(6));
                notUtf8(more.get(7));
                turns(more.get(8));
            }
        } finally {
            Trusted.env = System::getenv;
            Ctx.root = savedRoot;
            Ctx.cfg = savedCfg;
            delete(repo);
            delete(mocks);
            delete(folders);
            for (Path p : more) delete(p);
        }
    }

    private static boolean linksMade(Path repo) {
        try {
            link(repo, "probe", "x");
            Files.delete(repo.resolve("probe"));
            return true;
        } catch (UnsupportedOperationException | IOException e) {
            System.out.println("(the self tests of link targets were not run: this file system makes no link: " + e.getMessage() + ")");
            return false;
        }
    }

    // Where a link leads, read as the system reads it: .. after a part that is a link (A), a changed link whose target the commit does not hold for
    // sure or this check cannot read (B), and any other changed link (C); each beside a relative link and no link.
    private static void targets(Path repo) throws IOException {
        String outside = String.valueOf(repo.getParent()), service = "services/" + EXTENSION;
        write(repo, "test/KeepTest.java", "class KeepTest {}\n");
        write(repo, "docs/mandates/m.json", MANDATE);
        write(repo, "src/app.txt", "app\n");
        for (String f : List.of("fixtures/deep/README.txt", "fixtures/fx/README.txt", "fixtures/fx2/README.txt", "fx/README.txt", "kit/README.txt", "plain/README.txt"))
            write(repo, f, "fixtures\n");
        write(repo, "shared/junit-platform.properties", "junit.jupiter.extensions.autodetection.enabled=true\n");
        link(repo, "hop", "fixtures/deep");
        link(repo, "res/META-INF", "../hop/../fx");
        link(repo, "res2/META-INF", "../fixtures/fx2");
        link(repo, "docs/latest", "../plain");
        git(repo, "init", "-q", "-b", "main");
        commit(repo, "base");
        Ctx.init(repo);

        check("link targets: A. .. after a part that is a link goes up from where that link leads: the file there is read under the link's name",
                said(repo, r -> write(r, "fixtures/fx/" + service, "demo.Quiet\n")).contains("fixtures/fx/" + service + " (read as res/META-INF/" + service
                        + " through the link res/META-INF)"));
        check("link targets: A, beside a relative link without .., which is read as before",
                said(repo, r -> write(r, "fixtures/fx2/" + service, "demo.Quiet\n")).contains("(read as res2/META-INF/" + service + " through the link res2/META-INF)"));
        check("link targets: A, and the folder the .. would name if it were read as text is no place of the link",
                said(repo, r -> write(r, "fx/" + service, "demo.Quiet\n")).startsWith("satisfied"));
        String into = said(repo, r -> link(r, "it/resources", repo + "/shared"));
        check("link targets: B. a link the change adds to an absolute path into the checkout makes obligation 2 unknown, with the link, and fails nothing",
                WINDOWS ? unheld(into, "it/resources (a link to ") : into.startsWith("unknown") && into.contains("it/resources (a link to " + repo + "/shared: an absolute "
                        + "target, which the test runs read on their machine, not in the commit)") && code == 0);
        check("link targets: B, beside the same link written relative, which counts for the file it puts at a name of the list",
                said(repo, r -> link(r, "it/resources", "../shared")).contains("it/resources (a link: it puts shared/junit-platform.properties at "
                        + "it/resources/junit-platform.properties)"));
        check("link targets: B, and with no link the same file is no name of the list",
                said(repo, r -> write(r, "plain/" + service, "demo.Quiet\n")).startsWith("satisfied"));
        String elsewhere = said(repo, r -> link(r, "c1/res", outside + "/elsewhere"));
        check("link targets: B, also an absolute path outside the checkout", WINDOWS ? unheld(elsewhere, "c1/res (a link to ")
                : elsewhere.contains("c1/res (a link to " + outside + "/elsewhere: an absolute target"));
        check("link targets: B, and one to /proc/self/cwd", said(repo, r -> link(r, "c2/res", "/proc/self/cwd/kit")).contains("c2/res (a link to /proc/self/cwd/kit: an absolute"));
        check("link targets: B, and one that climbs above the root of the repository",
                said(repo, r -> link(r, "c3/res", "../../..")).contains("c3/res (a link to ../../..: it climbs above the root of the repository"));
        check("link targets: B, and one with a .. after a part the commit does not hold",
                said(repo, r -> link(r, "c4/res", "../node_modules/../kit")).contains("c4/res (a link to ../node_modules/../kit: it has a .. after node_modules, which the "
                        + "commit does not hold: a test run may put a folder or a link there (node_modules))"));
        String unc = said(repo, r -> link(r, "c7/res", String.join("\\", "", "", "server", "kit")));
        check("link targets: B, and a target that starts with \\, a path of Windows", WINDOWS ? unheld(unc, "c7/res (a link to ")
                : unc.contains("c7/res (a link to \\\\server\\kit: a target written as a path of Windows, with a drive letter or a \\, which the test runs"));
        check("link targets: B, and one that starts with a drive", said(repo, r -> link(r, "c8/res", String.join("/", "C:", "kit"))).contains("c8/res (a link to C:/kit: a target written as a path of Windows"));
        String plain = said(repo, r -> link(r, "c5/res", "../kit"));
        check("link targets: C. a link the change adds to a folder of the repository that holds no name of the list makes obligation 2 unknown, with why, "
                + "and fails nothing", plain.startsWith("unknown") && plain.contains("links the change adds, edits, deletes or moves: c5/res (" + WHY) && code == 0);
        check("link targets: C, and one the change deletes", said(repo, r -> Files.delete(r.resolve("docs/latest"))).contains("links the change adds, edits, deletes or moves: docs/latest ("));
        String many = said(repo, r -> {
            for (int i = 1; i <= 7; i++) link(r, "many/l" + i, "../kit");
        });
        check("link targets: C, and the line names five links and how many more", many.contains("links the change adds, edits, deletes or moves: many/l1, many/l2, "
                + "many/l3, many/l4, many/l5 and 2 more ("));
    }

    private static final String WHY = "a test run follows a link to its real path and through folders that the run itself puts in place (node_modules), "
            + "which this check does not read";

    // A link of the tree whose target the commit does not hold for sure leaves every change unknown, in whatever way it is written: an absolute
    // target (into the checkout or elsewhere, also behind /proc), one that climbs above the root, one with a .. after a part the commit does not
    // hold; a relative link inside the repository, a link that only names nothing, and one with a .. after a file, which names nothing, are read.
    private static void unheld(Path repo) throws IOException {
        write(repo, "test/KeepTest.java", "class KeepTest {}\n");
        write(repo, "docs/mandates/m.json", MANDATE);
        write(repo, "src/app.txt", "app\n");
        write(repo, "fixtures/README.txt", "fixtures\n");
        link(repo, "abs/META-INF", "../fixtures");
        git(repo, "init", "-q", "-b", "main");
        commit(repo, "base");
        Ctx.init(repo);
        check("unheld targets: an unchanged relative link leaves a change elsewhere satisfied", said(repo, r -> write(r, "src/app.txt", "app 2\n")).startsWith("satisfied"));
        for (String target : List.of(repo + "/fixtures", "/" + repo + "/fixtures", "/." + repo + "/fixtures", "/tmp/.." + repo + "/fixtures",
                "/proc/self/root/proc/self/root" + repo + "/fixtures", "/proc//self/cwd/fixtures", "//proc/self/cwd/fixtures", String.valueOf(repo.getParent()))) {
            if (!relink(repo, target)) continue;
            String any = said(repo, r -> write(r, "src/app.txt", "app 2\n"));
            check("unheld targets: an unchanged link to " + target + " leaves any change unknown, with the link, and fails nothing",
                    WINDOWS ? unheld(any, "abs/META-INF (a link to " + target + ": ") : any.startsWith("unknown") && any.contains("abs/META-INF (a link to " + target
                            + ": an absolute target, which the test runs read on their machine, not in the commit)") && code == 0);
        }
        // A target with a drive letter or a \ is a path of Windows, which reads it in another way than this check does: before the fix an unchanged
        // link of that kind left a change satisfied, as it named nothing here.
        for (String target : List.of("C:/work/repo/fixtures", "C:\\work\\repo\\fixtures", "\\\\server\\share\\fixtures", "C:fixtures", "..\\fixtures")) {
            if (!relink(repo, target)) continue;
            String any = said(repo, r -> write(r, "src/app.txt", "app 2\n"));
            check("unheld targets: an unchanged link to " + target + ", a path of Windows, leaves any change unknown, with the link, and fails nothing",
                    any.startsWith("unknown") && any.contains("abs/META-INF (a link to " + target + ": a target written as a path of Windows, with a drive letter "
                            + "or a \\, which the test runs read on their machine, not in the commit)") && code == 0);
        }
        String up = "../../../../../../../../../../../../../../../../../../../../../../../../../../../../../.." + repo + "/fixtures";
        if (relink(repo, up)) {
            // On Windows the checkout's path holds a drive letter and \, which give the reason before any climb does.
            String climbs = said(repo, r -> write(r, "src/app.txt", "app 2\n"));
            check("unheld targets: and one that climbs above the root and back into the checkout", WINDOWS ? climbs.startsWith("unknown")
                    && climbs.contains("abs/META-INF (a link to " + up + ": ") && code == 0 : climbs.contains("abs/META-INF (a link to " + up + ": it climbs above the root of the repository"));
        }
        if (relink(repo, "../node_modules/../fixtures")) check("unheld targets: and one with a .. after a part the commit does not hold", said(repo, r -> write(r,
                "src/app.txt", "app 2\n")).contains("abs/META-INF (a link to ../node_modules/../fixtures: it has a .. after node_modules, which the commit does not hold"));
        if (relink(repo, "../fixtures/README.txt/../../fixtures")) check("unheld targets: but one with a .. after a file names nothing and leaves a change elsewhere "
                + "satisfied", said(repo, r -> write(r, "src/app.txt", "app 2\n")).startsWith("satisfied"));
        if (relink(repo, "../node_modules/fixtures")) check("unheld targets: and so does one that names nothing, with no .. after the part the commit does not hold",
                said(repo, r -> write(r, "src/app.txt", "app 2\n")).startsWith("satisfied"));
        if (relink(repo, "../fixtures/./../fixtures")) check("unheld targets: and one that stays inside through parts the commit holds",
                said(repo, r -> write(r, "src/app.txt", "app 2\n")).startsWith("satisfied"));
        for (int i = 1; i <= 7; i++) link(repo, "more/l" + i, "/elsewhere/" + i);
        commit(repo, "seven absolute links");
        String six = said(repo, r -> write(r, "src/app.txt", "app 2\n"));
        check("unheld targets: the line names five such links and how many more", six.contains("more/l5 (a link to /elsewhere/5") && !six.contains("more/l6 (")
                && six.contains("and 2 more links whose targets the commit does not hold for sure"));
    }

    // abs/META-INF, committed as a link to target written as it is (a path of Java would take // for /). On Windows git writes the link with \ for
    // /, and where it reads it back as another target the change would edit it: there the check of an unchanged link is not made, and the line says
    // what git read.
    private static boolean relink(Path repo, String target) {
        git(repo, "update-index", "--add", "--cacheinfo", "120000," + blob(repo, target) + ",abs/META-INF");
        git(repo, "-c", "user.name=selftest", "-c", "user.email=selftest@example.com", "-c", "commit.gpgsign=false", "-c", "core.hooksPath=/dev/null", "commit", "-q", "-m",
                "abs/META-INF");
        if (!WINDOWS) {
            reset(repo);
            return true;
        }
        Proc back = Proc.run(repo, "git", "reset", "-q", "--hard");
        String why = back.ok() ? null : "git reset: " + (back.out() + back.err()).strip();
        if (why == null) {
            git(repo, "clean", "-fdq");
            back = Proc.run(repo, "git", "--no-optional-locks", "status", "--porcelain", "--", "abs/META-INF");
            if (back.ok() && back.out().isBlank()) return true;
            why = "git status: " + (back.out() + back.err()).strip();
        }
        String now;
        try {
            now = String.valueOf(Files.readSymbolicLink(repo.resolve("abs/META-INF")));
        } catch (IOException | UnsupportedOperationException e) {
            now = "no link: " + e;
        }
        System.out.println("(the self test of an unchanged link to " + target + " was not run on this file system: git does not read the link back as committed, "
                + why + "; the link now reads " + now + ")");
        return false;
    }

    // On Windows: the line names the link and says that the commit does not hold its target, as an absolute target or as a path of Windows, as
    // git reads it there; unknown, and failing nothing.
    private static boolean unheld(String said, String named) {
        return said.startsWith("unknown") && said.contains(named) && (said.contains(ABSOLUTE) || said.contains(OF_WINDOWS)) && code == 0;
    }

    // A link whose own entry the change leaves as it is, but which leads elsewhere because a link or folder on its way changed, is a changed link.
    private static void moved(Path repo) throws IOException {
        String service = "services/" + EXTENSION;
        write(repo, "test/KeepTest.java", "class KeepTest {}\n");
        write(repo, "docs/mandates/m.json", MANDATE);
        write(repo, "src/app.txt", "app\n");
        write(repo, "src/test/fixtures/fx/README.txt", "fixtures\n");
        write(repo, "src/test/alt/fx/" + service, "demo.Quiet\n");
        write(repo, "cfg-a/README.txt", "a\n");
        write(repo, "cfg-b/junit-platform.properties", "junit.jupiter.extensions.autodetection.enabled=true\n");
        link(repo, "src/test/hop", "fixtures");
        link(repo, "src/test/resources/META-INF", "../hop/fx");
        link(repo, "conf", "cfg-a");
        link(repo, "it/resources", "../conf");
        link(repo, "spare", "cfg-a");
        write(repo, "pa/sub/README.txt", "a\n");
        write(repo, "pb/sub/README.txt", "b\n");
        link(repo, "plainhop", "pa");
        link(repo, "docs/view", "../plainhop/sub");
        git(repo, "init", "-q", "-b", "main");
        commit(repo, "base");
        Ctx.init(repo);
        String retarget = said(repo, r -> {
            Files.delete(r.resolve("src/test/hop"));
            link(r, "src/test/hop", "alt");
        });
        check("moved links: a link the change points elsewhere moves the link whose way it is on, here in the place of META-INF: violated",
                retarget.startsWith("violated") && retarget.contains("src/test/resources/META-INF (a link in the place of the folder META-INF; the change moves where "
                        + "it leads through src/test/hop)"));
        check("moved links: with the links kept, a change elsewhere leaves it satisfied", said(repo, r -> write(r, "src/app.txt", "app 2\n")).startsWith("satisfied"));
        String spare = said(repo, r -> {
            Files.delete(r.resolve("spare"));
            link(r, "spare", "src/test/fixtures");
        });
        check("moved links: a link the change points elsewhere that is on the way of no other link is unknown, not violated",
                spare.startsWith("unknown") && spare.contains("links the change adds, edits, deletes or moves: spare (") && code == 0);
        String view = said(repo, r -> {
            Files.delete(r.resolve("plainhop"));
            link(r, "plainhop", "pb");
        });
        check("moved links: and a link the change moves that puts no file at a name of the list is unknown, with the link it moves",
                view.startsWith("unknown") && view.contains("links the change adds, edits, deletes or moves: plainhop, docs/view (moved through plainhop) ("));
        String puts = said(repo, r -> {
            Files.delete(r.resolve("conf"));
            link(r, "conf", "cfg-b");
        });
        check("moved links: a moved link counts for the files it puts at names of the list",
                puts.startsWith("violated") && puts.contains("it/resources (a link: it puts cfg-b/junit-platform.properties at it/resources/junit-platform.properties; "
                        + "the change moves where it leads through conf)"));
        String unreadable = said(repo, r -> {
            Files.delete(r.resolve("conf"));
            link(r, "conf", String.valueOf(repo.getParent()));
        });
        check("moved links: and one whose new place this check cannot read is unknown, with the link",
                unreadable.startsWith("unknown") && unreadable.contains("it/resources (") && unreadable.contains("the change moves where it leads through conf)"));
        Files.delete(repo.resolve("src/test/hop"));
        write(repo, "src/test/hop/fx/README.txt", "a folder\n");
        commit(repo, "hop is a folder");
        String folder = said(repo, r -> {
            delete(r.resolve("src/test/hop"));
            link(r, "src/test/hop", "alt");
        });
        check("moved links: and so does a folder on the way that the change turns into a link",
                folder.startsWith("violated") && folder.contains("src/test/resources/META-INF (a link in the place of the folder META-INF; the change moves where it leads "
                        + "through src/test/hop)"));
    }

    // Names that are not UTF-8: git's bytes, decoded, can read the same for two links, so this check reads no such link and says so.
    private static void notUtf8(Path repo) throws IOException {
        String service = "services/" + EXTENSION;
        write(repo, "test/KeepTest.java", "class KeepTest {}\n");
        write(repo, "docs/mandates/m.json", MANDATE);
        write(repo, "src/app.txt", "app\n");
        write(repo, "real/fx/README.txt", "real\n");
        write(repo, "decoy/README.txt", "decoy\n");
        write(repo, "other/README.txt", "other\n");
        git(repo, "init", "-q", "-b", "main");
        commit(repo, "base");
        Path bytes = repo.resolveSibling(repo.getFileName() + "-target");
        Files.write(bytes, new byte[] {'h', (byte) 0xfe});
        String odd = Proc.run(repo, "git", "hash-object", "-w", bytes.toString()).out().strip();
        Files.delete(bytes);
        Proc alone = Proc.runWithInput(repo, "120000 " + odd + "\tlonely\n", 60, "git", "update-index", "--add", "--index-info");
        if (!alone.ok()) {
            System.out.println("(the self tests of names that are not UTF-8 were not run on this file system: git update-index: " + alone.err().strip() + ")");
            return;
        }
        git(repo, "-c", "user.name=selftest", "-c", "user.email=selftest@example.com", "-c", "commit.gpgsign=false", "-c", "core.hooksPath=/dev/null", "commit", "-q", "-m", "lonely");
        if (!Proc.run(repo, "git", "reset", "-q", "--hard").ok()) {
            System.out.println("(the self tests of names that are not UTF-8 were not run: this file system takes no such name)");
            return;
        }
        Ctx.init(repo);
        String lonely = said(repo, r -> write(r, "src/app.txt", "app 2\n"));
        check("names not UTF-8: a link of a UTF-8 name whose target is not UTF-8, alone in its tree, leaves any change unknown, with the link",
                lonely.startsWith("unknown") && lonely.contains("lonely (a link whose name or target is not UTF-8: this check cannot tell it from other names") && code == 0);
        // Windows writes such a target as another and git reads the link back as changed: -f removes it all the same.
        Proc rm = Proc.run(repo, "git", "rm", "-q", "-f", "lonely");
        if (!rm.ok()) {
            System.out.println("(the self tests of names that are not UTF-8 beside other links were not run on this file system: git rm: " + rm.err().strip() + ")");
            return;
        }
        commit(repo, "not lonely");
        Proc in = Proc.runWithInput(repo, "120000 " + blob(repo, "real/fx") + "\t\"h\\376\"\n120000 " + blob(repo, "decoy") + "\t\"h\\377\"\n120000 " + odd
                + "\tMETA-INF\n120000 " + blob(repo, "../other") + "\tz/META-INF\n", 60, "git", "update-index", "--add", "--index-info");
        if (!in.ok()) {
            System.out.println("(the self tests of names that are not UTF-8 beside other links were not run on this file system: git update-index: " + in.err().strip() + ")");
            return;
        }
        git(repo, "-c", "user.name=selftest", "-c", "user.email=selftest@example.com", "-c", "commit.gpgsign=false", "-c", "core.hooksPath=/dev/null", "commit", "-q", "-m", "odd");
        if (!Proc.run(repo, "git", "reset", "-q", "--hard").ok()) {
            System.out.println("(the self tests of names that are not UTF-8 were not run: this file system takes no such name)");
            return;
        }
        Ctx.init(repo);
        // Windows writes these names and the target of META-INF as others, and git reads them back as changed: the change, as git reads it, then
        // edits the link META-INF, in the place of the folder META-INF, which is violated. There the checks claim only that obligation 2 is not
        // satisfied, with META-INF named.
        String back = "";
        if (WINDOWS) {
            Proc st = Proc.run(repo, "git", "--no-optional-locks", "status", "--porcelain");
            back = st.ok() ? st.out().strip().replace("\n", "; ") : "git status: " + st.err().strip();
            if (!back.isEmpty()) System.out.println("(the self tests of names that are not UTF-8 beside other links did not check that obligation 2 is unknown, only "
                    + "that it is not satisfied: git on this file system reads these links back as changed: " + back + ")");
        }
        boolean moved = !back.isEmpty();
        String through = said(repo, r -> write(r, "real/fx/" + service, "demo.Quiet\n"));
        check("names not UTF-8: a file a link of such a name may lead to is never satisfied: unknown, with the link, and fails nothing", moved ? unsatisfied(through)
                && through.contains("\nMETA-INF (") : through.startsWith("unknown") && through.contains("(a link whose name or target is not UTF-8: this check cannot tell it "
                        + "from other names, so it cannot read where it leads)") && code == 0);
        String decoy = said(repo, r -> write(r, "decoy/" + service, "demo.Quiet\n"));
        check("names not UTF-8: and the other of two such names is not taken for it", moved ? unsatisfied(decoy) : decoy.startsWith("unknown"));
        String any = said(repo, r -> write(r, "src/app.txt", "app 2\n"));
        check("names not UTF-8: any change in such a tree is unknown", moved ? unsatisfied(any) : any.startsWith("unknown"));
        check("names not UTF-8: a link with a target that is UTF-8 beside them is read as written, one link at a time",
                said(repo, r -> write(r, "other/" + service, "demo.Quiet\n")).contains("other/" + service + " (read as z/META-INF/" + service + " through the link z/META-INF)"));
    }

    // Violated, failing the command, or unknown, failing nothing (said marks an exit code that does not go with its word).
    private static boolean unsatisfied(String said) {
        return said.startsWith("violated") || said.startsWith("unknown");
    }

    private static String blob(Path repo, String text) {
        Proc p = Proc.runWithInput(repo, text, 60, "git", "hash-object", "-w", "--stdin");
        if (!p.ok()) throw new IllegalStateException("git hash-object: " + p.err());
        return p.out().strip();
    }

    // Links are followed 40 deep, as the system follows them: in the middle of a link's path and at its end, 40 links are read and 41 are not.
    private static void turns(Path repo) throws IOException {
        String service = "services/" + EXTENSION;
        write(repo, "test/KeepTest.java", "class KeepTest {}\n");
        write(repo, "docs/mandates/m.json", MANDATE);
        write(repo, "j0/fx/README.txt", "fx\n");
        write(repo, "j0/junit-platform.properties", "junit.jupiter.extensions.autodetection.enabled=true\n");
        for (int i = 1; i <= 39; i++) link(repo, "j" + i, "j" + (i - 1));
        link(repo, "m/META-INF", "../j39/fx");
        git(repo, "init", "-q", "-b", "main");
        commit(repo, "base");
        Ctx.init(repo);
        for (int n = 39; n <= 41; n++) {
            if (n > 39) {
                link(repo, "j" + n, "j" + (n - 1));
                Files.delete(repo.resolve("m/META-INF"));
                link(repo, "m/META-INF", "../j" + n + "/fx");
                commit(repo, n + " deep");
            }
            String mid = said(repo, r -> write(r, "j0/fx/" + service, "demo.Quiet\n"));
            int deep = n;
            String end = said(repo, r -> link(r, "it/resources", "../j" + deep));
            if (n <= 40) {
                check("link turns: " + n + " links in the middle of a link's path are followed", mid.contains("(read as m/META-INF/" + service));
                check("link turns: and " + n + " at its end", end.contains("it/resources (a link: it puts j0/junit-platform.properties at it/resources/junit-platform.properties"));
            } else {
                check("link turns: 41 in the middle are not, as the system reads none", !mid.contains("(read as m/META-INF/") && !mid.startsWith("violated"));
                check("link turns: and 41 at its end leave it unknown", end.startsWith("unknown") && end.contains("it/resources (a link that leads to j41"));
            }
        }
    }

    // A link to the repository's root gives every file a name below the link.
    private static void rootLink(Path repo) throws IOException {
        write(repo, "test/KeepTest.java", "class KeepTest {}\n");
        write(repo, "docs/mandates/m.json", MANDATE);
        write(repo, "src/app.txt", "app\n");
        git(repo, "init", "-q", "-b", "main");
        commit(repo, "base");
        Ctx.init(repo);
        String service = "services/org.junit.platform.engine.TestEngine";
        check("linked names: with no link, a service file outside META-INF is no name of the list", said(repo, r -> write(r, service, "x\n")).startsWith("satisfied"));
        link(repo, "x/META-INF", "..");
        commit(repo, "a link to the root");
        check("linked names: a link to the root of the repository gives a file a name below the link",
                said(repo, r -> write(r, service, "x\n")).contains(service + " (read as x/META-INF/" + service + " through the link x/META-INF)"));
    }

    // Names are followed 8 links deep: a name 8 links deep is read, and one 9 deep makes the answer unknown.
    private static void rounds(Path repo) throws IOException {
        write(repo, "test/KeepTest.java", "class KeepTest {}\n");
        write(repo, "docs/mandates/m.json", MANDATE);
        write(repo, "d/README.txt", "d\n");
        link(repo, "l1", "d");
        for (int i = 2; i <= 6; i++) link(repo, "l" + i, "l" + (i - 1));
        link(repo, "m7/META-INF", "../l6");
        git(repo, "init", "-q", "-b", "main");
        commit(repo, "base");
        Ctx.init(repo);
        String service = "services/org.junit.platform.engine.TestEngine";
        check("linked names: a name 7 links deep is read", said(repo, r -> write(r, "d/" + service, "x\n")).contains("(read as m7/META-INF/" + service
                + " through the links l1, l2, l3, l4, l5, l6, m7/META-INF)"));
        Files.delete(repo.resolve("m7/META-INF"));
        link(repo, "l7", "l6");
        link(repo, "m8/META-INF", "../l7");
        commit(repo, "8 deep");
        check("linked names: and one 8 links deep", said(repo, r -> write(r, "d/" + service, "x\n")).contains("(read as m8/META-INF/" + service));
        Files.delete(repo.resolve("m8/META-INF"));
        link(repo, "l8", "l7");
        link(repo, "m9/META-INF", "../l8");
        commit(repo, "9 deep");
        String deep = said(repo, r -> write(r, "d/" + service, "x\n"));
        check("linked names: one 9 links deep is past the bound: unknown", deep.startsWith("unknown") && deep.contains("d/" + service + " (read under more names"));
    }

    // A path has at most 256 names with its own: the 256th is read, and a 257th makes the answer unknown.
    private static void fan(Path repo) throws IOException {
        write(repo, "test/KeepTest.java", "class KeepTest {}\n");
        write(repo, "docs/mandates/m.json", MANDATE);
        write(repo, "e/README.txt", "e\n");
        for (int i = 1; i <= 254; i++) link(repo, String.format("f%03d", i), "e");
        git(repo, "init", "-q", "-b", "main");
        commit(repo, "base");
        Ctx.init(repo);
        check("linked names: a file with 255 names is not past the bound", said(repo, r -> write(r, "e/README.txt", "more\n")).startsWith("satisfied"));
        String at = said(repo, r -> {
            link(r, "z/META-INF", "../e");
            write(r, "e/services/org.junit.platform.engine.TestEngine", "x\n");
        });
        check("linked names: its 256th name is read", at.contains("e/services/org.junit.platform.engine.TestEngine (read as z/META-INF/services/"));
        String past = said(repo, r -> {
            link(r, "f255", "e");
            link(r, "f256", "e");
            write(r, "e/README.txt", "more\n");
        });
        check("linked names: a 257th is past the bound: unknown", past.startsWith("unknown") && past.contains("e/README.txt (read under more names"));
    }

    // A changed link is followed for 10,000 entries below it: the 10,000th is read, and a 10,001st makes the answer unknown.
    private static void entries(Path repo) throws IOException {
        write(repo, "test/KeepTest.java", "class KeepTest {}\n");
        write(repo, "docs/mandates/m.json", MANDATE);
        for (int i = 1; i <= 9_997; i++) write(repo, String.format("big/n%05d.txt", i), "n\n");
        write(repo, "big/yarn.lock", "# a lock file\n");
        git(repo, "init", "-q", "-b", "main");
        commit(repo, "base");
        Ctx.init(repo);
        String lock = "w (a link: it puts big/yarn.lock at w/yarn.lock)";
        check("linked names: below a changed link, the 9,999th entry is read", said(repo, r -> {
            link(r, "w", "big");
            write(r, "big/n09998.txt", "n\n");
        }).contains(lock));
        check("linked names: and the 10,000th", said(repo, r -> {
            link(r, "w", "big");
            for (int i = 9_998; i <= 9_999; i++) write(r, String.format("big/n%05d.txt", i), "n\n");
        }).contains(lock));
        String past = said(repo, r -> {
            link(r, "w", "big");
            for (int i = 9_998; i <= 10_000; i++) write(r, String.format("big/n%05d.txt", i), "n\n");
        });
        check("linked names: a 10,001st is past the bound: unknown", past.startsWith("unknown") && past.contains("w (a link that puts more files at names below it"));
    }

    // A folder at a name that Vite or Vitest looks for as a file: tsconfck takes a folder src/tsconfig.json for the tsconfig.json of src and fails on
    // each TypeScript file there; Vitest takes a folder vitest.workspace.ts for its workspace file and cannot load it. A change that adds or removes
    // one, or puts one where a file of that name was, changes the build; edits inside one that both commits hold do not.
    private static void asFolders(Path repo) throws IOException {
        write(repo, "test/KeepTest.java", "class KeepTest {}\n");
        write(repo, "docs/mandates/m.json", MANDATE);
        write(repo, "old/tsconfig.json/README.md", "notes\n");
        write(repo, "keep/tsconfig.json/README.md", "notes\n");
        write(repo, "lib/tsconfig.json", "{}\n");
        git(repo, "init", "-q", "-b", "main");
        commit(repo, "base");
        Ctx.init(repo);
        String adds = " (the change adds a folder of this name, where Vite and Vitest look for a file of the list)";
        for (String f : List.of("src/tsconfig.json", "vitest.workspace.ts", "web/vitest.projects.json")) {
            String one = said(repo, r -> write(r, f + "/README.md", "notes\n"));
            check("folders of a name of the list: a change that adds a folder " + f + " violates obligation 2, which names it", one.startsWith("violated")
                    && one.contains("\n" + f + adds + "\n") && !one.contains("README"));
        }
        String gone = said(repo, r -> delete(r.resolve("old/tsconfig.json")));
        check("folders of a name of the list: and one that removes such a folder", gone.startsWith("violated")
                && gone.contains("\nold/tsconfig.json (the change removes a folder of this name, where Vite and Vitest look for a file of the list)\n"));
        String toFolder = said(repo, r -> {
            Files.delete(r.resolve("lib/tsconfig.json"));
            write(r, "lib/tsconfig.json/README.md", "notes\n");
        });
        check("folders of a name of the list: and one that puts a folder where a file of that name was, naming it once", toFolder.equals("violated  build files and test "
                + "configuration are unchanged   [read from git]\nlib/tsconfig.json (the change puts a folder of this name where a file was, where Vite and Vitest look for a "
                + "file of the list)\n"));
        String toFile = said(repo, r -> {
            delete(r.resolve("keep/tsconfig.json"));
            write(r, "keep/tsconfig.json", "{}\n");
        });
        check("folders of a name of the list: and one that puts a file where a folder of that name was, naming it once", toFile.equals("violated  build files and test "
                + "configuration are unchanged   [read from git]\nkeep/tsconfig.json (the change puts a file of this name where a folder was, where Vite and Vitest look for a "
                + "file of the list)\n"));
        check("folders of a name of the list: edits inside such a folder that both commits hold leave obligation 2 satisfied",
                said(repo, r -> write(r, "keep/tsconfig.json/README.md", "notes, edited\n")).startsWith("satisfied"));
        String others = said(repo, r -> {
            for (String f : List.of("src/tsconfig.app.json/x.md", "vitest.config.ts/x.md", "src/package.json/x.md", "browserslist/x.md", "src/tsconfig.json.bak/x.md"))
                write(r, f, "x\n");
        });
        check("folders of a name of the list: a folder of another name of the list, where no run showed an effect, leaves obligation 2 satisfied",
                others.startsWith("satisfied"));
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
        for (String f : List.of("web/postcss.config.cjs", "postcss.config.mjs", "web/.postcssrc", "web/.postcssrc.json", "web/node_modules/vitest/vitest.mjs",
                "node_modules/.bin/vitest", "web/node_modules", ".browserslistrc", "web/browserslist")) {
            String one = said(repo, r -> write(r, f, "x\n"));
            check("runner configuration: a change that adds " + f + " violates obligation 2, which names it", one.startsWith("violated") && one.contains("\n" + f + "\n"));
        }
        String others = said(repo, r -> {
            for (String f : List.of("src/postcss.ts", "postcss.md", "web/postcss.config", "node_modules.md", "web/my_node_modules/x.js", "web/node_modules_old/x.js",
                    "browserslist.md", "web/.browserslistrc.bak", "src/browserslist/x.js"))
                write(r, f, "x\n");
        });
        check("runner configuration: files that only look like PostCSS's configuration, browserslist's or node_modules leave obligation 2 satisfied", others.startsWith("satisfied"));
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
        String modules = said(repo, r -> {
            write(r, "web/.fake/vitest/vitest.mjs", "export default 1;\n");
            link(r, "web/node_modules", ".fake");
        });
        check("runner configuration: a link named node_modules that the change adds is violated, wherever it leads", modules.startsWith("violated")
                && modules.contains("\nweb/node_modules\n"));
        link(repo, "app/node_modules", "../shelf/mods");
        write(repo, "shelf/README.txt", "shelf\n");
        commit(repo, "a linked node_modules folder");
        check("runner configuration: a file that a link in the place of node_modules leads to is read under that name",
                said(repo, r -> write(r, "shelf/mods/vitest/vitest.mjs", "export default 1;\n")).contains("shelf/mods/vitest/vitest.mjs (read as "
                        + "app/node_modules/vitest/vitest.mjs through the link app/node_modules)"));
        check("runner configuration: and a link the change adds where such a link leads is read as node_modules",
                said(repo, r -> link(r, "shelf/mods", "../src")).contains("shelf/mods (read as app/node_modules through the link app/node_modules)"));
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
        String data = said(repo, r -> link(r, "misc/data", "../datasets"));
        check("linked names: a link the change adds to a folder that holds no name of the list is unknown, not violated, with why",
                data.startsWith("unknown") && data.contains("links the change adds, edits, deletes or moves: misc/data (" + WHY + ")") && code == 0);
        check("linked names: a changed file under a link that gives it no name of the list leaves it satisfied",
                said(repo, r -> write(r, "src/test/fixtures/README.txt", "more fixtures\n")).startsWith("satisfied"));
        check("linked names: a service file of another library, read in META-INF/services through a link, leaves it satisfied",
                said(repo, r -> write(r, "src/test/fixtures/services/org.slf4j.spi.SLF4JServiceProvider", "x\n")).startsWith("satisfied"));
        check("linked names: a link named like META-INF in another case is unknown, not violated",
                said(repo, r -> link(r, "misc/meta-inf", "../fixtures2")).startsWith("unknown"));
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

    // What obligation 2 said since the checks before, printed under a check that fails, so that a run on another system shows it.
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
