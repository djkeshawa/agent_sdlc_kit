package sdlc.check;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;

import sdlc.core.Ctx;
import sdlc.util.Proc;

// Which changed lines of Java code under src/main/java the change's own tests ran: one more run of their module with JaCoCo, after the verdicts.
public final class Lines {
    private Lines() {}

    static final String JACOCO = "0.8.16";
    static final String REPORT = "target/site/jacoco/jacoco.xml";
    static final String NOT_CHECKED = "whether the tests execute the lines the change touches";
    static final String NOT_COUNTED = "the check does not know why for each line; usual causes are comments, blank lines, declarations, a later line of a statement, "
            + "code the compiler drops, and code JaCoCo leaves out by its own rules, such as code with an annotation whose name holds Generated";
    static final String HEADING = "Lines of the change that JaCoCo saw its tests run";
    // JaCoCo records that a line ran at probes after its code: where an exception ends the code first, the line ran and is not recorded (JaCoCo's FAQ)
    static final String NO_RUN = "usual causes are tests that do not run it, a line that ran and threw an exception before JaCoCo recorded it, and code JaCoCo did not watch";
    static final long MAX_REPORT = 100L << 20;
    private static final long MAX_SOURCE = 8L << 20;
    private static final int SHOWN_FILES = 20, SHOWN_RANGES = 10, MAX_DEPTH = 64, MAX_NAMESAKES = 100, MAX_SESSIONS = 1000, MAX_ENTRIES = 200_000, SHOWN_TWINS = 5;
    private static final long WALK_SECONDS = 60;
    private static final java.security.SecureRandom RANDOM = new java.security.SecureRandom();
    static final java.util.function.Supplier<byte[]> SESSION_BYTES = () -> {
        byte[] b = new byte[8];
        RANDOM.nextBytes(b);
        return b;
    };
    private static final String MAIN = "src/main/java/";
    private static final Pattern HUNK = Pattern.compile("^@@ -(\\d{1,9})(?:,(\\d{1,9}))? \\+(\\d{1,9})(?:,(\\d{1,9}))? @@");
    private static final Pattern BINARY = Pattern.compile("^Binary files .+ and (\"b/.*\"|b/.*) differ$");
    private static final Pattern CODE = Pattern.compile(".*\\.(java|kt|kts|groovy|scala|clj|[cm]?[jt]sx?|py|rb|go|rs|cs|php|swift|c|h|cc|cpp|hpp)");
    private static final Pattern JACOCO_DOCTYPE = Pattern.compile("<!DOCTYPE\\s+report\\s+PUBLIC\\s+\"-//JACOCO//DTD Report [0-9.]{1,10}//EN\"\\s+\"report\\.dtd\"\\s*>");
    // A name of the package line is a Java identifier: letters and digits of any script, currency signs, connecting marks.
    private static final String IDENT = "\\p{javaJavaIdentifierStart}\\p{javaJavaIdentifierPart}*";
    private static final Pattern PACKAGE = Pattern.compile("\\bpackage\\s+(" + IDENT + "(?:\\s*\\.\\s*" + IDENT + ")*)\\s*;");
    private static final String OTHER_CODE = "this version measures Java under src/main/java only";
    private static final String GRADLE = "this version measures the lines of Maven builds only";
    private static final String NO_POM = "the folder that holds its src/main/java has no pom.xml of its own, and this version measures only the src/main/java of a Maven module";
    // The caller's GIT_DIFF_OPTS would set the lines of context and GIT_EXTERNAL_DIFF another program: an empty value takes a variable out.
    private static final Map<String, String> DIFF_ENV = Map.of("GIT_DIFF_OPTS", "", "GIT_EXTERNAL_DIFF", "");
    // Renames for this diff only, at git's own default similarity and limit, named so that the caller's git config does not decide them.
    private static final List<String> DIFF = List.of("git", "-c", "core.quotePath=false", "diff", "--unified=0", "--inter-hunk-context=0", "--no-color", "--no-ext-diff",
            "--no-textconv", "--find-renames=50%", "-l1000", "--no-relative", "--src-prefix=a/", "--dst-prefix=b/");

    record Said(List<String> section, List<String> notChecked) {}

    record File(String path, int code, int ran, List<int[]> missed) {}

    // What one added or edited file of the change is to the measurement: every file ends in exactly one of these.
    enum Sort { MEASURED, NOT_MEASURED, OLD_LINE, TEST, NOT_CODE }

    record Place(Sort sort, String module, String why, Runner runner) {}

    record Diff(Map<String, List<int[]>> lines, Set<String> binary) {}

    private static final class Outcome {
        final List<File> files = new ArrayList<>();
        final List<String> noLine = new ArrayList<>();
        final List<String> notMeasured = new ArrayList<>();
        int measured;
        int uncounted;
        boolean unsaid;
    }

    // Nothing in it may stop the report: any exception or error is one line, and the exit code is never touched.
    static Said measure(Change change, List<Runner> runners, java.util.function.Supplier<Path> checkout, int timeoutSeconds) {
        try {
            return said(lines(change, runners, checkout.get(), timeoutSeconds));
        } catch (RuntimeException | Error e) {
            String msg = e.getMessage() == null ? "" : e.getMessage().strip().split("\\R", 2)[0];
            if (msg.length() > 200) msg = msg.substring(0, 200) + "...";
            return new Said(List.of(), List.of(NOT_CHECKED, "the changed lines of Java files: not measured: the measurement stopped on an error ("
                    + e.getClass().getSimpleName() + (msg.isEmpty() ? "" : ": " + msg) + ")"));
        }
    }

    static Said unmeasured() {
        return new Said(List.of(), List.of(NOT_CHECKED));
    }

    // Java under src/main/java of a Maven module is production code here, whatever its folder or its name says; then tests and their support; then other code.
    static Place place(Path checkout, List<Runner> runners, String path) {
        String module = mainModule(checkout, path);
        if (module != null) return new Place(Sort.MEASURED, module, null, null);
        Runner owner = runners.stream().filter(r -> r.runs(checkout, path)).findFirst().orElse(null);
        if (owner != null) return new Place(Sort.TEST, owner.measuresLines() ? pomModule(checkout, path) : null, null, owner);
        if (runners.stream().anyMatch(r -> r.support(path)) || Integrity.testNamed(path)) return new Place(Sort.TEST, null, null, null);
        if (!CODE.matcher(path).matches()) return new Place(Sort.NOT_CODE, null, null, null);
        String build = Runners.nearest(checkout, path, d -> Runners.mavenBuild(d) || Runners.gradleBuild(d));
        if (build != null && !Runners.mavenBuild(checkout.resolve(build))) return new Place(Sort.NOT_MEASURED, null, GRADLE, null);
        if (pomModule(checkout, path) == null) return new Place(Sort.OLD_LINE, null, null, null);
        return new Place(Sort.NOT_MEASURED, null, path.endsWith(".java") && mainAt(path) >= 0 ? NO_POM : OTHER_CODE, null);
    }

