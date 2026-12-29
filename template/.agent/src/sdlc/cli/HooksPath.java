package sdlc.cli;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import sdlc.core.Ctx;
import sdlc.util.Fs;
import sdlc.util.Proc;
import sdlc.util.SafeOut;

/** Git runs the hooks of one folder. Setup makes that .githooks, and says which hooks of the project stop by it. It moves none. */
public final class HooksPath {
    private HooksPath() {}

    /** Set the path. The lines are for the person who runs setup. */
    public static List<String> take() {
        List<String> stopped = GitHooks.active() ? List.of() : stopped();
        Proc.run(Ctx.root, "git", "config", "core.hooksPath", ".githooks");
        List<String> said = new ArrayList<>(List.of("- git hooks: core.hooksPath = .githooks"));
        if (GitHooks.active()) said.addAll(stopped);
        else said.add("  Git still uses core.hooksPath = " + SafeOut.oneLine(value()) + " here, so the kit's hooks do not run. When it is the value of this worktree alone: git config --worktree core.hooksPath .githooks");
        return said;
    }

    private static List<String> stopped() {
        String value = value();
        if (!value.isEmpty()) return told("core.hooksPath was " + SafeOut.oneLine(value) + ": git no longer runs the hooks there.", value);
        List<String> names = names(Ctx.root.resolve(Proc.run(Ctx.root, "git", "rev-parse", "--git-path", "hooks").out().strip()));
        return names.isEmpty() ? List.of() : told("Git no longer runs the hooks in .git/hooks: " + String.join(", ", names) + ".", "$(git rev-parse --git-common-dir)/hooks");
    }

    private static List<String> told(String what, String folder) {
        return List.of("  " + what, "  To keep one, call it in .githooks/<name>, above the last line: \"" + SafeOut.oneLine(folder) + "/<name>\" \"$@\" || exit 1 (pre-push: see the setup guide, step 2)");
    }

    // Git runs a file with the plain name of a hook, when it is executable: not pre-commit.sample.
    private static List<String> names(Path folder) {
        if (!Files.isDirectory(folder)) return List.of();
        try (Stream<Path> files = Files.list(folder)) {
            return files.filter(f -> Files.isRegularFile(f) && (Ctx.WINDOWS || Files.isExecutable(f))).map(Fs::name).filter(n -> n.matches("[a-z0-9-]+")).sorted().toList();
        } catch (java.io.IOException | java.io.UncheckedIOException e) {
            return List.of();
        }
    }

    private static String value() {
        return Proc.run(Ctx.root, "git", "config", "--path", "core.hooksPath").out().strip();
    }
}
