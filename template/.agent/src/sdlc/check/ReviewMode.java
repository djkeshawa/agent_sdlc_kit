package sdlc.check;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Predicate;

import sdlc.check.MandateVerdict.State;
import sdlc.util.Glob;

// The review mode the plan's rules give a pull request, in shadow: nothing follows from it. Every reason for a full review is collected, not
// only the first; any reason gives Full review, none gives Exception review. Sampled review is one fixed sentence, never computed. Pure: the
// caller reads git, the rules at the tip of the base branch and the test reports, and hands in what they say.
public final class ReviewMode {
    private ReviewMode() {}

    public static final String FULL = "Full review";
    public static final String EXCEPTION = "Exception review";
    public static final String ASSUMED = "Exception review, on one assumption this report cannot check";
    public static final String SAMPLED = "Sampled review is not worked out: it needs a level that a team earns from its record of reviews, and no such record exists yet.";
    public static final String NOT_AS_SAFE = "Exception review is not claimed to be as safe as reading the change.";
    public static final String APPROVAL_ONLY = "Apart from the approval, every condition of Exception review holds.";
    private static final int MAX_NAMES = 5;

    public enum Mode { FULL, EXCEPTION }

    // A line's state, as MandateVerdict.State names it.
    public enum Mark { SATISFIED, VIOLATED, UNKNOWN, NOT_RUN }

    public enum Reason { NO_MANDATE, MANDATE_PROBLEM, APPROVAL, COPY, USED, OUTSIDE, APIS, VIOLATED, BUILD, LABEL, PROTECTED, NO_REPORTS, UNREAD_REPORTS, LINES_UNREAD }

    public record Obligation(Mark mark, String what) {}

    // mandate: the declared id, null where none is declared. problem: why the declared mandate cannot be used (an id that is not valid, a file
    // that cannot be read), else null. copyDiffers: the pull request's copy of the mandate is not the blob at the tip of the base branch (another
    // blob, missing, not a file). used: the mandate reached the base branch in a commit that also brought other files. outside: the changed
    // files outside scope.paths. apis: the mandate has scope.apis. build: obligation 2's state. labels: every reason of the NOT TRUSTWORTHY
    // label, with its files (none for a reason without files). protectedPaths, askPaths: paths.protected and paths.ask of the rules at the tip
    // of the base branch, never the pull request's. reportsRead: the report files read, -1 where no folder was given. lines: why the lines of
    // the change could not be read, else null.
    public record Inputs(String mandate, String problem, boolean copyDiffers, boolean used, List<String> outside, boolean apis, List<Obligation> obligations,
            Mark build, Map<String, List<String>> labels, List<String> changed, List<String> protectedPaths, List<String> askPaths, int reportsRead,
            int reportsUnread, String lines) {}

    // items: names to list under the reason, each in a code span, at most MAX_NAMES and then "and N more".
    public record Why(Reason reason, String text, List<String> items) {}

    // assumed: Exception review that rests on the mandate being on the base branch unchanged, not on an approval a review shows.
    // reasons: what gives Full review, empty in Exception review. holds: the conditions of Exception review, empty in Full review.
    public record Result(Mode mode, boolean assumed, List<Why> reasons, List<String> holds, List<String> cannotCheck) {
        public String text() {
            return mode == Mode.FULL ? FULL : assumed ? ASSUMED : EXCEPTION;
        }

        public boolean approvalOnly() {
            return reasons.size() == 1 && reasons.get(0).reason() == Reason.APPROVAL;
        }
    }

    // For the self tests, which cannot name the package's own types: the approval by the names of its state and basis.
    public static Result decide(Inputs in, String state, String basis, String reason) {
        Approval a = state == null || basis == null ? null : new Approval(State.valueOf(state), Approval.Basis.valueOf(basis), reason);
        return decide(in, a);
    }

    static Result decide(Inputs in, Approval approval) {
        List<Why> full = new ArrayList<>();
        boolean review = approval != null && approval.state() == State.SATISFIED && approval.basis() == Approval.Basis.REVIEW;
        boolean onBase = approval != null && approval.state() == State.UNKNOWN && approval.basis() == Approval.Basis.BASE_TIP;
        boolean read = in.mandate() != null && in.problem() == null;
        String id = in.mandate() == null ? null : PrReport.code(in.mandate());
        if (in.mandate() == null) full.add(why(Reason.NO_MANDATE, "no mandate is declared, so the whole change is read"));
        else if (in.problem() != null) full.add(why(Reason.MANDATE_PROBLEM, "the mandate " + id + " cannot be used: " + PrReport.code(in.problem())));
        if (read) mandate(in, approval, review || onBase, id, full);
        for (Map.Entry<String, List<String>> label : in.labels().entrySet()) {
            String said = line(label.getKey());
            full.add(new Why(Reason.LABEL, "the report is labelled NOT TRUSTWORTHY: " + (said.endsWith(":") ? said.substring(0, said.length() - 1) : said), names(label.getValue())));
        }
        List<String> floor = in.changed().stream().filter(under(in.protectedPaths()).or(under(in.askPaths()))).toList();
        if (!floor.isEmpty()) {
            full.add(new Why(Reason.PROTECTED, files(floor.size()) + " under paths.protected or paths.ask of the rules at the tip of the base branch, which always get a full review",
                    names(floor)));
        }
        if (in.reportsRead() < 0) full.add(why(Reason.NO_REPORTS, "no folder of test reports was given, so nothing is known of the tests"));
        else if (in.reportsRead() == 0) full.add(why(Reason.NO_REPORTS, "no test report was read, so nothing is known of the tests"));
        if (in.reportsUnread() > 0) {
            full.add(why(Reason.UNREAD_REPORTS, in.reportsUnread() + (in.reportsUnread() == 1 ? " entry" : " entries") + " of the test reports could not be read"));
        }
        if (in.lines() != null) full.add(why(Reason.LINES_UNREAD, "the lines of the change could not be read: " + line(in.lines())));
        Mode mode = full.isEmpty() ? Mode.EXCEPTION : Mode.FULL;
        boolean assumed = mode == Mode.EXCEPTION && !review;
        List<String> holds = mode == Mode.FULL ? List.of() : holds(in, assumed, id);
        return new Result(mode, assumed, List.copyOf(full), holds, cannotCheck(read && approval != null && approval.basis() == Approval.Basis.BASE_TIP, assumed));
    }

