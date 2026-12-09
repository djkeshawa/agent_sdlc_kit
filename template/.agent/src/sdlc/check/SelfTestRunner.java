package sdlc.check;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import sdlc.check.JUnitXml.Status;

final class SelfTestRunner implements Runner {
    private final Map<Path, Integer> calls = new java.util.HashMap<>();
    private final Map<String, Integer> singles = new java.util.HashMap<>();
    private final Map<String, String> suites = new java.util.HashMap<>();
    static int order;
    // the stand-in clock of single runs, and what each single run was given: its side, its filter and its time bound
    static long now;
    static final List<String> aloneRuns = new ArrayList<>();
    private final String under;

    SelfTestRunner() {
        this("");
    }

    SelfTestRunner(String under) {
        this.under = under;
    }

    @Override
    public String name() {
        return under.isEmpty() ? "self test" : "self test of " + under;
    }

    @Override
    public boolean runs(Path checkout, String path) {
        return support(path);
    }

    @Override
    public boolean support(String path) {
        return (path.endsWith(".t") || path.endsWith(".java") && ("/" + path).contains("/jvm/")) && path.startsWith(under);
    }

    private static final java.util.regex.Pattern PACKAGE = java.util.regex.Pattern.compile("package ([\\w.]+);"), IMPORT = java.util.regex.Pattern.compile("import ([\\w.]+);");

    private static String suite(String f, List<String> lines) {
        if (!f.endsWith(".java")) return f;
        String cls = f.substring(f.lastIndexOf('/') + 1, f.length() - ".java".length());
        for (String line : lines) {
            java.util.regex.Matcher m = PACKAGE.matcher(line.strip());
            if (m.matches()) return m.group(1) + "." + cls;
        }
        return cls;
    }

    private static String words(String prod, List<String> lines) {
        StringBuilder out = new StringBuilder(prod);
        for (String line : lines) {
            java.util.regex.Matcher m = IMPORT.matcher(line.strip());
            if (m.matches()) out.append('\n').append(m.group(1));
        }
        return out.toString();
    }

    @Override
    public String sharedBySides(Change change, Path checkout, String file) {
        for (Change.File f : change.files) {
            String path = f.path();
            if (!path.equals("shared.lock") && !path.endsWith("/shared.lock")) continue;
            String dir = path.contains("/") ? path.substring(0, path.lastIndexOf('/') + 1) : "";
            if (file.startsWith(dir)) return "the change touches shared.lock, which both sides ran with";
        }
        return null;
    }

    @Override
    public void forgetBuilt(Path checkout, List<String> files) {
        Runners.deleteTree(checkout.resolve(".built"));
    }

    // A file with a line "abstract" runs no test of its own; one with "extends: path" runs the tests of that file too, but those it names itself.
    // "shadow name: how" declares a method that is no test of its own, and is run as the test of that name a file above it declares (JUnit 4).
    // "hide name" keeps a test of that name of a file above from running here, and declares no name (JUnit 5, an override that is no test, whose
    // method name is not the name the report gives). A case "path$Inner::name" of a file above is one of that file's nested classes: as Surefire
    // does, it is given to that file where it is run in the call, and is not reported otherwise.
    private static List<String> lines(Path checkout, String f) throws IOException {
        List<String> out = new ArrayList<>();
        java.util.Set<String> below = new java.util.HashSet<>();
        Map<String, String> shadows = new java.util.HashMap<>();
        String at = f;
        for (int depth = 0; at != null && depth < 20; depth++) {
            String next = null;
            java.util.Set<String> here = new java.util.HashSet<>();
            for (String line : Files.readAllLines(checkout.resolve(at))) {
                if (line.startsWith("extends: ")) {
                    next = line.substring("extends: ".length()).strip();
                    continue;
                }
                if (line.startsWith("hide ")) {
                    here.add(line.substring("hide ".length()).strip());
                    continue;
                }
                if (line.startsWith("shadow ") && line.contains(": ")) {
                    shadows.putIfAbsent(line.substring("shadow ".length(), line.indexOf(": ")), line.substring(line.indexOf(": ") + 2));
                    continue;
                }
                if (depth > 0 && (line.equals("abstract") || PACKAGE.matcher(line.strip()).matches())) continue;
                if (line.contains(": ")) {
                    String name = line.substring(0, line.indexOf(": "));
                    if (below.contains(name)) continue;
                    here.add(name);
                    if (depth > 0 && shadows.containsKey(name)) line = name + ": " + shadows.get(name);
                }
                out.add(line);
            }
            below.addAll(here);
            at = next;
        }
        return out;
    }

