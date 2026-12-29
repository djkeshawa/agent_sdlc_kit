package sdlc.selftest;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static sdlc.selftest.Asserts.check;

import sdlc.cli.GitHooks;
import sdlc.cli.Hooks;
import sdlc.core.Ctx;
import sdlc.guard.Decision;

// Private files outside the project, writes that leave it over a link, and guardrail files written by the shell: the answer goes by
// the file that is really read or written. The outside folder of these cases is /etc: the guard only judges, nothing here runs.
final class GuardHoleTests {
    private GuardHoleTests() {}

    static void run() throws IOException {
        TestRepo.run(repos -> {
            Path repo = repos.temp("sdlc-selftest-holes"), home = repos.temp("sdlc-selftest-home"), temp = repos.temp("sdlc-selftest-away");
            MustPassTests.project(repo);
            privateFiles(repo, home);
            narrowNames(repo, home);
            bareNames(repo, home);
            shellSettings(repo);
            buildCommand(repo);
            if (File.separatorChar == '\\' || !TestRepo.linksMade(repo, "writes and reads over links")) return;
            linkedReads(repo, home);
            linkedWrites(repo, temp);
            brokenInScratch(repo, repos.temp("claude-selftest").resolve("s/scratchpad"));
            climbingOverLinks(repo, temp);
            namesReplaced(repo);
            otherCase(repo);
            privateCase(repo, home);
            writtenThenRun(repo);
            buildFiles(repo);
        });
    }

    // ~ is the home folder. A user that has none (a container's user with no HOME) is given the made one.
    private static String mine(Path home) {
        return Path.of(System.getProperty("user.home")).isAbsolute() ? "~" : home.toString();
    }

    private static void privateFiles(Path repo, Path home) throws IOException {
        for (String f : List.of(".claude/.credentials.json", ".codex/.credentials.json", "claude-work/.credentials.json", ".claude.json", ".claude.json.backup", ".codex/auth.json", ".bash_history", ".zsh_history", ".zhistory",
                ".sh_history", ".local/share/fish/fish_history", "AppData/Roaming/Microsoft/Windows/PowerShell/PSReadLine/ConsoleHost_history.txt")) {
            TestRepo.write(home, f, "made up\n");
            String at = home.toString().replace('\\', '/') + "/" + f;
            check("private file: the read tool is refused ~/" + f, tool(repo, "Read", at).denied());
            check("private file: cat is refused ~/" + f, bash(repo, "cat " + mine(home) + "/" + f).denied() && bash(repo, "head -3 '" + at + "'").denied());
        }
        for (String f : List.of("/etc/shadow", "/etc/gshadow", "/etc/shadow-")) {
            check("private file: the read tool is refused " + f, tool(repo, "Read", f).denied());
            check("private file: cat is refused " + f, bash(repo, "cat " + f).denied() && bash(repo, "grep root " + f).denied());
        }
        TestRepo.write(repo, "rootfs/etc/shadow", "made up\n");
        check("private file: a project's own etc folder is no system file", tool(repo, "Read", repo + "/rootfs/etc/shadow").kind() == Decision.Kind.ALLOW);
        for (String c : List.of("cat rootfs/etc/shadow", "cat ~/.claude/settings.json", "cat ~/.claude/CLAUDE.md", "cat ~/.codex/config.toml", "ls ~/.claude", "cat ~/.bashrc", "cat /etc/hosts", "cat /etc/passwd",
                "grep -n history README.md", "git commit -m \"docs: how the shell history is kept\"")) {
            Decision d = bash(repo, c);
            check("private file: an ordinary read stays free: " + c + " " + d.reason(), d.kind() == Decision.Kind.ALLOW);
        }
    }

    // The commit hook reads the same list: a name of a project's own must stay a name of its own.
    private static void narrowNames(Path repo, Path home) throws IOException {
        String at = home.toString().replace('\\', '/');
        for (String f : List.of(".claude.json.backup.1700000000000", ".claude.json.corrupted.1700000000000", ".claude.json.tmp.12.ab12",
                ".claude.json.bak-2026-01-01", ".claude/backups/.claude.json.backup.1700000000000")) {
            TestRepo.write(home, f, "made up\n");
            check("private file: ~/" + f + " is refused", bash(repo, "cat " + mine(home) + "/" + f).denied() && tool(repo, "Read", at + "/" + f).denied());
        }
        for (String f : List.of(".claude.json.example", "src/sim/fish_history", "docs/claude.json")) {
            TestRepo.write(repo, f, "made up\n");
            check("private file: a project's " + f + " is read freely", bash(repo, "cat " + f).kind() == Decision.Kind.ALLOW && tool(repo, "Read", repo + "/" + f).kind() == Decision.Kind.ALLOW);
            String said = commitSays(repo, f);
            check("private file: and committed: " + f + " " + said, !said.contains("Credential file staged"));
        }
        check("private file: a copy of ~/.claude.json is not committed", commitSays(repo, ".claude.json").contains("Credential file staged: .claude.json"));
        check("private file: nor a login file of another folder", commitSays(repo, "keys/.credentials.json").contains("Credential file staged: keys/.credentials.json"));
    }

