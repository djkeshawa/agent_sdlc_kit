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
import java.util.stream.Stream;

import sdlc.core.Ctx;
import sdlc.core.Store;
import sdlc.core.UsageException;
import sdlc.core.Work;
import sdlc.integrations.GitHub;
import sdlc.util.Json;
import sdlc.util.Yaml;

public final class Catalog {
    public record Api(String name, String type, String component, String definition, Path localCopy) {}

    public record Component(String name, String repo, String owner, String system, List<String> owns, List<String> invariants,
                            List<String> providesApis, List<String> consumesApis, List<String> dependsOn, boolean self) {}

    public final Map<String, Component> components = new LinkedHashMap<>();
    public final Map<String, Api> apis = new LinkedHashMap<>();
    public final List<String> problems = new ArrayList<>();

    private Catalog() {}

    public static Path file() {
        return Ctx.root.resolve(Ctx.cfg.str("catalog.file", "catalog-info.yaml"));
    }

    static Path dir() {
        return Ctx.work("catalog");
    }

    public static Catalog load() {
        Catalog c = new Catalog();
        if (Files.isRegularFile(file())) c.add(read(file()), "", true, Ctx.root);
        Path repos = dir().resolve("repos");
        if (Files.isDirectory(repos)) {
            try (Stream<Path> s = Files.list(repos)) {
                for (Path f : s.filter(p -> p.toString().endsWith(".yaml")).sorted().toList()) {
                    String repo = Work.str(Store.read(f.resolveSibling(f.getFileName() + ".json")).get("repo"));
                    c.add(read(f), repo, false, dir().resolve("apis"));
                }
            } catch (IOException e) {
                c.problems.add("could not list " + Ctx.rel(repos) + ": " + e.getMessage());
            }
        }
        return c;
    }

    static Catalog parse(String text) {
        Catalog c = new Catalog();
        if (!text.isBlank()) c.add(text, "", true, Ctx.root);
        return c;
    }

    private static String read(Path f) {
        try {
            return Files.readString(f);
        } catch (java.nio.charset.MalformedInputException e) {
            throw new UsageException(Ctx.rel(f) + " is not valid: it is not UTF-8 text: save it as UTF-8");
        } catch (IOException e) {
            throw new UsageException("cannot read " + f + ": " + e.getMessage());
        }
    }

    void add(String text, String repo, boolean self, Path apiBase) {
        for (Yaml.Document doc : Yaml.documents(text)) {
            Object root;
            try {
                root = Yaml.parse(doc);
            } catch (RuntimeException e) {
                problems.add((repo.isBlank() ? Ctx.rel(file()) : repo + "/" + Ctx.cfg.str("catalog.file", "catalog-info.yaml")) + ": " + e.getMessage());
                continue;
            }
            if (!(root instanceof Map<?, ?> d) || d.isEmpty()) continue;
            String kind = Work.str(d.get("kind"));
            var metadata = Json.map(d.get("metadata"));
            String name = Work.str(metadata.get("name")).strip().toLowerCase(Locale.ROOT);
            if (name.isBlank()) continue;
            var spec = Json.map(d.get("spec"));
            if (kind.equals("Component")) {
                var ann = Json.map(metadata.get("annotations"));
                String r = repo.isBlank() ? Work.str(ann.getOrDefault("github.com/project-slug", "")) : repo;
                components.put(name, new Component(name, r, entity(Work.str(spec.get("owner"))), entity(Work.str(spec.get("system"))),
                        annotations(ann.get("sdlc/owns"), ",", true), annotations(ann.get("sdlc/invariants"), ";", false), names(spec.get("providesApis")),
                        names(spec.get("consumesApis")), names(spec.get("dependsOn")), self));
            } else if (kind.equals("API")) {
                String def = definition(spec.get("definition"));
                Path copy = def.isBlank() ? null : self ? apiBase.resolve(def) : apiBase.resolve(name + ext(def));
                apis.put(name, new Api(name, Work.str(spec.get("type")).toLowerCase(Locale.ROOT), "", def, copy));
            }
        }
        for (Component comp : components.values()) {
            for (String api : comp.providesApis()) {
                Api a = apis.get(api);
                if (a != null && a.component().isBlank()) apis.put(api, new Api(a.name(), a.type(), comp.name(), a.definition(), a.localCopy()));
            }
        }
    }

