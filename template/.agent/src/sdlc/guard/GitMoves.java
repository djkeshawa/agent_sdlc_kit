package sdlc.guard;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import sdlc.util.Glob;
import sdlc.util.SafeOut;

// The git commands that move the working tree to what another commit holds: checkout and switch to a commit, reset to one, merge,
// rebase, revert, cherry-pick, pull, the stash, bisect and sparse-checkout. The files they change are asked of git itself (which
// files differ between HEAD and that commit, which files the stash holds); a guardrail file among them, or code outside the task's
// scope, needs a person, as does a move git cannot answer for. An earlier git command of the same line may change what a commit's
// name means by the time this one runs, so a move after one needs a person too.
final class GitMoves {
    private static final int MAX_COMMITS = 200;

    // The options of each command (git 2.43), as WriteRules.gitArgs reads them.
    private static final List<String> CHECKOUT = List.of("quiet", "progress", "no-progress", "force", "ours", "theirs", "track?", "no-track", "guess", "no-guess",
            "detach", "orphan=", "ignore-skip-worktree-bits", "merge", "conflict=", "patch", "ignore-other-worktrees", "overwrite-ignore", "no-overwrite-ignore",
            "recurse-submodules?", "no-recurse-submodules", "overlay", "no-overlay", "pathspec-from-file=", "pathspec-file-nul", "unified=", "inter-hunk-context=");
    private static final String CHECKOUT_SHORT = "q:quiet f:force 2:ours 3:theirs b:b= B:B= t:track? l:l d:detach m:merge p:patch U:unified=";
    private static final List<String> SWITCH = List.of("create=", "force-create=", "detach", "guess", "no-guess", "force", "discard-changes", "merge", "conflict=",
            "quiet", "progress", "no-progress", "track?", "no-track", "orphan=", "ignore-other-worktrees", "recurse-submodules?", "no-recurse-submodules");
    private static final String SWITCH_SHORT = "c:create= C:force-create= d:detach f:force m:merge q:quiet t:track?";
    private static final List<String> RESET = List.of("soft", "mixed", "hard", "merge", "keep", "quiet", "no-quiet", "intent-to-add", "refresh", "no-refresh",
            "recurse-submodules?", "no-recurse-submodules", "patch", "pathspec-from-file=", "pathspec-file-nul", "unified=", "inter-hunk-context=");
    private static final String RESET_SHORT = "q:quiet N:intent-to-add p:patch U:unified=";
    private static final List<String> MERGE = List.of("commit", "no-commit", "edit", "no-edit", "cleanup=", "ff", "no-ff", "ff-only", "log?", "no-log", "signoff",
            "no-signoff", "stat", "no-stat", "summary", "no-summary", "compact-summary", "squash", "no-squash", "verify", "strategy=", "strategy-option=",
            "verify-signatures", "no-verify-signatures", "quiet", "verbose", "progress", "no-progress", "autostash", "no-autostash", "allow-unrelated-histories",
            "rerere-autoupdate", "no-rerere-autoupdate", "overwrite-ignore", "no-overwrite-ignore", "abort", "quit", "continue", "gpg-sign?", "no-gpg-sign",
            "into-name=", "file=", "message=");
    private static final String MERGE_SHORT = "e:edit n:no-stat s:strategy= X:strategy-option= q:quiet v:verbose S:gpg-sign? m:message= F:file=";
    private static final List<String> REBASE = List.of("onto=", "keep-base", "continue", "skip", "abort", "quit", "edit-todo", "show-current-patch", "apply", "merge",
            "rebase-merges?", "no-rebase-merges", "strategy=", "strategy-option=", "quiet", "verbose", "stat", "no-stat", "verify", "force-rebase", "no-ff",
            "fork-point", "no-fork-point", "ignore-whitespace", "whitespace=", "committer-date-is-author-date", "ignore-date", "reset-author-date", "signoff",
            "interactive", "exec=", "root", "autosquash", "no-autosquash", "autostash", "no-autostash", "reschedule-failed-exec", "no-reschedule-failed-exec",
            "update-refs", "no-update-refs", "empty=", "keep-empty", "no-keep-empty", "reapply-cherry-picks", "no-reapply-cherry-picks", "allow-empty-message",
            "gpg-sign?", "no-gpg-sign", "rerere-autoupdate", "no-rerere-autoupdate", "trailer=");
    private static final String REBASE_SHORT = "m:merge s:strategy= X:strategy-option= q:quiet v:verbose n:no-stat f:force-rebase i:interactive x:exec= r:rebase-merges? "
            + "S:gpg-sign? C:C= k:keep-empty";
    private static final List<String> PICK = List.of("continue", "skip", "abort", "quit", "edit", "no-edit", "cleanup=", "mainline=", "no-commit", "signoff",
            "no-signoff", "strategy=", "strategy-option=", "gpg-sign?", "no-gpg-sign", "rerere-autoupdate", "no-rerere-autoupdate", "allow-empty",
            "allow-empty-message", "keep-redundant-commits", "empty=", "ff", "reference", "commit");
    private static final String PICK_SHORT = "e:edit m:mainline= n:no-commit s:signoff x:x X:strategy-option= S:gpg-sign? r:r";
    private static final List<String> PULL = List.of("quiet", "verbose", "recurse-submodules?", "no-recurse-submodules", "commit", "no-commit", "edit", "no-edit",
            "cleanup=", "ff", "no-ff", "ff-only", "gpg-sign?", "no-gpg-sign", "log?", "no-log", "signoff", "no-signoff", "stat", "no-stat", "compact-summary",
            "squash", "no-squash", "verify", "strategy=", "strategy-option=", "verify-signatures", "no-verify-signatures", "summary", "no-summary", "autostash",
            "no-autostash", "allow-unrelated-histories", "rebase?", "no-rebase", "all", "no-all", "append", "atomic", "depth=", "deepen=", "shallow-since=",
            "shallow-exclude=", "unshallow", "update-shallow", "negotiation-tip=", "negotiate-only", "dry-run", "porcelain", "force", "keep", "prefetch",
            "no-tags", "tags", "jobs=", "set-upstream", "upload-pack=", "progress", "no-progress", "server-option=", "show-forced-updates",
            "no-show-forced-updates", "ipv4", "ipv6");
    private static final String PULL_SHORT = "q:quiet v:verbose e:edit n:no-stat s:strategy= X:strategy-option= S:gpg-sign? r:rebase? a:append f:force k:keep t:tags "
            + "j:jobs= o:server-option= 4:ipv4 6:ipv6";
    private static final List<String> STASH_PUSH = List.of("patch", "staged", "keep-index", "no-keep-index", "include-untracked", "no-include-untracked", "all",
            "quiet", "message=", "pathspec-from-file=", "pathspec-file-nul");
    private static final String STASH_PUSH_SHORT = "p:patch S:staged k:keep-index u:include-untracked a:all q:quiet m:message=";
    private static final List<String> STASH_APPLY = List.of("index", "quiet");
    private static final String STASH_APPLY_SHORT = "q:quiet";

