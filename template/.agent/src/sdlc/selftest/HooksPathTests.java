package sdlc.selftest;

import static sdlc.selftest.Asserts.check;
import static sdlc.selftest.TestRepo.git;
import static sdlc.selftest.TestRepo.write;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import sdlc.cli.HooksPath;
import sdlc.core.Ctx;
import sdlc.util.Fs;
import sdlc.util.Proc;

/** Setup points git at .githooks. The hooks that git ran until then stop, and setup says so: it refuses and moves nothing. */
final class HooksPathTests {
    private HooksPathTests() {}

    private static final String SET = "- git hooks: core.hooksPath = .githooks";

    static void run() throws IOException {
        TestRepo.run(repos -> {
            Path own = repos.temp("sdlc-hooks-home").resolve("gitconfig");
            Files.writeString(own, "");
            Proc.ENV.put("GIT_CONFIG_GLOBAL", own.toString());
            Proc.ENV.put("GIT_CONFIG_NOSYSTEM", "1");
            try {
                ownHooks(repos);
                otherPath(repos, own);
                linked(repos);
            } finally {
                Proc.ENV.remove("GIT_CONFIG_GLOBAL");
                Proc.ENV.remove("GIT_CONFIG_NOSYSTEM");
            }
        });
    }

    private static void ownHooks(TestRepo repos) throws IOException {
        Path repo = repo(repos);
        hook(repo.resolve(".git/hooks/pre-commit.sample"));
        check("hooks path: samples are no hooks, so setup says nothing of them", take(repo).equals(List.of(SET)));
        git(repo, "config", "--unset", "core.hooksPath");
        hook(repo.resolve(".git/hooks/pre-push"));
        hook(repo.resolve(".git/hooks/post-checkout"));
        if (!Proc.WINDOWS) write(repo, ".git/hooks/commit-msg", "#!/bin/sh\n");
        List<String> said = take(repo);
        check("hooks path: the hooks of .git/hooks that stop are named, and how to call them: " + said, said.size() == 3 && said.get(0).equals(SET) && said.get(1).contains(" .git/hooks: post-checkout, pre-push.")
                && said.get(2).contains("\"$(git rev-parse --git-common-dir)/hooks/<name>\" \"$@\" || exit 1") && said.get(2).contains(".githooks/<name>") && said.get(2).contains("setup guide, step 2"));
        check("hooks path: they stay where they are", Files.exists(repo.resolve(".git/hooks/pre-push")) && !Files.exists(repo.resolve(".githooks/pre-push")));
        check("hooks path: nothing is said when the value is the kit's already", take(repo).equals(List.of(SET)));
        git(repo, "config", "core.hooksPath", "./.githooks/");
        check("hooks path: also when it is written in another way", take(repo).equals(List.of(SET)));
    }

    private static void otherPath(TestRepo repos, Path own) throws IOException {
        Path repo = repo(repos);
        hook(repo.resolve(".git/hooks/post-merge"));
        hook(repo.resolve(".husky/_/pre-commit"));
        git(repo, "config", "core.hooksPath", ".husky/_");
        List<String> said = take(repo);
        check("hooks path: another value is named, and not the hooks of .git/hooks that did not run before: " + said, said.size() == 3 && said.get(1).contains("core.hooksPath was .husky/_") && said.get(2).contains("\".husky/_/<name>\" \"$@\"")
                && said.stream().noneMatch(s -> s.contains("post-merge")));
        check("hooks path: the kit's path is set", value(repo).equals(".githooks"));

        Path other = repo(repos), shared = own.resolveSibling("shared");
        hook(shared.resolve("pre-commit"));
        Files.writeString(own, "[core]\n\thooksPath = \"" + shared.toString().replace("\\", "\\\\") + "\"\n");
        said = take(other);
        check("hooks path: a value for all of a person's repositories is named too, and stays: " + said, said.size() == 3 && said.get(1).contains("core.hooksPath was " + shared) && value(other).equals(".githooks")
                && Files.readString(own).contains("shared"));
        check("hooks path: and only once", take(other).equals(List.of(SET)));
        Files.writeString(own, "");
    }

    // The hooks of a linked worktree are those of the repository, and its .git is a file. A worktree can have a value of its own, and git takes that one.
    private static void linked(TestRepo repos) throws IOException {
        Path repo = repo(repos), tree = repos.temp("sdlc-hooks-linked").resolve("tree");
        TestRepo.commit(repo, "Start");
        git(repo, "worktree", "add", "-q", "--detach", tree.toString());
        hook(repo.resolve(".git/hooks/pre-commit"));
        List<String> said = take(tree);
        check("hooks path: in a linked worktree the repository's hooks are named: " + said, said.size() == 3 && said.get(1).contains(": pre-commit.") && said.get(2).contains("--git-common-dir"));

        git(repo, "config", "extensions.worktreeConfig", "true");
        git(tree, "config", "--worktree", "core.hooksPath", ".own");
        said = take(tree);
        check("hooks path: a worktree with a value of its own keeps it, and setup says that the kit's hooks do not run there: " + said, said.size() == 2 && said.get(0).equals(SET)
                && said.get(1).contains("still uses core.hooksPath = .own") && said.get(1).contains("git config --worktree core.hooksPath .githooks") && value(tree).equals(".own"));
        git(tree, "config", "--worktree", "core.hooksPath", ".githooks");
        check("hooks path: and nothing once it is the kit's", take(tree).equals(List.of(SET)));
    }

    private static Path repo(TestRepo repos) throws IOException {
        Path repo = repos.temp("sdlc-hooks-path");
        git(repo, "init", "-q", "--template=", "-b", "main");
        write(repo, ".agent/sdlc.yml", "stack: java-maven\n");
        write(repo, ".githooks/pre-commit", "#!/bin/sh\n");
        return repo;
    }

    private static void hook(Path file) throws IOException {
        Fs.makeParent(file);
        Files.writeString(file, "#!/bin/sh\n");
        if (!Proc.WINDOWS && !file.toFile().setExecutable(true)) throw new IOException("cannot make executable " + file);
    }

    private static List<String> take(Path repo) throws IOException {
        Ctx.init(repo);
        return HooksPath.take();
    }

    private static String value(Path repo) {
        return Proc.run(repo, "git", "config", "core.hooksPath").out().strip();
    }
}
