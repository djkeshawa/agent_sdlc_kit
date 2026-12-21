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
import java.util.Arrays;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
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
// reports of the pull request's own build as data. The base comes from the event, the rules and the mandate from the tip of the base branch.
final class PrReport {
    private PrReport() {}

    static final String ADVISORY = "> **ADVISORY.** This report does not block a merge, and no saving in review effort is claimed from it.";
    static final String NOT_TRUSTWORTHY = "> **NOT TRUSTWORTHY FOR THIS PULL REQUEST.**";
    static final String STEERING = "the change touches files that decide how this report is made or what it is checked against:";
    static final String TOOL = "the change touches the sdlc tool in the checkout, its hooks, or the settings, skills, commands and MCP servers of the agents. "
            + "This report ran none of them. After a merge the team's machines run them:";
    static final String SUBMODULE = "the change adds, moves or removes a submodule. Its files are not in this pull request and this report cannot read them; "
            + "after a submodule update the team's machines hold them:";
    static final String NO_MANDATE = "No mandate is declared in this pull request.";
    static final String BODY = "SDLC_PR_BODY";
    private static final String CANDIDATE = "From the candidate's own build, which ran the pull request's code; not protected.";
    private static final Set<String> OPTIONS = Set.of("pr-report", "mandate", "reports", "out", "pull", "reviews", "events", "commits");
    private static final String NO_REPLACE = "GIT_NO_REPLACE_OBJECTS";
    static final int MAX_REVIEWS = 20;
    private static final Pattern DECLARED = Pattern.compile("(?i)\\s*mandate\\s*:\\s*(\\S+)\\s*");
    private static final Pattern PACKAGE = Pattern.compile("\\s*package\\s+([\\p{L}\\p{N}_$.]+)\\s*;?\\s*");
    private static final Pattern PACKAGE_WORD = Pattern.compile("\\s*package\\b.*");
    private static final Pattern JVM = Pattern.compile(".*\\.(java|kt|groovy|scala)");

    // The bounds of a folder of test reports, which the pull request's build wrote: report files opened, bytes of one file, bytes of all,
    // entries looked at, folder depth; and the lines of what could not be read that the report shows.
    static final int MAX_FILES = 10_000;
    static final long MAX_FILE_BYTES = 50L << 20, MAX_TOTAL_BYTES = 500L << 20;
    static int maxFiles = MAX_FILES;
    static long maxFileBytes = MAX_FILE_BYTES, maxTotalBytes = MAX_TOTAL_BYTES;
    static boolean sizeHints = true;
    private static final int MAX_ENTRIES = 100_000;
    private static final int MAX_DEPTH = 16;
    static final int MAX_SHOWN = 50;
    private static final int MAX_TEXT = 300;
    private static final int MAX_NAMES = 5;

    // problem: the id the pull request's text declares is not an id, and why.
    record Declared(String id, String where, String problem) {}

    // shown: at most MAX_SHOWN of the entries that could not be read; unread: how many there were.
    record Reports(List<JUnitXml.Case> cases, int read, List<String> shown, int unread) {}

    // The mandate this report uses, and where it comes from. untrusted: why the mandate makes the report not trustworthy, or null.
    record Source(Mandate.Loaded read, List<String> said, String untrusted, String problem) {}

    // The obligations as the report states them, and the state of obligation 2 (build files and test configuration) as git gave it.
    record Evidence(List<Line> lines, State build) {}

    // The files the CI fetched from the code host (--pull, --reviews, --events, --commits), each null where it is not given.
    record Host(Path pull, Path reviews, Path events, Path commits) {
        boolean given() {
            return pull != null || reviews != null || events != null || commits != null;
        }
    }

    // What the report judged, before a word of it is printed. tip and head are commits, change.base the merge base; rules is null where the base
    // tip has no .agent/sdlc.yml. steering holds the reasons of the label. id is null where no mandate is declared; source is null where none is
    // read; outside, reports, evidence and rule are null where no mandate could be read, and reports where --reports (folder) is not given.
    // rule: what the approval rule says of the host's files, not run where none is given; the report acts on approval() only.
    record Judged(String name, String variable, String tip, String head, Config rules, Change change, Map<String, List<String>> steering, Declared id,
            Source source, List<String> outside, String folder, Reports reports, Evidence evidence, Host host, Approval.Outcome rule) {
        boolean untrusted() {
            return !steering.isEmpty() || source != null && source.untrusted() != null;
        }

        // The approval the report acts on: the rule's, held under the cap of this version. null where no mandate is read.
        Approval approval() {
            return rule == null ? null : cap(rule.approval());
        }

        // The mandate's own file, relative to the root; null where no mandate is read.
        String file() {
            return source == null ? null : PrReport.file(id.id());
        }
    }

