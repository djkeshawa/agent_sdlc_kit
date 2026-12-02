package sdlc.check;

import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitOption;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import sdlc.check.JUnitXml.Status;
import sdlc.check.MandateVerdict.Line;
import sdlc.check.MandateVerdict.State;
import sdlc.check.Runner.FileRun;
import sdlc.core.Config;
import sdlc.core.Ctx;
import sdlc.core.Git;
import sdlc.core.Trusted;
import sdlc.core.UsageException;
import sdlc.mandate.Mandate;
import sdlc.util.Proc;
import sdlc.util.SafeOut;

// sdlc check --pr-report, the second job of a pull request's check: it never runs the pull request's code. It reads git objects, and the test
// reports of the pull request's own build as data. The base comes from the event, the rules from the tip of the base branch.
final class PrReport {
    private PrReport() {}

    static final String ADVISORY = "> **ADVISORY.** This report does not block a merge, and no saving in review effort is claimed from it.";
    static final String NOT_TRUSTWORTHY = "> **NOT TRUSTWORTHY FOR THIS PULL REQUEST.** The change touches files that decide how this report is made or what it is checked against:";
    static final String NO_MANDATE = "No mandate is declared in this pull request.";
    static final String BODY = "SDLC_PR_BODY";
    private static final String CANDIDATE = "From the candidate's own build, which ran the pull request's code; not protected.";
    private static final Set<String> OPTIONS = Set.of("pr-report", "mandate", "reports", "out");
    private static final Pattern DECLARED = Pattern.compile("(?i)\\s*mandate\\s*:\\s*(\\S+)\\s*");
    private static final Pattern PACKAGE = Pattern.compile("\\s*package\\s+([\\p{L}\\p{N}_$.]+)\\s*;?\\s*");
    private static final Pattern JVM = Pattern.compile(".*\\.(java|kt|groovy|scala)");

    // The bounds of a folder of test reports, which the pull request's build wrote: files, bytes of one file, bytes of all, folder depth.
    static final int MAX_FILES = 10_000;
    static final long MAX_FILE_BYTES = 50L << 20, MAX_TOTAL_BYTES = 500L << 20;
    static int maxFiles = MAX_FILES;
    static long maxFileBytes = MAX_FILE_BYTES, maxTotalBytes = MAX_TOTAL_BYTES;
    private static final int MAX_DEPTH = 16;
    private static final int MAX_TEXT = 300;
    private static final int MAX_NAMES = 5;

    record Declared(String id, String where) {}

    record Reports(List<JUnitXml.Case> cases, int read, List<String> problems) {}

    static int run(Map<String, String> opt) {
        for (String k : opt.keySet()) {
            if (!OPTIONS.contains(k)) throw new UsageException("--" + k + " does not go with --pr-report: the base comes from the pull request event, and the report runs no test");
        }
        if (!opt.get("pr-report").equals("true")) throw new UsageException("--pr-report takes no value, not '" + opt.get("pr-report") + "'");
        String reports = value(opt, "reports", "--reports takes the folder that holds the test reports of the pull request's own build");
        String out = value(opt, "out", "--out takes the file to write the report to");
        String event = Trusted.eventBase();
        if (event.isEmpty()) {
            throw new UsageException("--pr-report takes the base branch from the pull request event only, and none is set: set " + String.join(", ", Trusted.BASE_VARIABLES)
                    + " (the first that is set counts)");
        }
        Declared id = declared(opt.get("mandate"), Trusted.env.apply(BODY));
        String ref = Trusted.baseRef(), name = Trusted.shortName(ref);
        if (!Git.refExists(ref + "^{commit}")) throw new UsageException("the base branch " + name + " is not in this checkout: fetch it first (git fetch origin " + event + ")");
        if (!Git.refExists("HEAD^{commit}")) throw new UsageException("this checkout has no commit");
        Proc mb = Proc.run(Ctx.root, "git", "merge-base", ref, "HEAD");
        if (!mb.ok() || mb.out().isBlank()) throw new UsageException("this checkout has no commit in common with " + name + " (a shallow clone?): fetch more history");
        String base = mb.out().strip(), tip = rev(ref + "^{commit}"), head = rev("HEAD^{commit}");
        Config rules = Trusted.config(ref);
        Ctx.cfg = rules != null ? rules : Config.parse("stack: java-maven\n");
        Change change = Change.between(base, name, rev("HEAD^{tree}"));

        List<String> md = new ArrayList<>();
        md.add(ADVISORY);
        List<String> steering = steering(change);
        if (!steering.isEmpty()) {
            md.add("");
            md.add(NOT_TRUSTWORTHY);
            for (String f : steering) md.add("> - " + code(f));
        }
        md.add("");
        if (id == null) md.add(NO_MANDATE);
        else report(md, id, change, name, variable(), tip, head, rules != null, reports);
        write(out, String.join("\n", md) + "\n");
        return 0;
    }

