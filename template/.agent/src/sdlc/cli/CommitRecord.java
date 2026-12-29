package sdlc.cli;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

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
 * commit-msg hook, never the model. Only counts, names of the program and the model, ids of files and kinds of question from a fixed
 * list: no text of a prompt, of a command or of a file, no name of a person, no path, no session id. What is not known is written as not known.
 */
public final class CommitRecord {
    private CommitRecord() {}

    private static final List<String> NAMES = List.of("Version", "Tree", "Agent", "Run", "Verify", "Checks", "Rules");
    // a line that a reader could take for one of the record's; after git's cut line only one that is not indented, as a diff there is
    private static final Pattern OWN = Pattern.compile("(?i)[\\s\\p{Z}\uFEFF\u200B]*Audit-(" + String.join("|", NAMES) + ")[\\s\\p{Z}\u200B]*:"),
            OWN_AT_START = Pattern.compile("(?i)Audit-(" + String.join("|", NAMES) + ")[\\s\\p{Z}\u200B]*:");
    private static final Pattern BREAK = Pattern.compile("[\\n\\r\\u000B\\f\\u0085\\u2028\\u2029]");
    private static final Pattern TRAILER = Pattern.compile("[A-Za-z0-9][A-Za-z0-9-]*[ \t]*:([ \t].*)?|[ \t]+\\S.*|\\(cherry picked from commit [0-9a-f]+\\)");
    private static final Pattern SHA = Pattern.compile("[0-9a-f]{40}|[0-9a-f]{64}");
    private static final Pattern CALL = Pattern.compile("[A-Za-z0-9_-]{1,100}");
    // the encodings that keep ASCII as it is: in another one a clone reads other lines than the hook looked at
    private static final Pattern ASCII_KEPT = Pattern.compile("(?i)utf-?8|us-ascii|iso-?8859-[0-9]{1,2}|windows-125[0-9]");
    // a release or a commit of the kit: kit.version may hold any word, or the path the kit was copied from
    private static final Pattern KIT = Pattern.compile("(v?[0-9]{1,4}(\\.[0-9]{1,6}){1,3}(-rc\\.?[0-9]{1,3})?(-[0-9]{1,6}-g[0-9a-f]{4,40})?|[0-9a-f]{7,40})(-dirty)?");
    private static final List<String> VALUED = List.of("--message", "--file", "--reuse-message", "--reedit-message", "--template", "--author", "--date",
            "--cleanup", "--fixup", "--squash", "--trailer", "--pathspec-from-file");

    /** What the programs that run an agent set in its terminals (AgentRun.MARKERS), by the name of the program. */
    private static final Map<String, List<String>> PROGRAMS = Map.of("claude-code", List.of("CLAUDECODE", "CLAUDE_CODE_ENTRYPOINT"),
            "codex", List.of("CODEX_THREAD_ID", "CODEX_SANDBOX", "CODEX_CLI"), "copilot", List.of("COPILOT_AGENT", "COPILOT_CLI", "GITHUB_COPILOT_CLI_MODE"),
            "gemini-cli", List.of("GEMINI_CLI"), "cursor", List.of("CURSOR_AGENT"));

    public static boolean on() {
        return Ctx.cfg.bool("audit.commitRecord", false);
    }

