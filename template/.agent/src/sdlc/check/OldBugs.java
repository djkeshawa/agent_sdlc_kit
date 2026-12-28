package sdlc.check;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.regex.Pattern;

import sdlc.check.JUnitXml.Case;
import sdlc.check.JUnitXml.Status;
import sdlc.check.Runner.FileRun;
import sdlc.core.Ctx;
import sdlc.core.Git;
import sdlc.core.Trusted;
import sdlc.core.UsageException;
import sdlc.util.Fs;
import sdlc.util.Proc;
import sdlc.util.SafeOut;

/**
 * sdlc bugs: takes the project's own past bug fixes back out of today's code, one at a time in a temporary copy, and says which tests notice.
 * A report. It judges no change, feeds no gate and writes nothing to the checkout.
 */
public final class OldBugs {
    private OldBugs() {}

    static final int MAX_COMMITS = 3000, MAX_LINES = 120, MAX_NEAR = 12, MAX_TRIED = 25;
    private static final int MAX_BYTES = 1 << 20;

    private static final Pattern FIX = Pattern.compile("\\b(?:fix(?:e[sd]|ing)?|bug(?:s|fix|fixes)?|hotfix|resolve[sd]?|correct(?:s|ed|ly)?|prevent(?:s|ed)?|crash(?:es|ed)?|regression"
            + "|npe|nullpointerexception|leak(?:s|ed)?|wrong(?:ly)?|broken|avoid(?:s|ed)?)\\b", Pattern.CASE_INSENSITIVE);
    // Fixes of something a test of the program does not see
    private static final Pattern OTHER = Pattern.compile("\\b(?:typos?|spelling|grammar|docs?|documentation|javadocs?|jsdocs?|readme|changelog|comments?|lint(?:er|ing)?|eslint|checkstyle|spotbugs|pmd"
            + "|format(?:ting)?|prettier|whitespace|indentation|imports?|warnings?|ci|build|builds|pom|deps?|dependenc(?:y|ies)|bump|upgrade|release|types?|typings?|typescript|tsc|inference"
            + "|flaky|enhanc\\w*|polish\\w*|tid(?:y|ies|ied|ying)|clean(?:s|ed|ing)?[ -]?up|undeprecat\\w*|benchmarks?|examples?|website|links?|sonar(?:qube)?|deprecat\\w*|refactor\\w*|perf|performance|revert\\w*)\\b", Pattern.CASE_INSENSITIVE);
    // fix(parser): ... says its kind itself. A subject in that form with another kind is no fix.
    private static final Pattern KIND = Pattern.compile("(?i)([a-z]+)(?:\\([^)]*\\))?!?:.*");
    private static final Pattern FIXES_A_TEST = Pattern.compile("(?i).*\\bfix(?:e[sd])?\\s+(?:[\\w-]+\\s+){0,3}tests?\\b.*|.*\\b(?:automated|automatic|auto)\\b.*");
    // Many teams never write the word fix. A small change that came with a test, and names no new thing, is most often one.
    private static final Pattern NEW_THING = Pattern.compile("(?i)(?:\\W*[A-Z]+-\\d+\\W*)?(?:add(?:s|ed)?|support|introduce|implement|allow|enable|optimi[sz]e|simplif\\w*|rename|move|use|replace|remove|drop|clean\\s?up"
            + "|improve|extract|inline|document|clarify|update|switch|convert|migrate|make|build|consolidate|expose|test|pin|strengthen|cache|reduce|speed|merge)\\b.*");
    private static final int SMALL = 40;
    private static final Pattern SOURCE = Pattern.compile(".*\\.(?:java|[cm]?[jt]sx?)");
    private static final Pattern NOT_MAIN = Pattern.compile("(?i)(?:.*/)?(?:src/[a-z]*test[a-z]*|tests?|__tests__|__mocks__|specs?|e2e|fixtures?|node_modules)/.*"
            + "|.*\\.(?:test|spec|bench|stories|config)\\.[cm]?[jt]sx?|.*\\.d\\.[cm]?ts|(?:.*/)?(?:package-info|module-info)\\.java"
            + "|(?:.*/)?(?:gulpfile|gruntfile|rollup\\.[^/]*|\\.?eslint[^/]*)\\.[cm]?js");
    private static final Pattern TEST_SIDE = Pattern.compile("(?i)(?:.*/)?(?:src/[a-z]*test[a-z]*|tests?|__tests__|specs?|e2e)/.*");
    // A file on the side of the tests that holds one, whatever runs it. Data and helpers hold none.
    private static final Pattern HOLDS_TESTS = Pattern.compile("@\\w*Test\\b|\\b(?:describe|context|suite|it|test|specify|should|assert\\w*|expect)\\s*[(.{]|\\bdef test_");
    // Beside the program, but only outside its source folder: src/tools/limit.js is the program's
    private static final Pattern BESIDE = Pattern.compile("(?i)(?:.*/)?(?:docs?|examples?|samples?|demos?|bench(?:mark)?s?|benches|scripts?|tools|website|www|\\.[^/]*)/.*");
    private static final Pattern BUILT = Pattern.compile("(?i)(?:.*/)?(?:build|dist)/.*");
    private static final Pattern SOURCES = Pattern.compile("^(?:.*?/)?(?:src|lib|app)/");
    // Nothing of the program: words, pictures and the lock files, which follow the manifest
    private static final Pattern WORDS = Pattern.compile("(?i).*\\.(?:md|mdx|markdown|txt|adoc|rst|html?|png|jpe?g|gif|svg|ico|lock)|(?:.*/)?(?:package-lock\\.json|npm-shrinkwrap\\.json|pnpm-lock\\.yaml|bun\\.lockb?"
            + "|LICENSE|NOTICE|AUTHORS|CHANGELOG[^/]*|CHANGES[^/]*|[^/]*changes[^/]*\\.xml|CODEOWNERS|\\.[^/]*)");
    // What is installed follows from these, so taking their old text back changes nothing here
    private static final Pattern MANIFEST = Pattern.compile("(?:.*/)?(?:package\\.json|pom\\.xml|build\\.gradle(?:\\.kts)?|gradle\\.properties|[^/]*\\.versions\\.toml)");
    private static final Pattern COMMENT = Pattern.compile("(?://|/\\*|\\*).*|");