    private static void report(List<String> md, Declared id, Change change, String name, String variable, String tip, String head, boolean rules, String reports) {
        md.add("## sdlc check: report on a pull request");
        md.add("");
        md.add("- base: " + code(name) + " at " + brief(tip) + ", named by " + variable + "; the change is read from the merge base " + brief(change.base) + " to "
                + brief(head) + ", committed files only");
        md.add("- rules: .agent/sdlc.yml and .agent/org.yml as they are at " + brief(tip) + (rules ? "" : " (there is no .agent/sdlc.yml there, so the defaults)"));
        md.add("- run: nothing of the pull request; git objects and test reports are read as data");
        md.add("- changed: " + change.files.size() + " file" + (change.files.size() == 1 ? "" : "s"));
        md.add("");
        md.add("### Mandate " + code(id.id()));
        md.add("");
        md.add("- " + id.where());
        String rel = Mandate.DIR + "/" + id.id() + ".json";
        Mandate.Loaded read;
        try {
            read = atHead(change.head, id.id(), rel);
        } catch (UsageException e) {
            md.add("- " + code(rel) + ": " + code(e.getMessage()));
            return;
        }
        Mandate m = read.mandate();
        md.add("- file: " + code(rel) + " as the pull request has it, blob " + read.blob());
        md.add("- intent: " + code(m.intent()));
        md.add("- approval: not checked in this report");
        md.add("");
        md.add("### Scope");
        md.add("");
        List<String> outside = MandateVerdict.outside(m, change);
        if (outside.isEmpty()) {
            md.add("Every changed file is inside the mandate's scope.paths (the mandate's own file is not counted). The approval is not checked, so this does not say that the change "
                    + "is inside an approved mandate.");
        } else {
            md.add("**OUTSIDE**: " + outside.size() + (outside.size() == 1 ? " changed file is" : " changed files are") + " not covered by the mandate:");
            md.add("");
            for (String f : outside) md.add("- " + code(f));
        }
        md.add("");
        Reports r = null;
        if (reports != null) {
            r = reports(Path.of(reports));
            md.add("### Test reports");
            md.add("");
            md.add("- " + code(reports) + ": " + r.read() + " report file" + (r.read() == 1 ? "" : "s") + " read, " + r.cases().size() + " test" + (r.cases().size() == 1 ? "" : "s") + " in them");
            for (String p : r.problems()) md.add("- " + p);
            md.add("");
        }
        md.add("### Evidence");
        md.add("");
        List<Line> lines = lines(m, change, r);
        for (Line l : lines) {
            md.add("- **" + l.state().word + "** " + l.what() + ". " + (l.independent() ? "Read from git." : CANDIDATE));
            for (String d : l.details()) md.add("  - " + d);
        }
        md.add("");
        md.add("### What this report does not say");
        md.add("");
        md.add("- that the change is correct: the tests and the code come from the same author");
        md.add("- that the mandate was approved: the approval is not checked, and the mandate is read from the pull request itself");
        md.add("- that a test result is true: the build that wrote the reports ran the pull request's own code, which can write any result");
        if (lines.stream().anyMatch(l -> l.state() == State.UNKNOWN || l.state() == State.NOT_RUN)) md.add("- anything about an obligation marked unknown or not run");
        if (m.apis() != null) md.add("- whether the change keeps to scope.apis: this version does not check it");
    }

