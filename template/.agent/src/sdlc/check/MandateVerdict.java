package sdlc.check;

import java.io.PrintStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import sdlc.check.JUnitXml.Status;
import sdlc.check.Runner.FileRun;
import sdlc.check.Witness.Kind;
import sdlc.core.Ctx;
import sdlc.mandate.Mandate;
import sdlc.mandate.SelfApproval;
import sdlc.util.Proc;

final class MandateVerdict {
    private MandateVerdict() {}

    enum State { SATISFIED("satisfied"), VIOLATED("violated"), UNKNOWN("unknown"), NOT_RUN("not run");
        final String word;

        State(String word) {
            this.word = word;
        }
    }

    // source: where the fact comes from, where it is not what independent says.
    record Line(State state, String what, boolean independent, List<String> details, String source) {
        Line(State state, String what, boolean independent, List<String> details) {
            this(state, what, independent, details, null);
        }
    }

    record Result(String scope, List<String> outside, String approval, List<Line> lines, String unresolved, boolean testsAllowed) {
        boolean failed() {
            return scope.equals("OUTSIDE") || lines.stream().anyMatch(l -> l.state() == State.VIOLATED);
        }
    }

    // And Gradle build logic (GradleBuilds).
    private static final Pattern BUILD = Pattern.compile("(.*/)?(pom\\.xml|mvnw|mvnw\\.cmd|build\\.gradle[^/]*|settings\\.gradle[^/]*|gradle\\.properties|gradlew[^/]*"
            + "|package\\.json|package-lock\\.json|npm-shrinkwrap\\.json|yarn\\.lock|pnpm-lock\\.yaml|pnpm-workspace\\.yaml|bun\\.lockb?|\\.npmrc|\\.yarnrc[^/]*"
            + "|vite\\.config\\.[^/]+|vitest\\.config\\.[^/]+|vitest\\.workspace\\.[^/]+|vitest\\.projects\\.[^/]+|jest\\.config\\.[^/]+|babel\\.config\\.[^/]+|\\.babelrc[^/]*|tsconfig[^/]*\\.json"
            + "|junit-platform\\.properties|\\.env|\\.env\\.[^/]*|postcss\\.config\\.[^/]+|\\.postcssrc[^/]*|\\.browserslistrc|browserslist|node_modules)"
            + "|(.*/)?(\\.mvn|gradle|__mocks__|node_modules)/.*|(.*/)?META-INF/services/(org\\.junit\\.[^/]*|javax\\.annotation\\.processing\\.Processor)");

    // A name of the list that Vite or Vitest also takes as a folder, as runs showed: tsconfck takes a folder src/tsconfig.json for the tsconfig.json of
    // src and fails on each TypeScript file there; Vitest takes a folder vitest.workspace.ts (or vitest.projects.json) for its workspace file and cannot
    // load it. A change that adds or removes such a folder, or puts one where a file of that name was or a file where one was, changes the build.
    private static final Pattern AS_FOLDER = Pattern.compile("(?:.*/)?(?:tsconfig\\.json|vitest\\.workspace\\.[^/]+|vitest\\.projects\\.[^/]+)");
    private static final String LOOKED_FOR = "where Vite and Vitest look for a file of the list";

    // A folder of the list (Gradle's are GradleBuilds'): a changed link in its place counts wherever it leads. node_modules is on the list by its
    // own name, so a link in its place is a build file already.
    private static final Pattern FOLDER = Pattern.compile("(?:.*/)?(\\.mvn|META-INF(?:/services)?|__mocks__)");
    private static final Pattern SHADOW = Pattern.compile("(?:.*/)?src/[^/]+/(?:java|kotlin|groovy|scala|resources)/"
            + "(?:org/junit|junit/framework|org/opentest4j|org/hamcrest|org/assertj|org/mockito|org/testng)/.+");
    static final String SHADOWS = "a class in the package of a test library, which stands before the library's own class in the test run";

