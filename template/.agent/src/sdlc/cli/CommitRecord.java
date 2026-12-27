package sdlc.cli;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

import sdlc.core.AgentRun;
import sdlc.core.Ctx;
import sdlc.core.Git;
import sdlc.core.Store;
import sdlc.util.Digests;
import sdlc.util.Glob;
import sdlc.util.Json;
import sdlc.util.Proc;
import sdlc.util.SafeOut;
import sdlc.workflow.Checks;
import sdlc.workflow.Verify;

/**
 * The record of a commit that a coding agent makes (audit.commitRecord): trailers of the commit message that this program writes at the
 * commit-msg hook, never the model. Only counts, names of the program and the model, and ids of files: no text of a prompt, of a command
 * or of a file, no name of a person, no path, no session id. What is not known is written as not known.
 */
public final class CommitRecord {
    private CommitRecord() {}

    // the lines of a message that would read as the record's; the list leaves a team's own Audit- trailers alone
    private static final Pattern OWN = Pattern.compile("(?i)(?:[^\n]*\r)?[ \t]*Audit-(Version|Tree|Agent|Run|Verify|Checks|Rules)[ \t]*:");
    private static final Pattern TRAILER = Pattern.compile("[A-Za-z0-9][A-Za-z0-9-]*[ \t]*:([ \t].*)?|[ \t]+\\S.*|\\(cherry picked from commit [0-9a-f]+\\)");
    private static final Pattern SHA = Pattern.compile("[0-9a-f]{40}|[0-9a-f]{64}");

    /** What the programs that run an agent set in its terminals (AgentRun.MARKERS), by the name of the program. */
    private static final Map<String, List<String>> PROGRAMS = Map.of("claude-code", List.of("CLAUDECODE", "CLAUDE_CODE_ENTRYPOINT"),
            "codex", List.of("CODEX_THREAD_ID", "CODEX_SANDBOX", "CODEX_CLI"), "copilot", List.of("COPILOT_AGENT", "COPILOT_CLI", "GITHUB_COPILOT_CLI_MODE"),
            "gemini-cli", List.of("GEMINI_CLI"), "cursor", List.of("CURSOR_AGENT"));

    public static boolean on() {
        return Ctx.cfg.bool("audit.commitRecord", false);
    }

