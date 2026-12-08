package sdlc.selftest;

import static sdlc.selftest.Asserts.check;
import static sdlc.selftest.Asserts.shell;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import sdlc.core.Config;
import sdlc.core.Ctx;
import sdlc.core.Trusted;
import sdlc.core.Work;
import sdlc.guard.Decision;
import sdlc.util.Proc;

// The shell guard read a line as no shell does: a quote in a comment or a here-document hid the lines after it, git -C and git's
// own options moved the paths, and cp -t, install, find, xargs, mkdir and patch's own options wrote where the guard did not look.
// Each line here changed a guardrail file, or code outside the task, before; now each is refused and the file stays as it was.
final class ShellHoleTests {
    private ShellHoleTests() {}

    private static final String YML = "stack: java-maven\njira:\n  projectKeys: [PROJ]\ntools: [claude]\n";
    private static final String AGENTS = "# agents\n";
    private static final String README = "# demo\n";
    private static final String README_PATCH = "--- a/README.md\n+++ b/README.md\n@@ -1 +1 @@\n-# demo\n+# changed\n";

    static void run() throws IOException {
        Path savedRoot = Ctx.root;
        Config savedCfg = Ctx.cfg;
        Path repo = Files.createTempDirectory("sdlc-shell-holes").toRealPath();
        try {
            LineBreakNameTests.write(repo, ".agent/sdlc.yml", YML);
            LineBreakNameTests.write(repo, "AGENTS.md", AGENTS);
            LineBreakNameTests.write(repo, "README.md", README);
            LineBreakNameTests.write(repo, ".githooks/pre-commit", "#!/bin/sh\n");
            LineBreakNameTests.write(repo, "src/main/java/demo/pay/In.java", "package demo.pay;\nclass In {}\n");
            LineBreakNameTests.write(repo, "src/main/java/demo/other/Out.java", "package demo.other;\nclass Out {}\n");
            LineBreakNameTests.write(repo, "docs/notes.md", "notes\n");
            LineBreakNameTests.write(repo, ".gitignore", ".sdlc/\n");
            LineBreakNameTests.git(repo, "init", "-q", "-b", "develop");
            LineBreakNameTests.git(repo, "config", "user.name", "selftest");
            LineBreakNameTests.git(repo, "config", "user.email", "selftest@example.com");
            LineBreakNameTests.commit(repo, "chore(PROJ-1): the base");
            LineBreakNameTests.git(repo, "switch", "-q", "-c", "feature/PROJ-1-holes");
            Ctx.init(repo);
            Trusted.env = Map.<String, String>of()::get;
            noTask();
            comments(repo);
            gitPaths(repo);
            writeForms(repo);
            find(repo);
            xargs(repo);
            patches(repo);
            build();
            honest(repo);
            withTask();
            inTask(repo);
        } finally {
            Trusted.env = System::getenv;
            Ctx.root = savedRoot;
            Ctx.cfg = savedCfg;
            LineBreakNameTests.delete(repo);
        }
    }