    static int run(Map<String, String> opt) {
        for (String k : opt.keySet()) {
            if (!OPTIONS.contains(k)) throw new UsageException("--" + k + " does not go with --pr-report: the base comes from the pull request event, and the report runs no test");
        }
        if (!opt.get("pr-report").equals("true")) throw new UsageException("--pr-report takes no value, not '" + opt.get("pr-report") + "'");
        String reports = value(opt, "reports", "--reports takes the folder that holds the test reports of the pull request's own build");
        String out = value(opt, "out", "--out takes the file to write the report to");
        Host host = new Host(hostFile(opt, "pull", "--pull takes the file of the pull request as the host gives it (GET /pulls/{n}, or the event payload)"),
                hostFile(opt, "reviews", "--reviews takes the file of the pull request's reviews as the host gives them (GET /pulls/{n}/reviews, every page)"),
                hostFile(opt, "events", "--events takes the file of the pull request's events as the host gives them (GET /issues/{n}/events, every page)"),
                hostFile(opt, "commits", "--commits takes the file of the host's attribution of each commit of the pull request"));
        // a wrong set of them is the usage error the rule says, whether a mandate is read or not
        if ((host.pull() == null) != (host.reviews() == null) || host.pull() == null && host.given()) {
            Approval.of(host.pull(), host.reviews(), host.events(), host.commits(), null);
        }
        String replace = Proc.ENV.get(NO_REPLACE);
        // a replace ref of the checkout would show another commit or tree than the pull request's: the rules, the mandate, the change
        Proc.ENV.put(NO_REPLACE, "1");
        try {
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
            if (out != null) {
                String link = throughLink(Path.of(out));
                if (link != null) throw new UsageException("--out " + out + " " + link + ": the report is not written there");
            }
            write("--pr-report", out, String.join("\n", print(judge(id, ref, name, mb.out().strip(), reports, host))) + "\n");
        } finally {
            if (replace == null) Proc.ENV.remove(NO_REPLACE);
            else Proc.ENV.put(NO_REPLACE, replace);
        }
        return 0;
    }

    // Everything the report judges, read in the order the report needs it; it prints nothing, and nothing but git starts.
    static Judged judge(Declared id, String ref, String name, String base, String folder, Host host) {
        String tip = rev(ref + "^{commit}"), head = rev("HEAD^{commit}");
        Config rules = rules(ref, name), atTip = rules != null ? rules : Config.parse("stack: java-maven\n");
        Ctx.cfg = atTip;
        Change change = Change.between(base, name, rev("HEAD^{tree}"));
        Source source = id == null || id.problem() != null ? null : source(ref, change.head, id.id());
        Map<String, List<String>> steering = steering(change);
        if (source == null || source.problem() != null) {
            return new Judged(name, variable(), tip, head, rules, change, steering, id, source, null, folder, null, null, host, null);
        }
        Mandate m = source.read().mandate();
        List<String> outside = MandateVerdict.outside(m, change);
        Reports r = folder == null ? null : reports(Path.of(folder));
        Evidence evidence = lines(m, change, r);
        Approval.Outcome rule = Approval.of(host.pull(), host.reviews(), host.events(), host.commits(), ground(ref, head, id.id(), m, atTip));
        return new Judged(name, variable(), tip, head, rules, change, steering, id, source, outside, folder, r, evidence, host, rule);
    }

    // What the reviews are judged against: the base branch and the event's name for it, the head this report reads, the mandate's id and its locks as
    // the report reads them, and the lists of the rules at the tip of the base branch, never the pull request's.
    private static Approval.Ground ground(String ref, String head, String id, Mandate m, Config atTip) {
        List<String> kept = new ArrayList<>(atTip.list("paths.protected"));
        kept.addAll(atTip.list("paths.ask"));
        return new Approval.Ground(ref, Trusted.eventBase(), head, id, m.locked(), atTip.list("paths.test"), atTip.list("paths.main"), kept, atTip.list("gates.botAccounts"));
    }

    // The cap of this version: the report acts on no approval yet. Where a review counts by the rule, the result stays unknown and says which.
    static Approval cap(Approval a) {
        if (a.state() != State.SATISFIED) return a;
        return new Approval(State.UNKNOWN, a.basis(), "a review counts by the rule, and this version of the report does not act on it yet: " + a.reason());
    }

    // The report's text, made from what was judged only.
    static List<String> print(Judged j) {
        List<String> md = new ArrayList<>();
        md.add(ADVISORY);
        if (j.untrusted()) {
            md.add("");
            md.add(NOT_TRUSTWORTHY);
            for (Map.Entry<String, List<String>> why : j.steering().entrySet()) {
                md.add("> - " + why.getKey());
                List<String> files = why.getValue();
                for (String f : files.subList(0, Math.min(files.size(), MAX_SHOWN))) md.add(">   - " + code(f));
                if (files.size() > MAX_SHOWN) md.add(">   - and " + (files.size() - MAX_SHOWN) + " more");
            }
            if (j.source() != null && j.source().untrusted() != null) md.add("> - " + j.source().untrusted());
        }
        md.add("");
        Declared id = j.id();
        if (id == null) md.add(NO_MANDATE);
        else if (id.problem() != null) md.add("The pull request's text declares the mandate " + code(id.id()) + ", which is not a valid id: " + code(id.problem()) + ".");
        else report(md, j);
        return md;
    }

