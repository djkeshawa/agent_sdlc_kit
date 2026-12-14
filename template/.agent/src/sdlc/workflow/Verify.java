package sdlc.workflow;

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
import sdlc.util.GitQuote;
import sdlc.util.Glob;
import sdlc.util.Proc;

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
            Map<String, Object> record = Store.map("fingerprint", before, "at", Instant.now().toString(), "commit", Git.head(), "command", cmd);
            String story = Work.currentStory();
            if (onePage(story)) {
                record.put("proof", measure(story));
                if (!fingerprint().equals(before)) {
                    System.err.println("[sdlc] files changed while the build ran; run verify again.");
                    return 1;
                }
            }
            Store.write(Ctx.work("verify.json"), record);
            System.out.println("[sdlc] VERIFY PASSED for the current files.");
        } else {
            System.err.println("[sdlc] VERIFY FAILED (exit " + code + "). Fix the failures above.");
        }
        Store.log("verify", Store.map("exit", code, "commit", Git.shortHead(), "story", Work.currentStory()));
        return code;
    }

    private static final int PROOF_SECONDS = 300;

    static boolean onePage(String story) {
        return !story.isEmpty() && "one-page".equals(Work.state(story).get("route"));
    }

    // The tests of a one-page ticket before and after its change, by the engine of `sdlc check`. Its failure never fails verify: it is recorded. A
    // usage error (a base branch to fetch) is one a person can repair: the gate then refuses until verify runs again.
    private static Map<String, Object> measure(String story) {
        System.out.println("[sdlc] " + story + " takes the one-page route: running the change's tests before and after it (as sdlc check does, one run each)");
        long start = System.nanoTime();
        Map<String, Object> p;
        try {
            p = sdlc.check.Check.proof(PROOF_SECONDS);
        } catch (UsageException e) {
            p = Store.map("stopped", e.getMessage());
        } catch (RuntimeException | Error e) {
            p = Store.map("error", e.getClass().getSimpleName() + (e.getMessage() == null ? "" : ": " + e.getMessage()));
        }
        if (!p.containsKey("base")) {
            try {
                p.put("base", sdlc.check.Change.projectBaseName());
            } catch (UsageException e) {
                // a base variable that names no branch: the measure stopped on it, and the gate refuses
            }
        }
        p.put("seconds", (System.nanoTime() - start) / 1_000_000_000L);
        System.out.println("[sdlc] " + (p.containsKey("stopped") ? "the tests could not be run before and after the change: " + p.get("stopped")
                : p.containsKey("error") ? "the tests could not be run before and after the change (" + p.get("error") + ")"
                : p.get("failBefore") + " fail before the change and pass after it, " + p.get("passBoth") + " new and " + p.get("passBothOld") + " older pass on both sides, "
                + p.get("unclear") + " could not be judged" + (Work.strings(p.get("noRunner")).isEmpty() ? "" : ", no runner for " + String.join(", ", Work.strings(p.get("noRunner")))))
                + " (" + p.get("seconds") + " s).");
        return p;
    }

    /** What verify measured of a one-page story's tests for the current files: a refusal of the PR gate, a warning, or neither (null). */
    public record Proof(String refusal, String warning) {}

    // In this order: a proof measured against another base than the one verify measures against now refuses; a test that fails before the change
    // and passes after it opens the gate while its test file is as verify ran it; a test not judged, a test file no runner here runs or an engine
    // that failed warns; anything else refuses, also a change with no test. A verify.json of a version that kept no base is read without that check.
    public static Proof proof(String story) {
        if (!onePage(story) || !current()) return new Proof(null, null);
        if (!(last().get("proof") instanceof Map<?, ?> m)) return new Proof("verify did not run the tests of " + story + " before and after the change: run java .agent/Sdlc.java verify", null);
        String moved = moved(story, m.get("base"));
        if (moved != null) return new Proof(moved, null);
        if (m.get("stopped") != null) return new Proof("verify could not run the tests of " + story + " before and after the change: "
                + String.valueOf(m.get("stopped")).replaceAll("\\.$", "") + ". Then run java .agent/Sdlc.java verify again.", null);
        String person = ". A person checks that a test fails without the fix.";
        if (m.get("error") != null) return new Proof(null, "the tests of " + story + " could not be run before and after the change (" + m.get("error") + ")" + person);
        if (count(m, "failBefore") > 0) return new Proof(proofGone(story, m.get("proofFiles")), null);
        if (count(m, "unclear") > 0) return new Proof(null, count(m, "unclear") + " test(s) of " + story + " could not be judged before and after the change ("
                + m.get("why") + ")" + person);
        List<String> seen = seen(m);
        List<String> none = Work.strings(m.get("noRunner"));
        if (!none.isEmpty()) return new Proof(null, (seen.isEmpty() ? "no test of " + story + " was run before and after the change"
                : "no test of " + story + " that ran fails before the change and passes after it (" + String.join("; ", seen) + ")") + ": no runner here runs " + String.join(", ", none) + person);
        String against = m.get("base") == null ? "" : " against " + m.get("base");
        return new Proof(story + " takes the one-page route, and no test fails before the change and passes after it: " + (seen.isEmpty() ? "the change" + against + " has no test"
                : String.join("; ", seen)) + ". Add a test that fails without the fix. If the fix cannot be tested that way, stop and tell the person: they open the pull request.", null);
    }

    // The base the proof was measured against, where it is kept, must be the one verify measures against now: origin/<SDLC_BASE_BRANCH, else
    // delivery.baseBranch>. null: it is, or none is kept.
    private static String moved(String story, Object measured) {
        if (measured == null) return null;
        String now;
        try {
            now = sdlc.check.Change.projectBaseName();
        } catch (UsageException e) {
            return "verify cannot tell the base it measures the tests of " + story + " against: " + e.getMessage().replaceAll("\\.$", "") + ". Then run java .agent/Sdlc.java verify again.";
        }
        if (now.equals(measured)) return null;
        return "verify measured the tests of " + story + " before and after the change against " + measured + ", not against " + now
                + ", the base it measures against now: run java .agent/Sdlc.java verify again.";
    }

    // The fingerprint leaves out folders such as build/ and out/, where a runner still finds tests: each test file that gave the proof must still be
    // there with the content verify measured (git's id of it), or the gate refuses. null: every one is.
    private static String proofGone(String story, Object kept) {
        String route = story + " takes the one-page route, and ", again = ": run java .agent/Sdlc.java verify again.";
        if (!(kept instanceof Map<?, ?> files) || files.isEmpty()) return route + "verify did not keep which test file failed before the change and passed after it" + again;
        for (Map.Entry<?, ?> e : files.entrySet()) {
            String path = String.valueOf(e.getKey());
            String where = route + path + ", the test file that failed before the change and passed after it, ";
            if (!java.nio.file.Files.exists(Ctx.root.resolve(path), java.nio.file.LinkOption.NOFOLLOW_LINKS)) return where + "was deleted after verify ran it" + again;
            Proc now = Proc.run(Ctx.root, "git", "hash-object", "--", path);
            if (!now.ok() || !now.out().strip().equals(String.valueOf(e.getValue()))) return where + "changed after verify ran it" + again;
        }
        return null;
    }

    // What the tests that ran show, in words: none of it is a test that fails before the change and passes after it.
    private static List<String> seen(Map<?, ?> m) {
        List<String> out = new ArrayList<>();
        long n = count(m, "passBoth"), old = count(m, "passBothOld"), other = count(m, "other");
        if (n > 0) out.add("its " + n + (n == 1 ? " new test passes" : " new tests pass") + " before and after it");
        if (old > 0) out.add(old + (old == 1 ? " test that was there before passes" : " tests that were there before pass") + " before and after it");
        if (other > 0) out.add(other + (other == 1 ? " other test is" : " other tests are") + " skipped, moved, or not passing after it");
        return out;
    }

    private static long count(Map<?, ?> m, String key) {
        return m.get(key) instanceof Number n ? n.longValue() : 0;
    }

    public static boolean current() {
        return fingerprint().equals(String.valueOf(Store.read(Ctx.work("verify.json")).get("fingerprint")));
    }

    // Every name is kept as the bytes git holds, never opened by Java: a name that is no UTF-8, or that this locale cannot spell
    // (LANG=C), is hashed by git like any other. A name git cannot hash gets a fixed mark, so unchanged files give the same print.
    public static String fingerprint() {
        List<String> ignore = new ArrayList<>(IGNORE);
        ignore.addAll(Ctx.cfg.list("verify.ignore"));
        java.util.TreeSet<byte[]> names = new java.util.TreeSet<>(java.util.Arrays::compareUnsigned);
        for (byte[] entry : listed("-s")) {
            int tab = indexOf(entry, (byte) '\t');
            if (tab > 0 && !startsWith(entry, "160000 ")) names.add(java.util.Arrays.copyOfRange(entry, tab + 1, entry.length));
        }
        for (byte[] name : listed("-o", "--exclude-standard")) {
            if (name[name.length - 1] != '/') names.add(name);
        }
        for (byte[] name : listed("-d")) names.remove(name);
        names.removeIf(name -> Glob.any(ignore, GitQuote.name(name)));
        List<byte[]> files = new ArrayList<>(names);
        java.io.ByteArrayOutputStream text = new java.io.ByteArrayOutputStream();
        for (byte[] name : files) {
            if (text.size() > 0) text.write('\n');
            text.writeBytes(GitQuote.line(name));
        }
        text.write('\n');
        for (String hash : hashes(files)) text.writeBytes((hash + "\n").getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.toByteArray()));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static List<byte[]> listed(String... args) {
        List<String> cmd = new ArrayList<>(List.of("git", "ls-files", "-z"));
        cmd.addAll(List.of(args));
        byte[] out = Proc.raw(Ctx.root, null, 120, cmd.toArray(new String[0])).out();
        List<byte[]> names = new ArrayList<>();
        for (int from = 0, end; from < out.length; from = end + 1) {
            end = indexOf(out, (byte) 0, from);
            if (end < 0) end = out.length;
            if (end > from) names.add(java.util.Arrays.copyOfRange(out, from, end));
        }
        return names;
    }

    // git hash-object stops at the first name it cannot hash (a folder, a link to nothing, a file that went or cannot be read):
    // that name gets a fixed mark and git goes on after it. Any other failure marks every name left.
    private static List<String> hashes(List<byte[]> files) {
        List<String> out = new ArrayList<>();
        while (out.size() < files.size()) {
            java.io.ByteArrayOutputStream in = new java.io.ByteArrayOutputStream();
            for (byte[] name : files.subList(out.size(), files.size())) {
                in.writeBytes(GitQuote.line(name));
                in.write('\n');
            }
            Proc.Raw r = Proc.raw(Ctx.root, in.toByteArray(), 120, "git", "hash-object", "--stdin-paths");
            for (String line : new String(r.out(), java.nio.charset.StandardCharsets.US_ASCII).split("\n")) {
                if (!line.isEmpty() && out.size() < files.size()) out.add(line);
            }
            if (out.size() == files.size()) break;
            if (r.code() == 128) {
                out.add("unreadable");
            } else {
                while (out.size() < files.size()) out.add("no hash (exit " + r.code() + ")");
            }
        }
        return out;
    }

    private static int indexOf(byte[] bytes, byte b) {
        return indexOf(bytes, b, 0);
    }

    private static int indexOf(byte[] bytes, byte b, int from) {
        for (int i = from; i < bytes.length; i++) if (bytes[i] == b) return i;
        return -1;
    }

    private static boolean startsWith(byte[] bytes, String prefix) {
        byte[] p = prefix.getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        return bytes.length >= p.length && java.util.Arrays.equals(bytes, 0, p.length, p, 0, p.length);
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
