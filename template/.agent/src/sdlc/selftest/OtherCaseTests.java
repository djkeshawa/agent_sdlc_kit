package sdlc.selftest;

import static sdlc.selftest.BuildVerdicts.MANDATE;
import static sdlc.selftest.BuildVerdicts.check;
import static sdlc.selftest.BuildVerdicts.code;
import static sdlc.selftest.BuildVerdicts.said;
import static sdlc.selftest.TestRepo.commit;
import static sdlc.selftest.TestRepo.git;
import static sdlc.selftest.TestRepo.link;
import static sdlc.selftest.TestRepo.write;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import sdlc.core.Ctx;
import sdlc.core.Trusted;

// Obligation 2 for a changed path that is a build file only when letter case is ignored: unknown, as a file system that ignores letter case reads it
// as the build file and the check cannot tell which machine runs the tests.
final class OtherCaseTests {
    private OtherCaseTests() {}

    private static final String OTHER = "a name of the list of build files in another letter case: a machine whose file system ignores letter case reads it as "
            + "the build file, and this check cannot tell which machine runs the tests";
    private static final String EXTENSION = "org.junit.jupiter.api.extension.Extension";

    static void run() throws IOException {
        TestRepo.run(repos -> {
            Path repo = repos.temp("sdlc-othercase"), probe = repos.temp("sdlc-casefs");
            Trusted.env = name -> null;
            names(repo, probe);
        });
    }

    private static void names(Path repo, Path probe) throws IOException {
        boolean unix = File.separatorChar == '/', links = unix && TestRepo.linksMade(repo, null);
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
}
