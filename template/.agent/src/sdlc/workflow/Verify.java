package sdlc.workflow;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.security.MessageDigest;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.DirectoryStream;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileTime;
import java.nio.file.attribute.UserPrincipal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.regex.Pattern;

import sdlc.core.AgentRun;
import sdlc.core.Console;
import sdlc.core.Ctx;
import sdlc.core.Git;
import sdlc.core.Store;
import sdlc.core.UsageException;
import sdlc.core.Work;
import sdlc.guard.EnvRules;
import sdlc.util.Digests;
import sdlc.util.GitQuote;
import sdlc.util.Glob;
import sdlc.util.Proc;
import sdlc.util.ShellScript;
import sdlc.util.ShellWords;

public final class Verify {
    private static final List<String> IGNORE = List.of(".sdlc/**", ".agent/.build/**", "**/.gradle/**", "**/node_modules/**", "**/.next/**", ".idea/**",
            "**/*.log", "**/*.iml");
    private static final List<String> OUTPUT = List.of("**/target/**", "**/build/**", "**/out/**", "**/dist/**", "**/coverage/**");

    private Verify() {}

    private static final String SLOW = "commit-verify-slow.json";

    private static void quick() {
        try {
            Files.deleteIfExists(Ctx.work(SLOW));
        } catch (IOException e) {
            // the next commit does not wait for verify then; the push runs it
        }
    }

    public static int run() {
        return run(0);
    }

    // The verify of an agent's commit without the workflow, from its commit hook (GitHooks): the build gets `seconds` in all, and of what it
    // prints only the first failing lines are said. A run that did not end is recorded as none. Never a refusal: the push refuses.
    public static void atCommit(int seconds) {
        PrintStream out = System.out, err = System.err;
        // a build that did not end in this time before is not waited for again, until one is seen to be quicker or the setting changes
        Map<String, Object> slow = Map.of("command", Ctx.cfg.verifyCommand(), "seconds", String.valueOf(seconds));
        if (slow.equals(Store.read(Ctx.work(SLOW)))) {
            System.out.println("[sdlc] verify not run: it did not finish within " + seconds + " s before (build.commitVerifySeconds); the push runs it.");
            return;
        }
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        PrintStream quiet = new PrintStream(bytes, true, StandardCharsets.UTF_8);
        System.setOut(quiet);
        System.setErr(quiet);
        int code;
        try {
            code = run(seconds);
        } catch (RuntimeException e) {
            quiet.println(e.getMessage());
            code = 1;
        } finally {
            System.setOut(out);
            System.setErr(err);
        }
        List<String> said = bytes.toString(StandardCharsets.UTF_8).lines().filter(l -> !l.isBlank()).toList();
        String failing = said.stream().filter(l -> l.startsWith(FIRST_FAILING)).findFirst().orElse(null);
        if (code == Proc.TIMED_OUT) {
            Store.write(Ctx.work(SLOW), slow);
            System.out.println("[sdlc] verify did not finish within " + seconds + " s (build.commitVerifySeconds): not run for this commit, nor for the next ones; the push runs it.");
        } else if (code == 0) passed("");
        else if (failing != null) System.out.println("[sdlc] verify FAILED: the commit is made, and the push will refuse until it passes. First failing lines:\n" + failing);
        else System.out.println("[sdlc] verify says nothing of this commit: " + (said.isEmpty() ? "exit " + code : said.get(said.size() - 1).replace("[sdlc] ", "")));
    }

    // What the commit hook says of a pass: it holds for the files on disk, which the commit may not be.
    public static void passed(String how) {
        List<String> left = leftOut().stream().filter(Glob.matching(sources()).and(ignored().negate())).toList();
        System.out.println("[sdlc] verify passed" + (left.isEmpty() ? how : " on the files on disk, not on this commit, which leaves out "
                + sdlc.util.SafeOut.oneLine(String.join(", ", left.subList(0, Math.min(5, left.size())))) + (left.size() > 5 ? " and " + (left.size() - 5) + " more" : "")) + ".");
    }

