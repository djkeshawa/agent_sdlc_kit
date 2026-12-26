package sdlc.guard;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import sdlc.core.Git;
import sdlc.util.Proc;

public final class GitCli implements Repo {
    private final Path root;
    private final Map<String, Set<String>> committed = new HashMap<>();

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

    // --ignore-submodules=dirty: git runs nothing in a submodule, whose settings may name programs (Submodules)
    @Override
    public boolean changedSinceHead(String rel) {
        return !Proc.run(root, "git", "diff", "--quiet", "--ignore-submodules=dirty", "HEAD", "--", rel).ok();
    }

    @Override
    public Set<String> committed(String folder) {
        return committed.computeIfAbsent(folder, f -> {
            Proc there = f.isEmpty() ? Proc.run(root, "git", "ls-tree", "-z", "--name-only", "HEAD") : Proc.run(root, "git", "ls-tree", "-z", "--name-only", "HEAD", "--", f + "/");
            Proc changed = Proc.run(root, "git", "diff", "--name-only", "-z", "--no-renames", "--ignore-submodules=dirty", "HEAD", "--", f.isEmpty() ? "." : f);
            if (!there.ok() || !changed.ok()) return Set.of();
            Set<String> names = new HashSet<>(List.of(there.out().split("\0")));
            List.of(changed.out().split("\0")).forEach(names::remove);
            return names;
        });
    }

    @Override
    public String alias(String name) {
        Proc p = Proc.run(root, "git", "config", "--get", "alias." + name);
        return p.ok() ? p.out().trim() : "";
    }
}