    private static Outcome lines(Change change, List<Runner> runners, Path checkout, int timeoutSeconds) {
        Outcome o = new Outcome();
        Map<String, List<String>> mains = new LinkedHashMap<>(), tests = new LinkedHashMap<>(), others = new LinkedHashMap<>();
        Map<String, Runner> testRunner = new LinkedHashMap<>();
        for (String path : placed(change.files)) {
            Place p = place(checkout, runners, path);
            switch (p.sort()) {
                case MEASURED -> mains.computeIfAbsent(p.module(), k -> new ArrayList<>()).add(path);
                case TEST -> {
                    if (p.module() != null && testRunner.computeIfAbsent(p.module(), k -> p.runner()) == p.runner()) tests.computeIfAbsent(p.module(), k -> new ArrayList<>()).add(path);
                }
                case NOT_MEASURED -> others.computeIfAbsent(p.why(), k -> new ArrayList<>()).add(path);
                case OLD_LINE -> o.unsaid = true;
                case NOT_CODE -> {
                }
            }
        }
        if (!mains.isEmpty()) {
            Diff diff = changedLines(change);
            List<String> binary = new ArrayList<>();
            for (Map.Entry<String, List<String>> m : mains.entrySet()) {
                for (String f : m.getValue()) if (diff.binary().contains(f)) binary.add(f);
                List<String> files = m.getValue().stream().filter(f -> !diff.lines().getOrDefault(f, List.of()).isEmpty()).toList();
                if (files.isEmpty()) continue;
                String module = m.getKey();
                List<String> mine = tests.get(module);
                if (mine != null) {
                    measureModule(change, module, measurable(checkout, module, files, o), diff.lines(), testRunner.get(module), mine, checkout, timeoutSeconds, o);
                    // JaCoCo's report of a module covers the runs of its own measuring run, which runs the change's tests of that module only
                    List<String> elsewhere = new ArrayList<>();
                    for (Map.Entry<String, List<String>> t : tests.entrySet()) if (!t.getKey().equals(module)) elsewhere.addAll(t.getValue());
                    if (!elsewhere.isEmpty()) {
                        boolean one = elsewhere.size() == 1;
                        o.notMeasured.add(lines(module) + ": whether the change's test" + (one ? " file " : " files ") + named(elsewhere) + " in another module "
                                + (one ? "runs" : "run") + " them: the measuring run of this module ran only the change's tests in it");
                    }
                }
                else if (!tests.isEmpty()) o.notMeasured.add(lines(module) + ": not measured: the lines are in another module than the tests");
                else o.unsaid = true;
            }
            if (!binary.isEmpty()) {
                boolean one = binary.size() == 1;
                o.notMeasured.add("the changed Java files " + named(binary) + ": not measured: git takes " + (one ? "it for a binary file" : "them for binary files")
                        + ", so it gives no lines of " + (one ? "it" : "them"));
            }
        }
        for (Map.Entry<String, List<String>> e : others.entrySet()) {
            o.notMeasured.add((e.getKey().equals(NO_POM) ? "the changed Java files " : e.getKey().equals(GRADLE) ? "the changed files of code in Gradle builds "
                    : "the changed files of code in Maven modules that are not Java under src/main/java ")
                    + named(e.getValue()) + ": not measured: " + e.getKey());
        }
        return o;
    }

    // Every file of the change, whatever git calls its status (A, M, T, or a letter this version does not know), but a removed one, which has no line after the change.
    public static List<String> placed(List<Change.File> files) {
        List<String> out = new ArrayList<>();
        for (Change.File f : files) if (!f.status().equals("D")) out.add(f.path());
        return out;
    }

    private static String named(List<String> files) {
        return "(" + files.get(0) + (files.size() > 1 ? " and " + (files.size() - 1) + " more" : "") + ")";
    }

    private static String lines(String module) {
        return "the changed lines of Java files in " + (module.isEmpty() ? "the Maven module at the root of the repository" : "the Maven module " + module);
    }

    // The changed files whose line ends Java and git count alike.
    private static List<String> measurable(Path checkout, String module, List<String> files, Outcome o) {
        List<String> cr = new ArrayList<>(), keep = new ArrayList<>();
        for (String f : files) (loneCr(checkout.resolve(f)) ? cr : keep).add(f);
        if (!cr.isEmpty()) {
            boolean one = cr.size() == 1;
            o.notMeasured.add(lines(module) + " " + named(cr) + ": not measured: " + (one ? "its" : "their") + " line ends (a CR without LF) are counted differently by Java and by git");
        }
        return keep;
    }

    // JaCoCo's report names a source file by its package and name only: a changed file is taken only where no other file of its name and package line is in the copy after the run,
    // tracked or not (a second source root, generated sources). Links are not followed, .git is passed over, and the look has a limit of entries and of time.
    private static List<String> alone(Path checkout, String module, List<String> files, Outcome o, int maxEntries, long seconds) {
        Map<String, List<String>> byName = new LinkedHashMap<>();
        for (String f : files) byName.put(f.substring(f.lastIndexOf('/') + 1), new ArrayList<>());
        Set<String> full = new java.util.TreeSet<>(), unread = new java.util.TreeSet<>();
        long end = System.nanoTime() + seconds * 1_000_000_000L;
        int[] entries = {0};
        String[] stop = {null};
        try {
            Files.walkFileTree(checkout, new java.nio.file.SimpleFileVisitor<>() {
                private java.nio.file.FileVisitResult counted() {
                    if (++entries[0] > maxEntries) stop[0] = "the copy holds more than " + maxEntries + " files and folders, more than the check looks through for files of the same name";
                    else if (System.nanoTime() > end) stop[0] = "the look through the copy for files of the same name took longer than " + seconds + " s";
                    return stop[0] == null ? java.nio.file.FileVisitResult.CONTINUE : java.nio.file.FileVisitResult.TERMINATE;
                }

                @Override
                public java.nio.file.FileVisitResult preVisitDirectory(Path dir, java.nio.file.attribute.BasicFileAttributes attrs) {
                    if (!dir.equals(checkout) && ".git".equals(String.valueOf(dir.getFileName()))) return java.nio.file.FileVisitResult.SKIP_SUBTREE;
                    return counted();
                }

                @Override
                public java.nio.file.FileVisitResult visitFile(Path file, java.nio.file.attribute.BasicFileAttributes attrs) {
                    String name = String.valueOf(file.getFileName());
                    List<String> same = byName.get(name);
                    if (same != null && !attrs.isDirectory()) {
                        if (same.size() < MAX_NAMESAKES) same.add(checkout.relativize(file).toString().replace('\\', '/'));
                        else full.add(name);
                    }
                    return counted();
                }

                @Override
                public java.nio.file.FileVisitResult visitFileFailed(Path file, IOException e) {
                    unread.add(checkout.relativize(file).toString().replace('\\', '/'));
                    return counted();
                }
            });
        } catch (IOException e) {
            stop[0] = "the look through the copy for files of the same name failed (" + e.getMessage() + ")";
        }
        if (stop[0] == null && !unread.isEmpty()) {
            stop[0] = "the check could not read " + (unread.size() == 1 ? "an entry" : unread.size() + " entries") + " of the copy (" + unread.iterator().next() + ") while it looked for files of the same name";
        }
        if (stop[0] != null) {
            o.notMeasured.add(lines(module) + " " + named(files) + ": not measured: " + stop[0]);
            return List.of();
        }
        // each file's package line is read once for the call; none where it cannot be read
        Map<String, java.util.Optional<String>> keys = new java.util.HashMap<>();
        java.util.function.Function<String, String> keyOf = x -> keys.computeIfAbsent(x, y -> java.util.Optional.ofNullable(key(checkout, y, false))).orElse(null);
        Map<String, Set<String>> twins = new TreeMap<>();
        List<String> out = new ArrayList<>();
        for (String f : files) {
            String name = f.substring(f.lastIndexOf('/') + 1), key = keyOf.apply(f);
            if (full.contains(name) || key == null) {
                o.notMeasured.add(lines(module) + " (" + f + "): not measured: " + (key == null ? "the check could not read its package line (" + unread(checkout.resolve(f)) + ")"
                        : "the copy holds more than " + MAX_NAMESAKES + " files named " + name + ", more than the check reads for files of the same package and name"));
                continue;
            }
            Set<String> one = new java.util.TreeSet<>();
            for (String x : byName.get(name)) {
                String k = keyOf.apply(x);
                if (k == null || k.equals(key)) one.add(x);
            }
            one.add(f);
            if (one.size() > 1) twins.computeIfAbsent(key, k -> new java.util.TreeSet<>()).addAll(one);
            else out.add(f);
        }
        for (Map.Entry<String, Set<String>> t : twins.entrySet()) {
            List<String> all = new ArrayList<>(t.getValue());
            boolean unreadable = all.stream().anyMatch(x -> keyOf.apply(x) == null);
            String key = t.getKey(), pkg = key.contains("/") ? key.substring(0, key.lastIndexOf('/')).replace('/', '.') : "";
            String shown = String.join(", ", all.subList(0, Math.min(SHOWN_TWINS, all.size()))) + (all.size() > SHOWN_TWINS ? " and " + (all.size() - SHOWN_TWINS) + " more" : "");
            o.notMeasured.add(lines(module) + " " + named(all.stream().filter(files::contains).toList()) + ": not measured: the copy holds " + all.size() + " files named "
                    + key.substring(key.lastIndexOf('/') + 1) + (pkg.isEmpty() ? " without a package line" : " with the package line " + pkg) + (unreadable ? ", or one the check could not read" : "")
                    + " (" + shown + "), and JaCoCo's report names a source file by its package and name only");
        }
        return out;
    }

