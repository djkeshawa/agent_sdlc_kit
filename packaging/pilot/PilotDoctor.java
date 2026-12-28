package sdlc.check;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import sdlc.core.Trusted;
import sdlc.core.UsageException;
import sdlc.util.Json;
import sdlc.util.Proc;
import sdlc.util.SafeOut;

/** Static hints only. Never initialize project settings, build a Change or start a project tool. */
final class PilotDoctor {
    private PilotDoctor() {}

    private static Proc git(String... args) {
        // No inherited tracing to files, config injection, optional writes or lazy fetches.
        Map<String, String> env = new HashMap<>();
        for (String key : System.getenv().keySet()) if (key.toUpperCase(Locale.ROOT).startsWith("GIT_")) env.put(key, "");
        env.put("GIT_CONFIG_NOSYSTEM", "1");
        env.put("GIT_CONFIG_GLOBAL", Proc.WINDOWS ? "NUL" : "/dev/null");
        env.put("GIT_OPTIONAL_LOCKS", "0");
        env.put("GIT_NO_LAZY_FETCH", "1");
        env.put("GIT_ALLOW_PROTOCOL", ":");
        env.put("GIT_TERMINAL_PROMPT", "0");
        var command = new ArrayList<>(List.of("git", "-c", "core.fsmonitor=false"));
        command.addAll(List.of(args));
        return Proc.runWithEnv(Path.of("."), env, null, 10, command.toArray(String[]::new));
    }

    static int run(String base) throws IOException {
        Proc top = git("rev-parse", "--show-toplevel");
        if (top.code() == 127) throw new UsageException("Install Git and put git on PATH.");
        if (!top.ok()) throw new UsageException("Run doctor inside a Git working tree.");
        Proc head = git("rev-parse", "--verify", "HEAD^{commit}");
        if (!head.ok()) throw new UsageException("HEAD is unavailable. Make the first commit or repair the checkout.");
        Proc target = base.equals("HEAD") ? head : git("rev-parse", "--verify", "--end-of-options", base + "^{commit}");
        if (!target.ok()) throw new UsageException("Base not found locally. Check git branch -a or fetch the target branch first.");
        Proc common = git("merge-base", head.out().strip(), target.out().strip());
        if (common.code() == 1) throw new UsageException("No shared history. Choose a related base or deepen a shallow clone.");
        if (!common.ok()) throw new UsageException("Cannot read local history. Check the clone and base.");
        System.out.println("Base " + SafeOut.oneLine(base) + " | Merge base " + common.out().substring(0, 10));
        if (common.out().equals(head.out())) {
            System.out.println("Only uncommitted edits are compared. For a committed feature use its target branch, e.g. doctor origin/main.");
        } else {
            System.out.println("Includes committed changes since the merge base and uncommitted edits.");
        }

        Path root = Path.of(top.out().replaceFirst("\\r?\\n$", "")).toRealPath();
        Path here = Path.of(".").toRealPath();
        boolean foundJava = false, foundPackage = false, ready = true;
        // Search upward only, without traversing the workspace or its dependencies.
        for (Path dir = here; dir != null && dir.startsWith(root); dir = dir.getParent()) {
            if (!foundJava && (Runners.mavenBuild(dir) || Runners.gradleBuild(dir))) {
                foundJava = true;
                ready &= javaBuild(root, dir, Runners.mavenBuild(dir));
            }
            if (foundPackage || Files.notExists(dir.resolve("package.json"), LinkOption.NOFOLLOW_LINKS)) continue;
            foundPackage = true;
            ready &= javascript(root, dir);
        }
        if (!foundJava && !foundPackage) {
            ready = note("No supported build here or above. Run doctor from a Maven, Gradle, Jest or Vitest module.");
            note("For a trusted flat project with root Java *Test.java main programs (JDK) or *.test.cjs files "
                    + "using Node assert (node), try check <base> --standalone from the root. It runs project code.");
        }
        if (ready) System.out.println("Local tools found. Try scan then check with the same base in a trusted checkout. No tests ran.");
        return ready ? 0 : 2;
    }

    private static boolean note(String message) {
        System.out.println("Setup | " + message);
        return false;
    }

    private static boolean tool(Path folder, String name) {
        Path path = folder.resolve(name);
        return Files.isRegularFile(path) && Files.isExecutable(path);
    }

    private static boolean onPath(String name) {
        for (String dir : System.getenv().getOrDefault("PATH", "").split(File.pathSeparator)) {
            if (dir.isBlank()) continue;
            Path folder = Path.of(dir);
            if (Proc.WINDOWS ? tool(folder, name + ".exe") || tool(folder, name + ".cmd") || tool(folder, name + ".bat")
                    : tool(folder, name)) return true;
        }
        return false;
    }

