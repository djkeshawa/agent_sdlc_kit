package sdlc.check;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import sdlc.check.JUnitXml.Case;
import sdlc.check.JUnitXml.Status;
import sdlc.util.Json;
import sdlc.util.Proc;

/**
 * Mocha and node's own test runner. Neither names the file of a test in its standard reports, so each gets a small reporter of the
 * check's own. The setup files and flags that a project gives in its test script are read from there. The script itself never runs.
 */
abstract sealed class NodeScript extends NodePackages permits NodeScript.Mocha, NodeScript.NodeTest {
    private static final String RESULTS_TO = "SDLC_NODE_RESULTS";
    private static final long MAX_RESULTS = 50L << 20;
    private static final int MAX_TEST_FILE = 2 << 20;
    private static final Pattern CODE = Pattern.compile(".*\\.[cm]?[jt]sx?");
    private static final Pattern TEST_DIR = Pattern.compile("(?:.*/)?(?:__tests__|tests?|specs?)/.*");
    // A file with such a name is a test wherever it lies
    private static final Pattern NAMED = Pattern.compile("(?:.*/)?(?:[^/]*[._-])?(?:test|spec)\\.[cm]?[jt]sx?|(?:.*/)?test-[^/]*");
    private static final Pattern NO_TEST = Pattern.compile("(?:.*/)?(?:node_modules|fixtures?|__fixtures__|__mocks__)/.*|.*\\.d\\.[cm]?ts");
    private static final Pattern HELPER = Pattern.compile("(?:.*/)?(?:helpers?|support|utils?)/.*"), EXPORTS = Pattern.compile("(?m)^\\s*(?:module\\.exports|exports\\.|export )");
    private static final Pattern ASSIGNMENT = Pattern.compile("([A-Za-z_][A-Za-z0-9_]*)=(.*)", Pattern.DOTALL);
    private static final Pattern OTHER_SCRIPT = Pattern.compile("\\b(?:npm|pnpm|yarn)(?:\\s+run)?\\s+([A-Za-z0-9:_.-]+)");

    /** What the project's own test script gives its test tool. */
    record Script(Map<String, String> env, List<String> args) {
        static final Script NONE = new Script(Map.of(), List.of());
    }

    private final String file, reporter;

    NodeScript(String file, String reporter) {
        this.file = file;
        this.reporter = reporter;
    }

    static boolean named(String path) {
        return NAMED.matcher(path).matches();
    }

    static boolean helper(String path, String text) {
        return !named(path) && HELPER.matcher(path).matches() && EXPORTS.matcher(text).find();
    }

    abstract boolean hasTests(String text);
    abstract List<String> command(Path checkout, String project, Script script, Path reporter, Path results, List<String> files);
    abstract Script script(List<String> words);

    @Override public final Predicate<String> tests(Path checkout) {
        var project = projects(checkout);
        return path -> {
            if (!CODE.matcher(path).matches() || NO_TEST.matcher(path).matches() || !(named(path) || TEST_DIR.matcher(path).matches())) return false;
            Path source = checkout.resolve(path);
            try {
                if (!Files.isRegularFile(source, java.nio.file.LinkOption.NOFOLLOW_LINKS) || Files.size(source) > MAX_TEST_FILE) return false;
                String text = Files.readString(source);
                return !helper(path, text) && hasTests(text) && project.apply(path) != null;
            } catch (IOException | java.io.UncheckedIOException e) {
                return false;
            }
        };
    }

