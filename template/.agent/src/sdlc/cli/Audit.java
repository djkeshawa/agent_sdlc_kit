package sdlc.cli;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import sdlc.check.Change;
import sdlc.check.Integrity;
import sdlc.core.AgentRun;
import sdlc.core.Ctx;
import sdlc.core.Git;
import sdlc.core.UsageException;
import sdlc.util.Fs;
import sdlc.util.Glob;
import sdlc.util.Proc;
import sdlc.util.SafeOut;
import sdlc.workflow.Ci;
import sdlc.workflow.Verify;

/**
 * `sdlc audit`: what the records in the commits of a range say (CommitRecord), and what GitHub says of them. Messages are written by others:
 * only a whole record of the hook's forms counts, and every text is shown with its control characters made visible. It reads only.
 */
public final class Audit {
    private Audit() {}

    public enum By {
        AGENT("by an AI agent"), UNRECORDED("by an AI agent, no record"), JOINED("records of several commits, joined"), INVALID("record not valid"),
        NO_SIGN_OF_AGENT("no sign of an agent"), MERGE("merge, no sign of an agent");

        final String says;

        By(String says) {
            this.says = says;
        }
    }

    public enum Tests {
        PASSED("tested on exactly its files"), FAILED("tests failed on its files"), OTHER_FILES("tests ran on other files"), NOT_RUN("not tested: verify not run"),
        FAILED_BEFORE("last test run failed, on other files than these"), DOCS_SINCE("passed; only documents changed since"),
        STALE("record is for other files"), DOCS_ONLY("docs only; the tests had passed before them"), NOT_KNOWN("test result not known"), NONE("");

        final String says;

        Tests(String says) {
            this.says = says;
        }
    }

    // The seven lines of a valid record, read; -1 for a count that is not known. kinds: what the calls that needed a yes were about,
    // empty where the line does not say, and then neither how they ended.
    public record Rec(String tree, String program, String model, String session, int commands, int refused, int asked, String kinds, int allowed, String verify,
            int off, int waived, int guardrail, String rules) {}

    // record: null unless a valid one; changes: there is something to approve, which of a merge only where it holds lines no parent has.
    public record Commit(String id, String tree, String author, String committer, String when, String subject, By by, Rec record, Tests tests, List<String> notes,
            boolean merge, boolean changes) {
        String shortId() {
            return id.substring(0, 9);
        }
    }

    // sign: "!!" a failure or an invalid record, "!" needs a look, "?" cannot be told, "i" for information. ids: the commits it is about.
    public record Look(String kind, String sign, String title, String why, List<String> ids) {}

    // known: "yes", "part" or "no". lines: what the answer lists, one to a line.
    public record Answer(String question, String answer, String source, String known, List<String> lines) {
        Answer(String question, String answer, String source, String known) {
            this(question, answer, source, known, List.of());
        }
    }

    public record Report(String repo, String range, String from, String to, String made, String verdict, List<Look> looks, List<Commit> commits,
            List<Answer> answers, List<String> limits) {}

    static final String CANNOT_PROVE = "This record cannot prove what happened. A person with full rights on their computer, or a program the agent ran, can write "
            + "or drop these lines, and a hook that is off writes none. CI that runs the tests itself, and review on the host, count for more.";

    // Without jira.projectKeys any capitals with a number look like a key, as UTF-8 does: then a ticket counts only where a subject writes it.
    private static final String KEY = "[A-Z][A-Z0-9]+-[0-9]+";
    private static final Pattern SUBJECT_KEY = Pattern.compile("(?<=^[a-z]{1,20}\\()" + KEY + "(?=\\)!?:)|^" + KEY + "(?=:)|(?<=^\\[)" + KEY + "(?=\\])");
    private static final Pattern NO_TICKET = Pattern.compile("(UTF|UCS|SHA|MD|ISO|RFC|CVE|AES|RSA|HTTP|TLS|SSL|ECMA|JEP|JSR|PEP)-.*");

    // The names and order of CommitRecord's lines; the self tests read a record that the hook wrote, so the two cannot drift apart unseen.
    private static final List<String> NAMES = List.of("Version", "Tree", "Agent", "Run", "Verify", "Checks", "Rules");
    private static final List<Pattern> FORMS = forms("1", "[0-9a-f]{40}|[0-9a-f]{64}|not known",
            "(claude-code|codex|copilot|gemini-cli|cursor|program not known)(?:, version not known| [0-9]{1,4}(?:\\.[0-9]{1,6}){1,3}); model ([a-z0-9 ,.\\[\\]-]{1,400}); session (not known|[0-9a-f]{8})",
            "(?:([0-9]{1,9}) commands|commands not known); (?:guard refusals and questions not known|guard refused ([0-9]{1,9}), (?:asked a person ([0-9]{1,9})"
                    + "|asked ([0-9]{1,9}) \\(((?:KIND)(?:, (?:KIND)){0,20})\\), allowed ([0-9]{1,9}|not known)))".replace("KIND", String.join("|", CommitRecord.KINDS)),
            "(?:passed|failed) on (?:the files of this commit|other files)|passed; only documents changed since|not run|not known",
            "tests switched off ([0-9]{1,9}); secret checks waived ([0-9]{1,9}); guardrail files changed ([0-9]{1,9})|not known",
            "sdlc\\.yml [0-9a-z ]{1,40}; org\\.yml [0-9a-z ]{1,40}; kit code [0-9a-z ]{1,40}; kit version [0-9A-Za-z .-]{1,80}");
    private static final Pattern LOOKALIKE = Pattern.compile("(?i)[\\s\\p{Z}\uFEFF\u200B]*Audit-(" + String.join("|", NAMES) + ")[\\s\\p{Z}\u200B]*:.*");
    private static final Pattern BREAK = Pattern.compile("[\\n\\r\\u000B\\f\\u0085\\u2028\\u2029]");
    // what an agent's own program leaves in a message or as the author
    private static final String ADDRESSES = "(noreply@anthropic\\.com|noreply@openai\\.com|codex@openai\\.com|cursoragent@cursor\\.com"
            + "|copilot@users\\.noreply\\.github\\.com|gemini-cli@users\\.noreply\\.github\\.com)";
    static final Pattern AGENT_ADDRESS = Pattern.compile("(?i)" + ADDRESSES);
    private static final Pattern MARK = Pattern.compile("(?im)^(assisted-by:|claude-session:|.{0,4}generated with \\[claude code\\]"
            + "|(co-authored-by|co-developed-by):.*" + ADDRESSES + ")");
    // "name <email>"; a person may well be called Claude, so Claude is told by its address
    private static final Pattern AGENT_AUTHOR = Pattern.compile("(?i)(copilot-swe-agent|devin-ai-integration|google-labs-jules|claude)\\[bot\\] .*"
            + "|copilot <[^>]*copilot@users\\.noreply\\.github\\.com>|.*<noreply@anthropic\\.com>");
    private static final String WORDS = "Verify is the project's own test command, run through the kit. Guardrail files are the rules, hooks and CI that hold an "
            + "agent in bounds. A hook is a script that git or the agent runs by itself. A merge that drops one side's change is not seen. "
            + "A record's counts are of what was staged when it was written: a fixup or a squash can leave them short.";

