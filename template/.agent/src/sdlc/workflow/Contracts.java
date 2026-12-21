package sdlc.workflow;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;

import sdlc.core.Work;
import sdlc.util.Json;
import sdlc.util.Yaml;

public final class Contracts {
    private Contracts() {}

    public record Op(Set<String> responses, Set<String> requiredRequest, Map<String, String> requestTypes, Map<String, Set<String>> requestEnums,
                     Map<String, String> responseTypes, Map<String, Set<String>> responseEnums) {}

    public record Spec(String kind, Map<String, Op> operations) {}

    public record Change(String operation, String kind, String detail) {
        public boolean breaking() {
            return kind.equals("breaking") || kind.equals("removed");
        }
    }

    private static final List<String> METHODS = List.of("get", "put", "post", "delete", "patch", "head", "options");

    static List<String> operations(Path file) {
        if (file == null || !Files.isRegularFile(file)) return List.of();
        try {
            return List.copyOf(parse(Files.readString(file)).operations().keySet());
        } catch (IOException | RuntimeException e) {
            return List.of();
        }
    }

    public static Spec parse(String text) {
        if (text == null || text.isBlank()) return new Spec("empty", new TreeMap<>());
        Object root = text.stripLeading().startsWith("{") ? Json.parse(text) : Yaml.parse(text);
        Map<String, Object> r = Json.map(root);
        if (r.containsKey("asyncapi")) return new Spec("asyncapi", async(r));
        return new Spec("openapi", openapi(r));
    }

    private static Map<String, Op> openapi(Map<String, Object> r) {
        Map<String, Op> ops = new TreeMap<>();
        for (Map.Entry<String, Object> p : Json.map(r.get("paths")).entrySet()) {
            Map<String, Object> item = Json.map(p.getValue());
            List<?> shared = Json.list(item.get("parameters"));
            for (String m : METHODS) {
                if (!(item.get(m) instanceof Map<?, ?>)) continue;
                Map<String, Object> op = Json.map(item.get(m));
                Set<String> required = new TreeSet<>();
                Fields request = new Fields(), response = new Fields();
                for (List<?> params : List.of(shared, Json.list(op.get("parameters")))) for (Object po : params) {
                    Map<String, Object> pm = Json.map(resolve(r, po));
                    String name = Work.str(pm.get("in")) + ":" + Work.str(pm.get("name"));
                    if (Work.str(pm.get("required")).strip().equalsIgnoreCase("true")) required.add(name);
                    Map<String, Object> schema = Json.map(resolve(r, pm.get("schema")));
                    if (!schema.isEmpty()) request.add(r, name, schema);
                }
                if (op.containsKey("requestBody")) for (Object media : Json.map(Json.at(resolve(r, op.get("requestBody")), "content")).values()) {
                    Map<String, Object> schema = Json.map(resolve(r, Json.map(media).get("schema")));
                    for (String req : Work.strings(schema.get("required"))) required.add("body:" + req);
                    request.properties(r, schema, "body:");
                }
                Set<String> responses = new TreeSet<>();
                if (op.containsKey("responses")) for (Map.Entry<String, Object> resp : Json.map(op.get("responses")).entrySet()) {
                    responses.add(resp.getKey());
                    if (!resp.getKey().startsWith("2")) continue;
                    for (Object media : Json.map(Json.at(resolve(r, resp.getValue()), "content")).values()) {
                        response.properties(r, Json.map(resolve(r, Json.map(media).get("schema"))), resp.getKey() + ":");
                    }
                }
                ops.put(m.toUpperCase(Locale.ROOT) + " " + p.getKey(), new Op(responses, required, request.types, request.enums, response.types, response.enums));
            }
        }
        return ops;
    }