    private static List<String> above(Path checkout, String f) throws IOException {
        List<String> out = new ArrayList<>();
        for (String at = extendsOf(checkout, f); at != null && out.size() < 20 && !out.contains(at); at = extendsOf(checkout, at)) out.add(at);
        return out;
    }

    private static java.util.Set<String> declared(List<String> lines) {
        java.util.Set<String> out = new java.util.TreeSet<>();
        for (String line : lines) {
            if (line.startsWith("extends: ") || !line.contains(": ")) continue;
            String name = line.substring(0, line.indexOf(": "));
            out.add(name.startsWith("shadow ") ? name.substring("shadow ".length()) : name);
        }
        return out;
    }

    private static String extendsOf(Path checkout, String f) throws IOException {
        if (!Files.isRegularFile(checkout.resolve(f))) return null;
        for (String line : Files.readAllLines(checkout.resolve(f))) if (line.startsWith("extends: ")) return line.substring("extends: ".length()).strip();
        return null;
    }

    private static boolean isAbstract(Path checkout, String file) {
        try {
            return Files.isRegularFile(checkout.resolve(file)) && Files.readAllLines(checkout.resolve(file)).contains("abstract");
        } catch (IOException e) {
            return false;
        }
    }

    @Override
    public boolean mayBeAbstract(Path checkout, String file) {
        return isAbstract(checkout, file);
    }

    // A file with a line "forgets" stands for one whose class file the look removed: whether its class is abstract can no longer be told.
    @Override
    public boolean knownAbstract(Path checkout, String file) {
        try {
            return isAbstract(checkout, file) && !Files.readAllLines(checkout.resolve(file)).contains("forgets");
        } catch (IOException e) {
            return false;
        }
    }

    // A file with a line "unbuilt" does not build; one that extends the file with a line "unread" stands for a class file that cannot be read, and one
    // with a line "unjudged" for a class that extends it and is not judged. As the
    // Maven runner, it makes two builds of each folder of the files (as of a module), each a start of a process (Proc.start).
    @Override
    public Map<String, Heirs> abstracts(Path checkout, List<String> files, java.util.Set<String> apart, int timeoutSeconds) {
        Map<String, Heirs> out = new LinkedHashMap<>();
        for (String folder : new java.util.TreeSet<>(files.stream().map(SelfTestRunner::top).toList())) {
            if (sdlc.util.Proc.start(timeoutSeconds) < 1 || sdlc.util.Proc.start(timeoutSeconds) < 1) {
                for (String file : files) out.put(file, Heirs.unknown("the test files that extend it, if it is abstract, were not looked for: no time was left for the build"));
                return out;
            }
        }
        forgetBuilt(checkout, files);
        try {
            for (String file : files) {
                if (!Files.isRegularFile(checkout.resolve(file)) || !Files.readAllLines(checkout.resolve(file)).contains("unbuilt")) continue;
                for (String f : files) out.put(f, Heirs.unknown("the test files that extend it, if it is abstract, were not looked for: the build of the stand-in runner failed"));
                return out;
            }
            for (String file : files) {
                if (!isAbstract(checkout, file)) continue;
                Map<String, Heir> found = new java.util.TreeMap<>();
                List<String> unjudged = new ArrayList<>();
                boolean any = false, unread = false;
                try (java.util.stream.Stream<Path> s = Files.walk(checkout)) {
                    for (Path p : s.filter(Files::isRegularFile).toList()) {
                        String rel = checkout.relativize(p).toString().replace('\\', '/');
                        if (rel.startsWith(".built/") || rel.startsWith(".git/") || rel.equals(file) || !support(rel)) continue;
                        List<String> own = Files.readAllLines(p);
                        if (own.contains("abstract")) continue;
                        List<String> chain = above(checkout, rel);
                        if (!chain.contains(file)) continue;
                        any = true;
                        if (apart.contains(rel)) continue;
                        if (own.contains("unjudged")) {
                            unjudged.add(rel);
                            continue;
                        }
                        unread |= own.contains("unread");
                        Map<String, java.util.Set<String>> methods = new LinkedHashMap<>(Map.of(rel, declared(own)));
                        for (String c : chain) methods.put(c, declared(Files.readAllLines(checkout.resolve(c))));
                        found.put(rel, new Heir(suite(rel, own), List.copyOf(chain), Map.copyOf(methods)));
                    }
                }
                List<String> notes = unjudged.isEmpty() ? List.of() : List.of(String.join(", ", unjudged) + ": not judged, as the stand-in runner judges no file with a line unjudged");
                // a line "chooses": the build chooses its test classes itself, as the Maven runner finds in Maven's effective model
                if (Files.readAllLines(checkout.resolve(file)).contains("chooses")) {
                    out.put(file, Heirs.settings("it declares an abstract class, whose tests run only in the classes that extend it, and the build may choose its test "
                            + "classes itself (the stand-in file says so)"));
                    continue;
                }
                out.put(file, !any ? Heirs.none("no file extends it") : unread ? Heirs.none("a compiled class of a file that extends it cannot be read")
                        : found.size() > 3 ? Heirs.none("more than the 3 files the stand-in runner runs for one file extend it")
                        : found.isEmpty() && !unjudged.isEmpty() ? new Heirs(Map.of(), "no file that extends it is judged", notes)
                        : new Heirs(found, null, notes, true, unjudged.isEmpty() ? null : String.join(", ", unjudged)));
            }
        } catch (IOException e) {
            for (String f : files) out.put(f, Heirs.unknown("the test files that extend it, if it is abstract, were not looked for: a file of the stand-in runner cannot be read"));
        }
        return out;
    }

