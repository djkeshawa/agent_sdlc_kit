package sdlc.core;

import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

import sdlc.util.GitQuote;
import sdlc.util.Proc;

/**
 * git status, a diff with the work tree, git add -A and git describe --dirty look into each submodule, and there git runs the programs
 * that the submodule's own settings name: core.fsmonitor, the post-index-change hook and the filters of .gitattributes. Whoever wrote
 * those settings would so decide what the tool runs, and what it is told. A setting given on git's command line goes before them, in
 * every submodule too.
 */
public final class Submodules {
    private static final String GIVEN = "GIT_CONFIG_PARAMETERS"; // where git -c keeps what it is given, and hands it on to a submodule
    private static final String FILTERS = "^filter\\..*\\.(clean|process|required)$";

    private Submodules() {}

    /** Runs a reader of the work tree of `root` with no program of a submodule. A filter this repository has itself (git-lfs) stays. */
    public static <T> T quiet(Path root, Supplier<T> read) {
        String before = Proc.ENV.get(GIVEN), outer = before != null ? before : System.getenv(GIVEN);
        String none = (outer == null || outer.isBlank() ? "" : outer + " ") + given("core.fsmonitor", "false") + " " + given("core.hooksPath", "/dev/null");
        try {
            Proc.ENV.put(GIVEN, none);
            Map<String, String> filters = new LinkedHashMap<>();
            collect(root, root, filters, new HashSet<>());
            StringBuilder all = new StringBuilder(none);
            filters.forEach((key, value) -> all.append(' ').append(given(key, value)));
            Proc.ENV.put(GIVEN, all.toString());
            return read.get();
        } finally {
            if (before == null) Proc.ENV.remove(GIVEN);
            else Proc.ENV.put(GIVEN, before);
        }
    }

    // The filters named in the settings of each submodule, with the value this repository gives them, or none.
    private static void collect(Path root, Path repo, Map<String, String> filters, Set<Path> seen) {
        for (String entry : GitQuote.names(Proc.raw(repo, null, 120, "git", "ls-files", "-s", "-z").out())) {
            if (!entry.startsWith("160000 ")) continue;
            Path sub;
            try {
                sub = repo.resolve(entry.substring(entry.indexOf('\t') + 1)).normalize();
            } catch (InvalidPathException e) { // a name this system holds no folder of
                continue;
            }
            if (!Files.exists(sub.resolve(".git")) || !seen.add(sub)) continue;
            for (String key : GitQuote.names(Proc.raw(sub, null, 120, "git", "config", "-z", "--name-only", "--get-regexp", FILTERS).out())) {
                filters.computeIfAbsent(key, k -> {
                    Proc own = Proc.run(root, "git", "config", "--get", k);
                    return own.ok() ? own.out().strip() : k.endsWith(".required") ? "false" : ""; // required and without a program: git status fails
                });
            }
            collect(root, sub, filters, seen);
        }
    }

    // 'key=value' as every git reads it; from git 2.31 on 'key'='value' as well, which a key with a = needs.
    private static String given(String key, String value) {
        return key.indexOf('=') < 0 ? quoted(key + "=" + value) : quoted(key) + "=" + quoted(value);
    }

    private static String quoted(String text) {
        return "'" + text.replace("'", "'\\''").replace("!", "'\\!'") + "'";
    }
}