    // Why a file's package line could not be read.
    private static String unread(Path file) {
        try {
            if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) return "it is not a plain file in the copy";
            if (Files.size(file) > MAX_SOURCE) return "it is larger than " + (MAX_SOURCE >> 20) + " MB";
            Files.readString(file, StandardCharsets.UTF_8);
            return "it could not be read";
        } catch (java.nio.charset.CharacterCodingException e) {
            return "it is not text in UTF-8";
        } catch (IOException | RuntimeException e) {
            return "it could not be read: " + e.getMessage();
        }
    }

    // The changed files that are, after the runs in the copy, still the change's own text: its blob, byte for byte, or with a CR before each LF
    // (git's line-end setting). A build step that rewrote one (a formatter that sorts imports, say) can move its lines away from git's numbers.
    private static List<String> asChanged(Change change, Path checkout, String module, List<String> files, Outcome o) {
        Map<String, String[]> blobs = blobs(change);
        List<String> keep = new ArrayList<>(), links = new ArrayList<>(), other = new ArrayList<>();
        for (String f : files) {
            String[] b = blobs.get(f);
            if (b != null && b[0].equals("120000")) links.add(f);
            else if (b != null && b[0].startsWith("100") && sameText(checkout.resolve(f), b[1])) keep.add(f);
            else other.add(f);
        }
        if (!links.isEmpty()) {
            boolean one = links.size() == 1;
            o.notMeasured.add(lines(module) + " " + named(links) + ": not measured: the change has " + (one ? "it as a symbolic link" : "them as symbolic links"));
        }
        if (!other.isEmpty()) {
            boolean one = other.size() == 1;
            o.notMeasured.add(lines(module) + " " + named(other) + ": not measured: after the runs, the copy does not hold " + (one ? "it" : "them") + " as the change has "
                    + (one ? "it" : "them") + " (a step of the build, such as a formatter, or a filter of git's changed " + (one ? "it" : "them")
                    + "), so the line numbers in JaCoCo's report may not be git's");
        }
        return keep;
    }

    // Each Java file under src/main/java on the side after the change: its mode and blob id, from git's own diff.
    private static Map<String, String[]> blobs(Change change) {
        Proc p = Proc.runWithEnv(Ctx.root, DIFF_ENV, null, 120, "git", "diff", "--raw", "-z", "--no-abbrev", "--no-renames", "--no-ext-diff", change.base, change.head, "--",
                ":(glob)**/" + MAIN + "**/*.java");
        if (p.code() == Proc.TOO_MUCH_OUTPUT) throw new IllegalStateException("the list of changed Java files is too large to read (" + p.err().strip() + ")");
        if (!p.ok()) throw new IllegalStateException("git diff failed: " + p.err().strip());
        Map<String, String[]> out = new java.util.HashMap<>();
        String[] parts = p.out().split("\0");
        for (int i = 0; i + 1 < parts.length; i += 2) {
            String[] meta = parts[i].split(" ");
            if (meta.length >= 4) out.put(parts[i + 1], new String[] {meta[1], meta[3]});
        }
        return out;
    }

    private static boolean sameText(Path file, String blob) {
        try {
            if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || Files.size(file) > Proc.MAX_OUTPUT) return false;
            byte[] b = Files.readAllBytes(file);
            if (blobId(b, blob.length()).equals(blob)) return true;
            java.io.ByteArrayOutputStream lf = new java.io.ByteArrayOutputStream(b.length);
            for (int i = 0; i < b.length; i++) if (b[i] != '\r' || i + 1 == b.length || b[i + 1] != '\n') lf.write(b[i]);
            return lf.size() != b.length && blobId(lf.toByteArray(), blob.length()).equals(blob);
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    // git's id of a blob: SHA-1 (40 hex digits) or SHA-256 (64) of "blob <size>\0" and the bytes.
    static String blobId(byte[] bytes, int digits) {
        try {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance(digits == 64 ? "SHA-256" : "SHA-1");
            md.update(("blob " + bytes.length + "\0").getBytes(StandardCharsets.US_ASCII));
            return java.util.HexFormat.of().formatHex(md.digest(bytes));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static boolean loneCr(Path file) {
        try {
            if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || Files.size(file) > MAX_SOURCE) return false;
            byte[] b = Files.readAllBytes(file);
            for (int i = 0; i < b.length; i++) if (b[i] == '\r' && (i + 1 == b.length || b[i + 1] != '\n')) return true;
            return false;
        } catch (IOException e) {
            return false;
        }
    }

    private static void measureModule(Change change, String module, List<String> files, Map<String, List<int[]>> changed, Runner runner, List<String> tests, Path checkout, int timeout,
            Outcome o) {
        if (files.isEmpty()) return;
        Path report = checkout.resolve(module).resolve(REPORT);
        String problem = clear(checkout, report);
        // a fresh session id binds the data to the check's own agent: the report names the session of each run it read
        String session = java.util.HexFormat.of().formatHex(SESSION_BYTES.get());
        if (problem == null) problem = runner.coverage(checkout, module, tests, timeout, session);
        if (problem == null) problem = readable(checkout, report, module);
        Map<String, List<Wanted>> wanted = new LinkedHashMap<>();
        List<Wanted> all = new ArrayList<>();
        if (problem == null) {
            for (String f : alone(checkout, module, asChanged(change, checkout, module, files, o), o, MAX_ENTRIES, WALK_SECONDS)) {
                Wanted w = new Wanted(f, changed.get(f));
                all.add(w);
                wanted.computeIfAbsent(key(checkout, f), k -> new ArrayList<>()).add(w);
            }
            problem = read(report, wanted, session);
        }
        if (problem != null) {
            o.notMeasured.add(lines(module) + ": not measured: " + problem);
            return;
        }
        // A file JaCoCo lists with neither a line nor a counter is named in the section; its changed lines are among those not in JaCoCo's list.
        // A file of which JaCoCo saw nothing run is never counted: the check cannot tell tests that ran none of it from code JaCoCo did not watch.
        List<String> unlisted = all.stream().filter(w -> !w.seen).map(w -> w.path).toList();
        List<String> lineless = all.stream().filter(w -> w.seen && !w.lines && w.counters).map(w -> w.path).toList();
        List<Wanted> unseen = all.stream().filter(w -> w.seen && w.lines && !w.anyRan).toList();
        List<Wanted> counted = all.stream().filter(w -> w.seen && (w.lines ? w.anyRan : !w.counters)).toList();
        if (!unseen.isEmpty()) {
            boolean one = unseen.size() == 1;
            int code = unseen.stream().mapToInt(w -> w.code.size()).sum();
            o.notMeasured.add(lines(module) + " " + named(unseen.stream().map(w -> w.path).toList()) + ": not measured: JaCoCo recorded no run of any line of " + (one ? "it" : "them")
                    + " (it lists " + (code == 0 ? "none" : String.valueOf(code)) + " of " + (one ? "its" : "their") + " changed lines), and the check cannot tell why (" + NO_RUN + ")");
        }
        if (!unlisted.isEmpty()) {
            boolean one = unlisted.size() == 1;
            o.notMeasured.add(lines(module) + " " + named(unlisted) + ": not measured: JaCoCo's report does not list " + (one ? "it" : "them"));
        }
        if (!lineless.isEmpty()) {
            boolean one = lineless.size() == 1;
            o.notMeasured.add(lines(module) + " " + named(lineless) + ": not measured: JaCoCo's report lists " + (one ? "it" : "them") + " without line numbers");
        }
        if (counted.isEmpty()) return;
        int code = 0, changedLines = 0;
        for (Wanted w : counted) {
            code += w.code.size();
            changedLines += w.changedCount();
        }
        if (code == 0) {
            boolean one = counted.size() == 1;
            o.notMeasured.add(lines(module) + " " + named(counted.stream().map(w -> w.path).toList()) + ": not measured: none of " + (one ? "its " : "their ") + changedLines
                    + " changed line" + (changedLines == 1 ? " is" : "s is") + " in JaCoCo's list of lines with code (" + NOT_COUNTED + ")");
            return;
        }
        o.measured++;
        o.uncounted += changedLines - code;
        for (Wanted w : counted) o.files.add(w.counted());
        for (Wanted w : counted) if (!w.lines) o.noLine.add(w.path);
    }

    // The report folder is checked before anything is removed or run: a link out of the copy is never written through.
    private static String clear(Path checkout, Path report) {
        if (!Runners.inside(checkout, report.getParent())) return "the report folder of JaCoCo in the copy is a link out of it";
        if (!Files.exists(report, LinkOption.NOFOLLOW_LINKS)) return null;
        try {
            if (Files.isDirectory(report, LinkOption.NOFOLLOW_LINKS)) return "the copy has a folder where JaCoCo writes its report";
            Files.delete(report); // a link is removed, never followed
            return null;
        } catch (IOException e) {
            return "an old JaCoCo report could not be removed, so a new one could not be told from it (" + e.getMessage() + ")";
        }
    }

    private static String readable(Path checkout, Path report, String module) {
        String at = (module.isEmpty() ? "" : module + "/") + REPORT;
        if (!Runners.inside(checkout, report.getParent())) return "the report folder of JaCoCo in the copy is a link out of it";
        if (!Files.isRegularFile(report, LinkOption.NOFOLLOW_LINKS)) return "JaCoCo wrote no report at " + at + " (the build may set another build or report folder)";
        return null;
    }

    private static int mainAt(String path) {
        if (path.startsWith(MAIN)) return 0;
        int at = path.indexOf("/" + MAIN);
        return at < 0 ? -1 : at + 1;
    }

    private static String mainModule(Path checkout, String path) {
        int at = mainAt(path);
        if (!path.endsWith(".java") || at < 0) return null;
        String module = at == 0 ? "" : path.substring(0, at - 1);
        return Files.isRegularFile(checkout.resolve(module).resolve("pom.xml")) ? module : null;
    }

    private static String pomModule(Path checkout, String path) {
        return Runners.nearest(checkout, path, d -> Files.isRegularFile(d.resolve("pom.xml")));
    }

    // JaCoCo names a source file by its class's package, which javac takes from the package line, not from the folder.
    private static String key(Path checkout, String path) {
        return key(checkout, path, true);
    }

    // A file that cannot be read is looked up by its folder under src/main/java, or has no key.
    private static String key(Path checkout, String path, boolean byFolder) {
        String name = path.substring(path.lastIndexOf('/') + 1);
        String pkg = null;
        Path file = checkout.resolve(path);
        try {
            if (Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) && Files.size(file) <= MAX_SOURCE) {
                Matcher m = PACKAGE.matcher(withoutComments(Files.readString(file, StandardCharsets.UTF_8)));
                pkg = m.find() ? m.group(1).replaceAll("\\s+", "").replace('.', '/') : "";
            }
        } catch (IOException | RuntimeException e) {
            pkg = null;
        }
        if (pkg == null) {
            if (!byFolder || mainAt(path) < 0) return null;
            String rel = path.substring(mainAt(path) + MAIN.length());
            pkg = rel.contains("/") ? rel.substring(0, rel.lastIndexOf('/')) : "";
        }
        return pkg + "/" + name;
    }

    static String withoutComments(String java) {
        StringBuilder out = new StringBuilder(java.length());
        int i = 0, n = java.length();
        while (i < n) {
            char c = java.charAt(i);
            if (c == '/' && i + 1 < n && java.charAt(i + 1) == '/') {
                int end = java.indexOf('\n', i);
                i = end < 0 ? n : end;
            } else if (c == '/' && i + 1 < n && java.charAt(i + 1) == '*') {
                int end = java.indexOf("*/", i + 2);
                i = end < 0 ? n : end + 2;
                out.append(' ');
            } else if (java.startsWith("\"\"\"", i)) {
                // a text block: its lines are text, not code, up to the next three quotes that no backslash escapes
                int end = i + 3;
                while (end < n && !java.startsWith("\"\"\"", end)) end += java.charAt(end) == '\\' ? 2 : 1;
                out.append("\"\"");
                i = Math.min(n, end + 3);
            } else if (c == '"' || c == '\'') {
                int end = i + 1;
                while (end < n && java.charAt(end) != c && java.charAt(end) != '\n') end += java.charAt(end) == '\\' ? 2 : 1;
                out.append(c).append(c);
                i = end + 1;
            } else {
                out.append(c);
                i++;
            }
        }
        return out.toString();
    }

    private static Diff changedLines(Change change) {
        List<String> cmd = new ArrayList<>(DIFF);
        cmd.addAll(List.of(change.base, change.head, "--", ":(glob)**/" + MAIN + "**/*.java"));
        Proc p = Proc.runWithEnv(Ctx.root, DIFF_ENV, null, 120, cmd.toArray(new String[0]));
        if (p.code() == Proc.TOO_MUCH_OUTPUT) throw new IllegalStateException("the diff of the Java code is too large to read (" + p.err().strip() + ")");
        if (!p.ok()) throw new IllegalStateException("git diff failed: " + p.err().strip());
        return hunks(p.out());
    }

    // The lines a hunk adds or changes, on the side after the change, read line by line whatever the lines of context: a body that does not fit its header is an error.
    static Diff hunks(String diff) {
        Map<String, List<int[]>> out = new LinkedHashMap<>();
        Set<String> binary = new LinkedHashSet<>();
        String[] lines = diff.split("\n", -1);
        String file = null;
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            if (line.startsWith("diff --git ")) {
                file = null;
            } else if (line.startsWith("Binary files ")) {
                Matcher b = BINARY.matcher(line);
                if (b.matches()) binary.add(unquote(b.group(1)).substring(2));
            } else if (line.startsWith("+++ ")) {
                String header = line.substring(4);
                // git ends the name with a tab when it holds a blank
                String name = unquote(header.endsWith("\t") ? header.substring(0, header.length() - 1) : header);
                file = name.startsWith("b/") ? name.substring(2) : null;
                if (file != null) out.putIfAbsent(file, new ArrayList<>());
            } else if (line.startsWith("@@ ")) {
                Matcher m = HUNK.matcher(line);
                if (!m.find()) throw new IllegalStateException("a hunk header of git's diff that cannot be read: " + (line.length() > 80 ? line.substring(0, 80) : line));
                long old = m.group(2) == null ? 1 : Long.parseLong(m.group(2)), added = m.group(4) == null ? 1 : Long.parseLong(m.group(4));
                long nr = Long.parseLong(m.group(3));
                while (old > 0 || added > 0) {
                    i++;
                    if (i >= lines.length || i == lines.length - 1 && lines[i].isEmpty()) throw new IllegalStateException("a hunk of git's diff is cut short: " + line);
                    String body = lines[i];
                    char c = body.isEmpty() ? ' ' : body.charAt(0);
                    if (c == '\\') continue;
                    if (c == ' ' && old > 0 && added > 0) {
                        old--;
                        added--;
                        nr++;
                    } else if (c == '+' && added > 0) {
                        added--;
                        if (file != null) changed(out.get(file), nr);
                        nr++;
                    } else if (c == '-' && old > 0) {
                        old--;
                    } else {
                        throw new IllegalStateException("a hunk of git's diff whose body does not fit its header: " + line);
                    }
                }
            }
        }
        // a path can have more than one patch (a type change is a removal and an addition): its ranges are put in order for the binary search
        for (List<int[]> ranges : out.values()) ranges.sort(java.util.Comparator.comparingInt(r -> r[0]));
        return new Diff(out, binary);
    }

    private static void changed(List<int[]> ranges, long nr) {
        if (nr > Integer.MAX_VALUE) throw new IllegalStateException("a line number of git's diff that is too large");
        int[] last = ranges.isEmpty() ? null : ranges.get(ranges.size() - 1);
        if (last != null && last[1] == nr - 1) last[1] = (int) nr;
        else ranges.add(new int[] {(int) nr, (int) nr});
    }

    private static String unquote(String name) {
        if (name.length() < 2 || !name.startsWith("\"") || !name.endsWith("\"")) return name;
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        String s = name.substring(1, name.length() - 1);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c != '\\' || i + 1 == s.length()) {
                out.writeBytes(String.valueOf(c).getBytes(StandardCharsets.UTF_8));
                continue;
            }
            char e = s.charAt(++i);
            if (e >= '0' && e <= '3' && i + 2 < s.length()) {
                out.write(Integer.parseInt(s.substring(i, i + 3), 8));
                i += 2;
                continue;
            }
            out.write(switch (e) {
                case 'a' -> 7;
                case 'b' -> 8;
                case 't' -> '\t';
                case 'n' -> '\n';
                case 'v' -> 11;
                case 'f' -> 12;
                case 'r' -> '\r';
                default -> e;
            });
        }
        return out.toString(StandardCharsets.UTF_8);
    }

    private static final class Wanted {
        final String path;
        final List<int[]> ranges;
        final TreeMap<Integer, Boolean> code = new TreeMap<>();
        boolean seen;
        boolean lines;
        boolean counters;
        boolean anyRan;

        Wanted(String path, List<int[]> ranges) {
            this.path = path;
            this.ranges = ranges;
        }

        // The ranges come from the diff in order and do not overlap: a binary search, log2 of the number of ranges steps for each line of the report.
        boolean changed(int nr) {
            int lo = 0, hi = ranges.size() - 1;
            while (lo <= hi) {
                int mid = (lo + hi) >>> 1;
                int[] r = ranges.get(mid);
                if (nr < r[0]) hi = mid - 1;
                else if (nr > r[1]) lo = mid + 1;
                else return true;
            }
            return false;
        }

        int changedCount() {
            int n = 0;
            for (int[] r : ranges) n += r[1] - r[0] + 1;
            return n;
        }

        File counted() {
            List<int[]> missed = new ArrayList<>();
            int ran = 0;
            for (Map.Entry<Integer, Boolean> e : code.entrySet()) {
                if (e.getValue()) {
                    ran++;
                    continue;
                }
                int nr = e.getKey();
                int[] last = missed.isEmpty() ? null : missed.get(missed.size() - 1);
                if (last != null && last[1] == nr - 1) last[1] = nr;
                else missed.add(new int[] {nr, nr});
            }
            return new File(path, code.size(), ran, missed);
        }
    }

    // A JaCoCo XML report, read as a stream: only JaCoCo's own DOCTYPE, no DTD or entity loaded, and a size limit.
    private static String read(Path report, Map<String, List<Wanted>> wanted, String session) {
        try {
            if (Files.size(report) > MAX_REPORT) return "JaCoCo's report is larger than " + (MAX_REPORT >> 20) + " MB";
            XMLInputFactory f = XMLInputFactory.newDefaultFactory();
            f.setProperty(XMLInputFactory.SUPPORT_DTD, false);
            f.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
            f.setProperty(javax.xml.XMLConstants.ACCESS_EXTERNAL_DTD, "");
            try (InputStream in = Files.newInputStream(report, LinkOption.NOFOLLOW_LINKS)) {
                XMLStreamReader x = f.createXMLStreamReader(in);
                try {
                    List<String> sessions = new ArrayList<>();
                    String problem = walk(x, wanted, sessions);
                    return problem != null || session == null ? problem : sessions(sessions, session);
                } finally {
                    x.close();
                }
            }
        } catch (IOException | XMLStreamException | RuntimeException e) {
            return "JaCoCo's report cannot be read (" + String.valueOf(e.getMessage()).strip().split("\\R", 2)[0] + ")";
        }
    }

    // The report names the session of every run whose data it read: each must be the check's own.
    private static String sessions(List<String> ids, String session) {
        if (ids.isEmpty()) return "JaCoCo's report names no session, so whose runs it read is not known";
        if (ids.size() > MAX_SESSIONS) return "JaCoCo's report names more than " + MAX_SESSIONS + " sessions";
        for (String id : ids) {
            if (!id.equals(session)) return "the data JaCoCo's report read holds a run that the check's agent did not write (session " + (id.length() > 80 ? id.substring(0, 80) + "..." : id) + ")";
        }
        return null;
    }

    private static String walk(XMLStreamReader x, Map<String, List<Wanted>> wanted, List<String> sessions) throws XMLStreamException {
        List<String> open = new ArrayList<>();
        String pkg = null;
        List<Wanted> file = null;
        boolean inFile = false, root = false;
        while (x.hasNext()) {
            int event = x.next();
            if (event == XMLStreamConstants.DTD && !JACOCO_DOCTYPE.matcher(x.getText()).matches()) return "JaCoCo's report cannot be read (a DOCTYPE that JaCoCo does not write)";
            if (event == XMLStreamConstants.END_ELEMENT) {
                String name = open.remove(open.size() - 1);
                if (name.equals("package")) pkg = null;
                if (name.equals("sourcefile")) {
                    inFile = false;
                    file = null;
                }
                continue;
            }
            if (event != XMLStreamConstants.START_ELEMENT) continue;
            String name = x.getLocalName();
            String parent = open.isEmpty() ? null : open.get(open.size() - 1);
            open.add(name);
            if (open.size() > MAX_DEPTH) return "JaCoCo's report is nested deeper than " + MAX_DEPTH + " elements";
            if (parent == null) {
                if (!name.equals("report")) return "not a JaCoCo report (its root element is " + name + ")";
                root = true;
                continue;
            }
            switch (name) {
                case "package" -> {
                    if (!parent.equals("report") && !parent.equals("group")) return "not a JaCoCo report (a package inside " + parent + ")";
                    pkg = x.getAttributeValue(null, "name");
                    if (pkg == null) return "not a JaCoCo report (a package without a name)";
                }
                case "sourcefile" -> {
                    String sf = x.getAttributeValue(null, "name");
                    if (!parent.equals("package") || sf == null) return "not a JaCoCo report (a source file outside a package, or without a name)";
                    inFile = true;
                    file = wanted.get(pkg + "/" + sf);
                    if (file != null) for (Wanted w : file) w.seen = true;
                }
                case "line" -> {
                    if (!inFile || !parent.equals("sourcefile")) return "not a JaCoCo report (a line outside a source file)";
                    int nr = count(x, "nr"), ci = count(x, "ci");
                    if (nr < 0 || ci < 0) return "not a JaCoCo report (a line without its number or its count of instructions run)";
                    if (file == null) continue;
                    for (Wanted w : file) {
                        w.lines = true;
                        w.anyRan |= ci > 0;
                        if (w.changed(nr)) w.code.merge(nr, ci > 0, Boolean::logicalOr);
                    }
                }
                case "sessioninfo" -> {
                    if (sessions.size() <= MAX_SESSIONS) sessions.add(String.valueOf(x.getAttributeValue(null, "id")));
                }
                case "counter" -> {
                    if (inFile && parent.equals("sourcefile") && file != null) for (Wanted w : file) w.counters = true;
                }
                default -> {
                }
            }
        }
        return root ? null : "not a JaCoCo report (no root element)";
    }

    private static int count(XMLStreamReader x, String attribute) {
        String v = x.getAttributeValue(null, attribute);
        if (v == null || !v.matches("\\d{1,9}")) return -1;
        return Integer.parseInt(v);
    }

    private static Said said(Outcome o) {
        List<String> notChecked = new ArrayList<>();
        // a file JaCoCo lists no line of is named in the section, and what of it ran is not known: the old line stays
        if (o.measured == 0 || !o.notMeasured.isEmpty() || o.unsaid || !o.noLine.isEmpty()) notChecked.add(NOT_CHECKED);
        notChecked.addAll(o.notMeasured);
        if (o.measured == 0) return new Said(List.of(), notChecked);
        List<String> section = new ArrayList<>();
        int code = 0, ran = 0, withCode = 0;
        for (File f : o.files) {
            code += f.code();
            ran += f.ran();
            if (f.code() > 0) withCode++;
        }
        section.add("  JaCoCo recorded a run of " + ran + " of the " + code + " changed line" + (code == 1 ? "" : "s") + " it lists, in " + withCode + " file" + (withCode == 1 ? "" : "s"));
        List<File> missing = o.files.stream().filter(f -> !f.missed().isEmpty()).toList();
        for (int i = 0; i < missing.size() && i < SHOWN_FILES; i++) {
            File f = missing.get(i);
            List<String> ranges = new ArrayList<>();
            for (int j = 0; j < f.missed().size() && j < SHOWN_RANGES; j++) {
                int[] r = f.missed().get(j);
                ranges.add(r[0] == r[1] ? String.valueOf(r[0]) : r[0] + "-" + r[1]);
            }
            int more = f.missed().size() - ranges.size();
            boolean one = f.missed().size() == 1 && f.missed().get(0)[0] == f.missed().get(0)[1];
            section.add("      " + f.path() + ": JaCoCo recorded no run of line" + (one ? " " : "s ") + String.join(", ", ranges) + (more > 0 ? " and " + more + " more" : ""));
        }
        if (missing.size() > SHOWN_FILES) section.add("      and " + (missing.size() - SHOWN_FILES) + " more files with lines JaCoCo recorded no run of");
        for (int i = 0; i < o.noLine.size() && i < SHOWN_FILES; i++) section.add("      " + o.noLine.get(i) + ": JaCoCo's report lists no line of it");
        if (o.noLine.size() > SHOWN_FILES) section.add("      and " + (o.noLine.size() - SHOWN_FILES) + " more files JaCoCo's report lists no line of");
        if (o.uncounted > 0) {
            section.add("  " + o.uncounted + " more changed line" + (o.uncounted == 1 ? " is" : "s are") + " not in JaCoCo's list of lines with code (" + NOT_COUNTED + ").");
        }
        if (!missing.isEmpty()) section.add("  JaCoCo records a run of a line at points after its code: a line that ran and threw an exception before such a point is among those it recorded no run of.");
        section.add("  The tests of the change ran together: this does not say which test ran which line. A line that ran is not evidence that it is tested.");
        return new Said(section, notChecked);
    }

    // What Maven's log of the measuring run says the agent and the report did: only the check's own agent and data file are taken.
    static final class Log implements Proc.Lines {
        private static final int MAX = 1000;
        private static final String LOADING = "Loading execution data file ";
        private static final Pattern ANSI = Pattern.compile("\u001B\\[[0-9;?]*[A-Za-z]");
        // JaCoCo's report goal, where the classes it reads are not the ones its data was written for (the same texts in 0.8.11 and 0.8.16)
        private static final Pattern MISMATCH = Pattern.compile("Execution data for class (\\S+) does not match\\.|(Classes in bundle '.*' do not match with execution data\\.)");
        // A goal's line names the module it runs in ("--- surefire:3.5.2:test (default-test) @ core ---"); Surefire names each test class it runs.
        private static final Pattern GOAL = Pattern.compile("--- \\S+ \\(\\S+\\) @ (\\S+) ---");
        // "Tests run: 2, ... -- in demo.CalcTest" names the class itself (Surefire 2.19 and later; "- in" before 3.0), where "Running" may name a display name
        // (usePhrasedClassNameInRunning); "Running demo.CalcTest" is read where no such line is (Surefire 2.18 prints it without "[INFO]").
        private static final Pattern RUNNING = Pattern.compile("(?:^|\\] )Running ([\\p{L}\\p{N}_$.]+)$");
        private static final Pattern RAN_IN = Pattern.compile("Tests run: .* -{1,2} in ([\\p{L}\\p{N}_$.]+)$");
        final List<String> agents = new ArrayList<>(), loaded = new ArrayList<>(), skipped = new ArrayList<>(), mismatched = new ArrayList<>(), ran = new ArrayList<>(),
                ranIn = new ArrayList<>();
        // the module of each line taken, by list, and the module of the last goal: with -pl and -am the measured module is built last, after the modules it needs
        private final Map<List<String>, List<String>> modules = new java.util.IdentityHashMap<>();
        private String module;
        int dropped;

        // Colour codes are taken out, and the texts are found anywhere in the line: a time or a thread name may stand before "[INFO]".
        @Override
        public synchronized void accept(String text, boolean endsLine) {
            String t = ANSI.matcher(text).replaceAll("").strip();
            Matcher goal = GOAL.matcher(t);
            if (goal.find()) {
                module = goal.group(1);
                return;
            }
            int load = t.indexOf(LOADING), skip = t.indexOf("Skipping JaCoCo execution");
            Matcher m = MISMATCH.matcher(t), running = RUNNING.matcher(t), in = RAN_IN.matcher(t);
            boolean mismatch = m.find(), runs = running.find(), ranOne = in.find();
            List<String> into = t.contains(" set to ") && t.contains("-javaagent:") && t.contains("jacoco") ? agents : load >= 0 ? loaded : skip >= 0 ? skipped : mismatch ? mismatched
                    : ranOne ? ranIn : runs ? ran : null;
            if (into == null) return;
            if (into.size() >= MAX) dropped++;
            else {
                into.add(into == loaded ? t.substring(load + LOADING.length()).strip() : into == skipped ? t.substring(skip) : into == mismatched ? m.group(1) == null ? m.group(2) : m.group(1)
                        : into == ran ? running.group(1) : into == ranIn ? in.group(1) : t);
                modules.computeIfAbsent(into, k -> new ArrayList<>()).add(module);
            }
        }

        // The lines of a list that Maven wrote in the measured module (all of them where the log names no module).
        private List<String> measured(List<String> list) {
            List<String> of = modules.getOrDefault(list, List.of()), out = new ArrayList<>();
            for (int i = 0; i < list.size(); i++) if (java.util.Objects.equals(of.get(i), module)) out.add(list.get(i));
            return out;
        }

        // The test classes Surefire ran in the measured module: from its "in" lines, or where it has none, its "Running" lines.
        private List<String> classesRun() {
            List<String> in = measured(ranIn);
            return in.isEmpty() ? measured(ran) : in;
        }

        // The test classes Surefire ran in the measured module that are not the change's (a nested class of one is the change's).
        synchronized List<String> others(Set<String> tests) {
            return classesRun().stream().filter(c -> tests.stream().noneMatch(t -> c.equals(t) || c.startsWith(t + "$"))).distinct().toList();
        }

        synchronized boolean ranNone() {
            return classesRun().isEmpty();
        }

        // The test classes Surefire ran in other modules of the run (the modules -am builds), as "module: class": the check's agent runs there too, into the same data file.
        synchronized List<String> elsewhere() {
            Map<String, Set<String>> in = new LinkedHashMap<>(), running = new LinkedHashMap<>();
            for (List<String> list : List.of(ranIn, ran)) {
                List<String> of = modules.getOrDefault(list, List.of());
                for (int i = 0; i < list.size(); i++) {
                    if (of.get(i) != null && !of.get(i).equals(module)) (list == ranIn ? in : running).computeIfAbsent(of.get(i), k -> new LinkedHashSet<>()).add(list.get(i));
                }
            }
            running.forEach(in::putIfAbsent);
            List<String> out = new ArrayList<>();
            in.forEach((m, classes) -> classes.forEach(c -> out.add(m + ": " + c)));
            return out;
        }

        // Every agent line of the run must be the check's own: its data file, append true, and no other option.
        synchronized String agent(String exec, String session) {
            if (dropped > 0) return "Maven's log of the run has more lines on JaCoCo than this version reads";
            Set<String> foreign = new java.util.TreeSet<>();
            String otherFile = null;
            for (String a : agents) {
                List<Map<String, String>> specs = options(a);
                if (specs == null || specs.isEmpty()) return "Maven's log of the run has a line on JaCoCo's agent that the check cannot read (" + (a.length() > 200 ? a.substring(0, 200) + "..." : a) + ")";
                if (specs.size() > 1) return "the build adds a JaCoCo agent of its own to the tests' JVM beside the check's (" + specs.size() + " in one line of Maven's log)";
                Map<String, String> o = specs.get(0);
                for (Map.Entry<String, String> e : o.entrySet()) {
                    switch (e.getKey()) {
                        case "destfile" -> {
                            if (!e.getValue().equals(exec)) otherFile = e.getValue();
                        }
                        case "sessionid" -> {
                            if (!e.getValue().equals(session)) foreign.add("sessionid=" + (e.getValue().length() > 80 ? e.getValue().substring(0, 80) + "..." : e.getValue()));
                        }
                        case "append" -> {
                            if (!e.getValue().equals("true")) foreign.add("append=" + e.getValue());
                        }
                        default -> foreign.add(e.getKey());
                    }
                }
                if (!o.containsKey("destfile")) otherFile = "the agent's own default";
                if (!o.containsKey("sessionid")) foreign.add("no sessionid of the check's");
            }
            if (!foreign.isEmpty()) return "the build sets JaCoCo's agent itself (" + String.join(", ", foreign) + ") and can leave classes or runs out of the watch";
            if (otherFile != null) return "the build's JaCoCo agent writes its data to another file (" + otherFile + ")";
            return null;
        }

        // The options of every JaCoCo agent the line sets (an agent whose jar's name holds "jacoco"), or null where one cannot be read. Other agents are passed over.
        static List<Map<String, String>> options(String line) {
            List<Map<String, String>> all = new ArrayList<>();
            for (int at = line.indexOf("-javaagent:"); at >= 0; at = line.indexOf("-javaagent:", at + 1)) {
                boolean quoted = at > 0 && line.charAt(at - 1) == '"';
                int end = quoted ? line.indexOf('"', at) : at;
                if (!quoted) while (end < line.length() && !Character.isWhitespace(line.charAt(end))) end++;
                if (end < 0) return null;
                String spec = line.substring(at + "-javaagent:".length(), end);
                int jar = spec.indexOf(".jar");
                String jarPath = jar < 0 ? spec.split("=", 2)[0] : spec.substring(0, jar);
                if (!jarPath.substring(Math.max(jarPath.lastIndexOf('/'), jarPath.lastIndexOf('\\')) + 1).toLowerCase(java.util.Locale.ROOT).contains("jacoco")) continue;
                if (jar < 0 || !spec.startsWith("=", jar + 4)) return null;
                Map<String, String> out = new LinkedHashMap<>();
                for (String kv : spec.substring(jar + ".jar=".length()).split(",", -1)) {
                    int eq = kv.indexOf('=');
                    if (eq <= 0) return null;
                    String old = out.put(kv.substring(0, eq), kv.substring(eq + 1));
                    if (old != null && !old.equals(kv.substring(eq + 1))) return null;
                }
                all.add(out);
            }
            return all;
        }

        // Why no data was written, where the log shows it.
        synchronized boolean noAgent() {
            return agents.isEmpty();
        }

        synchronized String noData() {
            for (String s : measured(skipped)) if (s.contains("jacoco.skip")) return "Maven's log of the module says JaCoCo was skipped (" + s + ")";
            for (String a : measured(agents)) {
                String before = a.substring(0, a.indexOf(" set to ")).strip();
                String property = before.substring(Math.max(before.lastIndexOf(' '), before.lastIndexOf(']')) + 1);
                if (!property.equals("argLine")) return "the build puts the agent in the property " + property + ", not in Surefire's argLine";
            }
            return null;
        }

        // The report must be seen to read the check's own data file and no other; where it wrote no XML, say what the log shows.
        synchronized String report(String exec, boolean xml, String at) {
            List<String> loaded = measured(this.loaded), mismatched = measured(this.mismatched);
            for (String l : loaded) if (!l.equals(exec)) return "the build's report reads another data file (" + l + ")";
            if (!mismatched.isEmpty()) {
                List<String> classes = mismatched.stream().filter(c -> !c.startsWith("Classes in bundle ")).toList();
                if (classes.isEmpty()) return "JaCoCo's report says: " + mismatched.get(0);
                return "JaCoCo's report says the execution data does not match the class" + (classes.size() == 1 ? " " : "es ") + String.join(", ", classes.subList(0, Math.min(3, classes.size())))
                        + (classes.size() > 3 ? " and " + (classes.size() - 3) + " more" : "");
            }
            if (xml) return loaded.isEmpty() ? "Maven's log of the run does not show which data file JaCoCo's report read" : null;
            if (loaded.contains(exec)) return "JaCoCo's report read the check's data and wrote no XML report at " + at + ": the build's report settings leave XML out or write it to another folder";
            for (String s : measured(skipped)) if (s.contains("missing execution data")) return "the build's report did not read the check's data file (" + s + ")";
            return null;
        }
    }

    // After a measuring run that ended well: what the log says of the agent, the data and the report, or null where all are the check's own.
    // tests: the change's test classes in the module, or null where the test classes Surefire ran are not looked at (some self tests).
    static String observed(Log log, String exec, String session, boolean data, boolean xml, String at, String skip, Set<String> tests) {
        String agent = log.agent(exec, session);
        if (agent != null) return agent;
        if (!data) {
            String why = log.noData();
            // the build's settings are a guess (a module may turn its tests back on, the setting may be another plugin's): taken only where the log names no test run
            boolean none = tests == null || log.ranNone();
            if (why == null) why = none && skip != null ? "the build skips its tests (" + skip + ")"
                    : tests != null && none ? "Maven's log of the module names no test class that Surefire ran" : tests != null ? NO_DATA_RAN : NO_DATA;
            return "JaCoCo's agent wrote no data: " + why;
        }
        if (log.noAgent()) return "JaCoCo's agent wrote data, but Maven's log of the run names no agent the check set (Maven may run quietly here)";
        if (tests != null) {
            // Surefire's -Dtest=demo.CalcTest also runs x.demo.CalcTest, and a build may set the tests itself: JaCoCo's data does not say which test ran a line
            if (log.ranNone()) return "Maven's log of the module names no test class that Surefire ran, so the check cannot tell which tests ran the lines";
            List<String> elsewhere = log.elsewhere();
            if (!elsewhere.isEmpty()) {
                return "Surefire also ran test classes in other modules of the run (" + String.join(", ", elsewhere.subList(0, Math.min(3, elsewhere.size())))
                        + (elsewhere.size() > 3 ? " and " + (elsewhere.size() - 3) + " more" : "") + "), where the check's agent writes to the same data file, "
                        + "and JaCoCo's data does not tell which test ran a line";
            }
            List<String> others = log.others(tests);
            if (!others.isEmpty()) {
                return "Surefire also ran test classes that are not the change's (" + String.join(", ", others.subList(0, Math.min(3, others.size())))
                        + (others.size() > 3 ? " and " + (others.size() - 3) + " more" : "") + "), and JaCoCo's data does not tell which test ran a line";
            }
        }
        return log.report(exec, xml, at);
    }

    public static final String NO_DATA_RAN = "Maven's log names test classes that Surefire ran, so the tests may have run without it (Surefire's argLine set without @{argLine}, "
            + "or forkCount 0), or the build's own JaCoCo settings skip it or write its data elsewhere";
    public static final String NO_DATA = "the tests may run without it (Surefire's argLine set without @{argLine}, or forkCount 0), or the build's own JaCoCo settings skip it or write its data elsewhere, "
            + "or the build skips its tests";

    // For the self tests: what the check makes of the lines of Maven's log, for its own data file.
    public static String logSaid(List<String> lines, String exec, String session, boolean data, boolean xml) {
        return logSaid(lines, exec, session, data, xml, null);
    }

    // The same, with the change's test classes, whose runs in the log are then looked at.
    public static String logSaid(List<String> lines, String exec, String session, boolean data, boolean xml, Set<String> tests) {
        return logSaid(lines, exec, session, data, xml, tests, null);
    }

    // The same, where the build's settings say it skips its tests (skip: what says so).
    public static String logSaid(List<String> lines, String exec, String session, boolean data, boolean xml, Set<String> tests, String skip) {
        Log log = new Log();
        for (String l : lines) log.accept(l, true);
        String why = observed(log, exec, session, data, xml, REPORT, skip, tests);
        return why == null ? "measured" : why;
    }

    // For the self tests: which changed files of the module "svc" the look for files of the same package and name keeps, and what it says of the others.
    public static String aloneOf(Path copy, List<String> files, int maxEntries, long seconds) {
        Outcome o = new Outcome();
        List<String> kept = alone(copy, "svc", files, o, maxEntries, seconds);
        return "kept " + String.join(", ", kept) + (o.notMeasured.isEmpty() ? "" : "; " + String.join("; ", o.notMeasured));
    }

    public static String hunksOf(String diff) {
        return said(hunks(diff));
    }

    // For the self tests: the changed lines of a change of this repository, as git gives them to the measurement.
    public static String changedOf(Change change) {
        return said(changedLines(change));
    }

    private static String said(Diff d) {
        List<String> out = new ArrayList<>();
        for (Map.Entry<String, List<int[]>> e : d.lines().entrySet()) {
            out.add(e.getKey() + ": " + String.join(", ", e.getValue().stream().map(r -> r[0] + "-" + r[1]).toList()));
        }
        for (String b : d.binary()) out.add("binary " + b);
        return String.join("; ", out);
    }

    // For the self tests: how this version calls git for the changed lines.
    public static String diffCall() {
        return String.join(" ", DIFF) + "; without " + String.join(", ", new java.util.TreeSet<>(DIFF_ENV.keySet()));
    }

    // For the self tests: what a file of the change is to the measurement, with the runners of this version.
    public static String placeOf(Path checkout, String path) {
        Place p = place(checkout, Runners.all(), path);
        return p.sort().name().toLowerCase(java.util.Locale.ROOT).replace('_', ' ') + (p.module() == null ? "" : " " + p.module()) + (p.why() == null ? "" : ": " + p.why());
    }

    // For the self tests: what a report says of one file's changed lines ("package/File.java", ranges as "3-5,9"): code, ran and missed, or why not.
    public static String readOf(Path report, String key, String ranges) {
        List<int[]> rs = new ArrayList<>();
        for (String r : ranges.split(",")) {
            String[] ab = r.split("-");
            rs.add(new int[] {Integer.parseInt(ab[0]), Integer.parseInt(ab[ab.length - 1])});
        }
        Wanted w = new Wanted(key, rs);
        String problem = read(report, Map.of(key, List.of(w)), null);
        if (problem != null) return problem;
        if (!w.seen) return "not listed";
        if (!w.lines) return "listed without lines";
        File f = w.counted();
        return "code " + f.code() + ", ran " + f.ran() + ", missed " + String.join(" ", f.missed().stream().map(r -> r[0] == r[1] ? "" + r[0] : r[0] + "-" + r[1]).toList());
    }

    public static String packageOf(String java) {
        Matcher m = PACKAGE.matcher(withoutComments(java));
        return m.find() ? m.group(1).replaceAll("\\s+", "") : "";
    }
}