    private static void mandate(Inputs in, Approval approval, boolean allowed, String id, List<Why> full) {
        if (!allowed) full.add(why(Reason.APPROVAL, approval == null ? "no approval of the mandate " + id + " was looked at"
                : "the approval of the mandate " + id + " is " + (approval.state() == null ? "not given" : approval.state().word) + ", " + basis(approval.basis())
                        + (approval.reason() == null ? "" : ": " + line(approval.reason()))));
        if (in.copyDiffers()) full.add(why(Reason.COPY, "the pull request changes the mandate " + id + ", or does not have it as the base branch does: a changed mandate is read in full"));
        if (in.used()) {
            full.add(why(Reason.USED, "the mandate " + id + " came to the base branch in a commit that also brought other files, so a change has used it already: a mandate is "
                    + "single use"));
        }
        if (!in.outside().isEmpty()) full.add(new Why(Reason.OUTSIDE, files(in.outside().size()) + " outside the mandate's scope.paths", names(in.outside())));
        if (in.apis()) full.add(why(Reason.APIS, "the mandate limits APIs (scope.apis), and this version does not check that"));
        for (Obligation o : in.obligations()) if (o.mark() == Mark.VIOLATED) full.add(why(Reason.VIOLATED, "an obligation is `violated`: " + line(o.what())));
        if (in.build() == Mark.VIOLATED) full.add(why(Reason.BUILD, "the build files or the test configuration changed"));
        else if (in.build() != Mark.SATISFIED) full.add(why(Reason.BUILD, "the build files or the test configuration may have changed"));
    }

    private static String basis(Approval.Basis basis) {
        if (basis == Approval.Basis.REVIEW) return "from a review";
        if (basis == Approval.Basis.BASE_TIP) return "from the base branch";
        return "with nothing that shows it";
    }

    private static List<String> holds(Inputs in, boolean assumed, String id) {
        List<String> out = new ArrayList<>();
        if (assumed) {
            out.add("the mandate " + id + " is on the base branch, and the pull request has the same file. This mode takes that as its approval, which this report cannot check");
            out.add("the mandate came to the base branch in a commit that brought no other file");
        } else {
            out.add("a review shows the approval of the mandate " + id);
        }
        out.add("every changed file is inside the mandate's scope.paths");
        out.add("no obligation is `violated`");
        out.add("the build files and the test configuration are unchanged");
        out.add("no changed file is one that always gets a full review");
        out.add(in.reportsRead() + " test report file" + (in.reportsRead() == 1 ? " was" : "s were") + " read, and none was left unread");
        return List.copyOf(out);
    }

    private static List<String> cannotCheck(boolean onBase, boolean assumed) {
        List<String> out = new ArrayList<>();
        out.add("the test results. They come from the pull request's own build, which can write any result or leave a failed test out");
        if (assumed) out.add("who put the mandate on the base branch, and whether a person approved it there: this mode assumes it from the mandate being there unchanged");
        if (onBase) {
            out.add("whether the mandate was used before. One that came to the base branch alone in its commit counts as not used, so a rebase merge, which brings "
                    + "the mandate and the work in commits of their own, slips through");
        }
        out.add("whether the base branch is protected. On a branch the author can push to, the author owns its tip, and with it the rules and the mandate read there");
        out.add("authentication code. It counts for a full review only where the rules at the tip of the base branch name its paths (paths.protected or paths.ask)");
        return List.copyOf(out);
    }

    // A path under one of the globs, as written or with both in lower case: a checkout on a file system that ignores case puts both in one place.
    private static Predicate<String> under(List<String> globs) {
        var exact = Glob.matching(globs);
        var folded = Glob.matching(globs.stream().map(g -> g.toLowerCase(Locale.ROOT)).toList());
        return path -> exact.test(path) || folded.test(path.toLowerCase(Locale.ROOT));
    }

    private static Why why(Reason reason, String text) {
        return new Why(reason, text, List.of());
    }

    private static String files(int n) {
        return n + (n == 1 ? " changed file is" : " changed files are");
    }

    private static List<String> names(List<String> files) {
        List<String> out = new ArrayList<>();
        for (String f : files.subList(0, Math.min(files.size(), MAX_NAMES))) out.add(PrReport.code(f));
        if (files.size() > MAX_NAMES) out.add("and " + (files.size() - MAX_NAMES) + " more");
        return List.copyOf(out);
    }

    // Text the caller built, kept on one line so that it cannot start a line of the report.
    private static String line(String text) {
        return text.replaceAll("[\\r\\n\\u0085\\u2028\\u2029]+", " ");
    }
}