    // The rules at the tip of the base branch; text there that is not valid is a usage error that says where, as nothing can be judged without them.
    static Config rules(String ref, String name) {
        try {
            return Trusted.config(ref);
        } catch (Config.Invalid e) {
            throw new UsageException(e.file + " at the tip of the base branch " + name + " is not valid: " + e.reason);
        }
    }

    private static void report(List<String> md, Judged j) {
        Change change = j.change();
        md.add("## sdlc check: report on a pull request");
        md.add("");
        md.add("- base: " + code(j.name()) + " at " + brief(j.tip()) + ", named by " + j.variable() + "; the change is read from the merge base " + brief(change.base) + " to "
                + brief(j.head()) + ", committed files only");
        md.add("- rules: .agent/sdlc.yml and .agent/org.yml as they are at " + brief(j.tip()) + (j.rules() != null ? "" : " (there is no .agent/sdlc.yml there, so the defaults)"));
        md.add("- run: nothing of the pull request; git objects and test reports are read as data");
        md.add("- changed: " + change.files.size() + " file" + (change.files.size() == 1 ? "" : "s"));
        md.add("");
        md.add("### Mandate " + code(j.id().id()));
        md.add("");
        md.add("- " + j.id().where());
        for (String s : j.source().said()) md.add("- " + s);
        if (j.source().problem() != null) return;
        Mandate m = j.source().read().mandate();
        md.add("- intent: " + code(m.intent()));
        approval(md, j);
        md.add("");
        md.add("### Scope");
        md.add("");
        List<String> outside = j.outside();
        if (outside.isEmpty()) {
            md.add("Every changed file is inside the mandate's scope.paths (the mandate's own file is not counted). The approval is not checked, so this does not say that the change "
                    + "is inside an approved mandate.");
        } else {
            md.add("**OUTSIDE**: " + outside.size() + (outside.size() == 1 ? " changed file is" : " changed files are") + " not covered by the mandate:");
            md.add("");
            for (String f : outside) md.add("- " + code(f));
        }
        md.add("");
        Reports r = j.reports();
        if (r != null) {
            md.add("### Test reports");
            md.add("");
            md.add("- " + code(j.folder()) + ": " + r.read() + " report file" + (r.read() == 1 ? "" : "s") + " read, " + r.cases().size() + " test" + (r.cases().size() == 1 ? "" : "s") + " in them");
            for (String p : r.shown()) md.add("- " + p);
            if (r.unread() > r.shown().size()) md.add("- and " + (r.unread() - r.shown().size()) + " more that could not be read");
            md.add("");
        }
        md.add("### Evidence");
        md.add("");
        List<Line> lines = j.evidence().lines();
        for (Line l : lines) {
            md.add("- **" + l.state().word + "** " + l.what() + "." + (l.independent() ? " Read from git." : l.state() == State.NOT_RUN ? "" : " " + CANDIDATE));
            for (String d : l.details()) md.add("  - " + d);
        }
        md.add("");
        md.add("### What this report does not say");
        md.add("");
        md.add("- that the change is correct: the tests and the code come from the same author");
        md.add("- that the mandate was approved: the approval is not checked");
        if (j.host().given()) {
            md.add("- that the review files are the host's: the report reads the files the workflow fetched, and a forged file can raise the result");
            md.add("- that a reviewer did not read the work: a reviewer can read it on the host before approving the commit of the mandate");
            md.add("- that a dismissed approval was dismissed by a push: it is counted so when the host's event names a dismissal_commit_id, which has not been seen "
                    + "from a real host");
            md.add("- that no review follows a last page of exactly 100 entries: such a list is read as possibly cut, and the approval is unknown");
        }
        md.add("- that a test result is true: the build that wrote the reports ran the pull request's own code, which can write any result");
        if (lines.stream().anyMatch(l -> l.state() == State.UNKNOWN || l.state() == State.NOT_RUN)) md.add("- anything about an obligation marked unknown or not run");
        if (m.apis() != null) md.add("- whether the change keeps to scope.apis: this version does not check it");
    }

    // Today's line where no file of the host is given. Else the result the report acts on and why, then each review the rule judged, and the count
    // of those that only comment. Every text of the host or of the pull request is in a code span in the rule's reasons already.
    private static void approval(List<String> md, Judged j) {
        if (!j.host().given()) {
            md.add("- approval: not checked in this report");
            return;
        }
        Approval a = j.approval();
        md.add("- approval: **" + a.word() + "**: " + a.reason());
        List<Approval.Judged> reviews = j.rule().reviews();
        for (Approval.Judged r : reviews.subList(0, Math.min(reviews.size(), MAX_REVIEWS))) md.add("  - " + counted(r.state()) + ": " + r.reason());
        if (reviews.size() > MAX_REVIEWS) md.add("  - and " + (reviews.size() - MAX_REVIEWS) + " more");
        if (a.basis() == Approval.Basis.REVIEW) md.add("  - reviews that only comment or are pending, counted and not judged: " + j.rule().comments());
    }

