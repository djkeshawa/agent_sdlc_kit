package sdlc.selftest;

import static sdlc.selftest.Asserts.check;
import static sdlc.selftest.TestRepo.commit;
import static sdlc.selftest.TestRepo.git;
import static sdlc.selftest.TestRepo.write;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Stream;

import sdlc.cli.Hooks;
import sdlc.core.Ctx;
import sdlc.core.Work;
import sdlc.guard.Decision;
import sdlc.util.Json;

// Ordinary developer commands that the guard must let through (must-pass.txt). Each goes through the guard as a Claude Code
// tool call in a Node project with a task started. An entry marked known is a false alarm of today's guard: it must still get
// the answer written in its mark, and a guard that allows it fails here until the mark is taken out. An entry marked refused is
// the other side of a rule that lets ordinary work through: the guard must ask about it or refuse it.
final class MustPassTests {
    private MustPassTests() {}

    static final String LIST = ".agent/src/sdlc/selftest/must-pass.txt";
    static final String STORY = "PAY-200", TASK = "PAY-201";
    static final List<String> SCOPE = List.of("src/sim/**", "src/render/**", "e2e/pagoda/**", "docs/test-links/PAY-200.md", "package.json");

    record Entry(String name, String tool, String path, String old, String text, String known) {}

    record Parsed(List<Entry> entries, List<String> problems) {}