    /** Files that differ on disk from the commit being made, and files git does not track: the index git has set for the commit is read. */
    public static List<String> leftOut() {
        List<String> out = new ArrayList<>(Git.names("diff", "--name-only", "-z", "--no-renames", "--ignore-submodules=dirty"));
        out.addAll(Git.names("ls-files", "-z", "-o", "--exclude-standard"));
        return out;
    }

    private static int run(int seconds) {
        String cmd = Ctx.cfg.verifyCommand();
        if (cmd.isBlank()) throw new UsageException("build.verify is not set in .agent/sdlc.yml");
        for (Map.Entry<String, String> e : System.getenv().entrySet()) {
            String problem = EnvRules.buildEnvProblem(Ctx.cfg, e.getKey(), e.getValue());
            if (problem != null) return Console.TERMINAL.fail("[sdlc] VERIFY REFUSED: " + problem + " Unset " + e.getKey() + " and run verify again.");
        }
        List<String> broken = sdlc.core.Locks.broken(Ctx.root);
        if (!broken.isEmpty())
            return Console.TERMINAL.fail("[sdlc] VERIFY REFUSED: locked acceptance tests changed: " + broken + ". Restore them (git checkout -- <file>); QE changes and re-locks a wrong test.");
        String before = fingerprint();
        if (before.isEmpty()) return Console.TERMINAL.fail("[sdlc] VERIFY REFUSED: git could not list or read all files of the project, so it is not known what the build reads. "
                + "See what `git ls-files -s` says. If that works, `git hash-object` hangs on a file: a link to a pipe or a device, or a slow disk.");
        String saw = Ctx.cfg.bool("audit.commitRecord", false) ? workTree() : ""; // for the record of an agent's commit
        // without the workflow the end of a session takes a pass for a run of the tests, on the code as it was read here
        String tested = Ctx.cfg.workflow() ? "" : fingerprint(Glob.matching(sources()));
        // an agent gets the result, and the whole output is in a file; a person, and a run in CI, sees all of it as it comes
        String ci = AgentRun.env("CI");
        boolean whole = AgentRun.marker() == null || ci != null && !ci.isEmpty() && !ci.equalsIgnoreCase("false");
        BuildLog log = whole && seconds == 0 ? null : BuildLog.open();
        System.out.println("[sdlc] running: " + cmd + (log == null ? "" : " (all it prints: " + log.name() + ")"));
        System.out.flush();
        try (log) { // a very large file is cut down once the run is over
            return judge(log, cmd, before, saw, tested, seconds);
        }
    }

    // Runs the build and says whether it passed.
    private static int judge(BuildLog log, String cmd, String before, String saw, String tested, int seconds) {
        long begin = System.nanoTime(), end = begin + seconds * 1_000_000_000L;
        int code = build(log, cmd, seconds);
        if (code == Proc.TIMED_OUT) return code;
        if (System.nanoTime() - begin < Ctx.cfg.num("build.commitVerifySeconds", 60) * 1_000_000_000L) quick();
        if (code == 0) {
            if (!fingerprint().equals(before)) return Console.TERMINAL.fail(CHANGED);
            if (log != null) log.counts().forEach(System.out::println);
            String mutation = Ctx.cfg.str("build.mutation");
            if (!mutation.isBlank()) {
                System.out.println("[sdlc] running mutation tests: " + mutation);
                int m = build(log, mutation, seconds == 0 ? 0 : (int) Math.max(1, (end - System.nanoTime()) / 1_000_000_000L));
                if (m == Proc.TIMED_OUT) return m;
                if (m != 0) {
                    showFailure(log, seconds);
                    System.err.println("[sdlc] VERIFY FAILED: mutation tests (exit " + m + "): changed code has mutants no test kills. Add assertions that would notice the code breaking.");
                    failed(before, saw, tested, m);
                    Store.log("verify", Store.map("exit", m, "step", "mutation", "commit", Git.shortHead(), "story", Work.currentStory()));
                    return 1;
                }
                if (!fingerprint().equals(before)) return Console.TERMINAL.fail("[sdlc] VERIFY REFUSED: files changed while the mutation command (build.mutation) ran. "
                        + "If it writes a report there, name that path in .gitignore or verify.ignore. Then run verify again.");
            }
            Map<String, Object> record = Store.map("fingerprint", before, "tree", saw, "docless", saw.isEmpty() ? "" : docless, "at", Instant.now().toString(), "commit", Git.head(), "command", cmd);
            String story = Work.currentStory();
            if (onePage(story)) {
                record.put("proof", measure(story));
                if (!fingerprint().equals(before)) return Console.TERMINAL.fail(CHANGED);
            }
            Store.write(Ctx.work("verify.json"), record);
            if (!tested.isEmpty()) noteTested(tested);
            System.out.println("[sdlc] VERIFY PASSED for the current files.");
        } else {
            showFailure(log, seconds);
            failed(before, saw, tested, code);
            System.err.println("[sdlc] VERIFY FAILED (exit " + code + "). Fix the failures above.");
        }
        Store.log("verify", Store.map("exit", code, "commit", Git.shortHead(), "story", Work.currentStory()));
        return code;
    }