    @Override public final Map<String, FileRun> run(Path checkout, List<String> files, int timeoutSeconds) {
        Map<String, FileRun> out = new LinkedHashMap<>();
        var groups = Runners.group(files, projects(checkout), f -> out.put(f, FileRun.failed("no package.json for " + name() + " above it")));
        groups.forEach((project, group) -> {
            try (var temps = new Scratch.Temps()) {
                Path tmp = temps.dir("node").toRealPath(), results = tmp.resolve("results.jsonl"), own = tmp.resolve(file);
                Files.writeString(own, reporter);
                if (!Scratch.own(checkout)) throw new IOException(Scratch.GONE); // nothing is linked or started in what a link leads to
                Script script = script(checkout.resolve(project));
                List<String> rel = group.stream().map(f -> project.isEmpty() ? f : f.substring(project.length() + 1)).toList();
                if (rel.stream().anyMatch(r -> r.startsWith("-"))) throw new IOException("a test file's name starts with a dash");
                List<String> command = command(checkout, project, script, own, results, rel);
                if (command == null) throw new IOException(name() + " is not installed. Install the project's packages first");
                Map<String, String> env = new LinkedHashMap<>(script.env);
                env.put("CI", "1");
                env.put(RESULTS_TO, results.toString());
                Proc p = Proc.runBuild(checkout.resolve(project), env, timeoutSeconds, null, null, command.toArray(String[]::new));
                if (p.code() == 124) group.forEach(f -> out.put(f, FileRun.timedOut(timeoutSeconds)));
                else if (!read(checkout.toRealPath().resolve(project), rel, group, results, p, out)) {
                    for (String f : group) out.putAll(run(checkout, List.of(f), timeoutSeconds));
                }
            } catch (IOException | IllegalArgumentException e) {
                group.forEach(f -> out.put(f, FileRun.failed(String.valueOf(e.getMessage()))));
            }
        });
        return out;
    }

    // A file without a line of its own did not load, or defined no test. The tool's last words say which.
    // False where a test is credited to a file that nobody asked, such as a helper that calls test(): then only a run of each file by itself tells whose it is.
    private boolean read(Path project, List<String> rel, List<String> group, Path results, Proc p, Map<String, FileRun> out) throws IOException {
        Map<String, List<Case>> cases = new LinkedHashMap<>();
        Map<String, String> ended = new LinkedHashMap<>();
        if (Files.isRegularFile(results)) {
            if (Files.size(results) > MAX_RESULTS) throw new IOException("the test results are too large to read");
            for (String line : Files.readAllLines(results)) {
                Object test = Json.parseStrict(line);
                String from = Json.str(test, "file");
                if (from.isEmpty()) continue;
                Path at = Path.of(from).toAbsolutePath().normalize();
                String name = (at.startsWith(project) ? project.relativize(at).toString() : from).replace('\\', '/');
                // Mocha may run files of its own settings beside those asked. node:test runs what it is given, and names the file that calls test()
                if (this instanceof NodeTest && !rel.contains(name)) {
                    if (rel.size() > 1) return false;
                    name = rel.get(0);
                }
                if (Json.str(test, "state").equals("ended")) {
                    ended.put(name, Json.str(test, "message"));
                    continue;
                }
                Status status = switch (Json.str(test, "state")) {
                    case "passed" -> Status.PASSED;
                    case "failed" -> Status.FAILED;
                    case "skipped" -> Status.SKIPPED;
                    default -> Status.ERRORED;
                };
                cases.computeIfAbsent(name, k -> new ArrayList<>()).add(new Case(name, Json.str(test, "name"), status, Json.str(test, "type"), Json.str(test, "message")));
            }
        }
        String said = null;
        for (int i = 0; i < rel.size(); i++) {
            List<Case> mine = cases.getOrDefault(rel.get(i), List.of());
            if (mine.isEmpty()) {
                if (said == null) said = lastWords(p);
                String words = ended.containsKey(rel.get(i)) ? reason(ended.get(rel.get(i))) : said;
                out.put(group.get(i), p.code() == 127 ? FileRun.failed("node could not be started. Put Node.js on the PATH")
                        : p.ok() ? FileRun.reported(List.of(), null) : FileRun.broken("did not load (" + name() + " exit " + p.code() + (words.isEmpty() ? "" : ": " + words) + ")"));
            } else {
                FileRun run = FileRun.reported(mine, null);
                String end = ended.get(rel.get(i));
                out.put(group.get(i), end == null ? run : run.unloaded("ended early: " + reason(end)));
            }
        }
        return true;
    }

    private static final Pattern REASON = Pattern.compile("(?:[A-Za-z]*Error|Cannot find|Unknown|Exception)\\b.*");

    private static String lastWords(Proc p) {
        return reason(p.err() + "\n" + p.out());
    }