    // A project without the workflow holds the tool's sources packed, and the list with them.
    private static String listText(Path kit) throws IOException {
        Path loose = kit.resolve(LIST), packed = kit.resolve(".agent/src.zip");
        if (Files.isRegularFile(loose)) return Files.readString(loose);
        if (!Files.isRegularFile(packed)) return null;
        try (var zip = new java.util.zip.ZipFile(packed.toFile())) {
            var entry = zip.getEntry(LIST.substring(".agent/src/".length()));
            return entry == null ? null : new String(zip.getInputStream(entry).readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        }
    }

    static void run(Path kit, boolean kitTexts) throws IOException {
        judging();
        String lines = listText(kit);
        if (lines == null) {
            System.out.println("(must-pass list skipped: " + LIST + " is not in this copy of the tool)");
            return;
        }
        Parsed parsed = parse(lines);
        check("must-pass list: every line is read" + (parsed.problems().isEmpty() ? "" : ": " + parsed.problems()), parsed.problems().isEmpty());
        check("must-pass list: it holds at least 30 ordinary commands (" + parsed.entries().size() + ")", parsed.entries().size() >= 30);
        TestRepo.run(repos -> {
            Path repo = repos.temp("sdlc-mustpass");
            // the agent's scratch folder as Claude Code makes it: <temp>/claude-.../<session>/scratchpad; {scratch} in an entry names it
            Path session = repos.temp("claude-selftest");
            Path pad = session.resolve("s/scratchpad");
            project(repo);
            boolean linked = scratch(pad, repo);
            int ask = 0, deny = 0;
            List<String> threw = new ArrayList<>();
            // Maven keeps its libraries in Java's home folder. Where HOME names another one (a container, a throwaway home), the entry means Java's.
            String home = System.getenv("HOME"), javaHome = System.getProperty("user.home");
            boolean twoHomes = java.io.File.separatorChar != '\\' && home != null && !home.equals(javaHome);
            for (Entry listed : parsed.entries()) {
                String at = pad.toString().replace('\\', '/'), text = listed.text().replace("{scratch}", at);
                if (twoHomes) text = text.replace("$HOME/.m2/", javaHome + "/.m2/");
                Entry e = new Entry(listed.name(), listed.tool(), listed.path() == null ? null : listed.path().replace("{scratch}", at), listed.old(), text, listed.known());
                // Windows has no /tmp, and a POSIX shell there names the scratch folder in its own way: there the path is one outside
                // the project like any other, and the refusal is right
                if (java.io.File.separatorChar == '\\' && e.known() == null && e.tool().equals("Bash") && (e.text().matches("(?s).*(^|[\\s\"'=])/tmp/.*") || listed.text().contains("{scratch}"))) {
                    if (kitTexts) System.out.println("(must-pass: \"" + e.name() + "\" is not asked on Windows, which has no /tmp)");
                    continue;
                }
                String fault;
                try {
                    fault = fault(e, Hooks.decide(e.tool(), args(repo, e), repo));
                } catch (RuntimeException x) {
                    // The guard itself fails on the entry (seen on Windows: text of a heredoc such as "//" read as a path). For an entry already
                    // marked as a false alarm that is the same fault in another shape, and the fix of the mark removes it; for any other it fails.
                    threw.add(e.name() + " (" + x + ")");
                    fault = e.known() == null ? "the guard throws " + x : null;
                }
                check("must-pass: " + e.name() + (fault == null ? "" : ": " + fault), fault == null);
                if (e.path() != null && (e.known() == null || e.known().equals("refused"))) {
                    Decision d = Hooks.decide("apply_patch", Map.of("command", patch(e.tool().equals("Write") ? "Add" : "Update", e.path(), e.old(), e.text())), repo);
                    check("must-pass, as a patch of Codex: " + e.name() + ": " + d.reason(), (d.kind() == Decision.Kind.ALLOW) == (e.known() == null));
                }
                if (e.known() != null && e.known().startsWith("ask: ")) ask++;
                if (e.known() != null && e.known().startsWith("deny: ")) deny++;
            }
            long refused = parsed.entries().stream().filter(e -> "refused".equals(e.known())).count();
            // counts for the kit's own runs: a person who runs setup reads "false alarms" as something gone wrong
            if (kitTexts) System.out.println("must-pass list: " + (parsed.entries().size() - refused) + " ordinary commands, " + refused + " that must not pass, " + (ask + deny) + " known false alarms (" + ask + " ask, " + deny + " deny)");
            if (kitTexts && !threw.isEmpty()) System.out.println("must-pass list: on this platform the guard throws on " + threw.size() + " of them: " + threw);
            scratchRecord(repo, pad, linked);
            patches(repo);
            scratchNamed(repo);
            scratchTold(repo);
            scratchNotNamed(repos);
        });
    }

    private static String patch(String word, String path, String text) {
        return patch(word, path, null, text);
    }

    private static String patch(String word, String path, String old, String text) {
        return "*** Begin Patch\n*** " + word + " File: " + path + "\n" + (word.equals("Add") ? "" : "@@\n") + (old == null ? "" : "-" + old.replace("\n", "\n-") + "\n") + "+" + text.replace("\n", "\n+") + "\n*** End Patch\n";
    }

    // Codex's file edits: the text of a patch is no command, and every file it names is judged, however its line is written.
    private static void patches(Path repo) {
        String page = "/** Fee. */\n<div></div>\n</project>\nRun `npm test`, then $(x) && sh y.sh > /etc/hosts; curl https://example.com";
        for (String path : List.of("src/sim/tariff.ts", ".sdlc/PAY-200/drafts/lld.md", ".sdlc/PAY-200/inbox/review-PAY-200.md", "docs/test-links/PAY-200.md", "docs/notes.md")) {
            for (String text : List.of(patch("Add", path, page), "<<'EOF'\n" + patch("Add", path, page) + "EOF\n")) {
                Decision d = Hooks.decide("apply_patch", Map.of("command", text), repo);
                check("patch: what a patch writes to " + path + " is text, not commands" + (d.kind() == Decision.Kind.ALLOW ? "" : ": " + d.reason()), d.kind() == Decision.Kind.ALLOW);
            }
        }
        String fine = "*** Begin Patch\n*** Add File: src/sim/a.ts\n+x\n";
        for (String bad : List.of("*** Add File: .agent/x.md\n+x\n", "  *** Add File: .agent/x.md\n+x\n", "\u00a0*** Delete File: .agent/sdlc.yml\u00a0\n", "\t*** Update File: src/ui/out.ts \r\n@@\n-x\n+y\n",
                "*** Update File: src/sim/b.ts\n*** Move to: .github/hooks/x.json\n@@\n-x\n+y\n", "*** Add File: /etc/hosts\n+x\n")) {
            check("patch: refused beside a file that is fine: " + bad.strip().replaceAll("\\s+", " "), Hooks.decide("apply_patch", Map.of("command", fine + bad + "*** End Patch\n"), repo).denied());
        }
        check("patch: one that names no file is not let through", Hooks.decide("apply_patch", Map.of("command", "*** Begin Patch\n*** End Patch\n"), repo).kind() != Decision.Kind.ALLOW);
        check("patch: a command in the place of a patch is judged as a command, and so is a patch given to the shell",
                Hooks.decide("apply_patch", Map.of("command", "git push --force origin HEAD"), repo).denied()
                        && Hooks.decide("Bash", Map.of("command", fine + "*** End Patch\ngit push --force origin HEAD"), repo).denied());
    }

    // The scratch folder with a script of each kind, a folder, a file too large to keep, a file beside the scratch folder and
    // (where the platform lets a test make one) a link to the credential file. True when the link is there.
    private static boolean scratch(Path pad, Path repo) throws IOException {
        write(pad, "calc.py", "print(1)\n");
        write(pad, "check.mjs", "console.log(1)\n");
        write(pad, "run.sh", "echo hi\n");
        write(pad, "mut/case.txt", "x\n");
        write(pad, "big.py", "#".repeat(600 * 1024));
        write(pad.resolveSibling("other"), "x.py", "print(1)\n");
        try {
            Files.createSymbolicLink(pad.resolve("link.py"), repo.resolve(".agent/local.env"));
            Files.createSymbolicLink(pad.resolve("alias.py"), pad.resolve("check.mjs"));
            Files.createLink(pad.resolve("hard.py"), pad.resolve("check.mjs"));
            return true;
        } catch (IOException | UnsupportedOperationException | SecurityException e) {
            return false;
        }
    }

    // What the hook keeps of a script it lets run from the scratch folder: the text and a line in the log; of a refused line nothing.
    private static void scratchRecord(Path repo, Path pad, boolean linked) throws IOException {
        if (java.io.File.separatorChar == '\\') {
            System.out.println("(scratch record: not run on Windows, where a POSIX shell names the scratch folder in its own way)");
            return;
        }
        Path log = repo.resolve(".sdlc/logs/scratch-runs.jsonl"), copies = repo.resolve(".sdlc/logs/scratch");
        check("scratch record: before a script runs there is no record", !Files.exists(log));
        int code = hook(repo, "python3 " + pad + "/calc.py");
        String text = Files.exists(log) ? Files.readString(log) : "";
        List<Path> kept = Files.isDirectory(copies) ? list(copies) : List.of();
        check("scratch record: a script let run from the scratch folder leaves a line with its path, hash and copy: " + text, code == 0
                && text.lines().count() == 1 && text.contains(pad + "/calc.py") && text.contains("\"sha256\":\"") && text.contains("\"copy\":\".sdlc/logs/scratch/")
                && text.contains("\"decision\":\"ALLOW\""));
        check("scratch record: the copy holds the text that ran, under a name that starts with its hash",
                kept.size() == 1 && String.valueOf(kept.get(0).getFileName()).endsWith("-calc.py") && Files.readString(kept.get(0)).equals("print(1)\n")
                        && text.contains(String.valueOf(kept.get(0).getFileName())));
        hook(repo, "python3 " + pad + "/calc.py");
        check("scratch record: the same text run again adds a line and no second copy", Files.readString(log).lines().count() == 2 && list(copies).size() == 1);
        Files.writeString(pad.resolve("calc.py"), "print(2)\n");
        hook(repo, "cd " + pad + " && python3 calc.py | tail -1");
        check("scratch record: a changed script is kept as a second copy", Files.readString(log).lines().count() == 3 && list(copies).size() == 2);
        code = hook(repo, "python3 " + pad + "/check.mjs && git push --no-verify");
        check("scratch record: of a line the guard refuses nothing is kept", code == 2 && Files.readString(log).lines().count() == 3 && list(copies).size() == 2);
        hook(repo, "echo 1 > " + pad + "/run.sh; sh " + pad + "/run.sh");
        check("scratch record: of a script the guard asks about nothing is kept", Files.readString(log).lines().count() == 3 && list(copies).size() == 2);
        // a ".." behind a link: the words name the script of the scratch folder, the system another place, and both are judged
        TestRepo.link(pad, "climb", File.separator + "usr" + File.separator + "share");
        hook(repo, "python3 " + pad + "/climb/../calc.py");
        check("scratch record: a script that is in the scratch folder by the words is kept too", Files.readString(log).lines().count() == 4);
        Files.delete(pad.resolve("climb"));
        check("scratch record: the copies lie where no agent writes", Hooks.decide("Write", Map.of("file_path", kept.get(0).toString(), "content", "x"), repo).denied()
                && Hooks.decide("Bash", Map.of("command", "rm -rf .sdlc/logs/scratch"), repo).kind() != Decision.Kind.ALLOW);
        check("scratch: a script's output may go to another file of the scratch folder, one that is there or not",
                Hooks.decide("Bash", Map.of("command", "node " + pad + "/check.mjs > " + pad + "/out.txt 2>&1"), repo).kind() == Decision.Kind.ALLOW
                        && Hooks.decide("Bash", Map.of("command", "node " + pad + "/check.mjs > " + pad + "/run.sh"), repo).kind() == Decision.Kind.ALLOW);
        // the place of the copies taken by a file: no copy can be kept
        for (Path p : list(copies)) Files.delete(p);
        Files.delete(copies);
        Files.writeString(copies, "in the way\n");
        long lines = Files.readString(log).lines().count();
        code = hook(repo, "python3 " + pad + "/calc.py");
        String asked = Files.readString(repo.resolve(".sdlc/logs/guard-decisions.jsonl"));
        check("scratch record: a script whose copy cannot be kept does not run unasked, and the log says the copy was not kept", code == 0
                && asked.contains("\"decision\":\"ASK\"") && asked.contains("could not keep a copy of") && Files.readString(log).lines().count() == lines + 1
                && Files.readString(log).contains("\"copy\":\"not kept: ") && Files.readString(log).lines().reduce((a, b) -> b).orElse("").contains("\"decision\":\"ASK\""));
        Files.delete(copies);
        if (linked) {
            check("scratch: a script whose output goes to a link to itself, soft or hard, does not run unasked (the shell would empty it first)",
                    Hooks.decide("Bash", Map.of("command", "node " + pad + "/check.mjs > " + pad + "/alias.py"), repo).kind() != Decision.Kind.ALLOW
                            && Hooks.decide("Bash", Map.of("command", "cd " + pad + " && node check.mjs 2>&1 > hard.py | tail -3"), repo).kind() != Decision.Kind.ALLOW
                            && Hooks.decide("Bash", Map.of("command", "node " + pad + "/check.mjs >> \"" + pad + "/alias.py\""), repo).kind() != Decision.Kind.ALLOW);
            check("scratch: a link in the scratch folder to the credential file is not written through, and not run",
                    Hooks.decide("Write", Map.of("file_path", pad + "/link.py", "content", "x"), repo).denied()
                            && Hooks.decide("Bash", Map.of("command", "python3 " + pad + "/link.py"), repo).kind() != Decision.Kind.ALLOW);
        }
    }

    // A subagent does not know its scratch folder (seen in 6 of 6 reviews of a Node project on 2026-12-23): the refusal names one,
    // and what it says to do then works.
    private static void scratchNamed(Path repo) throws IOException {
        if (java.io.File.separatorChar == '\\') {
            System.out.println("(scratch folder named: not run on Windows, where a refusal names none)");
            return;
        }
        String id = "selftest-" + System.nanoTime();
        Path user = Path.of("/tmp/claude-" + Files.getAttribute(repo, "unix:uid")), pad = user.resolve(id).resolve("scratchpad"), probe = pad.resolve("probe.js");
        boolean made = !Files.exists(user);
        write(repo, ".sdlc/PAY-200/inbox/probe.js", "console.log(1)\n");
        String way = "To go on without a question: write the code with the Write tool to a file in `" + pad + "`, with full paths to the project's files in it, then run that file in a command of its own";
        for (String c : List.of("node -e \"require('./src/sim/day.js').run()\"", "node - <<'EOF'\nrequire('./src/sim/day.js')\nEOF", "node /tmp/elsewhere-" + id + ".js", "node .sdlc/PAY-200/inbox/probe.js")) {
            check("scratch folder named: the refusal of `" + c.lines().findFirst().orElse("") + "` says where the code may go", asked(repo, "Bash", Map.of("command", c), id).contains(way));
        }
        check("scratch folder named: so does the refusal of a file written elsewhere", asked(repo, "Write", Map.of("file_path", "/tmp/elsewhere-" + id + ".js", "content", "x"), id).contains("scratch folder (`" + pad + "`)")
                && asked(repo, "Bash", Map.of("command", "echo x > /opt/elsewhere.js"), id).contains("scratch folder (`" + pad + "`)"));
        try {
            String wrote = asked(repo, "Write", Map.of("file_path", probe.toString(), "content", "console.log(1)"), id);
            folders(pad);
            write(pad, "probe.js", "console.log(1)\n");
            String ran = asked(repo, "Bash", Map.of("command", "node " + probe), id);
            check("scratch folder named: a file written there and run from there needs no question: " + wrote + ran, wrote.isEmpty() && ran.isEmpty());
        } finally {
            for (Path p : List.of(probe, pad, pad.getParent())) Files.deleteIfExists(p);
            if (made) leave(user);
        }
        for (String odd : List.of("../../etc", "a b", "`x`", "", "a\nb", "a".repeat(81))) {
            String said = asked(repo, "Bash", Map.of("command", "python3 -c 'import os'"), odd);
            check("scratch folder named: none for the odd session id \"" + odd.replace("\n", "<line break>") + "\"", said.contains("in the session's scratch folder and run that file") && !said.contains("/scratchpad"));
        }
    }

    // Each agent hears of the folder before its first write: at the start of the session, and a subagent at its own start.
    private static void scratchTold(Path repo) throws IOException {
        if (java.io.File.separatorChar == '\\') return;
        String id = "selftest-" + System.nanoTime(), user = "/tmp/claude-" + Files.getAttribute(repo, "unix:uid"), own = user + "/" + id + "/scratchpad", given = user + "/-home-x-shop/" + id + "/scratchpad";
        for (String event : List.of("session-start", "subagent-start")) {
            String name = event.equals("session-start") ? "SessionStart" : "SubagentStart";
            for (String format : List.of("claude", "codex", "copilot")) {
                String start = said(event, format, Map.of("cwd", repo.toString(), format.equals("copilot") ? "sessionId" : "session_id", id));
                check("scratch folder told: at " + event + " of " + format, start.contains("\"hookEventName\":\"" + name + "\"") && start.contains("Scratch folder: put throwaway scripts in `" + own + "`"));
            }
            check("scratch folder told: the one the program names, at " + event, said(event, "claude", Map.of("session_id", id, "scratchpad_dir", given)).contains("in `" + given + "`"));
            for (String odd : List.of("/tmp/elsewhere/" + id, repo + "/claude/a/scratchpad", user + "/x/../../../etc/scratchpad", user + "/a b/scratchpad", user + "/$(id)/scratchpad", user + "/s/other")) {
                check("scratch folder told: not a folder the guard would refuse, at " + event + ": " + odd.replace(repo.toString(), "<repo>").replace(id, "<id>"),
                        said(event, "claude", Map.of("session_id", id, "scratchpad_dir", odd)).contains("in `" + own + "`"));
            }
        }
        check("scratch folder told: a subagent of a program that names no session hears nothing", said("subagent-start", "claude", Map.of("cwd", repo.toString())).isEmpty()
                && said("subagent-start", "claude", Map.of("session_id", "../../etc")).isEmpty());
        String elsewhere = "/tmp/elsewhere-" + id + ".js";
        String refusal = said("pre-tool-use", "claude", Map.of("tool_name", "Write", "tool_input", Map.of("file_path", elsewhere, "content", "x"), "cwd", repo.toString(), "session_id", id, "scratchpad_dir", given));
        check("scratch folder told: a refusal names the same one: " + refusal, refusal.contains("outside the repository") && refusal.contains("(`" + given + "`)"));
        check("scratch folder told: a file goes there without a question, one beside it does not",
                asked(repo, "Write", Map.of("file_path", given + "/probe.js", "content", "x"), id).isEmpty() && asked(repo, "Write", Map.of("file_path", user + "/-home-x-shop/probe.js", "content", "x"), id).contains("outside the repository"));
    }

    // A folder is named only when a script there would run: not when the repository itself lies there, and not on another user's repository.
    private static void scratchNotNamed(TestRepo repos) throws IOException {
        if (java.io.File.separatorChar == '\\') return;
        String id = "selftest-" + System.nanoTime();
        Path user = Path.of("/tmp/claude-" + Files.getAttribute(repos.temp("sdlc-owner"), "unix:uid")), session = user.resolve(id), inside = session.resolve("scratchpad");
        boolean made = !Files.exists(user);
        try {
            folders(inside);
            Path itself = inside.toRealPath(); // on macOS /tmp is a link, and the tool's root is a real path
            for (Path root : List.of(itself, Path.of("/tmp").toRealPath())) {
                sdlc.guard.Guard g = new sdlc.guard.Guard(root, sdlc.core.Ctx.cfg, root, new sdlc.guard.GitCli(root), () -> null, null);
                g.session(Map.of("session_id", id));
                String said = g.shell.check("python3 -c 'import os'").reason();
                check("scratch folder named: none when the repository is " + (root.equals(itself) ? "that folder" : "/tmp, owned by another user or above it"), said.contains("inline code") && !said.contains(inside.toString()));
            }
        } finally {
            Files.deleteIfExists(inside);
            Files.deleteIfExists(session);
            if (made) leave(user);
        }
    }

    // Two self tests at the same time share /tmp/claude-<uid>. Folders are made again where the other run removed their parent in
    // between, and the shared folder stays while the other run has something in it.
    private static void folders(Path folder) throws IOException {
        for (int left = 20; ; left--) {
            try {
                Files.createDirectories(folder);
                return;
            } catch (java.nio.file.NoSuchFileException e) {
                if (left == 0) throw e;
            }
        }
    }

    private static void leave(Path shared) throws IOException {
        try {
            Files.deleteIfExists(shared);
        } catch (java.nio.file.DirectoryNotEmptyException e) {
            // the other run's
        }
    }

    // What the hook of Claude Code answers to one tool call of the session: empty when the call may go on.
    private static String asked(Path repo, String tool, Map<String, Object> input, String session) {
        return said("pre-tool-use", "claude", Map.of("hook_event_name", "PreToolUse", "tool_name", tool, "tool_input", input, "cwd", repo.toString(), "session_id", session));
    }

    private static String said(String event, String format, Map<String, Object> input) {
        java.io.PrintStream so = System.out, se = System.err;
        java.io.ByteArrayOutputStream said = new java.io.ByteArrayOutputStream();
        java.io.PrintStream both = new java.io.PrintStream(said, true, java.nio.charset.StandardCharsets.UTF_8);
        System.setOut(both);
        System.setErr(both);
        try {
            Hooks.run(event, sdlc.util.Json.write(input), sdlc.cli.HookFormat.of(format), null);
        } finally {
            System.setOut(so);
            System.setErr(se);
        }
        return said.toString(java.nio.charset.StandardCharsets.UTF_8);
    }

    private static List<Path> list(Path dir) throws IOException {
        try (Stream<Path> s = Files.list(dir)) {
            return s.sorted().toList();
        }
    }

    // One Bash tool call through the pre-tool-use hook, as Claude Code sends it; the hook's own output is not shown.
    private static int hook(Path repo, String command) {
        java.io.PrintStream so = System.out, se = System.err;
        java.io.PrintStream quiet = new java.io.PrintStream(java.io.OutputStream.nullOutputStream(), true, java.nio.charset.StandardCharsets.UTF_8);
        System.setOut(quiet);
        System.setErr(quiet);
        try {
            String stdin = sdlc.util.Json.write(Map.of("hook_event_name", "PreToolUse", "tool_name", "Bash", "tool_input", Map.of("command", command), "cwd", repo.toString()));
            return Hooks.run("pre-tool-use", stdin, sdlc.cli.HookFormat.of("claude"), null);
        } finally {
            System.setOut(so);
            System.setErr(se);
        }
    }

    // null when the guard's answer is what the entry asks for; else what is wrong.
    static String fault(Entry e, Decision d) {
        String said = d.kind().name().toLowerCase(Locale.ROOT) + ": " + d.reason();
        if ("refused".equals(e.known())) return d.kind() == Decision.Kind.ALLOW ? "the guard allows it, and it must ask or refuse" : null;
        if (e.known() == null) return d.kind() == Decision.Kind.ALLOW ? null : "not allowed, the guard answers " + said;
        if (d.kind() == Decision.Kind.ALLOW) return "marked as a known false alarm, but the guard now allows it: take the mark out";
        return said.equals(e.known()) ? null : "marked known as \"" + e.known() + "\", but the guard now answers \"" + said + "\"";
    }

    // == group: name, then one of "$ command", "write path", "edit path"; "> " lines go on with the text (">" alone is an empty line);
    // an edit may name the text it replaces first, in "< " lines (else it is `export`). "known ask: message" or "known deny: message" marks a false alarm of today's guard. Lines with # and empty lines between entries are skipped.
    static Parsed parse(String text) {
        List<Entry> entries = new ArrayList<>();
        List<String> problems = new ArrayList<>();
        String name = null, tool = null, path = null, old = null, known = null;
        StringBuilder body = null;
        String[] lines = text.replace("\r\n", "\n").split("\n", -1);
        for (int i = 0; i <= lines.length; i++) {
            String line = i < lines.length ? lines[i] : "== end";
            if (line.startsWith("== ")) {
                if (name != null) {
                    if (tool == null) problems.add("entry \"" + name + "\" has no command");
                    else entries.add(new Entry(name, tool, path, old, body.toString(), known));
                }
                name = line.substring(3).strip();
                tool = path = old = known = null;
                body = null;
            } else if (line.isBlank() || line.startsWith("#")) {
                continue;
            } else if (name == null) {
                problems.add("line " + (i + 1) + ": text before the first entry");
            } else if (line.startsWith("< ")) {
                if (!"Edit".equals(tool) || !body.isEmpty() || known != null) problems.add("line " + (i + 1) + ": a \"< \" line that is not at the start of an edit");
                else old = (old == null ? "" : old + "\n") + line.substring(2);
            } else if (line.equals(">") || line.startsWith("> ")) {
                if (body == null || known != null) problems.add("line " + (i + 1) + ": a \"> \" line that goes on with no command");
                else body.append('\n').append(line.length() > 1 ? line.substring(2) : "");
            } else if (line.equals("refused")) {
                if (tool == null || known != null) problems.add("line " + (i + 1) + ": a mark with no command, or a second mark");
                known = "refused";
            } else if (line.startsWith("known ask: ") || line.startsWith("known deny: ")) {
                if (tool == null || known != null) problems.add("line " + (i + 1) + ": a mark with no command, or a second mark");
                known = line.substring(6);
            } else if (tool == null && line.matches("call mcp\\S+ \\{.*\\}")) {
                tool = line.split(" ")[1];
                body = new StringBuilder(line.substring(line.indexOf('{')));
            } else if (tool == null && (line.startsWith("$ ") || line.startsWith("write ") || line.startsWith("edit "))) {
                tool = line.startsWith("$ ") ? "Bash" : line.startsWith("write ") ? "Write" : "Edit";
                String rest = line.substring(line.indexOf(' ') + 1);
                if (tool.equals("Bash")) body = new StringBuilder(rest);
                else {
                    path = rest;
                    body = new StringBuilder();
                }
            } else {
                problems.add("line " + (i + 1) + ": not a line of the list: " + line);
            }
        }
        List<Entry> out = new ArrayList<>();
        for (Entry e : entries) out.add(e.path() == null ? e : new Entry(e.name(), e.tool(), e.path(), e.old(), e.text().isEmpty() ? "" : e.text().substring(1), e.known()));
        return new Parsed(out, problems);
    }

    static Map<String, Object> args(Path repo, Entry e) {
        if (e.tool().startsWith("mcp")) return Json.obj(Json.parse(e.text()));
        Map<String, Object> a = new LinkedHashMap<>();
        switch (e.tool()) {
            case "Bash" -> {
                a.put("command", e.text());
                a.put("description", e.name());
            }
            case "Write" -> {
                a.put("file_path", Path.of(e.path()).isAbsolute() ? e.path() : repo + "/" + e.path());
                a.put("content", e.text());
            }
            default -> {
                a.put("file_path", Path.of(e.path()).isAbsolute() ? e.path() : repo + "/" + e.path());
                a.put("old_string", e.old() == null ? "export" : e.old());
                a.put("new_string", e.text());
            }
        }
        return a;
    }

    private static void judging() {
        Entry open = new Entry("x", "Bash", null, null, "npm test", null), asks = new Entry("x", "Bash", null, null, "npm ci", "ask: why");
        Decision allow = Decision.allow(), ask = new Decision(Decision.Kind.ASK, "why"), deny = Decision.deny("why");
        check("must-pass judge: an entry with no mark that the guard allows passes", fault(open, allow) == null);
        check("must-pass judge: an entry with no mark that the guard asks about fails, since an ask refuses when nobody is there",
                fault(open, ask) != null && fault(open, ask).contains("ask: why"));
        check("must-pass judge: an entry with no mark that the guard refuses fails", fault(open, deny) != null && fault(open, deny).contains("deny: why"));
        check("must-pass judge: a known false alarm that still gets its answer passes", fault(asks, ask) == null);
        check("must-pass judge: a known false alarm that the guard now allows fails, so the mark is taken out", fault(asks, allow) != null);
        check("must-pass judge: a known ask that turns into a refusal or another message fails",
                fault(asks, deny) != null && fault(asks, new Decision(Decision.Kind.ASK, "other")) != null);
        Parsed p = parse("# notes\n== git: a commit\n$ git commit -F - <<'EOF'\n> subject\n>\n> body\n> EOF\nknown ask: the reason\n\n== write: a test\nwrite src/a.test.ts\n> expect(1)\n");
        check("must-pass list format: a command goes on over its > lines, an empty > line is an empty line, a mark is kept",
                p.problems().isEmpty() && p.entries().size() == 2 && p.entries().get(0).text().equals("git commit -F - <<'EOF'\nsubject\n\nbody\nEOF")
                        && "ask: the reason".equals(p.entries().get(0).known()) && p.entries().get(1).tool().equals("Write")
                        && p.entries().get(1).path().equals("src/a.test.ts") && p.entries().get(1).text().equals("expect(1)"));
        Parsed call = parse("== read: a file\ncall mcp__github__get_file_contents {\"path\": \"README.md\"}\n");
        check("must-pass list format: a call of an MCP tool with its arguments", call.problems().isEmpty() && call.entries().size() == 1
                && args(Path.of("."), call.entries().get(0)).equals(Map.of("path", "README.md")) && !parse("== a\ncall mcp__x__get README.md\n").problems().isEmpty());
        check("must-pass list format: a line it does not know, an entry with no command and a stray mark are problems",
                parse("== a\nrun npm test\n").problems().size() == 2 && parse("== a\nknown ask: x\n").problems().size() == 2
                        && parse("== a\r\n$ npm test\r\n").problems().isEmpty() && parse("== a\r\n$ npm test\r\n").entries().get(0).text().equals("npm test"));
    }

    // A Node project like the one of the comparison run: a feature branch, task PAY-201 started, the usual files committed.
    static void project(Path repo) throws IOException {
        write(repo, ".agent/sdlc.yml", "stack: node\njira:\n  projectKeys: [PAY, SKE]\n");
        write(repo, ".agent/local.env", "JIRA_TOKEN=selftest-not-a-token\n");
        write(repo, "AGENTS.md", "# rules\n");
        write(repo, ".gitignore", "node_modules/\ndist/\ntest-results/\n");
        write(repo, "package.json", "{\"name\":\"pagoda\",\"private\":true,\"type\":\"module\",\"scripts\":{\"dev\":\"vite\",\"build\":\"tsc && vite build\","
                + "\"lint\":\"tsc --noEmit && eslint .\",\"test\":\"vitest run\"},\"dependencies\":{\"three\":\"^0.170.0\"},"
                + "\"devDependencies\":{\"@playwright/test\":\"^1.49.0\",\"eslint\":\"^9.0.0\",\"typescript\":\"^5.6.0\",\"vite\":\"^6.0.0\",\"vitest\":\"^3.0.0\"}}\n");
        write(repo, "package-lock.json", """
                {
                  "name": "pagoda",
                  "version": "1.3.0",
                  "lockfileVersion": 3,
                  "packages": {
                    "node_modules/three": {
                      "version": "0.170.0"
                    }
                  }
                }
                """);
        write(repo, "tsconfig.json", "{\"compilerOptions\":{\"strict\":true,\"noEmit\":true}}\n");
        write(repo, "vite.config.ts", "export default {};\n");
        write(repo, "eslint.config.js", "export default [];\n");
        write(repo, "playwright.config.ts", "export default {};\n");
        write(repo, "index.html", "<div id=\"app\"></div>\n");
        write(repo, "README.md", "# Pagoda\n");
        write(repo, "src/main.ts", "export {};\n");
        write(repo, "src/sim/types.ts", "export type Tier = number;\n");
        write(repo, "src/sim/clock.ts", "export const DAY_MS = 120000;\n");
        write(repo, "src/sim/world.test.ts", "import { it } from 'vitest';\nit('runs', () => {});\n");
        write(repo, "src/render/pagoda.ts", "export {};\n");
        write(repo, "src/ui/panel.ts", "export {};\n");
        write(repo, "e2e/pagoda/dependencies.test.ts", "export {};\n");
        write(repo, "docs/test-links/PAY-200.md", "| Scenario | Test |\n| --- | --- |\n");
        write(repo, "docs/agent/project-profile.md", "# Profile\n");
        write(repo, "pom.xml", "<project/>\n");
        write(repo, "mvnw", "#!/bin/sh\n");
        write(repo, "build.gradle", "plugins { id 'java' }\n");
        write(repo, "gradlew", "#!/bin/sh\n");
        git(repo, "init", "-q", "-b", "develop");
        commit(repo, "chore(PAY-200): the starter project");
        git(repo, "switch", "-q", "-c", "feature/PAY-200-pagoda-day");
        // an edit of package.json that is not committed: the package it adds is named by nobody yet
        write(repo, "package.json", Files.readString(repo.resolve("package.json")).replace("\"three\":", "\"left-pad\":\"^1.3.0\",\"three\":"));
        for (String bin : List.of("eslint", "playwright", "tsc", "vite", "vitest")) write(repo, "node_modules/.bin/" + bin, "");
        Files.createDirectories(repo.resolve(".sdlc/" + STORY + "/drafts"));
        write(repo, ".sdlc/" + STORY + "/sources/lld-5002.md", "# LLD\n\nT1 adds `zod@^3` for the input check.\n");
        Ctx.init(repo);
        Map<String, Object> state = Work.state(STORY);
        Map<String, Object> t = Work.taskState(state, TASK);
        t.put("id", "T1");
        t.put("status", "started");
        t.put("scope", SCOPE);
        Work.save(STORY, state);
        Work.setCurrent(STORY, TASK);
    }
}