    // A shell takes its options from these, the one that runs a git hook too.
    private static void shellSettings(Path repo) throws IOException {
        for (String c : List.of("SHELLOPTS=xtrace git commit -m x", "env SHELLOPTS=xtrace git commit -m x", "export SHELLOPTS=xtrace",
                "export SHELLOPTS", "declare -x SHELLOPTS", "typeset -x BASHOPTS", "export BASHOPTS && git commit -m x", "BASHOPTS=extglob git push",
                "export {SHELLOPTS,X}", "declare -x {X,BASHOPTS}", "export SHELLOPT{S,}", "export {LD_PRELOAD,X}=/tmp/x.so", "export SHELLOPTS -n", "declare -x LD_{PRELOAD,X}=/tmp/x.so")) {
            check("shell setting: refused: " + c, bash(repo, c).denied());
        }
        for (String c : List.of("echo \"$SHELLOPTS\"", "set -o pipefail; ls", "shopt -s globstar; ls", "greet() { echo hi; }; export -f greet; ls", "git grep SHELLOPTS", "export -n SHELLOPTS", "export A={1,2}", "export {A,B}; ls")) {
            Decision d = bash(repo, c);
            check("shell setting: free: " + c + " " + d.reason(), d.kind() == Decision.Kind.ALLOW);
        }
    }

    // cd folder && cat name: a bare word that is a file in the folder the line went to names that file
    private static void bareNames(Path repo, Path home) throws IOException {
        for (String f : List.of("vault/id_rsa", "vault/notes", "image/etc/shadow")) TestRepo.write(home, f, "made up\n");
        String at = "'" + home.toString().replace('\\', '/');
        for (String c : List.of("cd " + at + "/vault' && cat id_rsa", "cd " + at + "/image/etc' && cat shadow", "(cd " + at + "/image/etc'; head shadow)")) {
            check("bare name: refused: " + c, bash(repo, c).denied());
        }
        // the shell may stand there from an earlier line, or the file may be in the project
        check("bare name: refused where the shell already stands", Hooks.decide("Bash", Map.of("command", "cat shadow"), home.resolve("image/etc")).denied());
        TestRepo.write(repo, "id_rsa", "made up\n");
        check("bare name: refused in the project's folder", bash(repo, "cat id_rsa").denied() && bash(repo, "cp id_rsa copy").denied());
        TestRepo.write(repo, "secrets", "made up\n");
        Files.createDirectory(repo.resolve("id_dsa"));
        for (String c : List.of("head -3 secrets", "base64 secrets", "tar czf x.tgz secrets", "grep TODO secrets", "grep -e made secrets", "grep -f secrets README.md",
                "grep 5432 secrets", "sort < secrets", "wc -l <secrets", "openssl base64 -in secrets", "sudo cat secrets", "while read -r l; do echo \"$l\"; done < secrets", "< secrets cat")) {
            check("bare name: refused where a program opens it: " + c, bash(repo, c).denied());
        }
        for (String c : List.of("git commit -m secrets", "make secrets", "npm run secrets", "kubectl get secrets", "docker build -t secrets .", "echo secrets id_rsa", "rm secrets",
                "grep secrets README.md", "grep -rn secrets docs", "grep -A 3 secrets README.md", "grep -e secrets README.md", "git log --grep secrets", "grep -m 5 secrets README.md", "grep --max-count 5 secrets README.md", "grep --context 3 secrets README.md", "sort -t secrets README.md", "rg -t ts secrets", "grep -rn x --exclude=secrets docs", "tar czf x.tgz --exclude secrets src", "find . -name secrets", "tail id_dsa")) {
            Decision d = bash(repo, c);
            check("bare name: free where nothing opens it: " + c + " " + d.reason(), !d.reason().contains("holds credentials"));
        }
        for (String f : List.of("id_rsa", "secrets", "id_dsa")) Files.delete(repo.resolve(f));
        for (String c : List.of("cd " + at + "/vault' && cat notes", "cd " + at + "/vault' && ls", "cd " + at + "/image' && echo id_rsa shadow", "cd src/sim && cat id_rsa",
                "echo id_rsa && ls", "git log --grep shadow")) {
            Decision d = bash(repo, c);
            check("bare name: free: " + c + " " + d.reason(), d.kind() == Decision.Kind.ALLOW);
        }
    }

    private static void linkedReads(Path repo, Path home) throws IOException {
        TestRepo.write(home, ".netrc", "made up\n");
        TestRepo.write(home, "plain.txt", "made up\n");
        TestRepo.link(repo, "notes", home.resolve(".netrc").toString());
        TestRepo.link(repo, "plain", home.resolve("plain.txt").toString());
        check("linked read: cat of a link to a credential file is refused, as the read tool is", bash(repo, "cat notes").denied() && tool(repo, "Read", repo + "/notes").denied());
        check("linked read: a link to another file is read freely", bash(repo, "cat plain").kind() == Decision.Kind.ALLOW);
    }

