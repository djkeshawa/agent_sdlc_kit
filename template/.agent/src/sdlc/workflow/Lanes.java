package sdlc.workflow;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import sdlc.check.Change;
import sdlc.check.Finding;
import sdlc.check.Integrity;
import sdlc.core.Ctx;
import sdlc.core.Store;
import sdlc.core.UsageException;
import sdlc.core.Work;
import sdlc.mandate.Mandate;
import sdlc.util.Glob;

public final class Lanes {
    private Lanes() {}

    static final List<String> ORDER = List.of("patch", "component", "cross-component");

    public static boolean enabled() {
        return Ctx.cfg.bool("lanes.enabled", false);
    }

    static int rank(String lane) {
        return ORDER.indexOf(lane);
    }

    // solutionUnknown: the solution design could not be looked up, so whether one governs the story is not known.
    public record Floor(String lane, List<String> reasons, Solution solution, Docs.Doc solutionDoc, boolean solutionUnknown) {}

    static Floor floor(Workflow w, String story, List<List<String>> scopes) {
        List<String> reasons = new ArrayList<>();
        String lane = "patch";
        Catalog c = Catalog.load();
        for (String f : c.contractFiles()) {
            for (int i = 0; i < scopes.size(); i++) {
                if (Glob.any(scopes.get(i), f)) {
                    lane = "component";
                    reasons.add("task " + (i + 1) + " may edit contract file " + f);
                }
            }
        }
        Docs.Doc d = null;
        Solution s = null;
        boolean unknown = false;
        try {
            d = w.docs.solution(story);
        } catch (RuntimeException e) {
            unknown = true;
            reasons.add("could not look up a solution design: " + e.getMessage());
        }
        if (d != null) {
            s = Solution.parseStorage(w.wiki.page(d.id()).storage());
            lane = "cross-component";
            reasons.add("solution design " + d.title() + " governs " + story);
        }
        return new Floor(lane, reasons, s, d, unknown);
    }

    static List<String> problems(Workflow w, String story, Map<String, Object> block, List<List<String>> scopes) {
        List<String> p = new ArrayList<>();
        String declared = Work.str(block.getOrDefault("lane", "patch")).strip();
        if (rank(declared) < 0) {
            p.add("lane '" + declared + "' must be one of " + ORDER);
            return p;
        }
        Floor f = floor(w, story, scopes);
        if (rank(declared) < rank(f.lane())) p.add("the LLD says lane: " + declared + ", but " + String.join("; ", f.reasons()) + ". Set lane: " + f.lane() + " (the lane can be raised, not lowered)");
        if (f.solution() != null) {
            String self = Catalog.selfName();
            if (!w.approvals.gate(f.solutionDoc().key(), "solution")) p.add("the solution design " + f.solutionDoc().title() + " is not approved");
            if (!f.solution().components.containsKey(self)) {
                p.add("the solution design does not include this repository's component '" + self + "' (it has " + f.solution().components.keySet() + "). Ask the architect for a solution change.");
            } else {
                String want = f.solution().sliceHash(self);
                String have = Work.str(block.get("solutionSlice")).strip();
                if (!want.equals(have)) p.add("the LLD's solutionSlice is '" + have + "' but the approved solution's slice for " + self + " is " + want
                        + ": update the LLD from sources/solution-slice.md (java .agent/Sdlc.java docs pull " + story + ") and get it approved again");
            }
        }
        return p;
    }

    public static int classify(Workflow w, String key) {
        return classify(w, key, Map.of());
    }