    // What git does in these commands that only goes on with what an earlier one began, or ends it as it was.
    private static final Set<String> GOING_ON = Set.of("abort", "quit", "continue", "skip", "edit-todo", "show-current-patch");
    // git commands that change no ref, index or file, after which a later move in the line still names what it names now
    private static final Set<String> READS = Set.of("log", "show", "diff", "blame", "status", "ls-files", "ls-tree", "grep", "rev-parse", "rev-list", "cat-file",
            "shortlog", "describe", "check-ignore", "merge-base", "name-rev", "for-each-ref", "show-ref", "whatchanged", "reflog", "help", "version", "var",
            "count-objects", "verify-commit", "verify-tag", "diff-tree", "diff-index", "diff-files", "check-attr", "range-diff", "cherry");

    private final Guard g;
    private final NameRules names;

    GitMoves(Guard g, NameRules names) {
        this.g = g;
        this.names = names;
    }

    // args: the words after git.
    Decision check(List<String> words) {
        List<String> args = withoutRedirects(words);
        int at = GitRules.subcommand(args);
        if (at >= args.size()) return null;
        String sub = args.get(at);
        List<String> rest = args.subList(at + 1, args.size());
        Decision d = switch (sub) {
            case "checkout" -> checkout(rest);
            case "switch" -> switchTo(rest);
            case "reset" -> reset(rest);
            case "merge" -> merge(rest);
            case "rebase" -> rebase(rest);
            case "revert", "cherry-pick" -> pick(sub, rest);
            case "pull" -> pull(rest);
            case "stash" -> stash(rest);
            case "symbolic-ref" -> symbolicRef(rest);
            case "bisect" -> bisect(rest);
            case "sparse-checkout" -> sparse(rest);
            default -> null;
        };
        d = stale(sub, rest, d);
        Folders.GitChange change = change(sub, rest);
        if (change != null) g.folders.gitWillChange(change, pushing);
        if (unsettles) g.folders.gitWillChange(Folders.GitChange.UNSETTLED, null);
        pushing = null;
        unsettles = false;
        return d == null || d == MOVES_NOTHING || d.kind() == Decision.Kind.ALLOW ? null : d;
    }

