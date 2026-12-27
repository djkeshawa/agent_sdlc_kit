package sdlc.workflow;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Matcher;

import sdlc.check.DiffRules;
import sdlc.check.Integrity;
import sdlc.core.Ctx;
import sdlc.core.Git;
import sdlc.core.Locks;
import sdlc.core.Trusted;
import sdlc.core.Work;
import sdlc.util.Glob;
import sdlc.util.Json;
import sdlc.util.Proc;
import sdlc.util.SafeOut;

public final class Checks {
    private Checks() {}

    public static List<String> secrets(Map<String, List<String>> added) {
        return DiffRules.secrets(Ctx.cfg, added);
    }

    public static String ext(String file) {
        return DiffRules.ext(file);
    }

    public static boolean containsDisabled(String text) {
        return DiffRules.containsDisabled(Ctx.cfg, text);
    }

    /** A hit, "file: line", without the value when the line looks like it holds a secret. */
    public static String shown(String hit) {
        int at = hit.indexOf(": ");
        return hit.substring(0, at + 2) + DiffRules.shown(Ctx.cfg, hit.substring(0, at), hit.substring(at + 2));
    }

    public static List<String> disabledTests(Map<String, List<String>> added) {
        return DiffRules.disabledTests(Ctx.cfg, added);
    }

    public static boolean isMainCode(String f) {
        return mainCode().test(f);
    }

    public static Predicate<String> mainCode() {
        List<String> extensions = Ctx.cfg.list("tests.codeExtensions");
        Predicate<String> main = Glob.matching(Ctx.cfg.list("paths.main")), tests = Glob.matching(Ctx.cfg.list("paths.test"));
        return f -> extensions.contains(ext(f)) && main.test(f) && !tests.test(f);
    }

    public static boolean testsMissing(List<String> files) {
        if (!Ctx.cfg.bool("tests.requireTestsForMainChanges", true)) return false;
        return files.stream().anyMatch(mainCode()) && files.stream().noneMatch(Glob.matching(Ctx.cfg.list("paths.test")));
    }

    public record Result(List<String> passes, List<String> fails, List<String> warns) {
        boolean ok() { return fails.isEmpty(); }

        private Result fail(String message) {
            fails.add(message);
            return this;
        }

        private void check(boolean ok, String pass, String fail) {
            if (ok) passes.add(pass);
            else fails.add(fail);
        }
    }

    public static Result prPolicy(String title, boolean withTrace) {
        return prPolicy(title, withTrace, "");
    }

    public static Result prPolicy(String title, boolean withTrace, String declaredStory) {
        return prPolicy(title, withTrace, declaredStory, true);
    }

    /** As check-pr runs it: it also reads the design page from Confluence. The gates run before each push and pull request of an agent and ask no server. */
    public static Result prPolicy(Workflow w, String title, String declaredStory) {
        Result r = prPolicy(title, true, declaredStory);
        DesignPage.live(w, r);
        return r;
    }

    // The gates check the build themselves and use only failures. Don't hash the tree for a discarded warning.
    public static List<String> prFailures(String title, boolean withTrace) {
        return prPolicy(title, withTrace, "", false).fails();
    }

    // In a pull request build the rules are the base branch tip's: a pull request cannot loosen the rules it is judged by.
    private static Result prPolicy(String title, boolean withTrace, String declaredStory, boolean proofWarning) {
        sdlc.core.Config own = Ctx.cfg;
        try {
            Result r = policy(title, withTrace, declaredStory, proofWarning);
            // Each line on one line of printable signs: a changed file's name, a commit subject or the title may hold a line break.
            for (List<String> lines : List.of(r.passes(), r.fails(), r.warns())) lines.replaceAll(SafeOut::oneLine);
            return r;
        } finally {
            Ctx.cfg = own;
        }
    }