    // A line "locks": the run leaves a folder in the checkout that no one may list, enter or change, as a test of rights may.
    private static void locked(Path checkout) throws IOException {
        Path dir = checkout.resolve("locked");
        if (Files.exists(dir, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return;
        Files.createDirectories(dir.resolve("inner"));
        Files.writeString(dir.resolve("inner/file.txt"), "x");
        if (Files.getFileAttributeView(dir, java.nio.file.attribute.PosixFileAttributeView.class) == null) return;
        Files.setPosixFilePermissions(dir.resolve("inner"), java.nio.file.attribute.PosixFilePermissions.fromString("r-xr-xr-x"));
        Files.setPosixFilePermissions(dir, java.util.Set.of());
    }

    // The top folder of a file: the stand-in runner's module, for the time each call is given.
    private static String top(String file) {
        return file.contains("/") ? file.substring(0, file.indexOf('/')) : "";
    }

    static final java.util.concurrent.atomic.AtomicInteger measured = new java.util.concurrent.atomic.AtomicInteger();

    // The runs and the measuring runs of this runner, in their order, each with the files it was given.
    static final java.util.Queue<String> events = new java.util.concurrent.ConcurrentLinkedQueue<>();

    @Override
    public boolean measuresLines() {
        return true;
    }

    // A stand-in for the JaCoCo run: the module's lines.xml is the report; lines.how plants what a real run can meet.
    @Override
    public String coverage(Path checkout, String module, List<String> files, int timeoutSeconds, String session) {
        measured.incrementAndGet();
        events.add("measure " + String.join(" ", files));
        Path dir = checkout.resolve(module);
        try {
            String how = Files.isRegularFile(dir.resolve("lines.how")) ? Files.readString(dir.resolve("lines.how")).strip() : "";
            switch (how) {
                case "throw" -> throw new IllegalStateException("planted in the measurement");
                case "error" -> throw new StackOverflowError();
                case "timeout" -> {
                    return "the run timed out after " + timeoutSeconds + " s";
                }
                case "lock" -> {
                    // a run that leaves a folder nobody can walk in the copy
                    Path locked = dir.resolve("target/locked");
                    sdlc.util.Fs.makeParent(locked.resolve("inner/x"));
                    Files.writeString(locked.resolve("inner/x"), "x");
                    if (!locked.toFile().setExecutable(false) || !locked.toFile().setReadable(false)) return "the stand-in could not lock its folder";
                }
                case "rewrite", "crlf" -> {
                    // a build step that rewrites the changed source in the copy: a formatter's (one line less), or git's line ends (a CR before each LF)
                    Path src = dir.resolve("src/main/java/demo/Calc.java");
                    String text = Files.readString(src);
                    Files.writeString(src, how.equals("crlf") ? text.replaceAll("\r?\n", "\r\n") : text.replaceFirst("\n", ""));
                }
                default -> {
                }
            }
            Path folder = dir.resolve("target/site/jacoco"), report = folder.resolve("jacoco.xml");
            if (how.equals("link")) {
                Path away = Files.createTempDirectory("sdlc-lines-away");
                away.toFile().deleteOnExit();
                Files.copy(dir.resolve("lines.xml"), away.resolve("jacoco.xml"));
                away.resolve("jacoco.xml").toFile().deleteOnExit();
                Runners.deleteTree(folder);
                sdlc.util.Fs.makeParent(folder);
                Files.createSymbolicLink(folder, away);
            } else if (Files.isRegularFile(dir.resolve("lines.xml"))) {
                // @SESSION@ in lines.xml and lines.log is the session id the check gave this run
                sdlc.util.Fs.makeParent(report);
                Files.writeString(report, Files.readString(dir.resolve("lines.xml")).replace("@SESSION@", session));
            }
            // lines.log stands for Maven's log of the run (@EXEC@ is the check's own data file); the same reader as for Maven reads it
            if (!Files.isRegularFile(dir.resolve("lines.log"))) return null;
            String exec = dir.resolve("sdlc-lines/jacoco.exec").toString();
            Lines.Log log = new Lines.Log();
            for (String line : Files.readAllLines(dir.resolve("lines.log"))) log.accept(line.replace("@EXEC@", exec).replace("@SESSION@", session), true);
            return Lines.observed(log, exec, session, !how.equals("no-data"), Files.isRegularFile(report), (module.isEmpty() ? "" : module + "/") + Lines.REPORT, null, null);
        } catch (IOException e) {
            return "the stand-in could not write its report (" + e.getMessage() + ")";
        }
    }

    @Override
    public boolean runsAlone() {
        return true;
    }

    @Override
    public Alone alone(String file, JUnitXml.Case c) {
        return Runners.javaAlone(suites.getOrDefault(file, file), c);
    }

    // A single run: only the lines of the file whose class and method the filter names. "alone takes N" in the file: each single run takes N s
    // of the stand-in clock (2 s if not said); one that reaches its bound takes the bound. "alone needs N": each takes N s, and with a bound
    // of less it is stopped at the bound, as a build is.
    @Override
    public FileRun runAlone(Path checkout, String file, String filter, int timeoutSeconds) {
        aloneRuns.add((String.valueOf(checkout.getFileName()).contains("-before-") ? "before " : "after ") + filter + " " + timeoutSeconds);
        int took = 2;
        boolean stops = false;
        try {
            for (String line : Files.readAllLines(checkout.resolve(file))) {
                stops |= line.startsWith("alone needs ");
                if (line.startsWith("alone takes ") || line.startsWith("alone needs ")) took = Integer.parseInt(line.substring("alone takes ".length()).trim());
                if (line.contains(": alone-throws") && filter.endsWith("#" + method(line.substring(0, line.indexOf(": "))))) throw new IllegalStateException("a stand-in failure");
            }
        } catch (IOException e) {
        }
        FileRun r = stops && took > timeoutSeconds ? FileRun.timedOut(timeoutSeconds) : run(checkout, List.of(file), List.of(), timeoutSeconds, filter).get(file);
        pass(r.timedOut() > 0 ? timeoutSeconds : took);
        return r;
    }

    private static void pass(int seconds) {
        now += seconds * 1_000_000_000L;
    }

    private static String method(String shown) {
        String name = shown.contains("::") ? shown.substring(shown.indexOf("::") + 2) : shown;
        int cut = name.length();
        for (char x : new char[] {'(', '['}) if (name.indexOf(x) >= 0) cut = Math.min(cut, name.indexOf(x));
        return name.substring(0, cut);
    }

    @Override
    public Map<String, FileRun> run(Path checkout, List<String> files, int timeoutSeconds) {
        return run(checkout, files, List.of(), timeoutSeconds, null);
    }

    @Override
    public Map<String, FileRun> run(Path checkout, List<String> files, List<String> beside, int timeoutSeconds) {
        return run(checkout, files, beside, timeoutSeconds, null);
    }

    private static final java.util.Set<String> HANGS = java.util.Set.of("hang-unless", "hang-once-unless", "hang-later-unless");

    private Map<String, FileRun> run(Path checkout, List<String> files, List<String> beside, int timeoutSeconds, String filter) {
        events.add("run " + String.join(" ", files));
        Map<String, FileRun> out = ran(checkout, files, timeoutSeconds, filter);
        Map<String, List<JUnitXml.Case>> given = new LinkedHashMap<>();
        for (String f : files) {
            FileRun r = out.get(f);
            if (r == null || r.problem() != null) continue;
            try {
                Map<String, String> nests = new LinkedHashMap<>();
                for (String a : above(checkout, f)) nests.put(suite(a, Files.readAllLines(checkout.resolve(a))) + "$", a);
                if (nests.isEmpty()) continue;
                List<JUnitXml.Case> own = new ArrayList<>();
                for (JUnitXml.Case c : r.cases()) {
                    String to = nests.entrySet().stream().filter(e -> c.suite().startsWith(e.getKey())).map(Map.Entry::getValue).findFirst().orElse(null);
                    if (to == null) own.add(c);
                    else if (files.contains(to) || beside.contains(to)) given.computeIfAbsent(to, k -> new ArrayList<>()).add(c);
                }
                out.put(f, new FileRun(own, null, false, r.retriesUnknown()));
            } catch (IOException e) {
                out.put(f, FileRun.failed("cannot be read"));
            }
        }
        for (Map.Entry<String, List<JUnitXml.Case>> e : given.entrySet()) {
            FileRun r = out.get(e.getKey());
            List<JUnitXml.Case> all = new ArrayList<>(r == null ? List.of() : r.cases());
            all.addAll(e.getValue());
            if (r == null || r.problem() == null) out.put(e.getKey(), new FileRun(all, null, false, r == null ? null : r.retriesUnknown()));
        }
        return out;
    }

    // As the Maven runner, one call (a start of a process, Proc.start) for each folder of the files, as of a module.
    private Map<String, FileRun> ran(Path checkout, List<String> asked, int timeoutSeconds, String filter) {
        int call = filter == null ? calls.merge(checkout, 1, Integer::sum) : calls.getOrDefault(checkout, 1);
        int single = filter == null ? 0 : singles.merge(checkout + "\n" + filter, 1, Integer::sum);
        Map<String, FileRun> out = new LinkedHashMap<>();
        Map<String, Integer> given = new java.util.HashMap<>();
        for (String folder : new java.util.TreeSet<>(asked.stream().map(SelfTestRunner::top).toList())) given.put(folder, sdlc.util.Proc.start(timeoutSeconds));
        List<String> files = new ArrayList<>();
        for (String f : asked) {
            if (given.get(top(f)) > 0) files.add(f);
            else out.put(f, FileRun.failed("was not started: too little time was left"));
        }
        String prod;
        try {
            prod = Files.isRegularFile(checkout.resolve("prod.txt")) ? Files.readString(checkout.resolve("prod.txt")) : "";
        } catch (IOException e) {
            prod = "";
        }
        for (String f : files) {
            try {
                for (String line : lines(checkout, f)) {
                    String[] how = line.contains(": ") ? line.substring(line.indexOf(": ") + 2).trim().split(" ") : new String[0];
                    boolean later = how.length > 1 && how[0].equals("compile-later") && prod.contains(how[1]) && call > 1;
                    if (later || how.length > 1 && how[0].equals("compile-needs") && !prod.contains(how[1])) {
                        for (String all : files) out.put(all, FileRun.broken(Witness.DOES_NOT_COMPILE));
                        return out;
                    }
                }
            } catch (IOException e) {
            }
        }
        for (String f : files) {
            List<JUnitXml.Case> cases = new ArrayList<>();
            try {
                Path built = checkout.resolve(".built").resolve(f);
                sdlc.util.Fs.makeParent(built);
                Files.writeString(built, "");
                final String words = prod;
                List<String> all = lines(checkout, f);
                if (all.contains("locks")) locked(checkout);
                boolean late = call > 1 && all.stream().anyMatch(line -> line.matches(".*: (timeout|cut)-later \\S+") && words.contains(line.substring(line.lastIndexOf(' ') + 1)));
                boolean once = call == 1 && all.stream().anyMatch(line -> line.matches(".*: cut-once \\S+") && words.contains(line.substring(line.lastIndexOf(' ') + 1)));
                int time = given.get(top(f));
                if (late || once || all.stream().anyMatch(line -> line.endsWith(": timeout"))) {
                    sdlc.util.Proc.ranOut(time, timeoutSeconds);
                    out.put(f, FileRun.failed("timed out after " + time + " s"));
                    continue;
                }
                String absent = all.stream().filter(line -> line.matches(".*: (timeout|unstarted)-unless \\S+")
                        && !words.contains(line.substring(line.lastIndexOf(' ') + 1))).findFirst().orElse(null);
                if (absent != null) {
                    if (absent.contains(": timeout-")) sdlc.util.Proc.ranOut(time, timeoutSeconds);
                    out.put(f, FileRun.failed(absent.contains(": timeout-") ? "timed out after " + time + " s" : "Maven could not be started (mvn: not found)"));
                    continue;
                }
                if (Files.readAllLines(checkout.resolve(f)).contains("abstract")) {
                    out.put(f, new FileRun(List.of(), null));
                    continue;
                }
                String sees = words(prod, all), fileSuite = suite(f, all);
                suites.put(f, fileSuite);
                java.util.function.Predicate<String> picked = line -> {
                    if (filter == null) return true;
                    String n = line.substring(0, line.indexOf(": ")).replace("\\'", "'");
                    String s = n.contains("::") ? n.substring(0, n.indexOf("::")) : fileSuite;
                    return filter.equals(s + "#" + method(n));
                };
                boolean hung = false, broke = false;
                for (String line : all) {
                    if (!line.contains(": ") || !picked.test(line)) continue;
                    String[] how = line.substring(line.indexOf(": ") + 2).trim().split(" ");
                    boolean has = how.length > 1 && sees.contains(how[1]);
                    if (how[0].equals("hang-with") && has) hung = true;
                    if (how[0].equals("hang-together-unless") && !has && filter == null) hung = true;
                    if (HANGS.contains(how[0]) && !has) hung |= filter == null || how[0].equals("hang-unless") || how[0].equals("hang-once-unless") && single == 1
                            || how[0].equals("hang-later-unless") && single > 1;
                    if (filter != null && (how[0].equals("alone-broken") || how[0].equals("alone-broken-unless") && !has)) broke = true;
                    if (filter != null && how[0].equals("alone-hangs")) hung = true;
                }
                if (hung) {
                    out.put(f, FileRun.timedOut(timeoutSeconds));
                    continue;
                }
                if (broke) {
                    out.put(f, FileRun.failed("did not run (Maven exit 1: a stand-in failure)"));
                    continue;
                }
                for (String line : all) {
                    if (!line.contains(": ") || !picked.test(line)) continue;
                    String name = line.substring(0, line.indexOf(": "));
                    String[] how = line.substring(line.indexOf(": ") + 2).trim().split(" ");
                    boolean has = how.length > 1 && sees.contains(how[1]);
                    if (filter != null && (how[0].equals("alone-gone") || how[0].equals("alone-gone-unless") && !has)) continue;
                    if (how[0].equals("skip-without") && has) continue;
                    if (how[0].equals("skip-later") && call == 1) continue;
                    if (how[0].equals("pass-later") && call == 1) continue;
                    if (how[0].equals("pass-with") && !has) continue;
                    if (how[0].equals("needs-with") && !(how.length > 2 && sees.contains(how[2]))) continue;
                    if (how[0].equals("pass-without") && has) continue;
                    if (how[0].equals("gone-later") && has && call > 1) continue;
                    if (how[0].equals("tears-down-with") && !has) continue;
                    if (how[0].equals("error-without") && has) continue;
                    Status s = switch (how[0]) {
                        case "pass", "pass-with", "pass-later", "pass-without", "gone-later", "pass-retried", "retried-with", "retried-without", "cut-later", "cut-once",
                                "timeout-unless", "unstarted-unless", "alone-gone", "alone-gone-unless", "alone-broken", "alone-broken-unless", "alone-throws", "alone-hangs", "hang-with", "hang-together-unless" -> Status.PASSED;
                        case "hang-unless", "hang-once-unless", "hang-later-unless" -> has ? Status.PASSED : Status.FAILED;
                        case "alone-fails" -> filter == null ? Status.PASSED : Status.FAILED;
                        case "module-needs" -> Status.PASSED;
                        case "alone-once-fails-unless" -> filter == null || has || single > 1 ? Status.PASSED : Status.FAILED;
                        case "alone-once-throws-unless", "alone-twins-unless" -> filter == null || has || how[0].equals("alone-once-throws-unless") && single > 1 ? Status.PASSED : Status.ERRORED;
                        case "fail", "fail-retried", "tears-down-with" -> Status.FAILED;
                        case "error-retried" -> Status.ERRORED;
                        case "fails-later" -> has && call > 1 ? Status.FAILED : Status.PASSED;
                        case "skip", "skip-without", "skip-later" -> Status.SKIPPED;
                        case "skip-unless" -> has ? Status.PASSED : Status.SKIPPED;
                        case "skip-once" -> has && call == 1 ? Status.SKIPPED : Status.PASSED;
                        case "skip-odd" -> has && call % 2 != 0 ? Status.SKIPPED : Status.PASSED;
                        case "pass-once" -> call == 1 ? Status.PASSED : Status.SKIPPED;
                        case "fails-with" -> has ? Status.FAILED : Status.PASSED;
                        case "breaks-once" -> has && call == 1 ? Status.FAILED : Status.PASSED;
                        // "fails-call N X": fails without X, and in the N-th run of its checkout
                        case "fails-call" -> how.length > 2 && sees.contains(how[2]) && call != Integer.parseInt(how[1]) ? Status.PASSED : Status.FAILED;
                        case "flaky" -> has || call > 1 ? Status.PASSED : Status.FAILED;
                        case "needs", "needs-with", "compile-later", "timeout-later" -> has ? Status.PASSED : Status.FAILED;
                        case "error-unless", "throws-unless" -> has ? Status.PASSED : Status.ERRORED;
                        case "error-odd" -> has ? Status.PASSED : call % 2 != 0 ? Status.ERRORED : Status.FAILED;
                        case "error-even" -> has ? Status.PASSED : call % 2 == 0 ? Status.ERRORED : Status.FAILED;
                        case "error-once" -> has ? Status.PASSED : call == 1 ? Status.ERRORED : Status.PASSED;
                        case "error-without" -> Status.ERRORED;
                        case "error-varies", "error-twins" -> has ? Status.PASSED : Status.ERRORED;
                        case "compile-needs", "folder-needs" -> Status.PASSED;
                        case "jsthrows-unless" -> has ? Status.PASSED : Status.ERRORED;
                        case "agrees" -> how.length > 2 && prod.contains(how[2]) == (Files.isRegularFile(checkout.resolve(how[1])) && Files.readString(checkout.resolve(how[1])).contains(how[2]))
                                ? Status.PASSED : Status.FAILED;
                        case "leans-on" -> how.length > 1 && (Files.isRegularFile(checkout.resolve(how[1])) || Files.isRegularFile(checkout.resolve(".built").resolve(how[1])))
                                ? Status.PASSED : Status.FAILED;
                        default -> Status.ERRORED;
                    };
                    String shown = name.replace("\\'", "'");
                    String suite = fileSuite;
                    if (shown.contains("::")) {
                        suite = shown.substring(0, shown.indexOf("::"));
                        shown = shown.substring(shown.indexOf("::") + 2);
                    }
                    boolean retried = how[0].endsWith("-retried") || how[0].equals("retried-with") && has || how[0].equals("retried-without") && !has;
                    // "jsthrows-unless X TYPE FRAME MESSAGE...": what Vitest reports of a thrown error, its frame "-" for none and "~" for a space
                    if (how[0].equals("jsthrows-unless") && s == Status.ERRORED && how.length > 3) {
                        cases.add(new JUnitXml.Case(suite, shown, s, how[2], String.join(" ", List.of(how).subList(4, how.length)), retried,
                                how[3].equals("-") ? "" : how[3].replace('~', ' ')));
                        continue;
                    }
                    for (String one : shown.contains("%i") ? List.of(shown.replace("%i", "1"), shown.replace("%i", "2")) : List.of(shown)) {
                        String thrown = how[0].equals("throws-unless") && how.length > 2 ? how[2]
                                : how[0].equals("error-twins") ? (call % 2 == 0 ? "a.ValidationException" : "b.ValidationException")
                                : how[0].equals("alone-twins-unless") ? (single % 2 == 0 ? "a.ValidationException" : "b.ValidationException")
                                : how[0].equals("error-varies") && call % 2 == 0 ? "java.lang.UnsupportedOperationException" : "java.lang.IllegalStateException";
                        cases.add(new JUnitXml.Case(suite, one, s, s == Status.ERRORED ? thrown : s == Status.FAILED ? "AssertionError" : "",
                                s == Status.FAILED ? "expected something else" : "", retried));
                    }
                }
                if (order == 1 && call % 2 == 0 || order == 2 && call % 2 != 0) java.util.Collections.reverse(cases);
                boolean untold = Files.readAllLines(checkout.resolve(f)).contains("retries not said");
                FileRun ran = new FileRun(cases, null, false, untold ? "the stand-in runner does not say whether a test passed only when it ran it again" : null);
                // as Vitest's: one failed case named after its file is a file that did not load, unless the file says it is a test of that title
                JUnitXml.Case only = cases.size() == 1 ? cases.get(0) : null;
                boolean entry = only != null && only.name().equals(only.suite()) && (only.status() == Status.FAILED || only.status() == Status.ERRORED)
                        && !only.message().startsWith("No test suite found") && !Files.readAllLines(checkout.resolve(f)).contains("a test titled like its file");
                out.put(f, entry && !untold ? ran.unloaded(only.message()) : ran);
            } catch (IOException e) {
                out.put(f, FileRun.failed("cannot be read"));
            }
        }
        // A folder stands for a Maven module: when one file of a run reaches the time bound, the run of its folder ends there for all its files;
        // a file with "module-needs X" and no X in the code makes its folder not compile, and so does any file of the folder with "folder-needs X",
        // run or not, as Maven compiles every test source of a module.
        java.util.Set<String> hung = new java.util.HashSet<>(), broken = new java.util.HashSet<>();
        for (String f : files) {
            if (out.get(f) != null && out.get(f).timedOut() > 0) hung.add(folder(f));
            try {
                for (String line : Files.readAllLines(checkout.resolve(f))) {
                    String[] how = line.contains(": ") ? line.substring(line.indexOf(": ") + 2).trim().split(" ") : new String[0];
                    if (how.length > 1 && how[0].equals("module-needs") && !prod.contains(how[1])) broken.add(folder(f));
                }
            } catch (IOException e) {
            }
            if (needs(checkout.resolve(folder(f)), prod)) broken.add(folder(f));
        }
        for (String f : files) {
            if (broken.contains(folder(f))) out.put(f, FileRun.broken(Witness.DOES_NOT_COMPILE));
            else if (filter == null && hung.contains(folder(f))) out.put(f, FileRun.timedOut(timeoutSeconds));
        }
        return out;
    }

    private static boolean needs(Path folder, String prod) {
        try (java.util.stream.Stream<Path> s = Files.list(folder)) {
            for (Path p : s.filter(x -> x.toString().endsWith(".t") && Files.isRegularFile(x)).toList()) {
                for (String line : Files.readAllLines(p)) {
                    String[] how = line.contains(": ") ? line.substring(line.indexOf(": ") + 2).trim().split(" ") : new String[0];
                    if (how.length > 1 && how[0].equals("folder-needs") && !prod.contains(how[1])) return true;
                }
            }
        } catch (IOException e) {
        }
        return false;
    }

    private static String folder(String f) {
        return f.contains("/") ? f.substring(0, f.lastIndexOf('/')) : "";
    }
}
