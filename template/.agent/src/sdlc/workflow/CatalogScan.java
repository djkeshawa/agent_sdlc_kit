package sdlc.workflow;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import sdlc.core.Ctx;
import sdlc.core.Store;
import sdlc.core.UsageException;
import sdlc.core.Work;
import sdlc.util.Fs;
import sdlc.util.Glob;
import sdlc.util.Json;
import sdlc.util.Yaml;

public final class CatalogScan {
    // A scan owns its parsed operation names. The next command rereads the files, including failed reads.
    private final Catalog catalog;
    private final Map<Path, List<String>> operations = new HashMap<>();
    private final Map<String, String[]> paths = new HashMap<>();

    CatalogScan(Catalog catalog) {
        this.catalog = catalog;
    }

    List<String> operations(Catalog.Api api) {
        return operations.computeIfAbsent(api.localCopy(), Contracts::operations);
    }

    public record Edge(String component, String kind, String target, String file, int line) {}

    private static final Set<String> SKIP = Set.of(".git", "node_modules", "target", "build", "dist", ".sdlc", ".agent", ".gradle", ".idea", "coverage", ".next", "out");
    private static final Set<String> CODE = Set.of("java", "kt", "groovy", "scala", "js", "jsx", "ts", "tsx", "mjs", "cjs");

    private static final Pattern CONFIG = Pattern.compile("application[^/]*\\.(ya?ml|properties)");
    private static final Pattern CONFIG_PATH = Pattern.compile("(.*/)?" + CONFIG);
    private static final Pattern FEIGN = Pattern.compile("@FeignClient\\s*\\(([^)]*)\\)");
    private static final Pattern ATTR = Pattern.compile("(\\w+)\\s*=\\s*\"([^\"]*)\"");
    private static final Pattern MAPPING = Pattern.compile("@(Get|Post|Put|Delete|Patch|Request)Mapping\\s*\\(([^)]*)\\)");
    private static final Pattern FIRST_STRING = Pattern.compile("\"([^\"]*)\"");
    private static final Pattern REQ_METHOD = Pattern.compile("RequestMethod\\.(GET|POST|PUT|DELETE|PATCH)");
    private static final Pattern URI_CALL = Pattern.compile("\\.(uri|getForObject|getForEntity|postForObject|postForEntity|put|delete|exchange|patchForObject)\\s*\\(\\s*\"([^\"]+)\"");
    private static final Pattern HTTP_VERB = Pattern.compile("\\.(get|post|put|delete|patch)\\s*\\(\\s*\\)");
    private static final Pattern KAFKA_LISTENER = Pattern.compile("@KafkaListener\\s*\\(([^)]*)\\)");
    private static final Pattern TOPICS_START = Pattern.compile("\\btopics\\s*=");
    private static final Pattern STRINGS = Pattern.compile("\"([^\"]+)\"");
    private static final Pattern KAFKA_SEND = Pattern.compile("(?i)(kafkaTemplate|template|producer)\\w*\\s*\\.\\s*send\\s*\\(\\s*\"([^\"]+)\"");
    private static final Pattern JMS_LISTENER = Pattern.compile("@JmsListener\\s*\\([^)]*destination\\s*=\\s*\"([^\"]+)\"");
    private static final Pattern JMS_SEND = Pattern.compile("\\.convertAndSend\\s*\\(\\s*\"([^\"]+)\"");
    private static final Pattern RABBIT_LISTENER = Pattern.compile("@RabbitListener\\s*\\([^)]*queues\\s*=\\s*\\{?\\s*\"([^\"]+)\"");
    private static final Pattern JS_SUBSCRIBE = Pattern.compile("subscribe\\s*\\(\\s*\\{[^}]*?topics?\\s*:\\s*\\[?\\s*['\"`]([^'\"`]+)['\"`]");
    private static final Pattern JS_SEND = Pattern.compile("\\.send\\s*\\(\\s*\\{[^}]*?topic\\s*:\\s*['\"`]([^'\"`]+)['\"`]");
    private static final Pattern JS_BASE = Pattern.compile("^\\$\\{[^}]+\\}"), JS_VARIABLE = Pattern.compile("\\$\\{[^}]+\\}");
    private static final Pattern JS_HTTP = Pattern.compile("\\b(axios|http|client|api)\\s*\\.\\s*(get|post|put|delete|patch)\\s*\\(\\s*['\"`]([^'\"`]+)['\"`]");
    private static final Pattern JS_FETCH = Pattern.compile("\\bfetch\\s*\\(\\s*['\"`]([^'\"`]+)['\"`]\\s*(,\\s*\\{[^}]*method\\s*:\\s*['\"`](\\w+)['\"`])?");
    private static final Pattern URL_VALUE = Pattern.compile("https?://([A-Za-z0-9._-]+)");