    // What the guard read of the repository holds only as far as the earlier git commands of the line left it. A stash pop, apply
    // or branch reads the stash: after stash pushes and no other stash command, a pop or apply of the newest entry takes back the
    // files those pushes took, which were checked then (and when a push found nothing to keep, the newest entry there is now). Any
    // other move reads HEAD, the index and the working tree, which a fetch or a stash push leaves as they were, so only another
    // command makes it ask. A name git cannot read now may be one an earlier command makes (git branch, git fetch), and FETCH_HEAD
    // is what a fetch of the line leaves.
    private Decision stale(String sub, List<String> rest, Decision d) {
        if (d != null && d.denied()) return d;
        if (d == UNNAMED) d = g.folders.gitChanged() ? Decision.ask("`git " + SafeOut.oneLine(sub) + "` names something git cannot read now, which an earlier git command "
                + "of this line may make (a branch, a fetch), so the guard cannot tell what it changes. Run it on its own.") : sub.equals("checkout") ? null : MOVES_NOTHING;
        if (d != null && d != MOVES_NOTHING && g.folders.gitFetched() && rest.stream().anyMatch(a -> a.contains("FETCH_HEAD"))) {
            return Decision.ask("`git " + SafeOut.oneLine(sub) + "` reads FETCH_HEAD, which a fetch of this line changes first, so the guard cannot tell what it changes. "
                    + "Run it on its own.");
        }
        boolean pops = sub.equals("stash") && !rest.isEmpty() && Set.of("pop", "apply").contains(rest.get(0));
        if (sub.equals("stash") && !rest.isEmpty() && rest.get(0).equals("branch") && (g.folders.onlyStashed() == null || g.folders.stashPushed())) return staleAsk(sub, d);
        if (pops) {
            List<String> pushed = g.folders.onlyStashed();
            if (pushed == null) return staleAsk(sub, d);
            if (!g.folders.stashPushed()) return d;
            if (!popsNewest(sub, rest)) return staleAsk(sub, d);
            Decision taken = judge("git stash " + rest.get(0), pushed);
            return g.repo.commit("refs/stash") == null ? taken : taken.strictest(d);
        }
        if (d == MOVES_NOTHING && g.folders.gitUnsettled()) {
            return Decision.ask("an earlier `git reset` of this line moved HEAD or the index to another commit, so the guard cannot tell what `git "
                    + SafeOut.oneLine(sub) + "` then changes. Run it on its own.");
        }
        return g.folders.gitMoved() ? staleAsk(sub, d) : d;
    }

    private static Decision staleAsk(String sub, Decision d) {
        if (d == null || d == MOVES_NOTHING || d.denied()) return d;
        return Decision.ask("an earlier git command of this line may change the branch, a commit, the index or the stash, so the guard cannot tell what `git "
                + SafeOut.oneLine(sub) + "` then changes. Run it on its own.");
    }

    // What a git command changes for the commands after it in the line; null: nothing (it only reads).
    private static Folders.GitChange change(String sub, List<String> rest) {
        if (READS.contains(sub)) return null;
        if (sub.equals("fetch")) return fetchesOnly(rest) ? Folders.GitChange.FETCH : Folders.GitChange.OTHER;
        if (!sub.equals("stash")) return Folders.GitChange.OTHER;
        String verb = rest.isEmpty() || rest.get(0).startsWith("-") ? "push" : rest.get(0);
        if (verb.equals("push") || verb.equals("save")) return Folders.GitChange.STASH_PUSH;
        if (verb.equals("list") || verb.equals("show")) return null;
        return Folders.GitChange.STASH_OTHER;
    }