    private static Result policy(String title, boolean withTrace, String declaredStory, boolean proofWarning) {
        List<String> passes = new ArrayList<>(), fails = new ArrayList<>(), warns = new ArrayList<>();
        Result result = new Result(passes, fails, warns);
        String base = Git.base();
        String shown = Trusted.shortName(base);
        String branch = Git.branch();
        Proc tip = Proc.run(Ctx.root, "git", "rev-parse", "--verify", "-q", base);
        if (!tip.ok()) return result.fail("Base " + shown + " is missing locally: run git fetch origin");
        Proc common = Proc.run(Ctx.root, "git", "merge-base", base, "HEAD");
        // Without a common ancestor the diffs would fail or be empty, and an empty diff passes every rule.
        if (!common.ok()) return result.fail("This checkout has no commit in common with " + shown + " (a shallow clone?): fetch more history, e.g. git fetch --unshallow");
        String from = common.out().isBlank() ? base : common.out().strip();
        boolean ci = Trusted.inCi();
        if (ci) {
            sdlc.core.Config trusted;
            try {
                trusted = Trusted.config(base);
            } catch (RuntimeException e) {
                String problem = e instanceof sdlc.core.Config.Invalid bad ? bad.file + " is not valid: " + bad.reason : e.getMessage();
                return result.fail("The rules on " + shown + " cannot be read: " + problem);
            }
            if (trusted == null) {
                if (!Trusted.flag(Trusted.FIRST_INSTALLATION)) return result.fail(shown + " has no .agent/sdlc.yml, so there are no rules to judge this pull request by. For the pull request that installs the kit, "
                        + "the pipeline sets " + Trusted.FIRST_INSTALLATION + "=true (the pipeline, not the pull request)");
                warns.add(shown + " has no .agent/sdlc.yml and the pipeline says this is the first installation (" + Trusted.FIRST_INSTALLATION
                        + "): this pull request's own rules were used (a tech lead reviews it)");
            } else {
                Ctx.cfg = trusted;
                passes.add("The rules are read from " + shown + ", not from this pull request");
            }
        }
        result.check(sdlc.core.BranchRule.ok(branch), "Branch '" + branch + "' matches the naming rule", !sdlc.core.BranchRule.compiles() ? sdlc.core.BranchRule.broken()
                : "Branch '" + branch + "' does not match the naming rule " + sdlc.core.BranchRule.pattern() + ": make a branch that matches with git switch -c <new-name>");
        if (title != null && Ctx.cfg.workflow()) {
            Matcher km = Ctx.cfg.keyPattern().matcher(title);
            result.check(km.find(), "PR title '" + title + "' names a Jira issue of " + Ctx.cfg.projectKeys(),
                    "PR title '" + title + "' names no Jira issue of " + Ctx.cfg.projectKeys() + ": put the issue key in the title");
        }
        Proc log = Proc.run(Ctx.root, "git", "log", "--no-merges", "--format=%s", base + "..HEAD");
        if (!log.ok()) throw new sdlc.core.UsageException("git log failed (" + log.err().strip() + ")");
        List<String> subjects = Git.lines(log.out());
        String pattern = Ctx.cfg.str("git.commitPattern", ".*");
        String brokenRule = commitRuleBroken();
        List<String> bad = brokenRule != null ? List.of() : subjects.stream().filter(java.util.regex.Pattern.compile(pattern).asMatchPredicate().negate())
                .filter(s -> !s.startsWith("fixup! ") && !s.startsWith("Revert \"")).toList();
        String example = "feat(" + (Ctx.cfg.projectKeys().isEmpty() ? "PROJ" : Ctx.cfg.projectKeys().get(0)) + "-123): add refund endpoint";
        // --amend changes only HEAD: it is advised only when HEAD itself, no merge, is one of them. Rewording any other commit rewrites history.
        // A pushed commit that is amended cannot be pushed again without a force push, which the guard refuses. A run in CI or a remote-tracking
        // branch with HEAD proves it pushed; no such branch proves nothing (a single-branch clone has none), so then the advice depends on it.
        boolean headBad = !bad.isEmpty() && !Git.refExists("HEAD^2") && bad.contains(Proc.run(Ctx.root, "git", "log", "-1", "--format=%s", "HEAD").out().trim())
                && !ci && !seenOnRemote();
        String amend = headBad ? " The newest commit (HEAD) is one of them: if it is not pushed, reword it with git commit --amend, "
                + (example.matches(pattern) ? "like " + example : "to match " + pattern) + "." : "";
        String stop = ": stop and tell a person that this check stays red until they reword " + (bad.size() == 1 ? "it" : "them") + " or change git.commitPattern.";
        String others = !headBad ? " Change no commit" + stop : bad.size() == 1 ? " If it is pushed, change no commit" + stop : " Change no other commit, nor HEAD if it is pushed" + stop;
        result.check(brokenRule == null && bad.isEmpty(), "All " + subjects.size() + " commit subjects follow the format", brokenRule != null ? brokenRule
                : bad.size() + " of " + subjects.size() + " commit subjects do not follow the format: " + bad + "." + amend + others);
        Git.Changes diff = Git.changes(base + "...HEAD");
        List<String> files = diff.edited(), everyChange = diff.all();
        // A name a reader of lines cuts in two (git without -z, a message, a list) is never judged by the rules below: it fails here.
        // Only a name the change leaves behind counts, so a pull request may delete such a file or give it a plain name.
        List<String> odd = diff.remaining().stream().filter(SafeOut::breaksLine).map(SafeOut::oneLine).toList();
        result.check(odd.isEmpty(), "No changed file has a line break or a control character in its name",
                "Changed files have a line break or a control character in their name: " + odd + " (shown as ?). Give them names of printable characters");
        result.check(!testsMissing(files), "Main code changes come with test changes", "Main code changes come without test changes: add or change a test for the changed code");
        Map<String, List<String>> added = Git.addedLines(Git.patch(base + "...HEAD"));
        Set<String> disabled = new LinkedHashSet<>();
        Predicate<String> configured = Integrity.configuredSwitch();
        for (String hit : disabledTests(added)) if (configured.test(hit.substring(hit.indexOf(": ") + 2))) disabled.add(shown(hit));
        Predicate<String> tests = Integrity.testFiles();
        for (String f : files) {
            if (!tests.test(f)) continue;
            List<String> lines = added.getOrDefault(f, List.of());
            Integrity.Lint lint = Integrity.lint(lines);
            for (String hit : lint.sure()) disabled.add(shown(f + ": " + hit));
            if (!lint.notes().isEmpty()) {
                warns.add(f + ": may switch a test off under a condition or in a test's body, or is no switch at all (a text check; sdlc check shows whether a test"
                        + " stopped running): " + lint.notes().stream().map(hit -> DiffRules.shown(Ctx.cfg, f, hit)).toList());
            }
            int unread = Integrity.unlinted(lines);
            if (unread > 0) {
                warns.add(f + ": " + unread + " added line(s) longer than " + Integrity.LONGEST + " characters were not read for switches (sdlc check runs the file)");
            }
        }
        result.check(disabled.isEmpty(), "No switch that turns a test off or focuses one was found on the added test lines (a text check; a test run is the proof)",
                "A test is switched off or focused on the added test lines: " + disabled + ". Remove the switch and fix the test");
        List<String> secrets = secrets(added);
        result.check(secrets.isEmpty(), "No secrets added", "Possible secrets added: " + secrets
                + ". Take them out of the branch's commits and rotate a real key. Not a secret? Ask a person");
        List<String> state = everyChange.stream().filter(f -> f.startsWith(".sdlc/")).toList();
        result.check(state.isEmpty(), "No local state (.sdlc/) is committed", "Local state (.sdlc/) is committed: " + state + ". Ask a person to remove it from the commits (git rm -r --cached .sdlc)");
        String story = ci ? "" : Work.currentStory();
        List<String> outside = story.isEmpty() ? null : outsideScope(story, everyChange);
        if (outside != null) {
            result.check(outside.isEmpty(), "Changed code stays inside the allowed paths of " + story + "'s tasks", "Changed code is outside the allowed paths of " + story + "'s tasks: " + outside
                    + ". Change the LLD's task scope and get it re-approved, or move this change to its own story");
        }
        Locks.Snapshot current = Locks.current(Ctx.root);
        List<String> broken = current.broken(Ctx.root);
        if (!current.entries().isEmpty() || !broken.isEmpty()) {
            result.check(broken.isEmpty(), "Locked acceptance tests unchanged", "Locked acceptance tests were changed: " + broken
                    + ". Restore them: the code must pass them as QE locked them");
        }
        Locks.Snapshot branchPoint = Locks.at(Ctx.root, from);
        List<String> loosened = current.loosened(branchPoint);
        // Taking a lock away is never the reviewed exception: the test could then be deleted in the same pull request.
        Set<String> removable = Trusted.list(Trusted.LOCKS_REMOVABLE);
        List<String> removed = loosened.stream().filter(l -> l.endsWith(": lock removed") && !removable.contains(storyOf(l))).toList();
        List<String> released = loosened.stream().filter(l -> l.endsWith(": lock removed") && removable.contains(storyOf(l))).toList();
        List<String> rehashed = loosened.stream().filter(l -> !l.endsWith(": lock removed")).toList();
        if (!removed.isEmpty()) {
            fails.add("A lock on " + shown + " is not removed by a pull request: " + removed + " (a locked test may be locked again with new content in QE's own pull request; "
                    + "to retire one, the pipeline names its story in " + Trusted.LOCKS_REMOVABLE + ")");
        }
        if (!released.isEmpty()) warns.add("acceptance test locks removed, as the pipeline allows (" + Trusted.LOCKS_REMOVABLE + "): " + released + " (QE leads review it, CODEOWNERS)");
        if (!rehashed.isEmpty()) {
            if (lockOnly(everyChange, current, branchPoint)) warns.add("acceptance tests of the base branch are locked again with new content in a lock-only pull request: " + rehashed + " (QE leads review it, CODEOWNERS)");
            else fails.add("Locked acceptance tests keep the lock they have on " + shown + ": " + rehashed
                    + " (QE changes a lock in its own pull request that holds only the lock files and their tests)");
        }
        List<String> lockedOnBase = new ArrayList<>(), relocked = new ArrayList<>();
        // Reuse a common base only if every lock was read. Failures name the ref that was checked.
        Locks.Snapshot onBase = from.equals(tip.out().strip()) && branchPoint.damaged().isEmpty() ? branchPoint : Locks.at(Ctx.root, base);
        if (!onBase.damaged().isEmpty()) fails.add("Lock files on " + shown + " cannot be read, so its locked tests cannot be checked: " + onBase.damaged());
        Set<String> changed = new LinkedHashSet<>(everyChange);
        for (Locks.Entry e : onBase.entries().values()) {
            Locks.Entry before = branchPoint.entries().get(e.path());
            if (before != null && before.hash().equals(e.hash())) continue;
            if (!changed.contains(e.path())) continue;
            String content = java.util.Objects.toString(e.workingHash(Ctx.root), "");
            if (content.equals(e.hash())) continue;
            Locks.Entry own = current.entries().get(e.path());
            (own != null && own.hash().equals(content) ? relocked : lockedOnBase).add(e.label());
        }
        if (!relocked.isEmpty()) {
            if (lockOnly(everyChange, current, onBase)) warns.add("tests locked on " + shown + " are locked again in a lock-only pull request: " + relocked + " (QE leads review it, CODEOWNERS)");
            else lockedOnBase.addAll(relocked);
        }
        if (!lockedOnBase.isEmpty()) {
            fails.add("This pull request changes tests that " + shown + " has locked since the branch was made: " + lockedOnBase
                    + " (the code must pass them as QE locked them; update the branch from " + shown + ")");
        }
        List<String> lockChanges = everyChange.stream().filter(f -> f.startsWith(Locks.DIR + "/")).toList();
        if (!lockChanges.isEmpty() && loosened.isEmpty()) warns.add("acceptance test locks added: " + lockChanges + " (a QE lead reviews them, CODEOWNERS)");
        Contracts.Policy contracts = Contracts.prPolicy(story.isEmpty() ? declaredStory(declaredStory, branch, fails, warns) : story, base, from, files, diff.deleted());
        passes.addAll(contracts.passes());
        fails.addAll(contracts.fails());
        warns.addAll(contracts.warns());
        List<String> guardrails = files.stream().filter(Glob.matching(Ctx.cfg.list("paths.protected"))).toList();
        if (!guardrails.isEmpty()) warns.add(guardrails.size() + " guardrail file(s) changed (CODEOWNERS review required)");
        String unproved = proofWarning && Verify.onePage(story) ? Verify.proof(story).warning() : null;
        if (unproved != null) warns.add(unproved);
        // The gates ask for this themselves, whatever a CI variable says.
        if (proofWarning && SmallStory.isSmall(story)) {
            String outgrown = SmallStory.refusal(story);
            result.check(outgrown == null, "The change of " + story + " is still a small story's: no file of it is named like an " + SmallStory.LIMITS, outgrown);
        }
        String newer = proofWarning && !story.isEmpty() ? DesignPage.newer(story, Work.state(story)) : null;
        if (newer != null) fails.add(newer);
        if (withTrace && !story.isEmpty()) {
            List<String> trace = Trace.problems(story);
            result.check(trace.isEmpty(), "Scenario links checked for " + story + " (references only, no test execution)", "Test scenarios of " + story + "'s tasks do not link to an existing test: "
                    + trace + ". Fix the links in " + Ctx.root.relativize(Trace.linksFile(story)));
        }
        return result;
    }