    public static int run(boolean write) throws IOException {
        Catalog c = Catalog.load();
        String self = c.name();
        CatalogScan scan = new CatalogScan(c);
        if (self.isBlank()) throw new UsageException("no component name: add catalog-info.yaml (or project.name in .agent/sdlc.yml)");
        List<String> problems = new ArrayList<>();
        List<Edge> edges = scan.scan(Ctx.root, self, problems);
        Map<String, Object> doc = Store.map("component", self, "edges", edges.stream().map(e -> Store.map("kind", e.kind(), "target", e.target(), "file", e.file(), "line", e.line())).toList());
        Store.write(Catalog.dir().resolve("edges").resolve(self + ".json"), doc);
        if (write) Store.write(Ctx.root.resolve(Catalog.EDGES_FILE), doc);
        for (Edge e : edges) {
            String by = e.kind().equals("provides") ? self : scan.provider(e.target());
            System.out.printf("%-9s %-50s %-18s %s:%d%n", e.kind(), e.target(), by == null ? "?" : by, e.file(), e.line());
        }
        scan.undeclared(edges).forEach(u -> System.out.println("WARN  " + u));
        problems.forEach(p -> System.out.println("WARN  " + sdlc.util.SafeOut.clean(p)));
        System.out.println(edges.size() + " edge(s) for " + self + (write ? "; saved to " + Catalog.EDGES_FILE + " (commit it, so other repositories' catalog sync sees them)" : ""));
        return 0;
    }

    public static List<String> undeclared(Catalog c, List<Edge> edges) {
        return new CatalogScan(c).undeclared(edges);
    }

    private List<String> undeclared(List<Edge> edges) {
        List<String> out = new ArrayList<>();
        Catalog.Component self = catalog.self();
        if (self == null) return out;
        Set<String> seen = new LinkedHashSet<>();
        for (Edge e : edges) {
            if (e.kind().equals("provides") || e.kind().equals("produces")) continue;
            String by = provider(e.target());
            if (by == null || by.equals(self.name()) || !seen.add(by)) continue;
            Catalog.Component p = catalog.components.get(by);
            boolean declared = self.dependsOn().contains(by) || p != null && p.providesApis().stream().anyMatch(self.consumesApis()::contains);
            if (!declared) out.add(self.name() + " uses " + by + " (" + e.target() + " at " + e.file() + ":" + e.line() + ") but catalog-info.yaml declares neither consumesApis of it nor dependsOn: " + by);
        }
        return out;
    }

    public static String provider(Catalog c, String target) {
        return new CatalogScan(c).provider(target);
    }

    String provider(String target) {
        if (target.startsWith("host ")) {
            String host = target.substring(5).toLowerCase(Locale.ROOT);
            for (String name : catalog.components.keySet()) if (host.contains(name)) return name;
            return null;
        }
        int sp = target.indexOf(' ');
        if (sp < 0) return null;
        String kind = target.substring(0, sp), rest = target.substring(sp + 1);
        boolean message = kind.equals("topic") || kind.equals("queue");
        String[] path = message ? null : Contracts.callPath(rest);
        String suffix = message ? " on " + rest : "";
        for (Catalog.Api a : catalog.apis.values()) {
            for (String op : operations(a)) {
                if (op.startsWith("message ")) {
                    if (!message || !op.endsWith(suffix)) continue;
                } else {
                    int s = op.indexOf(' ');
                    if (message || s < 0) continue;
                    if (!kind.equals("*") && (s != kind.length() || !op.regionMatches(true, 0, kind, 0, s))) continue;
                    if (!Contracts.pathMatches(paths.computeIfAbsent(op, k -> Contracts.parts(k.substring(s + 1))), path)) continue;
                }
                return a.component().isBlank() ? null : a.component();
            }
        }
        return null;
    }

