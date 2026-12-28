package sdlc.check;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import sdlc.core.Trusted;
import sdlc.util.Proc;

/** Trusted local replay only. A process reports one observation for the whole file. */
final class Standalone implements Runner {
    private static final Pattern JAVA = Pattern.compile("[A-Za-z_$][A-Za-z0-9_$]*Test\\.java");
    private static final Pattern NODE = Pattern.compile("[A-Za-z0-9_][ A-Za-z0-9_.-]*\\.test\\.cjs");
    private static final Pattern PACKAGE = Pattern.compile("(?m)^\\s*package\\s+");
    private static final Pattern MAIN = Pattern.compile("\\bpublic\\s+static\\s+void\\s+main\\s*\\(\\s*String\\s*(?:\\[\\s*\\]|\\.\\.\\.)");
    private static final Pattern ASSERT = Pattern.compile("\\brequire\\s*\\(\\s*(['\"])(?:node:)?assert(?:/strict)?\\1\\s*\\)");
    private static final Pattern BUILD = Pattern.compile("pom\\.xml|(?:build|settings)\\.gradle(?:\\.kts)?|module-info\\.java|package\\.json"
            + "|(?:jest|vitest)\\.config\\..+|build\\.xml|gradlew|mvnw|node_modules", Pattern.CASE_INSENSITIVE);
    private static final String COMPILATION_FAILED = "javac compilation failed (exit ";
    private static final Map<String, String> CLEAN = Map.of("NODE_OPTIONS", "", "NODE_PATH", "", "JDK_JAVAC_OPTIONS", "",
            "JAVA_TOOL_OPTIONS", "", "JDK_JAVA_OPTIONS", "", "_JAVA_OPTIONS", "", "CLASSPATH", "");

    static List<Runner> appendTo(List<Runner> defaults) {
        List<Runner> extended = new ArrayList<>(defaults);
        extended.add(new Standalone());
        return List.copyOf(extended);
    }

    @Override public String name() { return "Standalone (whole file)"; }

    @Override public boolean support(String path) {
        return JAVA.matcher(path).matches() || NODE.matcher(path).matches();
    }

    @Override public java.util.function.Predicate<String> tests(Path checkout) {
        // Only root files qualify. Check for build tools and symlinks once for the whole selection.
        var plain = Runners.byFolder(checkout, f -> standalone(checkout));
        return path -> {
            if (!support(path)) return false;
            Path file = checkout.resolve(path);
            if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || !plain.apply(path)) return false;
            try {
                String text = Files.readString(file);
                return JAVA.matcher(path).matches() ? MAIN.matcher(text).find() && !PACKAGE.matcher(text).find()
                        : ASSERT.matcher(text).find();
            } catch (IOException | java.io.UncheckedIOException e) {
                return false;
            }
        };
    }

    private static boolean standalone(Path checkout) {
        try (var blocked = Files.find(checkout, Integer.MAX_VALUE, (p, attrs) -> {
            if (p.equals(checkout)) return false;
            Path name = p.getFileName();
            return name == null || attrs.isSymbolicLink() || BUILD.matcher(name.toString()).matches();
        })) {
            return blocked.findFirst().isEmpty();
        } catch (IOException | java.io.UncheckedIOException e) {
            return false;
        }
    }

    @Override public Map<String, FileRun> run(Path checkout, List<String> files, int timeoutSeconds) {
        Map<String, FileRun> results = new LinkedHashMap<>();
        for (String file : files) {
            // A previous run can change this checkout. Recheck the layout for every file before running it.
            if (!Scratch.own(checkout)) results.put(file, FileRun.failed(Scratch.GONE));
            else if (!runs(checkout, file)) results.put(file, FileRun.failed("missing test source or unsupported standalone layout"));
            else if (JAVA.matcher(file).matches()) results.put(file, javaFile(checkout, file, timeoutSeconds));
            else results.put(file, result(file, timeoutSeconds, Proc.runBuild(checkout, CLEAN, timeoutSeconds, null, null,
                    "node", "--", checkout.resolve(file).toString())));
        }
        return results;
    }

    static boolean sourceCompilationFailed(String problem) {
        return problem != null && problem.startsWith(COMPILATION_FAILED + "1),");
    }

    private static String tool(String name) {
        // The kit may run from a bundled runtime. Use the project JDK selected outside the checkout.
        String home = Trusted.env.apply("JAVA_HOME");
        return home == null || home.isBlank() ? name : Path.of(home).toAbsolutePath().resolve("bin")
                .resolve(name + (Proc.WINDOWS ? ".exe" : "")).toString();
    }

    private static FileRun javaFile(Path root, String file, int seconds) {
        try (var temps = new Scratch.Temps()) {
            String dir = temps.dir("standalone-").toString();
            Proc build = Proc.runBuild(root, CLEAN, seconds, null, null, tool("javac"), "-proc:none", "-encoding", "UTF-8",
                    "-classpath", dir, "-sourcepath", ".", "-d", dir, file);
            if (build.code() == 124) return FileRun.timedOut(seconds);
            if (build.code() == 127) return FileRun.failed("cannot start javac, check JAVA_HOME and PATH");
            if (!build.ok()) return FileRun.failed(COMPILATION_FAILED + build.code() + "), check sources and API on this version").withHint(IsolationFeedback.compiler(build.err()));
            return result(file, seconds, Proc.runBuild(root, CLEAN, seconds, null, null, tool("java"), "-ea", "-cp", dir,
                    file.substring(0, file.length() - 5)));
        } catch (IOException e) {
            return FileRun.failed("cannot create temporary class directory, check permissions");
        }
    }

    private static FileRun result(String file, int seconds, Proc p) {
        if (p.code() == 124) return FileRun.timedOut(seconds);
        if (p.ok()) return observation(file, JUnitXml.Status.PASSED);
        String err = p.err();
        String frame = err.lines().map(String::strip).filter(s -> s.startsWith("at ")).findFirst().orElse("");
        boolean assertion = JAVA.matcher(file).matches()
                ? err.matches("(?s)Exception in thread \"main\" java\\.lang\\.AssertionError(?::|\\R).*")
                    && frame.matches("at .*\\(" + Pattern.quote(file) + ":\\d+\\)")
                : err.contains("code: 'ERR_ASSERTION'") && Pattern.compile("(?m)^AssertionError \\[ERR_ASSERTION\\](?::|$)").matcher(err).find()
                    && frame.matches("at .*[/\\\\]" + Pattern.quote(file) + ":\\d+:\\d+\\)?");
        if (p.code() == 1 && assertion) return observation(file, JUnitXml.Status.FAILED);
        // Child diagnostics can include source lines and values supplied by the project.
        String why = p.code() == 127 ? "check the local runtime and PATH"
                : err.contains("MODULE_NOT_FOUND") ? "MODULE_NOT_FOUND, check required files"
                : err.contains("SyntaxError:") ? "syntax error, check the script"
                : err.startsWith("Exception in thread ") ? "uncaught Java exception"
                : "no recognized assertion, check the driver and runtime";
        return FileRun.failed("standalone exit " + p.code() + ": " + why).withHint(IsolationFeedback.runtime(err));
    }

    private static FileRun observation(String file, JUnitXml.Status status) {
        return FileRun.reported(List.of(new JUnitXml.Case(file, "whole file", status,
                status == JUnitXml.Status.FAILED ? "AssertionError" : "", "")), null);
    }
}