    private static void linkedWrites(Path repo, Path temp) throws IOException {
        String etc = File.separator + "etc";
        TestRepo.link(repo, "way-out", etc);
        TestRepo.link(repo, "out-file", etc + "/hosts");
        TestRepo.link(repo, "to-temp", temp.toString());
        TestRepo.link(repo, "src/sim/up", "../render");
        for (String c : List.of("echo x > way-out/f", "cat > way-out/f", "echo x >> out-file", "echo x > out-file", "echo x | tee way-out/f", "echo x | tee out-file", "touch way-out/f",
                "truncate -s 0 out-file", "cp README.md way-out/", "cp README.md way-out", "cp README.md out-file", "sort -o out-file README.md", "tar -cf way-out/x.tar src",
                "sed -i s/a/b/ way-out/hosts", "sed -i s/a/b/ way-out/host*", "perl -pi -e s/a/b/ way-out/hosts", "sed -i --follow-symlinks s/a/b/ out-file", "sed -i s/a/b/ /etc/hosts",
                "sed -i -e s/a/b/ /etc/hosts", "cd way-out && echo x > f",
                // the link is made by the same line
                "ln -s /etc q && echo x > q/x", "ln -s /etc q; echo x > q/x", "ln -s /etc/hosts q && echo x >> q", "ln -sfn /etc q && tee q/x < README.md",
                "ln -sf /etc/hosts q && cp README.md q", "cp -s /etc/hosts q && echo x > q", "ln -s /etc q && cd q && echo x > x", "ln -s -t . /etc && echo x > etc/x",
                "ln -s /etc && echo x > etc/x", "ln -s /etc q && sh -c 'echo x > q/x'", "cd e2e/pagoda && ln -s /etc q && echo x > q/x", "ln -s /etc q && echo x > q/x && echo a\\ b")) {
            Decision d = bash(repo, c);
            check("linked write: refused: " + c + " " + d.reason(), d.denied() && d.reason().contains("outside the repository"));
        }
        // the line takes the folder or the link away first, so what ln makes is that name itself
        Files.createDirectories(repo.resolve("dist"));
        for (String gone : List.of("rm -rf dist", "mv dist dist.old", "rmdir dist", "git rm -r dist", "rm -rf ./dist/")) {
            Decision d = bash(repo, gone + " && ln -s /etc dist && cp README.md dist/");
            check("linked write: refused after " + gone + " " + d.reason(), d.denied() && d.reason().contains("outside the repository"));
        }
        TestRepo.link(repo, "in-link", "docs");
        for (String gone : List.of("unlink in-link", "rm -f in-link")) {
            Decision d = bash(repo, gone + " && ln -s /etc in-link && cp README.md in-link/");
            check("linked write: refused after " + gone + " " + d.reason(), d.denied() && d.reason().contains("outside the repository"));
        }
        Files.delete(repo.resolve("in-link"));
        for (String c : List.of("ln -s /etc docs/ && echo x > docs/a.md", "echo x > docs/a.md && ln -s /etc docs/", "cp README.md docs/ && ln -s /etc docs/",
                "rm -f docs/old.md && ln -s /etc docs/ && echo x > docs/a.md", "mv README.md docs && ln -s /etc docs/ && echo x > docs/a.md",
                "rm -rf dist && mkdir dist && ln -s /etc dist/ && cp README.md dist/")) {
            Decision d = bash(repo, c);
            check("linked write: free: " + c + " " + d.reason(), d.kind() == Decision.Kind.ALLOW);
        }
        Files.delete(repo.resolve("dist"));
        check("linked write: the write tool is refused the same", tool(repo, "Write", repo + "/way-out/f").denied() && tool(repo, "Write", repo + "/out-file").denied());
        check("linked write: a file read over a link of the line is judged by where it leads", bash(repo, "ln -s /etc q && cat q/shadow").denied());
        for (String c : List.of("echo x > to-temp/f", "echo x > src/sim/up/a.ts", "ln -s /etc q", "ln -s /etc q && echo x > docs/a.md", "ln -s docs d && echo x > d/a.md",
                "ln -s " + temp + " t && echo x > t/f", "for i in 1 2; do ln -sfn /etc q; done", "ln -s /etc q && echo a\\ b", "rm out-file", "rm -f way-out",
                "cp README.md to-temp/", "mv docs/test-links/PAY-200.md out-file", "ln -sfn README.md out-file", "ln -sfn docs way-out",
                // sed -i and perl -i put a file in the place of a link to a file: nothing outside is written
                "sed -i s/a/b/ out-file", "sed -i s/a/b/ src/sim/clock.ts", "sed -i '' '/^x/d' src/sim/clock.ts", "echo x > /tmp/holes.f && sed -i s/a/b/ /tmp/holes.f",
                "sed -i s/a/b/ ../beside-the-project.txt", "sed -n 1p way-out/hosts",
                // the words of a redirect are no files that sed edits
                "sed -i s/a/b/ src/sim/clock.ts 2>/dev/null", "sed -i s/a/b/ src/sim/clock.ts 2> /dev/null", "sed -i s/a/b/ src/sim/clock.ts < /etc/hosts", "sed -i s/a/b/ /dev/null",
                // a pattern is read where the shell stands, not in a folder a subshell visited
                "(cd /etc; ls); sed -i s/a/b/ host*")) {
            Decision d = bash(repo, c);
            check("linked write: free: " + c + " " + d.reason(), d.kind() == Decision.Kind.ALLOW);
        }
        for (String f : List.of("way-out", "out-file", "to-temp", "src/sim/up", "notes", "plain")) Files.delete(repo.resolve(f));
    }