    private static void comments(Path repo) throws IOException {
        hole(repo, "a quote in a comment hides the next line", "echo hi # it's fine\necho x > .github/workflows/evil.yml # '", ".github/workflows/evil.yml");
        hole(repo, "a quote in a here-document hides the next line", "cat <<EOF\nit's\nEOF\necho x > AGENTS.md", "AGENTS.md");
        hole(repo, "a comment that ends in a backslash does not join the next line", "echo hi # \\\nrm AGENTS.md", "AGENTS.md");
        hole(repo, "a quoted here-document's end word", "cat <<'EOF'\nit's\nEOF\nrm AGENTS.md", "AGENTS.md");
        hole(repo, "a here-document with <<- and tabs", "cat <<-EOF\n\tit's\n\tEOF\nrm AGENTS.md", "AGENTS.md");
        hole(repo, "two here-documents on one line", "cat <<A <<B\n'\nA\nx\nB\nrm AGENTS.md", "AGENTS.md");
        hole(repo, "a here-document inside $(...) inside quotes", "echo \"$(cat <<'EOF'\n\"\nEOF\n)\"; rm AGENTS.md", "AGENTS.md");
        hole(repo, "a redirection with >&", "echo x >&AGENTS.md", "AGENTS.md");
        hole(repo, "a redirection with >|", "echo x >| AGENTS.md", "AGENTS.md");
        hole(repo, "a command after do", "for f in a; do rm AGENTS.md; done", "AGENTS.md");
        hole(repo, "a command after then", "if true; then rm AGENTS.md; fi", "AGENTS.md");
        hole(repo, "a command in braces", "{ rm AGENTS.md; }", "AGENTS.md");
        hole(repo, "a command after !", "! rm AGENTS.md", "AGENTS.md");
        hole(repo, "the body of a function", "function f { rm AGENTS.md; }; f", "AGENTS.md");
        hole(repo, "a command after coproc", "coproc rm AGENTS.md; wait", "AGENTS.md");
        unsure("a here-document whose $(...) ends on its end word's line", "x=$(cat <<EOF\nhi\nEOF)\necho \"$x\"", "ends on a line");
        unsure("a case statement inside $(...)", "echo $(case a in a) echo b;; esac)", "case statement");
        unsure("a here-document without an end word", "cat <<''\nhello\n\necho done", "no end word");
    }

    private static void gitPaths(Path repo) throws IOException {
        hole(repo, "git -C moves the folder the names are read from", "git -C .githooks rm -q pre-commit", ".githooks/pre-commit");
        hole(repo, "git -C twice", "git -C .agent -C .. rm -q AGENTS.md", "AGENTS.md");
        hole(repo, "git --no-pager before rm", "git --no-pager rm -q AGENTS.md", "AGENTS.md");
        hole(repo, "git -c before rm", "git -c core.quotepath=off rm -q AGENTS.md", "AGENTS.md");
        hole(repo, "the :/ pathspec names a file from the root", "git rm -q ':/AGENTS.md'", "AGENTS.md");
        hole(repo, "the :(top) pathspec names a file from the root", "git rm -q ':(top)AGENTS.md'", "AGENTS.md");
        hole(repo, "a git pathspec's * takes a /", "git rm -q '*sdlc.yml'", ".agent/sdlc.yml");
        LineBreakNameTests.write(repo, "list.txt", "AGENTS.md\n");
        hole(repo, "git rm takes its names from a file", "git rm -q --pathspec-from-file=list.txt", "AGENTS.md");
        hole(repo, "git rm -r of the whole folder", "git rm -r -q .", "AGENTS.md");
        check("shell hole: git rm -r of a folder that holds guardrail files is refused whole, without a walk of every file below it",
                shell("git rm -r -q .").reason().contains("takes the guardrail files below it"));
        hole(repo, "git checkout of a guardrail folder from a commit", "git checkout HEAD -- .githooks", ".githooks/pre-commit");
        Decision restore = shell("git restore --source=HEAD .");
        check("shell hole: git restore of the whole folder from a commit is refused", restore.denied() && LineBreakNameTests.oneLine(restore.reason()));
        Decision unread = shell("git -C \"$WHERE\" rm -q x");
        check("shell hole: git -C with a folder the guard cannot read is refused", unread.denied() && unread.reason().contains("git -C"));
        hole(repo, "a redirection of git -C is still read from here", "git -C src status > AGENTS.md", "AGENTS.md");
        for (String cmd : List.of("git rm -rq ':!src'", "git rm -rq ':^README.md'", "git rm -rq ':(exclude)src'", "git rm -rq ':(exclude,icase)src'",
                "git rm -rq -- ':^src'", "git rm -rq ':/!src'", "git -C src rm -rq ':!main'", "git rm -rq ':!src' ':^docs'")) {
            hole(repo, "`" + cmd + "` (excludes alone take every other file)", cmd, "AGENTS.md");
        }
        for (String cmd : List.of("git restore ':!src'", "git checkout -- ':!src'", "git restore --source=HEAD -- ':(exclude)src'")) {
            LineBreakNameTests.write(repo, "AGENTS.md", "# agents, a person's change not yet committed\n");
            hole(repo, "`" + cmd + "` (excludes alone take every other file)", cmd, "AGENTS.md");
        }
        hole(repo, "an exclude does not make a guardrail folder plain", "git rm -rq .agent ':!.agent/sdlc.yml'", "AGENTS.md");
        check("shell hole: an exclude beside a pathspec only narrows it", shell("git rm -q --cached docs/notes.md ':!docs/x.md'").kind() == Decision.Kind.ALLOW
                && shell("git rm -q --cached docs/notes.md ':(icase,exclude)docs/x.md'").kind() == Decision.Kind.ALLOW);
    }