    private static String definition(Object def) {
        String s = def instanceof Map<?, ?> m ? Work.str(m.get("$text")) : Work.str(def);
        s = s.strip();
        if (s.startsWith("http") || s.contains("\n")) return "";
        while (s.startsWith("./")) s = s.substring(2);
        return s;
    }

    private static String ext(String def) {
        int dot = def.lastIndexOf('.');
        return dot < 0 ? ".yaml" : def.substring(dot);
    }

    private static String entity(String ref) {
        String s = ref.strip();
        if (s.contains(":")) s = s.substring(s.indexOf(':') + 1);
        if (s.contains("/")) s = s.substring(s.lastIndexOf('/') + 1);
        return s.toLowerCase(Locale.ROOT);
    }

    private static List<String> names(Object o) {
        List<String> names = Work.strings(o);
        names.replaceAll(Catalog::entity);
        return names;
    }

    private static List<String> annotations(Object value, String separator, boolean lower) {
        List<String> out = new ArrayList<>();
        for (String item : Work.str(value).split(separator)) if (!item.isBlank()) out.add(lower ? item.strip().toLowerCase(Locale.ROOT) : item.strip());
        return out;
    }

    public boolean isEmpty() {
        return components.isEmpty();
    }

    public Component self() {
        return components.values().stream().filter(Component::self).findFirst().orElse(null);
    }

    public static String selfName() {
        return load().name();
    }

    String name() {
        Component s = self();
        return s != null ? s.name() : Ctx.cfg.str("project.name").toLowerCase(Locale.ROOT);
    }

    public List<String> contractFiles() {
        List<String> out = new ArrayList<>();
        contracts((file, api) -> out.add(file));
        return out;
    }

    void contracts(java.util.function.BiConsumer<String, String> add) {
        Component s = self();
        if (s != null) for (String api : s.providesApis()) {
            Api a = apis.get(api);
            if (a != null && !a.definition().isBlank()) add.accept(a.definition(), api);
        }
    }

    public static String componentOfRepo(String repo) {
        return load().componentFor(repo);
    }

    String componentFor(String repo) {
        String r = repo.strip();
        for (Component c : components.values()) if (r.equalsIgnoreCase(c.repo())) return c.name();
        for (Map<String, Object> rel : Ctx.cfg.maps("github.relatedRepos")) {
            if (r.equalsIgnoreCase(Work.str(rel.get("repo"))) && !Work.str(rel.get("name")).isBlank()) return Work.str(rel.get("name")).strip().toLowerCase(Locale.ROOT);
        }
        return r.substring(r.lastIndexOf('/') + 1).toLowerCase(Locale.ROOT);
    }

    public static List<String> knownRepos() {
        Set<String> out = new LinkedHashSet<>();
        String origin = GitHub.originRepo();
        if (!origin.isBlank()) out.add(origin);
        for (Map<String, Object> r : Ctx.cfg.maps("github.relatedRepos")) if (!Work.str(r.get("repo")).isBlank()) out.add(Work.str(r.get("repo")));
        out.addAll(Ctx.cfg.list("catalog.repos"));
        return new ArrayList<>(out);
    }

    public static int check() {
        List<String> p = checkProblems();
        if (p.isEmpty()) {
            Component s = load().self();
            System.out.println(Ctx.rel(file()) + " OK: component " + s.name() + ", owns " + s.owns() + ", provides " + s.providesApis() + ", consumes " + s.consumesApis());
            return 0;
        }
        p.forEach(x -> System.out.println("PROBLEM " + sdlc.util.SafeOut.clean(x)));
        return 1;
    }