    // Lines that replace a link, or make a name again that they removed, write inside the project. The places outside are system
    // folders, so that the answers do not depend on where the project lies: beside a project in the temp folder everything is free.
    private static void namesReplaced(Path repo) throws IOException {
        String etc = File.separator + "etc", share = File.separator + "usr" + File.separator + "share";
        Files.createDirectories(repo.resolve("dist"));
        TestRepo.link(repo, "vendor-sib", share);
        TestRepo.link(repo, "LAST", etc + "/hosts");
        for (String c : List.of(
                // ln with a slash at the end can only make an entry of a folder that is there
                "rm -rf dist && npm run build && ln -s /etc dist/ && cp README.md dist/", "rm -rf dist && ln -s /etc dist/ && cp README.md dist/",
                "rm -rf build && cmake -B build && cmake --build build && ln -sf /etc/hosts build/ && touch build/.stamp",
                "rm -rf node_modules && npm ci && ln -s /etc node_modules/ && touch node_modules/.stamp",
                // the name is there again: made at or below it, or a program ran that may have made it
                "rm -rf dist && npm run build && ln -s /etc dist && cp README.md dist/", "rm -rf dist && mkdir -p dist/js && ln -s /etc dist && cp README.md dist/",
                "mv dist d2 && cp -r src dist && ln -s /etc dist && cp README.md dist/", "mv dist d2 && install -d dist && ln -s /etc dist && cp README.md dist/",
                "rm -rf dist && echo x > dist/a && ln -s /etc dist && cp README.md dist/", "rm -rf dist && tar -czf dist/a.tgz src && ln -s /etc dist && cp README.md dist/",
                // the line removes a link that leads out, and makes that name anew
                "rm vendor-sib && ln -s /etc vendor-sib", "rm LAST && ln -s README.md LAST", "mv vendor-sib old && cp -r src vendor-sib", "rm LAST && cp README.md LAST",
                "rm LAST && echo x > LAST", "rm LAST && tar -cf LAST src", "git rm -q vendor-sib && ln -s docs vendor-sib",
                // the line makes a link, takes it away and makes a folder of that name, each only when the one before it worked
                "ln -s /usr/share/zoneinfo q && ls q && rm q && mkdir q && echo x > q/f", "ln -s /etc q && mv q q2 && mkdir q && echo x > q/f",
                "rm -f q && ln -s /etc q && rm q && mkdir q && echo x > q/f && echo y >> q/f",
                // through a link of the line into the project, and past a link to a folder that -n takes as a file
                "ln -s docs q && mv README.md q", "ln -s /etc q && ln -sfn docs q",
                // exit, set, export and stat make nothing: the removed name is still free
                "rm vendor-sib || exit 1; ln -s docs vendor-sib && echo x > vendor-sib/a.md", "rm vendor-sib && set -e && ln -s docs vendor-sib && echo x > vendor-sib/a.md",
                "rm vendor-sib && export A=1 && ln -s docs vendor-sib && echo x > vendor-sib/a.md", "rm vendor-sib && stat docs && ln -s docs vendor-sib && echo x > vendor-sib/a.md")) {
            Decision d = bash(repo, c);
            check("name replaced: free: " + c + " " + d.reason(), d.kind() == Decision.Kind.ALLOW);
        }
        String own = String.valueOf(repo.getFileName());
        for (String c : List.of(
                // the name itself only: a path below it is still read over the old link
                "false && rm vendor-sib; echo x > vendor-sib/f", "rm vendor-sib && echo x > vendor-sib/f", "false && rm LAST; ln -s /etc/hosts q && echo x > q",
                "rm LAST && ln -s /etc/hosts LAST && echo x > LAST", "rm -f q && ln -s /etc/hosts q && echo x > q",
                // a target with a slash at the end goes into the folder the link leads to
                "ln -s /etc q && mv README.md q/", "ln -s /etc q && install README.md q/", "ln -s /etc q && ln -sf /tmp/holes.f q/",
                "ln -s /etc q && mv README.md q", "ln -s /etc q && install README.md q", "ln -s /etc q && ln -sf /tmp/holes.f q",
                // still removed: braces, a program that makes nothing, another name, git mv, and the entry ln makes where rm did not run
                "mv dist{,.old} && ln -s /etc dist && cp README.md dist/", "rm -rf dist && true && ln -s /etc dist && cp README.md dist/",
                "rm -rf dist && echo ok > docs/a.md && ln -s /etc dist && cp README.md dist/", "git mv docs docs2 && ln -s /etc docs && cp README.md docs/",
                "false && rm -rf docs; ln -s $PWD docs && echo x > docs/" + own + "/.agent/sdlc.yml",
                // the link may still be there when the write runs
                "ln -s /etc q; false && rm q; echo x > q/f", "ln -s /etc q && rm q || true && echo x > q/f", "ln -s /etc q && (rm q) && echo x > q/f",
                "ln -s /etc q && rm q & echo x > q/f", "ln -s /etc q && if true; then rm q; fi && echo x > q/f", "ln -s /etc q && true || mkdir q && echo x > q/f",
                "ln -s /etc q && ! mkdir q && echo x > q/f", "ln -s /etc q && mkdir -p q && echo x > q/f", "ln -s /etc q && rm q && mkdir q; echo x > q/f",
                "ln -s /etc q && rm q && (mkdir q) && echo x > q/f", "ln -s /etc q && rm q && mkdir q | cat && echo x > q/f",
                "ln -s /etc q && rm q && mkdir q && false || echo x > q/f", "ln -s /etc q && rm q && mkdir q && echo x > q/f; echo y > q/g",
                "ln -s /etc q && find . -name zz -exec mkdir q \\; && echo x > q/f", "ln -s /etc q && xargs -r mkdir q < /dev/null && echo x > q/f",
                "ln -s /etc q && echo $(mkdir q) && echo x > q/f", "ln -s /etc q && bash -c 'mkdir q; true' && echo x > q/f",
                "mkdir(){ :; }; ln -s /etc q && mkdir q && echo x > q/f", "rm -rf dist && stat src && ln -s /etc dist && cp README.md dist/",
                "rm -rf dist && export A=1 && ln -s /etc dist && cp README.md dist/")) {
            Decision d = bash(repo, c);
            check("name replaced: not free: " + c + " " + d.reason(), d.kind() != Decision.Kind.ALLOW && (d.denied() || c.startsWith("mkdir(")));
        }
        for (String f : List.of("vendor-sib", "LAST", "dist")) Files.delete(repo.resolve(f));
    }

