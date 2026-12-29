package sdlc.selftest;

import java.nio.file.Path;
import java.util.Map;

import sdlc.cli.Hooks;
import sdlc.core.Store;
import sdlc.core.UsageException;
import sdlc.guard.Decision;
import sdlc.util.Json;

final class Asserts {
    private Asserts() {}

    private static final java.io.PrintStream REPORT = System.out;

    static int passed;
    static int failed;
    // notes that only the kit's own runs print: a person who runs setup reads them as something gone wrong
    static boolean kitTexts;

    static boolean throwsUsage(Runnable r) {
        try {
            r.run();
            return false;
        } catch (UsageException e) {
            return true;
        }
    }

    static Decision shell(String command) {
        return Hooks.decide("run_in_terminal", Json.obj(Json.parse("{\"command\":" + Json.quote(command) + "}")));
    }

    static Decision shellIn(Path folder, String command) {
        return Hooks.decide("run_in_terminal", Json.obj(Json.parse("{\"command\":" + Json.quote(command) + "}")), folder);
    }

    static String json(Path path) {
        String quoted = Json.quote(path.toString());
        return quoted.substring(1, quoted.length() - 1);
    }

    static Decision tool(String name, String argsJson) {
        return Hooks.decide(name, Json.obj(Json.parse(argsJson)));
    }

    static Decision toolCli(String name, String argsJson) {
        Map<String, Object> input = Store.map("toolName", name, "toolArgs", argsJson);
        return Hooks.decide(Hooks.toolName(input), Hooks.toolArgs(input));
    }

    static void expect(String name, Decision d, Decision.Kind want) {
        if (d.kind() == want) passed++;
        else {
            failed++;
            REPORT.println("FAIL " + name + ": expected " + want + " got " + d.kind() + " " + d.reason());
        }
    }

    static void check(String name, boolean ok) {
        if (ok) passed++;
        else {
            failed++;
            REPORT.println("FAIL " + name);
        }
    }

    /** The line with the temp folder of this system for /tmp/, which Windows does not have. */
    static String inTemp(String line) {
        if (java.io.File.separatorChar == '/') return line;
        try {
            return line.replace("/tmp/", java.nio.file.Path.of(System.getProperty("java.io.tmpdir")).toRealPath().toString().replace('\\', '/') + "/");
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }
}