    // The lists read without regard to letter case, as a file system that ignores it reads a name: upper and lower case of Unicode, so that a long s
    // or a Kelvin sign counts as the plain letter does. A changed path that is on a list only so makes obligation 2 unknown: on such a machine it
    // is the build file, and the check cannot tell which machine runs the tests. Gradle's names are compared so already (GradleBuilds.NAMED).
    private static final Pattern BUILD_ANY = Pattern.compile(BUILD.pattern(), Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern SHADOW_ANY = Pattern.compile(SHADOW.pattern(), Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern AS_FOLDER_ANY = Pattern.compile(AS_FOLDER.pattern(), Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    static final String OTHER_CASE = "a name of the list of build files in another letter case: a machine whose file system ignores letter case reads it as "
            + "the build file, and this check cannot tell which machine runs the tests";
    private static final String IGNORES_CASE = " on a machine whose file system ignores letter case";

    private static boolean anyCase(String path) {
        return BUILD_ANY.matcher(path).matches() || SHADOW_ANY.matcher(path).matches();
    }

    static int run(Map<String, String> opt, List<Runner> runners, int runs, int timeout, Acceptance suite) {
        String id = opt.get("mandate");
        Mandate.requireId(id);
        Mandate.Loaded read = Mandate.loaded(Ctx.root, id);
        Mandate m = read.mandate();
        Change change = Change.of(opt.get("base"));
        boolean planned = opt.containsKey("review-plan");
        boolean standalone = opt.containsKey("standalone");
        if (planned) suite.requireNoFault();
        if (planned || standalone) {
            opt = new LinkedHashMap<>(opt);
            opt.put("require-approval", "true");
        }
        Result r = judge(read, change, runners, runs, timeout, opt, planned || standalone ? suite : null);
        PrintStream out = sdlc.util.SafeOut.stream(System.out);
        print(out, m, change, r);
        if (opt.containsKey("require-approval") && !r.scope().equals("INSIDE")) {
            out.println("BLOCKED | A current local approval and an in-scope change are required. Project tests were not started.");
            return 1;
        }
        boolean failed = r.failed();
        if (opt.containsKey("require-evidence") && (r.unresolved() != null || r.lines().stream().anyMatch(l -> l.state() != State.SATISFIED))) {
            out.println("BLOCKED | Every mandate obligation needs evidence. Resolve any uncovered approval concern.");
            failed = true;
        }
        if (suite != null) {
            if (!r.testsAllowed()) {
                out.println("ACCEPTANCE | NOT RUN | The mandate did not clear the build for testing.");
                return 1;
            }
            if (!suite.check(change, runners, timeout, out)) failed = true;
        }
        return failed ? 1 : 0;
    }

    static final String SCENARIOS = "scenarios found, ran and passed", TRUTHS = "what must stay true passes before and after",
            WITNESS = "the change's own tests fail before it and pass after it";

    // The changed files the mandate does not cover; its own file is not counted.
    static List<String> outside(Mandate m, Change change) {
        String own = Mandate.DIR + "/" + m.id() + ".json";
        List<String> outside = new ArrayList<>();
        for (Change.File f : change.files) if (!f.path().equals(own) && !m.inScope(f.path())) outside.add(f.path());
        return outside;
    }

    // Obligations 1 and 2, read from git alone. build: the state of obligation 2; changed: a build file did change, not only may have.
    // unreadOnly: obligation 2 is unknown only for values of a Vitest configuration that this check cannot read, so the tests still run.
    record FromGit(List<Line> lines, State build, boolean changed, boolean unreadOnly) {}

    static final String RESTS = "this result rests on a Vitest configuration that this check cannot read (see the line of build files and test configuration)";

    static FromGit fromGit(Mandate m, Change change) {
        return inspect(m, change, Set.of()).verdict();
    }

    // A report can also use the head listing to match test cases. Other checks release it before running builds.
    record Inspection(FromGit verdict, BuildTrees.Tree head) {}

    static Inspection inspect(Mandate m, Change change, Set<String> tests) {
        List<Line> lines = new ArrayList<>();
        Set<String> folders = folders(change);
        Set<String> inspect = new LinkedHashSet<>(m.locked().keySet());
        inspect.addAll(folders);
        inspect.addAll(tests);
        BuildTrees trees = new BuildTrees(change, inspect);
        List<String> broken = new ArrayList<>();
        for (Map.Entry<String, String> e : m.locked().entrySet()) {
            Entry now = trees.head.inspected(e.getKey());
            if (now == null) broken.add(e.getKey() + " is gone");
            else if (!now.file()) broken.add(e.getKey() + " is " + now.kind() + ", not a file");
            else if (!now.id().equals(e.getValue())) broken.add(e.getKey() + " is not the file the mandate names");
        }
        if (m.locked().isEmpty()) lines.add(new Line(State.SATISFIED, "the mandate locks no tests", true, List.of()));
        else lines.add(new Line(broken.isEmpty() ? State.SATISFIED : State.VIOLATED, "locked tests are the files the mandate names (" + m.locked().size() + ")", true, broken));

        GradleBuilds.Logic gradle = GradleBuilds.of(trees);
        LinkedNames.Found linked = LinkedNames.of(trees, n -> BUILD.matcher(n).matches() || SHADOW.matcher(n).matches(), n -> {
            java.util.regex.Matcher at = FOLDER.matcher(n);
            return at.matches() ? at.group(1) : null;
        });
        LinkedNames.Found folded = LinkedNames.of(trees, MandateVerdict::anyCase, n -> null);
        LinkedNames.Found named = NamedFiles.of(trees);
        List<String> build = new ArrayList<>(), maybe = new ArrayList<>();
        for (Change.File f : change.files) {
            String p = f.path();
            GradleBuilds.Included in = gradle.including(p), perhaps = gradle.perhaps(p);
            GradleBuilds.Unread unread = gradle.mayHold(p);
            if (BUILD.matcher(p).matches() || GradleBuilds.NAMED.matcher(p).matches()) build.add(p);
            else if (SHADOW.matcher(p).matches()) build.add(p + " (" + SHADOWS + ")");
            else if (in != null) build.add(p + " (" + in.why() + ")");
            else if (linked.listed().containsKey(p)) build.add(linked.listed().get(p));
            else if (named.listed().containsKey(p)) build.add(named.listed().get(p));
            else if (anyCase(p)) maybe.add(p + " (" + OTHER_CASE + ")");
            else if (folded.listed().containsKey(p)) maybe.add(inOtherCase(folded.listed().get(p)));
            else if (perhaps != null) maybe.add(p + " (" + perhaps.why() + ")");
            else if (unread != null) maybe.add(p + " (in a folder with a build of its own, which may be the build that " + unread.settings() + " includes with "
                    + unread.call() + ": this check cannot read that as a folder)");
            else if (linked.maybe().containsKey(p)) maybe.add(linked.maybe().get(p));
            else if (named.maybe().containsKey(p)) maybe.add(named.maybe().get(p));
        }
        for (String path : folders) {
            Entry before = trees.base.inspected(path), after = trees.head.inspected(path);
            boolean was = before != null && before.type().equals("tree"), is = after != null && after.type().equals("tree");
            if (was == is) continue;
            String what = before == null ? "the change adds a folder of this name" : after == null ? "the change removes a folder of this name"
                    : is ? "the change puts a folder of this name where " + before.kind() + " was"
                    : "the change puts " + after.kind() + " of this name where a folder was";
            String detail = path + " (" + what + ", " + LOOKED_FOR;
            if (!AS_FOLDER.matcher(path).matches()) maybe.add(detail + IGNORES_CASE + ")");
            else {
                int at = build.indexOf(path);
                if (at >= 0) build.set(at, detail + ")");
                else build.add(detail + ")");
            }
        }
        build.addAll(linked.others(true));
        maybe.addAll(linked.others(false));
        build.addAll(named.others(true));
        maybe.addAll(named.others(false));
        if (gradle.bounded()) maybe.add("links lead from Gradle build logic to more folders than this check follows (" + GradleBuilds.MAX_LINKS
                + "): a changed file may be in one of them");
        State buildState = !build.isEmpty() ? State.VIOLATED : !maybe.isEmpty() ? State.UNKNOWN : State.SATISFIED;
        lines.add(new Line(buildState, "build files and test configuration are unchanged", true, build.isEmpty() ? maybe : build));
        boolean unreadOnly = build.isEmpty() && !maybe.isEmpty() && named.unknown().containsAll(maybe);
        return new Inspection(new FromGit(lines, buildState, !build.isEmpty(), unreadOnly), trees.head);
    }

    // What LinkedNames says of a path that links give a name of the list in another letter case, with why that is not certain.
    private static String inOtherCase(String said) {
        return said.substring(0, said.length() - 1) + ", " + OTHER_CASE + ")";
    }

    // A file may have been replaced by a folder (or vice versa). Collect each relevant ancestor once, in change order.
    private static Set<String> folders(Change change) {
        Set<String> out = new LinkedHashSet<>();
        for (Change.File f : change.files) {
            String p = f.path();
            for (int slash = p.indexOf('/'); slash > 0; slash = p.indexOf('/', slash + 1)) {
                String folder = p.substring(0, slash);
                if (AS_FOLDER_ANY.matcher(folder).matches()) out.add(folder);
            }
        }
        return out;
    }

    static final String BUILD_LINE = "build files and test configuration are unchanged";

    // Obligation 2 with what Vitest said of the code before the change (VitestStart), where tests run with Vitest: a file it reads that the change touches makes it violated, a doubt of the
    // start unknown, and the tests then do not run; where the start found neither, it stays as git had it.
    static FromGit started(FromGit git, VitestStart.Found found) {
        if (found == null) return git;
        List<Line> lines = new ArrayList<>(git.lines());
        int at = 0;
        while (!lines.get(at).what().equals(BUILD_LINE)) at++;
        Line was = lines.get(at);
        State state = was.state();
        List<String> details = new ArrayList<>(was.details());
        boolean unreadOnly = git.unreadOnly();
        if (!found.violated().isEmpty()) {
            state = State.VIOLATED;
            details = found.violated();
            unreadOnly = false;
        } else if (!found.unknown().isEmpty()) {
            state = State.UNKNOWN;
            if (was.state() == State.SATISFIED) details.clear();
            details.addAll(found.unknown());
            unreadOnly = false;
        }
        lines.set(at, new Line(state, was.what(), true, details, VitestStart.SOURCE));
        return new FromGit(lines, state, git.changed() || state == State.VIOLATED, unreadOnly);
    }

    static String buildWhy(boolean changed) {
        return changed ? "the build changed, so no test result of this run can be relied on" : "the build may have changed, so no test result of this run can be relied on";
    }

    private static Result judge(Mandate.Loaded read, Change change, List<Runner> runners, int runs, int timeout, Map<String, String> opt, Acceptance planned) {
        Mandate m = read.mandate();
        List<String> outside = outside(m, change);

        String blob = read.blob();
        SelfApproval.Record approved = SelfApproval.of(Ctx.root, m.id());
        String approval;
        boolean inForce = false;
        if (approved == null) approval = "not approved";
        else if (!approved.blob().equals(blob)) approval = "edited since it was approved by " + approved.by() + " on " + day(approved.at()) + ": approve it again";
        else {
            approval = "approved by " + approved.by() + " on " + day(approved.at()) + " (their own approval, recorded on this machine)";
            inForce = true;
        }
        String scope = !outside.isEmpty() ? "OUTSIDE" : inForce ? "INSIDE" : "AMENDED";

        FromGit git = fromGit(m, change);
        boolean noRun = opt.containsKey("no-run") || opt.containsKey("require-approval") && !scope.equals("INSIDE");
        if (planned != null && !noRun && (git.build() == State.SATISFIED || git.unreadOnly())) planned.preflight(change, runners);
        Sides sides = new Sides(change, runners, opt.containsKey("parallel"));
        // Before anything of the change runs, and before the tests are let run: what Vitest reads, by its own account of the code before the change.
        // Only where the tests would run on it: obligation 2 satisfied by git, or unknown only by Vitest values the text reading cannot read.
        if (!noRun && (git.build() == State.SATISFIED || git.unreadOnly())) {
            try {
                git = started(git, VitestStart.ask(m, change, runners, sides, timeout));
            } catch (RuntimeException e) {
                sides.close();
                throw e;
            }
        }
        List<Line> lines = new ArrayList<>(git.lines());
        State buildState = git.build();

        String unresolved = approved != null && inForce && m.failsIf() != null && approved.covers().isBlank()
                ? "\"this fails if " + m.failsIf() + "\": the approver named no test that covers it" : null;

        if (noRun || buildState != State.SATISFIED && !git.unreadOnly()) {
            sides.close();
            State s = noRun ? State.NOT_RUN : State.UNKNOWN;
            List<String> why = noRun ? List.of() : List.of(buildWhy(git.changed()));
            lines.add(new Line(s, SCENARIOS, false, why));
            if (!m.mustStayTrue().isEmpty()) lines.add(new Line(s, TRUTHS, false, why));
            lines.add(new Line(s, WITNESS, false, why));
            return new Result(scope, outside, approval, lines, unresolved, false);
        }

        int own = lines.size();
        try (sides) {
            Set<String> wanted = new LinkedHashSet<>();
            for (Mandate.Scenario s : m.scenarios()) wanted.add(s.path());
            for (Mandate.Truth t : m.mustStayTrue()) wanted.add(t.test());
            Map<Runner, List<String>> owned = new LinkedHashMap<>();
            for (String path : wanted) {
                Runner owner = runners.stream().filter(r -> r.runs(sides.head().dir, path)).findFirst().orElse(null);
                if (owner != null) owned.computeIfAbsent(owner, k -> new ArrayList<>()).add(path);
            }
            Map<String, FileRun> after = new LinkedHashMap<>();
            for (Map.Entry<Runner, List<String>> e : owned.entrySet()) after.putAll(e.getKey().run(sides.head().dir, e.getValue(), timeout));
            Map<String, FileRun> before = new LinkedHashMap<>();
            Set<String> alone = new LinkedHashSet<>();
            if (!m.mustStayTrue().isEmpty()) {
                List<String> all = m.mustStayTrue().stream().map(Mandate.Truth::test).distinct().toList();
                for (Map.Entry<Runner, List<String>> e : owned.entrySet()) {
                    List<String> truths = e.getValue().stream().filter(all::contains).toList();
                    if (!truths.isEmpty()) before.putAll(truthsBefore(change, e.getKey(), sides, all, truths, timeout, alone));
                }
            }

            Witness.Result w = Witness.run(change, runners, runs, timeout, sides);

            List<String> bad = new ArrayList<>(), unknown = new ArrayList<>();
            int passed = 0;
            for (Mandate.Scenario s : m.scenarios()) {
                String shown = s.path() + (s.wholeFile() ? "" : "#" + s.name());
                List<FileRun> ran = runs(after, w, s.path());
                State st = outcome(ran, s.path(), s.name());
                if (st == State.SATISFIED) passed++;
                else (st == State.VIOLATED ? bad : unknown).add(shown + " " + why(ran, st, s.path(), s.name()));
            }
            List<String> detail = new ArrayList<>(bad);
            detail.addAll(unknown);
            lines.add(new Line(!bad.isEmpty() ? State.VIOLATED : !unknown.isEmpty() ? State.UNKNOWN : State.SATISFIED,
                    SCENARIOS + ": " + passed + " of " + m.scenarios().size(), false, detail));

            if (!m.mustStayTrue().isEmpty()) {
                bad = new ArrayList<>();
                unknown = new ArrayList<>();
                int held = 0;
                for (Mandate.Truth t : m.mustStayTrue()) {
                    List<FileRun> now = runs(after, w, t.test()), then = java.util.Collections.singletonList(before.get(t.test()));
                    State b = outcome(then, t.test(), ""), a = outcome(now, t.test(), "");
                    String said = "\"" + t.is() + "\": " + t.test() + " ";
                    if (b == State.SATISFIED && a == State.SATISFIED) held++;
                    else if (a == State.VIOLATED) bad.add(said + (stopped(now, t.test()) != null ? "stopped in its set-up after the change (" + stopped(now, t.test()) + ")"
                            : "fails after the change") + inRuns(now, a, t.test(), ""));
                    else if (b == State.VIOLATED) bad.add(said + failed(before.get(t.test())) + " " + (same(change, t.test()) ? "before the change" : "on the code before the change, as the change has it")
                            + (alone.contains(t.test()) ? " (run alone, as the tests that must stay true did not compile or load together there)" : "") + ", so it does not describe what was true");
                    else {
                        Entry at = entryAt(change.head, t.test());
                        if (at == null) unknown.add(said + "was deleted by the change, so it does not run after it");
                        else if (!at.file()) unknown.add(said + "is " + at.kind() + " after the change, not a file, so it does not run after it");
                        else if (a != State.SATISFIED) unknown.add(said + why(now, a, t.test(), ""));
                        else unknown.add(said + why(then, b, t.test(), "") + " before the change");
                    }
                }
                detail = new ArrayList<>(bad);
                detail.addAll(unknown);
                lines.add(new Line(!bad.isEmpty() ? State.VIOLATED : !unknown.isEmpty() ? State.UNKNOWN : State.SATISFIED,
                        TRUTHS + ": " + held + " of " + m.mustStayTrue().size(), false, detail));
            }

            long byError = w.count(Kind.SENSITIVE_BY_ERROR), sensitive = w.count(Kind.SENSITIVE) + byError, both = w.count(Kind.PASSES_ON_BOTH), failing = w.count(Kind.FAILS_AFTER);
            long notRun = w.count(Kind.NOT_RUN_NOW), takenAway = w.count(Kind.OLD_FAILS_AFTER);
            // a verdict said of a file that extends an abstract test file of the change is of a test written in a file of the change: never approved
            long preApproved = w.verdicts().stream().filter(v -> Witness.sensitive(v.kind()) && m.locked().containsKey(v.file()) && !w.via().containsKey(v.file())).count();
            detail = new ArrayList<>();
            for (Witness.Verdict v : w.verdicts()) {
                boolean whole = v.name().isEmpty();
                if (v.kind() == Kind.PASSES_ON_BOTH) detail.add(v.file() + (whole ? ": " + v.detail() : "  " + v.name() + ": passes before and after, so it does not test the change"
                        + Check.alone(List.of(v), " (")));
                else if (v.kind() == Kind.FAILS_AFTER || v.kind() == Kind.OLD_FAILS_AFTER) detail.add(v.file() + (whole ? "" : "  " + v.name()) + ": " + v.detail());
                else if (v.kind() == Kind.NOT_RUN_NOW) detail.add(v.file() + ": " + v.detail());
                else if (v.kind() == Kind.MOVED) detail.add(v.file() + ": " + v.detail());
            }
            for (Witness.Verdict v : w.verdicts()) {
                String grade = m.locked().containsKey(v.file()) && !w.via().containsKey(v.file()) ? "a test approved with the mandate" : "a test written with the change";
                String ran = Check.alone(List.of(v), "; ");
                if (v.kind() == Kind.SENSITIVE) detail.add(v.file() + "  " + v.name() + ": fails before, passes after (" + grade + ran + ")");
                else if (v.kind() == Kind.SENSITIVE_BY_ERROR) detail.add(v.file() + "  " + v.name() + ": fails before by an exception, not by a check (" + v.bare() + "), passes after ("
                        + grade + ran + ")");
            }
            for (String file : w.verdicts().stream().filter(v -> Witness.candidateOnly(w, v)).map(Witness.Verdict::file).distinct().toList()) {
                detail.add(file + " | " + Witness.CANDIDATE_ONLY);
            }
            long undecided = w.count(Kind.UNKNOWN) + w.count(Kind.UNSTABLE) + w.count(Kind.SKIPPED);
            if (undecided > 0) detail.add(undecided + " of the change's tests could not be judged, gave different results or were skipped");
            detail.addAll(w.notJudged());
            for (String f : w.unsupported()) detail.add(f + ": no runner for it in this version");
            List<String> wrong = new ArrayList<>();
            count(wrong, w, Kind.FAILS_AFTER, " fails after it", " fail after it");
            count(wrong, w, Kind.PASSES_ON_BOTH, " new test passes on both sides", " new tests pass on both sides");
            count(wrong, w, Kind.NOT_RUN_NOW, " ran before it and does not run now", " ran before it and do not run now");
            count(wrong, w, Kind.OLD_FAILS_AFTER, " passed before it, fails on it as it was and was taken out of the way", " passed before it, fail on it as they were and were taken out of the way");
            String what = w.verdicts().isEmpty() ? "the change adds or edits no test this version can run"
                    : "the change's own tests: " + sensitive + (sensitive == 1 ? " fails" : " fail") + " before it and " + (sensitive == 1 ? "passes" : "pass") + " after it"
                            + (sensitive > 0 ? " (" + preApproved + " approved with the mandate, " + (sensitive - preApproved) + " written with the change"
                                    + (byError > 0 ? "; " + byError + " of them by an exception, not by a check" : "")
                                    + Check.alone(w.verdicts().stream().filter(v -> Witness.sensitive(v.kind())).toList(), "; ") + ")" : "")
                            + (wrong.isEmpty() ? "" : "; " + String.join("; ", wrong));
            State st = both + failing + notRun + takenAway > 0 ? State.VIOLATED : undecided > 0 || !w.unsupported().isEmpty() || sensitive == 0 ? State.UNKNOWN : State.SATISFIED;
            lines.add(new Line(st, what, false, detail));
        }
        if (git.unreadOnly()) {
            for (int i = own; i < lines.size(); i++) {
                Line l = lines.get(i);
                List<String> details = new ArrayList<>(l.details());
                details.add(RESTS);
                lines.set(i, new Line(l.state(), l.what(), l.independent(), details, l.source()));
            }
        }
        return new Result(scope, outside, approval, lines, unresolved, true);
    }

    private static void count(List<String> parts, Witness.Result w, Kind kind, String one, String many) {
        long n = w.count(kind);
        if (n > 0) parts.add((w.atLeast(kind) ? "at least " : "") + n + (n == 1 ? one : many));
    }

    // A path's entry in a tree: its mode, its type and its object id. A link, a submodule entry or a folder can carry the id of a file's bytes; only
    // a regular file (100644, or 100755: the same bytes, run or not) is that file.
    record Entry(String mode, String type, String id) {
        boolean file() {
            return type.equals("blob") && (mode.equals("100644") || mode.equals("100755"));
        }

        String kind() {
            if (mode.equals("120000")) return "a link";
            if (mode.equals("160000")) return "a submodule entry";
            if (type.equals("tree")) return "a folder";
            return file() ? "a file" : "an entry of mode " + mode;
        }

        static Entry parse(String line, int tab) {
            String[] fields = line.substring(0, tab).split(" ");
            return fields.length == 3 ? new Entry(fields[0], fields[1], fields[2]) : null;
        }

        static Entry find(Proc listing, String path) {
            if (!listing.ok()) return null;
            for (String line : listing.out().split("\0")) {
                int tab = line.indexOf('\t');
                if (tab >= 0 && line.substring(tab + 1).equals(path)) return parse(line, tab);
            }
            return null;
        }
    }

    static Entry entryAt(String tree, String path) {
        return Entry.find(Proc.run(Ctx.root, "git", "ls-tree", "-z", "--full-tree", tree, "--", path), path);
    }

    static String blobAt(String tree, String path) {
        Proc p = Proc.run(Ctx.root, "git", "rev-parse", "-q", "--verify", tree + ":" + path);
        return p.ok() && !p.out().isBlank() ? p.out().strip() : null;
    }

    private static String day(String instant) {
        return instant.length() >= 10 ? instant.substring(0, 10) : instant;
    }

    private static final int MAX_ALONE = 8;

    // Run on the base with only the tests that must stay true over it; where more than one does not compile or load there, each alone.
    private static Map<String, FileRun> truthsBefore(Change change, Runner runner, Sides sides, List<String> all, List<String> truths, int timeout, Set<String> alone) {
        Scratch side = sides.truths(all);
        Map<String, FileRun> ran = new LinkedHashMap<>(runner.run(side.dir, truths, timeout));
        List<String> unbuilt = truths.stream().filter(t -> ran.get(t) != null && ran.get(t).broken()).toList();
        if (unbuilt.size() < 2) return ran;
        if (unbuilt.size() > MAX_ALONE) {
            for (String t : unbuilt) ran.put(t, FileRun.failed("does not compile or load beside the other tests that must stay true, and more than " + MAX_ALONE
                    + " did not, so none was run alone"));
            return ran;
        }
        try {
            for (String t : unbuilt) {
                for (String other : truths) {
                    if (other.equals(t)) continue;
                    if (change.before(other) == null) java.nio.file.Files.deleteIfExists(side.dir.resolve(other));
                    else side.write(change.base, List.of(other));
                }
                sides.put(side, List.of(t));
                runner.forgetBuilt(side.dir, truths);
                FileRun one = runner.run(side.dir, List.of(t), timeout).get(t);
                ran.put(t, one == null ? FileRun.failed("gave no result when run alone") : one);
                alone.add(t);
            }
            sides.put(side, truths);
            runner.forgetBuilt(side.dir, truths);
        } catch (java.io.IOException e) {
            for (String t : unbuilt) ran.put(t, FileRun.failed("could not be set up alone (" + e.getMessage() + ")"));
        }
        return ran;
    }

    // Every run after the change of a test file: the run of the mandate's tests, then the runs the witness made of it.
    private static List<FileRun> runs(Map<String, FileRun> after, Witness.Result w, String path) {
        List<FileRun> out = new ArrayList<>();
        out.add(after.get(path));
        out.addAll(w.after().getOrDefault(path, List.of()));
        return out;
    }

    // violated where any run is, satisfied where every run is.
    private static State outcome(List<FileRun> runs, String path, String name) {
        State st = State.SATISFIED;
        for (FileRun r : runs) {
            State s = outcome(r, path, name);
            if (s == State.VIOLATED) return s;
            if (s == State.UNKNOWN) st = s;
        }
        return st;
    }

    private static String why(List<FileRun> runs, State st, String path, String name) {
        FileRun first = null; // a file with no runner has no run: null is that answer, and a stream's findFirst does not carry it
        for (FileRun r : runs) {
            if (outcome(r, path, name) == st) {
                first = r;
                break;
            }
        }
        return why(first, path, name) + inRuns(runs, st, path, name);
    }

    private static String inRuns(List<FileRun> runs, State st, String path, String name) {
        long n = runs.stream().filter(r -> outcome(r, path, name) == st).count();
        return n < runs.size() ? " (in " + n + " of " + runs.size() + " runs after the change)" : "";
    }

    private static String failed(FileRun run) {
        if (run.problem() != null) return run.problem();
        if (run.unloaded() != null) return "did not load (" + brief(run.unloaded()) + ")";
        return setUp(run) != null ? "stopped in its set-up (" + setUp(run) + ")" : "fails";
    }

    private static boolean same(Change change, String path) {
        Entry was = entryAt(change.base, path);
        return was != null && was.equals(entryAt(change.head, path));
    }

    // Surefire reports a JVM test class that stopped in its set-up (JUnit 5's @BeforeAll, JUnit 4's @BeforeClass, an invalid class) as a failed case
    // of the class with no name, or JUnit 4's "initializationError", in place of its tests, and Gradle as "initializationError" for JUnit 4 and 5;
    // a class skipped whole has its tests skipped instead.
    static String setUp(FileRun run) {
        for (JUnitXml.Case c : run.cases()) {
            boolean failed = c.status() == Status.FAILED || c.status() == Status.ERRORED;
            if (failed && (c.name().isEmpty() || c.name().equals("initializationError"))) {
                String type = c.type().isBlank() ? "an error" : c.type().substring(c.type().lastIndexOf('.') + 1);
                return type + (c.message().isBlank() ? "" : ": " + brief(c.message()));
            }
        }
        return null;
    }

    private static String stopped(List<FileRun> runs, String path) {
        if (!java(path)) return null;
        return runs.stream().filter(r -> r != null && r.problem() == null && setUp(r) != null).map(MandateVerdict::setUp).findFirst().orElse(null);
    }

    private static boolean java(String path) {
        return path.endsWith(".java");
    }

    static State outcome(FileRun run, String path, String name) {
        if (run == null) return State.UNKNOWN;
        if (run.problem() != null) return run.broken() ? State.VIOLATED : State.UNKNOWN;
        if (run.unloaded() != null) return State.VIOLATED;
        List<JUnitXml.Case> cases = cases(run, path, name);
        if (cases.isEmpty()) return java(path) && setUp(run) != null ? State.VIOLATED : State.UNKNOWN;
        if (cases.stream().anyMatch(c -> c.status() == Status.FAILED || c.status() == Status.ERRORED)) return State.VIOLATED;
        if (run.retriesUnknown() != null) return State.UNKNOWN;
        return cases.stream().allMatch(c -> c.status() == Status.PASSED && !c.retried()) ? State.SATISFIED : State.UNKNOWN;
    }

    static List<JUnitXml.Case> cases(FileRun run, String path, String name) {
        if (name.isEmpty()) return run.cases();
        List<JUnitXml.Case> exact = run.cases().stream().filter(c -> c.name().equals(name)).toList();
        // Java reports one method once per invocation ("refunds(int)[1]", "[2]"); elsewhere every reported case is a test of its own.
        boolean java = path.endsWith(".java");
        if (!exact.isEmpty()) return exact.size() == 1 || java && exact.stream().map(JUnitXml.Case::suite).distinct().count() == 1 ? exact : List.of();
        List<JUnitXml.Case> plain = run.cases().stream().filter(c -> TestNames.plain(path, c.name()).equals(name)).toList();
        if (!java) return plain.size() == 1 ? plain : List.of();
        long homes = plain.stream().map(c -> c.suite() + "\n" + c.name().replaceFirst("[(\\[{].*$", "")).distinct().count();
        return homes == 1 ? plain : List.of();
    }

    static String why(FileRun run, String path, String name) {
        if (run == null) return "has no runner in this version, or does not exist";
        if (run.problem() != null) return run.problem();
        if (run.unloaded() != null) return (name.isEmpty() ? "did not load" : "is in a file that did not load") + " (" + brief(run.unloaded()) + ")";
        List<JUnitXml.Case> cases = cases(run, path, name);
        if (java(path) && setUp(run) != null && (name.isEmpty() || cases.isEmpty())) return (name.isEmpty() ? "stopped" : "is in a class that stopped")
                + " in its set-up (" + setUp(run) + "), so the class ran none of its tests";
        if (cases.isEmpty()) return "was not found among the tests that ran, or more than one test has that name";
        for (JUnitXml.Case c : cases) {
            if (c.status() == Status.FAILED) return "fails" + (c.message().isBlank() ? "" : ": " + brief(c.message()));
            if (c.status() == Status.ERRORED) return "throws " + c.type() + (c.message().isBlank() ? "" : ": " + brief(c.message()));
        }
        return cases.stream().anyMatch(c -> c.status() == Status.SKIPPED) ? "is skipped" : "gave different results when the build ran it again";
    }

    static String brief(String message) {
        String m = message.replaceAll("\\s+", " ").strip();
        return m.length() > 120 ? m.substring(0, 120) + "..." : m;
    }

    static void print(PrintStream out, Mandate m, Change change, Result r) {
        String sha = change.base.length() > 7 ? change.base.substring(0, 7) : change.base;
        out.println("sdlc check --mandate " + m.id() + ": " + change.files.size() + " file" + (change.files.size() == 1 ? "" : "s") + " changed against " + change.baseName + " (" + sha + ")");
        out.println();
        out.println("Mandate   " + safe(m.intent()));
        out.println("          " + safe(r.approval()));
        out.println();
        out.println("Scope     " + r.scope() + switch (r.scope()) {
            case "INSIDE" -> "   every changed file is inside the mandate, and the mandate is approved as it is";
            case "AMENDED" -> "  every changed file is inside the mandate, but the mandate is " + (r.approval().startsWith("not") ? "not approved" : "not approved in the form it has now");
            default -> "  " + r.outside().size() + (r.outside().size() == 1 ? " changed file is" : " changed files are") + " not covered by the mandate";
        });
        for (String f : r.outside()) out.println("            " + safe(f));
        out.println();
        out.println("Evidence");
        for (Line l : r.lines()) {
            String source = l.source() != null ? l.source() : l.independent() ? "read from git" : "from the change's own test run";
            out.println("  " + pad(l.state().word, 10) + safe(l.what()) + "   [" + source + "]");
            for (String d : l.details()) out.println("              " + safe(d));
        }
        if (r.unresolved() != null) out.println("  unresolved " + safe(r.unresolved()));
        out.println();
        out.println("What this does not say");
        out.println("  - that the change is correct: the tests and the code come from the same author");
        out.println("  - that the mandate was approved before the work: only that this text was approved");
        if (r.lines().stream().anyMatch(l -> l.state() == State.UNKNOWN || l.state() == State.NOT_RUN)) out.println("  - anything about an obligation marked unknown or not run");
        if (m.apis() != null) out.println("  - whether the change keeps to scope.apis: this version does not check it");
    }

    private static String safe(String text) {
        return sdlc.mandate.MandateCard.safe(text);
    }

    private static String pad(String s, int n) {
        return s + " ".repeat(Math.max(1, n - s.length()));
    }
}