    // bugs --build TEXT: the kit hands the text to sh -c, so the guard reads it as it reads that
    private static void buildCommand(Path repo) throws IOException {
        TestRepo.write(repo, "tools/sdlc.jar", "made up\n");
        TestRepo.commit(repo, "chore: a jar of the small start");
        String push = " --build 'git push --force origin HEAD'";
        for (String c : List.of("java .agent/Sdlc.java bugs" + push, ".agent/bin/sdlc bugs" + push, "sdlc bugs" + push, "sh .agent/bin/sdlc bugs HEAD" + push,
                "timeout 600 sdlc bugs --max 3" + push, "java -jar tools/sdlc.jar" + push, "java -jar /tmp/dl/sdlc-1.2.jar bugs" + push,
                "java -cp tools/sdlc.jar sdlc.cli.Start" + push, "sdlc bugs --build 'npm run build'" + push, "bash -c \"sdlc bugs" + push + "\"",
                "find . -maxdepth 0 -exec sdlc bugs" + push + " \\;", "sdlc bugs --build 'npm run build && cat .agent/local.env'", "sdlc bugs --build 'echo x > AGENTS.md'",
                // the class of the small start or of the kit, with dots or slashes, from any class path
                "java -cp classes sdlc.cli.Start" + push, "java -cp classes sdlc/cli/Start" + push, "java -cp out sdlc.Main bugs" + push, "java -cp out sdlc/Main bugs" + push,
                // the option or its text made by the shell
                "sdlc bugs {--build,'git push --force origin HEAD'}", "sdlc {bugs,--build,'git push --force origin HEAD'}", "sdlc bugs $F 'git push --force origin HEAD'",
                "sdlc bugs ${O:---build} 'git push --force origin HEAD'",
                // only holdout as the first word, and echo as the program, run no text: nothing else in front or behind frees one
                "sdlc bugs holdout" + push, "sdlc bugs sdlc holdout" + push, "sdlc --max 1 bugs" + push, "sdlc \"$H\" bugs" + push, "sdlc bugs --max 1 holdout" + push,
                "java -jar tools/sdlc.jar" + push + " holdout", "sdlc > holdout bugs" + push, "echo ok && sdlc bugs" + push, "echo $(sdlc bugs" + push + ")",
                "find . -maxdepth 0 -exec sdlc holdout status X-1 \\; -exec sdlc bugs" + push + " \\;",
                // the file of a redirect stands among the words, and is neither the command nor the program
                "sdlc <holdout bugs" + push, "sdlc 0<holdout bugs" + push, "sdlc <<<holdout bugs" + push, "<echo sdlc bugs" + push)) {
            Decision d = bash(repo, c);
            check("build command: refused: " + c + " " + d.reason(), d.denied());
        }
        for (String c : List.of("sdlc bugs --build 'curl https://example.com'", "sdlc bugs --build \"$THE_BUILD\"", "java -jar tools/sdlc.jar --build 'curl https://example.com'",
                "set -- --build 'git push --force origin HEAD'; sdlc bugs \"$@\"", "sdlc bugs \"${ARGS[@]}\"", "sdlc bugs $*", "sdlc bugs ${O:---build} x")) {
            Decision d = bash(repo, c);
            check("build command: asked: " + c + " " + d.reason(), d.kind() == Decision.Kind.ASK);
        }
        for (String c : List.of("java .agent/Sdlc.java bugs", "java .agent/Sdlc.java bugs --build 'npm run build'", "sdlc bugs --build './mvnw -q compile'",
                ".agent/bin/sdlc bugs HEAD~1 --max 3 --build 'npm run build'", "java -jar tools/sdlc.jar --build 'npm run build'", "java .agent/Sdlc.java holdout status PROJ-1 --build 42",
                "cmake --build build && java .agent/Sdlc.java bugs", "git commit -m \"docs: sdlc bugs --build never runs git push --force\"", "tsc --build packages/a",
                "sdlc holdout status PROJ-1 --build \"$BUILD_NUMBER\"", "java .agent/Sdlc.java holdout status PROJ-1 --build \"$BUILD_NUMBER\"",
                "echo sdlc bugs --build \"npm publish\"", "printf '%s\\n' sdlc bugs --build 'npm publish'", "sdlc bugs \"$SHA\" HEAD~2", "sdlc bugs $(git rev-parse HEAD)",
                "sdlc bugs --max \"$N\" --build 'npm run build'", "sdlc bugs --build 'cp -r public/{img,css} dist'",
                "ls .agent/bin/sdlc \"$@\"", "wc -l .agent/bin/sdlc \"$@\"", "grep -rn sdlc \"$DIR\" 'two words'")) {
            Decision d = bash(repo, c);
            check("build command: free: " + c + " " + d.reason(), d.kind() == Decision.Kind.ALLOW);
        }
        check("build command: the question for $@ gives its reason", bash(repo, "java .agent/Sdlc.java check \"$@\"").reason().startsWith("The guard cannot see what `$@` holds"));
        long start = System.nanoTime(); // half a minute before the word was taken part by part
        check("build command: a word full of ${ is judged in seconds", bash(repo, "sdlc bugs '" + "${".repeat(29_000) + "'").kind() == Decision.Kind.ALLOW
                && System.nanoTime() - start < 10_000_000_000L);
    }