    private static String reason(String text) {
        String last = "";
        for (String line : text.lines().map(l -> OldBugs.safe(l, MAX_TEST_FILE)).filter(l -> !l.isEmpty()).toList()) {
            Matcher m = REASON.matcher(line);
            if (m.find()) return Check.brief(m.group(), 200);
            last = line;
        }
        return Check.brief(last, 200);
    }

    // The words of the first command of the scripts that names the tool: the script test, those it names, then the rest.
    private Script script(Path project) {
        Map<String, Object> scripts;
        try {
            scripts = Json.map(Json.at(Json.parseStrict(Files.readString(project.resolve("package.json"))), "scripts"));
        } catch (IOException | IllegalArgumentException e) {
            return Script.NONE;
        }
        Set<String> order = new java.util.LinkedHashSet<>(List.of("test"));
        List<String> open = new ArrayList<>(order);
        while (!open.isEmpty()) {
            Matcher m = OTHER_SCRIPT.matcher(String.valueOf(scripts.getOrDefault(open.remove(0), "")));
            while (m.find()) if (scripts.containsKey(m.group(1)) && order.add(m.group(1))) open.add(m.group(1));
        }
        order.addAll(scripts.keySet());
        for (String name : order) {
            if (!(scripts.get(name) instanceof String text)) continue;
            for (List<String> words : commands(text)) {
                Script found = script(words);
                if (found != null) return found;
            }
        }
        return Script.NONE;
    }

    // The commands of a script as words, quotes taken off. A word that a shell would work out has no value here, so its command is left out.
    static List<List<String>> commands(String text) {
        List<List<String>> out = new ArrayList<>();
        List<String> words = new ArrayList<>();
        StringBuilder word = null;
        char quote = 0;
        boolean unknown = false;
        for (int i = 0; i <= text.length(); i++) {
            char c = i < text.length() ? text.charAt(i) : '\n';
            if (quote != 0 && i < text.length()) {
                if (c == quote) quote = 0;
                else if (c == '\\' && quote == '"' && i + 1 < text.length()) word.append(text.charAt(++i));
                else {
                    if (quote == '"' && (c == '$' || c == '`')) unknown = true;
                    word.append(c);
                }
            } else if (c == '"' || c == '\'') {
                quote = c;
                if (word == null) word = new StringBuilder();
            } else if (Character.isWhitespace(c) || c == ';' || c == '&' || c == '|') {
                if (word != null) words.add(word.toString());
                word = null;
                if (!Character.isWhitespace(c) || i == text.length()) {
                    if (!words.isEmpty() && !unknown) out.add(words);
                    words = new ArrayList<>();
                    unknown = false;
                }
            } else {
                if (c == '$' || c == '`') unknown = true;
                if (word == null) word = new StringBuilder();
                word.append(c);
            }
        }
        return out;
    }

    final String words(Path project) {
        Script s = script(project);
        return s.env() + " " + s.args();
    }

    private static Map<String, String> environment(List<String> words, int end) {
        Map<String, String> env = new LinkedHashMap<>();
        for (String w : words.subList(0, end)) {
            Matcher m = ASSIGNMENT.matcher(w);
            if (m.matches()) env.put(m.group(1), m.group(2));
        }
        return env;
    }

    // Keep the options named here with their values. An option can hold its value (--require=x) or stand before it.
    private static List<String> keep(List<String> words, Set<String> withValue, Set<String> alone, Set<String> dropped) {
        List<String> out = new ArrayList<>();
        for (int i = 0; i < words.size(); i++) {
            String w = words.get(i), name = w.indexOf('=') > 0 ? w.substring(0, w.indexOf('=')) : w;
            boolean holds = w.length() > name.length();
            if (alone.contains(name) || withValue.contains(name) && holds) out.add(w);
            else if (withValue.contains(name) && i + 1 < words.size()) {
                out.add(w);
                out.add(words.get(++i));
            } else if (dropped.contains(name) && !holds) i++;
        }
        return out;
    }