    private static List<Pattern> forms(String... forms) {
        return Arrays.stream(forms).map(Pattern::compile).toList();
    }

    public static int run(String[] args, Map<String, String> opt) throws IOException {
        List<String> ranges = new ArrayList<>();
        for (int i = 1; i < args.length; i++) {
            if (args[i].equals("--html")) i++;
            else if (!args[i].startsWith("--")) ranges.add(args[i]);
        }
        if (ranges.size() > 1) throw new UsageException("usage: java .agent/Sdlc.java audit [RANGE] [--html FILE] [--json] [--no-host]");
        Path html = opt.containsKey("html") ? page(opt.get("html")) : null;
        Report report = report(ranges.isEmpty() ? "" : ranges.get(0), opt.containsKey("no-host") ? null : Audit::gh);
        PrintStream out = SafeOut.stream(System.out);
        if (html != null) write(opt.get("html"), AuditPage.html(report));
        if (opt.containsKey("json")) out.println(AuditPage.json(report));
        else out.print(AuditPage.text(report) + (html == null ? "" : "\nPage: " + SafeOut.oneLine(html.toString()) + "\n"));
        return 0;
    }

    // gh as the person has it set up, and never a question from it
    private static Proc gh(String... args) {
        String[] cmd = new String[args.length + 1];
        cmd[0] = "gh";
        System.arraycopy(args, 0, cmd, 1, args.length);
        return Proc.runWithEnv(Ctx.root, Map.of("GH_PROMPT_DISABLED", "1", "GH_NO_UPDATE_NOTIFIER", "1"), null, 30, cmd);
    }

    // The page may only be a new .html file or an earlier page of this command: an agent may run this, and it must not write over another file.
    private static Path page(String name) throws IOException {
        Path given = Path.of(name);
        if (!name.matches("(?is).+\\.html?")) throw new UsageException("--html takes a file whose name ends in .html");
        Path file = AgentRun.marker() == null ? given : agentsPage(name, given);
        if (Files.isSymbolicLink(given) || Files.exists(file) && !(Files.isRegularFile(file) && Files.isWritable(file) && head(file).startsWith(AuditPage.START))) {
            throw new UsageException("--html " + SafeOut.oneLine(name) + " is there already and is not a page of this command that may be written: name another file");
        }
        Fs.makeParent(file);
        return file;
    }

