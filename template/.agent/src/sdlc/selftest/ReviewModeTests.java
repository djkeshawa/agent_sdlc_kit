package sdlc.selftest;

import static sdlc.selftest.Asserts.check;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import sdlc.check.ReviewMode;
import sdlc.check.ReviewMode.Inputs;
import sdlc.check.ReviewMode.Mark;
import sdlc.check.ReviewMode.Mode;
import sdlc.check.ReviewMode.Obligation;
import sdlc.check.ReviewMode.Reason;
import sdlc.check.ReviewMode.Result;
import sdlc.check.ReviewMode.Why;

// The review mode in shadow: one fixture that gets Exception review, and each reason flipping it to Full review on its own; any label means Full.
final class ReviewModeTests {
    private ReviewModeTests() {}

    private static final List<String> LABELS = List.of(
            "the change touches files that decide how this report is made or what it is checked against:",
            "the change touches the sdlc tool in the checkout, its hooks, or the settings, skills, commands and MCP servers of the agents. This report ran none of them. "
                    + "After a merge the team's machines run them:",
            "the change adds, moves or removes a submodule. Its files are not in this pull request and this report cannot read them; after a submodule update the "
                    + "team's machines hold them:",
            "the mandate `fix-search` is not in the pull request, though the base branch has it: the report uses the base branch's",
            "the pull request's copy of the mandate `fix-search` is a link, not a file: the report uses the base branch's",
            "the pull request's copy of the mandate `fix-search` is not the one at the tip of the base branch: the report uses the base branch's",
            "the mandate `fix-search` is not on the base branch: the pull request brings it, or the base branch deleted it, so nobody approved it there",
            "the mandate `fix-search` is not on the base branch and not in the pull request, so nobody approved it",
            "");

    // The inputs one at a time, starting from a pull request that gets Exception review.
    private static final class F {
        String mandate = "fix-search", problem;
        boolean copy, used, apis;
        List<String> outside = List.of();
        List<Obligation> obligations = new ArrayList<>(List.of(new Obligation(Mark.SATISFIED, "the change keeps to its files"),
                new Obligation(Mark.SATISFIED, "the build files are unchanged"), new Obligation(Mark.SATISFIED, "the scenarios pass"),
                new Obligation(Mark.UNKNOWN, "what must stay true passes before and after"), new Obligation(Mark.NOT_RUN, "the change's own tests fail before it")));
        Mark build = Mark.SATISFIED;
        Map<String, List<String>> labels = new LinkedHashMap<>();
        List<String> changed = List.of("src/main/java/com/acme/search/SearchService.java", "src/test/java/com/acme/search/SearchServiceTest.java");
        List<String> protectedPaths = List.of(".agent/**", ".github/workflows/**", "AGENTS.md", ".vscode/**");
        List<String> ask = List.of("src/main/java/com/acme/auth/**");
        int read = 2, unread;
        String lines;
        String state = "SATISFIED", basis = "REVIEW", reason = "a review approved the mandate";

        Inputs in() {
            return new Inputs(mandate, problem, copy, used, outside, apis, obligations, build, labels, changed, protectedPaths, ask, read, unread, lines);
        }

        Result decide() {
            return ReviewMode.decide(in(), state, basis, reason);
        }

        F base() {
            state = "UNKNOWN";
            basis = "BASE_TIP";
            reason = "the mandate is on the base branch unchanged; who approved it there this report cannot tell";
            return this;
        }
    }

    static void run() {
        fixtures();
        reasons();
        approvals();
        labels();
        notFull();
        wording();
    }