    private static String counted(State s) {
        return switch (s) {
            case SATISFIED -> "counts by the rule";
            case VIOLATED -> "does not count";
            default -> "cannot be judged";
        };
    }

    // The mandate at the tip of the base branch, where the plan reads it; the pull request's own copy only where the base branch has none.
    static Source source(String ref, String head, String id) {
        String rel = file(id), file = code(rel);
        MandateVerdict.Entry headEntry = MandateVerdict.entryAt(head, rel);
        String headBlob = headEntry == null ? null : headEntry.id();
        Mandate.Loaded base;
        try {
            base = atTree(ref, id, rel);
        } catch (UsageException e) {
            return new Source(null, List.of(file + " at the tip of the base branch: " + code(e.getMessage())), null, e.getMessage());
        }
        if (base != null) {
            List<String> said = new ArrayList<>(List.of("file: " + file + " as it is at the tip of the base branch, blob " + base.blob()));
            String untrusted = null;
            if (headBlob == null) {
                said.add("the pull request does not have this file; the base branch's is used");
                untrusted = "the mandate " + code(id) + " is not in the pull request, though the base branch has it: the report uses the base branch's";
            } else if (!headEntry.file()) {
                said.add("the pull request has " + headEntry.kind() + " here, not a file; the base branch's is used");
                untrusted = "the pull request's copy of the mandate " + code(id) + " is " + headEntry.kind() + ", not a file: the report uses the base branch's";
            } else if (!headBlob.equals(base.blob())) {
                said.add("the pull request has another version of this file (blob " + headBlob + "); the base branch's is used");
                untrusted = "the pull request's copy of the mandate " + code(id) + " is not the one at the tip of the base branch: the report uses the base branch's";
            }
            return new Source(base, said, untrusted, null);
        }
        String untrusted = "the mandate " + code(id) + " is not on the base branch: the pull request brings it, or the base branch deleted it, so nobody approved it there";
        Mandate.Loaded own;
        try {
            own = atTree(head, id, rel);
        } catch (UsageException e) {
            return new Source(null, List.of(file + " as the pull request has it: " + code(e.getMessage())), untrusted, e.getMessage());
        }
        if (own == null) {
            String none = "is not in this pull request, nor on the base branch";
            return new Source(null, List.of(file + ": " + code(none)), "the mandate " + code(id) + " is not on the base branch and not in the pull request, so nobody approved it",
                    none);
        }
        return new Source(own, List.of("file: " + file + " as the pull request has it; the base branch does not have it, blob " + own.blob()), untrusted, null);
    }

    private static String file(String id) {
        return Mandate.DIR + "/" + id + ".json";
    }

    private static Evidence lines(Mandate m, Change change, Reports r) {
        Set<String> tests = new LinkedHashSet<>();
        if (r != null) {
            for (Mandate.Scenario s : m.scenarios()) tests.add(s.path());
            for (Mandate.Truth t : m.mustStayTrue()) tests.add(t.test());
        }
        MandateVerdict.Inspection inspection = MandateVerdict.inspect(m, change, tests);
        MandateVerdict.FromGit git = inspection.verdict();
        List<Line> lines = new ArrayList<>();
        for (Line l : git.lines()) lines.add(new Line(l.state(), l.what(), l.independent(), l.details().stream().map(PrReport::code).toList()));
        if (r == null || git.build() != State.SATISFIED) {
            State s = r == null ? State.NOT_RUN : State.UNKNOWN;
            List<String> why = List.of(r == null ? "no test reports were given (--reports)" : MandateVerdict.buildWhy(git.changed()));
            lines.add(new Line(s, MandateVerdict.SCENARIOS, false, why));
            if (!m.mustStayTrue().isEmpty()) lines.add(new Line(s, MandateVerdict.TRUTHS, false, why));
        } else {
            Map<String, FileRun> runs = runs(tests, r, inspection.head());
            lines.add(scenarios(m, r, runs));
            if (!m.mustStayTrue().isEmpty()) lines.add(truths(m, r, runs, inspection.head()));
        }
        lines.add(new Line(State.NOT_RUN, MandateVerdict.WITNESS, false,
                List.of("it needs runs of the change's own tests before the change and after it, and this report runs nothing")));
        return new Evidence(lines, git.build());
    }

    private static Line scenarios(Mandate m, Reports r, Map<String, FileRun> runs) {
        List<String> detail = new ArrayList<>();
        boolean bad = false, unknown = false;
        int passed = 0;
        for (Mandate.Scenario s : m.scenarios()) {
            FileRun run = runs.get(s.path());
            String path = named(s.path());
            State st = MandateVerdict.outcome(run, path, s.name());
            if (st == State.SATISFIED) passed++;
            bad |= st == State.VIOLATED;
            unknown |= st == State.UNKNOWN;
            detail.add(code(s.toString()) + " " + said(run, path, s.name()));
        }
        unread(detail, r);
        return new Line(bad ? State.VIOLATED : unknown ? State.UNKNOWN : State.SATISFIED,
                MandateVerdict.SCENARIOS + ": " + passed + " of " + m.scenarios().size() + ", in the one run after the change that the reports hold", false, detail);
    }