    // A fetch that changes no ref but the remote-tracking branches and FETCH_HEAD: no refspec with a destination, no option that
    // lets it write elsewhere.
    private static boolean fetchesOnly(List<String> rest) {
        for (String a : rest) {
            if (a.contains(":") || a.startsWith("--refmap") || a.equals("-u") || a.startsWith("--update-head") || a.startsWith("--recurse")
                    || a.startsWith("-") && !a.startsWith("--") && a.contains("u")) return false;
        }
        return true;
    }

    private static final java.util.regex.Pattern REDIRECT = java.util.regex.Pattern.compile("^[0-9]*(>>?|>\\||&>>?|<>|>&|<&|<<<|<<-?|<)$");

    // The words less the shell's redirections (2>/dev/null, >out): those are no words of git's.
    private static List<String> withoutRedirects(List<String> args) {
        List<String> out = new ArrayList<>();
        for (int k = 0; k < args.size(); k++) {
            if (REDIRECT.matcher(args.get(k)).matches()) k++;
            else out.add(args.get(k));
        }
        return out;
    }

    // The files the stash push being read takes (null: the command is no stash push, or the guard cannot list them).
    private List<String> pushing;
    // a soft or mixed reset to another commit (git reset HEAD~1): set by reset, passed on by check
    private boolean unsettles;

    private static boolean popsNewest(String sub, List<String> rest) {
        if (!sub.equals("stash") || rest.isEmpty() || !Set.of("pop", "apply").contains(rest.get(0))) return false;
        List<String> ops = rest.subList(1, rest.size()).stream().filter(a -> !a.startsWith("-")).toList();
        return ops.isEmpty() || ops.size() == 1 && (ops.get(0).equals("0") || ops.get(0).equals("stash@{0}"));
    }

    // A command that moves to nothing (no commit named, or one that only goes on with what an earlier one began). Compared by
    // reference: judge's own allow is another object.
    private static final Decision MOVES_NOTHING = new Decision(Decision.Kind.ALLOW, "moves nothing");
    // A command that names something git cannot read now: it changes nothing, unless an earlier command of the line makes the name.
    private static final Decision UNNAMED = new Decision(Decision.Kind.ALLOW, "names nothing git knows yet");

    private Decision checkout(List<String> rest) {
        WriteRules.GitArgs w = WriteRules.gitArgs(CHECKOUT, CHECKOUT_SHORT, rest);
        // a pathspec after --, or a commit and pathspecs: the write rules read those; an option the guard does not know asks there.
        // A -- with nothing after it names no path: git checkout main -- moves to main as git checkout main does
        // -f throws away what the working tree and the index changed, which is no commit's
        List<String> forced = w.flags().contains("force") ? g.repo.dirty(false, false) : List.of();
        if (w.dashes() && !w.after().isEmpty() || w.unknown() != null) return null;
        if (w.before().isEmpty()) return forced.isEmpty() ? MOVES_NOTHING : judge("git checkout -f", forced);
        String word = w.before().get(0);
        List<String> to = commitsNamed(word, true);
        // not a commit: git reads it as a pathspec, which the write rules check (unless an earlier command makes the name)
        if (to == null || to.isEmpty()) return w.before().size() == 1 ? UNNAMED : null;
        // a commit and pathspecs: the write rules read those. A later word may also be what the shell reads the input from
        // (git checkout main </dev/null, git checkout main <README.md), which the guard does not see: the whole move is judged too.
        return judge("git checkout " + word, union(changesTo(to), forced));
    }

    private Decision switchTo(List<String> rest) {
        WriteRules.GitArgs w = WriteRules.gitArgs(SWITCH, SWITCH_SHORT, rest);
        if (w.unknown() != null) return unknownOption("switch", w.unknown());
        if (w.flags().contains("orphan")) {
            return Decision.ask("`git switch --orphan` empties the working tree, guardrail files too. Approve only if that is meant.");
        }
        List<String> ops = new ArrayList<>(w.before());
        ops.addAll(w.after());
        List<String> forced = w.flags().contains("force") || w.flags().contains("discard-changes") ? g.repo.dirty(false, false) : List.of();
        if (ops.isEmpty()) return forced.isEmpty() ? MOVES_NOTHING : judge("git switch -f", forced);
        String word = ops.get(0);
        List<String> to = commitsNamed(word, !w.flags().contains("create") && !w.flags().contains("force-create") && !w.flags().contains("detach"));
        if (to == null || to.isEmpty()) return cannotTell("git switch " + word);
        return judge("git switch " + word, union(changesTo(to), forced));
    }