    // Whole or not at all: an earlier page stays where the disk is full. Judged again right before, as the report may have taken a while.
    private static void write(String name, String text) throws IOException {
        Path file = page(name), beside = file.resolveSibling(".sdlc-audit-" + ProcessHandle.current().pid() + "-" + System.nanoTime() + ".tmp");
        try {
            Files.writeString(beside, text, StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW);
            file = page(name);
            Files.move(beside, file, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            throw new UsageException("--html " + SafeOut.oneLine(name) + " could not be written; what was there is unchanged (" + e.getClass().getSimpleName() + ")");
        } finally {
            Files.deleteIfExists(beside);
        }
    }

    // Under an agent's mark the page stays where the agent may write, as the guard cannot see it: judged and written with every link followed.
    private static Path agentsPage(String name, Path given) throws IOException {
        Path root = Ctx.root.toRealPath(), file = followed(given.toAbsolutePath(), 0);
        if (file != null && file.startsWith(root)) {
            String typed = Fs.relative(root, file), rel = typed.toLowerCase(Locale.ROOT); // .Claude is .claude on macOS and Windows
            boolean git = List.of(rel.split("/")).stream().anyMatch(part -> part.equals(".git") || part.equals("git~1"));
            List<String> kept = Ctx.cfg.list("paths.protected"), open = Ctx.cfg.list("paths.agentWritable");
            // and Web/** holds web/ there too: the patterns are read in small letters as well, and an open one as the path is typed
            boolean held = !Glob.any(open, rel) && (Glob.any(kept, rel) || Glob.any(kept.stream().map(k -> k.toLowerCase(Locale.ROOT)).toList(), rel) && !Glob.any(open, typed));
            if (!git && !held) return file;
        }
        throw new UsageException("--html " + SafeOut.oneLine(name) + " is refused: under a coding agent (" + AgentRun.marker()
                + " is set) the page must lie inside the project, off the guardrail paths and out of .git.");
    }

    // The file the system would open: name by name, so that .. behind a link goes up from where the link led. Null for links in a circle.
    private static Path followed(Path path, int links) throws IOException {
        Path at = path.getRoot();
        for (Path part : path) {
            if (part.toString().equals(".")) continue;
            if (part.toString().equals("..")) {
                at = at.getParent() == null ? at : at.getParent();
                continue;
            }
            Path next = at.resolve(part);
            if (Files.isSymbolicLink(next)) {
                at = links < 40 ? followed(at.resolve(Files.readSymbolicLink(next)), links + 1) : null;
                if (at == null) return null;
            } else at = Files.exists(next) ? next.toRealPath() : next; // the name as the disk has it
        }
        return at;
    }

    private static String head(Path file) throws IOException {
        try (var in = Files.newInputStream(file)) {
            return new String(in.readNBytes(1_000), StandardCharsets.UTF_8).replace("\r", "");
        }
    }

    /** The report of a range: A..B, REF (up to HEAD), or "" for this branch against the main branch. host: null to leave the git host out. */
    public static Report report(String range, Ci.Gh host) {
        String from = range, to = "HEAD", label = range;
        String branch = Git.branch();
        if (range.isEmpty()) {
            from = Change.baseRef();
            if (from == null) throw new UsageException("no main branch found to compare with: name a range, such as v1.0..v1.1");
            label = (branch.isEmpty() ? "HEAD" : branch) + " since " + from.replaceFirst("^refs/(remotes|heads)/", "");
        } else if (range.contains("..")) {
            int dots = range.indexOf("..");
            from = range.substring(0, dots);
            to = range.substring(dots + 2);
        }
        String base = commit(from), head = commit(to);
        // the branch stood on tells of the range only where the range ends there
        String here = to.isEmpty() || to.equals("HEAD") ? branch : "";
        List<Commit> commits = log(base, head);
        List<String> newest = new ArrayList<>(commits.stream().map(Commit::id).toList());
        Collections.reverse(newest);
        AuditHost.Found found = commits.isEmpty() ? AuditHost.unknown("there is no commit to ask about") : host == null ? AuditHost.unknown("it was not asked (--no-host)")
                : AuditHost.read(host, newest, Ctx.cfg.list("gates.botAccounts"));
        AuditHost.Approval approval = AuditHost.approval(found, commits.stream().filter(Commit::changes).map(Commit::id).toList(),
                commits.stream().filter(c -> c.merge() && c.changes()).map(Commit::id).collect(Collectors.toSet()), head);

        // what keeps the report from seeing the whole range is said first
        List<String> partly = new ArrayList<>();
        if (git("rev-parse", "--is-shallow-repository").out().strip().equals("true")) partly.add("this checkout is shallow, so commits may be missing");
        if (Files.exists(Ctx.root.resolve(git("rev-parse", "--git-path", "info/grafts").out().strip()))) partly.add("grafts change what git shows as history here");
        if (found.cut() != null) partly.add(found.cut());
        String verdict = (partly.isEmpty() ? "" : "Not all of the range may be seen: " + String.join("; ", partly) + ". ") + verdict(commits, approval);
        if (commits.isEmpty() && !base.equals(head) && git("merge-base", "--is-ancestor", head, base).ok()) {
            verdict = "No commits in this range: " + (to.isEmpty() ? "HEAD" : to) + " is already part of " + from + ". Was the range written backwards?";
        }
        // a project from before the setting shows no record, and nothing else tells why
        if (!CommitRecord.on()) verdict += " New commits get no record here: to turn it on, put commitRecord: on under audit: in .agent/sdlc.yml.";
        Path name = Ctx.root.getFileName();
        return new Report(name == null ? "" : name.toString(), label, base.substring(0, 9), head.substring(0, 9), LocalDate.now().toString(),
                verdict, looks(commits, found, approval), commits, answers(commits, found, approval, here, lessons(base, head, commits)), List.of(CANNOT_PROVE, WORDS));
    }

    private static String commit(String ref) {
        String name = ref.isEmpty() ? "HEAD" : ref, id = name.startsWith("-") || name.contains("..") ? "" : Git.commitId(name);
        if (id.isEmpty()) throw new UsageException(SafeOut.oneLine(name) + " is not a commit of this repository");
        return id;
    }

    // This repository's own settings change nothing of what is read, and no program of theirs runs for a diff.
    private static Proc git(String... args) {
        List<String> cmd = new ArrayList<>(List.of("git", "--no-replace-objects", "-c", "core.commentChar=#", "-c", "trailer.separators=:", "-c", "log.showSignature=false", "-c", "core.quotePath=false"));
        cmd.addAll(List.of(args));
        return Proc.run(Ctx.root, cmd.toArray(String[]::new));
    }

    private static String logged(String base, String head, String... options) {
        return logged(base, head, List.of(), options);
    }

    private static String logged(String base, String head, List<String> paths, String... options) {
        List<String> args = new ArrayList<>(List.of("log", "--no-decorate", "--no-notes", "--no-color", "--encoding=UTF-8"));
        args.addAll(List.of(options));
        args.addAll(List.of(base + ".." + head, "--"));
        args.addAll(paths);
        Proc p = git(args.toArray(String[]::new));
        if (!p.ok()) throw new UsageException("git log failed: " + SafeOut.oneLine(p.err().strip()));
        return p.out();
    }

    // One git process for the commits of the range, one more for its merges. Messages hold no NUL, so NUL parts the fields.
    private static List<Commit> log(String base, String head) {
        String[] f = logged(base, head, "-z", "--topo-order", "--reverse",
                "--format=%H%x00%P%x00%T%x00%an%x00%ae%x00%cn%x00%cI%x00%s%x00%(trailers:only,unfold)%x00%B").split("\0", -1);
        List<String[]> fields = new ArrayList<>();
        for (int i = 0; i + 9 < f.length; i += 10) fields.add(Arrays.copyOfRange(f, i, i + 10));
        // a merge changes something itself where git's combined diff of it shows any file
        Set<String> changing = fields.stream().noneMatch(c -> c[1].contains(" ")) ? Set.of() : filesOf(logged(base, head, "--merges", "--cc", "-p", "--unified=0",
                "--no-ext-diff", "--no-textconv", "--format=%x01%H"), line -> line.startsWith("diff --cc ") || line.startsWith("diff --combined ")).keySet();
        List<Commit> out = fields.stream().map(c -> read(c, changing.contains(c[0]))).collect(Collectors.toCollection(ArrayList::new));
        docsOnly(base, head, out);
        deletedTests(base, head, out);
        return out;
    }

    // Of the lines after each commit's id, those kept, by commit.
    private static Map<String, List<String>> filesOf(String log, Predicate<String> keep) {
        Map<String, List<String>> out = new HashMap<>();
        String id = "";
        for (String line : log.split("\n")) {
            if (line.startsWith("\u0001")) id = line.substring(1);
            else if (keep.test(line)) out.computeIfAbsent(id, i -> new ArrayList<>()).add(line);
        }
        return out;
    }

    // Verify passed, and only documents came after it: there is nothing a test would say of them.
    private static void docsOnly(String base, String head, List<Commit> commits) {
        Predicate<Commit> after = c -> c.tests() == Tests.OTHER_FILES && c.record().verify().equals("passed on other files");
        if (commits.stream().noneMatch(after)) return;
        Map<String, List<String>> files = filesOf(logged(base, head, "--no-merges", "--no-renames", "--name-only", "--format=%x01%H"), line -> !line.isEmpty());
        commits.replaceAll(c -> after.test(c) && files.containsKey(c.id()) && files.get(c.id()).stream().allMatch(Verify.documents())
                ? new Commit(c.id(), c.tree(), c.author(), c.committer(), c.when(), c.subject(), c.by(), c.record(), Tests.DOCS_ONLY, c.notes(), c.merge(), c.changes()) : c);
    }

    private static final String DELETED = "test files deleted: ";

    // From git, not from the record, which counts only tests switched off in files that are there. A test file that is moved is not deleted.
    private static void deletedTests(String base, String head, List<Commit> commits) {
        Map<String, List<String>> gone = filesOf(logged(base, head, "--no-merges", "-M", "--name-status", "--diff-filter=DR", "--format=%x01%H"), line -> !line.isEmpty());
        Predicate<String> test = Integrity.testFiles();
        for (Commit c : commits) {
            long n = gone.getOrDefault(c.id(), List.of()).stream().map(line -> line.split("\t"))
                    .filter(f -> test.test(f[1]) && (f[0].startsWith("D") || !test.test(f[f.length - 1]))).count();
            if (n > 0) c.notes().add(DELETED + n);
        }
    }

    private static long deleted(Commit c) {
        return c.notes().stream().filter(n -> n.startsWith(DELETED)).mapToLong(n -> Long.parseLong(n.substring(DELETED.length()))).sum();
    }

    private static final int LESSONS_SHOWN = 30, LESSON_LENGTH = 200;

    // What the range writes into the lessons file, where what a person told an agent is to be written down.
    private static List<String> lessons(String base, String head, List<Commit> commits) {
        Map<String, Commit> byId = commits.stream().collect(Collectors.toMap(Commit::id, c -> c));
        Set<String> heading = Setup.LESSONS_TEXT.lines().collect(Collectors.toSet());
        List<String> out = new ArrayList<>();
        Commit commit = null;
        boolean hunk = false;
        for (String line : logged(base, head, List.of(Setup.LESSONS), "--no-merges", "--reverse", "--no-renames", "-p", "--unified=0", "--no-ext-diff",
                "--no-textconv", "--format=%x01%H %cs").split("\n")) {
            if (line.startsWith("\u0001")) commit = byId.get(line.substring(1, line.indexOf(' ')));
            if (line.startsWith("\u0001") || line.startsWith("diff --")) hunk = false;
            else if (line.startsWith("@@")) hunk = true;
            else if (hunk && commit != null && line.startsWith("+")) {
                String text = line.substring(1).stripTrailing();
                if (text.isBlank() || heading.contains(text)) continue;
                out.add(commit.shortId() + " " + commit.when().substring(0, Math.min(10, commit.when().length())) + ", " + (agent(commit) ? "agent's commit" : commit.by().says)
                        + ": " + (text.length() > LESSON_LENGTH ? text.substring(0, LESSON_LENGTH - 3) + "..." : text));
            }
        }
        if (out.size() <= LESSONS_SHOWN) return out;
        List<String> first = new ArrayList<>(out.subList(0, LESSONS_SHOWN));
        first.add("and " + (out.size() - LESSONS_SHOWN) + " more lines");
        return first;
    }

    private static Commit read(String[] f, boolean changingMerge) {
        String id = f[0], parents = f[1], tree = f[2], author = f[3], committer = f[5], when = f[6], subject = f[7], trailers = f[8], body = f[9];
        List<String> own = trailers.lines().filter(l -> LOOKALIKE.matcher(l).matches()).toList();
        long typed = BREAK.splitAsStream(body).filter(l -> LOOKALIKE.matcher(l).matches()).count();
        Rec record = typed == NAMES.size() ? valid(own, tree.length()) : null;
        boolean marked = MARK.matcher(body).find() || AGENT_AUTHOR.matcher(author + " <" + f[4] + ">").matches(), merge = parents.contains(" ");
        int joined = record == null ? joined(body, typed, tree.length()) : 0;
        By by = record != null ? By.AGENT : joined > 0 ? By.JOINED : typed > 0 || !own.isEmpty() ? By.INVALID : marked ? By.UNRECORDED : merge ? By.MERGE : By.NO_SIGN_OF_AGENT;
        Tests tests = by == By.NO_SIGN_OF_AGENT || by == By.MERGE ? Tests.NONE : record == null ? Tests.NOT_KNOWN : tests(record, tree);
        List<String> notes = new ArrayList<>();
        if (by == By.INVALID) notes.add("its Audit- lines are not one whole record of the forms the kit writes; none of them is used");
        if (by == By.JOINED) notes.add("joined from " + count(joined, "commit", "commits") + "; their records say nothing about these files");
        if (record != null) {
            if (tests == Tests.STALE) notes.add("the record names other files (tree " + record.tree().substring(0, 9) + "), this commit holds " + tree.substring(0, 9));
            else {
                if (record.off() > 0) notes.add(count(record.off(), "test", "tests") + " switched off");
                if (record.waived() > 0) notes.add(count(record.waived(), "secret check", "secret checks") + " waived");
                if (record.guardrail() > 0) notes.add(count(record.guardrail(), "guardrail file", "guardrail files") + " changed");
            }
        }
        return new Commit(id, tree, author, committer, when.length() < 16 ? when : when.substring(0, 16).replace('T', ' '),
                subject.isBlank() ? "(no subject)" : subject, by, record, tests, notes, merge, !merge || changingMerge);
    }

    // A squash is told from a typed record by its shape: several whole records after text of their own, or one before co-author lines only.
    private static int joined(String body, long typed, int idLength) {
        if (typed == 0 || typed % NAMES.size() != 0) return 0;
        List<String> lines = body.lines().toList();
        int found = 0;
        boolean text = true, coauthors = false, more = false;
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            if (text && line.startsWith("Audit-Version: ") && i + NAMES.size() <= lines.size() && valid(lines.subList(i, i + NAMES.size()), idLength) != null) {
                found++;
                i += NAMES.size() - 1;
                text = coauthors = more = false;
            } else if (LOOKALIKE.matcher(line).matches()) return 0;
            else if (!line.isBlank()) {
                text = true;
                if (line.regionMatches(true, 0, "co-authored-by:", 0, 15)) coauthors = true;
                else more = true;
            }
        }
        return found * NAMES.size() == typed && (found > 1 || coauthors && !more) ? found : 0;
    }