    private static void fixtures() {
        Result r = new F().decide();
        check("review mode: the fixture with an approval a review shows gets Exception review", r.mode() == Mode.EXCEPTION && r.reasons().isEmpty() && !r.assumed());
        check("review mode: Exception review that a review shows is named so", r.text().equals(ReviewMode.EXCEPTION));
        check("review mode: Exception review lists the conditions that hold", r.holds().contains("every changed file is inside the mandate's scope.paths")
                && r.holds().contains("2 test report files were read, and none was left unread") && r.holds().stream().anyMatch(h -> h.startsWith("a review shows")));
        check("review mode: no limit of a mandate on the base branch where a review shows the approval",
                r.cannotCheck().stream().noneMatch(c -> c.contains("rebase merge") || c.contains("assumes")));
        Result b = new F().base().decide();
        check("review mode: the mandate on the base branch unchanged gets Exception review on one assumption", b.mode() == Mode.EXCEPTION && b.assumed() && b.text().equals(ReviewMode.ASSUMED));
        check("review mode: the assumption is under what this report cannot check", b.cannotCheck().stream().anyMatch(c -> c.startsWith("who put the mandate on the base branch")));
        check("review mode: the limit that a rebase merge slips through is under what this report cannot check", b.cannotCheck().stream().anyMatch(c -> c.contains("a rebase merge")));
        check("review mode: assumed and shown by a review are told apart by a field", b.assumed() != r.assumed() && !b.text().equals(r.text()));
        check("review mode: the same inputs give the same result", new F().base().decide().equals(b));
    }

    // Each reason on its own turns the Exception fixture into Full review, and is the one reason named.
    private static void reasons() {
        only("no mandate", f -> f.mandate = null, Reason.NO_MANDATE);
        only("a declared mandate that cannot be used", f -> f.problem = "the mandate id has a space", Reason.MANDATE_PROBLEM);
        only("the pull request's copy of the mandate differs", f -> f.copy = true, Reason.COPY);
        only("a used mandate", f -> f.base().used = true, Reason.USED);
        only("a used mandate, with the approval a review shows", f -> f.used = true, Reason.USED);
        only("a changed file outside scope.paths", f -> f.outside = List.of("src/main/java/com/acme/Other.java"), Reason.OUTSIDE);
        only("scope.apis", f -> f.apis = true, Reason.APIS);
        only("a violated obligation", f -> f.obligations.set(2, new Obligation(Mark.VIOLATED, "the scenarios pass: 0 of 1")), Reason.VIOLATED);
        only("build files changed", f -> f.build = Mark.VIOLATED, Reason.BUILD);
        only("build files that may have changed", f -> f.build = Mark.UNKNOWN, Reason.BUILD);
        only("build files not looked at", f -> f.build = Mark.NOT_RUN, Reason.BUILD);
        only("a label", f -> f.labels.put(LABELS.get(0), List.of(".agent/sdlc.yml")), Reason.LABEL);
        only("a changed file under paths.protected of the base tip", f -> f.changed = List.of("src/main/java/com/acme/search/SearchService.java", "AGENTS.md"), Reason.PROTECTED);
        only("a changed file under paths.ask of the base tip", f -> f.changed = List.of("src/main/java/com/acme/auth/Login.java"), Reason.PROTECTED);
        only("a changed file under paths.protected in other case", f -> f.changed = List.of(".VSCode/settings.json"), Reason.PROTECTED);
        only("a glob of the base tip in other case", f -> f.ask = List.of("SRC/Main/**"), Reason.PROTECTED);
        only("no folder of test reports", f -> f.read = -1, Reason.NO_REPORTS);
        only("no test report read", f -> f.read = 0, Reason.NO_REPORTS);
        only("test reports that could not be read", f -> f.unread = 1, Reason.UNREAD_REPORTS);
        only("lines of the change that could not be read", f -> f.lines = "the change is too large for this report to read its lines", Reason.LINES_UNREAD);

        F many = new F();
        many.outside = List.of("a1", "a2", "a3", "a4", "a5", "a6", "a7");
        Why w = first(many.decide());
        check("review mode: the files of a reason are named in code spans, at most five, then how many more", w.items().size() == 6 && w.items().get(0).equals("`a1`")
                && w.items().get(5).equals("and 2 more") && w.text().startsWith("7 changed files are outside"));
        F two = new F();
        two.outside = List.of("x");
        two.build = Mark.UNKNOWN;
        two.read = 0;
        Result r = two.decide();
        check("review mode: every reason is collected, not only the first", r.mode() == Mode.FULL
                && r.reasons().stream().map(Why::reason).toList().equals(List.of(Reason.OUTSIDE, Reason.BUILD, Reason.NO_REPORTS)) && !r.approvalOnly());
        check("review mode: no conditions are listed in Full review", r.holds().isEmpty() && r.text().equals(ReviewMode.FULL));
        F none = new F();
        none.mandate = null;
        none.outside = List.of("x");
        none.apis = true;
        check("review mode: without a mandate nothing of a mandate is judged", none.decide().reasons().stream().map(Why::reason).toList().equals(List.of(Reason.NO_MANDATE)));
    }