    private static List<Line> lines(Mandate m, Change change, Reports r) {
        MandateVerdict.FromGit git = MandateVerdict.fromGit(m, change);
        List<Line> lines = new ArrayList<>();
        for (Line l : git.lines()) lines.add(new Line(l.state(), l.what(), l.independent(), l.details().stream().map(PrReport::code).toList()));
        if (r == null || git.build() != State.SATISFIED) {
            State s = r == null ? State.NOT_RUN : State.UNKNOWN;
            List<String> why = List.of(r == null ? "no test reports were given (--reports)" : MandateVerdict.buildWhy(git.changed()));
            lines.add(new Line(s, MandateVerdict.SCENARIOS, false, why));
            if (!m.mustStayTrue().isEmpty()) lines.add(new Line(s, MandateVerdict.TRUTHS, false, why));
        } else {
            lines.add(scenarios(m, change, r));
            if (!m.mustStayTrue().isEmpty()) lines.add(truths(m, change, r));
        }
        lines.add(new Line(State.NOT_RUN, MandateVerdict.WITNESS, false,
                List.of("it needs runs of the change's own tests before the change and after it, and this report runs nothing")));
        return lines;
    }

    private static Line scenarios(Mandate m, Change change, Reports r) {
        List<String> detail = new ArrayList<>();
        boolean bad = false, unknown = false;
        int passed = 0;
        for (Mandate.Scenario s : m.scenarios()) {
            FileRun run = runOf(r, change, s.path());
            State st = MandateVerdict.outcome(run, s.path(), s.name());
            if (st == State.SATISFIED) passed++;
            bad |= st == State.VIOLATED;
            unknown |= st == State.UNKNOWN;
            detail.add(code(s.toString()) + " " + said(run, s.path(), s.name()));
        }
        unread(detail, r);
        return new Line(bad ? State.VIOLATED : unknown ? State.UNKNOWN : State.SATISFIED,
                MandateVerdict.SCENARIOS + ": " + passed + " of " + m.scenarios().size() + ", in the one run after the change that the reports hold", false, detail);
    }

    private static Line truths(Mandate m, Change change, Reports r) {
        List<String> detail = new ArrayList<>();
        boolean bad = false;
        int after = 0;
        for (Mandate.Truth t : m.mustStayTrue()) {
            String said = code(t.is()) + ", " + code(t.test()) + ": ";
            if (MandateVerdict.blobAt(change.head, t.test()) == null) {
                detail.add(said + "was deleted by the change, so it does not run after it");
                continue;
            }
            FileRun run = runOf(r, change, t.test());
            State a = MandateVerdict.outcome(run, t.test(), "");
            bad |= a == State.VIOLATED;
            if (a == State.SATISFIED) {
                after++;
                detail.add(said + "passed after the change; whether it passed before the change needs a run before it, which this report does not make");
            } else {
                detail.add(said + said(run, t.test(), "") + (a == State.VIOLATED ? " after the change" : ""));
            }
        }
        unread(detail, r);
        return new Line(bad ? State.VIOLATED : State.UNKNOWN, MandateVerdict.TRUTHS + ": " + after + " of " + m.mustStayTrue().size()
                + " pass after the change, and whether they passed before it is not known here", false, detail);
    }

    private static void unread(List<String> detail, Reports r) {
        if (!r.problems().isEmpty()) {
            detail.add(r.problems().size() + (r.problems().size() == 1 ? " entry" : " entries") + " of the reports folder could not be read (see Test reports): a result in "
                    + (r.problems().size() == 1 ? "it" : "them") + " is not counted");
        }
    }