    private static final Pattern INSTALLS = Pattern.compile("\\b(?:npm|pnpm|yarn|bun)(?:\\s+-\\S+)*\\s+(?:ci|i|in|install|clean-install|add|update|up|upgrade|remove|rm|uninstall|prune|dedupe|rebuild|link)\\b"
            + "|(?:^|[;&|]\\s*)yarn\\s*(?:$|[;&|])");

    enum Answer { CAUGHT, UNNOTICED, STOPPED, UNCLEAR }

    /** A past commit that reads as a bug fix. main: its program files. more: what else it changed that a test could see, such as settings.
     *  tests: the test files it added or edited, whether or not they are still there. */
    record Fix(String id, String parent, String date, String subject, List<String> main, List<String> more, List<String> tests) {
        String shortId() {
            return Git.shortId(id);
        }
    }

    record Result(Fix fix, Answer answer, String detail, int ran) {}

    /** What a run of the report found: every fix read in the history, those of them that came without a test, and those put back. */
    record Report(int commits, List<Fix> fixes, List<Result> results, String stopped) {
        long count(Answer a) {
            return results.stream().filter(r -> r.answer() == a).count();
        }
    }

    // The commits of the history that read as bug fixes of the program, newest first, or just those named.
    static List<Fix> fixes(List<String> named, int[] read) {
        List<String> cmd = new ArrayList<>(List.of("git", "-c", "core.quotePath=false", "log", "--numstat", "--no-renames", "--no-ext-diff", "--no-textconv",
                "--format=%x01%H%x02%P%x02%cs%x02%s"));
        if (named.isEmpty()) cmd.addAll(List.of("--no-merges", "-n", String.valueOf(MAX_COMMITS), "HEAD", "--"));
        else {
            cmd.add("--no-walk=unsorted");
            for (String n : named) {
                String id = n.startsWith("-") ? "" : Git.commitId(n);
                if (id.isEmpty()) throw new UsageException(SafeOut.oneLine(n) + " is not a commit of this repository");
                cmd.add(id);
            }
            cmd.add("--");
        }
        Proc log = Proc.runWithInput(Ctx.root, null, 120, cmd.toArray(String[]::new));
        if (!log.ok()) throw new UsageException("git log failed: " + SafeOut.oneLine(log.err().strip()));
        List<Fix> out = new ArrayList<>();
        for (String commit : log.out().split("\u0001(?=[0-9a-f]{40,64}\u0002)")) { // a subject may hold any sign
            if (commit.isBlank()) continue;
            read[0]++;
            String[] lines = commit.split("\n"), head = lines[0].split("\u0002", 4);
            if (head[1].isBlank() && named.isEmpty()) continue; // no parent here
            List<String> main = new ArrayList<>(), more = new ArrayList<>(), tests = new ArrayList<>();
            int size = 0;
            for (int i = 1; i < lines.length; i++) {
                String[] f = lines[i].split("\t", 3);
                if (f.length < 3) continue;
                if (testSide(f[2])) {
                    if (!f[0].equals("0")) tests.add(f[2]); // lines that only went from a test are no test that came with it
                }
                else if (SOURCE.matcher(f[2]).matches() && ofProgram(f[2]) && !BUILT.matcher(inSources(f[2])).matches() && !f[0].equals("-")) {
                    main.add(f[2]);
                    size += Integer.parseInt(f[0]) + Integer.parseInt(f[1]);
                } else if (ofProgram(f[2]) && !WORDS.matcher(f[2]).matches()) more.add(f[2]);
            }
            if (named.isEmpty() && (main.isEmpty() || !(size <= MAX_LINES && readsAsFix(head[3]) || size <= SMALL && !tests.isEmpty() && mayBeFix(head[3])))) continue;
            out.add(new Fix(head[0], head[1], head[2], head[3], List.copyOf(main), List.copyOf(more), List.copyOf(tests)));
        }
        return out;
    }

    public static boolean readsAsFix(String subject) {
        return aboutTheProgram(subject) && FIX.matcher(subject).find();
    }

    private static boolean mayBeFix(String subject) {
        return aboutTheProgram(subject) && !NEW_THING.matcher(subject).matches();
    }

    private static boolean aboutTheProgram(String subject) {
        var kind = KIND.matcher(subject);
        if (kind.matches() && List.of("feat", "chore", "docs", "doc", "style", "refactor", "perf", "test", "tests", "build", "ci", "revert").contains(kind.group(1).toLowerCase(Locale.ROOT))) return false;
        return !OTHER.matcher(subject).find() && !FIXES_A_TEST.matcher(subject).matches();
    }

    // The path below the source folder, or the whole path of a file that is in none
    private static String inSources(String path) {
        return SOURCES.matcher(path).replaceFirst("");
    }

    private static boolean ofProgram(String path) {
        String below = inSources(path);
        return !NOT_MAIN.matcher(path).matches() && (!below.equals(path) || !BESIDE.matcher(path).matches());
    }

    private static boolean testSide(String path) {
        return TEST_SIDE.matcher(path).matches() || NodePackages.testSide(path) || NodeScript.named(path);
    }