    // The first reason, or an empty one where there is none: a failed check, not a stop of the self tests.
    private static Why first(Result r) {
        return r.reasons().isEmpty() ? new Why(null, "", List.of()) : r.reasons().get(0);
    }

    private static void only(String name, java.util.function.Consumer<F> flip, Reason reason) {
        F f = new F();
        flip.accept(f);
        Result r = f.decide();
        check("review mode: " + name + " gives Full review", r.mode() == Mode.FULL && !r.assumed());
        check("review mode: " + name + " is the reason named", r.reasons().stream().map(Why::reason).toList().equals(List.of(reason)));
    }

    // Only an approval a review shows, or the mandate on the base branch unchanged, lets Exception review be; every other approval gives Full.
    private static void approvals() {
        int other = 0;
        for (String state : List.of("SATISFIED", "VIOLATED", "UNKNOWN", "NOT_RUN")) {
            for (String basis : List.of("REVIEW", "BASE_TIP", "NONE")) {
                F f = new F();
                f.state = state;
                f.basis = basis;
                Result r = f.decide();
                boolean allowed = state.equals("SATISFIED") && basis.equals("REVIEW") || state.equals("UNKNOWN") && basis.equals("BASE_TIP");
                if (allowed) {
                    check("review mode: the approval " + state + " from " + basis + " allows Exception review", r.mode() == Mode.EXCEPTION);
                    continue;
                }
                other++;
                check("review mode: the approval " + state + " from " + basis + " gives Full review", r.mode() == Mode.FULL && r.approvalOnly());
                check("review mode: the approval " + state + " from " + basis + " is named with its state", first(r).text().contains(" is " + state.toLowerCase(java.util.Locale.ROOT)
                        .replace('_', ' ')));
            }
        }
        check("review mode: ten approvals give Full review", other == 10);
        F none = new F();
        none.state = null;
        Result r = none.decide();
        check("review mode: no approval looked at gives Full review", r.mode() == Mode.FULL && r.approvalOnly() && first(r).text().startsWith("no approval"));
        F broken = new F();
        broken.state = "VIOLATED";
        broken.reason = "line one\n### a heading\r\nline three";
        String text = first(broken.decide()).text();
        check("review mode: the approval's reason stays on one line", !text.contains("\n") && !text.contains("\r") && text.contains("line one ### a heading line three"));
    }

    // Any label means Full review: every label the report can print, with files or without, whatever else holds.
    private static void labels() {
        int full = 0, tried = 0;
        for (String label : LABELS) {
            for (List<String> files : List.of(List.<String>of(), List.of("docs/mandates/fix-search.json"), List.of("a", "b", "c", "d", "e", "f"))) {
                for (boolean base : List.of(false, true)) {
                    F f = base ? new F().base() : new F();
                    f.labels.put(label, files);
                    Result r = f.decide();
                    tried++;
                    if (r.mode() == Mode.FULL && !r.assumed() && r.reasons().stream().anyMatch(w -> w.reason() == Reason.LABEL)) full++;
                }
            }
        }
        check("review mode: any label means Full review (" + full + " of " + tried + ")", full == tried && tried == LABELS.size() * 6);
        F all = new F();
        for (String label : LABELS) all.labels.put(label, List.of());
        all.labels.put("x", List.of());
        check("review mode: every label is a reason of its own", all.decide().reasons().stream().filter(w -> w.reason() == Reason.LABEL).count() == LABELS.size() + 1);
        F colon = new F();
        colon.labels.put(LABELS.get(0), List.of(".github/workflows/ci.yml"));
        Why w = first(colon.decide());
        check("review mode: a label is said as the report says it, with its files", w.text().startsWith("the report is labelled NOT TRUSTWORTHY: the change touches files")
                && !w.text().endsWith(":") && w.items().equals(List.of("`.github/workflows/ci.yml`")));
    }