    /**
     * At each call the guard judges: keeps where the session's transcript is and each call it refused or asked about (of the latter its id
     * and the kind of the question), in the git folder,
     * which the agent's tools cannot write. Nothing here may stop or change the guard.
     */
    static void seen(Map<String, Object> input, String decision, String reason) {
        try {
            if (!on()) return;
            String id = Objects.toString(input.getOrDefault("session_id", input.get("sessionId")), "");
            Path file = id.isEmpty() ? null : file(id);
            if (file == null) return;
            StringBuilder add = new StringBuilder();
            if (!Files.exists(file, LinkOption.NOFOLLOW_LINKS)) {
                add.append(Json.write(Store.map("transcript", input.get("transcript_path") instanceof String t && t.endsWith(".jsonl") ? t : ""))).append('\n');
            }
            if (decision.equals("ASK")) {
                String call = input.get("tool_use_id") instanceof String c && CALL.matcher(c).matches() ? c : "";
                add.append(Json.write(Store.map("decision", decision, "call", call, "kind", kind(reason)))).append('\n');
            } else if (!decision.equals("ALLOW")) add.append(Json.write(Store.map("decision", decision))).append('\n');
            if (add.length() == 0) return;
            sdlc.util.Fs.makeParent(file);
            Files.writeString(file, add, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException | RuntimeException | Error e) {
            // the guard goes on; the commit then says not known
        }
    }

    // What a question of the guard was about, by words of its reason. Only these names reach a message: never a word of a command or a path.
    private static final String[][] ASKED = {{"build file", "changes the build, dependencies"}, {"branch change", "renames or resets a branch"},
            {"recursive delete", "recursive delete of"}, {"discard work", "discards uncommitted", "throws away", "drops stashed", "deletes untracked", "`git clean`"},
            {"network", "talks to the network", "network traffic through"}, {"inline code", "runs inline code"}, {"unreviewed code", "nobody has reviewed", "keep a copy of"},
            {"install", "installs Python", "downloads and runs a package"}, {"outside file", "outside the repository"},
            {"remote", "pushes to the remote", "git remote", "sends commits", "closes a pull request", "changes gh settings"}, {"MCP action", "MCP action"},
            {"infrastructure", "shared infrastructure"}};
    static final List<String> KINDS = Stream.concat(Arrays.stream(ASKED).map(k -> k[0]), Stream.of("other")).toList();

    private static String kind(String reason) {
        for (String[] k : ASKED) if (Arrays.stream(k).skip(1).anyMatch(reason::contains)) return k[0];
        return "other";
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

    /** The commit-msg hook: puts the record of an agent's commit into the message, or returns why that commit is refused. */
    static List<String> write(Path message) {
        if (!on()) return List.of();
        List<String> marked = programs();
        if (marked.isEmpty()) return List.of(); // a person's own commit
        String encoding = Proc.run(Ctx.root, "git", "config", "i18n.commitEncoding").out().strip();
        if (!encoding.isEmpty() && !ASCII_KEPT.matcher(encoding).matches()) {
            return List.of("an agent's commit needs i18n.commitEncoding unset or UTF-8, US-ASCII, ISO-8859-x or windows-125x, not " + SafeOut.oneLine(encoding) + ".");
        }
        Words words = words(gitCommand());
        String comment, rest;
        boolean old;
        try {
            comment = commentMark();
            List<String> lines = lines(new String(Files.readAllBytes(message), StandardCharsets.ISO_8859_1)); // every byte stays as it is
            old = removeRecords(lines, comment);
            rest = String.join("", lines);
            String name = lookalike(new String(rest.getBytes(StandardCharsets.ISO_8859_1), StandardCharsets.UTF_8), comment);
            if (name != null) return List.of("the message has a line that reads as part of the audit record (Audit-" + name + "); only the kit writes those, so take it out.");
            // git refuses these itself, but not once the record stands in them
            if (content(rest, comment).isEmpty()) return List.of("the commit has no message: an agent's commit needs one that is more than comments.");
            if (content(rest, comment).equals(template(words, comment))) return List.of("the message is the commit template as it was: write one.");
        } catch (IOException | RuntimeException | StackOverflowError | OutOfMemoryError e) {
            return List.of("the message could not be read for the audit record: " + SafeOut.oneLine(e.toString()));
        }
        try {
            List<String> record = record(marked, amend(words));
            byte[] after = place(rest, record, !":".equals(AgentRun.env("GIT_EDITOR")), comment).getBytes(StandardCharsets.ISO_8859_1);
            if (!readable(after, record)) return List.of("git would not read the audit record in this message: simplify the message's end, or core.commentChar.");
            replace(message, after);
        } catch (IOException | RuntimeException | StackOverflowError | OutOfMemoryError e) {
            // without an older record in it the message says nothing untrue
            if (old) return List.of("the older audit record in this message could not be replaced: " + SafeOut.oneLine(e.toString()));
            System.out.println("[sdlc commit-msg] WARNING the audit record was not written: " + SafeOut.oneLine(e.toString()));
        }
        return List.of();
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
        Transcript.Facts facts = seen != null && program.equals("claude-code") && !seen.transcript().isEmpty()
                ? Transcript.read(seen.transcript(), seen.asked().stream().map(Ask::call).filter(c -> !c.isEmpty()).toList()) : Transcript.UNKNOWN;
        String refused = seen == null ? "guard refusals and questions not known" : "guard refused " + seen.refused() + ", " + asked(seen.asked(), facts.ran());
        String tree = tree();
        List<String> out = new ArrayList<>();
        out.add("Audit-Version: 1");
        out.add("Audit-Tree: " + (tree.isEmpty() ? "not known" : tree));
        out.add("Audit-Agent: " + (program.isEmpty() ? "program not known" : program) + (facts.version() == null ? ", version not known" : " " + facts.version())
                + "; model " + (facts.models().isEmpty() ? "not known" : String.join(", ", facts.models().subList(0, Math.min(6, facts.models().size()))))
                + "; session " + (id == null || id.isEmpty() ? "not known" : sessionName(id)));
        out.add("Audit-Run: " + (facts.commands() < 0 ? "commands not known" : facts.commands() + " commands") + "; " + refused);
        out.add("Audit-Verify: " + verify(tree));
        out.add("Audit-Checks: " + checks(amend));
        out.add("Audit-Rules: " + rules(tree.length() == 64));
        return out;
    }

    private record Seen(String transcript, int refused, List<Ask> asked) {}

    private record Ask(String call, String kind) {}

    // How each call that needed a yes ended is in the transcript: it ran, or it was turned down, by a person or with nobody there.
    private static String asked(List<Ask> asked, Map<String, Boolean> ran) {
        if (asked.isEmpty()) return "asked a person 0";
        String allowed = asked.stream().allMatch(a -> ran.containsKey(a.call())) ? "" + asked.stream().filter(a -> ran.get(a.call())).count() : "not known";
        return "asked " + asked.size() + " (" + asked.stream().map(Ask::kind).distinct().collect(Collectors.joining(", ")) + "), allowed " + allowed;
    }

    // What the guard noted of the session; null where it saw none, or the note cannot be read.
    private static Seen guardSaw(String id) {
        try {
            Path file = id == null || id.isEmpty() ? null : file(id);
            if (file == null || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || Files.size(file) > 1 << 20) return null;
            String transcript = "";
            int refused = 0;
            List<Ask> asked = new ArrayList<>();
            for (String line : Files.readAllLines(file)) {
                Map<String, Object> entry = Json.obj(Json.parse(line));
                if (entry.get("transcript") instanceof String t) transcript = t;
                Object decision = entry.get("decision");
                if ("ASK".equals(decision)) {
                    String kind = Objects.toString(entry.get("kind"), "other");
                    asked.add(new Ask(Objects.toString(entry.get("call"), ""), KINDS.contains(kind) ? kind : "other"));
                }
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

    // Only a run of verify on exactly the tree of this commit says that it passed or failed on these files (Verify.workTree).
    private static String verify(String tree) {
        Map<String, Object> passed = Verify.last(), failed = Verify.lastFailed();
        if (passed.isEmpty() && failed.isEmpty()) return "not run";
        Map<String, Object> latest = failed.isEmpty() || !passed.isEmpty() && at(passed).isAfter(at(failed)) ? passed : failed;
        boolean pass = !tree.isEmpty() && tree.equals(passed.get("tree")), fail = !tree.isEmpty() && tree.equals(failed.get("tree"));
        if (pass && fail) fail = !(pass = latest == passed);
        if (pass || fail) return (pass ? "passed" : "failed") + " on the files of this commit";
        if (tree.isEmpty() || !(latest.get("tree") instanceof String seen) || seen.isEmpty()) return "not known";
        // a pass holds where only documents came after it, unless the last run failed on the same code
        String code = Verify.withoutDocuments(Map.of(), tree);
        if (!code.isEmpty() && code.equals(passed.get("docless")) && !(latest == failed && code.equals(failed.get("docless")))) return "passed; only documents changed since";
        return (latest == passed ? "passed" : "failed") + " on other files";
    }

    private static Instant at(Map<String, Object> run) {
        return Instant.parse(String.valueOf(run.get("at")));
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
        String kit = Store.read(Ctx.root.resolve(".agent/kit.version")).get("version") instanceof String v && KIT.matcher(v).matches() ? v : "not known";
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

    // What git commit was called with, as far as it matters here: template is the file of -t, or null.
    private record Words(boolean amend, String template) {}

    // null where the words are not those of git commit. The value of an option is no option: -m "--amend" is a message.
    private static Words words(List<String> git) {
        int i = 0;
        while (i < git.size() && git.get(i).startsWith("-")) i += List.of("-c", "-C", "--git-dir", "--work-tree", "--namespace").contains(git.get(i)) ? 2 : 1;
        if (i >= git.size() || !git.get(i).equals("commit")) return null;
        boolean amend = false;
        String template = null;
        for (i++; i < git.size() && !git.get(i).equals("--"); i++) {
            String word = git.get(i);
            if (word.startsWith("--")) {
                String name = word.split("=", 2)[0]; // git takes a long option by its first letters too
                if (name.length() > 3 && "--amend".startsWith(name)) amend = true;
                else if (name.length() > 3 && VALUED.stream().anyMatch(v -> v.startsWith(name))) {
                    String value = name.length() < word.length() ? word.substring(name.length() + 1) : ++i < git.size() ? git.get(i) : "";
                    if ("--template".startsWith(name)) template = value;
                }
            } else if (word.startsWith("-")) {
                for (int k = 1; k < word.length() && "uS".indexOf(word.charAt(k)) < 0; k++) {
                    if ("mFCct".indexOf(word.charAt(k)) < 0) continue;
                    String value = k + 1 < word.length() ? word.substring(k + 1) : ++i < git.size() ? git.get(i) : "";
                    if (word.charAt(k) == 't') template = value;
                    break;
                }
            }
        }
        return new Words(amend, template);
    }

    // Whether this commit takes the place of HEAD; null where that cannot be told. Where git's words are not told (Windows), an
    // amend keeps HEAD's author date, but so does a commit made in the same second as HEAD.
    private static Boolean amend(Words words) {
        if (words != null) return words.amend();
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

    // The content of the commit template in use, or null. git ends a commit whose message is only that; with trailers it would not.
    private static String template(Words words, String comment) throws IOException {
        String name = words != null && words.template() != null ? words.template() : Proc.run(Ctx.root, "git", "config", "--path", "commit.template").out().strip();
        if (name.isEmpty()) return null;
        String prefix = AgentRun.env("GIT_PREFIX");
        Path file = Ctx.root.resolve(prefix == null ? "" : prefix).resolve(name);
        if (!Files.isRegularFile(file)) file = Ctx.root.resolve(name);
        return Files.isRegularFile(file) ? content(Files.readString(file, StandardCharsets.ISO_8859_1), comment) : null;
    }

    // What git keeps of a message as its author's own: without comments, what follows the cut line, and Signed-off-by.
    private static String content(String message, String comment) {
        StringBuilder out = new StringBuilder();
        for (String line : message.split("\n")) {
            if (scissors(line, comment)) break;
            if (!line.startsWith(comment) && !line.isBlank() && !line.startsWith("Signed-off-by:")) out.append(line.stripTrailing()).append('\n');
        }
        return out.toString();
    }

    private static boolean scissors(String line, String comment) {
        return line.stripTrailing().equals(comment + " ------------------------ >8 ------------------------");
    }

    private static List<String> lines(String message) {
        List<String> out = new ArrayList<>();
        for (int start = 0, end; start < message.length(); start = end) {
            end = message.indexOf('\n', start) < 0 ? message.length() : message.indexOf('\n', start) + 1;
            out.add(message.substring(start, end));
        }
        return out;
    }

    // A complete record of an earlier commit (an amend, a squash, a message taken over) is the program's to replace; nothing else is.
    private static boolean removeRecords(List<String> lines, String comment) {
        boolean found = false;
        for (int i = 0; i + NAMES.size() <= lines.size() && !scissors(lines.get(i), comment); i++) {
            String indent = lines.get(i).substring(0, lines.get(i).length() - lines.get(i).stripLeading().length());
            int n = 0;
            while (n < NAMES.size() && lines.get(i + n).startsWith(indent + "Audit-" + NAMES.get(n) + ": ")) n++;
            if (n < NAMES.size()) continue;
            lines.subList(i, i + n).clear();
            found = true;
            i--;
        }
        return found;
    }

    // The name of the first line that reads as one of the record's, or null.
    private static String lookalike(String message, String comment) {
        boolean cut = false;
        for (String line : BREAK.split(message)) {
            var m = (cut ? OWN_AT_START : OWN).matcher(line);
            if (m.lookingAt()) return NAMES.stream().filter(m.group(1)::equalsIgnoreCase).findFirst().orElse(m.group(1));
            cut |= scissors(line, comment);
        }
        return null;
    }

    /** The message with the record as trailers that git reads: before git's cut line, and before the comments that git takes away. */
    public static String place(String message, List<String> record, boolean edited, String comment) {
        String eol = message.contains("\r\n") ? "\r\n" : "\n";
        List<String> lines = lines(message);
        int cut = 0;
        while (cut < lines.size() && !scissors(lines.get(cut), comment)) cut++;
        boolean comments = edited || cut < lines.size();
        while (cut > 0 && (lines.get(cut - 1).isBlank() || comments && lines.get(cut - 1).startsWith(comment))) cut--;
        StringBuilder out = new StringBuilder();
        lines.subList(0, cut).forEach(out::append);
        if (out.length() > 0 && out.charAt(out.length() - 1) != '\n') out.append(eol);
        if (!trailersAtEnd(lines.subList(0, cut))) out.append(eol);
        for (String line : record) out.append(line).append(eol);
        int rest = cut;
        while (rest < lines.size() && lines.get(rest).isBlank()) rest++;
        if (rest < lines.size()) out.append(eol);
        lines.subList(rest, lines.size()).forEach(out::append);
        return out.toString();
    }

    /** As git log's %(trailers) reads the message in a new clone: of lines with the record's names, exactly the record. True where git cannot say. */
    public static boolean readable(byte[] message, List<String> record) {
        // with this repository's comment sign, and with git's own, as a clone has it
        return reads(message, record) && reads(message, record, "-c", "core.commentChar=#");
    }

    private static boolean reads(byte[] message, List<String> record, String... more) {
        List<String> git = new ArrayList<>(List.of("git", "-c", "trailer.separators=:"));
        git.addAll(List.of(more));
        git.addAll(List.of("interpret-trailers", "--parse", "--no-divider"));
        Proc.Raw read = Proc.raw(Ctx.root, message, 30, git.toArray(String[]::new));
        return read.code() != 0 || new String(read.out(), StandardCharsets.ISO_8859_1).lines().filter(l -> OWN.matcher(l).lookingAt()).toList().equals(record);
    }

    // Written beside the file and moved over it: a write that stops half way leaves the old message.
    private static void replace(Path file, byte[] content) throws IOException {
        Path next = file.resolveSibling(file.getFileName() + ".sdlc-new");
        try {
            Files.write(next, content);
            Files.move(next, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } finally {
            Files.deleteIfExists(next);
        }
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