    private Decision reset(List<String> rest) {
        WriteRules.GitArgs w = WriteRules.gitArgs(RESET, RESET_SHORT, rest);
        if (w.unknown() != null) return unknownOption("reset", w.unknown());
        // with pathspecs, reset changes the index of those files only, from which a later checkout writes them: that checkout is checked
        // (--hard, --keep and --merge take no pathspec: a second word there is what the shell reads the input from, or git stops)
        boolean tree = w.flags().contains("hard") || w.flags().contains("keep") || w.flags().contains("merge");
        // --hard or --merge with no commit resets to HEAD: what the working tree and the index changed is thrown away (git reads
        // --har and --me as those, which the flags already are)
        if (tree && w.before().isEmpty() && !w.flags().contains("keep") && !w.flags().contains("pathspec-from-file")) {
            List<String> lost = g.repo.dirty(false, false);
            return lost.isEmpty() ? MOVES_NOTHING : judge("git reset --" + (w.flags().contains("hard") ? "hard" : "merge"), lost);
        }
        if (w.flags().contains("pathspec-from-file") || !tree && (!w.after().isEmpty() || w.before().size() != 1) || w.before().isEmpty()) return MOVES_NOTHING;
        String word = w.before().get(0);
        String sha = g.repo.commit(word);
        if (sha == null) return UNNAMED;
        if (sha.equals(g.repo.commit("HEAD"))) return MOVES_NOTHING;
        if (tree) return judge("git reset " + word, changesTo(List.of(sha)));
        // a soft or mixed reset to another commit changes no file: what a later command of the line writes from HEAD or the index
        // is no longer what the guard read
        unsettles = true;
        return MOVES_NOTHING;
    }

    private Decision merge(List<String> rest) {
        WriteRules.GitArgs w = WriteRules.gitArgs(MERGE, MERGE_SHORT, rest);
        if (w.unknown() != null) return unknownOption("merge", w.unknown());
        if (w.flags().stream().anyMatch(GOING_ON::contains)) return goingOn("merge", w);
        List<String> ops = new ArrayList<>(w.before());
        ops.addAll(w.after());
        if (ops.isEmpty()) ops.add("@{upstream}");
        // a name git cannot read stops the merge before it changes anything, or it is what the shell reads the input from: the
        // names git can read are judged
        List<String> named = named(ops);
        if (named.size() < ops.size() && g.folders.gitChanged()) return UNNAMED;
        if (named.isEmpty()) return MOVES_NOTHING;
        return judge("git merge " + String.join(" ", named), theirChanges(named));
    }

    private Decision rebase(List<String> rest) {
        WriteRules.GitArgs w = WriteRules.gitArgs(REBASE, REBASE_SHORT, rest);
        if (w.unknown() != null) return unknownOption("rebase", w.unknown());
        if (w.flags().stream().anyMatch(GOING_ON::contains)) return goingOn("rebase", w);
        List<String> all = new ArrayList<>(w.before());
        all.addAll(w.after());
        String onto = w.values().get("onto");
        if (all.isEmpty() && onto == null && w.flags().contains("root")) return MOVES_NOTHING;
        if (all.isEmpty()) all.add("@{upstream}");
        List<String> ops = named(all);
        if ((ops.size() < all.size() || onto != null && named(List.of(onto)).isEmpty()) && g.folders.gitChanged()) return UNNAMED;
        if (onto != null && named(List.of(onto)).isEmpty()) return MOVES_NOTHING;
        if (ops.isEmpty()) return MOVES_NOTHING;
        String what = "git rebase " + String.join(" ", ops);
        // one upstream: the result is the upstream with this branch's commits on top, which changes what the upstream changed since
        // the two parted; --onto or a branch to switch to first: every file that differs from those commits too
        if (onto == null && ops.size() == 1) return judge(what, theirChanges(ops));
        List<String> named = new ArrayList<>(ops);
        if (onto != null) named.add(onto);
        Set<String> files = new LinkedHashSet<>();
        for (String n : named) {
            List<String> to = commitsNamed(n, false);
            if (to == null || to.isEmpty()) return cannotTell(what);
            List<String> a = changesTo(to), b = theirChanges(List.of(n));
            if (a == null || b == null) return cannotTell(what);
            files.addAll(a);
            files.addAll(b);
        }
        return judge(what, new ArrayList<>(files));
    }