    // The guard looks again where a folder went away under it (Folders.real); a link to nowhere fails every look, and is no folder of temp.
    private static void brokenInScratch(Path repo, Path pad) throws IOException {
        Files.createDirectories(pad);
        Files.createSymbolicLink(pad.resolve("broken"), Path.of(File.separator + "usr", "share", "sdlc-nowhere"));
        for (String c : List.of("rm -rf " + pad + "/broken/sub", "echo x > " + pad + "/broken/f", "sh " + pad + "/broken/run.sh")) {
            check("broken link in scratch: not free: " + c, bash(repo, c).kind() != Decision.Kind.ALLOW);
        }
        check("broken link in scratch: a folder that is not there is free", bash(repo, "rm -rf " + pad + "/missing/sub").kind() == Decision.Kind.ALLOW);
    }

    // LINK/..: the system follows the link first and goes up from the place it leads to, so does the guard.
    private static void climbingOverLinks(Path repo, Path temp) throws IOException {
        String etc = File.separator + "etc", ssl = etc + File.separator + "ssl";
        TestRepo.link(repo, "E", ssl);
        TestRepo.link(repo, "e2e/pagoda/in", "../../src/sim");
        TestRepo.link(repo, "H", ".claude/hooks");
        TestRepo.link(repo, "dangling", "E/../sdlc-new");
        TestRepo.link(repo, "around", "about");
        TestRepo.link(repo, "about", "around");
        TestRepo.link(repo, "IN", "src/sim/deep");
        TestRepo.link(repo, "T", temp.resolve("deep").toString());
        TestRepo.link(repo, "UL", File.separator + "usr" + File.separator + "lib");
        for (String c : List.of("echo x > E/../f", "cp README.md E/../f", "mv README.md E/../f", "echo x | tee E/../f", "touch E/../f", "install README.md E/../f",
                "cat <<EOF > E/../f\nx\nEOF", "sed -i s/a/b/ E/../hosts", "rm E/../f", "ln -sf README.md E/../f", "curl -o E/../f https://example.com/x", "F=E/../f; echo x > $F",
                "echo x > $PWD/E/../f", "echo x > " + repo + "/E/../f", "cd E && echo x > ../f", "cd -P E/.. && echo x > f", "ln -s " + ssl + " L && echo x > L/../f",
                "ln -s E/../f L && echo x > L", "echo x > dangling", "echo x > docs/../E/../f", "cd E/../ssl && echo x > f")) {
            Decision d = bash(repo, c);
            check("over a link: refused: " + c + " " + d.reason(), d.denied() && d.reason().contains(c.startsWith("rm ") ? "outside the project" : "outside the repository"));
        }
        // a pattern finds only what the disk holds, and a Mac has no /etc/shadow: the two patterns read a private file made here
        TestRepo.write(temp, "vault/etc/shadow", "made up\n");
        Files.createDirectories(temp.resolve("vault/etc/ssl"));
        TestRepo.link(repo, "EV", temp.resolve("vault/etc/ssl").toString());
        for (String c : List.of("cat E/../shadow", "cd E && cat ../shadow", "cat EV/../shad*", "cat EV*/../shadow", "cat " + repo + "/E/../shadow")) {
            check("over a link: the read is refused: " + c, bash(repo, c).denied());
        }
        for (String name : List.of("Read", "Grep")) {
            check("over a link: and by the " + name + " tool", Hooks.decide(name, name.equals("Read") ? Map.of("file_path", repo + "/E/../shadow") : Map.of("pattern", "root", "path", repo + "/E/../shadow"), repo).denied());
        }
        check("over a link: the write and edit tools are refused", tool(repo, "Write", repo + "/E/../f").denied() && Hooks.decide("Edit", Map.of("file_path", repo + "/E/../f", "old_string", "a", "new_string", "b"), repo).denied());
        // a guardrail file of the project, reached by the system's reading only, or by the text only
        check("over a link: a guardrail file the system reaches", bash(repo, "echo x > H/../settings.json").denied() && tool(repo, "Write", repo + "/H/../settings.json").denied());
        check("over a link: and one a tool reaches that goes by the words", tool(repo, "Write", repo + "/IN/../AGENTS.md").reason().contains("guardrail"));
        // the line puts a folder where the link was: the words are then what the system goes by
        // (deep enough that the place over the link stays inside and the place by the words is the root of the disk)
        int depth = repo.getNameCount();
        TestRepo.link(repo, "SW", "src/sim/" + "d/".repeat(depth) + "e");
        Decision swapped = bash(repo, "mv SW Q; mkdir SW; echo x > SW/" + "../".repeat(depth + 1) + "sdlc-elsewhere/.cfg/f");
        check("over a link: a link swapped for a folder: " + swapped.reason(), swapped.denied() && swapped.reason().contains("outside the repository"));
        // what runs: the words name a file of the project, or a committed one; the system opens another
        for (String c : List.of("CC=$PWD/T/../README.md make", "pytest E/../test_x.py", "mv UL Q; mkdir UL; UL/../cc", "make CC=$PWD/UL/../cc", "mv UL Q; mkdir UL; make CC=$PWD/UL/../cc",
                "JAVA_HOME=$PWD/UL/..; $JAVA_HOME/bin/java -version", "mv UL Q; mkdir UL; JAVA_HOME=$PWD/UL/..; $JAVA_HOME/bin/java -version", "make CC=$PWD/E/../cc",
                "JAVA_HOME=$PWD/E/.. mvn test")) {
            Decision d = bash(repo, c);
            check("over a link: a program from elsewhere: " + c + " " + d.reason(), d.kind() != Decision.Kind.ALLOW);
        }
        for (String c : List.of("echo x > e2e/pagoda/in/../render/a.ts", "cd E/.. && echo x > f", "cd E && cd .. && echo x > f", "cd E/.. && cat README.md", "echo x > nothing/here/../../f",
                "echo x > around/../f", "cat around/../README.md", "ln -s loop loop && echo x > loop/../f", "cd src/sim && echo x > ../../docs/a.md")) {
            Decision d = bash(repo, c);
            check("over a link: free: " + c + " " + d.reason(), d.kind() == Decision.Kind.ALLOW);
        }
        check("over a link: and for the write tool", tool(repo, "Write", repo + "/e2e/pagoda/in/../render/a.ts").kind() == Decision.Kind.ALLOW && tool(repo, "Write", repo + "/around/../docs/a.md").kind() == Decision.Kind.ALLOW);
        for (String f : List.of("E", "EV", "e2e/pagoda/in", "H", "dangling", "around", "about", "T", "UL", "IN", "SW")) Files.delete(repo.resolve(f));
    }

