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
        if (!Files.exists(dir, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return;
        try (Stream<Path> s = Files.walk(dir)) {
            for (Path p : s.sorted(java.util.Comparator.reverseOrder()).toList()) Files.deleteIfExists(p);
        } catch (IOException e) {
        }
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
            }
            return out;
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
            // a test may print these words and pass: they are taken only where Maven failed
            if (p.code() != 0 && doesNotCompile.get()) return "the code or the tests do not compile";
            if (p.code() == 127) return "Maven could not be started (" + tail(text, 1) + ")";
            if (p.code() != 0 && noPlugin.get()) return "Maven could not get the JaCoCo plugin " + pluginNamed(text) + " (" + said(why(text)) + ")";
            // the check's -Dmaven.test.failure.ignore=true is a user property: a build that sets testFailureIgnore false itself stops at a failing test, before the report goal
            if (p.code() != 0 && STOPPED_AT_FAILURE.matcher(text).find()) {
                return "a test failed and Maven stopped there (Maven exit " + p.code() + ": There are test failures), so JaCoCo's report was not made; the build's own Surefire settings "
                        + "(testFailureIgnore false, say) win over the check's -Dmaven.test.failure.ignore=true";
            }
            if (p.code() != 0) return "the run failed (Maven exit " + p.code() + ": " + said(firstError(text)) + ")";
            String skip = skipsTests(checkout, module, root);
            String noData = skip != null ? "the build skips its tests (" + skip + ")"
                    : "the tests may run without it (Surefire's argLine set without @{argLine}, or forkCount 0), or the build's own JaCoCo settings skip it or write its data elsewhere, "
                            + "or the build skips its tests";
            Path report = checkout.resolve(module).resolve(Lines.REPORT);
            return Lines.observed(log, exec.toString(), session, Files.isRegularFile(exec, java.nio.file.LinkOption.NOFOLLOW_LINKS),
                    Files.isRegularFile(report, java.nio.file.LinkOption.NOFOLLOW_LINKS), (module.isEmpty() ? "" : module + "/") + Lines.REPORT, noData);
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