    // Today's text of each file with the fix taken back out, or why that cannot be done. A three-way merge, as git revert makes it.
    // why[1]: a file of the fix that stays as it is today, where a test could see it.
    static Map<String, String> undone(String tree, Fix fix, String[] why) throws IOException {
        Map<String, String> out = new LinkedHashMap<>();
        boolean code = false;
        if (fix.parent.isBlank()) why[0] = shallow() ? "this clone holds only the newest commits, and not the one before it. `git fetch --unshallow` gets the rest" : "it is the first commit";
        else if (fix.parent.contains(" ")) why[0] = "it is a merge. Name the commit that holds the fix";
        else if (fix.main.isEmpty()) why[0] = "it changes no program file in Java, JavaScript or TypeScript";
        if (why[0] != null) return Map.of();
        List<String> paths = new ArrayList<>(fix.main);
        paths.addAll(fix.more);
        try (var temps = new Scratch.Temps()) {
            Path dir = temps.dir("undo");
            for (String path : paths) {
                boolean main = fix.main.contains(path);
                String now = text(tree, path), fixed = text(fix.id, path), old = text(fix.parent, path);
                if (MANIFEST.matcher(path).matches()) {
                    why[1] = path;
                    continue;
                }
                if (old == null && Trusted.read(fix.parent, path) == null) continue; // a file the fix added: nothing asks for it once the rest is out
                if (old == null || fixed == null || now == null && !main) {
                    if (old == null || !old.equals(now)) why[1] = path;
                    continue;
                }
                if (now == null) {
                    why[0] = "the file it fixed is gone or was moved";
                    return Map.of();
                }
                String back;
                if (now.equals(fixed)) back = old;
                else {
                    Files.writeString(dir.resolve("now"), now);
                    Files.writeString(dir.resolve("fixed"), fixed);
                    Files.writeString(dir.resolve("old"), old);
                    Proc merge = Proc.run(dir, "git", "merge-file", "-p", "-q", "now", "fixed", "old");
                    if (!merge.ok() && !main) {
                        why[1] = path;
                        continue;
                    }
                    if (!merge.ok()) {
                        why[0] = "the code around it has changed since";
                        return Map.of();
                    }
                    back = merge.out();
                }
                if (back.equals(now)) continue;
                code |= main && !sameProgram(now, back) && !(path.matches(".*\\.[cm]?ts") && sameWithoutTypes(now, back));
                out.put(path, back);
            }
        }
        if (out.isEmpty()) why[0] = "nothing of it is left in today's code";
        else if (!code) why[0] = "it changed only comments or types";
        return out.isEmpty() || !code ? Map.of() : out;
    }

    private static boolean shallow() {
        return Proc.run(Ctx.root, "git", "rev-parse", "--is-shallow-repository").out().strip().equals("true");
    }

    private static String text(String tree, String path) {
        String s = Trusted.read(tree, path);
        return s == null || s.length() > MAX_BYTES || s.indexOf('\uFFFD') >= 0 || s.indexOf(0) >= 0 ? null : s;
    }

    // Whether two texts differ in nothing but blank lines and comments.
    public static boolean sameProgram(String a, String b) {
        Function<String, List<String>> code = s -> s.lines().map(OldBugs::withoutNote).filter(l -> !COMMENT.matcher(l).matches()).toList();
        return code.apply(a).equals(code.apply(b));
    }

    // A line without the comment behind its code. A // within quotes stays.
    private static String withoutNote(String line) {
        for (int at = line.indexOf(" //"); at >= 0; at = line.indexOf(" //", at + 1)) {
            String code = line.substring(0, at);
            if ("\"'`".chars().allMatch(q -> code.chars().filter(c -> c == q).count() % 2 == 0)) return code.strip();
        }
        return line.strip();
    }

    // Node 22.13 and newer can take the types out of a TypeScript file. Without it, a change of types alone is not told apart.
    private static boolean sameWithoutTypes(String a, String b) {
        String script = "const{stripTypeScriptTypes:s}=require('module');const x=JSON.parse(require('fs').readFileSync(0,'utf8'));"
                + "const t=c=>s(c).split('\\n').filter(l=>!/^\\s*(\\/\\/|\\/?\\*|$)/.test(l)).join('\\n')"
                + ".replace(/(\"(?:\\\\.|[^\"\\\\\\n])*\"|'(?:\\\\.|[^'\\\\\\n])*'|`(?:\\\\.|[^`\\\\])*`)|\\s+/g,(m,q)=>q||'');process.stdout.write(t(x[0])===t(x[1])?'same':'other')";
        Proc p = Proc.runWithInput(Ctx.root, sdlc.util.Json.write(List.of(a, b)), 20, "node", "--no-warnings", "-e", script);
        return p.ok() && p.out().equals("same");
    }

    // The test files that go with the fix: its own, then those named like a file it changed, then those that mention one.
    private static List<String> near(Fix fix, List<String> all, Function<String, String> text) {
        Set<String> out = new LinkedHashSet<>(fix.tests);
        out.retainAll(new java.util.HashSet<>(all));
        Set<String> names = new LinkedHashSet<>();
        for (String m : fix.main) {
            String base = m.substring(m.lastIndexOf('/') + 1).replaceFirst("\\.[^.]*$", "");
            if (base.equals("index")) base = m.contains("/") ? m.substring(0, m.lastIndexOf('/')).replaceFirst(".*/", "") : "";
            if (base.length() > 2) names.add(base);
        }
        for (String n : names) {
            Pattern like = Pattern.compile("(?i)(?:.*[/._-])?(?:test)?" + Pattern.quote(n) + "(?:tests?|testcase|spec)?(?:[._-](?:test|spec))?\\.\\w+");
            for (String t : all) if (out.size() < MAX_NEAR && like.matcher(t).matches()) out.add(t);
        }
        for (String n : names) {
            Pattern word = Pattern.compile("(?<![\\w$])" + Pattern.quote(n) + "(?![\\w$])");
            for (String t : all) if (out.size() < MAX_NEAR && !out.contains(t) && word.matcher(text.apply(t)).find()) out.add(t);
        }
        return List.copyOf(out);
    }

    /** One copy of today's code with its test files, and what those tests say while no bug is back. */
    private static final class Bench implements AutoCloseable {
        final String tree;
        final Scratch copy;
        final Function<String, Runner> owner;
        final List<String> all, tests = new ArrayList<>();
        final Map<String, FileRun> clean = new java.util.HashMap<>();
        final Map<String, String> texts = new java.util.HashMap<>();
        final int full;
        final long deadline;
        final String build;
        private final Thread hook;
        private final CountDownLatch closed = new CountDownLatch(1);
        private final Map<Path, java.nio.file.attribute.FileTime> first;
        private volatile Scratch made;
        private volatile boolean stopping;
        private volatile boolean used;

