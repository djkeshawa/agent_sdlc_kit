package sdlc.cli;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

import sdlc.core.BranchRule;
import sdlc.core.Ctx;
import sdlc.core.Git;
import sdlc.util.Json;
import sdlc.util.Proc;

/**
 * Without the workflow, a Claude Code session that starts on a protected branch with nothing changed gets a branch of its own before the agent
 * reads a word. git config marks it (branch.NAME.sdlcfrom: the branch it was made from), and only a marked branch with no commit of its own is
 * ever deleted: at the end of its session, or at a later start where that end did not come. git.sessionBranch: false makes none.
 */
final class OwnBranch {
    private OwnBranch() {}

    private static final String MARK = ".sdlcfrom", NAMED = "work/\\d{4}-\\d\\d-\\d\\d-[0-9a-f]{4}";

    /** The branch it was made from, or "" where nothing was done: a resumed session, a linked worktree, a detached HEAD, changes in the tree. */
    static String make(Map<String, Object> input, HookFormat format) {
        // only Claude Code has a hook at the end of a session here, which takes an unused branch away again
        if (Ctx.cfg.workflow() || format != HookFormat.STRICT || List.of("resume", "compact").contains(Json.str(input, "source"))) return "";
        sweep();
        String from = current();
        if (!Ctx.cfg.bool("git.sessionBranch", true) || !Ctx.cfg.isProtectedBranch(from) || Git.head().isEmpty() || linkedWorktree() || !clean()) return "";
        String name = "work/" + LocalDate.now() + "-" + String.format("%04x", ThreadLocalRandom.current().nextInt(0x10000));
        if (!BranchRule.ok(name) || Ctx.cfg.isProtectedBranch(name) || !git("checkout", "-q", "-b", name).ok()) return "";
        git("config", "branch." + name + MARK, from);
        return from;
    }

    // At the end of a session: back to where the branch came from, where the session left nothing on it.
    static void end(Map<String, Object> input) {
        if (List.of("clear", "resume").contains(Json.str(input, "reason"))) return; // the work goes on
        String name = current();
        if (name.isEmpty()) return;
        String from = git("config", "--get", "branch." + name + MARK).out().trim();
        if (from.isEmpty() || linkedWorktree() || !clean() || !unused(name, from)
                || !git("checkout", "-q", "--no-overwrite-ignore", from).ok()) return; // an ignored file is the person's: where it is in the way, the branch stays
        git("branch", "-q", "-D", name);
    }

    // Marked branches that are left over, as after a session that crashed. One checked out anywhere is in use.
    private static void sweep() {
        List<String> open = git("worktree", "list", "--porcelain").out().lines().filter(l -> l.startsWith("branch refs/heads/")).map(l -> l.substring(18).trim()).toList();
        for (String line : git("config", "--get-regexp", "^branch\\..*\\.sdlcfrom$").out().lines().toList()) {
            int space = line.indexOf(' ');
            if (space < 0) continue;
            String name = line.substring("branch.".length(), space - MARK.length()), from = line.substring(space + 1).trim();
            if (!open.contains(name) && unused(name, from)) git("branch", "-q", "-D", name);
        }
    }

    private static boolean unused(String name, String from) {
        // git keeps the mark when a person renames the branch: then it is theirs
        return name.matches(NAMED) && git("rev-list", "--count", "refs/heads/" + from + "..refs/heads/" + name, "--").out().trim().equals("0");
    }

    private static String current() {
        Proc on = git("symbolic-ref", "--short", "-q", "HEAD");
        return on.ok() ? on.out().trim() : "";
    }

    private static boolean linkedWorktree() {
        List<String> dirs = git("rev-parse", "--git-dir", "--git-common-dir").out().lines().toList();
        return dirs.size() != 2 || !dirs.get(0).equals(dirs.get(1));
    }

    private static boolean clean() {
        Proc tree = git("status", "--porcelain", "--untracked-files=normal");
        return tree.ok() && tree.out().isBlank();
    }

    private static Proc git(String... words) {
        String[] cmd = new String[words.length + 1];
        cmd[0] = "git";
        System.arraycopy(words, 0, cmd, 1, words.length);
        return Proc.run(Ctx.root, cmd);
    }
}