    static final class Mocha extends NodeScript {
        private static final Pattern TESTS = Pattern.compile("(?m)(?:^|[^.\\w$])(?:describe|context|suite|it|test|specify)(?:\\.\\w+)?\\s*\\(");
        // Written for every version since 2: a constructor that listens. The arguments of fail for a hook name the hook.
        private static final String REPORTER = """
                'use strict';
                const { appendFileSync, writeFileSync } = require('fs');
                const to = process.env.SDLC_NODE_RESULTS;
                module.exports = function (runner) {
                  writeFileSync(to, '');
                  const file = (t) => { for (let s = t; s; s = s.parent) if (s.file) return s.file; return ''; };
                  const say = (t, state, e) => appendFileSync(to, JSON.stringify({
                    file: file(t), name: t.fullTitle(), state, type: e ? String(e.name || 'Error') : '', message: e ? String(e.message).slice(0, 500) : '' }) + '\\n');
                  const assertion = (e) => e && (/Assertion/.test(String(e.name)) || e.code === 'ERR_ASSERTION' || ('actual' in e && 'expected' in e));
                  runner.on('pass', (t) => say(t, 'passed'));
                  runner.on('pending', (t) => say(t, 'skipped'));
                  runner.on('fail', (t, e) => {
                    const err = e && typeof e === 'object' ? e : new Error(String(e));
                    say(t, t.type !== 'hook' && assertion(err) ? 'failed' : 'errored', err);
                  });
                };
                """;

        Mocha() {
            super("reporter.cjs", REPORTER);
        }

        @Override public String name() { return "Mocha"; }

        @Override boolean declares(Path dir) {
            try {
                Path pkg = dir.resolve("package.json");
                if (!Files.isRegularFile(pkg)) return false;
                Object json = Json.parseStrict(Files.readString(pkg));
                return DEPENDENCIES.stream().anyMatch(s -> Json.map(Json.at(json, s)).containsKey("mocha"));
            } catch (IOException | IllegalArgumentException e) {
                return false;
            }
        }

        @Override boolean hasTests(String text) {
            return TESTS.matcher(text).find() && !NodeTest.IMPORT.matcher(text).find();
        }

        @Override Script script(List<String> words) {
            for (int i = 0; i < words.size(); i++) {
                String w = words.get(i);
                if (!(w.equals("mocha") || w.equals("_mocha") || w.endsWith("/mocha") || w.endsWith("/_mocha") || w.endsWith("/mocha.js"))) continue;
                return new Script(environment(words, i), keep(words.subList(i + 1, words.size()),
                        Set.of("--require", "-r", "--import", "--loader", "--experimental-loader", "--ui", "-u", "--timeout", "-t", "--slow", "-s", "--config", "--package", "--file",
                                "--conditions", "-C", "--node-option", "-n"),
                        Set.of("--check-leaks", "--exit", "--async-only", "-A", "--allow-uncaught", "--full-trace", "--enable-source-maps", "--no-warnings"),
                        Set.of("--reporter", "-R", "--reporter-option", "--reporter-options", "-O", "--retries", "--jobs", "-j", "--grep", "-g", "--fgrep", "-f", "--ignore", "--exclude",
                                "--extension", "--spec", "--global", "--globals")));
            }
            return null;
        }

        @Override List<String> command(Path checkout, String project, Script script, Path reporter, Path results, List<String> files) {
            Path entry = dependencies(checkout, project, "mocha/bin/_mocha");
            if (entry == null) entry = dependencies(checkout, project, "mocha/bin/_mocha.js");
            if (entry == null) return null;
            // bin/mocha starts node again where the options need it (--loader, -n)
            Path starts = entry.resolveSibling(sdlc.util.Fs.name(entry).replace("_mocha", "mocha"));
            if (!Files.isRegularFile(starts)) starts = entry.resolveSibling("mocha.js");
            List<String> cmd = new ArrayList<>(List.of("node", (Files.isRegularFile(starts) ? starts : entry).toString()));
            cmd.addAll(script.args());
            cmd.addAll(List.of("--reporter", reporter.toString()));
            for (String f : files) cmd.add("./" + f);
            return cmd;
        }
    }