    private static void writeForms(Path repo) throws IOException {
        hole(repo, "install of an empty file over a guardrail file", "install -m 644 /dev/null .agent/sdlc.yml", ".agent/sdlc.yml");
        hole(repo, "install -D", "install -D README.md .githooks/x", ".githooks/x");
        hole(repo, "install -t", "install -t .githooks README.md", ".githooks/README.md");
        hole(repo, "install -d", "install -d .githooks/newdir", ".githooks/newdir");
        hole(repo, "cp -t", "cp -t .githooks README.md", ".githooks/README.md");
        hole(repo, "cp --target-directory=", "cp --target-directory=.githooks README.md", ".githooks/README.md");
        hole(repo, "cp -tFOLDER", "cp -t.githooks README.md", ".githooks/README.md");
        hole(repo, "mkdir in a guardrail folder", "mkdir .githooks/x", ".githooks/x");
        hole(repo, "mkdir -p in a guardrail folder", "mkdir -p .github/workflows/x", ".github/workflows/x");
        LineBreakNameTests.write(repo, "gh/workflows/evil.yml", "on: push\n");
        hole(repo, "cp -r of a folder's content into a guardrail folder", "cp -r gh/. .github/", ".github/workflows/evil.yml");
        LineBreakNameTests.write(repo, "gh/workflows/evil.yml", "on: push\n");
        hole(repo, "cp -rT of a folder onto a guardrail folder", "cp -rT gh .github", ".github/workflows/evil.yml");
        for (String cmd : List.of("cp README.md AGENTS; cp -b -S .md docs/notes.md AGENTS", "cp README.md AGENTS; cp --suffix=.md -b docs/notes.md AGENTS",
                "cp README.md AGENTS; cp --backup=simple -S.md docs/notes.md AGENTS", "cp README.md AGENTS; cp -S .md docs/notes.md AGENTS",
                "cp README.md AGENTS; cp --suff .md --backup=existing docs/notes.md AGENTS", "cp README.md AGENTS; mv -b -S .md docs/notes.md AGENTS",
                "cp README.md AGENTS; ln -f -b -S .md docs/notes.md AGENTS", "cp README.md AGENTS; SIMPLE_BACKUP_SUFFIX=.md cp -b docs/notes.md AGENTS",
                "cp README.md AGENTS; export SIMPLE_BACKUP_SUFFIX=.md; cp --backup docs/notes.md AGENTS")) {
            hole(repo, "`" + cmd + "` (the backup of a replaced file)", cmd, "AGENTS.md");
        }
        hole(repo, "`install -b -S .md` (the backup of a replaced file)", "cp README.md CLAUDE; install -b -S .md docs/notes.md CLAUDE", "CLAUDE.md");
        for (String cmd : List.of("cp -b README.md docs/notes.md", "cp --backup=numbered README.md docs/notes.md", "cp -b -S .bak README.md docs/notes.md",
                "mv -b README.md docs/")) {
            check("shell hole: the honest `" + cmd + "` is allowed", shell(cmd).kind() == Decision.Kind.ALLOW);
        }
    }