    private static String storyOf(String loosened) {
        int close = loosened.lastIndexOf("): "), open = loosened.lastIndexOf(" (", close);
        return open < 0 || close < 0 ? "" : loosened.substring(open + 2, close);
    }

    public static boolean lockOnly(List<String> changed, String ref) {
        return lockOnly(changed, Locks.current(Ctx.root), Locks.at(Ctx.root, ref));
    }

    private static boolean lockOnly(List<String> changed, Locks.Snapshot current, Locks.Snapshot previous) {
        Predicate<String> tests = Glob.matching(Ctx.cfg.list("paths.test"));
        return changed.stream().allMatch(f -> f.startsWith(Locks.DIR + "/") || (current.entries().containsKey(f) || previous.entries().containsKey(f)) && tests.test(f));
    }

    public static String declaredStory(String declared, String branch, List<String> fails, List<String> warns) {
        String fromBranch = storyFromBranch(branch);
        String d = declared == null ? "" : declared.trim();
        if (d.isEmpty()) {
            if (!fromBranch.isEmpty() && Trusted.inCi()) {
                warns.add("the story " + fromBranch + " is taken from the branch name, which the author chooses: pass check-pr --story <KEY> from the pull request");
            }
            return fromBranch;
        }
        if (!Ctx.cfg.keyPattern().matcher(d).matches()) {
            fails.add("--story " + d + " is not an issue key of " + Ctx.cfg.projectKeys());
            return "";
        }
        if (!fromBranch.isEmpty() && !fromBranch.equals(d)) fails.add("The pull request declares " + d + " but its branch names " + fromBranch + ": one story per pull request");
        return d;
    }