    // revert and cherry-pick change the files each commit changed.
    private Decision pick(String sub, List<String> rest) {
        WriteRules.GitArgs w = WriteRules.gitArgs(PICK, PICK_SHORT, rest);
        if (w.unknown() != null) return unknownOption(sub, w.unknown());
        if (w.flags().stream().anyMatch(GOING_ON::contains)) return goingOn(sub, w);
        List<String> all = new ArrayList<>(w.before());
        all.addAll(w.after());
        String what = "git " + sub + " " + String.join(" ", all);
        if (all.isEmpty()) return MOVES_NOTHING;
        List<String> commits;
        if (all.stream().anyMatch(o -> o.contains("..") || o.startsWith("^"))) {
            commits = g.repo.commits(all, MAX_COMMITS);
        } else {
            List<String> ops = named(all);
            if (ops.size() < all.size() && g.folders.gitChanged()) return UNNAMED;
            if (ops.isEmpty()) return MOVES_NOTHING;
            commits = new ArrayList<>();
            for (String o : ops) commits.add(g.repo.commit(rev(o)));
        }
        if (commits == null) return cannotTell(what);
        Set<String> files = new LinkedHashSet<>();
        for (String c : commits) {
            List<String> own = ownChanges(c);
            if (own == null) return cannotTell(what);
            files.addAll(own);
        }
        return judge(what, new ArrayList<>(files));
    }

    // git pull merges (or rebases onto) what it fetches, which the guard cannot see before it is fetched: it reads what the
    // remote-tracking branch holds now. A pull from a URL, or from a branch with no remote-tracking branch, needs a person.
    private Decision pull(List<String> rest) {
        WriteRules.GitArgs w = WriteRules.gitArgs(PULL, PULL_SHORT, rest);
        if (w.unknown() != null) return unknownOption("pull", w.unknown());
        List<String> ops = new ArrayList<>(w.before());
        ops.addAll(w.after());
        String what = "git pull " + String.join(" ", ops);
        List<String> named = new ArrayList<>();
        if (ops.isEmpty()) {
            named.add("@{upstream}");
        } else if (ops.size() == 1) {
            named.add(ops.get(0) + "/" + g.branch());
        } else {
            for (String spec : ops.subList(1, ops.size())) {
                String src = spec.startsWith("+") ? spec.substring(1) : spec;
                if (src.contains(":")) src = src.substring(0, src.indexOf(':'));
                if (src.startsWith("refs/heads/")) src = src.substring("refs/heads/".length());
                named.add(ops.get(0) + "/" + src);
            }
        }
        return judge(what, theirChanges(named));
    }

    private Decision stash(List<String> rest) {
        boolean bare = rest.isEmpty() || rest.get(0).startsWith("-");
        String verb = bare ? "push" : rest.get(0);
        List<String> tail = bare ? rest : rest.subList(1, rest.size());
        switch (verb) {
            case "push", "save" -> {
                WriteRules.GitArgs w = WriteRules.gitArgs(STASH_PUSH, STASH_PUSH_SHORT, tail);
                if (w.unknown() != null) return unknownOption("stash " + verb, w.unknown());
                // the files it puts back as HEAD has them: every changed one, as the guard does not read a pathspec here
                boolean all = w.flags().contains("all");
                List<String> taken = g.repo.dirty(all || w.flags().contains("include-untracked"), all);
                pushing = taken;
                return judge("git stash " + verb, taken);
            }
            case "pop", "apply" -> {
                WriteRules.GitArgs w = WriteRules.gitArgs(STASH_APPLY, STASH_APPLY_SHORT, tail);
                if (w.unknown() != null) return unknownOption("stash " + verb, w.unknown());
                List<String> ops = new ArrayList<>(w.before());
                ops.addAll(w.after());
                return judge("git stash " + verb, stashed(ops.isEmpty() ? "stash@{0}" : ops.get(0)));
            }
            case "branch" -> {
                List<String> ops = tail.stream().filter(a -> !a.startsWith("-")).toList();
                String ref = stashRef(ops.size() > 1 ? ops.get(1) : "stash@{0}");
                String sha = g.repo.commit(ref);
                List<String> parents = sha == null ? null : g.repo.parents(sha);
                if (parents == null || parents.isEmpty()) return cannotTell("git stash branch");
                List<String> moved = changesTo(List.of(parents.get(0))), held = stashed(ref);
                if (moved == null || held == null) return cannotTell("git stash branch");
                Set<String> files = new LinkedHashSet<>(moved);
                files.addAll(held);
                return judge("git stash branch", new ArrayList<>(files));
            }
            default -> {
                return MOVES_NOTHING;
            }
        }
    }

