package sdlc.core;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

import sdlc.util.Glob;
import sdlc.util.Json;
import sdlc.util.SafeOut;
import sdlc.util.Yaml;

public final class Config {
    private final Map<String, Object> root;
    // The lines of paths.ask that the project's own files name, however they are spelled; the others are the kit's.
    private final List<String> ownAsk;
    private final Map<String, Pattern> patterns = new ConcurrentHashMap<>();

    private Config(Map<String, Object> root, List<String> ownAsk) {
        this.root = root;
        this.ownAsk = ownAsk;
    }

    private Config(Map<String, Object> root) {
        this(root, List.of());
    }

    public List<String> ownAsk() { return ownAsk; }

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

    private static final Pattern YAML_LINE = Pattern.compile("^YAML line (\\d{1,9}): ");

    static Config load(Path file) throws IOException {
        Map<String, Object> user = layer(file);
        return checked(layer(file.resolveSibling("org.yml")), user);
    }

    // The rules file that names the stack: sdlc.yml when it does, else org.yml.
    private static String stackFile(Map<String, Object> user) {
        return named(user.get("stack")) ? ".agent/sdlc.yml" : ".agent/org.yml";
    }

    private static Map<String, Object> layer(Path file) throws IOException {
        if (!Files.exists(file)) return Map.of();
        String name = ".agent/" + file.getFileName();
        try {
            return layer(Files.readString(file), name);
        } catch (java.nio.charset.CharacterCodingException e) {
            throw new Invalid(name, 0, name + " is not valid: it is not UTF-8 text", "it is not UTF-8 text");
        }
    }

    // The text of a rules file; name: its path, as .agent/sdlc.yml.
    private static Map<String, Object> layer(String text, String name) {
        try {
            return asMap(Yaml.parse(text), sdlc.util.Fs.fileName(name));
        } catch (IllegalArgumentException e) {
            java.util.regex.Matcher at = YAML_LINE.matcher(String.valueOf(e.getMessage()));
            throw new Invalid(name, at.find() ? Integer.parseInt(at.group(1)) : 0, name + " is not valid: " + e.getMessage(), e.getMessage());
        }
    }

    // Presets contain only mappings and scalar lists. Keep them private and copy each mapping a layer changes.
    private static final Map<String, Map<String, Object>> PRESETS = new ConcurrentHashMap<>();

    private static Config fromLayers(Map<String, Object> org, Map<String, Object> user) {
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
        if (org.isEmpty() && user.isEmpty()) return new Config(defaults);
        Map<String, Object> merged = new LinkedHashMap<>(defaults);
        merge(merged, org);
        merge(merged, user);
        if (!new Config(merged).workflow()) {
            merged = new LinkedHashMap<>(defaults);
            merge(merged, asMap(Yaml.parse(Defaults.NO_WORKFLOW), "defaults"));
            merge(merged, org);
            merge(merged, user);
        }
        // the stack shown and used is the one whose preset applies, not an empty stack: of sdlc.yml that left org.yml's
        merged.put("stack", stack);
        Map<String, Object> own = new LinkedHashMap<>();
        own.put("paths", new LinkedHashMap<String, Object>());
        merge(own, org);
        merge(own, user);
        return new Config(merged, new Config(own).list("paths.ask"));
    }

    // A stack that is named: empty or only blanks (the reader's: space and tab, not U+3000) is no stack.
    private static boolean named(Object st) {
        return st instanceof String s && !Yaml.isBlank(s);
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
        Map<String, Object> org = orgYaml == null ? Map.of() : layer(orgYaml, ".agent/org.yml");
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
        return fromLayers(Map.of(), asMap(Yaml.parse(yaml), "sdlc.yml"));
    }

    private static Map<String, Object> asMap(Object o, String what) {
        if (o instanceof Map<?, ?> m) return Json.obj(m);
        if (o == null) return new LinkedHashMap<>();
        throw new IllegalArgumentException(what + " must be a mapping (key: value) at the top level");
    }

    private static void merge(Map<String, Object> base, Map<String, Object> over) {
        for (Map.Entry<String, Object> e : over.entrySet()) {
            String k = e.getKey();
            Object v = e.getValue();
            if (k.endsWith("+")) {
                String key = k.substring(0, k.length() - 1);
                List<Object> list = new ArrayList<>(base.get(key) instanceof List<?> old ? old : List.of());
                if (v instanceof List<?> add) list.addAll(add);
                else if (v != null) list.add(v);
                base.put(key, list);
            } else if (v instanceof Map<?, ?> vm && base.get(k) instanceof Map<?, ?> bm) {
                Map<String, Object> nested = new LinkedHashMap<>(Json.obj(bm));
                merge(nested, Json.obj(vm));
                base.put(k, nested);
            } else {
                base.put(k, v);
            }
        }
    }

    private Object get(String path) {
        return Json.at(root, path);
    }

    public String str(String path) {
        return str(path, "");
    }

    public String str(String path, String fallback) {
        String value = java.util.Objects.toString(get(path), "");
        return value.isBlank() ? fallback : value.trim();
    }