    private static int build(BuildLog log, String command, int seconds) {
        return log == null ? Proc.shell(Ctx.root, command) : log.run(command, seconds);
    }

    private static final String FIRST_FAILING = "[sdlc]   ";

    // The path comes last, before the line that says it failed: that is where to look.
    private static void showFailure(BuildLog log, int seconds) {
        if (log == null) return;
        if (seconds > 0) {
            System.out.println(FIRST_FAILING + String.join(" | ", log.firstFailing()) + "  (all it printed: " + log.name() + ")");
            return;
        }
        log.failure().forEach(System.out::println);
        System.out.println("[sdlc] all it printed: " + log.name());
        System.out.flush();
    }

    private static final String CHANGED = "[sdlc] files changed while the build ran; run verify again. "
            + "If the build itself writes them, name that path in .gitignore (files git does not track) or verify.ignore.";
    private static final int PROOF_SECONDS = 300;
    private static final long MOST_UNTRACKED = 50L << 20;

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

    /** One view of the build and, for a one-page story, the evidence for its tests. */
    public record Proof(boolean current, String refusal, String warning) {
        private Proof(String refusal, String warning) { this(true, refusal, warning); }
    }

    // In this order: a proof measured against another base than the one verify measures against now refuses; a test that fails before the change
    // and passes after it opens the gate while its test file is as verify ran it; a test not judged, a test file no runner here runs or an engine
    // that failed warns; anything else refuses, also a change with no test. A verify.json of a version that kept no base is read without that check.
    public static Proof proof(String story) {
        Map<String, Object> build = last();
        if (!matches(build)) return new Proof(false, null, null);
        if (!onePage(story)) return new Proof(null, null);
        if (!(build.get("proof") instanceof Map<?, ?> m)) return new Proof("verify did not run the tests of " + story + " before and after the change: run java .agent/Sdlc.java verify", null);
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
        // Only hash the prefix before a missing file. A change earlier in that prefix still comes first.
        List<String> paths = files.keySet().stream().map(String::valueOf)
                .takeWhile(path -> Files.exists(Ctx.root.resolve(path), LinkOption.NOFOLLOW_LINKS)).toList();
        List<String> ids = proofIds(paths);
        int index = 0;
        for (Map.Entry<?, ?> e : files.entrySet()) {
            String path = String.valueOf(e.getKey());
            String where = route + path + ", the test file that failed before the change and passed after it, ";
            if (index == paths.size()) return where + "was deleted after verify ran it" + again;
            String expected = String.valueOf(e.getValue());
            // An incomplete group (e.g. a command-line limit) still needs a verdict per file.
            boolean same = ids.size() == paths.size() ? ids.get(index).equals(expected)
                    : paths.size() > 1 && proofIds(List.of(path)).equals(List.of(expected));
            if (!same) return where + "changed after verify ran it" + again;
            index++;
        }
        return null;
    }

