package sdlc.workflow;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeSet;

import sdlc.core.Ctx;
import sdlc.core.Git;
import sdlc.core.Store;
import sdlc.core.UsageException;
import sdlc.core.Work;
import sdlc.guard.EnvRules;
import sdlc.util.GitQuote;
import sdlc.util.Proc;

public final class Verify {
    // The time a fingerprint may take: within a hook (whose own limit is 120 s), and within verify, which also fills the cache.
    public static volatile int gitSeconds = 90;
    public static volatile int verifySeconds = 900;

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
        Fingerprint.Print before = Fingerprint.make(budget());
        if (!before.known()) {
            System.err.println("[sdlc] VERIFY FAILED: the build fingerprint cannot be made (" + before.problem() + "), so no build can count as verified. "
                    + "Fix that, then run verify again.");
            return 1;
        }
        System.out.println("[sdlc] running: " + cmd);
        int code = Proc.shell(Ctx.root, cmd);
        if (code == 0) {
            Fingerprint.Print after = Fingerprint.make(budget());
            if (!after.known()) {
                System.err.println("[sdlc] VERIFY FAILED: the build passed, but the fingerprint cannot be made after it (" + after.problem() + "), so it does not count. "
                        + "Fix that, then run verify again.");
                return 1;
            }
            if (!after.hash().equals(before.hash())) {
                System.err.println("[sdlc] files changed while the build ran: " + changed(before, after) + ". Run verify again; if the build writes these "
                        + "files itself, add them to .gitignore or verify.ignore.");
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
            Store.write(Ctx.work("verify.json"), Store.map("fingerprint", before.hash(), "at", Instant.now().toString(), "commit", Git.head(), "command", cmd));
            System.out.println("[sdlc] VERIFY PASSED for the current files.");
        } else {
            System.err.println("[sdlc] VERIFY FAILED (exit " + code + "). Fix the failures above.");
        }
        Store.log("verify", Store.map("exit", code, "commit", Git.shortHead(), "story", Work.currentStory()));
        return code;
    }

    // No more time than a hook has where that is set to none (the self tests); else the longer time of verify.
    private static int budget() {
        return gitSeconds <= 0 ? 0 : Math.max(gitSeconds, verifySeconds);
    }

    // Up to five names whose line differs between two prints.
    public static String changed(Fingerprint.Print a, Fingerprint.Print b) {
        TreeSet<byte[]> names = new TreeSet<>(Arrays::compareUnsigned);
        names.addAll(a.lines().keySet());
        names.addAll(b.lines().keySet());
        List<String> differ = new ArrayList<>();
        for (byte[] name : names) if (!Objects.equals(a.lines().get(name), b.lines().get(name))) differ.add(GitQuote.name(name));
        String shown = String.join(", ", differ.subList(0, Math.min(5, differ.size())));
        return differ.size() > 5 ? shown + " and " + (differ.size() - 5) + " more" : shown;
    }

    public static boolean current() {
        Fingerprint.Print p = print();
        return p.known() && p.hash().equals(String.valueOf(last().get("fingerprint")));
    }

    public static Fingerprint.Print print() {
        return Fingerprint.make(gitSeconds);
    }

    public static String fingerprint() {
        return print().hash();
    }

    // Why a push of this commit is not what verify built, or null: the files are still the verified ones, and the commit holds exactly
    // those the build read (the tracked files and the untracked code files beside them).
    public static String pushProblem(String commit) {
        Fingerprint.Print p = print();
        if (!p.known() || !p.hash().equals(String.valueOf(last().get("fingerprint")))) {
            return "The files are not the ones verify built" + (p.known() ? "" : " (" + p.problem() + ")") + ". Run java .agent/Sdlc.java verify, then push.";
        }
        String shortSha = commit.length() > 10 ? commit.substring(0, 10) : commit;
        String differ = Fingerprint.differs(commit, p, budget());
        if (differ == null) return "git cannot compare commit " + shortSha + " with the files verify built, so it cannot count as built. Run verify, then push.";
        if (differ.isEmpty()) return null;
        return "Commit " + shortSha + " is not what verify built: " + differ + " differ between the commit and the work tree verify built (an uncommitted "
                + "change, a file put back after committing, or an untracked code file the commit lacks). Commit or undo them, run verify, then push.";
    }

    public static String sha256(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    public static Map<String, Object> last() {
        return Store.read(Ctx.work("verify.json"));
    }
}
