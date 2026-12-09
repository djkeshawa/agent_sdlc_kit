package sdlc.guard;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import sdlc.core.Git;
import sdlc.util.Proc;

public final class GitCli implements Repo {
    private final Path root;

    public GitCli(Path root) {
        this.root = root;
    }

    @Override
    public String branch() {
        return Git.branch(root);
    }

    @Override
    public boolean inHead(String rel) {
        return Proc.run(root, "git", "cat-file", "-e", "HEAD:" + rel).ok();
    }

    @Override
    public boolean changedSinceHead(String rel) {
        return !Proc.run(root, "git", "diff", "--quiet", "HEAD", "--", rel).ok();
    }

    @Override
    public String alias(String name) {
        Proc p = Proc.run(root, "git", "config", "--get", "alias." + name);
        return p.ok() ? p.out().trim() : "";
    }

    // Only plumbing that runs no program of the repository's settings (no external diff, textconv, pager or fsmonitor) is asked,
    // and a word of the command only ever after --end-of-options, so none is read as an option.
    private Proc git(String... args) {
        List<String> cmd = new ArrayList<>(List.of("git", "-c", "core.fsmonitor=false", "--no-pager"));
        cmd.addAll(Arrays.asList(args));
        return Proc.run(root, cmd.toArray(String[]::new));
    }

    private static List<String> names(Proc p) {
        if (!p.ok()) return null;
        List<String> out = new ArrayList<>();
        for (String n : p.out().split("\0")) if (!n.isEmpty()) out.add(n);
        return out;
    }

    private static boolean id(String s) {
        return s != null && s.matches("^[0-9a-f]{40}([0-9a-f]{24})?$");
    }

    @Override
    public String commit(String rev) {
        if (rev == null || rev.isEmpty() || rev.indexOf('\0') >= 0) return null;
        Proc p = git("rev-parse", "--verify", "--quiet", "--end-of-options", rev + "^{commit}");
        String out = p.ok() ? p.out().trim() : null;
        return id(out) ? out : null;
    }

    @Override
    public List<String> between(String from, String to) {
        if (!id(from) || !id(to)) return null;
        return names(git("diff-tree", "-r", "-z", "--name-only", "--no-commit-id", "--no-renames", from, to));
    }

    @Override
    public List<String> files(String commit) {
        if (!id(commit)) return null;
        return names(git("ls-tree", "-r", "-z", "--name-only", "--full-tree", commit));
    }

    @Override
    public List<String> parents(String commit) {
        if (!id(commit)) return null;
        Proc p = git("rev-list", "--parents", "-n", "1", commit);
        if (!p.ok()) return null;
        List<String> ids = new ArrayList<>(List.of(p.out().trim().split("\\s+")));
        if (ids.isEmpty() || !ids.get(0).equals(commit)) return null;
        ids.remove(0);
        return ids.stream().allMatch(GitCli::id) ? ids : null;
    }

    @Override
    public String mergeBase(String a, String b) {
        if (!id(a) || !id(b)) return null;
        Proc p = git("merge-base", a, b);
        String out = p.ok() ? p.out().trim() : null;
        return id(out) ? out : null;
    }

    @Override
    public List<String> commits(List<String> revisions, int limit) {
        if (revisions.stream().anyMatch(r -> r.isEmpty() || r.startsWith("-") || r.indexOf('\0') >= 0)) return null;
        List<String> cmd = new ArrayList<>(List.of("rev-list", "--max-count=" + (limit + 1), "--end-of-options"));
        cmd.addAll(revisions);
        Proc p = git(cmd.toArray(String[]::new));
        if (!p.ok()) return null;
        List<String> ids = new ArrayList<>();
        for (String line : p.out().split("\n")) if (!line.isBlank()) ids.add(line.trim());
        return ids.size() > limit || !ids.stream().allMatch(GitCli::id) ? null : ids;
    }

    @Override
    public List<String> remoteBranches(String name) {
        Proc p = git("for-each-ref", "--format=%(objectname) %(refname)", "refs/remotes/");
        if (!p.ok()) return null;
        List<String> out = new ArrayList<>();
        for (String line : p.out().split("\n")) {
            int cut = line.indexOf(' ');
            if (cut > 0 && line.substring(cut + 1).endsWith("/" + name) && id(line.substring(0, cut))) out.add(line.substring(0, cut));
        }
        return out;
    }

    @Override
    public List<String> dirty(boolean untracked, boolean ignored) {
        List<String> out = names(git("diff-index", "-z", "--name-only", "--no-renames", "HEAD", "--"));
        if (out == null) return null;
        if (!untracked && !ignored) return out;
        List<String> more = ignored ? names(git("ls-files", "-z", "--others")) : names(git("ls-files", "-z", "--others", "--exclude-standard"));
        if (more == null) return null;
        out.addAll(more);
        return out;
    }
}
