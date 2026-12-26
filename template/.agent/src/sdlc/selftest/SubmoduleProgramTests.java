package sdlc.selftest;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.List;
import java.util.TreeSet;

import static sdlc.selftest.Asserts.check;
import static sdlc.selftest.TestRepo.commit;
import static sdlc.selftest.TestRepo.git;
import static sdlc.selftest.TestRepo.write;

import sdlc.check.Change;
import sdlc.core.Ctx;
import sdlc.core.Git;
import sdlc.core.Submodules;
import sdlc.guard.GitCli;
import sdlc.util.Proc;
import sdlc.workflow.Verify;

// A submodule whose own settings name three programs, each of which leaves a mark. The kit's readers of the work tree look into the
// submodule and run none of them, and still see what changed there.
final class SubmoduleProgramTests {
    private static final long HOUR = 3_600_000;
    private static long time = System.currentTimeMillis() - 1000 * HOUR;

    private SubmoduleProgramTests() {}

    static void run() throws IOException {
        TestRepo.run(repos -> {
            Path base = repos.temp("sdlc-submodule"), sub = base.resolve("sub"), repo = base.resolve("outer"), marks = base.resolve("marks");
            write(sub, "f.txt", "a\n");
            write(sub, ".gitattributes", "*.txt filter=mark\n");
            git(sub, "init", "-q", "-b", "main");
            commit(sub, "sub");
            write(repo, ".agent/sdlc.yml", "stack: java-maven\njira:\n  projectKeys: [PROJ]\nverify:\n  baseBranch: main\n");
            write(repo, "src/main/java/A.java", "class A {}\n");
            write(repo, ".gitattributes", "*.big filter=own\n");
            git(repo, "init", "-q", "-b", "main");
            commit(repo, "outer");
            // as git submodule add leaves it (see NestedGitTests)
            Files.createDirectories(repo.resolve(".git/modules"));
            git(repo, "clone", "-q", "--separate-git-dir", repo.resolve(".git/modules/lib").toString(), sub.toString(), repo.resolve("lib").toString());
            write(repo, ".gitmodules", "[submodule \"lib\"]\n\tpath = lib\n\turl = ./sub\n\tignore = all\n"); // an agent may write this file
            git(repo, "add", "-A");
            git(repo, "add", "-f", "lib");
            TestRepo.commitStaged(repo, "submodule");
            Path lib = repo.resolve("lib");
            git(lib, "config", "core.fsmonitor", program(base, marks, "fsmonitor", ""));
            git(lib, "config", "filter.mark.clean", program(base, marks, "clean", "cat"));
            git(lib, "config", "filter.mark.required", "true");
            Files.createDirectories(repo.resolve(".git/modules/lib/hooks"));
            Files.copy(base.resolve("fsmonitor.sh"), repo.resolve(".git/modules/lib/hooks/post-index-change"), java.nio.file.StandardCopyOption.COPY_ATTRIBUTES);
            Ctx.init(repo);

            touch(lib);
            Proc.run(repo, "git", "status", "--porcelain", "--ignore-submodules=none");
            check("submodule programs: a plain git status runs what the submodule's settings name: " + marked(marks), marked(marks).containsAll(List.of("clean", "fsmonitor")));
            quiet(marks, lib, "the list of uncommitted files", () -> Git.dirtyFiles().isEmpty());
            quiet(marks, lib, "the files a build reads that are not in a commit", () -> Verify.notIn("HEAD").changed().isEmpty());
            quiet(marks, lib, "the record of the work tree", () -> Change.of("HEAD").isEmpty());
            quiet(marks, lib, "the guard's question whether a file changed", () -> !new GitCli(repo).changedSinceHead("lib") && new GitCli(repo).committed("").contains("lib"));

            // what the submodule holds is still seen, whatever .gitmodules says of it
            write(lib, "f.txt", "other\n");
            Files.deleteIfExists(marks);
            check("submodule programs: a changed file in a submodule counts as uncommitted: " + Git.dirtyFiles(), Git.dirtyFiles().equals(List.of("lib")) && marked(marks).isEmpty());
            check("submodule programs: and as not in the commit: " + Verify.notIn("HEAD"), marked(marks).isEmpty());
            write(lib, "f.txt", "a\n");
            write(lib, "new.txt", "x\n");
            check("submodule programs: and a new file there", Git.dirtyFiles().equals(List.of("lib")) && marked(marks).isEmpty());
            Files.delete(lib.resolve("new.txt"));

            // a filter that this repository names itself, as git-lfs does, still runs for its own files
            git(repo, "config", "filter.own.clean", program(base, marks, "own", "cat"));
            git(lib, "config", "filter.own.clean", program(base, marks, "taken", "cat"));
            write(repo, "x.big", "x\n");
            Files.deleteIfExists(marks);
            Change.of("HEAD");
            check("submodule programs: this repository's own filter runs, and not the submodule's of the same name: " + marked(marks), marked(marks).equals(List.of("own")));
            check("submodule programs: nothing is left behind in the settings of later git commands", !Proc.ENV.containsKey("GIT_CONFIG_PARAMETERS"));
            String odd = "it's=a ! \"b\"";
            git(lib, "config", "filter." + odd + ".clean", "x");
            git(lib, "config", "filter." + odd + ".required", "true");
            String seen = Submodules.quiet(repo, () -> Proc.run(repo, "git", "config", "--get", "filter." + odd + ".required").out().strip());
            check("submodule programs: a filter with an odd name is switched off as well: " + seen, seen.equals("false"));
        });
    }

    private interface Read {
        boolean asExpected();
    }

    private static void quiet(Path marks, Path lib, String what, Read read) throws IOException {
        touch(lib);
        boolean right = read.asExpected();
        check("submodule programs: " + what + " runs none of them: " + marked(marks), marked(marks).isEmpty());
        check("submodule programs: " + what + " is right with a submodule that did not change", right);
    }

    // Same text, another time: git has to read the file again, through the filter. The marks start anew.
    private static void touch(Path lib) throws IOException {
        Files.setLastModifiedTime(lib.resolve("f.txt"), FileTime.fromMillis(time += HOUR));
        Files.deleteIfExists(lib.resolve("../../marks").normalize());
    }

    private static List<String> marked(Path marks) throws IOException {
        return Files.exists(marks) ? List.copyOf(new TreeSet<>(Files.readAllLines(marks))) : List.of();
    }

    private static String program(Path base, Path marks, String name, String then) throws IOException {
        Path file = base.resolve(name + ".sh");
        Files.writeString(file, "#!/bin/sh\necho " + name + " >> '" + marks.toString().replace('\\', '/') + "'\n" + then + "\n");
        if (!file.toFile().setExecutable(true)) throw new IOException("cannot make " + file + " a program");
        return file.toString().replace('\\', '/');
    }
}