    public static int classify(Workflow w, String key, Map<String, String> opt) {
        List<List<String>> scopes = new ArrayList<>();
        Docs.Doc lld = w.docs.own(key, "lld");
        if (lld != null) {
            try {
                for (Map<String, Object> t : Tasks.parseStorage(w.wiki.page(lld.id()).storage())) scopes.add(Work.strings(t.get("scope")));
            } catch (UsageException e) {
                w.console.err("[sdlc] the LLD's tasks block: " + e.getMessage());
            }
        }
        Floor f = floor(w, key, scopes);
        w.console.out("Lowest lane for " + key + ": " + f.lane());
        f.reasons().forEach(r -> w.console.out("  - " + r));
        List<String> contracts = Catalog.load().contractFiles();
        if (f.lane().equals("patch")) {
            w.console.out(contracts.isEmpty() ? "  (no contract files known: add catalog-info.yaml with your APIs so a contract change is noticed)"
                    : "  - no task touches a contract file " + contracts + (lld == null ? " (no LLD yet: checked again at tasks create)" : ""));
        }
        w.console.out("A human may raise the lane in the LLD's # sdlc-tasks block (lane: ...). The tool refuses a lower one.");
        String recorded = Work.isKey(key) ? Work.str(Work.state(key).get("lane")) : "";
        String real = recorded.isBlank() ? f.lane() : recorded;
        Shadow sh = shadow(key, opt.get("base"), opt.get("mandate"), f, real, contracts);
        w.console.out("");
        sh.print(w.console::out);
        w.console.out("");
        w.console.out("Lane");
        w.console.out("  real: " + real + (recorded.isBlank() ? " (the lowest lane above)" : " (recorded by tasks create)") + ": the flow runs this lane");
        if (sh.light()) {
            w.console.out("  would be: light (shadow)");
        } else {
            w.console.out("  would be: " + real + " (shadow: not light, because)");
            sh.blocks().forEach(b -> w.console.out("    - " + b));
        }
        w.console.out("  The light lane is only counted until the 90-day gate: nothing in the flow reads it, and it changes no lane.");
        if (Work.isKey(key)) {
            Map<String, Object> state = Work.state(key);
            state.put(SHADOW_KEY, sh.record(real));
            Work.save(key, state);
            w.console.out("  Recorded as " + SHADOW_KEY + " in " + Ctx.rel(Work.storyDir(key).resolve("state.json")) + ".");
        }
        return 0;
    }

    // The key of the story's state that holds the shadow lane. Only classify writes it; gates, loops, the guard and the lanes above never read it.
    public static final String SHADOW_KEY = "shadowLane";
    public static final String LIGHT = "light";
    // A file of one of these classes never goes the light lane.
    public static final List<String> NOT_LIGHT = List.of("security path", "contract", "schema", "build", "CI", "dependencies");
    // Kinds of Integrity's findings: which class a finding puts its file in, and which say that a test may be weakened.
    private static final Map<String, String> CLASS_OF = Map.ofEntries(Map.entry("agent or review instructions changed", "security path"),
            Map.entry("database migration changed", "schema"), Map.entry("build configuration changed", "build"), Map.entry("build configuration may have changed", "build"),
            Map.entry("tests skipped by the build", "build"), Map.entry("test failures ignored by the build", "build"), Map.entry("pipeline changed", "CI"),
            Map.entry("dependency added", "dependencies"), Map.entry("dependency changed", "dependencies"), Map.entry("dependency removed", "dependencies"),
            Map.entry("lock file changed without its manifest", "dependencies"));
    private static final java.util.Set<String> WEAKENED = java.util.Set.of("test switched off", "test focused", "may switch a test off", "may focus a test",
            "test file deleted", "fewer assertions", "tests skipped by the build", "test failures ignored by the build", "coverage threshold lowered");

    public record FileFacts(String status, String path, int added, int removed, List<String> classes, boolean inScope) {}

    // What classify computed of the change; blocks: why the light lane is not allowed, empty when it is.
    public record Shadow(String base, List<FileFacts> files, List<String> weakened, String mandate, String components, List<String> blocks) {
        public boolean light() {
            return blocks.isEmpty();
        }

        void print(java.util.function.Consumer<String> out) {
            int added = files.stream().mapToInt(FileFacts::added).sum(), removed = files.stream().mapToInt(FileFacts::removed).sum();
            out.accept("Facts of the change against " + base + ": " + files.size() + " file" + (files.size() == 1 ? "" : "s") + ", +" + added + " -" + removed + " lines");
            for (FileFacts f : files) {
                out.accept("  " + f.status() + " " + f.path() + "  +" + f.added() + " -" + f.removed() + "  " + String.join(", ", f.classes())
                        + "  " + (mandate.startsWith("none") ? "no mandate" : f.inScope() ? "inside the mandate" : "OUTSIDE the mandate"));
            }
            out.accept("  mandate: " + mandate);
            out.accept("  components: " + components);
            out.accept("  tests weakened: " + (weakened.isEmpty() ? "none found" : weakened.size() + ""));
            weakened.forEach(x -> out.accept("    - " + x));
        }