    // What the reports say of one test file, or of one test in it: passed, failed, skipped, or not in the reports.
    private static String said(FileRun run, String path, String name) {
        if (run.problem() != null) return run.problem();
        List<JUnitXml.Case> cases = MandateVerdict.cases(run, path, name);
        if (cases.isEmpty()) return code(MandateVerdict.why(run, path, name));
        List<JUnitXml.Case> failed = cases.stream().filter(c -> c.status() == Status.FAILED || c.status() == Status.ERRORED).toList();
        if (!failed.isEmpty()) {
            String which = name.isEmpty() ? " (" + String.join(", ", failed.stream().limit(MAX_NAMES).map(c -> code(c.name())).toList())
                    + (failed.size() > MAX_NAMES ? " and " + (failed.size() - MAX_NAMES) + " more" : "") + ")" : "";
            return "failed" + which + ": " + code(MandateVerdict.why(run, path, name));
        }
        if (cases.stream().anyMatch(c -> c.status() == Status.SKIPPED)) return "skipped";
        if (cases.stream().anyMatch(JUnitXml.Case::retried)) return "passed only when the build ran it again";
        if (run.retriesUnknown() != null) return "passed, but " + run.retriesUnknown();
        return "passed";
    }

    // The reported cases of one test file. A JVM file's are those of its class, named by its package line and its file name, and of the classes nested
    // in it; any other file's are those whose suite is its path, or the end of its path (a runner reports paths from the folder of its own project).
    static FileRun runOf(Reports r, Change change, String path) {
        List<JUnitXml.Case> mine;
        String retries = null;
        if (JVM.matcher(path).matches()) {
            String cls = jvmClass(change.head, path);
            if (cls == null) return FileRun.failed("is not in the pull request, so no report is its");
            mine = r.cases().stream().filter(c -> c.suite().equals(cls) || c.suite().startsWith(cls + "$")).toList();
        } else {
            mine = r.cases().stream().filter(c -> {
                String suite = c.suite().replace('\\', '/');
                return !suite.isEmpty() && (path.equals(suite) || path.endsWith("/" + suite));
            }).toList();
            retries = "a JUnit report does not say whether a test passed only when it was run again";
        }
        if (mine.isEmpty()) return FileRun.failed("is not in the test reports");
        return new FileRun(mine, null, false, retries);
    }

    private static String jvmClass(String head, String path) {
        String text = Trusted.read(head, path);
        if (text == null) return null;
        String file = path.substring(path.lastIndexOf('/') + 1);
        String simple = file.substring(0, file.lastIndexOf('.'));
        for (String line : text.split("\\R")) {
            Matcher m = PACKAGE.matcher(line);
            if (m.matches()) return m.group(1) + "." + simple;
        }
        return simple;
    }