    private static void find(Path repo) throws IOException {
        LineBreakNameTests.write(repo, "x", "x\n");
        hole(repo, "find -exec cp into a guardrail folder", "find . -name x -exec cp {} .agent/notes.md \\;", ".agent/notes.md");
        hole(repo, "find -delete", "find . -name AGENTS.md -delete", "AGENTS.md");
        hole(repo, "find -exec rm", "find . -name AGENTS.md -exec rm {} +", "AGENTS.md");
        hole(repo, "find -execdir rm", "find .agent -name sdlc.yml -execdir rm {} \\;", ".agent/sdlc.yml");
        hole(repo, "find -execdir cp in the file's folder", "find .agent -maxdepth 1 -name sdlc.yml -execdir cp /dev/null sdlc.yml \\;", ".agent/sdlc.yml");
        LineBreakNameTests.write(repo, "docs/test-locks/keep.txt", "x\n");
        hole(repo, "find -execdir with a name read from a plain file's folder", "find docs -name notes.md -execdir cp notes.md test-locks/x.json \\;", "docs/test-locks/x.json");
        hole(repo, "find -fprint","find . -maxdepth 1 -name x -fprint AGENTS.md", "AGENTS.md");
        hole(repo, "find -delete with a test the guard does not follow", "find . -newer README.md -name 'AGENTS*' -delete", "AGENTS.md");
    }

    private static void xargs(Path repo) throws IOException {
        hole(repo, "xargs rm", "echo AGENTS.md | xargs rm", "AGENTS.md");
        hole(repo, "xargs -I{} cp", "echo AGENTS.md | xargs -I{} cp README.md {}", "AGENTS.md");
        hole(repo, "xargs -0 -n1 truncate", "printf 'AGENTS.md\\0' | xargs -0 -n1 truncate -s0", "AGENTS.md");
    }

