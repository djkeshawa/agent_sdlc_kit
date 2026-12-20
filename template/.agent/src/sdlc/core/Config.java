package sdlc.core;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import sdlc.util.Glob;
import sdlc.util.Json;
import sdlc.util.Yaml;

public final class Config {
    final Map<String, Object> root;

    private Config(Map<String, Object> root) {
        this.root = root;
    }

    // The checkout's own rules are not valid: its message is the whole line for a person, with the file and what is wrong in it.
    // A line break the file puts in a value is shown as ?, so the file cannot add a line that reads like one of the tool's.
    // The file to fix and its line (0 when no line is named) are kept apart from the message, which holds text of the file.
    // reason: what is wrong, without the file's name in front.
    public static final class Invalid extends IllegalArgumentException {
        private static final long serialVersionUID = 1L;
        public final String file;
        public final int line;
        public final String reason;

        Invalid(String file, int line, String message, String reason) {
            super(oneLine(message));
            this.file = file;
            this.line = line;
            this.reason = oneLine(reason);
        }

        private static String oneLine(String s) {
            return String.valueOf(s).replace('\r', '?').replace('\n', '?');
        }
    }

    private static final java.util.regex.Pattern YAML_LINE = java.util.regex.Pattern.compile("^YAML line (\\d{1,9}): ");

    static Config load(Path file) throws IOException {
        Map<String, Object> user = layer(file);
        return checked(layer(file.resolveSibling("org.yml")), user);
    }

    // The rules file that names the stack: sdlc.yml when it does, else org.yml.
    private static String stackFile(Map<String, Object> user) {
        return named(user.get("stack")) ? ".agent/sdlc.yml" : ".agent/org.yml";
    }

    private static Map<String, Object> layer(Path file) throws IOException {
        if (!Files.exists(file)) return new LinkedHashMap<>();
        try {
            return layer(Files.readString(file), ".agent/" + file.getFileName());
        } catch (java.nio.charset.CharacterCodingException e) {
            String name = ".agent/" + file.getFileName();
            throw new Invalid(name, 0, name + " is not valid: it is not UTF-8 text", "it is not UTF-8 text");
        }
    }

    // The text of a rules file; name: its path, as .agent/sdlc.yml.
    private static Map<String, Object> layer(String text, String name) {
        try {
            return asMap(Yaml.parse(text), name.substring(name.lastIndexOf('/') + 1));
        } catch (IllegalArgumentException e) {
            java.util.regex.Matcher at = YAML_LINE.matcher(String.valueOf(e.getMessage()));
            throw new Invalid(name, at.find() ? Integer.parseInt(at.group(1)) : 0, name + " is not valid: " + e.getMessage(), e.getMessage());
        }
    }

    static Config fromUser(Map<String, Object> user) {
        return fromLayers(new LinkedHashMap<>(), user);
    }

    // Only the three built-in presets are shared. Never merge a project's rules into shared maps or lists.
    private static final Map<String, Map<String, Object>> PRESETS = new ConcurrentHashMap<>();

    private static Object copy(Object value) {
        if (value instanceof Map<?, ?> map) {
            Map<Object, Object> out = new LinkedHashMap<>();
            map.forEach((key, item) -> out.put(key, copy(item)));
            return out;
        }
        if (value instanceof List<?> list) {
            List<Object> out = new ArrayList<>(list.size());
            for (Object item : list) out.add(copy(item));
            return out;
        }
        return value;
    }

    static Config fromLayers(Map<String, Object> org, Map<String, Object> user) {
        oneStack(user, ".agent/sdlc.yml");
        oneStack(org, ".agent/org.yml");
        Object st = named(user.get("stack")) ? user.get("stack") : org.get("stack");
        String stack = named(st) ? (String) st : "java-maven";
        String preset = Defaults.preset(stack, stackFile(user));
        Map<String, Object> defaults = PRESETS.computeIfAbsent(preset, yaml -> {
            Map<String, Object> base = asMap(Yaml.parse(Defaults.COMMON), "defaults");
            merge(base, asMap(Yaml.parse(yaml), "preset"));
            return base;
        });
        Map<String, Object> merged = asMap(copy(defaults), "defaults");
        merge(merged, org);
        merge(merged, user);
        // the stack shown and used is the one whose preset applies, not an empty stack: of sdlc.yml that left org.yml's
        merged.put("stack", stack);
        return new Config(merged);
    }