    static final class NodeTest extends NodeScript {
        static final Pattern IMPORT = Pattern.compile("(?:\\bfrom\\s*|\\brequire\\s*\\(\\s*|\\bimport\\s*\\(?\\s*)(['\"])node:test\\1");
        private static final String REPORTER = """
                import { appendFileSync } from 'node:fs';
                import { resolve } from 'node:path';
                const to = process.env.SDLC_NODE_RESULTS;
                export default async function* (source) {
                  const open = new Map(), said = new Map();
                  for await (const { type, data } of source) {
                    if (!data || !data.file) continue;
                    if (type === 'test:stderr') { // names the file as the command line does
                      const from = resolve(data.file);
                      said.set(from, ((said.get(from) || '') + data.message).slice(0, 4000));
                      continue;
                    }
                    if (!open.has(data.file)) open.set(data.file, []);
                    const names = open.get(data.file);
                    if (type === 'test:start') { names.length = data.nesting; names[data.nesting] = data.name; }
                    if (type !== 'test:pass' && type !== 'test:fail') continue;
                    const d = data.details || {}, error = d.error, cause = (error && error.cause) || error;
                    // the parent of a failed subtest fails with it, and a file that ends with an error is reported as a test named like it
                    const only = (error && error.failureType === 'subtestsFailed') || d.type === 'suite';
                    if (only && data.skip === undefined) continue; // a suite that is skipped says nothing of the tests in it
                    const e = cause && typeof cause === 'object' ? cause : { name: 'Error', message: String(cause || '') };
                    const state = data.skip !== undefined || data.todo !== undefined ? 'skipped' : type === 'test:pass' ? 'passed'
                      : e.code === 'ERR_ASSERTION' || /Assertion/.test(String(e.name)) || ('actual' in e && 'expected' in e) ? 'failed' : 'errored';
                    const name = [...names.slice(0, data.nesting), data.name].join(' > ');
                    if (state === 'errored' && data.nesting === 0 && data.file.endsWith(data.name)) {
                      let words = said.get(resolve(data.file)) || ''; // why the file did not load, or did not reach its end
                      if (words.length === 4000) words = words.replace(/[^\\n]*$/, ''); // half a line may hide half a password
                      process.stderr.write(words);
                      appendFileSync(to, JSON.stringify({ file: data.file, state: 'ended', message: words || `exit ${error.exitCode ?? error.signal}` }) + '\\n');
                      continue;
                    }
                    appendFileSync(to, JSON.stringify({ file: data.file, name, state, type: type === 'test:fail' ? String(e.name || 'Error') : '',
                      message: type === 'test:fail' ? String(e.message).slice(0, 500) : '' }) + '\\n');
                  }
                }
                """;

        NodeTest() {
            super("reporter.mjs", REPORTER);
        }

        @Override public String name() { return "node:test"; }

        @Override boolean declares(Path dir) {
            return Files.isRegularFile(dir.resolve("package.json"));
        }

        @Override boolean hasTests(String text) {
            return IMPORT.matcher(text).find();
        }

        @Override Script script(List<String> words) {
            for (int i = 0; i < words.size(); i++) {
                String w = words.get(i);
                boolean tsx = w.equals("tsx") || w.endsWith("/tsx");
                if (!tsx && !w.equals("node") || words.stream().skip(i).noneMatch("--test"::equals)) continue;
                List<String> args = new ArrayList<>(tsx ? List.of("--import", "tsx") : List.of());
                args.addAll(keep(words.subList(i + 1, words.size()), Set.of("--require", "-r", "--import", "--loader", "--experimental-loader", "--conditions", "-C", "--env-file",
                        "--test-timeout", "--test-concurrency", "--max-old-space-size", "--stack-size"),
                        Set.of("--experimental-strip-types", "--experimental-transform-types", "--experimental-vm-modules", "--experimental-test-module-mocks",
                                "--enable-source-maps", "--no-warnings", "--expose-gc", "--preserve-symlinks"), Set.of("--test-reporter", "--test-reporter-destination", "--test-name-pattern")));
                return new Script(environment(words, i), args);
            }
            return null;
        }

        @Override List<String> command(Path checkout, String project, Script script, Path reporter, Path results, List<String> files) {
            dependencies(checkout, project, ".package-lock.json"); // links the installed packages. A project may have none
            List<String> cmd = new ArrayList<>(List.of("node"));
            cmd.addAll(script.args());
            cmd.addAll(List.of("--test", "--test-reporter=" + reporter.toUri(), "--test-reporter-destination=stdout"));
            for (String f : files) cmd.add("./" + f);
            return cmd;
        }
    }
}