    // Every regular .xml file under the folder, as data: no link is followed, nothing past the bounds is read, and a file that cannot be read is a line.
    static Reports reports(Path dir) {
        List<JUnitXml.Case> cases = new ArrayList<>();
        List<String> problems = new ArrayList<>();
        if (Files.isSymbolicLink(dir)) {
            problems.add(code(dir.toString()) + ": the folder is a link, so it was not read");
            return new Reports(cases, 0, problems);
        }
        if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) {
            problems.add(code(dir.toString()) + ": there is no such folder");
            return new Reports(cases, 0, problems);
        }
        List<Path> found = new ArrayList<>();
        Path root;
        try {
            root = dir.toRealPath();
            Files.walkFileTree(root, EnumSet.noneOf(FileVisitOption.class), MAX_DEPTH, new SimpleFileVisitor<Path>() {
                @Override
                public FileVisitResult visitFile(Path f, BasicFileAttributes a) {
                    if (a.isSymbolicLink()) problems.add(code(rel(root, f)) + ": a link, not followed");
                    else if (a.isDirectory()) problems.add(code(rel(root, f)) + ": deeper than " + MAX_DEPTH + " folders, not read");
                    else if (a.isRegularFile() && String.valueOf(f.getFileName()).toLowerCase(Locale.ROOT).endsWith(".xml")) found.add(f);
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFileFailed(Path f, IOException e) {
                    problems.add(code(rel(root, f)) + ": could not be read (" + code(String.valueOf(e.getMessage())) + ")");
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException e) {
            problems.add(code(dir.toString()) + ": could not be read (" + code(String.valueOf(e.getMessage())) + ")");
            return new Reports(cases, 0, problems);
        }
        found.sort(null);
        int read = 0;
        long total = 0;
        for (Path f : found) {
            String rel = rel(root, f);
            if (read >= maxFiles) {
                problems.add("more than " + maxFiles + " report files: the rest were not read");
                break;
            }
            try (InputStream in = Files.newInputStream(f, LinkOption.NOFOLLOW_LINKS)) {
                byte[] bytes = in.readNBytes((int) Math.min(maxFileBytes + 1, Integer.MAX_VALUE - 8));
                if (bytes.length > maxFileBytes) {
                    problems.add(code(rel) + ": larger than " + size(maxFileBytes) + ", not read");
                    continue;
                }
                if (total + bytes.length > maxTotalBytes) {
                    problems.add("the report files are larger than " + size(maxTotalBytes) + " together: " + code(rel) + " and the rest were not read");
                    break;
                }
                total += bytes.length;
                cases.addAll(JUnitXml.read(bytes, rel));
                read++;
            } catch (IOException | RuntimeException | StackOverflowError e) {
                problems.add(code(rel) + ": could not be read (" + code(String.valueOf(e.getMessage())) + ")");
            }
        }
        return new Reports(cases, read, problems);
    }

    private static String size(long bytes) {
        return bytes >= 1L << 20 ? (bytes >> 20) + " MB" : bytes + " bytes";
    }

    private static String rel(Path root, Path f) {
        return root.relativize(f).toString().replace('\\', '/');
    }

    // The files that decide how this report is made or what it checks against: the workflow, a Jenkinsfile, the rules, the mandates.
    static List<String> steering(Change change) {
        List<String> out = new ArrayList<>();
        for (Change.File f : change.files) {
            String p = f.path().toLowerCase(Locale.ROOT);
            String file = p.substring(p.lastIndexOf('/') + 1);
            if (p.startsWith(".github/workflows/") || file.startsWith("jenkinsfile") || p.equals(".agent/sdlc.yml") || p.equals(".agent/org.yml")
                    || p.startsWith(Mandate.DIR + "/")) out.add(f.path());
        }
        return out;
    }

    // The id from --mandate, else from the first line of the pull request's text that says "Mandate: <ID>"; never from the branch's name.
    static Declared declared(String option, String body) {
        String said = null;
        if (body != null) {
            for (String line : body.split("\\R")) {
                Matcher m = DECLARED.matcher(line);
                if (m.matches()) {
                    said = m.group(1);
                    break;
                }
            }
        }
        if (option != null) {
            if (option.equals("true")) throw new UsageException("--mandate takes the id of a mandate");
            Mandate.requireId(option);
        }
        if (said != null) {
            try {
                Mandate.requireId(said);
            } catch (UsageException e) {
                throw new UsageException("the pull request text declares a mandate that is not valid: " + e.getMessage());
            }
        }
        if (option != null && said != null && !option.equals(said)) throw new UsageException("--mandate " + option + " and the pull request text (Mandate: " + said + ") name different mandates");
        if (option != null) return new Declared(option, said != null ? "named with --mandate and in the pull request text" : "named with --mandate");
        return said == null ? null : new Declared(said, "declared in the pull request text");
    }

    // The mandate as the pull request has it, read as a blob of the head: never the working tree's file.
    static Mandate.Loaded atHead(String head, String id, String rel) {
        Proc ls = Proc.run(Ctx.root, "git", "ls-tree", "-z", head, "--", rel);
        if (!ls.ok()) throw new UsageException("cannot be read (git ls-tree: " + ls.err().strip() + ")");
        if (ls.out().isEmpty()) throw new UsageException("is not in this pull request");
        String[] entry = ls.out().substring(0, ls.out().indexOf('\t') < 0 ? ls.out().length() : ls.out().indexOf('\t')).split(" ");
        if (entry.length < 3) throw new UsageException("cannot be read (git ls-tree said " + ls.out().strip() + ")");
        if (entry[0].equals("120000")) throw new UsageException("is a link. A mandate is a file of its own.");
        if (!entry[1].equals("blob")) throw new UsageException("is not a file");
        String blob = entry[2];
        Proc size = Proc.run(Ctx.root, "git", "cat-file", "-s", blob);
        if (!size.ok()) throw new UsageException("cannot be read (git cat-file: " + size.err().strip() + ")");
        if (Long.parseLong(size.out().strip()) > Mandate.MAX_BYTES) throw new UsageException("is larger than " + Mandate.MAX_BYTES / 1024 + " KB. A mandate is one page.");
        Proc text = Proc.run(Ctx.root, "git", "cat-file", "blob", blob);
        if (!text.ok()) throw new UsageException("cannot be read (git cat-file: " + text.err().strip() + ")");
        if (!Mandate.blobOf(Ctx.root, text.out()).equals(blob)) throw new UsageException("is not UTF-8 text.");
        List<String> problems = Mandate.problems(id, text.out());
        if (!problems.isEmpty()) throw new UsageException("is not a valid mandate: " + String.join("; ", problems));
        return new Mandate.Loaded(Mandate.parse(id, text.out()), text.out(), blob);
    }

    // Text of the pull request, its build or its reports, put where Markdown reads nothing in it: no line break, no character that is not printed,
    // in a code span whose fence is longer than any run of backticks in the text.
    static String code(String text) {
        String t = text.codePointCount(0, text.length()) > MAX_TEXT ? text.substring(0, text.offsetByCodePoints(0, MAX_TEXT)) + "..." : text;
        StringBuilder clean = new StringBuilder(t.length());
        t.codePoints().forEach(c -> clean.appendCodePoint(c == '\n' || c == '\r' || c == '\t' || SafeOut.unprintable(c) ? '?' : c));
        int longest = 0, run = 0;
        for (int i = 0; i < clean.length(); i++) {
            run = clean.charAt(i) == '`' ? run + 1 : 0;
            longest = Math.max(longest, run);
        }
        String fence = "`".repeat(longest + 1);
        boolean pad = clean.length() == 0 || clean.charAt(0) == '`' || clean.charAt(clean.length() - 1) == '`' || clean.charAt(0) == ' ' && clean.charAt(clean.length() - 1) == ' ';
        return fence + (pad ? " " : "") + clean + (pad ? " " : "") + fence;
    }

    private static String value(Map<String, String> opt, String key, String what) {
        String v = opt.get(key);
        if (v == null) return null;
        if (v.equals("true") || v.isBlank()) throw new UsageException(what);
        return v;
    }

    private static String variable() {
        for (String v : Trusted.BASE_VARIABLES) {
            String s = Trusted.env.apply(v);
            if (s != null && !s.isBlank()) return v;
        }
        return "";
    }

    private static String rev(String ref) {
        Proc p = Proc.run(Ctx.root, "git", "rev-parse", "--verify", "-q", ref);
        if (!p.ok() || p.out().isBlank()) throw new UsageException("git rev-parse " + ref + " failed: " + p.err().strip());
        return p.out().strip();
    }

    private static String brief(String sha) {
        return sha.length() > 12 ? sha.substring(0, 12) : sha;
    }

    private static void write(String file, String text) {
        String clean = SafeOut.clean(text);
        if (file == null) {
            PrintStream out = SafeOut.stream(System.out);
            out.print(clean);
            out.flush();
            return;
        }
        Path f = Path.of(file);
        try {
            Files.writeString(f, clean, StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
        } catch (IOException e) {
            throw new UsageException("cannot write the report to " + file + (Files.isSymbolicLink(f) ? ": it is a link, and a report is not written through one" : ": " + e.getMessage()));
        }
        SafeOut.stream(System.out).println("sdlc check --pr-report: the report is in " + file);
    }
}