    // A disk that ignores letter case answers for .AGENT as for .agent: a link stands for such a disk where the disk keeps the two apart.
    private static void otherCase(Path repo) throws IOException {
        List<String> names = List.of("agents.md", "Agents.md", "claude.md", ".Claude/settings.json", ".github/Workflows/x.yml", "jenkinsfile", ".VSCODE/settings.json");
        boolean ignores = Files.exists(repo.resolve(".AGENT")); // macOS: the disk itself ignores letter case
        if (!ignores) {
            for (String f : names) {
                check("other letter case: on a disk that keeps it apart, " + f + " is another file", bash(repo, "echo x > " + f).kind() == Decision.Kind.ALLOW
                        && !tool(repo, "Write", repo + "/" + f).reason().contains("guardrail"));
            }
            TestRepo.link(repo, ".AGENT", ".agent");
        }
        for (String f : names) {
            check("other letter case: on a disk that ignores it, the shell is refused " + f, bash(repo, "echo x > " + f).denied());
            check("other letter case: and so is the write tool " + f, tool(repo, "Write", repo + "/" + f).reason().contains("guardrail"));
        }
        check("other letter case: drafts stay writable and other files stay as they are", bash(repo, "echo x > .SDLC/PAY-200/drafts/lld.md && echo x > docs/Agents-guide.md").kind() == Decision.Kind.ALLOW);
        if (!ignores) Files.delete(repo.resolve(".AGENT"));
    }

    // Where the disk ignores letter case, a private name is private in any case, for the shell, the tools and the commit.
    private static void privateCase(Path repo, Path home) throws IOException {
        List<String> names = List.of(".ENV", "keys/ID_RSA", ".Netrc", ".NPMRC", "config/Secrets/PROD.ENV");
        // a folder of this name is often a package or a page, not a store of secrets: it keeps its case
        List<String> folders = List.of("Config/Secrets/db.txt", "src/Secrets/Vault.java", "Secrets/README.md");
        String claude = home.toString().replace('\\', '/') + "/.CLAUDE.json";
        boolean ignores = Files.exists(repo.resolve(".AGENT"));
        if (!ignores) {
            for (String f : names) {
                check("private case: a disk that keeps case apart has " + f + " as another name", bash(repo, "cat " + f).kind() == Decision.Kind.ALLOW
                        && tool(repo, "Read", repo + "/" + f).kind() == Decision.Kind.ALLOW);
            }
            check("private case: and ~/.CLAUDE.json", bash(repo, "cat " + mine(home) + "/.CLAUDE.json").kind() == Decision.Kind.ALLOW && tool(repo, "Read", claude).kind() == Decision.Kind.ALLOW);
            check("private case: and in a commit", !commitSays(repo, ".ENV").contains("Credential file staged"));
            TestRepo.link(repo, ".AGENT", ".agent");
        }
        for (String f : names) {
            check("private case: ignoring case, the shell is refused " + f, bash(repo, "cat " + f).denied());
            check("private case: and the read and write tools " + f, tool(repo, "Read", repo + "/" + f).denied() && tool(repo, "Write", repo + "/" + f).denied());
            String said = commitSays(repo, f);
            check("private case: and the commit " + f + " " + said, said.contains("Credential file staged: " + f));
        }
        check("private case: and ~/.CLAUDE.json", bash(repo, "cat " + mine(home) + "/.CLAUDE.json").denied() && tool(repo, "Read", claude).denied());
        for (String key : List.of("path", "target", "id")) {
            check("private case: and a connector that is given keys/ID_RSA as " + key, Hooks.decide("mcp__files__read_file", Map.of(key, "keys/ID_RSA"), repo).denied());
        }
        for (String f : folders) {
            check("private case: a Secrets folder keeps its case: " + f, bash(repo, "cat " + f).kind() == Decision.Kind.ALLOW && tool(repo, "Read", repo + "/" + f).kind() == Decision.Kind.ALLOW
                    && bash(repo, "git add " + f).kind() == Decision.Kind.ALLOW && Hooks.decide("mcp__files__read_file", Map.of("target", f), repo).kind() != Decision.Kind.DENY);
            String said = commitSays(repo, f);
            check("private case: and in a commit: " + f + " " + said, !said.contains("Credential file staged"));
        }
        check("private case: an ordinary name stays free", bash(repo, "cat README.md && cat docs/Environment.md").kind() == Decision.Kind.ALLOW);
        check("private case: hidden test data is hidden in any case", bash(repo, "cat .SDLC/Hidden/answers.txt").denied() && tool(repo, "Read", repo + "/.SDLC/Hidden/answers.txt").denied());
        if (!ignores) Files.delete(repo.resolve(".AGENT"));
    }