        Map<String, Object> record(String real) {
            return Store.map("lane", light() ? LIGHT : real, "light", light(), "real", real, "why", new ArrayList<>(blocks), "files", files.size(),
                    "lines", files.stream().mapToInt(f -> f.added() + f.removed()).sum(), "base", base, "at", java.time.Instant.now().toString());
        }
    }

    // The light lane: the mandate is the plan (no separate design, no task list), one review round, and the person reviews the exceptions.
    // It is computed and reported only (owner's decision D3): the lane the flow runs stays real.
    public static Shadow shadow(String key, String base, String mandateId, Floor f, String real, List<String> contracts) {
        List<String> blocks = new ArrayList<>();
        Change change;
        try {
            change = Change.of(base);
        } catch (UsageException e) {
            blocks.add("the change cannot be read: " + e.getMessage());
            return new Shadow("nothing", List.of(), List.of(), "none", components(f), blocks);
        }
        String sha = change.base.length() > 7 ? change.base.substring(0, 7) : change.base;
        Mandate m = null;
        String mandate;
        try {
            m = mandateFor(key, mandateId);
            mandate = m.id() + " (" + Mandate.DIR + "/" + m.id() + ".json)";
        } catch (UsageException e) {
            mandate = "none: " + e.getMessage();
        }
        List<Finding> findings = Integrity.scan(change);
        Map<String, List<String>> added = change.addedLines(), removed = change.removedLines();
        List<FileFacts> files = new ArrayList<>();
        for (Change.File file : change.files) {
            String path = file.path();
            java.util.Set<String> kinds = new java.util.HashSet<>();
            for (Finding x : findings) if (x.path().equals(path)) kinds.add(x.kind());
            boolean in = m != null && (path.equals(Mandate.DIR + "/" + m.id() + ".json") || m.inScope(path));
            files.add(new FileFacts(file.status(), path, added.getOrDefault(path, List.of()).size(), removed.getOrDefault(path, List.of()).size(),
                    classes(path, contracts, kinds), in));
        }
        List<String> weakened = new ArrayList<>();
        for (Finding x : findings) if (WEAKENED.contains(x.kind())) weakened.add(x.kind() + ": " + x.path() + (x.detail().isBlank() ? "" : "  " + x.detail().strip()));

        if (change.isEmpty()) blocks.add("nothing has changed against " + change.baseName + " yet: the light lane is judged on the change");
        if (m == null) blocks.add("no mandate: in the light lane the mandate is the plan (" + mandate.substring("none: ".length()) + ")");
        if (rank(real) != rank("patch")) blocks.add("the real lane is " + real + ": only a patch may go the light lane");
        if (!components(f).startsWith("one")) blocks.add("the change may touch more than one component: " + components(f));
        for (FileFacts x : files) {
            List<String> not = x.classes().stream().filter(NOT_LIGHT::contains).toList();
            if (!not.isEmpty()) blocks.add(x.path() + " is " + String.join(", ", not));
        }
        if (m != null) for (FileFacts x : files) if (!x.inScope()) blocks.add(x.path() + " is outside the mandate's scope");
        weakened.forEach(x -> blocks.add("a test may be weakened: " + x));
        return new Shadow(change.baseName + " (" + sha + ")", files, weakened, mandate, components(f), blocks);
    }

    private static String components(Floor f) {
        if (f.solutionUnknown()) return "not known: a solution design could not be looked up";
        if (f.solution() != null) return f.solution().components.size() + ", from the solution design " + f.solutionDoc().title() + " that governs the story";
        return "one (no solution design governs the story)";
    }

    // Each class from a definition the kit already has: the guard's paths (protected, secret, ask, test, doc), the catalog's contract files,
    // and the kinds of Integrity's findings.
    static List<String> classes(String path, List<String> contracts, java.util.Set<String> kinds) {
        java.util.Set<String> of = new java.util.HashSet<>();
        for (String k : kinds) if (CLASS_OF.containsKey(k)) of.add(CLASS_OF.get(k));
        if (Glob.any(Ctx.cfg.list("paths.protected"), path) || Glob.any(Ctx.cfg.list("paths.secret"), path)) of.add("security path");
        if (contracts.contains(path)) of.add("contract");
        if (Glob.any(Ctx.cfg.list("paths.ask"), path) && !of.contains("schema")) of.add("build");
        if (Integrity.testFile(path, Ctx.cfg.list("paths.test"))) of.add("test");
        if (Glob.any(Ctx.cfg.list("paths.doc"), path)) of.add("doc");
        List<String> out = new ArrayList<>();
        for (String c : List.of("security path", "contract", "schema", "build", "CI", "dependencies", "test", "doc")) if (of.contains(c)) out.add(c);
        if (out.isEmpty()) out.add("code");
        return out;
    }