    private Decision symbolicRef(List<String> rest) {
        List<String> ops = new ArrayList<>();
        boolean delete = false;
        for (int k = 0; k < rest.size(); k++) {
            String a = rest.get(k);
            if (a.equals("-m")) k++;
            else if (a.equals("-d") || a.equals("--delete")) delete = true;
            else if (!a.startsWith("-")) ops.add(a);
        }
        if (delete || ops.size() >= 2) {
            return Decision.ask("`git symbolic-ref` points a ref at another branch without changing the files, after which git commands take the files to differ from "
                    + "that branch, guardrail files among them. Approve only if that is meant.");
        }
        return MOVES_NOTHING;
    }

    private Decision bisect(List<String> rest) {
        String first = rest.stream().filter(a -> !a.startsWith("-")).findFirst().orElse("");
        if (Set.of("", "log", "view", "visualize", "terms", "help").contains(first)) return MOVES_NOTHING;
        if (first.equals("run")) return null;
        return Decision.ask("`git bisect " + SafeOut.oneLine(first) + "` checks out commits the guard cannot tell ahead, which may hold other guardrail files. "
                + "Approve only if that is meant.");
    }

    private Decision sparse(List<String> rest) {
        String first = rest.stream().filter(a -> !a.startsWith("-")).findFirst().orElse("");
        if (first.equals("list") || first.equals("check-rules")) return MOVES_NOTHING;
        return Decision.ask("`git sparse-checkout " + SafeOut.oneLine(first) + "` takes files out of the working tree or brings them back, guardrail files among them. "
                + "Approve only if that is meant.");
    }

    // The commits a word of checkout or switch names: a commit, or (when git would guess one) remote-tracking branches by that name.
    // Null: git cannot tell.
    private List<String> commitsNamed(String word, boolean guess) {
        String sha = g.repo.commit(rev(word));
        if (sha != null) return List.of(sha);
        if (!guess || word.contains("/") && word.startsWith("refs/")) return List.of();
        return g.repo.remoteBranches(word);
    }

    // The files that differ between HEAD and each commit; with no HEAD yet, every file of the commit.
    private List<String> changesTo(List<String> commits) {
        if (commits == null) return null;
        String head = g.repo.commit("HEAD");
        Set<String> files = new LinkedHashSet<>();
        for (String c : commits) {
            List<String> f = head == null ? g.repo.files(c) : g.repo.between(head, c);
            if (f == null) return null;
            files.addAll(f);
        }
        return new ArrayList<>(files);
    }

    // The files each named commit changed since it and HEAD parted: what a merge of it brings in.
    private List<String> theirChanges(List<String> names) {
        String head = g.repo.commit("HEAD");
        Set<String> files = new LinkedHashSet<>();
        for (String n : names) {
            String sha = g.repo.commit(rev(n));
            if (sha == null) return null;
            String base = head == null ? null : g.repo.mergeBase(head, sha);
            List<String> f = base == null ? g.repo.files(sha) : g.repo.between(base, sha);
            if (f == null) return null;
            files.addAll(f);
        }
        return new ArrayList<>(files);
    }