    private static Map<String, Op> async(Map<String, Object> r) {
        Map<String, Op> ops = new TreeMap<>();
        for (Map.Entry<String, Object> ch : Json.map(r.get("channels")).entrySet()) {
            Map<String, Object> c = Json.map(ch.getValue());
            String channel = Work.str(c.getOrDefault("address", ch.getKey()));
            Map<String, Object> messages = new LinkedHashMap<>();
            for (String dir : List.of("publish", "subscribe")) {
                Object msg = Json.at(c, dir + ".message");
                if (msg == null) continue;
                List<Object> list = Json.map(msg).containsKey("oneOf") ? Json.list(Json.map(msg).get("oneOf")) : List.of(msg);
                for (Object m : list) messages.put(messageName(r, m, ""), resolve(r, m));
            }
            for (Map.Entry<String, Object> m : Json.map(c.get("messages")).entrySet()) messages.put(messageName(r, m.getValue(), m.getKey()), resolve(r, m.getValue()));
            for (Map.Entry<String, Object> m : messages.entrySet()) {
                Map<String, Object> payload = Json.map(resolve(r, Json.map(m.getValue()).get("payload")));
                Fields fields = new Fields();
                fields.properties(r, payload, "payload:");
                ops.put("message " + m.getKey() + " on " + channel, new Op(Set.of(), new TreeSet<>(Work.strings(payload.get("required"))), Map.of(), Map.of(), fields.types, fields.enums));
            }
        }
        return ops;
    }

    private static String messageName(Map<String, Object> r, Object m, String fallback) {
        Map<String, Object> mm = Json.map(m);
        String ref = Work.str(mm.get("$ref"));
        Map<String, Object> resolved = Json.map(resolve(r, m));
        for (String k : List.of("name", "messageId", "title")) if (!Work.str(resolved.get(k)).isBlank()) return Work.str(resolved.get(k));
        if (!ref.isBlank()) return ref.substring(ref.lastIndexOf('/') + 1);
        return fallback.isBlank() ? "message" : fallback;
    }

    static Object resolve(Map<String, Object> root, Object o) {
        Object cur = o;
        for (int i = 0; i < 10 && cur instanceof Map<?, ?> m && m.get("$ref") instanceof String ref && ref.startsWith("#/"); i++) {
            Object next = root;
            for (String part : ref.substring(2).split("/")) next = Json.map(next).get(part.replace("~1", "/").replace("~0", "~"));
            if (next == null) return cur;
            cur = next;
        }
        return cur;
    }

    private static final class Fields {
        final Map<String, String> types = new TreeMap<>();
        final Map<String, Set<String>> enums = new TreeMap<>();

        void add(Map<String, Object> root, String key, Map<String, Object> schema) {
            types.put(key, type(root, schema));
            List<String> values = Work.strings(schema.get("enum"));
            if (!values.isEmpty()) enums.put(key, new TreeSet<>(values));
        }

        void properties(Map<String, Object> root, Map<String, Object> schema, String prefix) {
            Map<String, Object> s = schema.get("items") != null && "array".equals(Work.str(schema.get("type"))) ? Json.map(resolve(root, schema.get("items"))) : schema;
            Json.map(s.get("properties")).forEach((name, value) -> add(root, prefix + name, Json.map(resolve(root, value))));
        }
    }

    private static String type(Map<String, Object> root, Map<String, Object> s) {
        String t = Work.str(s.get("type"));
        if (t.equals("array")) return "array<" + type(root, Json.map(resolve(root, s.get("items")))) + ">";
        return t.isBlank() ? (s.containsKey("properties") ? "object" : "any") : t;
    }

    private static Map<String, String> canonical(Set<String> keys) {
        Map<String, String> out = new LinkedHashMap<>();
        Set<String> twice = new LinkedHashSet<>();
        for (String key : keys) {
            String id = normalize(key);
            if (out.put(id, key) != null) twice.add(id);
        }
        if (!twice.isEmpty()) {
            out.keySet().removeAll(twice);
            for (String key : keys) if (twice.contains(normalize(key))) out.put(key, key);
        }
        return out;
    }

    private static final Pattern PLACEHOLDER = Pattern.compile("\\{([^}/]*)\\}");