    // A stack that is named: empty or only blanks (the reader's: space and tab, not U+3000) is no stack.
    private static boolean named(Object st) {
        return st instanceof String s && !s.replace(" ", "").replace("\t", "").isEmpty();
    }

    // stack names the one preset a rules file takes: a list, a map or stack+ (which adds to a list) is refused in either file, even where the other file names the stack.
    private static void oneStack(Map<String, Object> layer, String file) {
        Object st = layer.get("stack");
        String msg = layer.containsKey("stack+") ? "stack+ in " + file + " adds to a list, but the stack is one name: write stack: and one of java-maven, java-gradle or node"
                : st != null && !(st instanceof String) ? "stack in " + file + " must be one name: java-maven, java-gradle or node" : null;
        if (msg != null) throw new Invalid(file, 0, msg, msg);
    }

    public static Config parseLayers(String orgYaml, String repoYaml) {
        return fromLayers(asMap(Yaml.parse(orgYaml), "org.yml"), asMap(Yaml.parse(repoYaml), "sdlc.yml"));
    }

    // The rules as text, as at the tip of a branch: what is not valid is a Config.Invalid that names its file, sdlc.yml first, as load does.
    public static Config fromText(String orgYaml, String repoYaml) {
        Map<String, Object> user = layer(repoYaml, ".agent/sdlc.yml");
        Map<String, Object> org = orgYaml == null ? new LinkedHashMap<>() : layer(orgYaml, ".agent/org.yml");
        return checked(org, user);
    }

    private static Config checked(Map<String, Object> org, Map<String, Object> user) {
        try {
            return fromLayers(org, user);
        } catch (Invalid e) {
            throw e;
        } catch (IllegalArgumentException e) {
            throw new Invalid(stackFile(user), 0, e.getMessage(), e.getMessage());
        }
    }

    public static Config parse(String yaml) {
        return fromUser(asMap(Yaml.parse(yaml), "sdlc.yml"));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object o, String what) {
        if (o instanceof Map<?, ?> m) return (Map<String, Object>) m;
        if (o == null) return new LinkedHashMap<>();
        throw new IllegalArgumentException(what + " must be a mapping (key: value) at the top level");
    }

    @SuppressWarnings("unchecked")
    static void merge(Map<String, Object> base, Map<String, Object> over) {
        for (Map.Entry<String, Object> e : over.entrySet()) {
            String k = e.getKey();
            Object v = e.getValue();
            if (k.endsWith("+")) {
                String key = k.substring(0, k.length() - 1);
                List<Object> list = new ArrayList<>(base.get(key) instanceof List<?> l ? (List<Object>) l : List.of());
                if (v instanceof List<?> add) list.addAll(add);
                else if (v != null) list.add(v);
                base.put(key, list);
            } else if (v instanceof Map<?, ?> vm && base.get(k) instanceof Map<?, ?> bm) {
                merge((Map<String, Object>) bm, (Map<String, Object>) vm);
            } else {
                base.put(k, v);
            }
        }
    }

    Object get(String path) {
        return Json.at(root, path);
    }

    public String str(String path) {
        return str(path, "");
    }

    public String str(String path, String fallback) {
        Object v = get(path);
        return v == null || v.toString().isBlank() ? fallback : v.toString().trim();
    }

    public boolean bool(String path, boolean fallback) {
        Object v = get(path);
        if (v == null) return fallback;
        String s = v.toString().trim().toLowerCase();
        return s.equals("true") || s.equals("yes") || s.equals("on");
    }