    /**
     * At each call the guard judges: keeps where the session's transcript is and each call it refused or asked about, in the git folder,
     * which the agent's tools cannot write. Nothing here may stop or change the guard.
     */
    static void seen(Map<String, Object> input, String decision) {
        try {
            if (!on()) return;
            String id = Objects.toString(input.getOrDefault("session_id", input.get("sessionId")), "");
            Path file = id.isEmpty() ? null : file(id);
            if (file == null) return;
            StringBuilder add = new StringBuilder();
            if (!Files.exists(file, LinkOption.NOFOLLOW_LINKS)) {
                add.append(Json.write(Store.map("transcript", input.get("transcript_path") instanceof String t && t.endsWith(".jsonl") ? t : ""))).append('\n');
            }
            if (!decision.equals("ALLOW")) add.append(Json.write(Store.map("decision", decision))).append('\n');
            if (add.length() == 0) return;
            sdlc.util.Fs.makeParent(file);
            Files.writeString(file, add, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException | RuntimeException | Error e) {
            // the guard goes on; the commit then says not known
        }
    }

    private static String sessionName(String id) {
        return Digests.sha256(id).substring(0, 8);
    }

    // .git/sdlc/audit of the repository, also from a linked worktree, whose .git is a file
    private static Path file(String session) throws IOException {
        Path dot = Ctx.root.resolve(".git"), git = dot;
        if (Files.isRegularFile(dot)) {
            String text = Files.readString(dot).strip();
            if (!text.startsWith("gitdir:")) return null;
            git = Ctx.root.resolve(text.substring("gitdir:".length()).strip());
            Path common = git.resolve("commondir");
            if (Files.isRegularFile(common)) git = git.resolve(Files.readString(common).strip()).normalize();
        }
        return Files.isDirectory(git) ? git.resolve("sdlc").resolve("audit").resolve(sessionName(session)) : null;
    }

    /** The commit-msg hook: the record of an agent's commit goes into the message, in place of any such lines it holds. */
    static void write(Path message) {
        try {
            if (!on()) return;
            List<String> marked = programs();
            if (marked.isEmpty()) return; // a person's own commit
            String before = new String(Files.readAllBytes(message), StandardCharsets.ISO_8859_1); // every byte stays as it is
            boolean edited = !":".equals(AgentRun.env("GIT_EDITOR"));
            String comment = edited ? commentMark() : "#";
            List<String> git = gitCommand();
            if (isEmpty(before, edited, comment) && !git.contains("--allow-empty-message") || edited && templateUntouched(before, comment)) return;
            String after = place(before, record(marked, amend(git)), edited, comment);
            Files.write(message, after.getBytes(StandardCharsets.ISO_8859_1));
        } catch (IOException | RuntimeException | StackOverflowError | OutOfMemoryError e) {
            System.out.println("[sdlc commit-msg] WARNING the audit record was not written: " + SafeOut.oneLine(e.toString()));
        }
    }

    private static List<String> programs() {
        List<String> out = new ArrayList<>(PROGRAMS.keySet().stream().filter(p -> PROGRAMS.get(p).stream().anyMatch(m -> AgentRun.env(m) != null)).sorted().toList());
        if (out.isEmpty() && AgentRun.marker() != null) out.add("");
        return out;
    }

    private static List<String> record(List<String> marked, Boolean amend) throws IOException {
        String program = marked.size() == 1 ? marked.get(0) : "";
        String id = program.equals("claude-code") ? AgentRun.env("CLAUDE_CODE_SESSION_ID") : program.equals("codex") ? AgentRun.env("CODEX_THREAD_ID") : null;
        Seen seen = guardSaw(id);
        Transcript.Facts facts = seen != null && program.equals("claude-code") && !seen.transcript().isEmpty() ? Transcript.read(seen.transcript()) : Transcript.UNKNOWN;
        String refused = seen == null ? "guard refusals and questions not known" : "guard refused " + seen.refused() + ", asked a person " + seen.asked();
        String tree = tree();
        List<String> out = new ArrayList<>();
        out.add("Audit-Version: 1");
        out.add("Audit-Tree: " + (tree.isEmpty() ? "not known" : tree));
        out.add("Audit-Agent: " + (program.isEmpty() ? "program not known" : program) + (facts.version() == null ? ", version not known" : " " + facts.version())
                + "; model " + (facts.models().isEmpty() ? "not known" : String.join(", ", facts.models().subList(0, Math.min(6, facts.models().size()))))
                + "; session " + (id == null || id.isEmpty() ? "not known" : sessionName(id)));
        out.add("Audit-Run: " + (facts.commands() < 0 ? "commands not known" : facts.commands() + " commands") + "; " + refused);
        out.add("Audit-Verify: " + verify());
        out.add("Audit-Checks: " + checks(amend));
        out.add("Audit-Rules: " + rules(tree.length() == 64));
        return out;
    }

    private record Seen(String transcript, int refused, int asked) {}

    // What the guard noted of the session; null where it saw none, or the note cannot be read.
    private static Seen guardSaw(String id) {
        try {
            Path file = id == null || id.isEmpty() ? null : file(id);
            if (file == null || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || Files.size(file) > 1 << 20) return null;
            String transcript = "";
            int refused = 0, asked = 0;
            for (String line : Files.readAllLines(file)) {
                Map<String, Object> entry = Json.obj(Json.parse(line));
                if (entry.get("transcript") instanceof String t) transcript = t;
                Object decision = entry.get("decision");
                if ("ASK".equals(decision)) asked++;
                else if (decision != null) refused++; // DENY, and UNANSWERED: a question nobody could answer reached the agent as a refusal
            }
            return new Seen(transcript, refused, asked);
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    private static String tree() {
        Proc p = Proc.run(Ctx.root, "git", "write-tree");
        String id = p.out().strip();
        return p.ok() && SHA.matcher(id).matches() ? id : "";
    }

    // Whether verify ran on exactly the files the index holds: its print of them is the print of the index.
    private static String verify() {
        Map<String, Object> passed = Verify.last(), failed = Verify.lastFailed();
        if (passed.isEmpty() && failed.isEmpty()) return "not run on the files of this commit"; // and no need to read the index
        String print = Verify.indexFingerprint();
        if (print.isEmpty()) return "not known";
        boolean pass = print.equals(passed.get("fingerprint")), fail = print.equals(failed.get("fingerprint"));
        if (pass && fail) pass = !(fail = String.valueOf(failed.get("at")).compareTo(String.valueOf(passed.get("at"))) > 0);
        return (pass ? "passed" : fail ? "failed" : "not run") + " on the files of this commit";
    }

    // What this commit changes against its first parent.
    private static String checks(Boolean amend) {
        if (amend == null) return "not known";
        try {
            String parent = amend ? "HEAD^" : "HEAD";
            if (!Git.refExists(parent)) parent = Proc.runWithInput(Ctx.root, "", 30, "git", "hash-object", "-t", "tree", "--stdin").out().strip(); // the empty tree
            List<String> files = Git.namesOrFail("diff", "--cached", "--name-only", "-z", "--no-renames", parent);
            Map<String, List<String>> added = Git.addedLines(Git.patch("--cached", parent));
            long waived = added.values().stream().flatMap(List::stream).filter(l -> l.contains("guard:allow-secret")).count();
            return "tests switched off " + Checks.disabledTests(added).size() + "; secret checks waived " + waived
                    + "; guardrail files changed " + files.stream().filter(Glob.matching(Ctx.cfg.list("paths.protected"))).count();
        } catch (RuntimeException e) {
            return "not known";
        }
    }

    // The files of rules as git names their contents (so git rev-parse <commit>:.agent/sdlc.yml compares), and the kit that ran.
    private static String rules(boolean sha256) {
        String kit = Store.read(Ctx.root.resolve(".agent/kit.version")).get("version") instanceof String v && v.matches("[A-Za-z0-9._+-]{1,40}") ? v : "not known";
        String code = "not known";
        try {
            String stamp = Files.readString(Ctx.root.resolve(".agent/.build/.stamp")).strip();
            if (SHA.matcher(stamp).matches()) code = stamp.substring(0, 12);
        } catch (IOException e) {
            // run from somewhere else
        }
        return "sdlc.yml " + blob(".agent/sdlc.yml", sha256) + "; org.yml " + blob(".agent/org.yml", sha256) + "; kit code " + code + "; kit version " + kit;
    }

    private static String blob(String file, boolean sha256) {
        Path path = Ctx.root.resolve(file);
        if (!Files.exists(path)) return "none";
        try {
            byte[] content = Files.readString(path, StandardCharsets.ISO_8859_1).replace("\r\n", "\n").getBytes(StandardCharsets.ISO_8859_1);
            MessageDigest digest = MessageDigest.getInstance(sha256 ? "SHA-256" : "SHA-1");
            digest.update(("blob " + content.length + "\0").getBytes(StandardCharsets.US_ASCII));
            return HexFormat.of().formatHex(digest.digest(content)).substring(0, 10);
        } catch (IOException | NoSuchAlgorithmException e) {
            return "not known";
        }
    }

    // The words of the git command that runs this hook; empty where the system does not tell them (Windows).
    private static List<String> gitCommand() {
        for (ProcessHandle h = ProcessHandle.current().parent().orElse(null); h != null; h = h.parent().orElse(null)) {
            ProcessHandle.Info info = h.info();
            if (info.command().map(c -> c.replace('\\', '/').matches("(.*/)?git(\\.exe)?")).orElse(false)) return info.arguments().map(List::of).orElse(List.of());
        }
        return List.of();
    }

    // Whether this commit takes the place of HEAD; null where that cannot be told. git says --amend; where its words are not told, an
    // amend keeps HEAD's author date, but so does a commit made in the same second as HEAD.
    private static Boolean amend(List<String> git) {
        if (git.contains("commit")) return git.stream().anyMatch(w -> w.startsWith("--am"));
        String date = AgentRun.env("GIT_AUTHOR_DATE");
        if (date == null || date.isEmpty()) return false;
        Proc head = Proc.run(Ctx.root, "git", "log", "-1", "--format=%ad", "--date=raw", "HEAD");
        if (!head.ok() || !head.out().strip().equals(date.replaceFirst("^@", ""))) return false;
        return System.currentTimeMillis() / 1000 - Long.parseLong(head.out().strip().split(" ")[0]) > 5 ? true : null;
    }

    private static String commentMark() {
        String mark = Proc.run(Ctx.root, "git", "config", "core.commentChar").out().strip();
        return mark.length() == 1 ? mark : "#";
    }

    // git ends a commit whose message is only its template; with trailers it would not.
    private static boolean templateUntouched(String message, String comment) throws IOException {
        String template = Proc.run(Ctx.root, "git", "config", "--path", "commit.template").out().strip();
        if (template.isEmpty()) return false;
        Path file = Ctx.root.resolve(template);
        return Files.isRegularFile(file) && text(message, comment).equals(text(Files.readString(file, StandardCharsets.ISO_8859_1), comment));
    }

    private static String text(String message, String comment) {
        StringBuilder out = new StringBuilder();
        for (String line : message.split("\n")) {
            if (scissors(line, comment)) break;
            if (!line.startsWith(comment) && !line.isBlank()) out.append(line.stripTrailing()).append('\n');
        }
        return out.toString();
    }

    private static boolean scissors(String line, String comment) {
        return line.stripTrailing().equals(comment + " ------------------------ >8 ------------------------");
    }

    // Nothing that git would keep as a message: an empty commit stays refused.
    private static boolean isEmpty(String message, boolean edited, String comment) {
        for (String line : message.split("\n")) {
            if (edited && scissors(line, comment)) break;
            if (!line.isBlank() && !(edited && line.startsWith(comment)) && !line.startsWith("Signed-off-by:") && !OWN.matcher(line).lookingAt()) return false;
        }
        return true;
    }

    /** The message with the record as its last trailers, and with no other line that reads as part of one. */
    public static String place(String message, List<String> record, boolean edited, String comment) {
        String eol = message.contains("\r\n") ? "\r\n" : "\n";
        List<String> lines = own(message);
        int cut = lines.size();
        if (edited) {
            for (int i = 0; i < lines.size(); i++) if (scissors(lines.get(i), comment)) {
                cut = i;
                break;
            }
        }
        while (cut > 0 && (lines.get(cut - 1).isBlank() || edited && lines.get(cut - 1).startsWith(comment))) cut--;
        StringBuilder out = new StringBuilder();
        lines.subList(0, cut).forEach(out::append);
        if (out.length() > 0 && out.charAt(out.length() - 1) != '\n') out.append(eol);
        if (!trailersAtEnd(lines.subList(0, cut))) out.append(eol);
        for (String line : record) out.append(line).append(eol);
        if (cut < lines.size()) {
            int rest = cut;
            while (rest < lines.size() && lines.get(rest).isBlank()) rest++;
            if (rest < lines.size()) out.append(eol);
            lines.subList(rest, lines.size()).forEach(out::append);
        }
        return out.toString();
    }

    // The lines of the message, each with its end, without those that pose as the record; the subject stays.
    private static List<String> own(String message) {
        List<String> out = new ArrayList<>();
        boolean subject = false;
        int deeper = -1;
        for (int start = 0, end; start < message.length(); start = end) {
            end = message.indexOf('\n', start) < 0 ? message.length() : message.indexOf('\n', start) + 1;
            String line = message.substring(start, end);
            if (deeper >= 0 && !line.isBlank() && indent(line) > deeper) continue; // the value of a removed line, folded onto more lines
            deeper = -1;
            if (subject && OWN.matcher(line).lookingAt()) {
                deeper = indent(line);
                continue;
            }
            subject |= !line.isBlank() && !line.startsWith("#");
            out.add(line);
        }
        return out;
    }

    private static int indent(String line) {
        int i = 0;
        while (i < line.length() && (line.charAt(i) == ' ' || line.charAt(i) == '\t')) i++;
        return i;
    }

    // Whether the last paragraph, not the subject, is trailers already, so the record joins them.
    private static boolean trailersAtEnd(List<String> lines) {
        int start = lines.size();
        while (start > 0 && !lines.get(start - 1).isBlank()) start--;
        if (start == 0 || start == lines.size() || lines.subList(0, start).stream().allMatch(String::isBlank)) return false;
        Set<String> paragraph = new LinkedHashSet<>(lines.subList(start, lines.size()));
        return !Character.isWhitespace(lines.get(start).charAt(0)) && paragraph.stream().allMatch(l -> TRAILER.matcher(l.stripTrailing()).matches());
    }
}