    private static Op renamed(Op a, String wasKey, String nowKey) {
        if (wasKey.equals(nowKey)) return a;
        List<String> was = PLACEHOLDER.matcher(wasKey).results().map(m -> m.group(1)).toList();
        List<String> now = PLACEHOLDER.matcher(nowKey).results().map(m -> m.group(1)).toList();
        if (was.size() != now.size() || was.equals(now)) return a;
        Map<String, String> names = new LinkedHashMap<>();
        for (int i = 0; i < was.size(); i++) names.put("path:" + was.get(i), "path:" + now.get(i));
        java.util.function.UnaryOperator<String> rename = entry -> {
            for (Map.Entry<String, String> e : names.entrySet()) {
                if (entry.equals(e.getKey())) return e.getValue();
                if (entry.startsWith(e.getKey() + ".")) return e.getValue() + entry.substring(e.getKey().length());
            }
            return entry;
        };
        Set<String> required = new LinkedHashSet<>();
        for (String r : a.requiredRequest()) required.add(rename.apply(r));
        Map<String, String> types = new LinkedHashMap<>();
        a.requestTypes().forEach((k, v) -> types.put(rename.apply(k), v));
        Map<String, Set<String>> enums = new LinkedHashMap<>();
        a.requestEnums().forEach((k, v) -> enums.put(rename.apply(k), v));
        return new Op(a.responses(), required, types, enums, a.responseTypes(), a.responseEnums());
    }

    public static List<Change> diff(Spec before, Spec after) {
        List<Change> out = new ArrayList<>();
        Map<String, String> wasNamed = canonical(before.operations().keySet()), nowNamed = canonical(after.operations().keySet());
        Set<String> all = new LinkedHashSet<>(wasNamed.keySet());
        all.addAll(nowNamed.keySet());
        for (String op : all) {
            String key = nowNamed.containsKey(op) ? nowNamed.get(op) : wasNamed.get(op);
            Op a = wasNamed.containsKey(op) ? before.operations().get(wasNamed.get(op)) : null;
            Op b = nowNamed.containsKey(op) ? after.operations().get(nowNamed.get(op)) : null;
            if (a != null && b != null) a = renamed(a, wasNamed.get(op), nowNamed.get(op));
            if (a == null) {
                out.add(new Change(key, "added", "new"));
                continue;
            }
            if (b == null) {
                out.add(new Change(key, "removed", "removed"));
                continue;
            }
            for (String code : a.responses()) if (!b.responses().contains(code) && !code.equals("default")) out.add(new Change(key, "breaking", "response " + code + " removed"));
            for (String req : b.requiredRequest()) if (!a.requiredRequest().contains(req)) out.add(new Change(key, "breaking", "new required " + req));
            types(key, a.requestTypes(), b.requestTypes(), false, out);
            types(key, a.responseTypes(), b.responseTypes(), true, out);
            enumsRemoved(key, a.requestEnums(), b.requestEnums(), out);
            enumsRemoved(key, a.responseEnums(), b.responseEnums(), out);
        }
        return out;
    }

    private static void types(String key, Map<String, String> a, Map<String, String> b, boolean response, List<Change> out) {
        for (Map.Entry<String, String> e : a.entrySet()) {
            String now = b.get(e.getKey());
            if (now == null) {
                if (response) out.add(new Change(key, "breaking", e.getKey() + " removed"));
            } else if (!now.equals(e.getValue()) && !e.getValue().equals("any")) {
                out.add(new Change(key, "breaking", e.getKey() + " type " + e.getValue() + " -> " + now));
            }
        }
    }

    private static void enumsRemoved(String key, Map<String, Set<String>> a, Map<String, Set<String>> b, List<Change> out) {
        for (Map.Entry<String, Set<String>> e : a.entrySet()) {
            Set<String> now = b.get(e.getKey());
            if (now == null) continue;
            for (String v : e.getValue()) if (!now.contains(v)) out.add(new Change(key, "breaking", e.getKey() + " enum value " + v + " removed"));
        }
    }

