package sdlc.check;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import sdlc.core.Ctx;
import sdlc.util.Proc;

public final class Runners {
    private Runners() {}

    public static String reactorRootOf(java.nio.file.Path checkout, String module) {
        return Maven.reactorRoot(checkout, module);
    }

    public static String mavenRun(Path checkout, String file) {
        return said(new Maven().run(checkout, List.of(file), 120).get(file));
    }

    public static String mavenHeirs(Path checkout, String file, Set<String> apart) {
        return heirs(Maven.heirs(checkout, file, apart));
    }

    // Whether the build of a module runs the classes Surefire runs by default: "default", or why not. From Maven's effective model, or from a checkout
    // (only where .mvn or the environment says so already: Maven is not started), with env as the environment.
    public static String mavenChosen(String effectivePom) {
        String why = Maven.chosen(effectivePom, null);
        return why == null ? "default" : why;
    }

    public static String mavenMoves(String plain, String asked, String again) {
        String why = Maven.moves(plain, asked, again);
        return why == null ? "same" : why;
    }

    public static String mavenChooses(Path checkout, String module, java.util.function.UnaryOperator<String> env) {
        java.util.function.UnaryOperator<String> was = Maven.getenv;
        Maven.getenv = env;
        try {
            String why = Maven.chooses(checkout, module, "", 120);
            return why == null ? "default" : why;
        } finally {
            Maven.getenv = was;
        }
    }

    public static String filterArg(String text) {
        return Maven.filterArg(text);
    }

    public static String mavenAbstracts(Path checkout, String file) {
        boolean maybe = new Maven().mayBeAbstract(checkout, file);
        return (maybe ? "maybe; " : "no; ") + heirs(new Maven().abstracts(checkout, List.of(file), Set.of(), 120).get(file));
    }

    // The caps of the hashing of compiled tests, lowered by the self tests.
    public static void hashCaps(int files, long bytes) {
        Maven.maxFiles = files;
        Maven.maxBytes = bytes;
    }

    private static String heirs(Runner.Heirs h) {
        if (h == null) return "concrete";
        if (h == Runner.Heirs.CONCRETE) return "concrete";
        if (h.why() != null) return "why: " + h.why();
        if (h.files().isEmpty()) return "apart";
        return (h.notes().isEmpty() ? "" : "notes " + h.notes() + "; ") + (h.unjudged() == null ? "" : "unjudged " + h.unjudged() + "; ") + String.join("; ", h.files().entrySet().stream().map(e -> e.getKey() + " " + e.getValue().suite() + " " + e.getValue().chain()
                + (e.getValue().methods().values().stream().allMatch(Set::isEmpty) ? "" : " " + new java.util.TreeMap<>(e.getValue().methods()))).toList());
    }

    // The file a class file's SourceFile attribute names, "none" where it has none, or why it is refused.
    public static String sourceFile(byte[] bytes) {
        try {
            String s = ClassFile.read(bytes).sourceFile();
            return s == null ? "none" : s;
        } catch (IOException e) {
            return "refused: " + e.getMessage();
        }
    }

    // The hashing of a folder of compiled tests under a budget: why it stopped, or "hashed N".
    public static String hashing(Path checkout, Path dir, Proc.Budget budget) {
        Maven.Hashed h = Proc.within(budget, () -> Maven.hashes(checkout, dir));
        return h.why() != null ? h.why() : "hashed " + h.hashes().size();
    }

    // The files that extend an abstract file under a budget (the walk of the sources looks at its clock).
    public static String mavenHeirs(Path checkout, String file, Proc.Budget budget) {
        return Proc.within(budget, () -> heirs(Maven.heirs(checkout, file, Set.of())));
    }

    public static String classFile(byte[] bytes) {
        try {
            ClassFile c = ClassFile.read(bytes);
            return c.name() + " < " + c.superName() + (c.isAbstract() ? " abstract" : "") + (c.isInterface() ? " interface" : "") + (c.methods().isEmpty() ? "" : " " + c.methods());
        } catch (IOException e) {
            return "refused: " + e.getMessage();
        }
    }

    public static String vitestReport(Path report, Path retries, String file) throws IOException {
        return said(Vitest.result(JUnitXml.read(report), file, null, 1, false, "", Vitest.Retries.read(retries)));
    }

    public static String vitestThrown(Path report, Path retries, String file) throws IOException {
        Runner.FileRun run = Vitest.result(JUnitXml.read(report), file, null, 1, false, "", Vitest.Retries.read(retries));
        return String.join("; ", run.cases().stream().filter(c -> c.status() != JUnitXml.Status.PASSED).map(c -> c.name() + ": " + c.type() + " at " + c.frame()).toList());
    }

    public static String vitestUnloaded(Path report, Path retries, String file) throws IOException {
        Runner.FileRun run = Vitest.result(JUnitXml.read(report), file, null, 1, false, "", Vitest.Retries.read(retries));
        return run.unloaded() == null ? "loaded" : "did not load: " + run.unloaded();
    }

    public static String vitestReportedName(String name) {
        return Vitest.Retries.asReported(name, new JUnitXml.Attributes());
    }

    // For the self tests: the reason the measuring run gives for what Maven said.
    public static String reasonOf(String text) {
        return Maven.said(Maven.why(text));
    }

    public static String vitestReporter() {
        return Vitest.REPORTER;
    }

    public static String gradleRun(Path checkout, String file, int timeoutSeconds) {
        return gradleRun(checkout, List.of(file), timeoutSeconds).get(0);
    }

    public static List<String> gradleRun(Path checkout, List<String> files, int timeoutSeconds) {
        Map<String, Runner.FileRun> ran = new Gradle().run(checkout, files, timeoutSeconds);
        return files.stream().map(f -> said(ran.get(f))).toList();
    }

    public static String gradleRunAlone(Path checkout, String file, String filter, int timeoutSeconds) {
        return said(new Gradle().runAlone(checkout, file, filter, timeoutSeconds));
    }

    public static String gradleAlone(String file, String suite, String name) {
        Runner.Alone a = new Gradle().alone(file, new JUnitXml.Case(suite, name, JUnitXml.Status.PASSED, "", ""));
        return a.filter() != null ? a.filter() : "not alone: " + a.why();
    }

    public static void gradleForget(Path checkout, String file) {
        new Gradle().forgetBuilt(checkout, List.of(file));
    }

    public static String gradleRootOf(Path checkout, String module) {
        return Gradle.root(checkout, module);
    }

    public static String gradleInit() {
        return Gradle.INIT;
    }

    public static boolean gradleSupport(String path) {
        return new Gradle().support(path);
    }

    private static volatile String gradleCommand = "gradle";

    // The command looked for on the PATH where the repository has no gradlew: gradle, or what a self test stands in with.
    public static void gradleOnPath(String command) {
        gradleCommand = command;
    }

    // The runners that say they run this file, by name: never more than one.
    public static List<String> owners(Path checkout, String path) {
        return all().stream().filter(r -> r.runs(checkout, path)).map(Runner::name).toList();
    }

    private static String said(Runner.FileRun run) {
        if (run == null) return "no result";
        if (run.problem() != null) return (run.broken() ? "broken: " : "no result: ") + run.problem();
        if (run.cases().isEmpty()) return "ran, no tests";
        return String.join("; ", run.cases().stream().map(c -> c.status() + " " + c.name() + (c.retried() ? " (run again)" : "")).toList())
                + (run.retriesUnknown() == null ? "" : " [retries not known: " + run.retriesUnknown() + "]");
    }

    static List<Runner> all() {
        return List.of(new Maven(), new Gradle(), new Vitest());
    }

    static String nearest(Path checkout, String path, java.util.function.Predicate<Path> accepts) {
        Path dir = checkout.resolve(path).getParent();
        while (dir != null && dir.startsWith(checkout)) {
            if (accepts.test(dir)) {
                String rel = checkout.relativize(dir).toString();
                return Proc.WINDOWS ? rel.replace('\\', '/') : rel;
            }
            dir = dir.getParent();
        }
        return null;
    }

    static void deleteTree(Path dir) {
        sdlc.util.Fs.removeTree(dir);
    }

    private static String tail(String text, int lines) {
        String[] all = text.strip().split("\\R");
        return String.join("\n", List.of(all).subList(Math.max(0, all.length - lines), all.length));
    }

    private static String firstError(String text) {
        for (String line : text.split("\\R")) {
            String l = line.strip();
            if (!l.startsWith("[ERROR]")) continue;
            l = l.substring("[ERROR]".length()).strip();
            if (l.isEmpty()) continue;
            return l.length() > 260 ? l.substring(0, 260) + "..." : l;
        }
        return tail(text, 2).replaceAll("\\s+", " ");
    }

    private static final Pattern JAVA_CLASS = Pattern.compile("[\\p{L}\\p{N}_$]+(\\.[\\p{L}\\p{N}_$]+)*"), JAVA_METHOD = Pattern.compile("[\\p{L}\\p{N}_$]+");

    static Runner.Alone javaAlone(String cls, JUnitXml.Case c) {
        return javaAlone(cls, c, "Maven", "#");
    }

    // Surefire and Gradle report a method by its name, then its parameters or its run in brackets; a nested class is a class of its own.
    static Runner.Alone javaAlone(String cls, JUnitXml.Case c, String tool, String between) {
        String suite = c.suite(), name = c.name();
        if (!suite.equals(cls) && !suite.startsWith(cls + "$")) return new Runner.Alone(null, "it is reported under the class " + suite + ", which is not the file's class or one nested in it");
        String method = method(name);
        if (method.isEmpty()) return new Runner.Alone(null, "its reported name " + (name.isEmpty() ? "is empty" : "does not begin with the name of a method") + ", so it names no method");
        if (!JAVA_CLASS.matcher(suite).matches() || !JAVA_METHOD.matcher(method).matches()) return new Runner.Alone(null, "its class or method name has characters that cannot be passed to " + tool + " safely");
        return new Runner.Alone(suite + between + method, null);
    }

    private static String method(String name) {
        int cut = name.length();
        for (char x : new char[] {'(', '['}) if (name.indexOf(x) >= 0) cut = Math.min(cut, name.indexOf(x));
        return name.substring(0, cut);
    }

    private static final Pattern JVM_TEST_CLASS = Pattern.compile("(Test.*|.*Test|.*Tests|.*TestCase)\\.java");
    private static final String JVM_ROOT = "src/test/java/";

    private static boolean jvmTest(String path) {
        return path.contains(JVM_ROOT) && JVM_TEST_CLASS.matcher(path.substring(path.lastIndexOf('/') + 1)).matches();
    }

    private static String jvmClass(String path) {
        String rel = path.substring(path.indexOf(JVM_ROOT) + JVM_ROOT.length());
        return rel.substring(0, rel.length() - ".java".length()).replace('/', '.');
    }

    static boolean mavenBuild(Path dir) {
        return Files.isRegularFile(dir.resolve("pom.xml"));
    }

    static boolean gradleBuild(Path dir) {
        return Files.isRegularFile(dir.resolve("build.gradle")) || Files.isRegularFile(dir.resolve("build.gradle.kts"));
    }

    // Which build runs a JVM test file: that of the nearest folder above it with a build file, and Maven's where that folder has a pom.xml.
    private static boolean builtBy(Path checkout, String path, boolean maven) {
        if (!jvmTest(path)) return false;
        String dir = nearest(checkout, path, d -> mavenBuild(d) || gradleBuild(d));
        return dir != null && mavenBuild(checkout.resolve(dir)) == maven;
    }