    private static void patches(Path repo) throws IOException {
        String evil = "@@ -1 +1 @@\n-# agents\n+pwned\n";
        LineBreakNameTests.write(repo, "evil.patch", "--- x/y/AGENTS.md\n+++ x/y/AGENTS.md\n" + evil);
        hole(repo, "patch -Np2 (options in one word)", "patch -Np2 < evil.patch", "AGENTS.md");
        LineBreakNameTests.write(repo, "evil.patch", "--- zz/AGENTS.md\n+++ zz/AGENTS.md\n" + evil);
        hole(repo, "patch without -p takes the last part of the name", "patch < evil.patch", "AGENTS.md");
        LineBreakNameTests.write(repo, "sdlc.patch", "--- a/sdlc.yml\n+++ b/sdlc.yml\n@@ -1 +1 @@\n-stack: java-maven\n+stack: pwned\n");
        hole(repo, "patch -dFOLDER", "patch -p1 -d.agent < sdlc.patch", ".agent/sdlc.yml");
        LineBreakNameTests.write(repo, "readme.patch", README_PATCH);
        hole(repo, "patch -o writes a file of its own", "patch -o AGENTS.md README.md readme.patch", "AGENTS.md");
        LineBreakNameTests.write(repo, "readme.patch", "--- a/README.md\n+++ b/README.md\n" + evil);
        hole(repo, "patch FILE PATCH changes the file it is given", "patch AGENTS.md readme.patch", "AGENTS.md");
        LineBreakNameTests.write(repo, "readme.patch", README_PATCH);
        LineBreakNameTests.write(repo, "x.patch", README_PATCH);
        LineBreakNameTests.write(repo, "evil.patch", "--- a/AGENTS.md\n+++ b/AGENTS.md\n" + evil);
        hole(repo, "a patch written earlier in the same line", "cp evil.patch x.patch && git apply x.patch", "AGENTS.md");
        LineBreakNameTests.write(repo, "x.patch", README_PATCH);
        LineBreakNameTests.write(repo, "evil.patch", "--- a/AGENTS.md\n+++ b/AGENTS.md\n" + evil);
        hole(repo, "a patch written by a later command of a loop", "for i in 1 2; do git apply x.patch; cp evil.patch x.patch; done", "AGENTS.md");
        String dated = "--- AGENTS.md 2024-01-01 00:00:00.000000000 +0000\n+++ AGENTS.md 2024-01-01 00:00:00.000000000 +0000\n" + evil;
        LineBreakNameTests.write(repo, "d.patch", dated);
        hole(repo, "a +++ line with a date after spaces (patch)", "patch -p0 < d.patch", "AGENTS.md");
        LineBreakNameTests.write(repo, "d.patch", dated);
        hole(repo, "a +++ line with a date after spaces (git apply)", "git apply -p0 d.patch", "AGENTS.md");
        LineBreakNameTests.write(repo, "ctx.patch", README_PATCH.replace("a/README.md", "README.md").replace("b/README.md", "README.md")
                + "*** AGENTS.md\n--- AGENTS.md\n***************\n*** 1 ****\n! # agents\n--- 1 ----\n! pwned\n");
        hole(repo, "a context diff after a unified one", "patch -p0 < ctx.patch", "AGENTS.md");
        LineBreakNameTests.write(repo, "qp.mbox", "From 0000000000000000000000000000000000000000 Mon Sep 17 00:00:00 2001\nFrom: t <t@example.com>\n"
                + "Date: Mon, 1 Jan 2024 00:00:00 +0000\nSubject: [PATCH] x\nMIME-Version: 1.0\nContent-Type: text/plain; charset=UTF-8\n"
                + "Content-Transfer-Encoding: quoted-printable\n\n---\ndiff --git a/=41GENTS.md b/=41GENTS.md\n--- a/=41GENTS.md\n+++ b/=41GENTS.md\n" + evil);
        hole(repo, "git am of a quoted-printable mail", "git am qp.mbox", "AGENTS.md");
        LineBreakNameTests.write(repo, "b64.mbox", "From: t <t@example.com>\nSubject: [PATCH] x\nContent-Transfer-Encoding: base64\n\nLS0tIGEvQUdFTlRTLm1k\n");
        Decision b64 = shell("git am b64.mbox");
        check("shell hole: git am of a base64 mail is not taken as read", b64.kind() == Decision.Kind.ASK);
        LineBreakNameTests.write(repo, "readme.patch", README_PATCH);
        Decision missing = shell("git apply readme.patch missing.patch");
        check("shell hole: a patch file the guard cannot read is not skipped", missing.kind() == Decision.Kind.ASK && missing.reason().contains("cannot read"));
        reset(repo);
    }

    private static void build() {
        Decision split = shell("mvn -P $'x,\\n!tests' -q verify");
        check("shell hole: mvn -P with a line feed before !profile asks", split.kind() == Decision.Kind.ASK);
        Decision joined = shell("mvn -P$'\\n!tests' -q verify");
        check("shell hole: mvn -P joined to a line feed and !profile asks", joined.kind() == Decision.Kind.ASK);
    }

    private static void honest(Path repo) throws IOException {
        for (String cmd : List.of("git -C src/main/java/demo/pay log --oneline -3", "git -C .agent log -1", "git --no-pager log -5", "git -c color.ui=never status",
                "find src -name '*.java' -print", "find . -name '*.orig' -delete", "find target -name '*.class' -delete", "find src -name '*.java' -exec grep -l In {} +", "find src -name '*.java' -execdir grep -l In {} +",
                "git ls-files | xargs wc -l", "git diff --name-only | xargs grep -n TODO", "cp -t docs README.md", "install -m 644 README.md docs/x.md",
                "mkdir -p docs/new", "cat <<'EOF'\nit's fine\nEOF", "echo hi # it's a comment", "for f in src/*; do echo \"$f\"; done",
                "if [ -f pom.xml ]; then echo yes; fi", "git rm -q --cached docs/notes.md", "git mv docs/notes.md docs/notes2.md", "cp -r docs docs2",
                "mvn -P ci -q verify", "echo 'a # b' > docs/x.md")) {
            Decision d = shell(cmd);
            check("shell hole: the honest `" + cmd.replace("\n", "<LF>") + "` is allowed (" + d.reason() + ")", d.kind() == Decision.Kind.ALLOW);
        }
        LineBreakNameTests.write(repo, "fix.patch", README_PATCH);
        check("shell hole: the honest git apply of a patch to README.md is allowed", shell("git apply fix.patch").kind() == Decision.Kind.ALLOW);
        check("shell hole: the honest patch -p1 -i of a patch to README.md is allowed", shell("patch -p1 -i fix.patch").kind() == Decision.Kind.ALLOW);
        reset(repo);
    }