    public boolean bool(String path, boolean fallback) {
        Object v = get(path);
        if (v == null) return fallback;
        String s = v.toString().trim().toLowerCase();
        return s.equals("true") || s.equals("yes") || s.equals("on");
    }

    public int num(String path, int fallback) {
        try {
            String value = str(path);
            return value.isEmpty() ? fallback : Integer.parseInt(value);
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    public List<String> list(String path) {
        Object v = get(path);
        if (v instanceof List<?>) return Work.strings(v);
        List<String> out = new ArrayList<>();
        if (v != null && !v.toString().isBlank()) {
            for (String s : v.toString().split(",")) if (!s.isBlank()) out.add(s.trim());
        }
        return out;
    }

    public List<Map<String, Object>> maps(String path) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (get(path) instanceof List<?> l) for (Object o : l) if (o instanceof Map<?, ?> m) out.add(Json.obj(m));
        return out;
    }

    public String serviceUrl(String service) {
        String key = service + ".url";
        String url = Ctx.secret(service.toUpperCase(java.util.Locale.ROOT) + "_BASE_URL", str(key));
        if (url.isBlank()) throw new UsageException(key + " is not set in .agent/sdlc.yml");
        return sdlc.util.Fs.stripTrailingSlashes(url);
    }

    public String jenkinsUrl() { return ciUrl("ci.jenkins.url"); }
    public String sonarUrl() { return ciUrl("ci.sonar.url"); }

    /** The server to read, "" where there is none: the example addresses that .agent/sdlc.yml was once shipped with are none. */
    private String ciUrl(String path) {
        String url = sdlc.util.Fs.stripTrailingSlashes(str(path));
        return example(url) ? "" : url;
    }

    public static boolean example(String url) {
        return url.matches("(?i)https?://(jenkins|sonar)\\.yourcompany\\.com([:/].*)?");
    }

    public String stack() { return str("stack", "java-maven"); }
    public boolean cloud() { return !str("jira.deployment", "cloud").toLowerCase().matches("datacenter|data-center|server|dc"); }
    public String baseBranch() { return str("delivery.baseBranch", "develop"); }
    public List<String> projectKeys() { return list("jira.projectKeys"); }
    /** Tickets, approved pages, tasks and reviews. Only a plain no switches them off: a value nobody can read keeps every rule. */
    public boolean workflow() { return !str("workflow.enabled", "true").matches("(?i)false|no|off"); }
    public static final String ASK_FIRST_ALONE = "rules.askFirst is for a project without the workflow (workflow.enabled: false): the full rules do not get its text";
    public boolean askFirst() { return bool("rules.askFirst", false); }
    public boolean codeNeedsTask() { return workflow() && bool("guard.requireTaskForCodeEdits", true); }
    /** What to do on a protected branch: a name git.branchPattern takes, or the rule itself where no name is known without a ticket. */
    public String ownBranch(String from) {
        if (workflow()) return "git switch -c feature/<KEY>-short-name" + from;
        if (!valid("git.branchPattern")) return "git.branchPattern in .agent/sdlc.yml is not a valid regular expression, so no name fits it until a person corrects it";
        return plainBranch() ? "git switch -c feature/short-name" + from : "git switch -c <name>" + from + ", with a name that matches git.branchPattern " + str("git.branchPattern");
    }

    /** Without the workflow, whether a branch without an issue key may be called feature/short-name. */
    boolean plainBranch() {
        return !workflow() && valid("git.branchPattern") && "feature/short-name".matches(str("git.branchPattern", ".*"));
    }

    private boolean valid(String pattern) {
        try {
            Pattern.compile(str(pattern));
            return true;
        } catch (java.util.regex.PatternSyntaxException e) {
            return false;
        }
    }
    public boolean reviewEachTask() { return str("loops.review.each", "story").equals("task"); }

    public String verifyCommand() {
        String cmd = Ctx.WINDOWS ? str("build.verifyWindows", str("build.verify")) : str("build.verify");
        return cmd.equals(Defaults.NODE_VERIFY) && Ctx.root != null ? nodeVerify(Ctx.root, cmd) : cmd;
    }

    static String nodeVerify(Path root, String npmDefault) {
        if (Files.exists(root.resolve("pnpm-lock.yaml"))) return "pnpm run --if-present lint && pnpm test && pnpm run --if-present build";
        if (!Files.exists(root.resolve("yarn.lock"))) return npmDefault;
        Map<String, Object> scripts = Map.of();
        try {
            scripts = Json.map(Json.at(Json.parse(Files.readString(root.resolve("package.json"))), "scripts"));
        } catch (IOException | RuntimeException e) {
        }
        return (scripts.containsKey("lint") ? "yarn run lint && " : "") + "yarn test" + (scripts.containsKey("build") ? " && yarn run build" : "");
    }

    // Compile only rules we actually reach. An earlier match must still win over a later invalid pattern.
    public String firstBuildMatch(String key, java.util.stream.Stream<String> words) {
        var rules = list("build." + key);
        if (rules.isEmpty()) return null;
        var matchers = new java.util.regex.Matcher[rules.size()];
        boolean alsoLiteral = key.equals("askArgs");
        return words.sequential().filter(word -> {
            for (int i = 0; i < matchers.length; i++) {
                String rule = rules.get(i);
                if (alsoLiteral && word.equals(rule)) return true;
                if (matchers[i] == null) matchers[i] = patterns.computeIfAbsent(rule, Pattern::compile).matcher("");
                if (matchers[i].reset(word).matches()) return true;
            }
            return false;
        }).findFirst().orElse(null);
    }

    public Pattern keyPattern() {
        List<String> keys = projectKeys();
        String prefix = keys.isEmpty() ? "[A-Z][A-Z0-9]+" : "(?:" + String.join("|", keys) + ")";
        return patterns.computeIfAbsent("\\b" + prefix + "-[0-9]+\\b", Pattern::compile);
    }

    /** Said with every refusal for a protected branch: which list makes it one, and that the agent is not the one to change it. */
    public static final String PROTECTED_BY = " (git.protectedBranches in .agent/sdlc.yml; a person changes it)";

    public boolean isProtectedBranch(String branch) {
        return !branch.isEmpty() && Glob.any(list("git.protectedBranches"), branch);
    }

    // Each wrong agents.<name>.effort, also of an agent that has no file. Claude Code and Codex both know these levels.
    public List<String> effortProblems() {
        List<String> p = new ArrayList<>();
        if (get("agents") instanceof Map<?, ?> agents) agents.forEach((name, agent) -> {
            if (agent instanceof Map<?, ?> a && !java.util.Objects.toString(a.get("effort"), "").trim().matches("(low|medium|high|xhigh|max)?"))
                p.add("agents." + SafeOut.oneLine(name.toString()) + ".effort must be low, medium, high, xhigh or max, or empty for the program's own");
        });
        return p;
    }

    public List<String> problems() {
        List<String> p = effortProblems();
        boolean named = root.get("workflow") instanceof Map<?, ?> w && w.keySet().equals(java.util.Set.of("enabled")) && !root.containsKey("workflow.enabled");
        if (!named || !str("workflow.enabled").matches("(?i)true|yes|on|false|no|off")) p.add("workflow must be written as two lines, `workflow:` and below it `  enabled: true` or `  enabled: false`;"
                + " as it stands the workflow is " + (workflow() ? "on" : "off"));
        if (!workflow() && bool("lanes.enabled", false)) p.add("lanes.enabled needs the workflow: with workflow.enabled: false no LLD can allow a contract change, so every one is refused");
        if (workflow()) workflowProblems(p);
        for (String line : list("paths.fullRoute")) if (!bracesClose(line)) p.add("paths.fullRoute: the braces of " + line + " do not match, so no file name can be compared with it");
        if (!str("guard.unattended", "auto").matches("auto|always|never")) p.add("guard.unattended must be auto, always or never");
        if (!str("audit.commitRecord", "off").matches("(?i)true|yes|on|false|no|off")) p.add("audit.commitRecord must be on or off; as it stands the record is off");
        if (!str("rules.askFirst", "false").matches("(?i)true|yes|on|false|no|off")) p.add("rules.askFirst must be true or false; as it stands it is off");
        if (workflow() && askFirst()) p.add(ASK_FIRST_ALONE);
        for (String re : List.of("git.branchPattern", "git.commitPattern")) {
            if (!valid(re)) p.add(re + " is not a valid regular expression");
        }
        return p;
    }

    private void workflowProblems(List<String> p) {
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
        List<String> onePage = list("gates.onePage"), small = list("gates.onePageSmall");
        for (String route : List.of("gates.onePage", "gates.onePageSmall")) {
            if (!list(route).isEmpty() && !str("gates.lld").equals("required")) p.add(route + " names " + list(route) + ", but gates.lld is " + str("gates.lld")
                    + ": the one page is then the ticket's only approval, so the route needs gates.lld: required. Set it, or empty " + route + ".");
        }
        List<String> twice = small.stream().filter(t -> onePage.stream().anyMatch(t::equalsIgnoreCase)).toList();
        if (!twice.isEmpty()) p.add("gates.onePage and gates.onePageSmall both name " + twice + ": a type takes the one page always (onePage) or only while the job is small (onePageSmall)."
                + " Take it out of one of them.");
        int min = num("loops.review.min", 1), max = num("loops.review.max", 3);
        if (min < 1 || max < min) p.add("loops.review: need 1 <= min <= max");
        if (!str("loops.review.each", "story").matches("story|task")) p.add("loops.review.each must be story or task");
        if (!str("delivery.qa").matches("auto|always|never")) p.add("delivery.qa must be auto, always or never");
        if (!str("loops.time.maxMinutes", "0").matches("[0-9]{1,6}")) p.add("loops.time.maxMinutes must be a whole number of minutes, 0 for no time budget");
    }

    private static boolean bracesClose(String glob) {
        int open = 0;
        for (char c : glob.toCharArray()) {
            open += c == '{' ? 1 : c == '}' ? -1 : 0;
            if (open < 0) return false;
        }
        return open == 0;
    }
}