    static String storyFromBranch(String branch) {
        Matcher m = Ctx.cfg.keyPattern().matcher(branch);
        return m.find() ? m.group() : "";
    }

    public static List<String> outsideScope(String story, List<String> changed) {
        List<String> scopes = new ArrayList<>();
        for (Object t : Work.tasks(Work.state(story)).values()) scopes.addAll(Work.strings(Json.obj(t).get("scope")));
        if (scopes.isEmpty()) return null;
        Map<String, Locks.Entry> locked = Locks.locked(Ctx.root);
        Predicate<String> code = Glob.matching(Ctx.cfg.list("paths.code")), scope = Glob.matching(scopes), ask = Glob.matching(Ctx.cfg.list("paths.ask"));
        Predicate<String> protectedPaths = Glob.matching(Ctx.cfg.list("paths.protected")), doc = Glob.matching(Ctx.cfg.list("paths.doc"));
        return changed.stream().filter(f -> code.test(f) && !scope.test(f) && !locked.containsKey(f) && !ask.test(f) && !protectedPaths.test(f) && !doc.test(f)).toList();
    }

    private static boolean seenOnRemote() {
        Proc p = Proc.run(Ctx.root, "git", "branch", "-r", "--contains", "HEAD");
        return p.ok() && !p.out().isBlank();
    }