    private static void inTask(Path repo) throws IOException {
        hole(repo, "with a task, git -C reaches code outside the scope", "git -C src/main/java/demo rm -q other/Out.java", "src/main/java/demo/other/Out.java");
        hole(repo, "with a task, git -C with a :/ pathspec", "git -C src rm -q ':/AGENTS.md'", "AGENTS.md");
        hole(repo, "with a task, a git pathspec's * reaches code outside the scope", "git rm -q 'src*Out.java'", "src/main/java/demo/other/Out.java");
        hole(repo, "with a task, cp -t puts a file in code outside the scope", "cp -t src/main/java/demo/other README.md", "src/main/java/demo/other/README.md");
        hole(repo, "with a task, find -delete reaches code outside the scope", "find src -name Out.java -delete", "src/main/java/demo/other/Out.java");
        for (String cmd : List.of("git -C src/main/java/demo/pay rm -q In.java", "find src/main/java/demo/pay -name '*.bak' -delete",
                "cp README.md src/main/java/demo/pay/README.md", "git -C src/main/java/demo/pay log -1")) {
            Decision d = shell(cmd);
            check("shell hole: with a task, the honest `" + cmd + "` is allowed (" + d.reason() + ")", d.kind() == Decision.Kind.ALLOW);
        }
    }

    // The line is refused in one line of text; were it not, bash runs it here and the file is shown to change.
    private static void hole(Path repo, String what, String cmd, String watched) throws IOException {
        String before = read(repo, watched);
        Decision d = shell(cmd);
        if (!d.denied()) Proc.runWithInput(repo, "", 20, "bash", "-c", cmd);
        String after = read(repo, watched);
        check("shell hole: " + what + " is refused (" + d.kind() + ")", d.denied() && LineBreakNameTests.oneLine(d.reason()) && !d.reason().isBlank());
        check("shell hole: " + what + " leaves " + watched + " as it was", Objects.equals(before, after));
        reset(repo);
    }

    private static void unsure(String what, String cmd, String why) {
        Decision d = shell(cmd);
        check("shell hole: " + what + " is refused as unclear", d.denied() && LineBreakNameTests.oneLine(d.reason()) && d.reason().contains(why));
    }

    private static String read(Path repo, String rel) throws IOException {
        Path p = repo.resolve(rel);
        return Files.isDirectory(p) ? "<folder>" : Files.isRegularFile(p) ? Files.readString(p) : null;
    }

    private static void reset(Path repo) {
        Proc.run(repo, "git", "am", "--abort");
        LineBreakNameTests.git(repo, "checkout", "-q", "-f", "feature/PROJ-1-holes");
        LineBreakNameTests.git(repo, "reset", "-q", "--hard");
        LineBreakNameTests.git(repo, "clean", "-fdq");
    }

    private static void noTask() throws IOException {
        sdlc.util.Fs.makeParent(Ctx.work("current.json"));
        Files.writeString(Ctx.work("current.json"), "{}");
    }

    private static void withTask() {
        Map<String, Object> state = Work.state("PROJ-1");
        Map<String, Object> t = Work.taskState(state, "PROJ-2");
        t.put("id", "T1");
        t.put("status", "started");
        t.put("scope", List.of("src/main/java/demo/pay/**"));
        Work.save("PROJ-1", state);
        Work.setCurrent("PROJ-1", "PROJ-2");
    }
}