    // The seven lines once each, in order, each of a form the hook writes; else null.
    private static Rec valid(List<String> own, int idLength) {
        if (own.size() != NAMES.size()) return null;
        List<Matcher> m = new ArrayList<>();
        for (int i = 0; i < NAMES.size(); i++) {
            String start = "Audit-" + NAMES.get(i) + ": ";
            if (!own.get(i).startsWith(start)) return null;
            Matcher line = FORMS.get(i).matcher(own.get(i).substring(start.length()).strip());
            if (!line.matches()) return null;
            m.add(line);
        }
        String tree = m.get(1).group(), verify = m.get(4).group();
        if (!tree.equals("not known") && tree.length() != idLength) return null;
        Matcher run = m.get(3);
        String kinds = Objects.toString(run.group(5), "");
        return new Rec(tree, own.get(2).substring("Audit-Agent: ".length()).split(";")[0].replace(", version not known", ""), m.get(2).group(2), m.get(2).group(3),
                number(run, 1), number(run, 2), number(run, kinds.isEmpty() ? 3 : 4), kinds, kinds.isEmpty() || run.group(6).equals("not known") ? -1 : number(run, 6),
                verify, number(m.get(5), 1), number(m.get(5), 2), number(m.get(5), 3), m.get(6).group());
    }