    public static List<String> checkProblems() {
        List<String> p = new ArrayList<>();
        if (!Files.isRegularFile(file())) {
            p.add(Ctx.rel(file()) + " is missing (copy .agent/templates/catalog-info.yaml, or let /analyse draft it)");
            return p;
        }
        Catalog c = new Catalog();
        c.add(read(file()), "", true, Ctx.root);
        p.addAll(c.problems);
        Component s = c.self();
        if (s == null) {
            p.add("no 'kind: Component' with metadata.name");
            return p;
        }
        if (s.owner().isBlank()) p.add(s.name() + ": spec.owner is empty");
        if (s.owns().isEmpty()) p.add(s.name() + ": annotation sdlc/owns is empty (the domain nouns this component is the source of truth for)");
        for (String api : s.providesApis()) {
            Api a = c.apis.get(api);
            if (a == null) p.add(s.name() + " provides " + api + " but the file has no 'kind: API' named " + api);
            else if (a.definition().isBlank()) p.add("API " + api + ": spec.definition needs $text: <path to the spec file>");
            else if (!Files.isRegularFile(Ctx.root.resolve(a.definition()))) p.add("API " + api + ": definition file " + a.definition() + " does not exist");
        }
        return p;
    }

    public static int sync() {
        Set<String> repos = new LinkedHashSet<>();
        Map<String, String> local = new LinkedHashMap<>();
        for (Map<String, Object> r : Ctx.cfg.maps("github.relatedRepos")) {
            String repo = Work.str(r.get("repo"));
            if (repo.isBlank()) continue;
            repos.add(repo);
            local.put(repo, Work.str(r.get("name")));
        }
        repos.addAll(Ctx.cfg.list("catalog.repos"));
        if (repos.isEmpty()) {
            System.out.println("No repositories to sync: set github.relatedRepos or catalog.repos in .agent/sdlc.yml.");
            return 0;
        }
        int ok = 0;
        for (String repo : repos) {
            String name = local.getOrDefault(repo, "");
            Path clone = name.isBlank() ? null : Ctx.work("repos", name);
            String catalogFile = Ctx.cfg.str("catalog.file", "catalog-info.yaml");
            List<String> notText = new ArrayList<>();
            String text = readRepoFile(repo, clone, catalogFile, notText);
            if (text == null) {
                System.out.println("- " + sdlc.util.SafeOut.clean(repo) + ": " + (notText.isEmpty() ? "no " + sdlc.util.SafeOut.clean(catalogFile) : "not read"));
                notText.forEach(x -> System.out.println("  PROBLEM " + sdlc.util.SafeOut.clean(x)));
                continue;
            }
            Catalog one = new Catalog();
            one.add(text, repo, false, dir().resolve("apis"));
            Component comp = one.components.values().stream().findFirst().orElse(null);
            String file = comp != null ? comp.name() : repo.substring(repo.lastIndexOf('/') + 1).toLowerCase(Locale.ROOT);
            Store.writeText(dir().resolve("repos").resolve(file + ".yaml"), text);
            Store.write(dir().resolve("repos").resolve(file + ".yaml.json"), Store.map("repo", repo, "syncedFrom", clone != null && Files.isDirectory(clone) ? "local copy" : "gh"));
            int defs = 0;
            for (Api a : one.apis.values()) {
                if (a.definition().isBlank()) continue;
                String spec = readRepoFile(repo, clone, a.definition(), notText);
                if (spec == null) continue;
                Store.writeText(a.localCopy(), spec);
                defs++;
            }
            String edges = readRepoFile(repo, clone, EDGES_FILE, notText);
            if (edges != null) Store.writeText(dir().resolve("edges").resolve(file + ".json"), edges);
            System.out.println("- " + repo + ": " + (comp == null ? "no Component" : "component " + comp.name()) + ", " + defs + " API definition(s)" + (edges == null ? "" : ", scanned edges"));
            one.problems.forEach(x -> System.out.println("  PROBLEM " + sdlc.util.SafeOut.clean(x)));
            notText.forEach(x -> System.out.println("  PROBLEM " + sdlc.util.SafeOut.clean(x)));
            ok++;
        }
        System.out.println(ok + " of " + repos.size() + " repositories synced into " + Ctx.rel(dir()) + ". Next: java .agent/Sdlc.java catalog graph");
        return 0;
    }

