package sdlc.check;

import static java.util.stream.Collectors.groupingBy;
import static sdlc.mandate.MandateCard.safe;

import java.io.PrintStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import sdlc.check.JUnitXml.Case;
import sdlc.check.JUnitXml.Status;
import sdlc.check.Runner.FileRun;
import sdlc.check.Witness.Kind;
import sdlc.core.Ctx;
import sdlc.mandate.Mandate;
import sdlc.mandate.SelfApproval;
import sdlc.util.Proc;

record MandateVerdict(Mandate mandate, Change change, List<Runner> runners, int runs, int timeout) {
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

        Line qualified() {
            List<String> notes = new ArrayList<>(details);
            notes.add(RESTS);
            return new Line(state, what, independent, notes, source);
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
        Mandate.Loaded read = Mandate.loaded(Ctx.root, opt.get("mandate"));
        Change change = Change.of(opt.get("base"));
        boolean plan = opt.containsKey("review-plan");
        if (plan) suite.requireNoFault();
        boolean preflight = plan || opt.containsKey("standalone");
        boolean requireApproval = preflight || opt.containsKey("require-approval");
        var check = new MandateVerdict(read.mandate(), change, runners, runs, timeout);
        Result r = check.judge(read.blob(), opt, requireApproval, preflight ? suite : null);
        PrintStream out = sdlc.util.SafeOut.stream(System.out);
        print(out, read.mandate(), change, r);
        if (requireApproval && !r.scope().equals("INSIDE")) {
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

    static Set<String> tests(Mandate m) {
        Set<String> tests = new LinkedHashSet<>();
        for (Mandate.Scenario s : m.scenarios()) tests.add(s.path());
        for (Mandate.Truth t : m.mustStayTrue()) tests.add(t.test());
        return tests;
    }

    // The changed files the mandate does not cover; its own file is not counted.
    static List<String> outside(Mandate m, Change change) {
        String own = Mandate.DIR + "/" + m.id() + ".json";
        List<String> outside = new ArrayList<>();
        Predicate<String> inScope = change.files.size() > 1 ? m.scopeMatcher() : m::inScope;
        for (Change.File f : change.files) if (!f.path().equals(own) && !inScope.test(f.path())) outside.add(f.path());
        return outside;
    }

    // Only the two verdict lines and selected paths survive the build inspection.
    record FromGit(Line locks, Line build, boolean unreadOnly, BuildTrees.Entries base, BuildTrees.Entries head) {
        List<Line> lines() {
            return List.of(locks, build);
        }

        boolean canRun() {
            return build.state() == State.SATISFIED || unreadOnly;
        }

        String buildWhy() {
            String change = build.state() == State.VIOLATED ? "changed" : "may have changed";
            return "the build " + change + ", so no test result of this run can be relied on";
        }

        boolean same(String path) {
            Entry was = base.get(path);
            return was != null && was.equals(head.get(path));
        }

        // Vitest may reveal more files when started on the code before the change.
        FromGit started(VitestStart.Found found) {
            if (found == null) return this;
            State state = build.state();
            List<String> details = build.details();
            boolean unread = unreadOnly;
            if (!found.violated().isEmpty()) {
                state = State.VIOLATED;
                details = found.violated();
                unread = false;
            } else if (!found.unknown().isEmpty()) {
                details = new ArrayList<>(state == State.SATISFIED ? List.of() : details);
                details.addAll(found.unknown());
                state = State.UNKNOWN;
                unread = false;
            }
            Line line = new Line(state, build.what(), true, details, VitestStart.SOURCE);
            return new FromGit(locks, line, unread, base, head);
        }
    }

    static final String RESTS = "this result rests on a Vitest configuration that this check cannot read (see the line of build files and test configuration)";

    static FromGit fromGit(Mandate m, Change change) {
        return inspect(m, change, Set.of()).verdict();
    }

    // A report can also use the head listing to match test cases. Other checks release it before running builds.
    record Inspection(FromGit verdict, BuildTrees.Tree head) {}

    static Inspection inspect(Mandate m, Change change, Set<String> tests) {
        Set<String> folders = folders(change);
        Set<String> inspect = new LinkedHashSet<>(m.locked().keySet());
        inspect.addAll(folders);
        inspect.addAll(tests);
        BuildTrees trees = new BuildTrees(change, inspect);
        List<String> broken = new ArrayList<>();
        for (Map.Entry<String, String> e : m.locked().entrySet()) {
            Entry now = trees.head.entries.get(e.getKey());
            if (now == null) broken.add(e.getKey() + " is gone");
            else if (!now.file()) broken.add(e.getKey() + " is " + now.kind() + ", not a file");
            else if (!now.id().equals(e.getValue())) broken.add(e.getKey() + " is not the file the mandate names");
        }
        String whatLocked = m.locked().isEmpty() ? "the mandate locks no tests" : "locked tests are the files the mandate names (" + m.locked().size() + ")";
        Line locks = new Line(broken.isEmpty() ? State.SATISFIED : State.VIOLATED, whatLocked, true, broken);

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
            Entry before = trees.base.entries.get(path), after = trees.head.entries.get(path);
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
        Line config = new Line(buildState, "build files and test configuration are unchanged", true, build.isEmpty() ? maybe : build);
        boolean unreadOnly = build.isEmpty() && !maybe.isEmpty() && named.unknown().containsAll(maybe);
        return new Inspection(new FromGit(locks, config, unreadOnly, trees.base.entries, trees.head.entries), trees.head);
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

    private Result judge(String blob, Map<String, String> opt, boolean requireApproval, Acceptance planned) {
        List<String> outside = outside(mandate, change);

        SelfApproval.Record approved = SelfApproval.of(Ctx.root, mandate.id());
        boolean inForce = approved != null && approved.blob().equals(blob);
        String approval;
        if (approved == null) approval = "not approved";
        else {
            String by = approved.by() + " on " + day(approved.at());
            approval = inForce ? "approved by " + by + " (their own approval, recorded on this machine)" : "edited since it was approved by " + by + ": approve it again";
        }
        String scope = !outside.isEmpty() ? "OUTSIDE" : inForce ? "INSIDE" : "AMENDED";

        FromGit git = fromGit(mandate, change);
        boolean noRun = opt.containsKey("no-run") || requireApproval && !scope.equals("INSIDE");
        boolean start = !noRun && git.canRun();
        if (start && planned != null) planned.preflight(change, runners);
        String unresolved = inForce && mandate.failsIf() != null && approved.covers().isBlank()
                ? "\"this fails if " + mandate.failsIf() + "\": the approver named no test that covers it" : null;
        try (Sides sides = new Sides(change, runners, opt.containsKey("parallel"))) {
            // Ask Vitest before anything in the change runs. The start may change the verdict.
            if (start) git = git.started(VitestStart.ask(mandate, change, runners, sides, timeout));
            List<Line> lines = new ArrayList<>(git.lines());
            if (noRun || !git.canRun()) {
                State s = noRun ? State.NOT_RUN : State.UNKNOWN;
                List<String> why = noRun ? List.of() : List.of(git.buildWhy());
                lines.add(new Line(s, SCENARIOS, false, why));
                if (!mandate.mustStayTrue().isEmpty()) lines.add(new Line(s, TRUTHS, false, why));
                lines.add(new Line(s, WITNESS, false, why));
                return new Result(scope, outside, approval, lines, unresolved, false);
            }

            int own = lines.size();
            addResults(sides, git, lines);
            if (git.unreadOnly()) lines.subList(own, lines.size()).replaceAll(Line::qualified);
            return new Result(scope, outside, approval, lines, unresolved, true);
        }
    }

    private void addResults(Sides sides, FromGit git, List<Line> lines) {
        Set<String> wanted = tests(mandate);
        var owned = Runners.group(wanted, Runners.owner(runners, sides.head().dir), f -> {});
        Map<String, FileRun> after = new LinkedHashMap<>();
        for (Map.Entry<Runner, List<String>> e : owned.entrySet()) after.putAll(e.getKey().run(sides.head().dir, e.getValue(), timeout));
        Map<String, FileRun> before = new LinkedHashMap<>();
        Set<String> alone = new LinkedHashSet<>();
        if (!mandate.mustStayTrue().isEmpty()) {
            Set<String> all = truthFiles(mandate);
            for (Map.Entry<Runner, List<String>> e : owned.entrySet()) {
                List<String> truths = e.getValue().stream().filter(all::contains).toList();
                if (!truths.isEmpty()) before.putAll(truthsBefore(e.getKey(), sides, all, truths, alone));
            }
        }

        Witness.Result w = Witness.run(change, runners, runs, timeout, sides);
        Map<String, List<TestRun>> results = new LinkedHashMap<>();
        for (String path : wanted) {
            var all = Stream.concat(Stream.of(after.get(path)), w.after().getOrDefault(path, List.of()).stream());
            results.put(path, all.map(run -> new TestRun(path, run)).toList());
        }

        List<String> bad = new ArrayList<>(), unknown = new ArrayList<>();
        for (Mandate.Scenario s : mandate.scenarios()) {
            Summary result = outcome(results.get(s.path()), s.name());
            if (result.state() != State.SATISFIED) (result.state() == State.VIOLATED ? bad : unknown).add(s + " " + result.why());
        }
        lines.add(tally(SCENARIOS, mandate.scenarios().size(), bad, unknown));

        if (!mandate.mustStayTrue().isEmpty()) {
            bad = new ArrayList<>();
            unknown = new ArrayList<>();
            for (Mandate.Truth t : mandate.mustStayTrue()) {
                Summary now = outcome(results.get(t.test()), "");
                Match then = new TestRun(t.test(), before.get(t.test())).test("");
                State b = then.state(), a = now.state();
                String said = "\"" + t.is() + "\": " + t.test() + " ";
                if (b == State.SATISFIED && a == State.SATISFIED) continue;
                if (a == State.VIOLATED) bad.add(said + (now.stopped() != null ? "stopped in its set-up after the change (" + now.stopped() + ")"
                        : "fails after the change") + now.frequency());
                else if (b == State.VIOLATED) bad.add(said + failed(before.get(t.test())) + " " + (git.same(t.test()) ? "before the change" : "on the code before the change, as the change has it")
                        + (alone.contains(t.test()) ? " (run alone, as the tests that must stay true did not compile or load together there)" : "") + ", so it does not describe what was true");
                else {
                    Entry at = git.head().get(t.test());
                    if (at == null) unknown.add(said + "was deleted by the change, so it does not run after it");
                    else if (!at.file()) unknown.add(said + "is " + at.kind() + " after the change, not a file, so it does not run after it");
                    else if (a != State.SATISFIED) unknown.add(said + now.why());
                    else unknown.add(said + then.why() + " before the change");
                }
            }
            lines.add(tally(TRUTHS, mandate.mustStayTrue().size(), bad, unknown));
        }

        long byError = w.count(Kind.SENSITIVE_BY_ERROR), sensitive = w.count(Kind.SENSITIVE) + byError;
        // a verdict said of a file that extends an abstract test file of the change is of a test written in a file of the change: never approved
        var noticed = w.verdicts().stream().filter(v -> Witness.sensitive(v.kind())).toList();
        long preApproved = 0;
        List<String> detail = new ArrayList<>();
        for (Witness.Verdict v : w.verdicts()) {
            boolean whole = v.name().isEmpty();
            if (v.kind() == Kind.PASSES_ON_BOTH) detail.add(v.file() + (whole ? ": " + v.detail() : "  " + v.name() + ": passes before and after, so it does not test the change"
                    + Check.alone(List.of(v), " (")));
            else if (v.kind() == Kind.FAILS_AFTER || v.kind() == Kind.OLD_FAILS_AFTER) detail.add(v.file() + (whole ? "" : "  " + v.name()) + ": " + v.detail());
            else if (v.kind() == Kind.NOT_RUN_NOW || v.kind() == Kind.MOVED) detail.add(v.file() + ": " + v.detail());
        }
        for (Witness.Verdict v : noticed) {
            boolean locked = mandate.locked().containsKey(v.file()) && !w.via().containsKey(v.file());
            if (locked) preApproved++;
            String grade = locked ? "a test approved with the mandate" : "a test written with the change";
            String ran = Check.alone(List.of(v), "; ");
            if (v.kind() == Kind.SENSITIVE) detail.add(v.file() + "  " + v.name() + ": fails before, passes after (" + grade + ran + ")");
            else detail.add(v.file() + "  " + v.name() + ": fails before by an exception, not by a check (" + v.bare() + "), passes after ("
                    + grade + ran + ")");
        }
        detail.addAll(w.candidateNotes());
        long undecided = w.count(Kind.UNKNOWN, Kind.UNSTABLE, Kind.SKIPPED);
        if (undecided > 0) detail.add(undecided + " of the change's tests could not be judged, gave different results or were skipped");
        detail.addAll(w.notJudged());
        for (String f : w.unsupported()) detail.add(f + ": no runner for it in this version");
        List<String> wrong = new ArrayList<>();
        Check.part(wrong, w, Kind.FAILS_AFTER, " fails after it", " fail after it");
        Check.part(wrong, w, Kind.PASSES_ON_BOTH, " new test passes on both sides", " new tests pass on both sides");
        Check.part(wrong, w, Kind.NOT_RUN_NOW, " ran before it and does not run now", " ran before it and do not run now");
        Check.part(wrong, w, Kind.OLD_FAILS_AFTER, " passed before it, fails on it as it was and was taken out of the way", " passed before it, fail on it as they were and were taken out of the way");
        String what = w.verdicts().isEmpty() ? "the change adds or edits no test this version can run"
                : "the change's own tests: " + sensitive + (sensitive == 1 ? " fails" : " fail") + " before it and " + (sensitive == 1 ? "passes" : "pass") + " after it"
                        + (sensitive > 0 ? " (" + preApproved + " approved with the mandate, " + (sensitive - preApproved) + " written with the change"
                                + (byError > 0 ? "; " + byError + " of them by an exception, not by a check" : "")
                                + Check.alone(noticed, "; ") + ")" : "")
                        + (wrong.isEmpty() ? "" : "; " + String.join("; ", wrong));
        State st = !wrong.isEmpty() ? State.VIOLATED : undecided > 0 || !w.unsupported().isEmpty() || sensitive == 0 ? State.UNKNOWN : State.SATISFIED;
        lines.add(new Line(st, what, false, detail));
    }

    private static Line tally(String label, int total, List<String> bad, List<String> unknown) {
        State state = !bad.isEmpty() ? State.VIOLATED : !unknown.isEmpty() ? State.UNKNOWN : State.SATISFIED;
        List<String> details = new ArrayList<>(bad);
        details.addAll(unknown);
        return new Line(state, label + ": " + (total - details.size()) + " of " + total, false, details);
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

    static Set<String> truthFiles(Mandate m) {
        return m.mustStayTrue().stream().map(Mandate.Truth::test).collect(java.util.stream.Collectors.toCollection(LinkedHashSet::new));
    }

    private static final int MAX_ALONE = 8;

    // Run on the base with only the tests that must stay true over it; where more than one does not compile or load there, each alone.
    private Map<String, FileRun> truthsBefore(Runner runner, Sides sides, Set<String> all, List<String> truths, Set<String> alone) {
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
                sides.isolate(side, runner, truths, t);
                FileRun one = runner.run(side.dir, List.of(t), timeout).get(t);
                ran.put(t, one == null ? FileRun.failed("gave no result when run alone") : one);
                alone.add(t);
            }
            sides.restoreTruths(runner, truths);
        } catch (java.io.IOException e) {
            for (String t : unbuilt) ran.put(t, FileRun.failed("could not be set up alone (" + e.getMessage() + ")"));
        }
        return ran;
    }

    // Keep one view of each run for all the scenarios which name it. Index only when a file is queried again.
    static final class TestRun {
        final FileRun run;
        private final String path, stopped;
        private Map<String, List<Case>> byPlain;
        private boolean asked;

        TestRun(String path, FileRun run) {
            this.path = path;
            this.run = run;
            stopped = path.endsWith(".java") && run != null && run.problem() == null ? setUp(run) : null;
        }

        Match test(String name) {
            return new Match(run, name.isEmpty(), stopped, run == null ? List.of() : name.isEmpty() ? run.cases() : select(name));
        }

        private List<Case> select(String name) {
            List<Case> group = run.cases();
            if (asked) {
                // Exact matches also share the query's plain name. Index once and keep report order within each group.
                if (byPlain == null) byPlain = group.stream().collect(groupingBy(c -> TestNames.plain(path, c.name())));
                group = byPlain.getOrDefault(TestNames.plain(path, name), List.of());
            }
            asked = true;
            List<Case> cases = group.stream().filter(c -> c.name().equals(name)).toList();
            boolean exact = !cases.isEmpty();
            if (!exact) cases = group.stream().filter(c -> TestNames.plain(path, c.name()).equals(name)).toList();
            if (cases.size() <= 1) return cases;
            // Java can report one method once per invocation. Elsewhere every case is a separate test.
            if (!path.endsWith(".java")) return List.of();
            long homes = cases.stream().map(c -> exact ? c.suite() : c.suite() + "\n" + c.name().replaceFirst("[(\\[{].*$", "")).distinct().limit(2).count();
            return homes == 1 ? cases : List.of();
        }
    }

    record Match(FileRun run, boolean whole, String stopped, List<Case> cases) {
        State state() {
            if (run == null) return State.UNKNOWN;
            if (run.problem() != null) return run.broken() ? State.VIOLATED : State.UNKNOWN;
            if (run.unloaded() != null) return State.VIOLATED;
            if (cases.isEmpty()) return stopped != null ? State.VIOLATED : State.UNKNOWN;
            State state = run.retriesUnknown() == null ? State.SATISFIED : State.UNKNOWN;
            for (Case c : cases) {
                if (c.failed()) return State.VIOLATED;
                if (c.status() != Status.PASSED || c.retried()) state = State.UNKNOWN;
            }
            return state;
        }

        String why() {
            if (run == null) return "has no runner in this version, or does not exist";
            if (run.problem() != null) return run.problem();
            if (run.unloaded() != null) return (whole ? "did not load" : "is in a file that did not load") + " (" + Check.brief(run.unloaded(), 120) + ")";
            if (stopped != null && (whole || cases.isEmpty())) return (whole ? "stopped" : "is in a class that stopped")
                    + " in its set-up (" + stopped + "), so the class ran none of its tests";
            if (cases.isEmpty()) return "was not found among the tests that ran, or more than one test has that name";
            for (Case c : cases) if (c.failed()) {
                return (c.status() == Status.FAILED ? "fails" : "throws " + c.type()) + (c.message().isBlank() ? "" : ": " + Check.brief(c.message(), 120));
            }
            return cases.stream().anyMatch(c -> c.status() == Status.SKIPPED) ? "is skipped" : "gave different results when the build ran it again";
        }
    }

    private record Summary(State state, String why, String stopped, String frequency) {}

    // The first violation takes precedence, then the first unknown. Count every run in that state.
    private static Summary outcome(List<TestRun> runs, String name) {
        State state = State.SATISFIED;
        String why = "", stopped = null;
        int count = 0;
        for (TestRun run : runs) {
            Match match = run.test(name);
            if (stopped == null) stopped = match.stopped();
            State next = match.state();
            if (next == state) count++;
            else if (next == State.VIOLATED || state == State.SATISFIED) {
                state = next;
                why = match.why();
                count = 1;
            }
        }
        String frequency = count < runs.size() ? " (in " + count + " of " + runs.size() + " runs after the change)" : "";
        return new Summary(state, why + frequency, stopped, frequency);
    }

    private static String failed(FileRun run) {
        if (run.problem() != null) return run.problem();
        if (run.unloaded() != null) return "did not load (" + Check.brief(run.unloaded(), 120) + ")";
        String stopped = setUp(run);
        return stopped != null ? "stopped in its set-up (" + stopped + ")" : "fails";
    }

    // Surefire reports a JVM test class that stopped in its set-up (JUnit 5's @BeforeAll, JUnit 4's @BeforeClass, an invalid class) as a failed case
    // of the class with no name, or JUnit 4's "initializationError", in place of its tests, and Gradle as "initializationError" for JUnit 4 and 5;
    // a class skipped whole has its tests skipped instead.
    private static String setUp(FileRun run) {
        for (Case c : run.cases()) {
            if (c.failed() && (c.name().isEmpty() || c.name().equals("initializationError"))) {
                return c.shortType() + (c.message().isBlank() ? "" : ": " + Check.brief(c.message(), 120));
            }
        }
        return null;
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

    private static String pad(String s, int n) {
        return s + " ".repeat(Math.max(1, n - s.length()));
    }
}