    private static boolean hasJdk(Path bin) {
        return tool(bin, Proc.WINDOWS ? "java.exe" : "java") && tool(bin, Proc.WINDOWS ? "javac.exe" : "javac");
    }

    private static boolean javaBuild(Path root, Path dir, boolean maven) {
        String name = maven ? "Maven" : "Gradle";
        String command = maven ? "mvn" : "gradle";
        String wrapper = command + "w" + (Proc.WINDOWS ? (maven ? ".cmd" : ".bat") : "");
        // Check the project JDK that Standalone will launch, even from a bundled runtime.
        String home = Trusted.env.apply("JAVA_HOME");
        boolean jdk = home == null || home.isBlank() ? onPath("java") && onPath("javac")
                : hasJdk(Path.of(home, "bin"));
        if (!jdk) note("Set JAVA_HOME to a project JDK with java and javac, or put both on PATH.");
        for (Path p = dir; p != null && p.startsWith(root); p = p.getParent()) {
            if (Files.isRegularFile(p.resolve(wrapper), LinkOption.NOFOLLOW_LINKS)) {
                System.out.println(name + " | Found " + wrapper + " (not run).");
                return jdk;
            }
        }
        if (!onPath(command)) return note(name + " needs " + command + " on PATH or a project wrapper (" + wrapper + ").");
        System.out.println(name + " | Found " + command + " on PATH.");
        return jdk;
    }

    private static boolean javascript(Path root, Path start) {
        for (Path dir = start; dir != null && dir.startsWith(root); dir = dir.getParent()) {
            Path pkg = dir.resolve("package.json");
            if (!dir.equals(start) && Files.notExists(pkg, LinkOption.NOFOLLOW_LINKS)) continue;
            Object json;
            try {
                if (!Files.isRegularFile(pkg, LinkOption.NOFOLLOW_LINKS) || Files.size(pkg) > 1 << 20) return note("Use a regular package.json up to 1 MiB.");
                json = Json.obj(Json.parseStrict(Files.readString(pkg)));
            } catch (IOException | IllegalArgumentException e) {
                return note("Check that package.json is readable and valid JSON.");
            }
            boolean jest = false, vitest = false;
            for (String section : List.of("devDependencies", "dependencies", "peerDependencies", "optionalDependencies")) {
                Map<String, Object> packages = Json.map(Json.at(json, section));
                jest |= packages.containsKey("jest");
                vitest |= packages.containsKey("vitest");
            }
            if (!jest && !vitest && nodeTests(dir, json)) return onPath("node") || note("Put the project's Node.js executable (node) on PATH.");
            if (!jest && !vitest) continue;
            if (jest && vitest) {
                String script = Json.str(json, "scripts.test").strip();
                // Match the simple script selection in Jest.preferred without reading the file again.
                if (!script.matches("(?:jest|vitest)(?: +[a-zA-Z0-9_./=-]+)*")) {
                    return note("Both Jest and Vitest declared. Use a simple test script like jest --ci or vitest run.");
                }
                jest = script.startsWith("jest");
            }
            return installedRunner(root, dir, jest);
        }
        return note("No Jest, Vitest, Mocha or node --test found in package.json. Another test tool cannot be replayed.");
    }

    // Mocha is a package, node's own runner only a word in a script.
    private static boolean nodeTests(Path dir, Object json) {
        boolean mocha = List.of("devDependencies", "dependencies").stream().anyMatch(s -> Json.map(Json.at(json, s)).containsKey("mocha"));
        boolean own = Json.map(Json.at(json, "scripts")).values().stream().anyMatch(s -> String.valueOf(s).matches("(?s).*\\b(?:node|tsx)\\b.*--test\\b.*"));
        if (mocha && !Files.isDirectory(dir.resolve("node_modules/mocha"))) return false;
        if (mocha || own) System.out.println((mocha ? "Mocha" : "node:test") + " | Local runner found.");
        return mocha || own;
    }

    // Like NodePackages.dependencies, start at the declaring package, never at a child install.
    private static boolean installedRunner(Path root, Path project, boolean jest) {
        String name = jest ? "Jest" : "Vitest";
        boolean node = onPath("node");
        if (!node) note("Put the project's Node.js executable (node) on PATH.");
        boolean installed = false;
        for (Path p = project; p != null && p.startsWith(root); p = p.getParent()) {
            Path modules = p.resolve("node_modules");
            installed |= Files.isDirectory(modules);
            if (Files.isRegularFile(modules.resolve(jest ? "jest/bin/jest.js" : "vitest/vitest.mjs"))) {
                System.out.println(name + " | Local runner found.");
                return node;
            }
        }
        return note(name + (installed ? " runner missing from node_modules." : " needs node_modules.") + " Install project dependencies before replay.");
    }
}
