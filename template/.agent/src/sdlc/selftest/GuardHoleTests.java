package sdlc.selftest;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static sdlc.selftest.Asserts.check;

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
            if (File.separatorChar == '\\' || !TestRepo.linksMade(repo, "writes and reads over links")) return;
            linkedReads(repo, home);
            linkedWrites(repo, temp);
            otherCase(repo);
            writtenThenRun(repo);
            buildFiles(repo);
        });
    }

    private static void privateFiles(Path repo, Path home) throws IOException {
        for (String f : List.of(".claude/.credentials.json", ".claude.json", ".claude.json.backup", ".codex/auth.json", ".bash_history", ".zsh_history", ".zhistory",
                ".sh_history", ".local/share/fish/fish_history", "AppData/Roaming/Microsoft/Windows/PowerShell/PSReadLine/ConsoleHost_history.txt")) {
            TestRepo.write(home, f, "made up\n");
            String at = home.toString().replace('\\', '/') + "/" + f;
            check("private file: the read tool is refused ~/" + f, tool(repo, "Read", at).denied());
            check("private file: cat is refused ~/" + f, bash(repo, "cat ~/" + f).denied() && bash(repo, "head -3 '" + at + "'").denied());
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
