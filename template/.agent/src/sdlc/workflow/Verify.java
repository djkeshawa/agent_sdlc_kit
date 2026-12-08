package sdlc.workflow;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

import sdlc.core.Ctx;
import sdlc.core.Git;
import sdlc.core.Store;
import sdlc.core.UsageException;
import sdlc.core.Work;
import sdlc.guard.EnvRules;
import sdlc.util.Glob;
import sdlc.util.Proc;
import sdlc.util.SafeOut;

public final class Verify {
    private static final List<String> IGNORE = List.of(".sdlc/**", ".agent/.build/**", "**/target/**", "**/build/**", "**/.gradle/**", "**/out/**",
            "**/node_modules/**", "**/dist/**", "**/coverage/**", "**/.next/**", ".idea/**", "**/*.log", "**/*.iml");

    private Verify() {}

    public static int run() {
        String cmd = Ctx.cfg.verifyCommand();
        if (cmd.isBlank()) throw new UsageException("build.verify is not set in .agent/sdlc.yml");
        for (Map.Entry<String, String> e : System.getenv().entrySet()) {
            String problem = EnvRules.buildEnvProblem(Ctx.cfg, e.getKey(), e.getValue());
            if (problem != null) {
                System.err.println("[sdlc] VERIFY REFUSED: " + problem + " Unset " + e.getKey() + " and run verify again.");
                return 1;
            }
        }
        List<String> broken = sdlc.core.Locks.broken(Ctx.root);
        if (!broken.isEmpty()) {
            System.err.println("[sdlc] VERIFY REFUSED: locked acceptance tests changed: " + broken + ". Restore them (git checkout -- <file>); QE changes and re-locks a wrong test.");
            return 1;
        }
        String before = fingerprint();
        System.out.println("[sdlc] running: " + cmd);
        int code = Proc.shell(Ctx.root, cmd);
        if (code == 0) {
            if (!fingerprint().equals(before)) {
                System.err.println("[sdlc] files changed while the build ran; run verify again.");
                return 1;
            }
            String mutation = Ctx.cfg.str("build.mutation");
            if (!mutation.isBlank()) {
                System.out.println("[sdlc] running mutation tests: " + mutation);
                int m = Proc.shell(Ctx.root, mutation);
                if (m != 0) {
                    System.err.println("[sdlc] VERIFY FAILED: mutation tests (exit " + m + "): changed code has mutants no test kills. Add assertions that would notice the code breaking.");
                    Store.log("verify", Store.map("exit", m, "step", "mutation", "commit", Git.shortHead(), "story", Work.currentStory()));
                    return 1;
                }
            }
            Store.write(Ctx.work("verify.json"), Store.map("fingerprint", before, "at", Instant.now().toString(), "commit", Git.head(), "command", cmd));
            System.out.println("[sdlc] VERIFY PASSED for the current files.");
        } else {
            System.err.println("[sdlc] VERIFY FAILED (exit " + code + "). Fix the failures above.");
        }
        Store.log("verify", Store.map("exit", code, "commit", Git.shortHead(), "story", Work.currentStory()));
        return code;
    }

    public static boolean current() {
        return fingerprint().equals(String.valueOf(Store.read(Ctx.work("verify.json")).get("fingerprint")));
    }

    public static String fingerprint() {
        List<String> ignore = new ArrayList<>(IGNORE);
        ignore.addAll(Ctx.cfg.list("verify.ignore"));
        List<String> files = new ArrayList<>();
        for (String f : Proc.run(Ctx.root, "git", "ls-files", "-co", "--exclude-standard", "-z").out().split("\0")) {
            if (f.isEmpty() || Glob.any(ignore, f)) continue;
            if (Files.isRegularFile(Ctx.root.resolve(f)) || f.indexOf('\uFFFD') >= 0) files.add(f);
        }
        files.sort(String::compareTo);
        // git hash-object reads one name per line and unquotes a leading ": a name it would misread is hashed here, after the others
        List<String> plain = files.stream().filter(f -> !ownHash(f)).toList();
        StringBuilder hashes = new StringBuilder(plain.isEmpty() ? "" : Proc.runWithInput(Ctx.root, String.join("\n", plain) + "\n", 120, "git", "hash-object", "--stdin-paths").out());
        for (String f : files) {
            if (ownHash(f)) hashes.append(sha256(f)).append(' ').append(contentHash(Ctx.root.resolve(f))).append('\n');
        }
        return sha256(String.join("\n", files) + "\n" + hashes);
    }

    private static boolean ownHash(String name) {
        return SafeOut.breaksLine(name) || name.startsWith("\"") || name.indexOf('\uFFFD') >= 0;
    }

    // A name whose bytes are no UTF-8 reads back with U+FFFD: it is found among the entries of its folder, which keep their bytes.
    // A file that cannot be read or found gets a new random hash each time, so the build never counts as current.
    public static String contentHash(Path file) {
        try {
            List<Path> found = new ArrayList<>();
            Path folder = file.getParent();
            if (Files.exists(file, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                found.add(file);
            } else if (folder != null && Files.isDirectory(folder)) {
                try (java.util.stream.Stream<Path> s = Files.list(folder)) {
                    s.filter(p -> String.valueOf(p.getFileName()).equals(String.valueOf(file.getFileName()))).forEach(found::add);
                }
            }
            if (found.isEmpty()) return java.util.UUID.randomUUID().toString();
            List<String> out = new ArrayList<>();
            for (Path p : found) {
                if (Files.isRegularFile(p)) out.add(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(p))));
            }
            out.sort(String::compareTo);
            return String.join("+", out);
        } catch (java.io.IOException | java.io.UncheckedIOException | java.security.NoSuchAlgorithmException | SecurityException e) {
            return java.util.UUID.randomUUID().toString();
        }
    }

    static String sha256(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    public static Map<String, Object> last() {
        return Store.read(Ctx.work("verify.json"));
    }
}