    static List<Edge> allEdges() {
        List<Edge> out = new ArrayList<>();
        Path dir = Catalog.dir().resolve("edges");
        if (!Files.isDirectory(dir)) return out;
        try (Stream<Path> s = Files.list(dir)) {
            for (Path f : s.filter(p -> p.toString().endsWith(".json")).sorted().toList()) {
                Map<String, Object> doc = Store.read(f);
                String comp = Work.str(doc.get("component"));
                for (Object o : Json.list(doc.get("edges"))) {
                    Map<String, Object> e = Json.map(o);
                    out.add(new Edge(e.containsKey("from") ? Work.str(e.get("from")) : comp, Work.str(e.get("kind")), Work.str(e.get("target")), Work.str(e.get("file")), (int) Double.parseDouble(Work.str(e.getOrDefault("line", "0")))));
                }
            }
        } catch (IOException | RuntimeException e) {
        }
        return out;
    }

    public static List<Edge> scan(Path root, String self, Catalog c) throws IOException {
        return scan(root, self, c, new ArrayList<>());
    }

    // problems: each application*.yml document the reader refuses, with its file and line; its values resolve no ${...}.
    public static List<Edge> scan(Path root, String self, Catalog c, List<String> problems) throws IOException {
        return new CatalogScan(c).scan(root, self, problems);
    }