    private static int number(Matcher m, int group) {
        return m.group(group) == null ? -1 : Integer.parseInt(m.group(group));
    }

    private static Tests tests(Rec r, String tree) {
        if (r.tree().equals("not known")) return Tests.NOT_KNOWN;
        if (!r.tree().equals(tree)) return Tests.STALE;
        return switch (r.verify()) {
            case "passed on the files of this commit" -> Tests.PASSED;
            case "failed on the files of this commit" -> Tests.FAILED;
            case "passed on other files" -> Tests.OTHER_FILES;
            case "failed on other files" -> Tests.FAILED_BEFORE;
            case "passed; only documents changed since" -> Tests.DOCS_SINCE;
            case "not run" -> Tests.NOT_RUN;
            default -> Tests.NOT_KNOWN;
        };
    }

    // ---- the verdict: facts of the record and the host, never a word on the code ----

    static String count(long n, String one, String many) {
        return n + " " + (n == 1 ? one : many);
    }

    private static List<Commit> where(List<Commit> commits, Predicate<Commit> test) {
        return commits.stream().filter(test).toList();
    }

    private static boolean agent(Commit c) {
        return c.by() == By.AGENT || c.by() == By.UNRECORDED || c.by() == By.JOINED;
    }

    static boolean red(Commit c) {
        return c.tests() == Tests.FAILED || c.tests() == Tests.FAILED_BEFORE;
    }

    static boolean passedBefore(Commit c) {
        return c.tests() == Tests.DOCS_ONLY || c.tests() == Tests.DOCS_SINCE;
    }

    private static boolean noSign(Commit c) {
        return c.by() == By.NO_SIGN_OF_AGENT || c.by() == By.MERGE;
    }

    private static String verdict(List<Commit> commits, AuditHost.Approval approval) {
        if (commits.isEmpty()) return "No commits in this range.";
        int all = commits.size(), agents = where(commits, Audit::agent).size(), invalid = where(commits, c -> c.by() == By.INVALID).size();
        int merges = where(commits, Commit::merge).size();
        String out = count(all, "commit", "commits") + (merges > 0 ? " (" + count(merges, "a merge", "merges") + ")" : "") + ": ";
        if (agents == 0) out += invalid > 0 ? "no valid record of an AI agent" : "none shows a sign of an AI agent";
        else {
            int passed = where(commits, c -> agent(c) && c.tests() == Tests.PASSED).size(), failed = where(commits, c -> agent(c) && red(c)).size();
            int since = where(commits, c -> agent(c) && passedBefore(c)).size(), rest = agents - passed - failed - since;
            out += agents + " by an AI agent";
            if (passed == agents) out += agents == 1 ? ", tested on exactly its files" : ", all of them tested on exactly their files";
            else if (since == agents) out += ", passed before only " + (agents == 1 ? "its" : "their") + " documents changed";
            else if (rest == agents) out += agents == 1 ? ", with no test result for its files" : ", none of them with a test result for its files";
            else {
                if (passed > 0) out += ", " + passed + " of them tested on exactly their files";
                if (since > 0) out += ", " + since + " that passed before only documents changed";
                if (failed > 0) out += ", " + failed + " with failed tests";
                if (rest > 0) out += ", " + rest + " with no test result for " + (rest == 1 ? "its" : "their") + " files";
            }
            int none = where(commits, Audit::noSign).size();
            if (none > 0) out += "; " + none + " with no sign of an agent";
        }
        if (invalid > 0) out += ". " + count(invalid, "commit has", "commits have") + " a record that is not valid";
        return out + ". " + approval.says();
    }