    // The files a commit changed against each of its parents (against nothing for a root commit).
    private List<String> ownChanges(String commit) {
        List<String> parents = g.repo.parents(commit);
        if (parents == null) return null;
        if (parents.isEmpty()) return g.repo.files(commit);
        Set<String> files = new LinkedHashSet<>();
        for (String p : parents) {
            List<String> f = g.repo.between(p, commit);
            if (f == null) return null;
            files.addAll(f);
        }
        return new ArrayList<>(files);
    }

    // The words git reads as a commit; - is the branch before the last switch.
    private List<String> named(List<String> words) {
        return words.stream().filter(w -> g.repo.commit(rev(w)) != null).toList();
    }

    // --abort and --skip throw away what the working tree and the index changed (a conflict's files among them); --continue,
    // --quit and the like change no file beyond what the command began with, which was checked when it began.
    private Decision goingOn(String sub, WriteRules.GitArgs w) {
        if (!w.flags().contains("abort") && !w.flags().contains("skip")) return MOVES_NOTHING;
        String how = w.flags().contains("abort") ? "--abort" : "--skip";
        return judge("git " + sub + " " + how, g.repo.dirty(false, false));
    }

    private static List<String> union(List<String> a, List<String> b) {
        if (a == null || b == null) return null;
        Set<String> out = new LinkedHashSet<>(a);
        out.addAll(b);
        return new ArrayList<>(out);
    }

    private static String rev(String word) {
        return word.equals("-") ? "@{-1}" : word;
    }

    private static String stashRef(String word) {
        return word.matches("^[0-9]+$") ? "stash@{" + word + "}" : word;
    }

    // The files a stash entry holds: the working tree's changes, the index's, and the untracked files it took.
    private List<String> stashed(String word) {
        String sha = g.repo.commit(stashRef(word));
        if (sha == null) return null;
        List<String> parents = g.repo.parents(sha);
        if (parents == null || parents.isEmpty()) return null;
        Set<String> files = new LinkedHashSet<>();
        List<String> tree = g.repo.between(parents.get(0), sha);
        if (tree == null) return null;
        files.addAll(tree);
        if (parents.size() > 1) {
            List<String> index = g.repo.between(parents.get(0), parents.get(1));
            if (index == null) return null;
            files.addAll(index);
        }
        if (parents.size() > 2) {
            List<String> untracked = g.repo.files(parents.get(2));
            if (untracked == null) return null;
            files.addAll(untracked);
        }
        return new ArrayList<>(files);
    }

    private Decision judge(String what, List<String> files) {
        if (files == null) return cannotTell(what);
        // a file that looks like a guardrail file counts as one (.github/dependabot.yml): the line never names it, so the name rule,
        // which asks for such a name on the line, cannot see it
        List<String> guarded = new ArrayList<>(), outside = new ArrayList<>();
        for (String f : files) {
            if (g.files.isProtected(f) || names.mentions(f, false)) guarded.add(f);
            else if (outsideScope(f)) outside.add(f);
        }
        if (guarded.isEmpty() && outside.isEmpty()) return Decision.allow();
        if (!guarded.isEmpty()) {
            return Decision.ask("`" + SafeOut.oneLine(what) + "` changes guardrail files (" + names(guarded) + ") to what another commit holds. "
                    + "Approve only if that is meant.");
        }
        return Decision.ask("`" + SafeOut.oneLine(what) + "` changes code outside the task's scope (" + names(outside) + ") to what another commit holds. "
                + "Approve only if that is meant.");
    }

    private boolean outsideScope(String rel) {
        if (!Glob.any(g.cfg.list("paths.code"), rel) || Glob.any(g.cfg.list("paths.agentWritable"), rel)) return false;
        return g.files.scope(rel).denied();
    }

    private static String names(List<String> files) {
        String shown = String.join(", ", files.subList(0, Math.min(3, files.size())));
        return SafeOut.oneLine(shown) + (files.size() > 3 ? " and " + (files.size() - 3) + " more" : "");
    }

    private static Decision cannotTell(String what) {
        return Decision.ask("the guard cannot tell from git which files `" + SafeOut.oneLine(what) + "` changes, which may be guardrail files. Approve only if you know.");
    }

    private static Decision unknownOption(String sub, String option) {
        return Decision.ask("`git " + sub + " " + SafeOut.oneLine(option) + "`: the guard does not know this option, so it cannot tell which files the command changes. "
                + "Approve only if no guardrail file can change.");
    }
}