    // --mandate <id>, or else the one mandate in docs/mandates whose feature.key is the story.
    static Mandate mandateFor(String key, String id) {
        if (id != null && !id.isBlank() && !id.equals("true")) return Mandate.load(Ctx.root, id);
        java.nio.file.Path dir = Ctx.root.resolve(Mandate.DIR);
        List<Mandate> found = new ArrayList<>();
        if (java.nio.file.Files.isDirectory(dir)) {
            try (java.util.stream.Stream<java.nio.file.Path> s = java.nio.file.Files.list(dir)) {
                for (java.nio.file.Path p : s.sorted().toList()) {
                    String name = String.valueOf(p.getFileName());
                    if (!name.endsWith(".json")) continue;
                    try {
                        Mandate m = Mandate.load(Ctx.root, name.substring(0, name.length() - ".json".length()));
                        if (key.equals(m.featureKey())) found.add(m);
                    } catch (UsageException e) {
                        // a mandate that is not valid names no story
                    }
                }
            } catch (java.io.IOException e) {
                throw new UsageException("cannot list " + Mandate.DIR + ": " + e.getMessage());
            }
        }
        if (found.size() == 1) return found.get(0);
        if (found.isEmpty()) throw new UsageException("no valid mandate in " + Mandate.DIR + " has feature.key " + key + "; give --mandate <id>");
        throw new UsageException(found.size() + " mandates have feature.key " + key + "; give --mandate <id>");
    }

    static String staleSlice(Workflow w, String story) {
        String had = Work.str(Store.read(allowanceFile(story)).get("solutionSlice"));
        Docs.Doc d = w.docs.solution(story);
        if (d == null || had.isBlank()) return null;
        Solution s = Solution.parseStorage(w.wiki.page(d.id()).storage());
        String self = Catalog.selfName();
        if (!s.components.containsKey(self)) return "The solution design no longer includes this repository's component '" + self + "'. Stop and ask the architect.";
        String now = s.sliceHash(self);
        return now.equals(had) ? null : "The solution design changed this component's slice (" + had + " -> " + now + ") since the tasks were created. Update the LLD from the new slice "
                + "(java .agent/Sdlc.java docs pull " + story + "), get it approved, and run: java .agent/Sdlc.java tasks create " + story;
    }

    public static java.nio.file.Path allowanceFile(String story) {
        return Ctx.root.resolve("docs/agent/contracts").resolve(story + ".json");
    }

    static Map<String, Object> allowance(String story, String lane, Floor f) {
        Catalog c = Catalog.load();
        Map<String, Object> apis = new java.util.LinkedHashMap<>();
        Catalog.Component self = c.self();
        if (self != null && !lane.equals("patch")) {
            for (String api : self.providesApis()) {
                Catalog.Api a = c.apis.get(api);
                if (a == null || a.definition().isBlank()) continue;
                if (lane.equals("component")) {
                    apis.put(api, Store.map("file", a.definition(), "add", List.of("*"), "remove", List.of(), "breaking", false));
                } else if (f.solution() != null) {
                    if (f.solution().allowedAdds(api).isEmpty() && f.solution().allowedRemoves(api).isEmpty()) continue;
                    apis.put(api, Store.map("file", a.definition(), "add", new ArrayList<>(f.solution().allowedAdds(api)),
                            "remove", new ArrayList<>(f.solution().allowedRemoves(api)), "breaking", f.solution().breakingAllowed(api)));
                }
            }
        }
        Map<String, Object> out = Store.map("story", story, "lane", lane, "operations", Contracts.EXACT, "apis", apis);
        if (f.solution() != null && self != null && f.solution().components.containsKey(self.name())) out.put("solutionSlice", f.solution().sliceHash(self.name()));
        return out;
    }
}