    public static String normalize(String op) {
        String s = op.strip();
        java.util.regex.Matcher m = HTTP_OPERATION.matcher(s);
        if (m.matches() && METHODS.contains(m.group(1).toLowerCase(Locale.ROOT))) {
            return m.group(1).toUpperCase(Locale.ROOT) + " " + PLACEHOLDER.matcher(m.group(2)).replaceAll("{}");
        }
        return op;
    }

    private static final Pattern HTTP_OPERATION = Pattern.compile("(\\S+)\\s+(\\S.*)");

    public static final String EXACT = "exact";

    private static final Pattern SLASHES = Pattern.compile("/+$"), QUERY = Pattern.compile("[?#].*$");

    static String[] parts(String path) {
        return SLASHES.matcher(path).replaceAll("").split("/");
    }

    static String[] callPath(String url) {
        return parts(url.indexOf('?') < 0 && url.indexOf('#') < 0 ? url : QUERY.matcher(url).replaceAll(""));
    }

    public static boolean pathMatches(String template, String called) {
        return pathMatches(parts(template), callPath(called));
    }

    static boolean pathMatches(String[] t, String[] c) {
        if (t.length != c.length) return false;
        for (int i = 0; i < t.length; i++) {
            boolean param = t[i].startsWith("{") || c[i].startsWith("{") || c[i].startsWith("$") || c[i].startsWith(":");
            if (!param && !t[i].equals(c[i])) return false;
        }
        return true;
    }

    public record Policy(List<String> passes, List<String> fails, List<String> warns) {}

    public static Policy prPolicy(String story, String base, List<String> changed) {
        return prPolicy(story, base, mergeBase(base), changed, null);
    }