    private static List<Look> looks(List<Commit> commits, AuditHost.Found found, AuditHost.Approval approval) {
        List<Look> out = new ArrayList<>();
        look(out, "failed", "Tests failed on these files", "The last verify of exactly these files failed.", where(commits, c -> c.by() == By.AGENT && c.tests() == Tests.FAILED));
        look(out, "failed-before", "Committed after a red test run", "The last verify before the commit failed, and it has not passed on these files since.",
                where(commits, c -> c.by() == By.AGENT && c.tests() == Tests.FAILED_BEFORE));
        look(out, "invalid", "Record lines that are not a valid record", "Typed, doubled, cut or changed lines. Nothing they say is used here.",
                where(commits, c -> c.by() == By.INVALID));
        look(out, "no-record", "Agent commit without a record", "The message names an agent, but the kit's hook wrote nothing: it was off, or the commit was made elsewhere.",
                where(commits, c -> c.by() == By.UNRECORDED));
        look(out, "merge", "A merge that changes files itself", "It holds lines that neither of its parents has (git show --cc shows them). Read them.",
                where(commits, c -> c.merge() && c.changes()));
        look(out, "joined", "Records of several commits, joined into one", "A squash put whole records into this message. They are of the commits it came from "
                + "and say nothing about these files.", where(commits, c -> c.by() == By.JOINED));
        look(out, "other-tree", "Record written for other files", "The files changed after the lines were written (a rebase, cherry-pick or amend), so they say nothing about these.",
                where(commits, c -> c.tests() == Tests.STALE));
        look(out, "other-files", "Tests ran on other files", "Verify ran, but the files were not those of the commit.", where(commits, c -> c.tests() == Tests.OTHER_FILES));
        look(out, "not-tested", "No test result for these files", "Verify was not run, or the record cannot tell. A commit of docs alone needs no run.",
                where(commits, c -> c.by() == By.AGENT && (c.tests() == Tests.NOT_RUN || c.tests() == Tests.NOT_KNOWN)));
        List<Commit> current = where(commits, c -> c.record() != null && c.tests() != Tests.STALE);
        look(out, "checks-not-known", "Not known whether a check was switched off", "The record could not tell what this commit switches off or waives.",
                where(current, c -> c.record().off() < 0));

        look(out, "tests-off", "Tests switched off", "The commit switches off or narrows a test.", where(current, c -> c.record().off() > 0));
        look(out, "secret-waived", "Secret checks waived", "A line is marked guard:allow-secret, so the secret check passed over it.", where(current, c -> c.record().waived() > 0));
        look(out, "guardrail", "Guardrail files changed", "Rules, hooks or CI that keep the agent in bounds were changed. Read these changes.",
                where(current, c -> c.record().guardrail() > 0));

        List<String> bad = new ArrayList<>();
        for (AuditHost.Pull p : found.pulls()) {
            // each name with any run that did not pass, and every run of it: "build: passed, failed"
            String checks = p.checks().stream().collect(Collectors.groupingBy(AuditHost.Check::name, LinkedHashMap::new, Collectors.toList())).entrySet().stream()
                    .filter(e -> !e.getValue().stream().allMatch(AuditHost.Check::fine))
                    .map(e -> e.getKey() + ": " + e.getValue().stream().map(AuditHost.Check::word).collect(Collectors.joining(", "))).collect(Collectors.joining("; "));
            if (!p.closed() && !checks.isEmpty()) bad.add("#" + p.number() + ": " + checks);
        }
        if (!bad.isEmpty()) out.add(new Look("host-checks", "!", "Checks on the host that did not pass", String.join("; ", bad), List.of()));
        String why = String.join("; ", approval.why()), alone = AuditHost.NOWHERE + count(approval.unsure().size(), "commit", "commits");
        if (!commits.isEmpty() && found.unknown() != null) {
            out.add(new Look("approval-unknown", "?", "Approval not known", "The git host was not read: " + found.unknown(), List.of()));
        }
        if (!approval.none().isEmpty()) {
            out.add(new Look("approval", "!", "No approval found on GitHub",
                    approval.why().stream().filter(w -> !w.startsWith(AuditHost.NOWHERE)).collect(Collectors.joining("; ")), approval.none()));
        }
        if (!approval.unsure().isEmpty()) out.add(new Look("approval-unknown", "?", "Approval not known", approval.why().contains(alone) ? alone : why, approval.unsure()));
        List<Commit> deleting = where(commits, c -> deleted(c) > 0);
        if (!deleting.isEmpty()) {
            out.add(new Look("tests-deleted", "i", "For information: " + count(deleting.stream().mapToLong(Audit::deleted).sum(), "test file", "test files") + " deleted",
                    "Not a fault by itself: read why. Counted from git, not from the record; a moved test file is not one.", deleting.stream().map(Commit::id).toList()));
        }
        refusals(out, commits);
        return out;
    }

    // A refusal is the guard doing its work: it is told last and marks no commit.
    private static void refusals(List<Look> out, List<Commit> commits) {
        Map<String, Integer> most = new HashMap<>();
        List<String> ids = new ArrayList<>();
        for (Commit c : commits) {
            if (c.record() == null || c.record().refused() <= 0 || c.record().refused() <= most.getOrDefault(session(c), 0)) continue;
            most.put(session(c), c.record().refused());
            ids.add(c.id());
        }
        if (ids.isEmpty()) return;
        out.add(new Look("refused", "i", "For information: the guard refused " + count(sum(most), "call", "calls"),
                "The guard did its work. Counted by session up to each commit, so it may include calls from before this range. What was refused is not in the commit.", ids));
    }

    private static String session(Commit c) {
        return c.record().session().equals("not known") ? c.id() : c.record().session();
    }

    private static void look(List<Look> out, String kind, String title, String why, List<Commit> commits) {
        String sign = kind.equals("invalid") || kind.startsWith("failed") ? "!!" : "!";
        if (!commits.isEmpty()) out.add(new Look(kind, sign, title, why, commits.stream().map(Commit::id).toList()));
    }