    // A file of another repository, from its local clone or else from GitHub, or null when it has none. A file that is
    // not UTF-8 is null too, and a line in notText says so: it is not read with signs replaced.
    private static String readRepoFile(String repo, Path clone, String path, List<String> notText) {
        byte[] bytes;
        if (clone != null && Files.isRegularFile(clone.resolve(path))) {
            try {
                bytes = Files.readAllBytes(clone.resolve(path));
            } catch (IOException e) {
                return null;
            }
        } else {
            try {
                bytes = GitHub.file(repo, path);
            } catch (RuntimeException e) {
                return null;
            }
            if (bytes == null) return null;
        }
        try {
            return java.nio.charset.StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString();
        } catch (java.nio.charset.CharacterCodingException e) {
            notText.add(repo + "/" + path + ": it is not UTF-8 text, so it is not read: save it as UTF-8");
            return null;
        }
    }

    public static final String EDGES_FILE = "docs/agent/catalog-edges.json";

    public static int graph() {
        Catalog c = load();
        if (c.isEmpty()) throw new UsageException("the catalog is empty: add catalog-info.yaml (catalog check) and run: java .agent/Sdlc.java catalog sync");
        String text = c.graphText();
        Store.writeText(dir().resolve("graph.md"), text);
        System.out.println(text);
        System.out.println("Saved: " + Ctx.rel(dir().resolve("graph.md")));
        return 0;
    }

    public String graphText() {
        StringBuilder sb = new StringBuilder("# Component catalog\n\nBuilt by `sdlc catalog graph` from catalog-info.yaml files and scans. "
                + "Use it to find candidates; confirm each in the code.\n\n## Components\n\n| Component | Repository | Owner | Owns (domain nouns) | Provides | Consumes | Invariants |\n| --- | --- | --- | --- | --- | --- | --- |\n");
        for (Component c : components.values()) {
            sb.append("| ").append(c.name()).append(c.self() ? " (this repo)" : "").append(" | ").append(c.repo()).append(" | ").append(c.owner()).append(" | ")
                    .append(String.join(", ", c.owns())).append(" | ").append(String.join(", ", c.providesApis())).append(" | ").append(String.join(", ", c.consumesApis()))
                    .append(" | ").append(String.join("; ", c.invariants())).append(" |\n");
        }
        sb.append("\n## APIs and their operations\n\n");
        CatalogScan scan = new CatalogScan(this);
        for (Api a : apis.values()) {
            sb.append("- **").append(a.name()).append("** (").append(a.type()).append(") by ").append(a.component().isBlank() ? "?" : a.component())
                    .append(a.definition().isBlank() ? "" : ", `" + a.definition() + "`").append('\n');
            for (String op : scan.operations(a)) sb.append("  - ").append(op).append('\n');
        }
        List<CatalogScan.Edge> edges = CatalogScan.allEdges();
        if (!edges.isEmpty()) {
            sb.append("\n## Dependencies found in code (scans)\n\n| From | Uses | Provided by | Evidence |\n| --- | --- | --- | --- |\n");
            for (CatalogScan.Edge e : edges) {
                if (e.kind().equals("provides")) continue;
                String by = scan.provider(e.target());
                sb.append("| ").append(e.component()).append(" | ").append(e.kind()).append(' ').append(e.target()).append(" | ").append(by == null ? "?" : by)
                        .append(" | ").append(e.file()).append(':').append(e.line()).append(" |\n");
            }
        }
        Path co = dir().resolve("cochange.md");
        if (Files.isRegularFile(co)) {
            try {
                sb.append('\n').append(Files.readString(co).strip()).append('\n');
            } catch (IOException e) {
            }
        }
        return sb.toString();
    }
}