    static Policy prPolicy(String story, String base, String from, List<String> changed, List<String> deleted) {
        List<String> passes = new ArrayList<>(), fails = new ArrayList<>(), warns = new ArrayList<>();
        Map<String, String> fileToApi = new LinkedHashMap<>();
        String catalogFile = sdlc.core.Ctx.root.relativize(Catalog.file()).toString().replace('\\', '/');
        try {
            Catalog.parse(show(from, catalogFile)).contracts(fileToApi::putIfAbsent);
            if (!base.equals(from)) Catalog.parse(show(base, catalogFile)).contracts(fileToApi::putIfAbsent);
        } catch (RuntimeException e) {
            fails.add("The catalog " + catalogFile + " on " + sdlc.core.Trusted.shortName(base) + " cannot be read, so contract changes cannot be checked: " + e.getMessage());
            return new Policy(passes, fails, warns);
        }
        Catalog.load().contracts(fileToApi::putIfAbsent);
        if (fileToApi.isEmpty()) return new Policy(passes, fails, warns);
        if (deleted == null) deleted = sdlc.core.Git.changed("--diff-filter=D", base + "...HEAD");
        List<String> all = new ArrayList<>(changed.stream().filter(fileToApi::containsKey).toList());
        for (String d : deleted) if (fileToApi.containsKey(d) && !all.contains(d)) all.add(d);
        if (all.isEmpty()) return new Policy(passes, fails, warns);
        String allowanceRel = "docs/agent/contracts/" + story + ".json";
        boolean lanes = Lanes.enabled();
        // In a pull request build the allowance is the base branch's: a pull request must not write the permission it is judged by.
        boolean ci = sdlc.core.Trusted.inCi();
        String onBase = sdlc.core.Trusted.shortName(base);
        Map<String, Object> allowance;
        if (story.isBlank()) allowance = Map.of();
        else if (!ci) allowance = sdlc.core.Store.read(Lanes.allowanceFile(story));
        else {
            try {
                String text = sdlc.core.Trusted.read(base, allowanceRel);
                allowance = text == null ? Map.of() : Json.map(Json.parse(text));
            } catch (RuntimeException e) {
                fails.add("The contract allowance " + allowanceRel + " on " + onBase + " cannot be read: " + e.getMessage());
                return new Policy(passes, fails, warns);
            }
        }
        if (!story.isBlank() && changed.contains(allowanceRel)) {
            warns.add("contract allowance " + allowanceRel + " is added or changed in this pull request (architects review it, CODEOWNERS)"
                    + (ci && lanes ? "; it is not used to judge this pull request, the one on " + onBase + " is" : ""));
        }
        for (String file : all) {
            String api = fileToApi.get(file);
            List<Change> changes;
            try {
                changes = diff(parse(show(from, file)), parse(show("HEAD", file)));
            } catch (RuntimeException e) {
                fails.add("Contract " + file + " could not be read: " + e.getMessage());
                continue;
            }
            if (changes.isEmpty()) {
                passes.add("Contract " + file + " changed without an operation or breaking change");
                continue;
            }
            List<String> problems = new ArrayList<>();
            if (!lanes) {
                for (Change ch : changes) if (ch.breaking()) warns.add("contract " + api + ": breaking change " + ch.operation() + " (" + ch.detail() + ")");
                passes.add("Contract " + file + ": " + changes.size() + " change(s) (lanes off: not checked against a lane)");
                continue;
            }
            if (allowance.isEmpty()) {
                fails.add("Contract " + file + " changed, but " + (story.isBlank() ? "no story is known" : ci
                        ? story + " has no " + allowanceRel + " on " + onBase + " (java .agent/Sdlc.java tasks create " + story
                                + " writes it; it is merged first, in a pull request of its own that architects review)"
                        : story + " has no " + Lanes.allowanceFile(story).getFileName() + " (java .agent/Sdlc.java tasks create " + story + " writes it; commit it)"));
                continue;
            }
            String lane = Json.str(allowance, "lane");
            Map<String, Object> entry = Json.map(Json.map(allowance.get("apis")).get(api));
            if (entry.isEmpty()) {
                fails.add("Contract " + api + " (" + file + ") changed, but the " + lane + " lane of " + story + " allows no change to it" + (lane.equals("patch") ? " (raise the LLD's lane, get it approved, tasks create again)" : ""));
                continue;
            }
            Set<String> add = new LinkedHashSet<>(Work.exact(entry.get("add")));
            Set<String> remove = new LinkedHashSet<>(Work.exact(entry.get("remove")));
            boolean named = !remove.isEmpty() || add.stream().anyMatch(a -> !a.equals("*"));
            if (named && !EXACT.equals(Work.str(allowance.get("operations")))) {
                fails.add("The contract allowance " + allowanceRel + " was written by an earlier version of the kit and does not name its operations exactly. Write it again from the approved solution "
                        + "(java .agent/Sdlc.java tasks create " + story + ") and commit it" + (ci ? "; in a pull request build it is read from " + onBase + ", so merge it there first, in a pull request of its own" : ""));
                continue;
            }
            boolean breaking = "true".equals(Work.str(entry.get("breaking")));
            for (Change ch : changes) {
                String op = normalize(ch.operation());
                if (ch.kind().equals("added") && !add.contains("*") && !add.contains(op)) problems.add(ch.operation() + " added, but the solution slice does not list it");
                else if (ch.kind().equals("removed") && !remove.contains(op)) problems.add(ch.operation() + " removed, but the solution slice does not list the removal (breaking)");
                else if (ch.kind().equals("breaking") && !breaking) problems.add(ch.operation() + ": " + ch.detail() + " is a breaking change; the " + lane + " lane allows additive changes only");
            }
            if (problems.isEmpty()) passes.add("Contract " + api + ": " + changes.size() + " change(s), all allowed by the " + lane + " lane of " + story);
            else fails.add("Contract " + api + " (" + file + "): " + String.join("; ", problems) + ". Change the code, or ask the architect for a solution change.");
        }
        return new Policy(passes, fails, warns);
    }

    public static String mergeBase(String base) {
        sdlc.util.Proc r = sdlc.util.Proc.run(sdlc.core.Ctx.root, "git", "merge-base", base, "HEAD");
        return r.code() == 0 && !r.out().isBlank() ? r.out().strip() : base;
    }

    private static String show(String ref, String file) {
        String text = sdlc.core.Trusted.read(ref, file);
        return text == null ? "" : text;
    }
}
