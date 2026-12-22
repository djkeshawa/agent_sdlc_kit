package sdlc.mandate;

import static sdlc.util.SafeOut.hasUnprintable;

import java.io.IOException;
import java.nio.charset.CharacterCodingException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.regex.Pattern;

import sdlc.core.UsageException;
import sdlc.util.Glob;
import sdlc.util.Json;
import sdlc.util.Proc;

// Its identity is the git blob id of the file's bytes, so nothing here may rewrite or normalise them.
public record Mandate(String version, String id, String intent, List<Truth> mustStayTrue, String failsIf, List<String> scopePaths,
        Map<String, Object> apis, List<Scenario> scenarios, Map<String, String> locked, String featureKey) {

    public static final String DIR = "docs/mandates";

    public record Truth(String is, String test) {}

    public record Scenario(String path, String name) {
        public boolean wholeFile() {
            return name.isEmpty();
        }

        @Override
        public String toString() {
            return name.isEmpty() ? path : path + "#" + name;
        }
    }

    private static final Pattern DRIVE = Pattern.compile("[A-Za-z]:.*");
    private static final Pattern ID = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,63}");
    private static final Pattern BLOB = Pattern.compile("[0-9a-f]{40}|[0-9a-f]{64}");
    private static final int MAX_SENTENCE = 300;
    private static final Set<String> TOP = Set.of("mandate", "id", "intent", "mustStayTrue", "failsIf", "scope", "oracle", "feature");
    private static final Set<String> SCOPE = Set.of("paths", "apis");
    private static final Set<String> ORACLE = Set.of("scenarios", "locked");
    private static final Set<String> TRUTH = Set.of("is", "test");
    private static final Set<String> FEATURE = Set.of("key");

    // End both strings with a forbidden control character: a path names exactly one file, never its descendants.
    private static final char END = '\u0001';

    public boolean inScope(String path) {
        if (path.indexOf('\\') >= 0 || hasUnprintable(path)) return false;
        String file = path + END;
        for (String glob : scopePaths)
            if (glob.indexOf(END) < 0 && Glob.any(List.of(glob + END), file)) return true;
        return false;
    }

    /** Reuse one set of matchers for all paths of a change. */
    public Predicate<String> scopeMatcher() {
        var match = Glob.matching(scopePaths.stream().filter(g -> g.indexOf(END) < 0).map(g -> g + END).toList());
        return path -> path.indexOf('\\') < 0 && !hasUnprintable(path) && match.test(path + END);
    }

    // The name as written in a Git tree or a diagnostic. Use file to validate and resolve an id on disk.
    public static String relativePath(String id) {
        return DIR + "/" + id + ".json";
    }

    public static Path file(Path root, String id) {
        requireId(id);
        return root.resolve(DIR).resolve(id + ".json");
    }

    public static void requireId(String id) {
        String problem = idProblem(id);
        if (problem != null) throw new UsageException("the mandate id " + problem);
    }

    public static final int MAX_BYTES = 256 * 1024;

    // Read once: what is shown, what is approved and what is checked are these same bytes.
    public record Loaded(Mandate mandate, String text, String blob) {}

    public static Loaded loaded(Path root, String id) {
        String rel = relativePath(id);
        String json = read(root, file(root, id), rel);
        Mandate m = parse(id, json, p -> rel + " is not a valid mandate:\n  " + String.join("\n  ", p));
        return new Loaded(m, json, blobOf(root, json));
    }

    public static Mandate load(Path root, String id) {
        return loaded(root, id).mandate();
    }

    // Refused: a link (approving would rewrite the file it names), a path through a linked folder, bytes that are not UTF-8.
    static String read(Path root, Path f, String rel) {
        try {
            if (Files.isSymbolicLink(f)) throw new UsageException(rel + " is a link. A mandate is a file of its own.");
            if (!Files.isRegularFile(f, java.nio.file.LinkOption.NOFOLLOW_LINKS)) throw new UsageException(rel + " does not exist.");
            if (!f.toRealPath().startsWith(root.toRealPath())) throw new UsageException(rel + " is reached through a link that leaves the repository.");
            if (Files.size(f) > MAX_BYTES) throw new UsageException(rel + " is larger than " + MAX_BYTES / 1024 + " KB. A mandate is one page.");
            return Files.readString(f);
        } catch (CharacterCodingException e) {
            throw new UsageException(rel + " is not UTF-8 text.");
        } catch (IOException e) {
            throw new UsageException(rel + " cannot be read: " + e.getMessage());
        }
    }

    public static String blobId(Path root, String id) {
        return blobOf(root, read(root, file(root, id), relativePath(id)));
    }

    static String hashObject(Path root, String rel, Path f) {
        Proc p = Proc.run(root, "git", "hash-object", "--", f.toString());
        if (!p.ok()) throw new UsageException("cannot work out the blob id of " + rel + ": " + p.err().strip());
        return p.out().strip();
    }

    public static String blobOf(Path root, String text) {
        Proc p = Proc.runWithInput(root, text, 60, "git", "hash-object", "--stdin");
        if (!p.ok() || p.out().isBlank()) throw new UsageException("cannot work out a blob id: " + p.err().strip());
        return p.out().strip();
    }

    public static Mandate parse(String id, String json) {
        return parse(id, json, p -> String.join("\n", p));
    }

    // A card and a report describe problems differently, but both build from the exact object checked.
    public static Mandate parse(String id, String json, Function<List<String>, String> describe) {
        List<String> problems = new ArrayList<>();
        Map<String, Object> m = validate(id, json, problems);
        if (!problems.isEmpty()) throw new UsageException(describe.apply(problems));
        Map<String, Object> scope = Json.obj(m.get("scope"));
        Map<String, Object> oracle = Json.obj(m.get("oracle"));
        List<Truth> truths = new ArrayList<>();
        for (Object t : Json.list(m.get("mustStayTrue"))) {
            Map<String, Object> e = Json.obj(t);
            truths.add(new Truth((String) e.get("is"), (String) e.get("test")));
        }
        List<String> paths = Json.list(scope.get("paths")).stream().map(String.class::cast).toList();
        List<Scenario> scenarios = Json.list(oracle.get("scenarios")).stream().map(s -> scenarioOf((String) s)).toList();
        Map<String, String> locked = new LinkedHashMap<>();
        for (Map.Entry<String, Object> e : Json.map(oracle.get("locked")).entrySet()) locked.put(e.getKey(), (String) e.getValue());
        Map<String, Object> apis = scope.get("apis") == null ? null : Collections.unmodifiableMap(Json.obj(scope.get("apis")));
        Object feature = Json.map(m.get("feature")).get("key");
        return new Mandate((String) m.get("mandate"), (String) m.get("id"), (String) m.get("intent"), List.copyOf(truths), (String) m.get("failsIf"),
                paths, apis, scenarios, Collections.unmodifiableMap(locked), (String) feature);
    }

    public static List<String> problems(String id, String json) {
        List<String> out = new ArrayList<>();
        validate(id, json, out);
        return out;
    }

    private static Map<String, Object> validate(String id, String json, List<String> out) {
        Object root;
        try {
            root = Json.parseStrict(json);
        } catch (IllegalArgumentException e) {
            out.add("the file is not valid JSON: " + e.getMessage());
            return Map.of();
        }
        if (!(root instanceof Map<?, ?>)) {
            out.add("the file must hold one JSON object, { ... }");
            return Map.of();
        }
        Map<String, Object> m = Json.obj(root);
        unknownKeys(out, m, TOP, "");
        values(out, m, "");

        Object v = m.get("mandate");
        if (!m.containsKey("mandate")) out.add("mandate is missing; it must be \"v0\"");
        else if (!"v0".equals(v)) out.add("mandate must be \"v0\", not " + shown(v));

        if (!m.containsKey("id")) out.add("id is missing");
        else if (!(m.get("id") instanceof String s)) out.add("id must be text, not " + kind(m.get("id")));
        else {
            String p = idProblem(s);
            if (p != null) out.add("id " + p);
            else if (id != null && !s.equals(id)) out.add("id \"" + s + "\" does not match the file name " + id + ".json");
        }

        sentence(out, m, "intent", "intent", true);
        sentence(out, m, "failsIf", "failsIf", false);

        Map<String, Object> locked = null;
        if (!m.containsKey("oracle")) out.add("oracle is missing; it must name at least one test in oracle.scenarios");
        else if (!(m.get("oracle") instanceof Map<?, ?>)) out.add("oracle must be an object, { ... }, not " + kind(m.get("oracle")));
        else {
            Map<String, Object> o = Json.obj(m.get("oracle"));
            unknownKeys(out, o, ORACLE, "oracle");
            List<Object> sc = list(out, o, "scenarios", "oracle.scenarios", true);
            for (int k = 0; k < sc.size(); k++) scenario(out, sc.get(k), "oracle.scenarios[" + k + "]");
            if (o.containsKey("locked")) {
                if (!(o.get("locked") instanceof Map<?, ?>)) out.add("oracle.locked must be an object, { \"path\": \"blob id\" }, not " + kind(o.get("locked")));
                else {
                    locked = Json.obj(o.get("locked"));
                    for (Map.Entry<String, Object> e : locked.entrySet()) {
                        String where = "oracle.locked[\"" + e.getKey() + "\"]";
                        path(out, e.getKey(), "oracle.locked key \"" + e.getKey() + "\"", false);
                        if (!(e.getValue() instanceof String b)) out.add(where + " must be a blob id as text, not " + kind(e.getValue()));
                        else if (!BLOB.matcher(b).matches()) out.add(where + " \"" + b + "\" is not a git blob id: 40 (or 64) characters of 0-9 and a-f");
                    }
                }
            }
        }

        if (!m.containsKey("scope")) out.add("scope is missing; it must list the paths the change may touch in scope.paths");
        else if (!(m.get("scope") instanceof Map<?, ?>)) out.add("scope must be an object, { ... }, not " + kind(m.get("scope")));
        else {
            Map<String, Object> s = Json.obj(m.get("scope"));
            unknownKeys(out, s, SCOPE, "scope");
            List<Object> paths = list(out, s, "paths", "scope.paths", true);
            for (int k = 0; k < paths.size(); k++) {
                Object p = paths.get(k);
                String where = "scope.paths[" + k + "]";
                if (!(p instanceof String str)) out.add(where + " must be text, not " + kind(p));
                else path(out, str, where, true);
            }
            if (s.containsKey("apis") && !(s.get("apis") instanceof Map<?, ?>)) out.add("scope.apis must be an object, { ... }, not " + kind(s.get("apis")));
        }

        List<Object> truths = list(out, m, "mustStayTrue", "mustStayTrue", false);
        for (int k = 0; k < truths.size(); k++) truth(out, truths.get(k), "mustStayTrue[" + k + "]", locked);

        if (m.containsKey("feature")) {
            if (!(m.get("feature") instanceof Map<?, ?>)) out.add("feature must be an object, { \"key\": \"...\" }, not " + kind(m.get("feature")));
            else {
                Map<String, Object> f = Json.obj(m.get("feature"));
                unknownKeys(out, f, FEATURE, "feature");
                if (f.containsKey("key")) {
                    if (!(f.get("key") instanceof String k)) out.add("feature.key must be text, not " + kind(f.get("key")));
                    else if (k.isBlank()) out.add("feature.key is empty");
                }
            }
        }
        return m;
    }

    private static Scenario scenarioOf(String s) {
        int hash = s.indexOf('#');
        return hash < 0 ? new Scenario(s, "") : new Scenario(s.substring(0, hash), s.substring(hash + 1));
    }

    static String idProblem(String id) {
        if (id == null || id.isEmpty()) return "is empty";
        if (id.length() > 64) return "\"" + id + "\" is longer than 64 characters";
        if (!ID.matcher(id).matches()) return "\"" + id + "\" may hold only letters, digits, \".\", \"_\" and \"-\", and must start with a letter or digit";
        return null;
    }

    private static void unknownKeys(List<String> out, Map<String, Object> m, Set<String> known, String where) {
        for (String k : m.keySet()) {
            if (known.contains(k)) continue;
            out.add(where.isEmpty() ? "unknown key \"" + k + "\" at the top level" : where + " has an unknown key \"" + k + "\"");
        }
    }

    private static void sentence(List<String> out, Map<String, Object> m, String key, String where, boolean required) {
        if (!m.containsKey(key)) {
            if (required) out.add(where + " is missing");
            return;
        }
        Object v = m.get(key);
        if (!(v instanceof String s)) {
            out.add(where + " must be text, not " + kind(v));
            return;
        }
        int n = s.codePointCount(0, s.length());
        if (s.isBlank()) out.add(where + " is empty");
        else if (n > MAX_SENTENCE) out.add(where + " is " + n + " characters long; at most " + MAX_SENTENCE + " are allowed");
        if (s.indexOf('\n') >= 0 || s.indexOf('\r') >= 0) out.add(where + " has a line break; write one sentence on one line");
    }

    private static List<Object> list(List<String> out, Map<String, Object> m, String key, String where, boolean required) {
        Object v = m.get(key);
        if (v instanceof List<?> values) {
            if (required && values.isEmpty()) out.add(where + " is empty; name at least one");
            return Json.list(v);
        }
        if (m.containsKey(key)) out.add(where + " must be a list, [ ... ], not " + kind(v));
        else if (required) out.add(where + " is missing");
        return List.of();
    }

    private static void scenario(List<String> out, Object v, String where) {
        if (!(v instanceof String s)) {
            out.add(where + " must be text, not " + kind(v));
            return;
        }
        int hash = s.indexOf('#');
        String p = hash < 0 ? s : s.substring(0, hash);
        path(out, p, where + " \"" + s + "\": the file", false);
        if (hash >= 0 && hash == s.length() - 1) out.add(where + " \"" + s + "\" has no test name after \"#\"");
        if (hash >= 0 && s.indexOf('#', hash + 1) >= 0) out.add(where + " \"" + s + "\" has more than one \"#\"");
    }

    private static void truth(List<String> out, Object v, String where, Map<String, Object> locked) {
        if (!(v instanceof Map<?, ?>)) {
            out.add(where + " must be an object, { \"is\": \"...\", \"test\": \"...\" }, not " + kind(v));
            return;
        }
        Map<String, Object> t = Json.obj(v);
        unknownKeys(out, t, TRUTH, where);
        sentence(out, t, "is", where + ".is", true);
        if (!t.containsKey("test")) out.add(where + ".test is missing");
        else if (!(t.get("test") instanceof String test)) out.add(where + ".test must be text, not " + kind(t.get("test")));
        else {
            int before = out.size();
            path(out, test, where + ".test", false);
            if (out.size() == before && (locked == null || !locked.containsKey(test)))
                out.add(where + ".test \"" + test + "\" is not in oracle.locked; a test that keeps something true must be locked");
        }
    }

    // No numbers: a number can change its spelling when the file is written again.
    // No control characters: on a terminal they could imitate the tool's own lines.
    private static void values(List<String> out, Object v, String where) {
        if (v instanceof Number) {
            out.add((where.isEmpty() ? "the file" : where) + " holds a number; a mandate has none (write it as text)");
        } else if (v instanceof String s) {
            if (hasUnprintable(s)) out.add((where.isEmpty() ? "the file" : where) + " has a control character (a line break, a tab, an escape, or one that is invisible or turns the direction of the text); write it as plain text on one line");
        } else if (v instanceof Map<?, ?> map) {
            for (Map.Entry<?, ?> e : map.entrySet()) {
                String key = String.valueOf(e.getKey());
                if (hasUnprintable(key)) out.add("a key under " + (where.isEmpty() ? "the top level" : where) + " has a control character");
                else values(out, e.getValue(), where.isEmpty() ? key : where + "." + key);
            }
        } else if (v instanceof List<?> list) {
            for (int i = 0; i < list.size(); i++) values(out, list.get(i), where + "[" + i + "]");
        }
    }

    public static boolean unprintable(int codePoint) {
        return sdlc.util.SafeOut.unprintable(codePoint);
    }

    static boolean plainFile(String p) {
        List<String> out = new ArrayList<>();
        path(out, p, "", false);
        return out.isEmpty();
    }

    private static void path(List<String> out, String p, String where, boolean glob) {
        String shown = where.contains("\"") ? where : where + " \"" + p + "\"";
        if (p.isEmpty()) out.add(where + " is empty");
        else if (p.indexOf('\\') >= 0) out.add(shown + " has a backslash; use \"/\" between folders");
        else if (p.startsWith("/")) out.add(shown + " starts with \"/\"; write it relative to the repository root");
        else if (DRIVE.matcher(p).matches()) out.add(shown + " starts with a drive letter; write it relative to the repository root");
        else if (("/" + p + "/").contains("/../")) out.add(shown + " leaves the repository");
        else if (hasUnprintable(p)) out.add(shown + " has a control character");
        if (!glob && !p.isEmpty() && p.endsWith("/")) out.add(shown + " ends with \"/\"; name a file");
        if (glob && p.chars().anyMatch(c -> "{}[]?".indexOf(c) >= 0)) out.add(shown + " uses a sign that is not part of a mandate's paths; only * and ** are");
    }

    private static String kind(Object v) {
        if (v == null) return "null";
        if (v instanceof String) return "text";
        if (v instanceof Number) return "a number";
        if (v instanceof Boolean) return "true or false";
        if (v instanceof List<?>) return "a list";
        if (v instanceof Map<?, ?>) return "an object";
        return v.getClass().getSimpleName();
    }

    private static String shown(Object v) {
        return v instanceof String s ? "\"" + s + "\"" : kind(v);
    }
}