        // full: the seconds after which a single run hangs
        Bench(List<Runner> runners, int seconds, int full, String build) throws IOException {
            this.full = full;
            this.build = build;
            deadline = System.nanoTime() + seconds * 1_000_000_000L;
            // Ctrl-C ends this program and not what it started. The program goes on until it has put its copies away: nobody writes to them any more then.
            hook = new Thread(() -> {
                stopping = true;
                try {
                    for (int i = 0; i < 50; i++) {
                        ProcessHandle.current().descendants().forEach(ProcessHandle::destroyForcibly);
                        if (closed.await(100, TimeUnit.MILLISECONDS)) return;
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                if (made != null) Fs.removeTree(made.dir);
                Scratch.Temps.OPEN.forEach(Fs::removeTree);
            });
            Runtime.getRuntime().addShutdownHook(hook);
            try {
                goOn();
                tree = Change.of("HEAD").head;
                copy = made = Scratch.of(tree, "old-bugs");
                owner = Runners.owner(runners, copy.dir);
                all = Git.namesOrFail("ls-tree", "-r", "--name-only", "-z", tree);
                for (String f : all) if (SOURCE.matcher(f).matches() && testSide(f) && owner.apply(f) != null) tests.add(f);
                Set<String> folders = new LinkedHashSet<>();
                for (String f : all) if (NodePackages.isManifest(f)) folders.addAll(NodePackages.folders(BuildTrees.folder(f)));
                PackageCopy.make(copy.dir, folders, this::goOn);
                first = copy.entries();
                // Under `npm run` the programs of the project's packages come first on the PATH, and each may write into its own package
                Proc.ENV.put("PATH", String.valueOf(System.getenv("PATH")).replaceAll(Pattern.quote(Ctx.root.toString()) + "((?:[\\\\/][^;:]*)?[\\\\/]node_modules[\\\\/]\\.bin)",
                        java.util.regex.Matcher.quoteReplacement(copy.dir.toString()) + "$1"));
            } catch (IOException | RuntimeException e) {
                if (made != null) made.close();
                over();
                throw e;
            }
        }

        // What a run says that somebody stopped is no answer
        void goOn() {
            if (stopping) throw new UsageException("Stopped.");
        }

        String text(String path) {
            return texts.computeIfAbsent(path, p -> {
                try {
                    return Files.size(copy.dir.resolve(p)) > MAX_BYTES ? "" : Files.readString(copy.dir.resolve(p));
                } catch (IOException | java.io.UncheckedIOException e) {
                    return "";
                }
            });
        }

        int left() {
            return (int) Math.max(1, (deadline - System.nanoTime()) / 1_000_000_000L);
        }

        // No single run may use up the time of the others
        int bound() {
            return Math.min(left(), full);
        }

        // The tests of the projects (the folders of the nearest build file) whose files the fix changed
        List<String> suite(Fix fix) {
            Set<String> homes = new LinkedHashSet<>();
            for (String m : fix.main) homes.add(home(m));
            return tests.stream().filter(t -> homes.contains(home(t))).toList();
        }

        private final Map<String, String> homes = new java.util.HashMap<>();

        private String home(String path) {
            return homes.computeIfAbsent(BuildTrees.folder(path), d -> String.valueOf(Runners.nearest(copy.dir, path,
                    dir -> Runners.mavenBuild(dir) || Runners.gradleBuild(dir) || Files.isRegularFile(dir.resolve("package.json"), LinkOption.NOFOLLOW_LINKS))));
        }

        // What these files say of the code with these texts put back into it (none: today's code). Each run begins in a clean copy,
        // since a test or a build may have left there what it made of the other code.
        Map<String, FileRun> run(Collection<String> files, Map<String, String> back) throws IOException {
            fresh(); // who runs a file is read there too
            Map<String, FileRun> out = new LinkedHashMap<>();
            for (var e : Runners.group(files, owner::apply, f -> {}).entrySet()) {
                Map<String, FileRun> all = once(e.getKey(), e.getValue(), back);
                int[] runs = {24};
                out.putAll(e.getKey() instanceof NodeScript.Mocha ? apart(e.getKey(), e.getValue(), back, all, runs) : all);
            }
            return out;
        }

        private Map<String, FileRun> once(Runner runner, List<String> group, Map<String, String> back) throws IOException {
            goOn();
            fresh();
            used = true;
            for (var f : back.entrySet()) Files.writeString(ReviewPlan.inside(copy.dir, f.getKey(), "source"), f.getValue(), StandardCharsets.UTF_8);
            String problem = build();
            Map<String, FileRun> out = new LinkedHashMap<>();
            if (problem != null) for (String f : group) out.put(f, FileRun.broken(problem));
            else out.putAll(runner.run(copy.dir, group, bound()));
            goOn();
            return out;
        }

        // Mocha loads every file into one process, so one file that does not load hides all others. Halves find it.
        private Map<String, FileRun> apart(Runner runner, List<String> group, Map<String, String> back, Map<String, FileRun> all, int[] runs) throws IOException {
            if (group.size() < 2 || runs[0] < 2 || left() < 10 || !group.stream().allMatch(f -> all.get(f) != null && all.get(f).broken())
                    || String.valueOf(all.get(group.get(0)).problem()).startsWith(BUILD_FAILED)) return all;
            Map<String, FileRun> out = new LinkedHashMap<>();
            for (List<String> half : List.of(group.subList(0, group.size() / 2), group.subList(group.size() / 2, group.size()))) {
                runs[0]--;
                out.putAll(apart(runner, half, back, once(runner, half, back), runs));
            }
            return out;
        }

        // The person's own build command, for tests that run on built files. It runs in the copy, never in the checkout.
        private String build() {
            if (build == null) return null;
            Proc p = Proc.WINDOWS ? Proc.runBuild(copy.dir, Map.of(), bound(), null, null, "cmd", "/d", "/s", "/c", build)
                    : Proc.runBuild(copy.dir, Map.of(), bound(), null, null, "sh", "-c", build);
            if (p.code() == 124) throw new TimeUp();
            return p.ok() ? null : BUILD_FAILED + " with exit " + p.code() + ": " + safe(p.err().strip().lines().reduce((a, b) -> b).orElse(""), 200);
        }

        void learn(Collection<String> files) throws IOException {
            List<String> unknown = files.stream().filter(f -> !clean.containsKey(f)).distinct().toList();
            if (unknown.isEmpty()) return;
            clean.putAll(run(unknown, Map.of()));
        }

        boolean green(String file) {
            FileRun r = clean.get(file);
            return r != null && r.problem() == null && r.cases().stream().anyMatch(c -> c.status() == Status.PASSED);
        }

        boolean skips(String file) {
            FileRun r = clean.get(file);
            return r != null && r.cases().stream().anyMatch(c -> c.status() == Status.SKIPPED);
        }

        boolean late(String file) {
            FileRun r = clean.get(file);
            return r != null && r.timedOut() > 0;
        }

        // How many of its tests fail on today's code already. Those cannot notice anything.
        long red(String file) {
            FileRun r = clean.get(file);
            return r == null ? 0 : r.cases().stream().filter(Case::failed).count();
        }

        boolean dead(String file) {
            FileRun r = clean.get(file);
            return r != null && r.problem() != null && !r.problem().startsWith("gave no result");
        }

        String problem(String file) {
            FileRun r = clean.get(file);
            if (r == null || r.problem() == null) return "";
            if (r.problem().startsWith("gave no result")) return ": the project's test settings leave it out";
            return ": " + safe(r.problem(), 160);
        }

        @Override public void close() {
            copy.close();
            over();
        }

        // The copy as it was before anything ran in it, but for the packages
        private void fresh() throws IOException {
            if (used) copy.clean(tree, first);
            used = false;
        }

        private void over() {
            Proc.ENV.remove("PATH");
            closed.countDown();
            try {
                Runtime.getRuntime().removeShutdownHook(hook);
            } catch (IllegalStateException e) {
                // the program ends already, and the hook knows
            }
        }
    }

    // The build command did not end in its time. What it would have built, and whether it would, nobody knows.
    private static final class TimeUp extends RuntimeException {
        private static final long serialVersionUID = 1L;

        TimeUp() {
            super("The time was up while the build command ran. Use --minutes for more.");
        }
    }

    private record Seen(List<String> failing, List<String> files, int ran, int broken, int gone, String why) {}

    // The tests that pass on today's code and fail with the bug back, or no longer get to run because of it.
    private static Seen compare(Map<String, FileRun> clean, Collection<String> files, Map<String, FileRun> now) {
        List<String> failing = new ArrayList<>();
        Set<String> in = new LinkedHashSet<>();
        int ran = 0, broken = 0, gone = 0;
        String why = null;
        for (String f : files) {
            FileRun was = clean.get(f), after = now.get(f);
            if (was == null || was.problem() != null) continue;
            if (after != null && after.timedOut() > 0) {
                if (in.add(f)) failing.add(Fs.name(Path.of(f)) + ", which does not end within " + after.timedOut() + " s with it back");
                continue;
            }
            String problem = after == null ? "no result" : after.problem() != null ? after.problem() : after.unloaded();
            if (problem != null) {
                if (why == null) why = problem;
                if (f.endsWith(".java") && after != null && !after.broken()) gone++;
                else if (f.endsWith(".java") || problem.startsWith(BUILD_FAILED)) broken++;
                else if (in.add(f)) failing.add(Fs.name(Path.of(f)) + ", which no longer runs (" + safe(problem, 140) + ")");
                continue;
            }
            Set<String> failed = new LinkedHashSet<>();
            for (Case c : was.cases()) if (c.failed()) failed.add(c.key());
            int missing = 0;
            for (Case c : was.cases()) {
                if (c.status() != Status.PASSED) continue;
                List<Case> same = after.report().named(c.key());
                if (same.stream().anyMatch(Case::failed)) {
                    failed.add(c.key());
                    failing.add(shown(f, c));
                    in.add(f);
                } else if (same.stream().allMatch(x -> x.status() == Status.SKIPPED)) missing++; // also where it is not named at all
                else ran++;
            }
            // Failures under a name of their own: a hook that throws, a test named after a value
            List<Case> fresh = after.cases().stream().filter(c -> c.failed() && !failed.contains(c.key())).toList();
            if (!fresh.isEmpty() && in.add(f)) failing.add(shown(f, fresh.get(0)));
            else if (fresh.isEmpty()) gone += missing;
        }
        return new Seen(failing, List.copyOf(in), ran, broken, gone, why);
    }

    // Text of the project for a message: a line that seems to hold a password or a token is masked, and only then is the text cut
    static String safe(String text, int max) {
        return Check.brief(text.lines().map(l -> DiffRules.said(l) ? SecretForms.masked(l) : Integrity.shown("a.properties", l)).collect(java.util.stream.Collectors.joining(" ")), max);
    }

    private static final String BUILD_FAILED = "the build command failed";

    private static String shown(String file, Case c) {
        return file.substring(file.lastIndexOf('/') + 1) + " > " + safe(c.name(), 110);
    }

    static Report study(List<String> named, int max, int seconds, int full, String build, List<Runner> runners, PrintStream out) {
        if (named.isEmpty() && Git.commitId("HEAD").isEmpty()) throw new UsageException("This repository has no commit yet. The question is about its past bug fixes.");
        int[] read = {0};
        List<Fix> fixes = fixes(named, read);
        if (named.isEmpty()) said(out, read[0], fixes);
        if (named.isEmpty() && shallow()) out.println("This clone holds only the newest commits. `git fetch --unshallow` gets the rest.");
        List<Result> results = new ArrayList<>();
        if (fixes.isEmpty()) return new Report(read[0], fixes, results, null);
        try (Bench bench = new Bench(runners, seconds, full, build)) {
            if (bench.tests.isEmpty()) return new Report(read[0], fixes, results, "I found no test file that I can run. I run Maven, Gradle, Jest, Vitest, Mocha and node:test, and a test file too broken to tell which of them it is for does not count.");
            // Take the fixes that can still be taken out, newest first, then learn what their tests say today in one go
            Map<Fix, Map<String, String>> undo = new LinkedHashMap<>();
            Map<Fix, String> stays = new java.util.HashMap<>();
            Map<String, Integer> left = new TreeMap<>();
            for (Fix fix : fixes) {
                if (undo.size() >= max || results.size() >= MAX_TRIED && named.isEmpty()) break;
                bench.goOn();
                String[] why = {null, null};
                Map<String, String> back = undone(bench.tree, fix, why);
                if (why[1] != null) stays.put(fix, why[1]);
                if (!back.isEmpty()) undo.put(fix, back);
                else if (named.isEmpty()) left.merge(why[0], 1, Integer::sum);
                else {
                    Result r = new Result(fix, Answer.UNCLEAR, "It cannot be taken out: " + why[0] + ".", 0);
                    results.add(r);
                    say(out, r);
                }
            }
            if (undo.isEmpty()) return new Report(read[0], fixes, results, named.isEmpty() ? "None of these fixes can be taken out of today's code cleanly." : null);
            Map<Fix, List<String>> near = new LinkedHashMap<>();
            undo.keySet().forEach(f -> near.put(f, near(f, bench.tests, bench::text)));
            List<String> first = near.entrySet().stream().flatMap(e -> {
                List<String> own = e.getValue().stream().filter(e.getKey().tests::contains).toList();
                return (own.isEmpty() ? e.getValue() : own).stream();
            }).distinct().toList();
            out.println((undo.size() == 1 ? "Taking one out again" : "Taking " + undo.size() + " out again, one at a time") + ", in a copy of your project as it is now. " + count(bench.tests.size(), "test file is", "test files are") + " there to notice.");
            left.forEach((reason, n) -> out.println("  " + n + " left out: " + reason));
            out.println();
            // A build of Java costs more than its tests, so one build tells what they all say today. Elsewhere the first answer comes sooner without.
            boolean java = first.stream().anyMatch(f -> f.endsWith(".java"));
            try {
                bench.learn(java || build != null ? first : first.stream().limit(1).toList());
            } catch (TimeUp e) {
                return new Report(read[0], fixes, results, e.getMessage());
            }
            List<String> known = first.stream().filter(bench.clean::containsKey).toList();
            if (!known.isEmpty() && known.stream().allMatch(bench::late) && java) return new Report(read[0], fixes, results, "Your tests need more time than there is. Use --minutes for more.");
            if (!known.isEmpty() && known.stream().allMatch(f -> bench.clean.get(f).problem() != null) && (java || build != null || missing(bench, known.get(0)))) {
                return new Report(read[0], fixes, results, "The project's own tests do not run here yet" + bench.problem(known.get(0)));
            }
            for (var e : undo.entrySet()) {
                Result r;
                try {
                    r = System.nanoTime() > bench.deadline ? new Result(e.getKey(), Answer.UNCLEAR, "The time was up before its turn. Use --minutes for more.", 0)
                            : judge(bench, e.getKey(), e.getValue(), stays.get(e.getKey()), near.get(e.getKey()));
                } catch (TimeUp up) {
                    r = new Result(e.getKey(), Answer.UNCLEAR, up.getMessage(), 0);
                }
                results.add(r);
                say(out, r);
            }
        } catch (IOException e) {
            throw new UsageException("cannot prepare a copy of the code: " + e.getMessage());
        }
        return new Report(read[0], fixes, results, null);
    }

    private static boolean missing(Bench bench, String file) {
        return String.valueOf(bench.clean.get(file).problem()).contains("installed");
    }

    private static Result judge(Bench bench, Fix fix, Map<String, String> back, String stays, List<String> near) throws IOException {
        List<String> own = near.stream().filter(fix.tests::contains).toList(), beside = near.stream().filter(f -> !own.contains(f)).toList();
        List<String> suite = bench.suite(fix).stream().filter(f -> !near.contains(f)).toList();
        List<String> others = bench.tests.stream().filter(f -> !near.contains(f) && !suite.contains(f)).toList();
        int ran = 0, broken = 0, gone = 0;
        long dead = 0, asked = 0;
        String why = null, unasked = null, flaky = null;
        // A test in words or data alone counts where nothing else came with the fix: something else would have to run it
        boolean alone = fix.tests.stream().allMatch(t -> t.matches(".*\\.(?:feature|json)"));
        String unrun = fix.tests.stream().filter(t -> !bench.tests.contains(t) && (alone || holdsTests(fix, t))).findFirst().map(t -> t + ", which came with it, "
                + (bench.all.contains(t) ? "is no test that I can run" : "is gone or was moved")).orElse(null);
        // Its own tests first, then those near it, then the rest of its project, then the other projects of the repository:
        // no test may be left out before saying that none notices.
        for (List<String> ask : List.of(own, beside, suite, others)) {
            if (ask.isEmpty()) continue;
            if (bench.left() < 10) return late(fix, near, ask, ran);
            bench.learn(ask);
            if (ask.stream().anyMatch(bench::late) && (ask == suite || ask == others || ask.stream().noneMatch(bench::green))) return late(fix, near, ask, ran);
            if (ask == own) for (String f : own) {
                if (!bench.green(f)) return new Result(fix, Answer.UNCLEAR, "The test that came with it, " + f + ", " + (bench.skips(f) && bench.red(f) == 0 ? "was skipped here today" : "does not pass here today" + bench.problem(f)) + ".", 0);
            }
            List<String> green = ask.stream().filter(bench::green).toList();
            List<String> still = ask.stream().filter(bench::dead).toList();
            asked += ask.size();
            dead += still.size();
            // One file that nobody can ask is a note. Where it is near the fix, or one of many, it may be the one that notices.
            if (unasked == null && !still.isEmpty() && (ask == beside || dead * 10 > asked)) {
                unasked = (still.size() == 1 ? still.get(0) + " does" : still.get(0) + " and " + (still.size() - 1) + " more do") + " not run here today" + bench.problem(still.get(0));
            }
            if (green.isEmpty()) continue;
            Seen seen = compare(bench.clean, green, bench.run(green, back));
            // A failure counts where the same test passes once more with the fix and fails once more without it
            if (!seen.failing.isEmpty()) {
                Map<String, FileRun> again = bench.run(seen.files, Map.of());
                Map<String, FileRun> more = bench.run(seen.files, back);
                Seen second = compare(again, seen.files, more);
                // What met the end of the report's own time says nothing. Near the end a run gets less time than a hang takes to show.
                if (System.nanoTime() > bench.deadline || again.values().stream().anyMatch(r -> r.timedOut() > 0)
                        || more.values().stream().anyMatch(r -> r.timedOut() > 0 && r.timedOut() < bench.full)) return late(fix, near, seen.files, ran);
                if (!second.failing.isEmpty()) return caught(fix, second);
                if (flaky == null) flaky = seen.failing.get(0) + " fails now and then";
            }
            ran += seen.ran;
            broken += seen.broken;
            gone += seen.gone;
            if (why == null) why = seen.why;
            if (seen.ran == 0 && seen.broken > 0) break;
        }
        if (broken > 0) return new Result(fix, ran == 0 ? Answer.STOPPED : Answer.UNCLEAR, (ran == 0 ? "The project does not build with it back (" : "Some test files do not run with it back (")
                + safe(String.valueOf(why), 140) + ").", ran);
        if (ran == 0) return new Result(fix, Answer.UNCLEAR, "No passing test to ask" + (flaky != null ? ": " + flaky : unrun != null ? ": " + unrun : bench.tests.stream().map(bench::problem).filter(p -> !p.isEmpty()).findFirst().orElse("")) + ".", 0);
        // Nobody noticed. Say so only where everybody was asked and all of the fix was out.
        String skipped = own.stream().filter(bench::skips).findFirst().orElse(null);
        String doubt = flaky != null ? flaky : skipped != null ? "a test in " + skipped + ", which came with it, was skipped here" : unrun != null ? unrun : gone > 0 ? count(gone, "test that passes", "tests that pass") + " today did not run with it back" + (why == null ? "" : ": " + safe(why, 140))
                : own.stream().anyMatch(f -> bench.red(f) > 0) ? "a test in " + own.stream().filter(f -> bench.red(f) > 0).findFirst().orElse("") + ", which came with it, fails here today already"
                : unasked != null ? unasked : stays != null ? "only a part of it could be taken out: " + stays + " stays as it is today" : null;
        String passed = (ran == 1 ? "The 1 test still passes" : "All " + String.format(Locale.ROOT, "%,d", ran) + " tests still pass") + " without it";
        if (doubt != null) return new Result(fix, Answer.UNCLEAR, passed + ", but " + doubt + ".", ran);
        return new Result(fix, Answer.UNNOTICED, passed + (dead == 0 ? "" : " (" + count(dead, "test file does", "test files do") + " not run here)") + ". It is in " + where(fix, back) + "."
                + (FIX.matcher(fix.subject).find() ? "" : " Its message does not call it a fix."), ran);
    }

    private static boolean holdsTests(Fix fix, String path) {
        String text = path.matches(".*\\.(?:java|kts?|groovy|scala|py|rb|go|rs|cs|[cm]?[jt]sx?|vue|coffee)") ? Trusted.read(fix.id, path) : null;
        return text != null && !NodeScript.helper(path, text) && HOLDS_TESTS.matcher(text).find();
    }

    private static String count(long n, String one, String many) {
        return n + " " + (n == 1 ? one : many);
    }

    private static Result late(Fix fix, List<String> near, List<String> rest, int ran) {
        return new Result(fix, Answer.UNCLEAR, (ran == 0 ? "" : count(ran, "test does", "tests do") + " not notice. ") + rest.get(0) + (rest.size() == 1 ? " needs" : " and " + (rest.size() - 1) + " more test files need")
                + " more time than there is. Use --minutes for more.", ran);
    }

    private static Result caught(Fix fix, Seen seen) {
        int more = seen.failing.size() - 1;
        return new Result(fix, Answer.CAUGHT, seen.failing.get(0) + (more == 0 ? "" : " and " + more + " more"), seen.ran);
    }

    // The first file and line where today's code and the code with the bug differ.
    private static String where(Fix fix, Map<String, String> back) {
        String file = back.keySet().iterator().next();
        List<String> now = String.valueOf(Trusted.read(fix.id, file)).lines().toList(), then = String.valueOf(Trusted.read(fix.parent, file)).lines().toList();
        Set<String> before = new java.util.HashSet<>(then.stream().map(String::strip).toList());
        String line = now.stream().map(String::strip).filter(l -> l.length() > 3 && !before.contains(l) && !COMMENT.matcher(l).matches()).findFirst().orElse("");
        return file + (back.size() > 1 ? " and " + (back.size() - 1) + " more" : "") + (line.isEmpty() ? "" : ", near `" + safe(line, 80) + "`");
    }

    private static void said(PrintStream out, int commits, List<Fix> fixes) {
        long bare = fixes.stream().filter(f -> f.tests.isEmpty()).count();
        out.println("Read " + String.format(Locale.ROOT, "%,d", commits) + (commits == 1 ? " commit. " : " commits. ") + (fixes.isEmpty() ? "None looks like a small bug fix in Java, JavaScript or TypeScript."
                : fixes.size() + (fixes.size() == 1 ? " looks" : " look") + " like a small bug fix, and " + (bare == 0 ? fixes.size() == 1 ? "it" : "each one" : bare == fixes.size() ? "none" : (fixes.size() - bare) + " of them")
                + " came with a test."));
    }

    private static void say(PrintStream out, Result r) {
        String word = switch (r.answer) {
            case CAUGHT -> "CAUGHT   ";
            case UNNOTICED -> "UNNOTICED";
            case STOPPED -> "NO BUILD ";
            case UNCLEAR -> "UNCLEAR  ";
        };
        out.println(word + "  " + r.fix.shortId() + "  " + r.fix.date + "  " + SafeOut.oneLine(safe(r.fix.subject, 90)));
        out.println("           " + (r.answer == Answer.CAUGHT ? "by " : "") + words(r.detail));
    }

    // Names of files stand in these sentences too, and one of them may hold a token or a password
    private static String words(String text) {
        return SafeOut.oneLine(java.util.Arrays.stream(text.split(" ")).map(w -> DiffRules.login(w) || hides(w.replaceFirst("(?:\\.[a-z]+)+[.,:]*$", "")) ? "(masked)" : w)
                .collect(java.util.stream.Collectors.joining(" ")));
    }

    private static boolean hides(String name) {
        String last = name.substring(name.lastIndexOf('/') + 1);
        return last.contains("=") && !safe(last, last.length()).equals(last);
    }

    // Tests that ask for a file of the project which is not there most often run on built files.
    private static final Pattern NOT_BUILT = Pattern.compile("(?:Cannot find module|Failed to resolve import|Failed to load url|ENOENT)[^'\"]*['\"]?(?:\\.\\.?/|.*/(?:dist|build|lib)/).*", Pattern.DOTALL);

    private static void hint(PrintStream out, Report r) {
        String said = r.stopped() == null ? "" : r.stopped();
        if (!NOT_BUILT.matcher(said).find() && r.results().stream().noneMatch(x -> x.answer() == Answer.UNCLEAR && NOT_BUILT.matcher(x.detail()).find())) return;
        String script = "";
        try {
            script = sdlc.util.Json.str(sdlc.util.Json.at(sdlc.util.Json.parseStrict(Files.readString(Ctx.root.resolve("package.json"))), "scripts"), "build");
        } catch (IOException | IllegalArgumentException | java.io.UncheckedIOException e) {
            // no scripts to name
        }
        out.println();
        out.println("Some of your tests run on built files. Try again with --build \"" + (script.isEmpty() ? "your build command" : "npm run build") + "\". It runs in the copy.");
    }

    // The last lines: what it comes to, and the one thing to do about it. 0 only where every fix is noticed.
    static int conclude(PrintStream out, Report r, String command) {
        int code = result(out, r, command);
        hint(out, r);
        return code;
    }

    private static int result(PrintStream out, Report r, String command) {
        long caught = r.count(Answer.CAUGHT), unnoticed = r.count(Answer.UNNOTICED), open = r.results().size() - caught - unnoticed;
        out.println();
        if (r.stopped() != null) out.println(words(r.stopped()));
        if (caught + unnoticed == 0) {
            if (r.stopped() == null) out.println((r.fixes().isEmpty() ? "No answer: there is no fix of Java, JavaScript or TypeScript code to ask about." : "No answer: none of these fixes could be taken out and tested here.")
                    + " Other languages, such as Python, I cannot judge.");
            return 2;
        }
        List<String> parts = new ArrayList<>();
        if (caught > 0) parts.add(caught + " noticed");
        if (unnoticed > 0) parts.add(unnoticed + " not noticed");
        if (open > 0) parts.add(open + " without an answer");
        out.println("RESULT  " + (r.results().size() == 1 ? "1 past fix: " : r.results().size() + " past fixes: ") + String.join(", ", parts) + "."
                + (unnoticed > 0 ? " Look at " + (unnoticed == 1 ? "the one that is" : "those that are") + " not noticed." : open == 0 ? " Your tests pass today and fail when " + (caught == 1 ? "it" : "one") + " is taken out." : ""));
        r.results().stream().filter(x -> x.answer() == Answer.UNNOTICED).findFirst().ifPresent(x -> {
            out.println();
            out.println("UNNOTICED is a question, not a verdict: was it a bug at all? Some commits are called a fix and only tidy the code.");
            out.println("If it was one, it could come back and no test would tell you. Your coding agent can look into it:");
            out.println("  Read `git show " + x.fix().shortId() + "`. If it fixed nothing that a user or caller could notice, say so and change nothing.");
            out.println("  Otherwise write one test that fails when that fix is taken out and passes today. Change no other file.");
            out.println("  Prove it with `" + command + " bugs " + x.fix().shortId() + "`: it must say CAUGHT.");
        });
        return unnoticed > 0 ? 1 : open > 0 ? 2 : 0;
    }

    // For the self tests: a file of the tree with the fix taken out, or why it stays in.
    public static String without(String tree, String commit, String file) throws IOException {
        List<Fix> named = fixes(List.of(commit), new int[1]);
        String[] why = {null, null};
        Map<String, String> back = undone(tree, named.get(0), why);
        return back.isEmpty() ? why[0] : back.get(file);
    }

    // For the self tests: the commits of the history taken for a fix, as their subjects.
    public static List<String> found() {
        return fixes(List.of(), new int[1]).stream().map(Fix::subject).toList();
    }

    // For the self tests: who runs a file, and with which words of the project's own script.
    public static String runner(Path checkout, String file) {
        Runner r = Runners.owner(Runners.local(), checkout).apply(file);
        return r == null ? "none" : r instanceof NodeScript n ? n.name() + " " + n.words(checkout) : r.name();
    }

    // For the self tests: the whole report of the folder they set up, with the exit code as its last line.
    public static String report(List<String> named, String build) {
        return report(named, build, 300, 100);
    }

    public static String report(List<String> named, String build, int seconds, int full) {
        var text = new java.io.ByteArrayOutputStream();
        PrintStream out = new PrintStream(text, true, StandardCharsets.UTF_8);
        out.println("exit " + conclude(out, study(named, 5, seconds, full, build, Runners.local(), out), "sdlc"));
        return text.toString(StandardCharsets.UTF_8);
    }

    /** bugs [COMMIT...] [--max N] [--minutes N] [--build COMMAND] */
    public static int run(List<String> named, Map<String, String> opt, String command) {
        if (opt.get("build") != null && INSTALLS.matcher(opt.get("build")).find()) {
            throw new UsageException("Leave the install out of --build. The copy uses the packages installed in your project, and an install could change those.");
        }
        if (Trusted.inCi()) throw new UsageException("Run sdlc bugs in a checkout of your own. It is no check of a pull request.");
        PrintStream out = SafeOut.stream(System.out);
        int minutes = Check.number(opt, "minutes", 5);
        Report r = study(named, Check.number(opt, "max", named.isEmpty() ? 5 : named.size()), minutes * 60, Math.max(60, minutes * 20), opt.get("build"), Runners.local(), out);
        return conclude(out, r, command);
    }
}