    // Removes the files of a report folder, never through a link; false where the folder is not inside the checkout or a file stays.
    private static boolean clear(Path checkout, Path reports) {
        if (!inside(checkout, reports)) return false;
        if (!Files.exists(reports, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return true;
        try (Stream<Path> s = Files.list(reports)) {
            for (Path r : s.toList()) {
                if (Files.isDirectory(r, java.nio.file.LinkOption.NOFOLLOW_LINKS)) continue;
                Files.delete(r); // a link is removed, never followed
            }
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    // The cases of a JUnit report folder: only its regular TEST-*.xml files are read. Adds them to cases and returns how many reports it read.
    private static int readReports(Path reports, List<JUnitXml.Case> cases) throws IOException {
        if (!Files.isDirectory(reports)) return 0;
        int n = 0;
        try (Stream<Path> s = Files.list(reports)) {
            for (Path r : s.filter(x -> sdlc.util.Fs.name(x).matches("TEST-.*\\.xml") && Files.isRegularFile(x, java.nio.file.LinkOption.NOFOLLOW_LINKS)).sorted().toList()) {
                cases.addAll(JUnitXml.read(r));
                n++;
            }
        }
        return n;
    }

    private static List<JUnitXml.Case> ofClass(List<JUnitXml.Case> cases, String cls) {
        return cases.stream().filter(c -> c.suite().equals(cls) || c.suite().startsWith(cls + "$")).map(Runners::assertionOrError).toList();
    }

    private static final Pattern PLAIN = Pattern.compile("[\\p{L}\\p{N}_$.][\\p{L}\\p{N}_$./-]*");

    // Vitest's junit reporter writes every thrown error as a failure element: only an assertion error is a failure.
    private static JUnitXml.Case assertionOrError(JUnitXml.Case c) {
        if (c.status() != JUnitXml.Status.FAILED) return c;
        String type = c.type().toLowerCase(java.util.Locale.ROOT);
        if (type.contains("assert") || type.contains("comparisonfailure") || type.contains("multiplefailures")) return c;
        return new JUnitXml.Case(c.suite(), c.name(), JUnitXml.Status.ERRORED, c.type(), c.message(), c.retried(), c.frame());
    }

    static boolean inside(Path checkout, Path dir) {
        try {
            Path real = checkout.toRealPath();
            Path at = dir;
            while (at != null && !Files.exists(at, java.nio.file.LinkOption.NOFOLLOW_LINKS)) at = at.getParent();
            if (at == null || !Files.isDirectory(at, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return false;
            return at.toRealPath().startsWith(real);
        } catch (IOException e) {
            return false;
        }
    }

    static final class Maven implements Runner {
        @Override
        public String name() {
            return "Maven Surefire";
        }

        @Override
        public boolean runs(Path checkout, String path) {
            return builtBy(checkout, path, true);
        }

        @Override
        public boolean support(String path) {
            return path.contains("src/test/");
        }

        private static final Pattern DOES_NOT_COMPILE = Pattern.compile("COMPILATION ERROR|Compilation failure");

        @Override
        public void forgetBuilt(Path checkout, List<String> files) {
            for (String f : files) {
                String module = nearest(checkout, f, d -> Files.isRegularFile(d.resolve("pom.xml")));
                if (module == null) continue;
                for (String built : List.of("target/test-classes", "target/maven-status")) {
                    Path dir = checkout.resolve(module).resolve(built);
                    if (inside(checkout, dir)) deleteTree(dir);
                }
            }
        }

        @Override
        public boolean runsAlone() {
            return true;
        }

        @Override
        public Alone alone(String file, JUnitXml.Case c) {
            return javaAlone(jvmClass(file), c);
        }

        @Override
        public FileRun runAlone(Path checkout, String file, String filter, int timeoutSeconds) {
            FileRun r = run(checkout, List.of(file), List.of(), timeoutSeconds, filter).get(file);
            return r == null ? FileRun.failed("gave no result") : r;
        }

        @Override
        public Map<String, FileRun> run(Path checkout, List<String> files, int timeoutSeconds) {
            return run(checkout, files, List.of(), timeoutSeconds, null);
        }

        @Override
        public Map<String, FileRun> run(Path checkout, List<String> files, List<String> beside, int timeoutSeconds) {
            return run(checkout, files, beside, timeoutSeconds, null);
        }

        private Map<String, FileRun> run(Path checkout, List<String> files, List<String> beside, int timeoutSeconds, String filter) {
            Map<String, FileRun> out = new LinkedHashMap<>();
            Map<String, List<String>> byModule = new LinkedHashMap<>();
            for (String f : files) {
                String module = nearest(checkout, f, d -> Files.isRegularFile(d.resolve("pom.xml")));
                if (module == null) out.put(f, FileRun.failed("no pom.xml above it"));
                else byModule.computeIfAbsent(module, k -> new ArrayList<>()).add(f);
            }
            for (Map.Entry<String, List<String>> m : byModule.entrySet()) {
                Path reports = checkout.resolve(m.getKey()).resolve("target/surefire-reports");
                String refused = !m.getKey().isEmpty() && !PLAIN.matcher(m.getKey()).matches() ? "its module folder has characters that cannot be passed to Maven safely"
                        : m.getValue().stream().anyMatch(f -> !PLAIN.matcher(jvmClass(f)).matches()) ? "a test file's name has characters that cannot be passed to Maven safely"
                        : !clear(checkout, reports) ? "old test reports could not be removed, so a new result could not be told from an old one" : null;
                if (refused != null) {
                    for (String f : m.getValue()) out.put(f, FileRun.failed("was not run: " + refused));
                    continue;
                }
                String root = reactorRoot(checkout, m.getKey());
                String within = root.isEmpty() ? m.getKey() : m.getKey().equals(root) ? "" : m.getKey().substring(root.length() + 1);
                List<String> launcher = launcher(checkout, root, "mvnw", "mvnw.cmd", "mvn", "-v");
                if (launcher == null) {
                    for (String f : m.getValue()) out.put(f, FileRun.failed("Maven is not available (no mvnw in the repository, no mvn on the PATH)"));
                    continue;
                }
                List<String> cmd = new ArrayList<>(launcher);
                String tests = filter != null ? filter : String.join(",", m.getValue().stream().map(Runners::jvmClass).toList());
                cmd.addAll(List.of("-B", "-q", "-ntp", "-Dtest=" + tests,
                        "-Dsurefire.failIfNoSpecifiedTests=false", "-DfailIfNoTests=false"));
                if (!within.isEmpty()) cmd.addAll(List.of("-pl", within, "-am"));
                cmd.add("test");
                java.util.concurrent.atomic.AtomicBoolean doesNotCompile = new java.util.concurrent.atomic.AtomicBoolean();
                Proc.Lines seen = (line, endsLine) -> {
                    if (DOES_NOT_COMPILE.matcher(line).find()) doesNotCompile.set(true);
                };
                Proc p = Proc.runBuild(checkout.resolve(root), Map.of(), timeoutSeconds, seen, seen, cmd.toArray(new String[0]));
                List<JUnitXml.Case> cases = new ArrayList<>();
                String unreadable = null;
                if (p.code() == 124) {
                    for (String f : m.getValue()) out.put(f, FileRun.timedOut(timeoutSeconds));
                    continue;
                }
                if (Files.exists(reports) && !inside(checkout, reports)) unreadable = "the report folder is a link out of the checkout";
                else {
                    try {
                        readReports(reports, cases);
                    } catch (IOException e) {
                        unreadable = e.getMessage();
                    }
                }
                String text = p.out() + "\n" + p.err();
                for (String f : m.getValue()) {
                    List<JUnitXml.Case> mine = ofClass(cases, jvmClass(f));
                    if (!mine.isEmpty()) out.put(f, new FileRun(mine, null));
                    else if (unreadable != null) out.put(f, FileRun.failed("its report cannot be read (" + unreadable + ")"));
                    else if (doesNotCompile.get()) out.put(f, FileRun.broken(Witness.DOES_NOT_COMPILE));
                    else if (p.code() == 127) out.put(f, FileRun.failed("Maven could not be started (" + tail(text, 1) + ")"));
                    else if (p.code() == 0) out.put(f, new FileRun(List.of(), null));
                    else out.put(f, FileRun.failed("did not run (Maven exit " + p.code() + ": " + firstError(text) + ")"));
                }
                for (String b : beside) {
                    if (!m.getKey().equals(nearest(checkout, b, d -> Files.isRegularFile(d.resolve("pom.xml")))) || !b.contains(JVM_ROOT)) continue;
                    String nested = jvmClass(b) + "$";
                    List<JUnitXml.Case> theirs = cases.stream().filter(c -> c.suite().startsWith(nested)).map(Runners::assertionOrError).toList();
                    if (!theirs.isEmpty()) out.put(b, new FileRun(theirs, null));
                }
            }
            return out;
        }

        static final int MAX_HEIRS = 20;
        private static final int MAX_SOURCES = 100_000;
        // the most classes above a class the check follows: a seam of the self tests
        static int maxDepth = 64;
        // the longest name of a class the check reads, and the most bytes of class files it hashes in one folder
        static final int MAX_NAME = 1000;
        private static final long MAX_HASHED = 512L << 20;
        private static final java.nio.file.LinkOption NOFOLLOW = java.nio.file.LinkOption.NOFOLLOW_LINKS;

        @Override
        public boolean mayBeAbstract(Path checkout, String file) {
            String module = nearest(checkout, file, d -> Files.isRegularFile(d.resolve("pom.xml")));
            if (module == null || !file.contains(JVM_ROOT)) return false;
            Path compiled = compiled(checkout, module);
            if (compiled == null) return true;
            try {
                ClassFile c = read(compiled, jvmClass(file).replace('.', '/'), new java.util.HashMap<>(), Set.of());
                return c.isAbstract() && !c.isInterface();
            } catch (IOException e) {
                return true;
            }
        }

        @Override
        public boolean knownAbstract(Path checkout, String file) {
            String module = nearest(checkout, file, d -> Files.isRegularFile(d.resolve("pom.xml")));
            Path compiled = module == null || !file.contains(JVM_ROOT) ? null : compiled(checkout, module);
            if (compiled == null) return false;
            try {
                ClassFile c = read(compiled, jvmClass(file).replace('.', '/'), new java.util.HashMap<>(), Set.of());
                return c.isAbstract() && !c.isInterface();
            } catch (IOException e) {
                return false;
            }
        }

        // The test classes of each module are removed and built again, so no class file the repository holds there, or an earlier build left, is read.
        // The build runs in two Maven calls: up to process-test-resources, which copies the test resources and runs every step bound before the tests
        // are compiled, and then test-compile. Each file under target/test-classes after the first call is kept with the hash of its bytes. After the
        // second, a class file with the bytes it had then was not written by the compiler (a class file kept among the test resources, say): it is never
        // read. One whose bytes changed the compiler wrote over it: javac writes every class it compiles, and with the folder and target/maven-status
        // removed it compiles every test source. A class file kept among the resources with the very bytes javac writes is taken as not written by it:
        // the check does not read it, which can only keep a file from being judged. Every way this ends for a file without the files that extend it
        // gives why, but for a class that is not abstract.
        @Override
        public Map<String, Heirs> abstracts(Path checkout, List<String> files, Set<String> apart, int timeoutSeconds) {
            Map<String, Heirs> out = new LinkedHashMap<>();
            Map<String, List<String>> byModule = new LinkedHashMap<>();
            for (String f : files) {
                String module = nearest(checkout, f, d -> Files.isRegularFile(d.resolve("pom.xml")));
                if (module != null && f.contains(JVM_ROOT)) byModule.computeIfAbsent(module, k -> new ArrayList<>()).add(f);
                else out.put(f, Heirs.unknown(LOOK + "it is not under " + JVM_ROOT + " of a module with a pom.xml"));
            }
            for (Map.Entry<String, List<String>> m : byModule.entrySet()) {
                String why = built(checkout, m.getKey(), m.getValue(), timeoutSeconds);
                Hashed before = null, after = null;
                Path dir = checkout.resolve(m.getKey()).resolve("target/test-classes");
                if (why == null) {
                    before = hashes(checkout, dir);
                    why = before.why() != null ? before.why() : build(checkout, m.getKey(), "test-compile", timeoutSeconds);
                }
                if (why == null) {
                    after = hashes(checkout, dir);
                    why = after.why();
                }
                if (why != null) {
                    for (String f : m.getValue()) out.put(f, Heirs.unknown(LOOK + why));
                    continue;
                }
                Set<String> early = new java.util.HashSet<>();
                for (Map.Entry<String, String> e : before.hashes().entrySet()) if (e.getValue().equals(after.hashes().get(e.getKey()))) early.add(e.getKey());
                String chosen = null;
                boolean asked = false;
                for (String f : m.getValue()) {
                    Heirs h = heirs(checkout, f, apart, early, after.hashes().keySet());
                    if (h == Heirs.CONCRETE) continue;
                    // a file whose class is abstract: its heirs are judged only where the build runs the classes Surefire runs by default
                    if (h.known()) {
                        if (!asked) chosen = chooses(checkout, m.getKey(), String.join(",", h.files().keySet().stream().map(Runners::jvmClass).sorted().toList()), timeoutSeconds);
                        asked = true;
                        if (chosen != null) h = Heirs.settings(ABSTRACT + chosen);
                    }
                    out.put(f, h);
                }
            }
            return out;
        }

        private static final String LOOK = "the test files that extend it, if its class is abstract, were not looked for: ";

        // Pass B judges the classes that extend an abstract file as the ones Surefire runs by default: the top-level classes named Test*, *Test, *Tests
        // or *TestCase. Where the build may choose other classes (or none), it does not guess: it judges none, and the abstract file keeps main's answer.
        // The settings are read from Maven itself: help:effective-pom of the whole reactor (the parents, the profiles, the settings files and
        // .mvn/maven.config applied), once as the build runs and once with the properties the check gives Maven, which must not change it; and the user
        // properties Maven is given, which that model does not show, from .mvn and every variable and script its launchers read. null: the defaults hold
        // for sure; else why not, as the end of a sentence that begins "it declares an abstract class, whose tests run only in the classes that extend
        // it, and". tests: the classes the check would name to Maven.
        static String chooses(Path checkout, String module, String tests, int timeoutSeconds) {
            String root = reactorRoot(checkout, module);
            for (Path dir = checkout.resolve(module); dir != null && dir.startsWith(checkout); dir = dir.getParent()) {
                Path mvn = dir.resolve(".mvn");
                if (!Files.exists(mvn, NOFOLLOW)) continue;
                String at = oneLine(checkout.relativize(mvn).toString().replace('\\', '/'));
                if (Files.exists(mvn.resolve("extensions.xml"), NOFOLLOW)) return CHOOSES + "it may load core extensions (" + at + "/extensions.xml), which can choose the tests)";
                for (String f : MAVEN4_PROPERTIES) {
                    if (Files.exists(mvn.resolve(f), NOFOLLOW)) return UNREAD + at + "/" + f + " may give Maven properties (Maven 4 reads it), which the check does not read)";
                }
                for (String f : List.of("maven.config", "jvm.config")) {
                    Path config = mvn.resolve(f);
                    if (!Files.exists(config, NOFOLLOW)) continue;
                    try {
                        if (!Files.isRegularFile(config, NOFOLLOW) || Files.size(config) > 1 << 20) return UNREAD + at + "/" + f + " is not a plain file of at most 1 MB)";
                        String text = Files.readString(config, java.nio.charset.StandardCharsets.UTF_8);
                        String key = filterArg(text);
                        if (key != null) return CHOOSES + at + "/" + f + " sets " + oneLine(key) + ")";
                        if (argFile(text)) return UNREAD + at + "/" + f + " reads arguments from a file)";
                    } catch (IOException | java.io.UncheckedIOException e) {
                        return UNREAD + at + "/" + f + " cannot be read)";
                    }
                }
            }
            for (String v : LAUNCHER_VARIABLES) {
                String text = Proc.ENV.containsKey(v) ? Proc.ENV.get(v) : getenv.apply(v);
                String key = filterArg(text);
                if (key != null) return CHOOSES + "the environment variable " + v + " sets " + oneLine(key) + ")";
                if (argFile(text)) return UNREAD + "the environment variable " + v + " reads arguments from a file)";
            }
            for (Path rc : scripts()) {
                if (Files.exists(rc)) return UNREAD + "Maven's launcher runs " + oneLine(rc.toString()) + " first, a script the check does not read)";
            }
            for (Path f : userFiles()) {
                if (Files.exists(f)) return UNREAD + "Maven 4 reads " + oneLine(f.toString()) + ", which may give it properties or extensions the check does not read)";
            }
            if (!module.isEmpty() && !PLAIN.matcher(module).matches()) return UNREAD + "its module folder has characters that cannot be passed to Maven safely)";
            if (!tests.isEmpty() && !PLAIN.matcher(tests.replace(",", "")).matches()) return UNREAD + "a class that extends it has a name that cannot be passed to Maven safely)";
            List<String> launcher = launcher(checkout, root, "mvnw", "mvnw.cmd", "mvn", "-v");
            if (launcher == null) return UNREAD + "Maven is not available)";
            String plain = effectivePom(checkout, root, launcher, List.of(), timeoutSeconds);
            if (!plain.startsWith("<")) return plain;
            String asked = effectivePom(checkout, root, launcher, List.of("-Dtest=" + (tests.isEmpty() ? "SdlcCheck" : tests), "-Dsurefire.failIfNoSpecifiedTests=false",
                    "-DfailIfNoTests=false"), timeoutSeconds);
            if (!asked.startsWith("<")) return asked;
            if (!asked.equals(plain)) {
                // a model can differ from call to call by itself, as one with the time of the build in it (maven.build.timestamp) does: a third call, plain
                // again, shows which lines do; where the call with the properties differs only there, and only in digits, the properties did not change it
                String again = effectivePom(checkout, root, launcher, List.of(), timeoutSeconds);
                if (!again.startsWith("<")) return again;
                String moves = moves(plain, asked, again);
                if (moves != null) return moves;
            }
            return chosen(plain, checkout.resolve(module));
        }

        // Why the model with the properties (asked), made between two plain ones, says the properties change it; null where it differs from the first plain
        // one only in lines that differ between the two plain ones too, and there only in digits, as the time of the build does.
        static String moves(String plain, String asked, String again) {
            String[] p = plain.split("\n", -1), a = asked.split("\n", -1), g = again.split("\n", -1);
            if (p.length != g.length) return UNREAD + "its effective model changes from one call of Maven to the next, in more than the digits of a line)";
            String profile = CHOOSES + "its effective model changes with the properties the check gives Maven to name the classes it runs (test), as a profile may)";
            if (a.length != p.length) return profile;
            for (int i = 0; i < p.length; i++) {
                if (p[i].equals(g[i]) ? a[i].equals(p[i]) : digitless(p[i]).equals(digitless(g[i])) && digitless(a[i]).equals(digitless(p[i]))) continue;
                if (!p[i].equals(g[i]) && !digitless(p[i]).equals(digitless(g[i]))) return UNREAD + "its effective model changes from one call of Maven to the next, in more than "
                        + "the digits of a line)";
                return profile;
            }
            return null;
        }

        private static String digitless(String line) {
            return line.replaceAll("[0-9]", "0");
        }

        // Maven's effective model of the whole reactor at root, with these properties given; or why it could not be had, which starts otherwise than with "<".
        private static String effectivePom(Path checkout, String root, List<String> launcher, List<String> properties, int timeoutSeconds) {
            Path out = null;
            try {
                out = Files.createTempFile("sdlc-effective-pom", ".xml");
                List<String> cmd = new ArrayList<>(launcher);
                cmd.addAll(List.of("-B", "-q", "-ntp"));
                cmd.addAll(properties);
                cmd.addAll(List.of(EFFECTIVE_POM, "-Doutput=" + out));
                Proc p = Proc.runBuild(checkout.resolve(root), Map.of(), timeoutSeconds, null, null, cmd.toArray(new String[0]));
                if (p.code() != 0) return UNREAD + (p.code() == 124 ? "Maven did not give them in the time it had)" : "Maven's help:effective-pom failed)");
                if (Files.size(out) > 64L << 20) return UNREAD + "Maven's effective model of it is larger than 64 MB)";
                String xml = Files.readString(out, java.nio.charset.StandardCharsets.UTF_8);
                return xml.startsWith("<") ? xml : UNREAD + "Maven's effective model of it is not XML that can be read)";
            } catch (IOException | java.io.UncheckedIOException e) {
                return UNREAD + "Maven's effective model of it cannot be read)";
            } finally {
                if (out != null) sdlc.util.Fs.removeTree(out);
            }
        }

        // The variables Maven's launchers (mvn, mvn.cmd, the Apache mvnw) and the JVM read for arguments.
        static final List<String> LAUNCHER_VARIABLES = List.of("MAVEN_OPTS", "MAVEN_ARGS", "MAVEN_CONFIG", "MAVEN_DEBUG_OPTS", "JAVA_TOOL_OPTIONS", "_JAVA_OPTIONS",
                "JDK_JAVA_OPTIONS");

        // The scripts Maven's launchers run before Maven (mavenrc), where the system and the home folder have them.
        static List<Path> scripts() {
            Path system = Path.of("").toAbsolutePath().getRoot();
            List<Path> out = new ArrayList<>();
            if (system != null) out.addAll(List.of(system.resolve("etc").resolve("mavenrc"), system.resolve("usr").resolve("local").resolve("etc").resolve("mavenrc")));
            String home = getenv.apply("HOME"), profile = getenv.apply("USERPROFILE"), data = getenv.apply("PROGRAMDATA");
            if (home != null) out.add(Path.of(home, ".mavenrc"));
            for (String dir : new String[] {home, profile}) {
                if (dir == null) continue;
                for (String f : List.of("mavenrc_pre.bat", "mavenrc_pre.cmd", "mavenrc_post.bat", "mavenrc_post.cmd")) out.add(Path.of(dir, f));
            }
            if (data != null) out.add(Path.of(data, "mavenrc.cmd"));
            return out;
        }

        // The files of a .mvn folder that Maven 4 reads properties from (its conf/maven-user.properties and conf/maven-system.properties include them).
        static final List<String> MAVEN4_PROPERTIES = List.of("maven-user.properties", "maven.properties", "maven-system.properties");

        // The files of the home folder that Maven 4 reads properties or core extensions from.
        static List<Path> userFiles() {
            List<Path> out = new ArrayList<>();
            for (String dir : new String[] {getenv.apply("HOME"), getenv.apply("USERPROFILE")}) {
                if (dir == null) continue;
                for (String f : List.of("maven-user.properties", "maven.properties", "maven-system.properties", "extensions.xml")) out.add(Path.of(dir, ".m2", f));
            }
            return out;
        }

        // Whether a text of arguments names a file of more arguments, which the java launcher reads in their place: @file, or a file of JVM options
        // (-XX:VMOptionsFile=), which may hold -D properties too.
        static boolean argFile(String text) {
            return text != null && Pattern.compile("(?:^|\\s)[\"']?(?:@\\S|-XX:VMOptionsFile=)").matcher(text).find();
        }

        static final String ABSTRACT = "it declares an abstract class, whose tests run only in the classes that extend it, and ";
        static final String EFFECTIVE_POM = "org.apache.maven.plugins:maven-help-plugin:3.5.1:effective-pom";
        static final String CHOOSES = "the build may choose its test classes itself (";
        static final String UNREAD = "the build's settings of its tests could not be read for sure (";
        // a seam of the self tests: the environment the check reads
        static java.util.function.UnaryOperator<String> getenv = System::getenv;

        // A property that chooses the tests Surefire runs, or turns them off, or that JUnit reads as a setting.
        static boolean filterKey(String key) {
            if (key.endsWith(".version") || key.endsWith("Version")) return false;
            return Set.of("test", "it.test", "groups", "excludedGroups", "skipTests", "skip", "skipExec", "maven.test.skip", "maven.test.skip.exec", "dependenciesToScan",
                    "includes", "excludes").contains(key) || key.startsWith("surefire.") || key.startsWith("maven.surefire.") || key.startsWith("junit.");
        }

        // The first property of such a key set in a text of arguments (-Dkey, -Dkey=value, -D key, --define key=value, -Dkey in quotes), or null.
        static String filterArg(String text) {
            if (text == null) return null;
            java.util.regex.Matcher m = Pattern.compile("(?:-D|--define)\\s*[=\"']?\\s*([^\\s=\"']+)").matcher(text);
            while (m.find()) if (filterKey(m.group(1))) return m.group(1);
            return null;
        }

        // From Maven's effective model of the reactor: null where Surefire runs the classes of their default names and no other in the module whose folder
        // is given (null: the only project of the model), and no module compiles tests elsewhere or runs a step before the tests that may set what they
        // run; else why not, as chooses says it.
        static String chosen(String xml, Path module) {
            org.w3c.dom.Document d;
            try {
                d = SafeXml.parse(xml);
            } catch (Exception e) {
                return UNREAD + "Maven's effective model of it is not XML that can be read)";
            }
            org.w3c.dom.Element top = d.getDocumentElement();
            List<org.w3c.dom.Element> projects = top == null ? List.of() : top.getTagName().equals("projects") ? children(top, "project")
                    : top.getTagName().equals("project") ? List.of(top) : List.of();
            if (projects.isEmpty()) return UNREAD + "Maven's effective model of it holds no project)";
            org.w3c.dom.Element project = null;
            java.util.Set<Path> sources = new java.util.HashSet<>();
            for (org.w3c.dom.Element p : projects) {
                String name = oneLine(text(child(p, "artifactId")));
                org.w3c.dom.Element build = child(p, "build");
                String tests = text(child(build, "testSourceDirectory"));
                Path dir;
                try {
                    dir = Path.of(tests);
                } catch (RuntimeException e) {
                    return UNREAD + "Maven's effective model does not say where the tests of the module " + name + " are)";
                }
                if (tests.isEmpty() || !dir.isAbsolute() || !dir.endsWith(Path.of("src", "test", "java")))
                    return CHOOSES + "its module " + name + " compiles tests from another folder than src/test/java)";
                Path base = dir;
                for (int i = 0; i < 3 && base != null; i++) base = base.getParent();
                if (base == null) return CHOOSES + "its module " + name + " compiles tests from another folder than src/test/java)";
                if (!sources.add(dir.normalize()) || !text(child(build, "directory")).equals(base.resolve("target").toString())
                        || !text(child(build, "testOutputDirectory")).equals(base.resolve("target").resolve("test-classes").toString()))
                    return CHOOSES + "its module " + name + " compiles tests of another module, or to another folder than target/test-classes)";
                String step = step(p);
                if (step != null) return CHOOSES + step + ")";
                if (module == null ? projects.size() == 1 : same(dir, module.resolve("src").resolve("test").resolve("java"))) project = p;
            }
            if (project == null) return UNREAD + "its module is not among the projects of Maven's effective model)";
            org.w3c.dom.Element props = child(project, "properties");
            if (props != null) for (org.w3c.dom.Element e : children(props, null)) if (filterKey(e.getTagName())) return CHOOSES + "its properties set " + oneLine(e.getTagName()) + ")";
            org.w3c.dom.Element build = child(project, "build");
            org.w3c.dom.Element plugins = build == null ? null : child(build, "plugins");
            if (build != null && child(build, "extensions") != null && !children(child(build, "extensions"), "extension").isEmpty())
                return CHOOSES + "it loads build extensions, which can choose the tests)";
            org.w3c.dom.Element surefire = null;
            for (org.w3c.dom.Element pl : plugins == null ? List.<org.w3c.dom.Element>of() : children(plugins, "plugin")) {
                String a = text(child(pl, "artifactId"));
                if (a.equals("maven-surefire-plugin")) {
                    if (surefire != null) return CHOOSES + "it names Surefire twice)";
                    surefire = pl;
                }
                if (a.equals("maven-jar-plugin")) {
                    for (org.w3c.dom.Element ex : executions(pl))
                        for (org.w3c.dom.Element g : children(child(ex, "goals"), "goal")) if (text(g).equals("test-jar"))
                            return CHOOSES + "its test classes are packaged for other modules (test-jar), whose classes may extend the abstract class)";
                }
            }
            if (surefire == null) return CHOOSES + "Surefire is not among the plugins of its build)";
            String g = text(child(surefire, "groupId"));
            if (!g.isEmpty() && !g.equals("org.apache.maven.plugins")) return CHOOSES + "its Surefire is not Apache's)";
            String version = text(child(surefire, "version"));
            if (!atLeast(version, 2, 22)) return CHOOSES + "its Surefire " + (version.isEmpty() ? "has no version" : oneLine(version) + " may run other names by default") + ")";
            String set = setting(child(surefire, "configuration"));
            if (set != null) return CHOOSES + "its Surefire configuration sets " + set + ")";
            List<org.w3c.dom.Element> runs = executions(surefire);
            if (runs.isEmpty()) return CHOOSES + "its Surefire is bound to no phase of it)";
            if (runs.size() != 1 || !text(child(runs.get(0), "id")).equals("default-test")) return CHOOSES + "Surefire runs in another execution than default-test)";
            org.w3c.dom.Element run = runs.get(0);
            if (!text(child(run, "phase")).equals("test") || children(child(run, "goals"), "goal").size() != 1 || !text(children(child(run, "goals"), "goal").get(0)).equals("test"))
                return CHOOSES + "its Surefire execution default-test is bound otherwise than to the goal test in the phase test)";
            set = setting(child(run, "configuration"));
            if (set != null) return CHOOSES + "its Surefire configuration sets " + set + ")";
            return null;
        }

        private static boolean same(Path a, Path b) {
            try {
                return a.equals(b) || Files.isSameFile(a, b);
            } catch (IOException | RuntimeException e) {
                return false;
            }
        }

        // The phases of the build after the tests, and of the other lifecycles (clean, site); "none" binds a step to no phase.
        private static final Set<String> AFTER = Set.of("prepare-package", "package", "pre-integration-test", "integration-test", "post-integration-test", "verify",
                "install", "deploy", "pre-clean", "clean", "post-clean", "pre-site", "site", "post-site", "site-deploy", "none");

        // Plugins whose steps set no property a test run reads and choose no test (by groupId:artifactId), with the settings that name a property they
        // set: such a setting that names a property Surefire or JUnit reads makes the step one that may choose.
        private static final Map<String, List<String>> PLAIN_STEPS = Map.ofEntries(
                Map.entry("org.apache.maven.plugins:maven-resources-plugin", List.of()), Map.entry("org.apache.maven.plugins:maven-compiler-plugin", List.of()),
                Map.entry("org.apache.maven.plugins:maven-surefire-plugin", List.of()), Map.entry("org.apache.maven.plugins:maven-enforcer-plugin", List.of()),
                Map.entry("org.apache.maven.plugins:maven-remote-resources-plugin", List.of()), Map.entry("org.apache.maven.plugins:maven-checkstyle-plugin", List.of()),
                Map.entry("org.apache.maven.plugins:maven-clean-plugin", List.of()), Map.entry("org.apache.maven.plugins:maven-install-plugin", List.of()),
                Map.entry("org.apache.maven.plugins:maven-deploy-plugin", List.of()), Map.entry("org.apache.maven.plugins:maven-site-plugin", List.of()),
                Map.entry("org.apache.maven.plugins:maven-jar-plugin", List.of()), Map.entry("org.apache.maven.plugins:maven-source-plugin", List.of()),
                Map.entry("org.apache.maven.plugins:maven-javadoc-plugin", List.of()), Map.entry("org.apache.rat:apache-rat-plugin", List.of()),
                Map.entry("org.codehaus.mojo:animal-sniffer-maven-plugin", List.of()), Map.entry("org.jacoco:jacoco-maven-plugin", List.of("propertyName")),
                Map.entry("org.codehaus.mojo:buildnumber-maven-plugin", List.of("buildNumberPropertyName", "timestampPropertyName", "scmBranchPropertyName")));

        // A step of a project that runs before its tests (or in a phase not said) and may set what they run, or takes part in how Maven builds (a plugin
        // with extensions); null where there is none. A step of another plugin may set a property Surefire reads, or add or change tests.
        private static String step(org.w3c.dom.Element project) {
            org.w3c.dom.Element build = child(project, "build");
            String name = oneLine(text(child(project, "artifactId")));
            for (org.w3c.dom.Element pl : children(child(build, "plugins"), "plugin")) {
                String g = text(child(pl, "groupId")), id = (g.isEmpty() ? "org.apache.maven.plugins" : g) + ":" + text(child(pl, "artifactId"));
                if (text(child(pl, "extensions")).equals("true")) return "a step of its module " + name + " (" + oneLine(id) + ") takes part in how Maven builds it (extensions)";
                List<String> named = PLAIN_STEPS.get(id);
                for (org.w3c.dom.Element ex : executions(pl)) {
                    String phase = text(child(ex, "phase"));
                    if (AFTER.contains(phase)) continue;
                    String why = "a step of its module " + name + " (" + oneLine(id) + (phase.isEmpty() ? "" : " in the phase " + oneLine(phase))
                            + ") runs before its tests, and may set what they run";
                    if (named == null) return why;
                    for (org.w3c.dom.Element config : new org.w3c.dom.Element[] {child(pl, "configuration"), child(ex, "configuration")})
                        for (String n : named) if (filterKey(text(child(config, n)))) return why;
                }
            }
            return null;
        }

        // The name of a setting of a Surefire configuration that chooses the test classes, filters the tests, turns them off or sets JUnit, or null.
        private static String setting(org.w3c.dom.Element config) {
            if (config == null) return null;
            Set<String> choosing = Set.of("includes", "excludes", "includesFile", "excludesFile", "test", "groups", "excludedGroups", "dependenciesToScan",
                    "testSourceDirectory", "testClassesDirectory", "skip", "skipTests", "skipExec", "includeJUnit5Engines", "excludeJUnit5Engines", "suiteXmlFiles",
                    "properties", "testNGArtifactName", "junitArtifactName");
            for (org.w3c.dom.Element e : children(config, null)) {
                if (choosing.contains(e.getTagName())) return oneLine(e.getTagName());
                if (e.getTagName().equals("systemPropertyVariables") || e.getTagName().equals("systemProperties")) {
                    for (org.w3c.dom.Element v : children(e, null)) if (filterKey(v.getTagName())) return oneLine(e.getTagName() + " " + v.getTagName());
                    if (filterArg(e.getTextContent()) != null || e.getTextContent().contains("junit.")) return oneLine(e.getTagName());
                }
                if (e.getTagName().equals("argLine") && filterArg(e.getTextContent()) != null) return "argLine " + oneLine(filterArg(e.getTextContent()));
            }
            return null;
        }

        private static List<org.w3c.dom.Element> executions(org.w3c.dom.Element plugin) {
            return children(child(plugin, "executions"), "execution");
        }

        private static boolean atLeast(String version, int major, int minor) {
            java.util.regex.Matcher m = Pattern.compile("(\\d{1,6})\\.(\\d{1,6})(?:[.-].*)?").matcher(version);
            if (!m.matches()) return false;
            int a = Integer.parseInt(m.group(1)), b = Integer.parseInt(m.group(2));
            return a > major || a == major && b >= minor;
        }

        private static org.w3c.dom.Element child(org.w3c.dom.Element e, String name) {
            List<org.w3c.dom.Element> all = children(e, name);
            return all.isEmpty() ? null : all.get(0);
        }

        private static List<org.w3c.dom.Element> children(org.w3c.dom.Element e, String name) {
            List<org.w3c.dom.Element> out = new ArrayList<>();
            if (e == null) return out;
            for (org.w3c.dom.Node n = e.getFirstChild(); n != null; n = n.getNextSibling())
                if (n instanceof org.w3c.dom.Element x && (name == null || x.getTagName().equals(name))) out.add(x);
            return out;
        }

        private static String text(org.w3c.dom.Element e) {
            return e == null ? "" : e.getTextContent().strip();
        }

        // The first of the two calls, after the compiled tests are removed; why it was not made or failed, or null.
        private static String built(Path checkout, String module, List<String> files, int timeoutSeconds) {
            if (!module.isEmpty() && !PLAIN.matcher(module).matches()) return "its module folder has characters that cannot be passed to Maven safely";
            try {
                new Maven().forgetBuilt(checkout, files);
            } catch (java.io.UncheckedIOException e) {
                return "the compiled tests of its module could not be removed before the check's build";
            }
            if (Files.exists(checkout.resolve(module).resolve("target/test-classes"), NOFOLLOW)) return "the compiled tests of its module could not be removed before the check's build";
            return build(checkout, module, "process-test-resources", timeoutSeconds);
        }

        // Every regular file under the folder, as a class file is named under it, with the SHA-256 of its bytes (a link, or anything else, with a mark
        // no hash has); none where the folder is not there; or why it could not be hashed.
        record Hashed(Map<String, String> hashes, String why) {}

        static int maxFiles = MAX_SOURCES;
        static long maxBytes = MAX_HASHED;

        static Hashed hashes(Path checkout, Path dir) {
            if (!Files.exists(dir, NOFOLLOW)) return new Hashed(Map.of(), null);
            if (!Files.isDirectory(dir, NOFOLLOW) || !inside(checkout, dir)) return new Hashed(null, "its compiled tests are not a folder of the checkout (a link out of it, say)");
            Map<String, String> out = new java.util.HashMap<>();
            long bytes = 0;
            byte[] buf = new byte[1 << 16];
            Proc.Budget budget = Proc.budget();
            try (Stream<Path> s = Files.walk(dir)) {
                for (java.util.Iterator<Path> it = s.iterator(); it.hasNext(); ) {
                    if (budget != null && budget.spent()) return new Hashed(null, "the time ran out while its compiled tests were read");
                    Path p = it.next();
                    if (p.equals(dir) || Files.isDirectory(p, NOFOLLOW)) continue;
                    if (out.size() >= maxFiles) return new Hashed(null, "its compiled tests are more than " + maxFiles + " files");
                    String rel = dir.relativize(p).toString().replace('\\', '/');
                    if (!Files.isRegularFile(p, NOFOLLOW)) {
                        out.put(rel, "not a plain file");
                        continue;
                    }
                    bytes += Files.size(p);
                    if (bytes > maxBytes) return new Hashed(null, "its compiled tests are more than " + (maxBytes >= 1 << 20 ? (maxBytes >> 20) + " MB" : maxBytes + " bytes"));
                    java.security.MessageDigest sha = java.security.MessageDigest.getInstance("SHA-256");
                    try (java.io.InputStream in = Files.newInputStream(p, NOFOLLOW)) {
                        for (int n; (n = in.read(buf)) > 0; ) {
                            sha.update(buf, 0, n);
                            if (budget != null && budget.spent()) return new Hashed(null, "the time ran out while its compiled tests were read");
                        }
                    }
                    out.put(rel, java.util.HexFormat.of().formatHex(sha.digest()));
                }
                return new Hashed(out, null);
            } catch (IOException | java.io.UncheckedIOException | java.security.NoSuchAlgorithmException e) {
                return new Hashed(null, "its compiled tests cannot be read");
            }
        }

        // One Maven call of the check's build that runs no test: why it was not made, or failed, or null.
        private static String build(Path checkout, String module, String phase, int timeoutSeconds) {
            String root = reactorRoot(checkout, module);
            String within = root.isEmpty() ? module : module.equals(root) ? "" : module.substring(root.length() + 1);
            List<String> launcher = launcher(checkout, root, "mvnw", "mvnw.cmd", "mvn", "-v");
            if (launcher == null) return "Maven is not available (no mvnw in the repository, no mvn on the PATH)";
            List<String> cmd = new ArrayList<>(launcher);
            cmd.addAll(List.of("-B", "-q", "-ntp"));
            if (!within.isEmpty()) cmd.addAll(List.of("-pl", within, "-am"));
            cmd.add(phase);
            Proc p = Proc.runBuild(checkout.resolve(root), Map.of(), timeoutSeconds, null, null, cmd.toArray(new String[0]));
            if (p.code() == 0) return null;
            return p.code() == 124 ? "the check's build of its module (" + phase + ") was not made in the time it had" : "the check's build of its module (" + phase + ") failed";
        }

        // Surefire does not run an abstract class: its tests run in the classes that extend it. They are found in what is compiled in the checkout,
        // never in the sources: every class file under target/test-classes of the module, top-level or nested, in any package folder, whose class is
        // not abstract and extends the file's class, directly or through other classes there, and whose top-level class Surefire runs by its name.
        // Each such class is judged under its test file (the file of its name in the folder of its package, which its SourceFile names: the compiler
        // of the check's build wrote it), or is a file of the change, or is not judged, and Not checked names it with why; unjudged then names them,
        // so that no test of the file is said not to test the change from the classes that were judged. CONCRETE where the file's class is not abstract
        // or is an interface; else the files, or why none is run.
        static Heirs heirs(Path checkout, String file, Set<String> apart) {
            return heirs(checkout, file, apart, Set.of(), null);
        }

        // As above, where no class file whose path is in early is read: such a class is not known to extend it or not, and such a class between a
        // test source's class and the file's makes nothing be said of the file but why. written: the files under target/test-classes, as hashes names
        // them (null: they are walked here).
        static Heirs heirs(Path checkout, String file, Set<String> apart, Set<String> early, Set<String> written) {
            String module = nearest(checkout, file, d -> Files.isRegularFile(d.resolve("pom.xml")));
            if (module == null || !file.contains(JVM_ROOT)) return Heirs.unknown(LOOK + "it is not under " + JVM_ROOT + " of a module with a pom.xml");
            Path compiled = compiled(checkout, module);
            String own = jvmClass(file).replace('.', '/');
            if (compiled == null) return Heirs.unknown(LOOK + "there are no compiled tests under target/test-classes of its module, or they are behind a link");
            if (Files.notExists(compiled.resolve(own + ".class"), NOFOLLOW)) return Heirs.unknown(LOOK + "the check's build wrote no class file for it under target/test-classes "
                    + "(the build may write its classes elsewhere, such as a testOutputDirectory of the pom)");
            String root = file.substring(0, file.indexOf(JVM_ROOT) + JVM_ROOT.length());
            Map<String, ClassFile> read = new java.util.HashMap<>();
            try {
                ClassFile base = read(compiled, own, read, early);
                if (!base.isAbstract() || base.isInterface()) return Heirs.CONCRETE;
            } catch (IOException e) {
                return Heirs.unknown(LOOK + "its class file cannot be read (" + oneLine(e.getMessage()) + ")");
            }
            try {
                Map<String, Heir> found = new java.util.TreeMap<>();
                boolean any = false, unsafe = false;
                String doubtful = null;
                List<String> unread = new ArrayList<>(), kept = new ArrayList<>(), elsewhere = new ArrayList<>(), nameless = new ArrayList<>(), nested = new ArrayList<>(),
                        astray = new ArrayList<>(), linked = new ArrayList<>(), hidden = new ArrayList<>(), closed = new ArrayList<>(), unnamed = new ArrayList<>(),
                        foreign = new ArrayList<>(), second = new ArrayList<>(), deep = new ArrayList<>();
                Proc.Budget budget = Proc.budget();
                if (written == null) {
                    Hashed h = Proc.within(null, () -> hashes(checkout, compiled));
                    if (h.why() != null) throw new IOException(h.why());
                    written = h.hashes().keySet();
                }
                Map<String, List<String>> bySource = new java.util.HashMap<>();
                for (String rel : sources(checkout, root)) bySource.computeIfAbsent(sdlc.util.Fs.name(Path.of(rel)), k -> new ArrayList<>()).add(root + rel);
                List<String> classes = written.stream().filter(r -> r.endsWith(".class")).map(r -> r.substring(0, r.length() - ".class".length())).sorted().toList();
                for (String name : classes) {
                    if (budget != null && budget.spent()) throw new IOException("the time ran out while they were read");
                    String top = name.contains("$") ? name.substring(0, name.indexOf('$')) : name, path = root + top + ".java";
                    // Surefire runs, by default, the top-level classes of these names; a class of another name that extends the file may be run by the
                    // build otherwise (Failsafe runs *IT), so it is never passed over: it is named, and then nothing is said from the others alone
                    boolean named = JVM_TEST_CLASS.matcher(sdlc.util.Fs.name(Path.of(path))).matches();
                    if (path.equals(file)) continue;
                    boolean source = Files.isRegularFile(checkout.resolve(path), NOFOLLOW), strict = named && source && !name.contains("$");
                    if (source && !module.equals(nearest(checkout, path, d -> Files.isRegularFile(d.resolve("pom.xml"))))) continue;
                    if (early.contains(name + ".class")) {
                        if (name.contains("$")) continue;
                        if (source && doubtful == null) doubtful = name + ".class";
                        (source ? unread : kept).add(oneLine(name + ".class"));
                        continue;
                    }
                    ClassFile c;
                    try {
                        c = read(compiled, name, read, early);
                    } catch (IOException e) {
                        if (strict) throw e;
                        // a file that is no class file at all (a resource named so) extends nothing; one of a test file's name was refused above
                        if (named || !String.valueOf(e.getMessage()).endsWith(": it is not a class file")) closed.add(oneLine(name + ".class"));
                        continue;
                    }
                    if (c.isAbstract() || c.isInterface()) continue;
                    // the classes above it, to the first that is not compiled in the module; the sources of those above it as long as each has one
                    List<String> passed = new ArrayList<>(), chain = new ArrayList<>();
                    Map<String, Set<String>> methods = new LinkedHashMap<>(Map.of(path, c.methods()));
                    boolean heir = false, sourceless = false, broken = false, capped = false;
                    for (String up = c.superName(); up != null && !passed.contains(up) && Files.exists(compiled.resolve(up + ".class"), NOFOLLOW); ) {
                        if (passed.size() >= maxDepth) {
                            capped = !heir;
                            break;
                        }
                        passed.add(up);
                        String above = root + up + ".java";
                        boolean has = !up.contains("$") && Files.isRegularFile(checkout.resolve(above), NOFOLLOW) && chain.size() == passed.size() - 1;
                        if (has) chain.add(above);
                        else if (!heir) sourceless = true;
                        heir |= up.equals(own);
                        ClassFile a;
                        try {
                            a = read(compiled, up, read, early);
                        } catch (IOException e) {
                            if (strict && has) throw e;
                            broken = !heir;
                            break;
                        }
                        if (has) methods.put(above, a.methods());
                        up = a.superName();
                    }
                    if (!heir) {
                        if (broken) closed.add(oneLine(name + ".class"));
                        else if (capped) deep.add(oneLine(name + ".class"));
                        continue;
                    }
                    any = true;
                    if (apart.contains(path)) continue;
                    if (name.contains("$")) {
                        nested.add(oneLine(name + ".class"));
                        continue;
                    }
                    if (!named) {
                        unnamed.add(oneLine(name + ".class"));
                        continue;
                    }
                    if (c.sourceFile() != null && !c.sourceFile().endsWith(".java")) {
                        foreign.add(oneLine(name + ".class") + " (from " + oneLine(c.sourceFile()) + ")");
                        continue;
                    }
                    if (!source && Files.isSymbolicLink(checkout.resolve(path))) {
                        linked.add(oneLine(name + ".class"));
                        continue;
                    }
                    String host = c.sourceFile() == null ? null : root + (name.contains("/") ? name.substring(0, name.lastIndexOf('/') + 1) : "") + c.sourceFile();
                    if (!source && host != null && !host.equals(path) && Files.isRegularFile(checkout.resolve(host), NOFOLLOW)) {
                        second.add(oneLine(name + ".class") + " (in " + oneLine(host) + ")");
                        continue;
                    }
                    if (!source) {
                        List<String> there = bySource.getOrDefault(String.valueOf(c.sourceFile()), List.of());
                        astray.add(oneLine(name + ".class") + (there.isEmpty() ? "" : " (its SourceFile names " + oneLine(c.sourceFile()) + ", the name of "
                                + oneLine(String.join(", ", there.subList(0, Math.min(3, there.size())))) + (there.size() > 3 ? " and others" : "") + ")"));
                        continue;
                    }
                    if (sourceless) {
                        hidden.add(oneLine(name + ".class"));
                        continue;
                    }
                    if (c.sourceFile() == null) {
                        nameless.add(oneLine(name + ".class"));
                        continue;
                    }
                    if (!sdlc.util.Fs.name(Path.of(path)).equals(c.sourceFile())) {
                        elsewhere.add(oneLine(name + ".class"));
                        continue;
                    }
                    unsafe |= !PLAIN.matcher(jvmClass(path)).matches();
                    found.put(path, new Heir(name.replace('/', '.'), List.copyOf(chain), Map.copyOf(methods)));
                }
                List<String> notes = new ArrayList<>();
                String of = " of the module of " + oneLine(file) + ": ";
                if (!unread.isEmpty()) notes.add("the class " + (unread.size() == 1 ? "file " : "files ") + String.join(", ", unread) + " of the module of " + oneLine(file) + ": not read, as "
                        + (unread.size() == 1 ? "it was" : "they were") + " under target/test-classes before the tests were compiled, and the compiler did not write "
                        + (unread.size() == 1 ? "it: whether its test file runs" : "them: whether their test files run") + " the tests of that file is not known");
                if (!kept.isEmpty()) notes.add(classes(kept) + of + "not read, as " + (kept.size() == 1 ? "it was" : "they were") + " under target/test-classes before the tests were "
                        + "compiled, and the compiler did not write " + (kept.size() == 1 ? "it: whether it extends" : "them: whether they extend") + " the class of that file is not known");
                if (!elsewhere.isEmpty()) notes.add("the class " + (elsewhere.size() == 1 ? "file " : "files ") + String.join(", ", elsewhere) + " of the module of " + oneLine(file)
                        + ": not judged, as " + (elsewhere.size() == 1 ? "its SourceFile attribute does not name" : "their SourceFile attributes do not name") + " the test file of "
                        + (elsewhere.size() == 1 ? "its" : "their") + " name: the class was compiled from another source");
                if (!nameless.isEmpty()) notes.add("the class " + (nameless.size() == 1 ? "file " : "files ") + String.join(", ", nameless) + " of the module of " + oneLine(file)
                        + ": not judged, as " + (nameless.size() == 1 ? "it does" : "they do") + " not name " + (nameless.size() == 1 ? "its" : "their") + " source (the tests are "
                        + "compiled without source names), so the check cannot tell which file " + (nameless.size() == 1 ? "it was" : "they were") + " compiled from");
                if (!nested.isEmpty()) notes.add(classes(nested) + of + "not judged, as " + (nested.size() == 1 ? "it is a nested, local or anonymous class" : "they are nested, local or anonymous classes")
                        + ": the check judges the top-level class of a test file only");
                if (!astray.isEmpty()) notes.add(classes(astray) + of + "not judged, as no test file of " + (astray.size() == 1 ? "its" : "their") + " name is in the folder of "
                        + (astray.size() == 1 ? "its" : "their") + " package (a source that declares another package than its folder is compiled there)");
                if (!linked.isEmpty()) notes.add(classes(linked) + of + "not judged, as " + (linked.size() == 1 ? "its test file is a link" : "their test files are links")
                        + ", which the check does not read through");
                if (!hidden.isEmpty()) notes.add(classes(hidden) + of + "not judged, as a class between " + (hidden.size() == 1 ? "it" : "each") + " and the class of that file "
                        + "has no test file of its name that is not a link");
                if (!unnamed.isEmpty()) notes.add(classes(unnamed) + of + "not judged, as the name of " + (unnamed.size() == 1 ? "its file is" : "their files are")
                        + " not one Surefire runs by default (Test*, *Test, *Tests, *TestCase): whether the build runs " + (unnamed.size() == 1 ? "it" : "them")
                        + " another way (Failsafe runs *IT, say) is not known");
                if (!foreign.isEmpty()) notes.add(classes(foreign) + of + "not judged, as " + (foreign.size() == 1 ? "it was" : "they were") + " not compiled from a Java "
                        + "test file: the check judges Java test files only");
                if (!second.isEmpty()) notes.add(classes(second) + of + "not judged, as " + (second.size() == 1 ? "it is a further top-level class" : "they are further top-level "
                        + "classes") + " of a source of another name: the check judges the class of a test file's own name only");
                if (!deep.isEmpty()) notes.add(classes(deep) + of + "not judged, as more than " + maxDepth + " classes are above " + (deep.size() == 1 ? "it" : "each")
                        + " in the compiled tests: whether " + (deep.size() == 1 ? "it extends" : "they extend") + " the class of that file is not known");
                if (!closed.isEmpty()) notes.add(classes(closed) + of + "not judged, as " + (closed.size() == 1 ? "it" : "each") + ", or a class above " + (closed.size() == 1 ? "it" : "each")
                        + ", cannot be read: whether " + (closed.size() == 1 ? "it extends" : "they extend") + " the class of that file is not known");
                List<String> unjudged = new ArrayList<>();
                for (List<String> l : List.of(unread, kept, elsewhere, nameless, nested, astray, linked, hidden, closed, unnamed, foreign, second, deep)) for (String x : l) unjudged.add(x.contains(" (") ? x.substring(0, x.indexOf(" (")) : x);
                String which = "it declares an abstract class, whose tests run only in the classes that extend it, and ";
                if (found.isEmpty() && doubtful != null) return new Heirs(Map.of(), which + "the class file of a test source of its module (" + oneLine(doubtful) + ") was "
                        + "there before the tests were compiled (a test resource, or a step of the build before the compiler, put it there), so the compiler did not write it, "
                        + "and it is not read", List.copyOf(notes));
                if (found.isEmpty() && !elsewhere.isEmpty()) return new Heirs(Map.of(), which + "the class that extends it in a test file of its module was compiled from another "
                        + "source, so it is not judged under that file", List.copyOf(notes));
                if (found.isEmpty() && !nameless.isEmpty()) return new Heirs(Map.of(), which + "the class files of the classes that extend it do not name their source (the "
                        + "tests are compiled without source names), so the check cannot tell which file each was compiled from, and none is judged", List.copyOf(notes));
                if (found.isEmpty() && !unjudged.isEmpty()) return new Heirs(Map.of(), which + (any ? "no class that extends it is judged (Not checked says why for each)"
                        : "whether a class of its module extends it is not known for each (Not checked says which)"), List.copyOf(notes));
                if (!any) return Heirs.none(which + "no test class of its module extends it (a class of another module is not looked for)");
                if (found.size() > MAX_HEIRS) return Heirs.none(which + found.size() + " test files of its module extend it, more than the " + MAX_HEIRS + " the check runs "
                        + "for one file");
                if (unsafe) return Heirs.none(which + "a test file of its module that extends it has a name with characters that cannot be passed to Maven safely, so none "
                        + "of them is run");
                return new Heirs(found, null, List.copyOf(notes), true, unjudged.isEmpty() ? null : String.join(", ", unjudged.subList(0, Math.min(3, unjudged.size())))
                        + (unjudged.size() > 3 ? " and " + (unjudged.size() - 3) + " more" : ""));
            } catch (IOException e) {
                return Heirs.none("a compiled class or a test source of its module cannot be read (" + oneLine(e.getMessage()) + "), so whether a class that extends it "
                        + "runs its tests is not known");
            }
        }

        private static String classes(List<String> names) {
            return "the class " + (names.size() == 1 ? "file " : "files ") + String.join(", ", names);
        }

        // The compiled test classes of a module, never through a link.
        private static Path compiled(Path checkout, String module) {
            Path target = checkout.resolve(module).resolve("target"), dir = target.resolve("test-classes");
            if (!Files.isDirectory(target, NOFOLLOW) || !Files.isDirectory(dir, NOFOLLOW) || !inside(checkout, dir)) return null;
            return dir;
        }

        private static ClassFile read(Path compiled, String name, Map<String, ClassFile> cache, Set<String> early) throws IOException {
            ClassFile c = cache.get(name);
            if (c != null) return c;
            String rel = name + ".class";
            try {
                if (early.contains(rel)) throw new IOException("it was there before the tests were compiled (a test resource, or a step of the build before the "
                        + "compiler, put it there), so the compiler did not write it");
                Path at = compiled;
                for (Path part : Path.of(rel)) {
                    at = at.resolve(part);
                    if (Files.isSymbolicLink(at)) throw new IOException("it is reached through a link");
                }
                c = ClassFile.read(compiled.resolve(rel));
                if (!c.name().equals(name)) throw new IOException("it names itself as another class");
                if (c.superName() != null && !internal(c.superName())) throw new IOException("it names its superclass in a way no compiler writes");
            } catch (IOException e) {
                throw new IOException(rel + ": " + e.getMessage());
            }
            cache.put(name, c);
            return c;
        }

        // A class's name as a class file writes it: parts of letters, digits, _ and $, between single slashes, at most MAX_NAME characters. A loop, so
        // that a name of any length costs no more than its length.
        static boolean internal(String name) {
            if (name.isEmpty() || name.length() > MAX_NAME) return false;
            boolean start = true;
            for (int i = 0; i < name.length(); i++) {
                char c = name.charAt(i);
                if (c == '/') {
                    if (start) return false;
                    start = true;
                } else if (Character.isLetterOrDigit(c) || c == '_' || c == '$') start = false;
                else return false;
            }
            return !start;
        }

        private static List<String> sources(Path checkout, String root) throws IOException {
            Path dir = checkout.resolve(root);
            if (!Files.isDirectory(dir, NOFOLLOW) || !inside(checkout, dir)) return List.of();
            List<String> out = new ArrayList<>();
            Proc.Budget budget = Proc.budget();
            try (Stream<Path> s = Files.walk(dir)) {
                for (java.util.Iterator<Path> it = s.iterator(); it.hasNext(); ) {
                    if (budget != null && budget.spent()) throw new IOException("the time ran out while its test sources were read");
                    Path p = it.next();
                    if (!sdlc.util.Fs.name(p).endsWith(".java") || !Files.isRegularFile(p, NOFOLLOW)) continue;
                    if (out.size() >= MAX_SOURCES) throw new IOException("there are more than " + MAX_SOURCES + " test sources");
                    out.add(dir.relativize(p).toString().replace('\\', '/'));
                }
            } catch (java.io.UncheckedIOException e) {
                throw new IOException("a folder of its test sources cannot be opened");
            }
            java.util.Collections.sort(out);
            return out;
        }

        // A path or a name read from the build is shown on one line, without control or format characters.
        static String oneLine(String text) {
            String s = String.valueOf(text).replaceAll("[\\p{Cc}\\p{Cf}\\p{Zl}\\p{Zp}]", "?");
            return s.length() > 300 ? s.substring(0, 300) + "..." : s;
        }

        private static List<String> command(List<String> launcher, boolean quiet, String within, List<String> files, List<String> before, List<String> after) {
            List<String> cmd = new ArrayList<>(launcher);
            cmd.add("-B");
            if (quiet) cmd.add("-q");
            cmd.addAll(List.of("-ntp", "-Dtest=" + String.join(",", files.stream().map(Runners::jvmClass).toList()),
                    "-Dsurefire.failIfNoSpecifiedTests=false", "-DfailIfNoTests=false"));
            if (!within.isEmpty()) cmd.addAll(List.of("-pl", within, "-am"));
            cmd.addAll(before);
            cmd.add("test");
            cmd.addAll(after);
            return cmd;
        }

        private static final Pattern STOPPED_AT_FAILURE = Pattern.compile("maven-surefire-plugin:[^\\n]*There are test failures");
        private static final Pattern TWO_AGENTS = Pattern.compile("duplicate class definition for java\\.lang\\.\\$JaCoCo");
        private static final Pattern NO_PLUGIN = Pattern.compile("jacoco-maven-plugin.*(could not be resolved|Cannot access|offline mode|Plugin not found|not found in)|"
                + "(could not be resolved|Cannot access|Plugin not found).*jacoco-maven-plugin");
        private static final Pattern UNSAFE_PATH = Pattern.compile(".*[\"&|<>^%!,=;'`$\\s].*");
        private static final Pattern NAMES_JACOCO = Pattern.compile("<artifactId>\\s*jacoco-maven-plugin\\s*</artifactId>");
        private static final Pattern PLUGIN_NAME = Pattern.compile("org\\.jacoco:jacoco-maven-plugin(:[\\w.-]{1,40}){0,3}");
        private static final Pattern SKIP_FLAG = Pattern.compile("-D(skipTests|maven\\.test\\.skip)(=true)?(?=\\s|$)");
        private static final Pattern SKIP_POM = Pattern.compile("<(skipTests|maven\\.test\\.skip)>\\s*true\\s*</");
        private static final Pattern PROFILES = Pattern.compile("(?s)<profiles>.*?</profiles>");

        @Override
        public boolean measuresLines() {
            return true;
        }

        @Override
        public String coverage(Path checkout, String module, List<String> files, int timeoutSeconds, String session) {
            if (!module.isEmpty() && !PLAIN.matcher(module).matches() || files.stream().anyMatch(f -> !PLAIN.matcher(jvmClass(f)).matches())) {
                return "the module folder or a test file's name has characters that cannot be passed to Maven safely";
            }
            String root = reactorRoot(checkout, module);
            String within = root.isEmpty() ? module : module.equals(root) ? "" : module.substring(root.length() + 1);
            List<String> launcher = launcher(checkout, root, "mvnw", "mvnw.cmd", "mvn", "-v");
            if (launcher == null) return "Maven is not available (no mvnw in the repository, no mvn on the PATH)";
            if (!inside(checkout, checkout.resolve(module))) return "the module folder in the copy is a link out of it";
            Path data;
            try {
                data = Files.createTempDirectory(checkout.resolve(module), "sdlc-lines-");
            } catch (IOException e) {
                return "no folder for JaCoCo's data in the copy (" + e.getMessage() + ")";
            }
            Path exec = data.resolve("jacoco.exec");
            if (UNSAFE_PATH.matcher(exec.toString()).matches()) return "the copy's folder has characters that cannot be passed to Maven safely";
            String goal = jacoco(checkout, module, root);
            // not quiet: Maven's log says what the agent and the report did, which the check reads in place of the build's settings
            List<String> cmd = command(launcher, false, within, files, List.of("-Djacoco.destFile=" + exec, "-Djacoco.dataFile=" + exec, "-Djacoco.append=true", "-Djacoco.sessionId=" + session, "-Dmaven.test.failure.ignore=true",
                    goal + "prepare-agent"), List.of(goal + "report"));
            java.util.concurrent.atomic.AtomicBoolean doesNotCompile = new java.util.concurrent.atomic.AtomicBoolean(), two = new java.util.concurrent.atomic.AtomicBoolean(),
                    noPlugin = new java.util.concurrent.atomic.AtomicBoolean();
            Lines.Log log = new Lines.Log();
            Proc.Lines seen = (line, endsLine) -> {
                if (DOES_NOT_COMPILE.matcher(line).find()) doesNotCompile.set(true);
                if (TWO_AGENTS.matcher(line).find()) two.set(true);
                if (NO_PLUGIN.matcher(line).find()) noPlugin.set(true);
                log.accept(line, endsLine);
            };
            Proc p = Proc.runBuild(checkout.resolve(root), Map.of(), timeoutSeconds, seen, seen, cmd.toArray(new String[0]));
            String text = p.out() + "\n" + p.err();
            if (p.code() == 124) return "the run timed out after " + timeoutSeconds + " s";
            if (two.get()) return "two JaCoCo agents ran in one test JVM, the check's and one more, and JaCoCo cannot run twice there (the log says: duplicate class definition for java.lang.$JaCoCo)";
            // the check's -Dmaven.test.failure.ignore=true is a user property: a build that sets testFailureIgnore false itself stops at a failing test, before the report goal;
            // the tests compiled then, whatever a test printed
            if (p.code() != 0 && STOPPED_AT_FAILURE.matcher(text).find()) {
                return "a test failed and Maven stopped there (Maven exit " + p.code() + ": There are test failures), so JaCoCo's report was not made; the build's own Surefire settings "
                        + "(testFailureIgnore false, say) win over the check's -Dmaven.test.failure.ignore=true";
            }
            // a test may print these words and pass: they are taken only where Maven failed
            if (p.code() != 0 && doesNotCompile.get()) return "the code or the tests do not compile";
            if (p.code() == 127) return "Maven could not be started (" + tail(text, 1) + ")";
            if (p.code() != 0 && noPlugin.get()) return "Maven could not get the JaCoCo plugin " + pluginNamed(text) + " (" + said(why(text)) + ")";
            if (p.code() != 0) return "the run failed (Maven exit " + p.code() + ": " + said(firstError(text)) + ")";
            Path report = checkout.resolve(module).resolve(Lines.REPORT);
            return Lines.observed(log, exec.toString(), session, Files.isRegularFile(exec, java.nio.file.LinkOption.NOFOLLOW_LINKS),
                    Files.isRegularFile(report, java.nio.file.LinkOption.NOFOLLOW_LINKS), (module.isEmpty() ? "" : module + "/") + Lines.REPORT, skipsTests(checkout, module, root),
                    new java.util.TreeSet<>(files.stream().map(Runners::jvmClass).toList()));
        }

        // Maven's first error, and where it ends in a colon, the line after it that says why.
        private static String why(String text) {
            String[] lines = text.split("\\R");
            for (int i = 0; i < lines.length; i++) {
                String l = lines[i].strip();
                if (!l.startsWith("[ERROR]") || l.substring(7).isBlank()) continue;
                l = l.substring(7).strip();
                if (l.endsWith(":") && i + 1 < lines.length && lines[i + 1].strip().startsWith("[ERROR]")) {
                    String next = lines[i + 1].strip().substring(7).strip();
                    if (!next.isEmpty() && !next.startsWith("->")) l = next;
                }
                return l.length() > 300 ? l.substring(0, 300) + "..." : l;
            }
            return firstError(text);
        }

        private static String said(String reason) {
            return reason == null || reason.isBlank() ? "it said nothing" : reason;
        }

        private static String pluginNamed(String text) {
            java.util.regex.Matcher m = PLUGIN_NAME.matcher(text);
            String best = "org.jacoco:jacoco-maven-plugin";
            for (int n = 0; n < 200 && m.find(); n++) if (m.group().length() > best.length()) best = m.group();
            return best;
        }

        // Where the build's settings say its tests are skipped: Maven's own options file, MAVEN_ARGS and MAVEN_OPTS, the poms from the module up to the root.
        private static String skipsTests(Path checkout, String module, String root) {
            for (String dir = root; ; dir = dir.contains("/") ? dir.substring(0, dir.lastIndexOf('/')) : "") {
                Path config = checkout.resolve(dir).resolve(".mvn/maven.config");
                String said = read(config);
                if (said != null && SKIP_FLAG.matcher(said).find()) return SKIP_FLAG.matcher(said).results().findFirst().map(r -> r.group()).orElse("") + " in "
                        + (dir.isEmpty() ? "" : dir + "/") + ".mvn/maven.config";
                if (dir.isEmpty()) break;
            }
            for (String name : List.of("MAVEN_ARGS", "MAVEN_OPTS")) {
                String v = Proc.ENV.containsKey(name) ? Proc.ENV.get(name) : System.getenv(name);
                if (v != null && SKIP_FLAG.matcher(v).find()) return name + " sets " + SKIP_FLAG.matcher(v).results().findFirst().map(r -> r.group()).orElse("");
            }
            String pom = pomSays(checkout, module, root, SKIP_POM);
            return pom == null ? null : "skipTests or maven.test.skip set in " + pom + ", outside a profile";
        }

        // The first pom from the module up to the root that has the text outside comments and outside its profiles, which may be off.
        private static String pomSays(Path checkout, String module, String root, Pattern text) {
            for (String dir = module; ; dir = dir.contains("/") ? dir.substring(0, dir.lastIndexOf('/')) : "") {
                String pom = read(checkout.resolve(dir).resolve("pom.xml"));
                if (pom != null && text.matcher(PROFILES.matcher(Integrity.withoutComments(pom)).replaceAll("")).find()) return (dir.isEmpty() ? "" : dir + "/") + "pom.xml";
                if (dir.equals(root) || dir.isEmpty()) break;
            }
            return null;
        }

        private static String read(Path file) {
            try {
                return Files.isRegularFile(file, java.nio.file.LinkOption.NOFOLLOW_LINKS) && Files.size(file) <= 4L << 20 ? Files.readString(file) : null;
            } catch (IOException | RuntimeException e) {
                return null;
            }
        }

        // Where a pom names the plugin, the goals are given without a version, so that Maven takes the build's own.
        private static String jacoco(Path checkout, String module, String root) {
            for (String dir = module; ; dir = dir.contains("/") ? dir.substring(0, dir.lastIndexOf('/')) : "") {
                String pom = read(checkout.resolve(dir).resolve("pom.xml"));
                if (pom != null && NAMES_JACOCO.matcher(Integrity.withoutComments(pom)).find()) return "org.jacoco:jacoco-maven-plugin:";
                if (dir.equals(root) || dir.isEmpty()) break;
            }
            return "org.jacoco:jacoco-maven-plugin:" + Lines.JACOCO + ":";
        }

        static String reactorRoot(Path checkout, String module) {
            String dir = module;
            while (!dir.isEmpty()) {
                String listedBy = null;
                String above = dir;
                while (!above.isEmpty() && listedBy == null) {
                    above = above.contains("/") ? above.substring(0, above.lastIndexOf('/')) : "";
                    Path pom = checkout.resolve(above).resolve("pom.xml");
                    if (!Files.isRegularFile(pom)) continue;
                    String rel = above.isEmpty() ? dir : dir.substring(above.length() + 1);
                    try {
                        if (Pattern.compile("<module>\\s*(\\./)?" + Pattern.quote(rel) + "/?\\s*</module>").matcher(Integrity.withoutComments(Files.readString(pom))).find()) listedBy = above;
                    } catch (IOException e) {
                    }
                }
                if (listedBy == null) break;
                dir = listedBy;
            }
            return dir;
        }

    }

    // The build's wrapper, looked for from the build's root up to the top of the checkout; else the command on the PATH, where it answers.
    private static List<String> launcher(Path checkout, String root, String wrapper, String windowsWrapper, String command, String version) {
        String name = Proc.WINDOWS ? windowsWrapper : wrapper;
        for (Path dir = checkout.resolve(root); dir != null && dir.startsWith(checkout); dir = dir.getParent()) {
            Path found = dir.resolve(name);
            if (Files.isRegularFile(found)) return Proc.WINDOWS ? List.of("cmd", "/c", found.toString()) : List.of("sh", found.toString());
        }
        List<String> onPath = Proc.WINDOWS ? List.of("cmd", "/c", command) : List.of(command);
        List<String> probe = new ArrayList<>(onPath);
        probe.add(version);
        return Proc.runWithEnv(checkout, Map.of(), null, 60, probe.toArray(new String[0])).ok() ? onPath : null;
    }

    static final class Gradle implements Runner {
        private static final String RESULTS = "build/test-results/test", BUILT = "build/classes/java/test";
        private static final Pattern DOES_NOT_COMPILE = Pattern.compile("^> Compilation failed; see the compiler");
        private static final int SAID = 260;

        // Run with --init-script: in the build Gradle was started for, the task test of the project in the folder named by -p (or the folder it was
        // started in), and of no other project. A task name alone would also run it in every project below that one. Gradle's JUnit XML names a
        // JUnit 5 test by its display name, which need not hold its method; a listener of that task writes, for each test it ran, its class, its
        // name (which holds the method: "even(int)[1]", "halves()"), its display name and its result, as a line of JSON, to the file that the
        // system property sdlc.check.account names. It changes no test, their order or their results.
        static final String INIT = """
                // sdlc check: the task test of the project in the folder Gradle was started for, and of no other project; and an account of its tests
                class SdlcCheckAccount implements org.gradle.api.tasks.testing.TestListener {
                    void beforeSuite(org.gradle.api.tasks.testing.TestDescriptor d) { }
                    void afterSuite(org.gradle.api.tasks.testing.TestDescriptor d, org.gradle.api.tasks.testing.TestResult r) { }
                    void beforeTest(org.gradle.api.tasks.testing.TestDescriptor d) { }
                    synchronized void afterTest(org.gradle.api.tasks.testing.TestDescriptor d, org.gradle.api.tasks.testing.TestResult r) {
                        def to = System.getProperty('sdlc.check.account')
                        if (to == null) return
                        def line = groovy.json.JsonOutput.toJson([className: d.className, name: d.name, displayName: d.displayName, result: r.resultType.name()])
                        new File(to).append(line + '\\n', 'UTF-8')
                    }
                }
                if (gradle.parent == null) {
                    def asked = gradle.startParameter.currentDir.canonicalFile
                    gradle.projectsLoaded { g ->
                        def project = g.rootProject.allprojects.find { it.projectDir.canonicalFile == asked }
                        if (project == null) throw new GradleException("sdlc check: no project of this build is in the folder " + asked)
                        def names = new ArrayList<String>(g.startParameter.taskNames)
                        if (names.isEmpty() || names[0] != 'test') throw new GradleException("sdlc check: the run does not begin with the task test")
                        names[0] = (project.path == ':' ? '' : project.path) + ':test'
                        g.startParameter.taskNames = names
                        project.tasks.withType(Test).matching { it.name == 'test' }.configureEach { addTestListener(new SdlcCheckAccount()) }
                    }
                }
                """;

        @Override
        public String name() {
            return "Gradle test";
        }

        @Override
        public boolean runs(Path checkout, String path) {
            return builtBy(checkout, path, false);
        }

        @Override
        public boolean support(String path) {
            return path.contains("src/test/");
        }

        // The folder of a test file's project: the one that holds its src/test/java.
        private static String module(String path) {
            String dir = path.substring(0, path.indexOf(JVM_ROOT));
            return dir.endsWith("/") ? dir.substring(0, dir.length() - 1) : dir;
        }

        // The folder Gradle starts in: the nearest one at or above the module with a settings file; with none, the module itself.
        static String root(Path checkout, String module) {
            for (String dir = module; ; dir = dir.contains("/") ? dir.substring(0, dir.lastIndexOf('/')) : "") {
                Path d = checkout.resolve(dir);
                if (Files.isRegularFile(d.resolve("settings.gradle")) || Files.isRegularFile(d.resolve("settings.gradle.kts"))) return dir;
                if (dir.isEmpty()) return module;
            }
        }

        @Override
        public void forgetBuilt(Path checkout, List<String> files) {
            for (String f : files) {
                if (!f.contains(JVM_ROOT)) continue;
                Path dir = checkout.resolve(module(f)).resolve(BUILT);
                if (inside(checkout, dir)) deleteTree(dir);
            }
        }

        @Override
        public boolean runsAlone() {
            return true;
        }

        @Override
        public Alone alone(String file, JUnitXml.Case c) {
            return javaAlone(jvmClass(file), c, "Gradle", ".");
        }

        @Override
        public FileRun runAlone(Path checkout, String file, String filter, int timeoutSeconds) {
            FileRun r = run(checkout, List.of(file), timeoutSeconds, filter).get(file);
            return r == null ? FileRun.failed("gave no result") : r;
        }

        @Override
        public Map<String, FileRun> run(Path checkout, List<String> files, int timeoutSeconds) {
            return run(checkout, files, timeoutSeconds, null);
        }

        private Map<String, FileRun> run(Path checkout, List<String> files, int timeoutSeconds, String filter) {
            Map<String, FileRun> out = new LinkedHashMap<>();
            Map<String, List<String>> byModule = new LinkedHashMap<>();
            for (String f : files) {
                if (!f.contains(JVM_ROOT)) out.put(f, FileRun.failed("is not under " + JVM_ROOT));
                else byModule.computeIfAbsent(module(f), k -> new ArrayList<>()).add(f);
            }
            for (Map.Entry<String, List<String>> m : byModule.entrySet()) {
                String module = m.getKey();
                Path reports = checkout.resolve(module).resolve(RESULTS);
                String refused = !module.isEmpty() && (!PLAIN.matcher(module).matches() || module.contains("/-")) ? "its module folder has characters that cannot be passed to Gradle safely"
                        : m.getValue().stream().anyMatch(f -> !PLAIN.matcher(jvmClass(f)).matches()) ? "a test file's name has characters that cannot be passed to Gradle safely"
                        : !clear(checkout, reports) ? "old test reports could not be removed, so a new result could not be told from an old one" : null;
                if (refused != null) {
                    for (String f : m.getValue()) out.put(f, FileRun.failed("was not run: " + refused));
                    continue;
                }
                String root = root(checkout, module);
                List<String> launcher = launcher(checkout, root, "gradlew", "gradlew.bat", gradleCommand, "--version");
                if (launcher == null) {
                    for (String f : m.getValue()) out.put(f, FileRun.failed("Gradle is not available (no gradlew in the repository, no gradle on the PATH)"));
                    continue;
                }
                Path tmp;
                try {
                    tmp = Files.createTempDirectory("sdlc-gradle");
                    Files.writeString(tmp.resolve("sdlc-check.gradle"), INIT);
                } catch (IOException e) {
                    for (String f : m.getValue()) out.put(f, FileRun.failed("no temporary file: " + e.getMessage()));
                    continue;
                }
                try {
                    List<String> cmd = new ArrayList<>(launcher);
                    cmd.addAll(List.of("--no-daemon", "--console=plain", "-q", "--no-build-cache", "--init-script", tmp.resolve("sdlc-check.gradle").toString(),
                            "-Dsdlc.check.account=" + tmp.resolve("account.jsonl")));
                    if (!module.equals(root)) cmd.addAll(List.of("-p", root.isEmpty() ? module : module.substring(root.length() + 1)));
                    cmd.add("test");
                    for (String t : filter != null ? List.of(filter) : m.getValue().stream().map(Runners::jvmClass).toList()) cmd.addAll(List.of("--tests", t));
                    java.util.concurrent.atomic.AtomicBoolean doesNotCompile = new java.util.concurrent.atomic.AtomicBoolean();
                    Proc.Lines seen = (line, endsLine) -> {
                        if (DOES_NOT_COMPILE.matcher(line.strip()).find()) doesNotCompile.set(true);
                    };
                    Proc p = Proc.runBuild(checkout.resolve(root), Map.of(), timeoutSeconds, seen, seen, cmd.toArray(new String[0]));
                    if (p.code() == 124) {
                        for (String f : m.getValue()) out.put(f, FileRun.timedOut(timeoutSeconds));
                        continue;
                    }
                    List<JUnitXml.Case> cases = new ArrayList<>();
                    String unreadable = null;
                    int read = 0;
                    if (Files.exists(reports) && !inside(checkout, reports)) unreadable = "the report folder is a link out of the checkout";
                    else {
                        try {
                            read = readReports(reports, cases);
                        } catch (IOException e) {
                            unreadable = e.getMessage();
                        }
                    }
                    Account account = Account.read(tmp.resolve("account.jsonl"));
                    String text = p.out() + "\n" + p.err();
                    List<String> wrong = wentWrong(text);
                    boolean noTests = wrong.size() == 1 && wrong.get(0).contains("No tests found for given includes");
                    boolean testsRan = p.code() == 0 || noTests || wrong.size() == 1 && wrong.get(0).contains("There were failing tests");
                    for (String f : m.getValue()) {
                        List<JUnitXml.Case> mine = ofClass(cases, jvmClass(f));
                        if (!mine.isEmpty()) out.put(f, setUpStopped(checkout, f, account.named(jvmClass(f), mine)));
                        else if (unreadable != null) out.put(f, FileRun.failed("its report cannot be read (" + unreadable + ")"));
                        else if (doesNotCompile.get()) out.put(f, FileRun.broken(Witness.DOES_NOT_COMPILE));
                        else if (p.code() == 127) out.put(f, FileRun.failed("Gradle could not be started (" + tail(text, 1) + ")"));
                        else if (noTests || testsRan && read > 0) out.put(f, new FileRun(List.of(), null));
                        else if (testsRan) out.put(f, FileRun.failed("gave no result: Gradle " + (p.code() == 0 ? "ended without an error" : "says tests failed") + " but wrote no test report in "
                                + (module.isEmpty() ? "" : module + "/") + RESULTS + ", where the check reads it (a build that writes its test reports elsewhere, or not as JUnit XML, is not read)"));
                        else out.put(f, FileRun.failed("did not run (Gradle exit " + p.code() + ": " + bounded(wrong.isEmpty() ? tail(text, 2).replaceAll("\\s+", " ") : wrong.get(0)) + ")"));
                    }
                } finally {
                    deleteTree(tmp);
                }
            }
            return out;
        }

        static final String CLASS_METHOD = "classMethod", INITIALIZATION_ERROR = "initializationError";
        // a method declared with that name: a type and then the name, in the file's code, so not a call of it and not a comment or a string that holds it
        private static final Pattern DECLARES_CLASS_METHOD = Pattern.compile(
                "(?<![\\w.$])(?!(?:return|new|else|throw|assert|yield|case)\\b)[A-Za-z_$][\\w$.]*(?:<[^;{}()]*>)?(?:\\s*\\[\\s*\\])*\\s+classMethod\\s*\\(");

        // Gradle's own JUnit 4 runner (useJUnit()) reports a class whose @BeforeClass failed as a failed case named "classMethod" in place of its tests,
        // where JUnit 4 and the vintage engine say "initializationError"; a failed @AfterClass is a failed "classMethod" beside the tests that ran, and a
        // test method may have that name. So a class's first case is named as JUnit 4 names a class it could not set up only where every case of the
        // class is a failed "classMethod" and the test file declares no method of that name; a test method of that name it inherits is not told apart.
        static FileRun setUpStopped(Path checkout, String file, FileRun run) {
            if (run.problem() != null || run.cases().stream().noneMatch(c -> c.name().equals(CLASS_METHOD))) return run;
            Map<String, List<JUnitXml.Case>> bySuite = new LinkedHashMap<>();
            for (JUnitXml.Case c : run.cases()) bySuite.computeIfAbsent(c.suite(), k -> new ArrayList<>()).add(c);
            Set<String> stopped = new java.util.HashSet<>();
            for (Map.Entry<String, List<JUnitXml.Case>> e : bySuite.entrySet()) {
                if (e.getValue().stream().allMatch(c -> c.name().equals(CLASS_METHOD) && (c.status() == JUnitXml.Status.FAILED || c.status() == JUnitXml.Status.ERRORED))) {
                    stopped.add(e.getKey());
                }
            }
            if (stopped.isEmpty() || declaresClassMethod(checkout, file)) return run;
            List<JUnitXml.Case> cases = new ArrayList<>();
            for (JUnitXml.Case c : run.cases()) {
                boolean first = stopped.remove(c.suite());
                cases.add(first ? new JUnitXml.Case(c.suite(), INITIALIZATION_ERROR, c.status(), c.type(), c.message(), c.retried(), c.frame()) : c);
            }
            return new FileRun(cases, run.problem(), run.broken(), run.retriesUnknown(), run.timedOut(), run.alone(), run.unloaded());
        }

        // true also where the file cannot be read: then a "classMethod" is not known not to be a test method
        private static boolean declaresClassMethod(Path checkout, String file) {
            try {
                return DECLARES_CLASS_METHOD.matcher(Integrity.code(Files.readString(checkout.resolve(file)))).find();
            } catch (IOException | RuntimeException e) {
                return true;
            }
        }

        // What Gradle says went wrong: each "* What went wrong:" block of its output, its lines joined.
        private static List<String> wentWrong(String text) {
            List<String> out = new ArrayList<>();
            String[] lines = text.split("\\R");
            for (int i = 0; i < lines.length; i++) {
                if (!lines[i].strip().equals("* What went wrong:")) continue;
                StringBuilder said = new StringBuilder();
                for (int j = i + 1; j < lines.length && !lines[j].isBlank() && !lines[j].startsWith("* "); j++) said.append(said.length() == 0 ? "" : " ").append(lines[j].strip());
                out.add(said.toString());
            }
            return out;
        }

        private static String bounded(String said) {
            return said.length() > SAID ? said.substring(0, SAID) + "..." : said;
        }

        // The check's account of the tests Gradle ran (see INIT), by class; why: why it cannot be used, null when it can.
        record Account(Map<String, List<Ran>> byClass, String why) {
            record Ran(String suite, String name, String display, String result) {}

            private static final long MAX_BYTES = 50L * 1024 * 1024;

            static Account read(Path file) {
                try {
                    if (!Files.isRegularFile(file, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return new Account(Map.of(), "the check's account of the tests Gradle ran is missing");
                    if (Files.size(file) > MAX_BYTES) return new Account(Map.of(), "the check's account of the tests Gradle ran is larger than " + (MAX_BYTES >> 20) + " MB");
                    Map<String, List<Ran>> out = new LinkedHashMap<>();
                    for (String line : Files.readAllLines(file, java.nio.charset.StandardCharsets.UTF_8)) {
                        if (line.isBlank()) continue;
                        if (!(sdlc.util.Json.parseStrict(line) instanceof Map<?, ?> m) || !(m.get("className") instanceof String cls) || !(m.get("name") instanceof String name)
                                || !(m.get("displayName") instanceof String display) || !(m.get("result") instanceof String result)) {
                            throw new IllegalArgumentException("a line without a class, a name, a display name or a result");
                        }
                        out.computeIfAbsent(cls, k -> new ArrayList<>()).add(new Ran(cls, name, display, result));
                    }
                    return new Account(out, null);
                } catch (IOException | RuntimeException e) {
                    return new Account(Map.of(), "the check's account of the tests Gradle ran cannot be read (" + e.getMessage() + ")");
                }
            }

            // The cases of a file's class, each named as its test is in the account, by its method, as Surefire names it ("even(int)[1]", "halves").
            // A case is matched by its class, its reported (display) name and how it ended; where tests of more than one method share all three, their
            // cases must be alike, so that which is which changes nothing. Where a case cannot be named so for certain, the file has no result.
            FileRun named(String cls, List<JUnitXml.Case> cases) {
                String no = why;
                JUnitXml.Case[] out = new JUnitXml.Case[cases.size()];
                if (no == null) {
                    Map<String, List<Ran>> ran = new LinkedHashMap<>();
                    for (Map.Entry<String, List<Ran>> e : byClass.entrySet()) {
                        if (!e.getKey().equals(cls) && !e.getKey().startsWith(cls + "$")) continue;
                        for (Ran r : e.getValue()) ran.computeIfAbsent(r.suite() + "\n" + r.display() + "\n" + r.result(), k -> new ArrayList<>()).add(r);
                    }
                    long listed = ran.values().stream().mapToLong(List::size).sum();
                    Map<String, List<Integer>> reported = new LinkedHashMap<>();
                    for (int i = 0; i < cases.size(); i++) {
                        JUnitXml.Case c = cases.get(i);
                        reported.computeIfAbsent(c.suite() + "\n" + c.name() + "\n" + ended(c), k -> new ArrayList<>()).add(i);
                    }
                    if (listed != cases.size()) no = "Gradle's report lists " + cases.size() + " tests of the class and the check's account of the tests it ran " + listed;
                    for (Map.Entry<String, List<Integer>> g : reported.entrySet()) {
                        if (no != null) break;
                        List<Integer> at = g.getValue();
                        JUnitXml.Case first = cases.get(at.get(0));
                        List<Ran> rs = ran.getOrDefault(g.getKey(), List.of());
                        if (rs.size() != at.size()) {
                            no = "the check's account of the tests Gradle ran does not list as often as its report the test reported as " + first.name();
                            break;
                        }
                        List<String> names = rs.stream().map(Ran::name).sorted().toList();
                        boolean alike = at.stream().map(cases::get).allMatch(c -> c.type().equals(first.type()) && c.message().equals(first.message()));
                        if (names.stream().distinct().count() > 1 && !alike) {
                            no = "tests of more than one method that Gradle reports as " + first.name() + " ended differently, so which is which is not known";
                            break;
                        }
                        for (int i = 0; i < at.size(); i++) {
                            JUnitXml.Case c = cases.get(at.get(i));
                            out[at.get(i)] = new JUnitXml.Case(c.suite(), surefire(names.get(i)), c.status(), c.type(), c.message(), c.retried(), c.frame());
                        }
                    }
                }
                if (no != null) return FileRun.failed("gave no result: the method of each test Gradle reported is not known (" + no + "), and Gradle names a test by its display name");
                return new FileRun(List.of(out), null);
            }

            private static String ended(JUnitXml.Case c) {
                return switch (c.status()) {
                    case PASSED -> "SUCCESS";
                    case SKIPPED -> "SKIPPED";
                    default -> "FAILURE";
                };
            }

            // Gradle names a JUnit 5 test method "halves()", Surefire "halves"; a run of one ("even(int)[1]") is named alike by both.
            private static String surefire(String name) {
                return name.endsWith("()") && name.indexOf('[') < 0 ? name.substring(0, name.length() - 2) : name;
            }
        }
    }

    static final class Vitest implements Runner {
        private static final Pattern TEST_FILE = Pattern.compile(".*\\.(test|spec)\\.[cm]?[jt]sx?");
        private static final Pattern DID_NOT_LOAD = Pattern.compile("SyntaxError|Failed to load|Failed to resolve import|Cannot find module|Transform failed|Failed to parse source");
        private static final class LoadFailures implements Proc.Lines {
            private final List<String> files;
            private final Set<String> failed;
            private final java.util.ArrayDeque<Set<String>> last = new java.util.ArrayDeque<>();
            private boolean lineOpen;

            LoadFailures(List<String> files, Set<String> failed) {
                this.files = files;
                this.failed = failed;
            }

            @Override
            public synchronized void accept(String text, boolean endsLine) {
                if (!lineOpen) {
                    last.addLast(new java.util.LinkedHashSet<>());
                    if (last.size() > 6) last.removeFirst();
                }
                lineOpen = !endsLine;
                for (String f : files) if (text.contains(f)) last.getLast().add(f);
                if (DID_NOT_LOAD.matcher(text).find()) for (Set<String> named : last) failed.addAll(named);
            }
        }

        // Vitest writes a file or group without tests as a failed case, exactly as it writes a test's own failure.
        static FileRun result(List<JUnitXml.Case> cases, String name, String unreadable, int exit, boolean didNotLoad, String said, Retries retries) {
            List<JUnitXml.Case> mine = cases.stream().filter(c -> slashes(c.suite()).equals(name)).map(Runners::assertionOrError).toList();
            if (!mine.isEmpty()) {
                FileRun r = retries.apply(mine, name);
                String unloaded = retries.unloaded(mine, name);
                return unloaded == null ? r : r.unloaded(unloaded);
            }
            if (unreadable != null) return FileRun.failed("its report cannot be read (" + unreadable + ")");
            if (exit == 127) return FileRun.failed("node could not be started (is Node.js on the PATH?)");
            if (didNotLoad) return FileRun.broken("did not load (vitest exit " + exit + ": " + said + ")");
            return FileRun.failed("gave no result (vitest exit " + exit + ": " + said + ")");
        }

        private static String slashes(String path) {
            return Proc.WINDOWS ? path.replace('\\', '/') : path;
        }

        private static final String RETRIES_TO = "SDLC_VITEST_RETRIES";

        // Vitest's JUnit report writes a test that passed on a retry as an ordinary pass; only result.retryCount tells.
        // The reporter API is onFinished in vitest 3 and earlier, onTestRunEnd later.
        static final String REPORTER = """
                // sdlc check: for each test vitest ran, its file, its name as the JUnit reporter writes it, its state and its retries
                import { writeFileSync } from 'node:fs';
                import { relative } from 'node:path';
                export default class {
                  onInit(ctx) { this.ctx = ctx; }
                  onFinished(files) { this.write(files); }
                  onTestRunEnd(modules) { this.write((modules || []).map((m) => (m && m.task) || m)); }
                  write(files) {
                    const to = process.env.SDLC_VITEST_RETRIES;
                    if (!to) return;
                    const root = this.ctx && this.ctx.config ? this.ctx.config.root : undefined;
                    const tests = [];
                    const count = (n) => (typeof n === 'number' ? n : null);
                    const walk = (t, base, file) => {
                      if (!t) return;
                      const name = base ? base + ' > ' + t.name : String(t.name);
                      if (t.type === 'suite') { for (const c of t.tasks || []) walk(c, name, file); return; }
                      const r = t.result || {};
                      tests.push({ file, name, state: typeof r.state === 'string' ? r.state : null, retryCount: count(r.retryCount), retry: count(t.retry) });
                    };
                    for (const f of files || []) {
                      if (!f) continue;
                      const file = root && f.filepath ? relative(root, f.filepath) : String(f.name);
                      for (const t of f.tasks || []) walk(t, '', file);
                    }
                    writeFileSync(to, JSON.stringify({ tests }));
                  }
                }
                """;

        private static final String NOT_WRITTEN = "vitest did not write the check's account of its tests (its reporter did not load or did not finish)";

        private static final long MAX_RETRIES_BYTES = 50L * 1024 * 1024;

        record Retries(Map<String, Map<String, List<Ran>>> files, String why) {
            record Ran(String state, Long retryCount, Long retry) {}

            static Retries unknown(String why) {
                return new Retries(Map.of(), why);
            }

            static Retries read(Path json) {
                try {
                    if (!Files.isRegularFile(json, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return unknown(NOT_WRITTEN);
                    if (Files.size(json) > MAX_RETRIES_BYTES) return unknown("vitest's account of its tests is larger than " + (MAX_RETRIES_BYTES >> 20) + " MB");
                    Object root = sdlc.util.Json.parseStrict(Files.readString(json));
                    if (!(root instanceof Map<?, ?> top) || !(top.get("tests") instanceof List<?> tests)) throw new IllegalArgumentException("no list of tests");
                    Map<String, Map<String, List<Ran>>> files = new LinkedHashMap<>();
                    JUnitXml.Attributes xml = new JUnitXml.Attributes();
                    for (Object t : tests) {
                        if (!(t instanceof Map<?, ?> m) || !(m.get("file") instanceof String file) || !(m.get("name") instanceof String name)) throw new IllegalArgumentException("a test without its file or name");
                        Object state = m.get("state");
                        if (state != null && !(state instanceof String)) throw new IllegalArgumentException("a state that is not a word");
                        if (name.length() > MAX_NAME) return unknown("vitest's account of its tests names a test longer than " + MAX_NAME + " characters");
                        String reported = asReported(name, xml);
                        if (reported == null) return unknown("vitest's account of its tests names a test that its JUnit report cannot write as XML");
                        files.computeIfAbsent(slashes(file), k -> new LinkedHashMap<>()).computeIfAbsent(reported, k -> new ArrayList<>())
                                .add(new Ran((String) state, count(m.get("retryCount")), count(m.get("retry"))));
                    }
                    return new Retries(files, null);
                } catch (IOException | RuntimeException e) {
                    return unknown("vitest's account of its tests cannot be read (" + e.getMessage() + ")");
                }
            }

            static final int MAX_NAME = 1_000_000;

            // vitest 3 escapeXML: &, ", ', < and > as references, then XML-forbidden characters removed by UTF-16 code unit (a reference may
            // lose its ';'); Node writes a lone surrogate as U+FFFD; an XML parser then normalises the attribute value.
            static String asReported(String name, JUnitXml.Attributes xml) {
                StringBuilder escaped = new StringBuilder(name.length() + 16);
                for (int i = 0; i < name.length(); i++) {
                    char c = name.charAt(i);
                    switch (c) {
                        case '&' -> escaped.append("&amp;");
                        case '"' -> escaped.append("&quot;");
                        case '\'' -> escaped.append("&apos;");
                        case '<' -> escaped.append("&lt;");
                        case '>' -> escaped.append("&gt;");
                        default -> escaped.append(c);
                    }
                }
                String written = wellFormed(discouragedOut(invalidOut(escaped)));
                return xml.read(written);
            }

            private static boolean high(char c) {
                return c >= 0xD800 && c <= 0xDBFF;
            }

            private static boolean low(char c) {
                return c >= 0xDC00 && c <= 0xDFFF;
            }

            private static String invalidOut(CharSequence s) {
                StringBuilder out = new StringBuilder(s.length());
                int n = s.length();
                for (int i = 0; i < n; ) {
                    char c = s.charAt(i);
                    boolean lowNext = i + 1 < n && low(s.charAt(i + 1));
                    if (c <= 0x08 || c == 0x0B || c == 0x0C || (c >= 0x0E && c <= 0x1F) || c >= 0xFFFD) i++;
                    else if (high(c) && !lowNext) i++;
                    else if (!high(c) && lowNext) i += 2;
                    else if (i == 0 && low(c)) i++;
                    else {
                        out.append(c);
                        i++;
                    }
                }
                return out.toString();
            }

            private static String discouragedOut(String s) {
                StringBuilder out = new StringBuilder(s.length());
                int n = s.length();
                for (int i = 0; i < n; ) {
                    char c = s.charAt(i);
                    if ((c >= 0x7F && c <= 0x84) || (c >= 0x86 && c <= 0x9F) || (c >= 0xFDD0 && c <= 0xFDEF)) {
                        i++;
                        continue;
                    }
                    if (high(c) && (c & 0x3F) == 0x3F && i + 1 < n && (s.charAt(i + 1) == 0xDFFE || s.charAt(i + 1) == 0xDFFF)) {
                        if (c != 0xDBFF) {
                            i += 2;
                            continue;
                        }
                        int after = plane16Tail(s, i + 2);
                        if (after >= 0) {
                            i += 2 + after;
                            continue;
                        }
                    }
                    out.append(c);
                    i++;
                }
                return out.toString();
            }

            private static int plane16Tail(String s, int j) {
                if (j >= s.length()) return -1;
                char d = s.charAt(j);
                boolean lowNext = j + 1 < s.length() && low(s.charAt(j + 1));
                if (d != '\n' && d != '\r' && d != 0x2028 && d != 0x2029 && !high(d) && !low(d)) return 1;
                if (high(d)) return lowNext ? 2 : 1;
                return lowNext ? 2 : -1;
            }

            private static String wellFormed(String s) {
                StringBuilder out = null;
                for (int i = 0; i < s.length(); i++) {
                    char c = s.charAt(i);
                    boolean pair = high(c) && i + 1 < s.length() && low(s.charAt(i + 1));
                    if (pair) {
                        if (out != null) out.append(c).append(s.charAt(i + 1));
                        i++;
                        continue;
                    }
                    boolean lone = high(c) || low(c);
                    if (lone && out == null) out = new StringBuilder(s.length()).append(s, 0, i);
                    if (out != null) out.append(lone ? '\uFFFD' : c);
                }
                return out == null ? s : out.toString();
            }

            private static Long count(Object o) {
                if (o == null) return null;
                if (!(o instanceof Double d) || d < 0 || d > 1e9 || d != Math.floor(d)) throw new IllegalArgumentException("a count that is not a whole number");
                return d.longValue();
            }

            private static final Pattern NO_TEST = Pattern.compile("No test suite found in file .*|No test found in suite .*");

            // Vitest reports a file that does not load as one failed case named after the file, and so it would a failed test titled like the file:
            // only the check's account of the tests vitest ran tells them apart (it lists the test, not the file). Without the account, neither is said.
            String unloaded(List<JUnitXml.Case> mine, String file) {
                if (why != null || mine.size() != 1) return null;
                JUnitXml.Case c = mine.get(0);
                boolean failed = c.status() == JUnitXml.Status.FAILED || c.status() == JUnitXml.Status.ERRORED;
                if (!failed || !c.name().equals(c.suite()) || NO_TEST.matcher(c.message().strip()).matches()) return null;
                return files.getOrDefault(file, Map.of()).containsKey(c.name()) ? null : c.message();
            }

            FileRun apply(List<JUnitXml.Case> mine, String file) {
                String unknown = null;
                Map<String, List<Ran>> ran = why == null ? files.getOrDefault(file, Map.of()) : null;
                Map<String, Integer> listed = new java.util.HashMap<>();
                for (JUnitXml.Case c : mine) listed.merge(c.name(), 1, Integer::sum);
                List<JUnitXml.Case> out = new ArrayList<>();
                for (JUnitXml.Case c : mine) {
                    if (c.status() == JUnitXml.Status.SKIPPED) {
                        out.add(c);
                        continue;
                    }
                    if (ran == null) {
                        if (c.status() == JUnitXml.Status.PASSED && unknown == null) unknown = why;
                        out.add(c);
                        continue;
                    }
                    List<Ran> same = ran.getOrDefault(c.name(), List.of());
                    boolean again = same.stream().anyMatch(r -> r.retryCount() != null && r.retryCount() > 0);
                    if (c.status() != JUnitXml.Status.PASSED) {
                        out.add(again ? with(c, c.status(), true) : c);
                        continue;
                    }
                    if (same.isEmpty()) {
                        if (unknown == null) unknown = "vitest's account of its tests does not name a test its JUnit report lists as passed (" + c.name() + ")";
                        out.add(c);
                    } else if (same.size() > listed.get(c.name())) {
                        if (unknown == null) unknown = "vitest's account of its tests names more tests " + c.name() + " than its JUnit report lists";
                        out.add(c);
                    } else if (same.stream().noneMatch(r -> "pass".equals(r.state()))) {
                        if (same.stream().allMatch(r -> r.state() == null || r.state().equals("skip") || r.state().equals("todo"))) out.add(with(c, JUnitXml.Status.SKIPPED, again));
                        else {
                            if (unknown == null) unknown = "vitest's account of its tests and its JUnit report disagree about " + c.name();
                            out.add(c);
                        }
                    } else {
                        if (unknown == null && same.stream().anyMatch(r -> "pass".equals(r.state()) && r.retryCount() == null && r.retry() != null && r.retry() > 0)) {
                            unknown = "this version of vitest does not say whether a test passed only when it ran it again";
                        }
                        out.add(again ? with(c, c.status(), true) : c);
                    }
                }
                return new FileRun(out, null, false, unknown);
            }

            private static JUnitXml.Case with(JUnitXml.Case c, JUnitXml.Status status, boolean retried) {
                boolean skipped = status == JUnitXml.Status.SKIPPED;
                return new JUnitXml.Case(c.suite(), c.name(), status, skipped ? "" : c.type(), skipped ? "" : c.message(), retried, skipped ? "" : c.frame());
            }
        }

        private static final Pattern SUPPORT_DIR = Pattern.compile("(^|.*/)(__tests__|__mocks__|__fixtures__|__snapshots__|fixtures|tests?)/.*");

        @Override
        public String name() {
            return "Vitest";
        }

        @Override
        public boolean runs(Path checkout, String path) {
            return TEST_FILE.matcher(path).matches() && project(checkout, path) != null;
        }

        @Override
        public boolean support(String path) {
            return testSide(path);
        }

        static boolean testSide(String path) {
            return TEST_FILE.matcher(path).matches() || SUPPORT_DIR.matcher(path).matches();
        }

        static boolean testFile(String path) {
            return TEST_FILE.matcher(path).matches();
        }

        private static final Pattern PACKAGES = Pattern.compile("(^|.*/)(package\\.json|package-lock\\.json|npm-shrinkwrap\\.json|yarn\\.lock|pnpm-lock\\.yaml|pnpm-workspace\\.yaml|bun\\.lockb?|\\.npmrc|\\.yarnrc(\\.yml)?|\\.pnpmfile\\.cjs)$");

        private static final List<String> INSTALLS = List.of("dependencies", "devDependencies", "peerDependencies", "optionalDependencies", "bundledDependencies",
                "bundleDependencies", "overrides", "resolutions", "workspaces", "pnpm", "packageManager");

        @Override
        public String sharedBySides(Change change, Path checkout, String file) {
            String project = project(checkout, file);
            if (project == null) return null;
            List<String> packages = new ArrayList<>();
            for (Change.File f : change.files) {
                String path = f.path();
                if (!PACKAGES.matcher(path).matches()) continue;
                String dir = path.contains("/") ? path.substring(0, path.lastIndexOf('/')) : "";
                boolean above = dir.isEmpty() || project.equals(dir) || project.startsWith(dir + "/");
                boolean manifest = path.equals("package.json") || path.endsWith("/package.json");
                if (above ? !manifest || installsDiffer(change, path) : manifest && namedBy(checkout, project, change, path) && installsDiffer(change, path)) packages.add(path);
            }
            if (packages.isEmpty()) return null;
            return "the change touches what is installed (" + packages.get(0) + (packages.size() > 1 ? " and " + (packages.size() - 1) + " more" : "")
                    + ") and both sides ran with the packages installed now, so the side before the change was not without all of it";
        }

        private static boolean installsDiffer(Change change, String path) {
            try {
                return !installs(change.before(path)).equals(installs(change.after(path)));
            } catch (RuntimeException e) {
                return true;
            }
        }

        private static Map<String, Object> installs(String text) {
            Map<String, Object> out = new LinkedHashMap<>();
            if (text == null) return out;
            Map<String, Object> json = sdlc.util.Json.map(sdlc.util.Json.parse(text));
            for (String key : INSTALLS) if (json.containsKey(key)) out.put(key, json.get(key));
            return out;
        }

        private static boolean namedBy(Path checkout, String project, Change change, String path) {
            try {
                String text = change.after(path) != null ? change.after(path) : change.before(path);
                String name = text == null ? "" : sdlc.util.Json.str(sdlc.util.Json.parse(text), "name");
                if (name == null || name.isBlank()) return false;
                Map<String, Object> mine = sdlc.util.Json.map(sdlc.util.Json.parse(Files.readString(checkout.resolve(project).resolve("package.json"))));
                for (String list : List.of("dependencies", "devDependencies", "peerDependencies", "optionalDependencies")) {
                    if (mine.get(list) instanceof Map<?, ?> packages && packages.containsKey(name)) return true;
                }
                for (String list : List.of("bundledDependencies", "bundleDependencies")) {
                    if (mine.get(list) instanceof List<?> packages && packages.contains(name)) return true;
                }
                return false;
            } catch (IOException | RuntimeException e) {
                return true;
            }
        }

        static String project(Path checkout, String path) {
            return nearest(checkout, path, d -> {
                try {
                    Path pkg = d.resolve("package.json");
                    return Files.isRegularFile(pkg) && Files.readString(pkg).contains("\"vitest\"");
                } catch (IOException e) {
                    return false;
                }
            });
        }

        @Override
        public Map<String, FileRun> run(Path checkout, List<String> files, int timeoutSeconds) {
            Map<String, FileRun> out = new LinkedHashMap<>();
            Map<String, List<String>> byProject = new LinkedHashMap<>();
            for (String f : files) {
                String project = project(checkout, f);
                if (project == null) out.put(f, FileRun.failed("no package.json with vitest above it"));
                else byProject.computeIfAbsent(project, k -> new ArrayList<>()).add(f);
            }
            for (Map.Entry<String, List<String>> e : byProject.entrySet()) {
                Path project = checkout.resolve(e.getKey());
                Path entry = dependencies(checkout, e.getKey());
                if (entry == null) {
                    for (String f : e.getValue()) out.put(f, FileRun.failed("vitest is not installed in the repository (run npm install there first)"));
                    continue;
                }
                Path tmp, report, retries;
                try {
                    tmp = Files.createTempDirectory("sdlc-vitest");
                    report = tmp.resolve("report.xml");
                    retries = tmp.resolve("retries.json");
                    Files.writeString(tmp.resolve("retries.mjs"), REPORTER);
                } catch (IOException ex) {
                    for (String f : e.getValue()) out.put(f, FileRun.failed("no temporary file: " + ex.getMessage()));
                    continue;
                }
                try {
                    List<String> cmd = new ArrayList<>(List.of("node", entry.toString(), "run", "--reporter=junit", "--reporter=" + tmp.resolve("retries.mjs"),
                            "--outputFile=" + report));
                    List<String> rel = e.getValue().stream().map(f -> e.getKey().isEmpty() ? f : f.substring(e.getKey().length() + 1)).toList();
                    if (rel.stream().anyMatch(r -> r.startsWith("-"))) {
                        for (String f : e.getValue()) out.put(f, FileRun.failed("was not run: a test file's name starts with a dash"));
                        continue;
                    }
                    cmd.addAll(rel);
                    Set<String> didNotLoad = java.util.concurrent.ConcurrentHashMap.newKeySet();
                    LoadFailures reader = new LoadFailures(rel, didNotLoad);
                    Proc p = Proc.runBuild(project, Map.of("CI", "1", RETRIES_TO, retries.toString()), timeoutSeconds, reader, reader, cmd.toArray(new String[0]));
                    List<JUnitXml.Case> cases = new ArrayList<>();
                    String unreadable = null;
                    if (p.code() == 124) {
                        for (String f : e.getValue()) out.put(f, FileRun.timedOut(timeoutSeconds));
                        continue;
                    }
                    try {
                        if (Files.exists(report) && Files.size(report) > 0) cases.addAll(JUnitXml.read(report));
                    } catch (IOException ex) {
                        unreadable = ex.getMessage();
                    }
                    Retries again = Retries.read(retries);
                    String said = tail(p.out() + "\n" + p.err(), 3).replaceAll("\\s+", " ");
                    for (int i = 0; i < rel.size(); i++) {
                        out.put(e.getValue().get(i), result(cases, rel.get(i), unreadable, p.code(), didNotLoad.contains(rel.get(i)), said, again));
                    }
                } finally {
                    deleteTree(tmp);
                }
            }
            return out;
        }

        static Path dependencies(Path checkout, String project) {
            Path entry = null;
            for (String dir : folders(project)) {
                Path real = Ctx.root.resolve(dir).resolve("node_modules");
                Path link = checkout.resolve(dir).resolve("node_modules");
                if (Files.isDirectory(real)) {
                    try {
                        if (!Files.exists(link, java.nio.file.LinkOption.NOFOLLOW_LINKS)) Files.createSymbolicLink(link, real);
                    } catch (IOException | UnsupportedOperationException e) {
                        return null;
                    }
                    Path candidate = real.resolve("vitest/vitest.mjs");
                    if (entry == null && Files.isRegularFile(candidate)) entry = link.resolve("vitest/vitest.mjs");
                }
            }
            return entry;
        }

        // The folders whose node_modules a test run of the project links, and only these: the project's folder and each folder above it.
        static List<String> folders(String project) {
            List<String> out = new ArrayList<>();
            for (String dir = project; ; dir = dir.contains("/") ? dir.substring(0, dir.lastIndexOf('/')) : "") {
                out.add(dir);
                if (dir.isEmpty()) return out;
            }
        }
    }
}