    private static List<String> proofIds(List<String> paths) {
        if (paths.isEmpty()) return List.of();
        List<String> cmd = new ArrayList<>(List.of("git", "hash-object", "--"));
        cmd.addAll(paths);
        Proc hashes = Proc.run(Ctx.root, cmd.toArray(String[]::new));
        return hashes.ok() ? hashes.out().lines().toList() : List.of();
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

    // The commands that run all tests of a project, as the first words of a command, for the hooks of a project without the workflow. One with a
    // test file or a test's name behind it runs a part only.
    private static final Pattern TESTS = Pattern.compile("(?:npx )?(?:(?:npm|pnpm|yarn|bun)(?: run)? (?:test|t|verify|check)|node --test|vitest|jest|(?:\\S*/)?(?:mvnw?|gradlew?)(?:\\.cmd|\\.bat)? (?:.* )?(?:test|verify|check|build|install))(?: .*)?"),
            PART = Pattern.compile("[^*]*(?:[._-](?:test|spec)\\.[a-z]+|Tests?\\.java)|-D(?:it\\.)?test=.*|--tests(?:=.*)?|-t|-g|--grep(?:=.*)?|--test-?[nN]ame-?[pP]attern(?:=.*)?");

    public static boolean isTest(String command) {
        List<List<String>> commands = ShellWords.commands(ShellScript.read(command).line(), false, true), own = ShellWords.commands(Ctx.cfg.verifyCommand(), false, true);
        return !own.isEmpty() && commands.containsAll(own) || commands.stream().anyMatch(Verify::runsTests);
    }

    private static boolean runsTests(List<String> command) {
        int at = 0;
        while (at < command.size() && (command.get(at).matches("time|[A-Za-z_][A-Za-z0-9_]*=.*") || command.get(at).equals("timeout"))) at += command.get(at).equals("timeout") ? 2 : 1;
        List<String> words = command.subList(Math.min(at, command.size()), command.size());
        return TESTS.matcher(String.join(" ", words)).matches() && words.stream().noneMatch(w -> PART.matcher(w).matches());
    }

    /** The hook after a command keeps the code on which the project's own tests ran. Never a proof: only verify writes verify.json. */
    public static void testsRan() {
        noteTested(fingerprint(Glob.matching(sources())));
    }

    private static void noteTested(String code) {
        Store.write(Ctx.work("tests.json"), Store.map("fingerprint", code, "at", Instant.now().toString()));
    }

    /** Whether the tests ran on the code and build files as they are. A line in the docs or the lessons since then changes nothing for them. */
    public static boolean testsCurrent() {
        return Store.read(Ctx.work("tests.json")).get("fingerprint") instanceof String saved && !saved.isEmpty() && saved.equals(fingerprint(Glob.matching(sources())));
    }

    public static boolean current() {
        return matches(last());
    }

    private static boolean matches(Map<String, Object> build) {
        return build.get("fingerprint") instanceof String saved && !saved.isEmpty() && saved.equals(fingerprint());
    }

    // Keep the raw bytes Git holds. A name that is no UTF-8, or that this locale cannot spell
    // (LANG=C), is hashed by git like any other. A name git cannot hash gets a fixed mark, so unchanged files give the same print.
    // Empty where git did not list the files, or gave no answer for one (it ran out of time): no build matches that.
    public static String fingerprint() {
        return fingerprint(name -> true);
    }

    private static String fingerprint(Predicate<String> of) {
        Predicate<String> output = output();
        // Keep Git's skip-worktree flag so one missing path never makes us stat the entire checkout.
        Map<byte[], Boolean> names = new TreeMap<>(Arrays::compareUnsigned);
        int code = list(entry -> listed(names, entry, entry[0], 2, output), "-t", "-s", "-d", "-o", "--exclude-standard");
        if (code == Proc.TOO_MUCH_OUTPUT) {
            // The combined reply may exceed the output limit even when each individual list fits.
            // Without tags every tracked path is a possible sparse gap.
            code = list(entry -> listed(names, entry, 'S', 0, output), "-s");
            if (code == 0) code = list(name -> listed(names, name, '?', 0, output), "-o", "--exclude-standard");
            if (code == 0) code = list(names::remove, "-d");
        }
        if (code != 0) return "";
        var ignored = ignored();
        names.keySet().removeIf(name -> ignored.test(GitQuote.name(name)) || !of.test(GitQuote.name(name)));
        return names.isEmpty() ? Digests.sha256("\n") : hashes(names);
    }

    // Hands over each entry of git ls-files, and returns its exit code.
    private static int list(Consumer<byte[]> entry, String... options) {
        List<String> cmd = new ArrayList<>(List.of("git", "ls-files", "-z"));
        cmd.addAll(List.of(options));
        Proc.Raw files = Proc.raw(Ctx.root, null, 120, cmd.toArray(String[]::new));
        if (files.code() == 0) GitQuote.each(files.out(), entry);
        return files.code();
    }

    // Each is for one scan, as Glob.matching is.
    private static Predicate<String> ignored() {
        List<String> ignore = new ArrayList<>(IGNORE);
        ignore.addAll(Ctx.cfg.list("verify.ignore"));
        return Glob.matching(ignore);
    }

    // Whether a file git does not track is build output: it lies in such a folder, and not inside src/, where a package may be named build.
    private static Predicate<String> output() {
        Predicate<String> folder = Glob.matching(OUTPUT);
        return name -> {
            int src = ("/" + name).indexOf("/src/");
            return folder.test(src < 0 ? name : name.substring(0, Math.max(0, src - 1)));
        };
    }

    /** What a build reads: the code, and the build files and others that paths.ask names. */
    public static List<String> sources() {
        List<String> out = new ArrayList<>(Ctx.cfg.list("paths.code"));
        out.addAll(Ctx.cfg.list("paths.ask"));
        return out;
    }

    /** What a build of the work tree reads that is not in a commit as it is on disk: files that differ from it, and files git does not track. */
    public record NotIn(List<String> changed, List<String> untracked) {}

    /** Throws where git does not say. A file of the commit that was taken out of git only (git rm --cached) counts as changed. */
    public static NotIn notIn(String commit) {
        Predicate<String> read = Glob.matching(sources()).and(ignored().negate());
        Set<String> changed = new LinkedHashSet<>(sdlc.core.Submodules.quiet(Ctx.root,
                () -> Git.namesOrFail("diff", "--name-only", "-z", "--no-renames", "--ignore-submodules=none", commit, "--")));
        List<String> untracked = Git.namesOrFail("ls-files", "-z", "-o", "--exclude-standard");
        return new NotIn(changed.stream().filter(read).toList(), untracked.stream().filter(output().negate().and(read)).filter(f -> !changed.contains(f)).toList());
    }

    private static final byte[] SUBMODULE = "160000 ".getBytes(StandardCharsets.US_ASCII);

    // -t adds a two-byte tag. Untracked names have no stage header. A deletion follows its index entry.
    private static void listed(Map<byte[], Boolean> names, byte[] entry, int tag, int start, Predicate<String> output) {
        if (tag == '?') {
            byte[] name = Arrays.copyOfRange(entry, start, entry.length);
            if (name[name.length - 1] != '/' && !output.test(GitQuote.name(name))) names.put(name, false);
            return;
        }
        int tab = start;
        while (tab < entry.length && entry[tab] != '\t') tab++;
        if (tab < start + SUBMODULE.length || tab == entry.length) return;
        byte[] name = Arrays.copyOfRange(entry, tab + 1, entry.length);
        if (tag == 'R') names.remove(name);
        else if (!Arrays.equals(entry, start, start + SUBMODULE.length, SUBMODULE, 0, SUBMODULE.length)) names.put(name, tag == 'S');
    }

    // Hash all quoted names, then one Git id or marker per name in that same order.
    // A null line is an absent sparse file. Keep its place but never ask Git to open it.
    private static String hashes(Map<byte[], Boolean> files) {
        MessageDigest digest = Digests.sha256();
        List<byte[]> lines = new ArrayList<>(files.size());
        files.forEach((name, sparse) -> {
            byte[] line = GitQuote.line(name);
            digest.update(line);
            digest.update((byte) '\n');
            lines.add(sparse && absent(name) ? null : line);
        });
        byte[] unreadable = "unreadable\n".getBytes(StandardCharsets.US_ASCII);
        int done = 0;
        while (done < lines.size()) {
            if (lines.get(done) == null) {
                digest.update(unreadable);
                done++;
                continue;
            }
            ByteArrayOutputStream in = new ByteArrayOutputStream();
            for (byte[] line : lines.subList(done, lines.size())) {
                if (line == null) continue;
                in.writeBytes(line);
                in.write('\n');
            }
            Proc.Raw r = Proc.raw(Ctx.root, in.toByteArray(), 120, "git", "hash-object", "--stdin-paths");
            byte[] ids = r.out();
            int pos = 0;
            while (done < lines.size()) {
                if (lines.get(done) == null) digest.update(unreadable);
                else if (pos < ids.length) {
                    int start = pos;
                    while (pos < ids.length && ids[pos++] != '\n') { }
                    digest.update(ids, start, pos - start);
                } else break;
                done++;
            }
            if (done == lines.size()) break;
            if (r.code() != 128) return "";
            digest.update(unreadable);
            done++;
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    // Leave links, non-ASCII names and any uncertainty to Git.
    private static boolean absent(byte[] name) {
        for (byte b : name) if (b < 0) return false;
        try {
            return Files.notExists(Ctx.root.resolve(new String(name, StandardCharsets.US_ASCII)), LinkOption.NOFOLLOW_LINKS);
        } catch (java.nio.file.InvalidPathException e) {
            return false;
        }
    }

    // Of the last workTree(): what it holds beside documents, for a pass that only documents came after.
    private static String docless = "";

    // Documents that no test can say anything of: paths.doc, without the guardrail files among them.
    private static Predicate<String> documents() {
        return Glob.matching(Ctx.cfg.list("paths.doc")).and(Glob.matching(Ctx.cfg.list("paths.protected")).negate());
    }

    // Every file of the tree that is no document, by name, mode and content, as one digest; "" where git does not say. Of the tree and
    // not of the index, which lists a file that is only meant to be added and no commit holds.
    public static String withoutDocuments(Map<String, String> env, String tree) {
        Proc p = Proc.runWithEnv(Ctx.root, env, null, 120, "git", "ls-tree", "-r", "-z", "--full-tree", tree);
        if (!p.ok()) return "";
        Predicate<String> document = documents();
        return Digests.sha256(Arrays.stream(p.out().split("\0")).filter(e -> !document.test(e.substring(e.indexOf('\t') + 1))).collect(Collectors.joining("\0")));
    }

    /**
     * The git tree that a commit of everything here would have, ignored files left out: modes and submodules included, the files as
     * git would commit them. Empty where git does not say, or where a build may read what no such commit holds: a file git was told
     * not to look at (assume-unchanged, skip-worktree), a submodule with changes of its own or not checked out.
     */
    public static String workTree() {
        docless = "";
        try {
            // H is a file git looks at; S and lower-case tags are ones it was told not to
            if (Arrays.stream(text("ls-files", "-v", "-z").split("\0")).anyMatch(e -> !e.isEmpty() && !e.startsWith("H "))) return "";
            for (String entry : text("status", "--porcelain=v2", "-z", "--ignore-submodules=none").split("\0")) {
                String[] field = entry.split(" ", 4);
                if (field.length > 3 && field[0].matches("[12u]") && field[2].startsWith("S") && !field[2].endsWith("..")) return "";
            }
            if (Files.exists(Ctx.root.resolve(".gitmodules")) && text("submodule", "status", "--recursive").lines().anyMatch(l -> l.startsWith("-") || l.startsWith("U"))) return "";
            Path index = gitPath("index"), tmp = Files.createTempDirectory("sdlc-tree");
            // a verify that is stopped ends the git it started and takes its folder along
            Thread stopped = new Thread(() -> {
                List<ProcessHandle> started = ProcessHandle.current().descendants().toList();
                started.forEach(ProcessHandle::destroy);
                started.forEach(p -> p.onExit().completeOnTimeout(null, 5, TimeUnit.SECONDS).join());
                started.forEach(ProcessHandle::destroyForcibly);
                sdlc.util.Fs.removeTree(tmp);
            });
            Runtime.getRuntime().addShutdownHook(stopped);
            try {
                removeLeft(tmp);
                if (untracked() > MOST_UNTRACKED) return ""; // writing them into the folder takes seconds
                // the copy keeps the index's time, by which git tells which files it has to read again
                if (Files.exists(index)) Files.copy(index, tmp.resolve("index"), StandardCopyOption.COPY_ATTRIBUTES);
                // new objects go to the folder that is removed here, not into the repository
                Map<String, String> env = Map.of("GIT_INDEX_FILE", tmp.resolve("index").toString(), "GIT_OBJECT_DIRECTORY", Files.createDirectory(tmp.resolve("objects")).toString(),
                        "GIT_ALTERNATE_OBJECT_DIRECTORIES", gitPath("objects").toString());
                if (!Proc.runWithEnv(Ctx.root, env, null, 120, "git", "add", "-A").ok()) return "";
                Proc tree = Proc.runWithEnv(Ctx.root, env, null, 120, "git", "write-tree");
                docless = tree.ok() ? withoutDocuments(env, tree.out().strip()) : "";
                return tree.ok() ? tree.out().strip() : "";
            } finally {
                unhook(stopped);
                sdlc.util.Fs.removeTree(tmp);
            }
        } catch (IOException | RuntimeException e) {
            return "";
        }
    }

    // Once the JVM is shutting down, this thread stays here: it must not go on and start the build.
    private static void unhook(Thread stopped) {
        try {
            Runtime.getRuntime().removeShutdownHook(stopped);
        } catch (IllegalStateException shuttingDown) {
            try {
                stopped.join();
                Thread.currentThread().join();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    // What an earlier verify of this user left behind, where it was killed before it could remove it: a day old, so none at work.
    private static void removeLeft(Path mine) {
        FileTime old = FileTime.from(Instant.now().minus(1, ChronoUnit.DAYS));
        Path temporary = mine.getParent();
        if (temporary == null) return;
        try (DirectoryStream<Path> near = Files.newDirectoryStream(temporary, "sdlc-tree*")) {
            UserPrincipal owner = Files.getOwner(mine);
            for (Path dir : near) {
                try {
                    if (String.valueOf(dir.getFileName()).matches("sdlc-tree[0-9]+") && Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)
                            && Files.getOwner(dir, LinkOption.NOFOLLOW_LINKS).equals(owner) && Files.getLastModifiedTime(dir, LinkOption.NOFOLLOW_LINKS).compareTo(old) < 0) {
                        sdlc.util.Fs.removeTree(dir);
                    }
                } catch (IOException gone) {
                    // removed by another run meanwhile
                }
            }
        } catch (IOException | DirectoryIteratorException e) {
            // the temporary folder cannot be listed: the next verify tries again
        }
    }

    // The bytes of the files git would newly add.
    private static long untracked() throws IOException {
        long bytes = 0;
        for (String name : text("ls-files", "-o", "--exclude-standard", "-z").split("\0")) {
            Path file = Ctx.root.resolve(name);
            if (Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) bytes += Files.size(file);
        }
        return bytes;
    }

    private static Path gitPath(String name) {
        return Ctx.root.resolve(text("rev-parse", "--git-path", name).strip()).toAbsolutePath();
    }

    // what a git command prints; an exception where it fails
    private static String text(String... args) {
        List<String> cmd = new ArrayList<>(List.of("git"));
        cmd.addAll(List.of(args));
        Proc.Raw r = Proc.raw(Ctx.root, null, 120, cmd.toArray(String[]::new));
        if (r.code() != 0) throw new IllegalStateException("git " + args[0] + " failed");
        return new String(r.out(), StandardCharsets.UTF_8);
    }

    public static Map<String, Object> last() {
        return Store.read(Ctx.work("verify.json"));
    }

    // The last build that failed, for the Stop hook only: no gate reads it, and it never stands for a build that passed.
    public static Map<String, Object> lastFailed() {
        return Store.read(Ctx.work("verify-failed.json"));
    }

    private static void failed(String fingerprint, String tree, String tested, int code) {
        Store.write(Ctx.work("verify-failed.json"), Store.map("fingerprint", fingerprint, "tree", tree, "docless", tree.isEmpty() ? "" : docless, "at", Instant.now().toString(), "exit", code));
        // an earlier pass of these files no longer stands: a push must not go through on it, nor a session end on a run of the tests
        if (fingerprint.equals(last().get("fingerprint"))) Store.write(Ctx.work("verify.json"), Store.map());
        if (!tested.isEmpty() && tested.equals(Store.read(Ctx.work("tests.json")).get("fingerprint"))) Store.write(Ctx.work("tests.json"), Store.map());
    }
}