    private List<Edge> scan(Path root, String self, List<String> problems) throws IOException {
        List<Edge> out = new ArrayList<>();
        Catalog.Component me = catalog.self();
        if (me != null) for (String api : me.providesApis()) {
            Catalog.Api a = catalog.apis.get(api);
            if (a != null) for (String op : operations(a)) out.add(new Edge(self, "provides", op, a.definition(), 0));
        }
        // Configuration may be listed after a caller. Resolve it first, in the same sorted order as the scan.
        List<Path> files = new ArrayList<>();
        Files.walkFileTree(root, new SimpleFileVisitor<>() {
            @Override public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                return !dir.equals(root) && SKIP.contains(Fs.name(dir)) ? FileVisitResult.SKIP_SUBTREE : FileVisitResult.CONTINUE;
            }

            @Override public FileVisitResult visitFile(Path f, BasicFileAttributes attrs) {
                if (attrs.isRegularFile() || attrs.isSymbolicLink() && Files.isRegularFile(f)) files.add(f);
                return FileVisitResult.CONTINUE;
            }
        });
        files.sort(null);
        Map<String, String> props = properties(root, files, problems);
        var tests = Glob.matching(Ctx.cfg.list("paths.test"));
        for (Path f : files) {
            String rel = root.relativize(f).toString().replace('\\', '/');
            if (f.toFile().length() > 512 * 1024) continue;
            if (CODE.contains(Checks.ext(rel)) && !tests.test(rel)) scanCode(self, rel, new String(Files.readAllBytes(f), StandardCharsets.UTF_8), props, out);
            else if (CONFIG_PATH.matcher(rel).matches()) {
                String text = config(f);
                if (text != null) scanConfig(self, rel, text, out);
            }
        }
        return dedupe(out);
    }

    public static void scanCode(String self, String rel, String text, Map<String, String> props, List<Edge> out) {
        // Each matcher advances through the file. Reset the line counter only when another matcher moves back.
        class Matches {
            int at, line = 1;

            void add(Matcher match, String kind, String target) {
                int start = match.start();
                if (start < at) {
                    at = 0;
                    line = 1;
                }
                while (at < start) if (text.charAt(at++) == '\n') line++;
                out.add(new Edge(self, kind, target, rel, line));
            }

            void messages(Pattern pattern, int group, String kind, String prefix) {
                Matcher m = pattern.matcher(text);
                while (m.find()) add(m, kind, prefix + resolve(m.group(group), props));
            }
        }
        Matches matches = new Matches();
        Matcher feign = FEIGN.matcher(text);
        if (feign.find()) {
            Map<String, String> attrs = attrs(feign.group(1));
            String base = resolve(attrs.getOrDefault("path", ""), props);
            String url = resolve(attrs.getOrDefault("url", ""), props);
            Matcher host = URL_VALUE.matcher(url);
            String name = host.find() ? host.group(1) : attrs.getOrDefault("name", attrs.getOrDefault("value", ""));
            if (!name.isBlank()) matches.add(feign, "calls", "host " + name);
            Matcher m = MAPPING.matcher(text);
            while (m.find()) {
                if (m.start() < feign.end()) continue;
                String verb = m.group(1).equals("Request") ? requestMethod(m.group(2)) : m.group(1).toUpperCase(Locale.ROOT);
                Matcher p = FIRST_STRING.matcher(m.group(2));
                matches.add(m, "calls", verb + " " + join(base, resolve(p.find() ? p.group(1) : "", props)));
            }
            return;
        }
        Matcher u = URI_CALL.matcher(text);
        while (u.find()) {
            String target = resolve(u.group(2), props);
            Matcher host = URL_VALUE.matcher(target);
            String path = host.find() ? target.substring(host.end()) : target;
            if (!path.startsWith("/")) continue;
            String verb = switch (u.group(1)) {
                case "getForObject", "getForEntity" -> "GET";
                case "postForObject", "postForEntity" -> "POST";
                case "put" -> "PUT";
                case "delete" -> "DELETE";
                case "patchForObject" -> "PATCH";
                default -> verbBefore(text, u.start());
            };
            matches.add(u, "calls", verb + " " + path.replaceAll("[?#].*$", ""));
        }
        Matcher kl = KAFKA_LISTENER.matcher(text);
        while (kl.find()) {
            for (String topic : topics(kl.group(1))) matches.add(kl, "consumes", "topic " + resolve(topic, props));
        }
        matches.messages(KAFKA_SEND, 2, "produces", "topic ");
        matches.messages(JMS_LISTENER, 1, "consumes", "queue ");
        matches.messages(JMS_SEND, 1, "produces", "queue ");
        matches.messages(RABBIT_LISTENER, 1, "consumes", "queue ");
        matches.messages(JS_SUBSCRIBE, 1, "consumes", "topic ");
        matches.messages(JS_SEND, 1, "produces", "topic ");
        for (Pattern call : List.of(JS_HTTP, JS_FETCH)) {
            Matcher m = call.matcher(text);
            while (m.find()) {
                boolean fetch = call == JS_FETCH;
                String path = JS_BASE.matcher(m.group(fetch ? 1 : 3)).replaceFirst("");
                Matcher host = URL_VALUE.matcher(path);
                if (host.find()) path = path.substring(host.end());
                String verb = m.group(fetch ? 3 : 2);
                if (path.startsWith("/")) matches.add(m, "calls", (verb == null ? "GET" : verb.toUpperCase(Locale.ROOT)) + " " + JS_VARIABLE.matcher(path).replaceAll("{}"));
            }
        }
    }

    static void scanConfig(String self, String rel, String text, List<Edge> out) {
        String[] lines = text.split("\n", -1);
        for (int i = 0; i < lines.length; i++) {
            if (lines[i].stripLeading().startsWith("#")) continue;
            Matcher m = URL_VALUE.matcher(lines[i]);
            while (m.find()) {
                String host = m.group(1);
                if (host.equals("localhost") || host.matches("[0-9.]+")) continue;
                out.add(new Edge(self, "config", "host " + host, rel, i + 1));
            }
        }
    }

    static List<String> topics(String args) {
        List<String> out = new ArrayList<>();
        Matcher start = TOPICS_START.matcher(args);
        if (!start.find()) return out;
        String rest = args.substring(start.end());
        boolean quoted = false;
        int end = rest.length();
        for (int i = 0; i < rest.length(); i++) {
            char ch = rest.charAt(i);
            if (ch == '"') quoted = !quoted;
            else if (!quoted && ch == '=') {
                end = rest.lastIndexOf(',', i);
                break;
            }
        }
        Matcher str = STRINGS.matcher(rest.substring(0, Math.max(0, end)));
        while (str.find()) out.add(str.group(1));
        return out;
    }

    private static Map<String, String> attrs(String s) {
        Map<String, String> out = new LinkedHashMap<>();
        Matcher m = ATTR.matcher(s);
        while (m.find()) out.put(m.group(1), m.group(2));
        if (out.isEmpty()) {
            Matcher f = FIRST_STRING.matcher(s);
            if (f.find()) out.put("name", f.group(1));
        }
        return out;
    }

    private static String requestMethod(String args) {
        Matcher m = REQ_METHOD.matcher(args);
        return m.find() ? m.group(1) : "*";
    }

    private static String verbBefore(String text, int at) {
        String before = text.substring(Math.max(0, at - 200), at);
        Matcher m = HTTP_VERB.matcher(before);
        String verb = "*";
        while (m.find()) verb = m.group(1).toUpperCase(Locale.ROOT);
        return verb;
    }

    private static String join(String base, String path) {
        String b = base.endsWith("/") ? base.substring(0, base.length() - 1) : base;
        if (b.isEmpty()) return path.startsWith("/") ? path : "/" + path;
        return b + (path.startsWith("/") || path.isEmpty() ? path : "/" + path);
    }

    private static final Pattern PLACEHOLDER = Pattern.compile("\\$\\{([^}:]+)(:([^}]*))?\\}");

    static String resolve(String value, Map<String, String> props) {
        if (!value.contains("${")) return value;
        return PLACEHOLDER.matcher(value).replaceAll(m -> {
            String v = props.get(m.group(1));
            return Matcher.quoteReplacement(v != null ? v : m.group(3) != null ? m.group(3) : m.group());
        });
    }

    // The text of an application*.yml or .properties file. A .properties file that is not UTF-8 is read as ISO-8859-1, as
    // java.util.Properties reads it; a .yml file that is not UTF-8 is null, as YAML is UTF-8 and nothing in it is read.
    static String config(Path f) throws IOException {
        byte[] bytes = Files.readAllBytes(f);
        try {
            return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException e) {
            return f.toString().endsWith(".properties") ? new String(bytes, StandardCharsets.ISO_8859_1) : null;
        }
    }

    private static Map<String, String> properties(Path root, List<Path> files, List<String> problems) {
        Map<String, String> out = new LinkedHashMap<>();
        for (Path f : files) {
            if (!CONFIG.matcher(Fs.name(f)).matches()) continue;
            String rel = root.relativize(f).toString().replace('\\', '/');
            String text;
            try {
                text = config(f);
            } catch (IOException e) {
                problems.add(rel + ": cannot be read (its values resolve no ${...})");
                continue;
            }
            if (text == null) {
                problems.add(rel + ": it is not UTF-8 text (its values resolve no ${...})");
                continue;
            }
            if (f.toString().endsWith(".properties")) {
                for (String l : text.split("\n")) {
                    int eq = l.indexOf('=');
                    if (eq > 0 && !l.stripLeading().startsWith("#")) out.putIfAbsent(l.substring(0, eq).strip(), l.substring(eq + 1).strip());
                }
            } else {
                for (Yaml.Document doc : Yaml.documents(text)) {
                    try {
                        flatten("", Yaml.parse(doc), out);
                    } catch (RuntimeException e) {
                        problems.add(rel + ": " + e.getMessage() + " (its values resolve no ${...})");
                    }
                }
            }
        }
        return out;
    }

    private static void flatten(String prefix, Object o, Map<String, String> out) {
        if (o instanceof Map<?, ?> m) {
            for (Map.Entry<?, ?> e : m.entrySet()) flatten(prefix.isEmpty() ? String.valueOf(e.getKey()) : prefix + "." + e.getKey(), e.getValue(), out);
        } else if (o != null && !(o instanceof List<?>)) {
            out.putIfAbsent(prefix, o.toString());
        }
    }

    private static List<Edge> dedupe(List<Edge> in) {
        Map<String, Edge> seen = new LinkedHashMap<>();
        for (Edge e : in) seen.putIfAbsent(e.kind() + "|" + e.target() + "|" + e.file(), e);
        return new ArrayList<>(seen.values());
    }
}