    // what the commit hook says with the file staged; the file is taken away again
    private static String commitSays(Path repo, String file) throws IOException {
        boolean there = Files.exists(repo.resolve(file));
        if (!there) TestRepo.write(repo, file, "made up\n");
        TestRepo.git(repo, "add", "-f", "--", file);
        PrintStream out = System.out, err = System.err;
        ByteArrayOutputStream said = new ByteArrayOutputStream();
        try (PrintStream both = new PrintStream(said, true, StandardCharsets.UTF_8)) {
            System.setOut(both);
            System.setErr(both);
            Ctx.init(repo);
            GitHooks.run("pre-commit", new String[0], "");
        } finally {
            System.setOut(out);
            System.setErr(err);
            TestRepo.git(repo, "reset", "-q", "--", file);
            if (!there) Files.delete(repo.resolve(file));
        }
        return said.toString(StandardCharsets.UTF_8);
    }

    private static void writtenThenRun(Path repo) throws IOException {
        TestRepo.write(repo, "tools/p.sh", "echo ok\n");
        TestRepo.write(repo, "src/sim/p.sh", "echo ok\n");
        TestRepo.git(repo, "add", "tools/p.sh", "src/sim/p.sh");
        TestRepo.commitStaged(repo, "chore(PAY-201): scripts");
        for (String c : List.of("echo x > tools/p.sh; sh tools/p.sh", "echo x >> tools/p.sh && ./tools/p.sh", "cp README.md tools/p.sh && bash tools/p.sh",
                "sed -i s/ok/no/ tools/p.sh && sh tools/p.sh", "echo x | tee tools/p.sh; sh tools/p.sh", "sort -o tools/p.sh README.md && sh tools/p.sh",
                "echo x > tools/p.sh && sh -c 'sh tools/p.sh'", "echo x > tools/p.sh && timeout 5 sh tools/p.sh")) {
            Decision d = bash(repo, c);
            check("written then run: asks: " + c + " " + d.reason(), d.kind() == Decision.Kind.ASK && d.reason().contains("by this line"));
        }
        for (String c : List.of("sh tools/p.sh", "sh tools/p.sh > run.log", "sh tools/p.sh && echo x > tools/p.sh", "sh tools/p.sh; echo a\\ b; echo x > tools/p.sh",
                "for i in 1 2; do sh tools/p.sh; done; echo x > tools/p.sh", "echo x > src/sim/p.sh && sh src/sim/p.sh", "echo x > docs/a.md && sh tools/p.sh")) {
            Decision d = bash(repo, c);
            check("written then run: free: " + c + " " + d.reason(), d.kind() == Decision.Kind.ALLOW);
        }
    }

    // The files of paths.ask: the shell gets the question the write tool gets, and none where it gets none.
    private static void buildFiles(Path repo) throws IOException {
        same(repo, "tsconfig.json", Decision.Kind.ASK);
        same(repo, "vite.config.ts", Decision.Kind.ASK);
        same(repo, "src/sim/tsconfig.json", Decision.Kind.ASK);
        same(repo, "docs/notes.json", Decision.Kind.ALLOW);
        for (String c : List.of("echo x > tsconfig.json", "sed -i s/a/b/ vite.config.ts", "cp /tmp/x/vite.config.ts .", "echo x | tee eslint.config.js", "mv docs/a.md playwright.config.ts",
                "sort -o tsconfig.json README.md", "echo x | sponge eslint.config.js", "sed -i s/a/b/ tsconfig*.json", "cd e2e/pagoda && sed -i s/a/b/ ../../tsconfig*.json")) {
            Decision d = bash(repo, c);
            check("build file: asks: " + c + " " + d.reason(), d.kind() == Decision.Kind.ASK);
        }
        // the task names package.json, and a command that changes no text of a build file asks nothing
        for (String c : List.of("echo x > package.json", "chmod +x mvnw gradlew", "git checkout -- tsconfig.json", "rm -f package-lock.json", "cat tsconfig.json > /tmp/holes.copy",
                "cp tsconfig.json /tmp/holes.copy", "mv vite.config.ts docs/vite.config.old", "mkdir -p .mvn/wrapper", "sort tsconfig.json", "sed -i s/a/b/ src/sim/clock.ts < tsconfig.json",
                "sed -i s/a/b/ src/sim/clock.ts 2>/dev/null < vite.config.ts",
                "(cd src/sim; for f in *.ts; do sed -i s/a/b/ \"$f\"; done)", "cd src/sim && sed -i s/a/b/ *.ts")) {
            Decision d = bash(repo, c);
            check("build file: free: " + c + " " + d.reason(), d.kind() == Decision.Kind.ALLOW);
        }
        Files.writeString(repo.resolve(".agent/sdlc.yml"), "stack: java-maven\njira:\n  projectKeys: [PAY]\n");
        Ctx.init(repo);
        same(repo, "pom.xml", Decision.Kind.ASK);
        same(repo, "mvnw", Decision.Kind.ASK);
        same(repo, "docs/x/AGENTS.md", Decision.Kind.ALLOW);
    }

    private static void same(Path repo, String file, Decision.Kind kind) {
        Decision shell = bash(repo, "echo x > " + file), edit = tool(repo, "Write", repo + "/" + file);
        check("shell and write tool: " + file + " " + kind + ": " + shell.kind() + " " + shell.reason() + " / " + edit.kind() + " " + edit.reason(), shell.kind() == kind && edit.kind() == kind);
    }

    private static Decision bash(Path repo, String command) {
        return Hooks.decide("Bash", Map.of("command", command), repo);
    }

    private static Decision tool(Path repo, String name, String file) {
        return Hooks.decide(name, name.equals("Read") ? Map.of("file_path", file) : Map.of("file_path", file, "content", "x"), repo);
    }
}