    public int num(String path, int fallback) {
        try {
            return Integer.parseInt(str(path, String.valueOf(fallback)));
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    public List<String> list(String path) {
        Object v = get(path);
        List<String> out = new ArrayList<>();
        if (v instanceof List<?> l) {
            for (Object o : l) if (o != null && !o.toString().isBlank()) out.add(o.toString().trim());
        } else if (v != null && !v.toString().isBlank()) {
            for (String s : v.toString().split(",")) if (!s.isBlank()) out.add(s.trim());
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    public List<Map<String, Object>> maps(String path) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (get(path) instanceof List<?> l) for (Object o : l) if (o instanceof Map<?, ?> m) out.add((Map<String, Object>) m);
        return out;
    }

    @SuppressWarnings("unchecked")
    Map<String, Object> map(String path) {
        return get(path) instanceof Map<?, ?> m ? (Map<String, Object>) m : new LinkedHashMap<>();
    }

    public String stack() { return str("stack", "java-maven"); }
    public boolean cloud() { return !str("jira.deployment", "cloud").toLowerCase().matches("datacenter|data-center|server|dc"); }
    public String baseBranch() { return str("delivery.baseBranch", "develop"); }
    public List<String> projectKeys() { return list("jira.projectKeys"); }
    public boolean reviewEachTask() { return str("loops.review.each", "story").equals("task"); }

    public String verifyCommand() {
        String cmd = Ctx.WINDOWS ? str("build.verifyWindows", str("build.verify")) : str("build.verify");
        return cmd.equals(Defaults.NODE_VERIFY) && Ctx.root != null ? nodeVerify(Ctx.root, cmd) : cmd;
    }

    static String nodeVerify(Path root, String npmDefault) {
        if (Files.exists(root.resolve("pnpm-lock.yaml"))) return "pnpm run --if-present lint && pnpm test && pnpm run --if-present build";
        if (!Files.exists(root.resolve("yarn.lock"))) return npmDefault;
        Map<String, Object> scripts = new LinkedHashMap<>();
        try {
            if (Json.at(Json.parse(Files.readString(root.resolve("package.json"))), "scripts") instanceof Map<?, ?> m) scripts = Json.obj(m);
        } catch (IOException | RuntimeException e) {
        }
        return (scripts.containsKey("lint") ? "yarn run lint && " : "") + "yarn test" + (scripts.containsKey("build") ? " && yarn run build" : "");
    }

    public java.util.regex.Pattern keyPattern() {
        List<String> keys = projectKeys();
        String prefix = keys.isEmpty() ? "[A-Z][A-Z0-9]+" : "(?:" + String.join("|", keys) + ")";
        return java.util.regex.Pattern.compile("\\b" + prefix + "-[0-9]+\\b");
    }

    public boolean isProtectedBranch(String branch) {
        return !branch.isEmpty() && Glob.any(list("git.protectedBranches"), branch);
    }

    public List<String> problems() {
        List<String> p = new ArrayList<>();
        if (projectKeys().isEmpty()) p.add("jira.projectKeys is empty (e.g. [PAY])");
        if (str("jira.url").isBlank()) p.add("jira.url is empty");
        if (str("confluence.url").isBlank()) p.add("confluence.url is empty");
        if (list("confluence.searchSpaces").isEmpty()) p.add("confluence.searchSpaces is empty: where one pagers, HLDs and LLDs live");
        for (String doc : List.of("testDesign", "lld")) {
            if (str("confluence.publish." + doc + ".space").isBlank()) p.add("confluence.publish." + doc + ".space is empty");
        }
        for (String gate : List.of("testDesign", "lld", "solution")) {
            String g = str("gates." + gate);
            if (!g.matches("required|optional|off")) p.add("gates." + gate + " must be required, optional or off");
        }
        List<String> onePage = list("gates.onePage");
        if (!onePage.isEmpty() && !str("gates.lld").equals("required")) p.add("gates.onePage names " + onePage + ", but gates.lld is " + str("gates.lld")
                + ": the one page is then the ticket's only approval, so the route needs gates.lld: required. Set it, or empty gates.onePage.");
        int min = num("loops.review.min", 1), max = num("loops.review.max", 5);
        if (min < 1 || max < min) p.add("loops.review: need 1 <= min <= max");
        if (!str("loops.review.each", "story").matches("story|task")) p.add("loops.review.each must be story or task");
        if (!str("delivery.qa").matches("auto|always|never")) p.add("delivery.qa must be auto, always or never");
        if (!str("loops.time.maxMinutes", "0").matches("[0-9]{1,6}")) p.add("loops.time.maxMinutes must be a whole number of minutes, 0 for no time budget");
        for (String re : List.of("git.branchPattern", "git.commitPattern")) {
            try {
                java.util.regex.Pattern.compile(str(re));
            } catch (RuntimeException e) {
                p.add(re + " is not a valid regular expression");
            }
        }
        return p;
    }
}