    // ---- the auditor's questions: each answer with where it comes from; what is not recorded is said so ----

    private static List<Answer> answers(List<Commit> commits, AuditHost.Found found, AuditHost.Approval approval, String branch, List<String> lessons) {
        if (commits.isEmpty()) return List.of();
        List<Commit> recorded = where(commits, c -> c.record() != null), current = where(recorded, c -> c.tests() != Tests.STALE);
        int agents = where(commits, Audit::agent).size(), unrecorded = where(commits, c -> c.by() == By.UNRECORDED).size();
        int unsigned = where(commits, Audit::noSign).size();
        List<Answer> out = new ArrayList<>();

        Set<String> tickets = new LinkedHashSet<>();
        long named = commits.stream().filter(c -> keys(c.subject(), true, tickets)).count();
        keys(branch, false, tickets);
        String pulls = found.pulls().stream().map(p -> "#" + p.number()).collect(Collectors.joining(", "));
        out.add(new Answer("Which ticket or request led to this change?", (tickets.isEmpty() ? "No ticket is named in a commit subject or the branch name."
                : String.join(", ", tickets) + (named > 0 ? ", named in " + named + " of " + count(commits.size(), "commit subject", "commit subjects") : ", named in the branch") + ".")
                + (pulls.isEmpty() ? "" : " Pull request " + pulls + ".") + " The request itself is not recorded.",
                tickets.isEmpty() && pulls.isEmpty() ? "not recorded" : "commit subjects and branch, as typed" + (pulls.isEmpty() ? "" : "; git host"),
                tickets.isEmpty() && pulls.isEmpty() ? "no" : "part"));

        out.add(new Answer("Who asked for it, and who ran the agent?", "Committed by " + tally(commits, Commit::committer) + ", as each computer's git was set; not verified. "
                + "Who asked for the change is not recorded.", "commits", "part"));

        String known = found.unknown() != null ? "no" : approval.unsure().isEmpty() ? "yes"
                : approval.unsure().size() >= commits.stream().filter(Commit::changes).count() ? "no" : "part";
        out.add(new Answer("Who approved it, and was it another person than the author?", found.unknown() != null ? "Not known: " + found.unknown()
                : approval.says() + java.util.stream.Stream.of(approval.why(), approval.approved()).filter(l -> !l.isEmpty()).map(l -> " " + String.join("; ", l) + ".")
                        .collect(Collectors.joining()),
                found.unknown() != null ? "not known" : "git host", known));

        int invalid = commits.size() - agents - unsigned, joined = where(commits, c -> c.by() == By.JOINED).size();
        out.add(new Answer("Which commits and lines came from an agent?", "Commits with an agent's record: " + (agents - unrecorded - joined) + ". Naming an agent without one: " + unrecorded
                + (joined > 0 ? ". With the records of several commits joined: " + joined : "")
                + (invalid > 0 ? ". With record lines that are not valid: " + invalid : "") + ". No sign of an agent: " + unsigned
                + ". Which lines came from an agent is not recorded.", "commits", "part"));

        out.add(new Answer("Which model and agent program, in which version?", recorded.isEmpty() ? "Not known: no commit has a record."
                : tally(recorded, c -> c.record().program() + ", model " + c.record().model()) + "." + (agents > recorded.size() ? " Not known for the others." : ""),
                recorded.isEmpty() ? "not recorded" : "record in the commit", recorded.isEmpty() ? "no" : agents > recorded.size()
                        || recorded.stream().anyMatch(c -> (c.record().program() + c.record().model()).contains("not known") || !c.record().program().contains(" ")) ? "part" : "yes"));

        Map<String, Integer> commands = new LinkedHashMap<>(), refused = new LinkedHashMap<>();
        Map<String, Rec> asked = new LinkedHashMap<>();
        for (Commit c : recorded) {
            if (c.record().commands() >= 0) commands.merge(session(c), c.record().commands(), Math::max);
            if (c.record().refused() >= 0) refused.merge(session(c), c.record().refused(), Math::max);
            if (c.record().asked() >= 0) asked.merge(session(c), c.record(), (was, now) -> now.asked() >= was.asked() ? now : was);
        }
        // commits, not sessions: a record need not tell its session (Copilot), and one session may count some commits and not others
        int uncounted = where(recorded, c -> c.record().commands() < 0).size(), unguarded = where(recorded, c -> c.record().refused() < 0).size();
        out.add(new Answer("What did the agent run?", commands.isEmpty() ? "Not known."
                : count(sum(commands), "shell command", "shell commands") + " in " + count(commands.size(), "session", "sessions") + ", counted up to the last commit here. "
                        + (uncounted > 0 ? "For " + uncounted + " of the commits here the number is not known. " : "")
                        + "The commands themselves are not in the commits.", commands.isEmpty() ? "not recorded" : "record in the commit (a count)", commands.isEmpty() ? "no" : "part"));
        out.add(new Answer("What was refused or needed a person's yes, and what was the answer?", refused.isEmpty() ? "Not known."
                : "The guard refused " + count(sum(refused), "call", "calls") + needed(asked.values())
                        + (unguarded > 0 ? "For " + unguarded + " of the commits here the numbers are not known. " : "")
                        + "The calls themselves are not in the commits.",
                refused.isEmpty() ? "not recorded" : "record in the commit (counts)", refused.isEmpty() ? "no" : "part"));

        int passed = where(commits, c -> agent(c) && c.tests() == Tests.PASSED).size();
        int since = where(commits, c -> agent(c) && passedBefore(c)).size(), before = where(commits, c -> agent(c) && c.tests() == Tests.FAILED_BEFORE).size();
        String checks = found.pulls().stream().filter(p -> !p.closed()).map(p -> " On the host, at " + p.head().substring(0, 9) + " of #" + p.number() + ": "
                + (p.checks().isEmpty() ? "no checks" : p.checks().stream().collect(Collectors.groupingBy(AuditHost.Check::word, LinkedHashMap::new,
                        Collectors.mapping(AuditHost.Check::name, Collectors.toList()))).entrySet().stream()
                        .map(e -> e.getValue().size() + " " + e.getKey() + " (" + String.join(", ", e.getValue()) + ")").collect(Collectors.joining("; "))) + ".")
                .collect(Collectors.joining());
        out.add(new Answer("Which tests and checks ran on exactly these files, with what result?", (agents == 0 ? "No agent commit, so no record of a test run."
                : "The kit's verify passed on exactly the files of " + passed + " of " + count(agents, "agent commit", "agent commits") + ". "
                        + (since > 0 ? since + " more had passed before only documents changed. " : "")
                        + (before > 0 ? "The last test run before " + before + " of them had failed. " : "") + "Which tests it ran is not recorded.")
                + checks, agents == 0 && checks.isEmpty() ? "not recorded" : (agents == 0 ? "" : "record in the commit") + (checks.isEmpty() ? "" : (agents == 0 ? "" : "; ") + "git host"),
                agents == 0 && checks.isEmpty() ? "no" : "part"));

        String said = "Which rule or answer said by a person decided this?";
        out.add(lessons.isEmpty() ? new Answer(said, "Not recorded. What was said in a conversation is in the repository only where somebody wrote it down.", "not recorded", "no")
                : new Answer(said, "These lines are what the range adds to " + Setup.LESSONS + ", where what a person tells an agent is to be written down. They are shown "
                        + "as the file holds them: that a person said them is not checked, and what else was said is not recorded.", "commits", "part", lessons));

        List<Commit> judged = where(current, c -> c.record().off() >= 0);
        out.add(new Answer("Was a check skipped, weakened or switched off?", judged.isEmpty() ? "Not known."
                : "In " + count(judged.size(), "record", "records") + ": tests switched off " + judged.stream().mapToInt(c -> c.record().off()).sum()
                        + ", secret checks waived " + judged.stream().mapToInt(c -> c.record().waived()).sum()
                        + ", guardrail files changed " + judged.stream().mapToInt(c -> c.record().guardrail()).sum() + ". "
                        + (agents > judged.size() ? "Not known for " + count(agents - judged.size(), "other agent commit", "other agent commits") + ". " : "")
                        + "Not counted again here: a fixup or a squash can leave them short. A hook that was skipped leaves no line at all.",
                judged.isEmpty() ? "not recorded" : "record in the commit", judged.isEmpty() ? "no" : "part", deletions(commits)));

        out.add(new Answer("Which rules and guard were in force?", recorded.isEmpty() ? "Not known."
                : tally(recorded, c -> c.record().rules()) + ". Settings outside the repository are not recorded.",
                recorded.isEmpty() ? "not recorded" : "record in the commit", recorded.isEmpty() ? "no" : "part"));

        out.add(new Answer("Can the record be changed or dropped without anybody noticing?",
                "Yes, until others hold the history. A changed message gives a new commit id, which only somebody who has the old one can see; a squash or an amend "
                        + "can drop the lines. A branch on the host that refuses a force push keeps them: whether this one does was not checked.",
                "how git works", "yes"));
        return out;
    }