    private static Line truths(Mandate m, Reports r, Map<String, FileRun> runs, BuildTrees.Tree head) {
        List<String> detail = new ArrayList<>();
        boolean bad = false;
        int after = 0;
        for (Mandate.Truth t : m.mustStayTrue()) {
            String said = code(t.is()) + ", " + code(t.test()) + ": ";
            MandateVerdict.Entry at = head.inspected(t.test());
            if (at == null) {
                detail.add(said + "was deleted by the change, so it does not run after it");
                continue;
            }
            if (!at.file()) {
                detail.add(said + "is " + at.kind() + " in the pull request, not a file, so it does not run after the change");
                continue;
            }
            FileRun run = runs.get(t.test());
            String path = named(t.test());
            State a = MandateVerdict.outcome(run, path, "");
            bad |= a == State.VIOLATED;
            if (a == State.SATISFIED) {
                after++;
                detail.add(said + "passed after the change; whether it passed before the change needs a run before it, which this report does not make");
            } else {
                detail.add(said + said(run, path, "") + (a == State.VIOLATED ? " after the change" : ""));
            }
        }
        unread(detail, r);
        return new Line(bad ? State.VIOLATED : State.UNKNOWN, MandateVerdict.TRUTHS + ": " + after + " of " + m.mustStayTrue().size()
                + " pass after the change, and whether they passed before it is not known here", false, detail);
    }

    // Surefire and Gradle report a test of Kotlin, Groovy or Scala as they report one of Java: its names are read as a Java test's are.
    private static String named(String path) {
        return JVM.matcher(path).matches() ? path.substring(0, path.lastIndexOf('.')) + ".java" : path;
    }