    public static int printPolicy(Result r) {
        System.out.println("==== PR policy check ====");
        r.passes().forEach(p -> System.out.println("PASS  " + p));
        r.warns().forEach(w -> System.out.println("WARN  " + w));
        r.fails().forEach(f -> System.out.println("FAIL  " + f));
        System.out.println(r.ok() ? "RESULT: PASSED" : "RESULT: FAILED (" + r.fails().size() + ")");
        return r.ok() ? 0 : 1;
    }

    /** The plain refusal while git.commitPattern is no regular expression, as for git.branchPattern; null when it compiles. */
    public static String commitRuleBroken() {
        String pattern = Ctx.cfg.str("git.commitPattern", ".*");
        try {
            java.util.regex.Pattern.compile(pattern);
            return null;
        } catch (java.util.regex.PatternSyntaxException e) {
            return "git.commitPattern in .agent/sdlc.yml is not a valid regular expression: `" + pattern + "`. A person must fix it: agents do not edit .agent/.";
        }
    }

    public static Map<String, String> options(String[] args, int from) {
        Map<String, String> m = new LinkedHashMap<>();
        for (int i = from; i < args.length; i++) {
            if (args[i].startsWith("--")) {
                String k = args[i].substring(2);
                String v = i + 1 < args.length && !args[i + 1].startsWith("--") ? args[++i] : "true";
                m.put(k, v);
            }
        }
        return m;
    }
}