    // How the calls that needed a yes ended, over the sessions: of each the record that counted most.
    private static String needed(Collection<Rec> sessions) {
        int all = 0, allowed = 0, not = 0, unrecorded = 0, unknown = 0;
        Set<String> kinds = new LinkedHashSet<>();
        for (Rec r : sessions) {
            all += r.asked();
            if (r.kinds().isEmpty()) unrecorded += r.asked();
            else {
                kinds.addAll(List.of(r.kinds().split(", ")));
                if (r.allowed() < 0) unknown += r.asked();
                else {
                    allowed += r.allowed();
                    not += r.asked() - r.allowed();
                }
            }
        }
        if (all == 0) return "; none needed a person's yes in these sessions. ";
        List<String> ended = new ArrayList<>();
        if (unrecorded == all) ended.add("outcome not recorded");
        else if (unknown == all) ended.add("outcome not known");
        else {
            if (all > unrecorded + unknown) ended.add(allowed + " allowed, " + not + " not allowed");
            if (unrecorded > 0) ended.add("outcome not recorded for " + unrecorded);
            if (unknown > 0) ended.add((unrecorded > 0 ? "" : "outcome ") + "not known for " + unknown);
        }
        return ". " + count(all, "call", "calls") + " needed a person's yes in these sessions" + (kinds.isEmpty() ? "" : " (" + String.join(", ", kinds) + ")") + ": "
                + String.join(", ", ended) + ". ";
    }

    private static List<String> deletions(List<Commit> commits) {
        List<Commit> deleting = where(commits, c -> deleted(c) > 0);
        if (deleting.isEmpty()) return List.of();
        return List.of(DELETED + deleting.stream().mapToLong(Audit::deleted).sum() + " (" + deleting.stream().limit(6).map(Commit::shortId).collect(Collectors.joining(", "))
                + (deleting.size() > 6 ? ", ..." : "") + ")");
    }

    private static boolean keys(String text, boolean subject, Set<String> into) {
        boolean bare = Ctx.cfg.projectKeys().isEmpty();
        Matcher m = (bare && subject ? SUBJECT_KEY : Ctx.cfg.keyPattern()).matcher(text);
        boolean any = false;
        while (m.find()) {
            if (bare && NO_TICKET.matcher(m.group()).matches()) continue;
            into.add(m.group());
            any = true;
        }
        return any;
    }

    private static int sum(Map<String, Integer> counts) {
        return counts.values().stream().mapToInt(Integer::intValue).sum();
    }

    private static String tally(List<Commit> commits, Function<Commit, String> of) {
        Map<String, Long> n = commits.stream().collect(Collectors.groupingBy(of, LinkedHashMap::new, Collectors.counting()));
        return n.entrySet().stream().map(e -> e.getKey() + " (" + count(e.getValue(), "commit", "commits") + ")").collect(Collectors.joining(", "));
    }
}