    private static void unread(List<String> detail, Reports r) {
        if (r.unread() > 0) {
            detail.add(r.unread() + (r.unread() == 1 ? " entry" : " entries") + " of the reports folder could not be read (see Test reports): a result in "
                    + (r.unread() == 1 ? "it" : "them") + " is not counted");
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

    // Several scenarios may name one file. Read each JVM source once, without following links, then
    // select the individual cases from its run. A report may use a suffix shared by other projects.
    private static Map<String, FileRun> runs(Set<String> tests, Reports reports, BuildTrees.Tree head) {
        Map<String, List<String>> owners = new HashMap<>();
        for (String path : tests) if (JVM.matcher(path).matches()) owners.computeIfAbsent(simple(path), k -> new ArrayList<>());
        List<String> objects = new ArrayList<>();
        if (!owners.isEmpty()) head.modes.forEach((path, mode) -> {
            if (mode.equals("040000") || !JVM.matcher(path).matches()) return;
            List<String> group = owners.get(simple(path));
            if (group == null) return;
            group.add(path);
            if (BuildTrees.regular(mode) && !path.startsWith(":") && path.indexOf(BuildTrees.NOT_UTF8) < 0) objects.add(head.id + ":" + path);
        });
        Map<String, String> sources = Git.prefetch(objects);
        Map<String, FileRun> runs = new HashMap<>();
        var suites = new JUnitXml.Suites(reports.cases(), !owners.isEmpty() && tests.size() > 1);
        for (String path : tests) runs.put(path, runOf(suites, path, head, owners, sources));
        return runs;
    }

    // The reported cases of one test file. A JVM file's are those of its class, named by its package line and its file name, and of the classes nested
    // in it; they count only where no other file of the pull request may declare that class, as a report does not say which module a class is of.
    // Any other file's are those whose suite is its path, or else the end of its path that names it inside its own project, as Vitest reports
    // a file from the folder of its project; such an end counts only where no other file of the pull request ends so, as the reports of two projects
    // cannot be told apart.
    private static FileRun runOf(JUnitXml.Suites reported, String path, BuildTrees.Tree head, Map<String, List<String>> owners, Map<String, String> sources) {
        List<JUnitXml.Case> mine;
        String retries = null;
        MandateVerdict.Entry at = head.inspected(path);
        if (at != null && !at.file()) return FileRun.failed("is " + at.kind() + " in the pull request, not a file, so no report is its");
        if (JVM.matcher(path).matches()) {
            String text = sources.get(head.id + ":" + path);
            String cls = jvmClass(text == null ? Trusted.read(head.id, path) : text, simple(path), false);
            if (cls == null) return FileRun.failed("is not in the pull request, so no report is its");
            mine = reported.ofClass(cls, false).toList();
            String shared = mine.isEmpty() ? null : sharedClass(head.id, path, cls, owners.get(simple(path)), sources);
            if (shared != null) return FileRun.failed("is reported as " + code(cls) + ", a class name that " + shared + ": whose result it is cannot be told");
        } else {
            retries = "a JUnit report does not say whether a test passed only when it was run again";
            if (!head.modes.containsKey(path)) return FileRun.failed("is not in the pull request, so no report is its");
            mine = reported.cases.stream().filter(c -> path.equals(slashes(c.suite()))).toList();
            if (mine.isEmpty()) {
                List<JUnitXml.Case> ends = reported.cases.stream().filter(c -> !c.suite().isEmpty() && path.endsWith("/" + slashes(c.suite()))).toList();
                Set<String> suites = new java.util.TreeSet<>();
                for (JUnitXml.Case c : ends) suites.add(slashes(c.suite()));
                for (String suite : suites) {
                    long count = head.modes.entrySet().stream().filter(e -> !e.getValue().equals("040000"))
                            .filter(e -> e.getKey().equals(suite) || e.getKey().endsWith("/" + suite)).count();
                    if (count > 1) {
                        return FileRun.failed("is reported as " + code(suite) + " only, a name that " + count
                                + " files of the pull request end with: whose result it is cannot be told");
                    }
                }
                mine = ends;
            }
        }
        if (mine.isEmpty()) return FileRun.failed("is not in the test reports");
        return new FileRun(mine, null, false, retries);
    }

    private static String slashes(String suite) {
        return suite.replace('\\', '/');
    }

    // For another possible owner, an unfamiliar package declaration cannot rule it out.
    private static String jvmClass(String text, String simple, boolean other) {
        if (text == null) return null;
        for (String line : text.split("\\R")) {
            Matcher m = PACKAGE.matcher(line);
            if (m.matches()) return m.group(1) + "." + simple;
            if (other && PACKAGE_WORD.matcher(line).matches()) return null;
        }
        return simple;
    }

    private static String simple(String path) {
        String file = path.substring(path.lastIndexOf('/') + 1);
        return file.substring(0, file.lastIndexOf('.'));
    }

    // How many files of the pull request have the class name of a JVM test file, it among them, said for the report; null where it alone has it.
    // Only other JVM files of its file name are read. One whose package line cannot be read may have it, and is counted so.
    private static String sharedClass(String head, String path, String cls, List<String> owners, Map<String, String> sources) {
        String simple = simple(path);
        int same = 1, unread = 0;
        for (String f : owners) {
            if (f.equals(path)) continue;
            String text = sources.get(head + ":" + f);
            String other = text == null ? declaredClass(head, f, simple) : jvmClass(text, simple, true);
            if (other == null) unread++;
            else if (other.equals(cls)) same++;
        }
        if (same + unread == 1) return null;
        return (same + unread) + " files of the pull request " + (unread == 0 ? "have" : "may have, as the package line of " + unread + " of them cannot be read");
    }

    // The class another file declares; null where its package line cannot be read: it is not a plain file (a link builds from another file), or a
    // line starts with the word package in a form the pattern does not read.
    private static String declaredClass(String head, String path, String simple) {
        MandateVerdict.Entry entry = MandateVerdict.entryAt(head, path);
        if (entry == null || !entry.file()) return null;
        Proc text = Proc.run(Ctx.root, "git", "cat-file", "blob", entry.id());
        return text.ok() ? jvmClass(text.out(), simple, true) : null;
    }

    // A path inside the checkout may not pass through a link below its root, nor go up with "..": the pull request made those folders. Outside
    // the checkout the path is the CI's own. Returns why the path is refused, or null.
    static String throughLink(Path given) {
        Path root;
        try {
            root = Ctx.root.toRealPath();
        } catch (IOException e) {
            root = Ctx.root.toAbsolutePath().normalize();
        }
        Path abs = given.toAbsolutePath(), at = abs.getRoot();
        boolean inside = false;
        for (Path part : abs) {
            at = at == null ? part : at.resolve(part);
            if (inside) {
                if (part.toString().equals("..")) return "goes up with .. inside the checkout";
                if (Files.isSymbolicLink(at)) return "passes through " + code(root.relativize(at.toAbsolutePath().normalize()).toString().replace('\\', '/'))
                        + ", a link inside the checkout";
            } else {
                try {
                    inside = Files.exists(at) && at.toRealPath().startsWith(root);
                } catch (IOException e) {
                    inside = false;
                }
            }
        }
        return null;
    }

    // Every regular .xml file under the folder, as data: no link is followed, nothing past the bounds is opened, and a file that cannot be read is a line.
    static Reports reports(Path dir) {
        List<JUnitXml.Case> cases = new ArrayList<>();
        List<String> shown = new ArrayList<>();
        int[] unread = {0};
        java.util.function.Consumer<String> problem = p -> {
            if (unread[0]++ < MAX_SHOWN) shown.add(p);
        };
        String link = throughLink(dir);
        if (Files.isSymbolicLink(dir)) problem.accept(code(dir.toString()) + ": the folder is a link, so it was not read");
        else if (link != null) problem.accept(code(dir.toString()) + " " + link + ", so it was not read");
        else if (Files.isRegularFile(dir, LinkOption.NOFOLLOW_LINKS)) problem.accept(code(dir.toString()) + ": a file, not a folder, so it was not read");
        else if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) problem.accept(code(dir.toString()) + ": there is no such folder");
        if (unread[0] > 0) return new Reports(cases, 0, shown, unread[0]);
        List<Path> found = new ArrayList<>();
        Map<Path, Long> sizes = new HashMap<>();
        Path root;
        try {
            root = dir.toRealPath();
            int[] entries = {0};
            Files.walkFileTree(root, EnumSet.noneOf(FileVisitOption.class), MAX_DEPTH, new SimpleFileVisitor<Path>() {
                @Override
                public FileVisitResult visitFile(Path f, BasicFileAttributes a) {
                    if (++entries[0] > MAX_ENTRIES) {
                        problem.accept("more than " + MAX_ENTRIES + " entries in the folder: the rest were not looked at");
                        return FileVisitResult.TERMINATE;
                    }
                    if (a.isSymbolicLink()) problem.accept(code(rel(root, f)) + ": a link, not followed");
                    else if (a.isDirectory()) problem.accept(code(rel(root, f)) + ": deeper than " + MAX_DEPTH + " folders, not read");
                    else if (a.isRegularFile() && String.valueOf(f.getFileName()).toLowerCase(Locale.ROOT).endsWith(".xml")) {
                        found.add(f);
                        sizes.put(f, a.size());
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFileFailed(Path f, IOException e) {
                    problem.accept(code(rel(root, f)) + ": could not be read (" + code(String.valueOf(e.getMessage())) + ")");
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException e) {
            problem.accept(code(dir.toString()) + ": could not be read (" + code(String.valueOf(e.getMessage())) + ")");
            return new Reports(cases, 0, shown, unread[0]);
        }
        found.sort(null);
        if (found.size() > maxFiles) problem.accept("more than " + maxFiles + " report files: " + (found.size() - maxFiles) + (found.size() - maxFiles == 1 ? " was" : " were") + " not opened");
        int read = 0;
        // every byte read counts toward the bound of all files together, of a file then refused too; a read stops one byte past what is left of it
        long[] total = {0};
        for (Path f : found.subList(0, Math.min(found.size(), maxFiles))) {
            String rel = rel(root, f);
            long left = maxTotalBytes - total[0];
            if (left < 0) {
                problem.accept("the report files are larger than " + size(maxTotalBytes) + " together: " + code(rel) + " and the rest were not read");
                break;
            }
            if (sizeHints && sizes.getOrDefault(f, 0L) > maxFileBytes) {
                problem.accept(code(rel) + ": larger than " + size(maxFileBytes) + ", not read");
                continue;
            }
            try (InputStream in = Files.newInputStream(f, LinkOption.NOFOLLOW_LINKS)) {
                byte[] bytes = readAtMost(in, (int) Math.min(Math.min(maxFileBytes, left) + 1, Integer.MAX_VALUE - 8), total);
                if (bytes.length > maxFileBytes) {
                    problem.accept(code(rel) + ": larger than " + size(maxFileBytes) + ", not read");
                    continue;
                }
                if (bytes.length > left) {
                    problem.accept("the report files are larger than " + size(maxTotalBytes) + " together: " + code(rel) + " and the rest were not read");
                    break;
                }
                cases.addAll(JUnitXml.read(bytes, rel));
                read++;
            } catch (IOException | RuntimeException | StackOverflowError e) {
                problem.accept(code(rel) + ": could not be read (" + code(String.valueOf(e.getMessage())) + ")");
            }
        }
        return new Reports(cases, read, shown, unread[0]);
    }

    // At most max bytes of the stream, each counted into total as it is read, so that bytes of a read that then fails count as well.
    private static byte[] readAtMost(InputStream in, int max, long[] total) throws IOException {
        byte[] buf = new byte[Math.min(max, 1 << 16)];
        int n = 0;
        while (n < max) {
            if (n == buf.length) buf = Arrays.copyOf(buf, (int) Math.min(max, buf.length * 2L));
            int got = in.read(buf, n, buf.length - n);
            if (got < 0) break;
            n += got;
            total[0] += got;
        }
        return n == buf.length ? buf : Arrays.copyOf(buf, n);
    }

    private static String size(long bytes) {
        return bytes >= 1L << 20 ? (bytes >> 20) + " MB" : bytes + " bytes";
    }

    private static String rel(Path root, Path f) {
        return root.relativize(f).toString().replace('\\', '/');
    }

    // The changed files that give the label, under the reason said for them. First the files that decide how this report is made or what it checks
    // against: the workflows and local actions, a Jenkinsfile, the rules, the mandates. Then the tool in the checkout. Then any other submodule entry
    // the change adds, moves, removes or turns into or out of a file: what it holds is in another repository, which this report does not read.
    static Map<String, List<String>> steering(Change change) {
        List<String> steering = new ArrayList<>(), tool = new ArrayList<>(), submodules = new ArrayList<>();
        for (Change.File f : change.files) {
            String p = f.path().toLowerCase(Locale.ROOT);
            String file = p.substring(p.lastIndexOf('/') + 1);
            if (p.startsWith(".github/workflows/") || p.startsWith(".github/actions/") || file.startsWith("jenkinsfile") || p.equals(".agent/sdlc.yml")
                    || p.equals(".agent/org.yml") || p.startsWith(Mandate.DIR + "/")) steering.add(f.path());
            else if (tool(p)) tool.add(f.path());
            else if (change.submodules.contains(f.path())) submodules.add(f.path());
        }
        Map<String, List<String>> out = new LinkedHashMap<>();
        if (!steering.isEmpty()) out.put(STEERING, steering);
        if (!tool.isEmpty()) out.put(TOOL, tool);
        if (!submodules.isEmpty()) out.put(SUBMODULE, submodules);
        return out;
    }

    // What a team member's machine runs after a merge, and this report never does: the tool, the git hooks, and the files that set the hooks of
    // Copilot up or switch them off. Under .agent every file counts but the text that is only read; the compiled copy and local.env count too, as
    // git puts a committed one in the place of a team member's own, which it ignores; local.env.example, as setup makes local.env of it. Then what
    // an agent starts a program from before any hook sees it: the skills the kit installs, the prompts that config apply turns into commands, and
    // the agents (a name that climbs out of .claude/agents makes one a command too).
    private static final List<String> TOOL_PATHS = List.of(".agent", ".githooks", ".github/hooks", ".vscode/settings.json", ".github/skills", ".github/prompts", ".github/agents");
    // The same of Claude Code and Codex, which read them in a folder below the root too: their hooks and settings, the skills and commands of
    // Claude Code and their copies for Codex, everything of Codex's own folder (a trusted project's config starts its MCP servers and sets the
    // sandbox), and the MCP servers of Claude Code.
    private static final List<String> AGENT_PATHS = List.of(".claude/settings.json", ".claude/settings.local.json", ".claude/skills", ".claude/commands", ".agents/skills", ".codex",
            ".mcp.json");
    private static final Set<String> TOOL_TEXT = Set.of(".agent/readme.md", ".agent/kit.version");

    // An entry at one of the paths, below it, or where a folder above it is: there it is a link or a submodule entry that stands for the folder.
    // The paths of the agent products count below any folder too, the templates of .agent included, where an agent at work finds them as well.
    private static boolean tool(String p) {
        for (int i = 0; ; i = p.indexOf('/', i) + 1) {
            for (String t : AGENT_PATHS) if (at(p.substring(i), t)) return true;
            if (p.indexOf('/', i) < 0) break;
        }
        if (p.startsWith(".agent/templates/") || TOOL_TEXT.contains(p)) return false;
        for (String t : TOOL_PATHS) if (at(p, t)) return true;
        return false;
    }

    private static boolean at(String p, String t) {
        return p.equals(t) || p.startsWith(t + "/") || t.startsWith(p + "/");
    }

    // The id from --mandate, else from the first line of the pull request's text that says "Mandate: <ID>"; never from the branch's name. A bad
    // --mandate is a usage error: the CI wrote it. A bad id in the text is said in the report: the pull request's text never stops the report.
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
        if (option != null && said != null && !option.equals(said)) throw new UsageException("--mandate " + option + " and the pull request text (Mandate: " + said + ") name different mandates");
        if (option != null) return new Declared(option, said != null ? "named with --mandate and in the pull request text" : "named with --mandate", null);
        if (said == null) return null;
        try {
            Mandate.requireId(said);
        } catch (UsageException e) {
            return new Declared(said, "declared in the pull request text", e.getMessage());
        }
        return new Declared(said, "declared in the pull request text", null);
    }

    // A mandate read as a blob of a tree or a commit: never the working tree's file. Null where the tree does not have it.
    static Mandate.Loaded atTree(String tree, String id, String rel) {
        Proc ls = Proc.run(Ctx.root, "git", "ls-tree", "-z", tree, "--", rel);
        if (!ls.ok()) throw new UsageException("cannot be read (git ls-tree: " + ls.err().strip() + ")");
        if (ls.out().isEmpty()) return null;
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

    static String value(Map<String, String> opt, String key, String what) {
        String v = opt.get(key);
        if (v == null) return null;
        if (v.equals("true") || v.isBlank()) throw new UsageException(what);
        return v;
    }

    private static Path hostFile(Map<String, String> opt, String key, String what) {
        String v = value(opt, key, what);
        return v == null ? null : Path.of(v);
    }

    static String variable() {
        for (String v : Trusted.BASE_VARIABLES) {
            String s = Trusted.env.apply(v);
            if (s != null && !s.isBlank()) return v;
        }
        return "";
    }

    static String rev(String ref) {
        Proc p = Proc.run(Ctx.root, "git", "rev-parse", "--verify", "-q", ref);
        if (!p.ok() || p.out().isBlank()) throw new UsageException("git rev-parse " + ref + " failed: " + p.err().strip());
        return p.out().strip();
    }

    static String brief(String sha) {
        return sha.length() > 12 ? sha.substring(0, 12) : sha;
    }

    // The path was checked for links inside the checkout before; the file itself is opened without following one. Between the check and the
    // write a folder could be swapped for a link, but nothing of the pull request runs in this job to do so.
    static void write(String option, String file, String text) {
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
        SafeOut.stream(System.out).println("sdlc check " + option + ": the report is in " + file);
    }
}