    // What 6.5 makes the work of Exception review stays Exception review.
    private static void notFull() {
        F f = new F();
        f.obligations = List.of(new Obligation(Mark.UNKNOWN, "the scenarios pass: 0 of 1"), new Obligation(Mark.NOT_RUN, "the change's own tests fail before it"));
        check("review mode: an unknown or not run scenario stays Exception review", f.decide().mode() == Mode.EXCEPTION);
        F g = new F();
        g.changed = List.of("src/main/java/com/acme/search/agent/Thing.java", "docs/AGENTS.md.txt");
        check("review mode: a path that only looks like a protected one stays Exception review", g.decide().mode() == Mode.EXCEPTION);
        F h = new F();
        h.changed = List.of(".agent/sdlc.yml");
        h.protectedPaths = List.of();
        h.ask = List.of();
        check("review mode: the floor is the rules the caller hands in, and none here", h.decide().mode() == Mode.EXCEPTION);
        check("review mode: there are two modes, Sampled review is never computed", Mode.values().length == 2 && ReviewMode.SAMPLED.startsWith("Sampled review is not worked out"));
    }

    // No text claims that Exception review is as safe as reading the change, or that the reviewer did not see the change.
    private static void wording() {
        List<String> texts = new ArrayList<>(List.of(ReviewMode.FULL, ReviewMode.EXCEPTION, ReviewMode.ASSUMED, ReviewMode.SAMPLED, ReviewMode.NOT_AS_SAFE, ReviewMode.APPROVAL_ONLY));
        List<F> all = new ArrayList<>(List.of(new F(), new F().base()));
        F worst = new F().base();
        worst.copy = true;
        worst.used = true;
        worst.outside = List.of("x");
        worst.apis = true;
        worst.build = Mark.UNKNOWN;
        worst.obligations.set(0, new Obligation(Mark.VIOLATED, "x"));
        worst.labels.put(LABELS.get(1), List.of(".agent/Sdlc.java"));
        worst.changed = List.of("AGENTS.md");
        worst.read = 0;
        worst.unread = 3;
        worst.lines = "too large";
        all.add(worst);
        F nothing = new F();
        nothing.mandate = null;
        all.add(nothing);
        for (F f : all) {
            Result r = f.decide();
            texts.add(r.text());
            texts.addAll(r.holds());
            texts.addAll(r.cannotCheck());
            for (Why w : r.reasons()) {
                texts.add(w.text());
                texts.addAll(w.items());
            }
        }
        check("review mode: the worst case names every reason it has", all.get(2).decide().reasons().size() == 11);
        String joined = String.join("\n", texts).toLowerCase(java.util.Locale.ROOT);
        check("review mode: no text says the change was not in view", !joined.contains("diff in view") && !joined.contains("without the diff") && !joined.contains("blind"));
        check("review mode: no text claims Exception review is as safe as reading the change",
                texts.stream().filter(t -> t.contains("as safe as")).allMatch(t -> t.equals(ReviewMode.NOT_AS_SAFE)) && ReviewMode.NOT_AS_SAFE.contains("not claimed"));
        check("review mode: no text says INSIDE or approved by", !String.join("\n", texts).contains("INSIDE") && !joined.contains("approved by"));
    }
}
