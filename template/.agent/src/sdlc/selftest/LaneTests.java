package sdlc.selftest;

import static sdlc.selftest.Asserts.check;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import sdlc.core.Config;
import sdlc.core.Ctx;
import sdlc.core.Trusted;
import sdlc.core.Work;
import sdlc.util.Json;
import sdlc.util.Markdown;
import sdlc.util.Proc;
import sdlc.workflow.Lanes;
import sdlc.workflow.Workflow;

// The light lane of classify (plan chunk 5.8): the facts of the change, the lane they allow, and the owner's decision D3 that the light lane
// is only reported: the real lane, the story's lane and every reader of the flow stay as they are.
final class LaneTests {
    private LaneTests() {}

    private static final String CONFIG = "stack: java-maven\nproject:\n  name: payments-service\n  team: pay\njira:\n  projectKeys: [PROJ]\n"
            + "confluence:\n  publish:\n    lld: {space: DEV}\n    solution: {space: ARCH, title: \"{key} - Solution design\"}\n";

    private static final String CATALOG = """
            apiVersion: backstage.io/v1alpha1
            kind: Component
            metadata:
              name: payments-service
            spec:
              owner: group:team-payments
              providesApis: [payments-api]
            ---
            apiVersion: backstage.io/v1alpha1
            kind: API
            metadata:
              name: payments-api
            spec:
              type: openapi
              definition:
                $text: ./api/openapi.yaml
            """;

    private static final String FIX = """
            {
              "mandate": "v0",
              "id": "fix",
              "intent": "The fix is applied",
              "scope": { "paths": ["src/**", "api/**", "pom.xml", "package.json", ".gitlab-ci.yml", ".githooks/**", "docs/**"] },
              "oracle": { "scenarios": ["src/test/java/demo/FixTest.java"] },
              "feature": { "key": "PROJ-70" }
            }
            """;

    private static final String NARROW = """
            {
              "mandate": "v0",
              "id": "narrow",
              "intent": "Only the code changes",
              "scope": { "paths": ["src/main/java/**", "src/test/java/**"] },
              "oracle": { "scenarios": ["src/test/java/demo/FixTest.java"] }
            }
            """;

    private static final String TEST = "import org.junit.jupiter.api.Test;\n\nclass FixTest {\n    @Test\n    void one() {\n        assert new Fix().v() == 1;\n    }\n}\n";

    static void run(Path kit) throws IOException {
        Path savedRoot = Ctx.root;
        Config savedCfg = Ctx.cfg;
        Path repo = Files.createTempDirectory("sdlc-lanes").toRealPath();
        try {
            Trusted.env = name -> null;
            cases(repo);
        } finally {
            Trusted.env = System::getenv;
            Ctx.root = savedRoot;
            Ctx.cfg = savedCfg;
            try (Stream<Path> s = Files.walk(repo)) {
                for (Path p : s.sorted(Comparator.reverseOrder()).toList()) {
                    p.toFile().setWritable(true);
                    Files.deleteIfExists(p);
                }
            }
        }
        readers(kit);
    }

    private static Fakes.Recorder said;
    private static Workflow w;
    private static Fakes.Wiki wiki;

    private static void cases(Path repo) throws IOException {
        write(repo, ".gitignore", ".sdlc/\n");
        write(repo, ".agent/sdlc.yml", CONFIG);
        write(repo, "catalog-info.yaml", CATALOG);
        write(repo, "api/openapi.yaml", "openapi: 3.0.3\npaths: {}\n");
        write(repo, "pom.xml", "<project>\n  <dependencies>\n    <dependency><groupId>g</groupId><artifactId>a</artifactId><version>1</version></dependency>\n  </dependencies>\n</project>\n");
        write(repo, "package.json", "{\n  \"name\": \"web\",\n  \"dependencies\": {\n    \"left-pad\": \"1.0.0\"\n  }\n}\n");
        write(repo, "src/main/java/demo/Fix.java", "class Fix {\n    int v() {\n        return 0;\n    }\n}\n");
        write(repo, "src/test/java/demo/FixTest.java", TEST);
        write(repo, "src/main/resources/db/migration/V1__init.sql", "create table t (id int);\n");
        write(repo, "docs/notes.md", "# Notes\n");
        write(repo, ".gitlab-ci.yml", "test:\n  script: mvn verify\n");
        write(repo, "docs/mandates/fix.json", FIX);
        write(repo, "docs/mandates/narrow.json", NARROW);
        git(repo, "init", "-q", "-b", "main");
        commit(repo, "base");
        Ctx.init(repo);
        wiki = new Fakes.Wiki();
        said = new Fakes.Recorder();
        w = new Workflow(new Fakes.Tracker(), wiki, said);

        String out = classify(repo, "PROJ-70");
        check("lanes shadow: nothing changed yet is no light lane, the facts say so", out.contains("Facts of the change against main") && out.contains(": 0 files, +0 -0 lines")
                && out.contains("would be: patch (shadow: not light, because)") && out.contains("nothing has changed against main yet"));
        real("nothing changed", out, "PROJ-70", "patch");

        light(repo);
        out = classify(repo, "PROJ-70");
        check("lanes shadow: a small change inside the mandate would be light", out.contains("would be: light (shadow)") && !out.contains("not light"));
        check("lanes shadow: classify prints each file, its lines, its path class and the mandate's scope",
                out.contains("M src/main/java/demo/Fix.java  +1 -1  code  inside the mandate")
                        && out.contains("M src/test/java/demo/FixTest.java  +5 -0  test  inside the mandate")
                        && out.contains("M docs/notes.md  +2 -0  doc  inside the mandate")
                        && out.contains(": 3 files, +8 -1 lines"));
        check("lanes shadow: classify names the mandate it found by the story key, the components and the weakened tests",
                out.contains("mandate: fix (docs/mandates/fix.json)") && out.contains("components: one (no solution design governs the story)")
                        && out.contains("tests weakened: none found"));
        Map<String, Object> shadow = Json.obj(Work.state("PROJ-70").get(Lanes.SHADOW_KEY));
        check("lanes shadow: the story's state records the shadow lane, so it can be counted", "light".equals(shadow.get("lane")) && Boolean.TRUE.equals(shadow.get("light"))
                && "patch".equals(shadow.get("real")) && Json.list(shadow.get("why")).isEmpty() && ((Number) shadow.get("files")).intValue() == 3);
        real("light", out, "PROJ-70", "patch");

        notLight(repo, "security path", ".githooks/pre-commit is security path", r -> write(r, ".githooks/pre-commit", "#!/bin/sh\nexit 0\n"));
        notLight(repo, "contract", "api/openapi.yaml is contract", r -> write(r, "api/openapi.yaml", "openapi: 3.0.3\npaths:\n  /refunds: {}\n"));
        notLight(repo, "schema", "src/main/resources/db/migration/V2__refunds.sql is schema", r -> write(r, "src/main/resources/db/migration/V2__refunds.sql", "alter table t add x int;\n"));
        notLight(repo, "build", "pom.xml is build", r -> write(r, "pom.xml", Files.readString(r.resolve("pom.xml")).replace("<project>\n", "<project>\n  <properties><x>1</x></properties>\n")));
        notLight(repo, "CI", ".gitlab-ci.yml is CI", r -> write(r, ".gitlab-ci.yml", "test:\n  script: mvn -q verify\n"));
        notLight(repo, "dependencies", "package.json is dependencies", r -> write(r, "package.json", Files.readString(r.resolve("package.json")).replace("\"1.0.0\"\n", "\"1.0.0\",\n    \"is-odd\": \"3.0.1\"\n")));

        reset(repo);
        light(repo);
        wiki.publish("ARCH", "", "PROJ-71 - Solution design", Markdown.toStorage(MultiRepoTests.SOLUTION_MD).storage());
        out = classify(repo, "PROJ-71", "--mandate", "fix");
        check("lanes shadow: a story under a solution design of two components is not light", out.contains("would be: cross-component (shadow: not light, because)")
                && out.contains("the change may touch more than one component: 2, from the solution design PROJ-71 - Solution design") && out.contains("mandate: fix (docs/mandates/fix.json)"));
        check("lanes shadow: the record says why it was not light", Json.list(Json.obj(Work.state("PROJ-71").get(Lanes.SHADOW_KEY)).get("why")).stream()
                .anyMatch(x -> String.valueOf(x).contains("more than one component")));
        real("two components", out, "PROJ-71", "cross-component");

        reset(repo);
        light(repo);
        out = classify(repo, "PROJ-70", "--mandate", "narrow");
        check("lanes shadow: a file outside the mandate's scope is not light", out.contains("would be: patch (shadow: not light, because)")
                && out.contains("docs/notes.md is outside the mandate's scope") && out.contains("M docs/notes.md  +2 -0  doc  OUTSIDE the mandate")
                && out.contains("M src/main/java/demo/Fix.java  +1 -1  code  inside the mandate") && !out.contains("Fix.java is outside"));
        real("outside the scope", out, "PROJ-70", "patch");

        reset(repo);
        write(repo, "src/main/java/demo/Fix.java", "class Fix {\n    int v() {\n        return 1;\n    }\n}\n");
        write(repo, "src/test/java/demo/FixTest.java", TEST.replace("    @Test\n", "    @org.junit.jupiter.api.Disabled\n    @Test\n"));
        out = classify(repo, "PROJ-70");
        check("lanes shadow: a test switched off is a weakened test, found by Integrity, and not light", out.contains("tests weakened: 1")
                && out.contains("a test may be weakened: test switched off: src/test/java/demo/FixTest.java") && out.contains("not light"));
        real("weakened test", out, "PROJ-70", "patch");

        reset(repo);
        light(repo);
        out = classify(repo, "PROJ-72");
        check("lanes shadow: without a mandate there is no plan, so no light lane", out.contains("mandate: none: no valid mandate in docs/mandates has feature.key PROJ-72")
                && out.contains("no mandate: in the light lane the mandate is the plan") && out.contains("  M src/main/java/demo/Fix.java  +1 -1  code  no mandate"));
        real("no mandate", out, "PROJ-72", "patch");

        Map<String, Object> st = Work.state("PROJ-70");
        st.put("lane", "patch");
        Work.save("PROJ-70", st);
        out = classify(repo, "PROJ-70");
        Map<String, Object> after = Work.state("PROJ-70");
        check("lanes shadow: a story whose lane tasks create recorded keeps it when the change would be light", out.contains("real: patch (recorded by tasks create)")
                && out.contains("would be: light (shadow)") && "patch".equals(after.get("lane")) && "light".equals(Json.obj(after.get(Lanes.SHADOW_KEY)).get("lane")));
        st = Work.state("PROJ-70");
        st.put("lane", "component");
        Work.save("PROJ-70", st);
        out = classify(repo, "PROJ-70");
        check("lanes shadow: a lane a person raised is not lowered to light, and stays raised", out.contains("real: component (recorded by tasks create)")
                && out.contains("the real lane is component: only a patch may go the light lane") && "component".equals(Work.state("PROJ-70").get("lane"))
                && !Files.exists(Lanes.allowanceFile("PROJ-70")));
    }

    private interface Edit {
        void on(Path repo) throws IOException;
    }

    private static void notLight(Path repo, String cls, String block, Edit edit) throws IOException {
        reset(repo);
        light(repo);
        edit.on(repo);
        String out = classify(repo, "PROJ-70");
        check("lanes shadow: a change with a " + cls + " file is not light", out.contains("would be: patch (shadow: not light, because)") && out.contains("    - " + block)
                && !out.contains("would be: light"));
        real(cls, out, "PROJ-70", "patch");
    }

    // The real lane is what it was before the light lane existed: the lowest lane of the facts, never light; the story's lane and its
    // contract allowance are not written.
    private static void real(String name, String out, String key, String floor) {
        Map<String, Object> state = Work.state(key);
        check("lanes shadow: " + name + ": the real lane stays " + floor, out.contains("Lowest lane for " + key + ": " + floor + "\n")
                && out.contains("  real: " + floor + " (the lowest lane above)") && !out.contains("real: light") && state.get("lane") == null
                && !Files.exists(Lanes.allowanceFile(key)));
    }

    private static void light(Path repo) throws IOException {
        write(repo, "src/main/java/demo/Fix.java", "class Fix {\n    int v() {\n        return 1;\n    }\n}\n");
        write(repo, "src/test/java/demo/FixTest.java", TEST.replace("}\n}\n", "}\n\n    @Test\n    void two() {\n        assert new Fix().v() > 0;\n    }\n}\n"));
        write(repo, "docs/notes.md", "# Notes\n\nv is 1.\n");
    }

    private static void reset(Path repo) {
        git(repo, "checkout", "-q", "--", ".");
        git(repo, "clean", "-q", "-f", "-d");
    }

    private static String classify(Path repo, String key, String... opts) {
        said.out.clear();
        Map<String, String> opt = new java.util.LinkedHashMap<>();
        for (int i = 0; i + 1 < opts.length; i += 2) opt.put(opts[i].substring(2), opts[i + 1]);
        int code = Lanes.classify(w, key, opt);
        return code + "\n" + String.join("\n", said.out) + "\n";
    }

    // Nothing in gates, loops, the guard or the lanes of the flow reads the shadow lane: only Lanes.classify writes it.
    private static void readers(Path kit) throws IOException {
        Path src = kit.resolve(".agent/src/sdlc");
        if (!Files.isDirectory(src)) return;
        List<String> readers;
        try (Stream<Path> s = Files.walk(src)) {
            readers = s.filter(p -> p.toString().endsWith(".java") && !p.startsWith(src.resolve("selftest")) && !p.equals(src.resolve("workflow/Lanes.java"))).filter(p -> {
                try {
                    String t = Files.readString(p);
                    return t.contains("shadowLane") || t.contains("SHADOW_KEY") || t.contains("Lanes.LIGHT") || t.contains("Lanes.Shadow") || t.contains("Lanes.shadow(");
                } catch (IOException e) {
                    return true;
                }
            }).map(p -> String.valueOf(src.relativize(p))).toList();
        }
        check("lanes shadow: no source but Lanes.classify touches the shadow lane (gates, loops and the guard do not read it) " + readers, readers.isEmpty());
        String lanes = Files.readString(src.resolve("workflow/Lanes.java"));
        int at = lanes.indexOf("static Floor floor("), end = lanes.indexOf("public static int classify(Workflow w, String key)");
        String flow = at < 0 || end < 0 ? "" : lanes.substring(at, end) + lanes.substring(lanes.indexOf("static String staleSlice("));
        check("lanes shadow: the real lanes of Lanes (floor, problems, allowance) do not read the shadow lane", !flow.isEmpty() && !flow.contains("shadow") && !flow.contains("SHADOW")
                && !flow.contains("LIGHT") && !flow.contains("light"));
    }

    private static void write(Path repo, String rel, String text) throws IOException {
        Path f = repo.resolve(rel);
        sdlc.util.Fs.makeParent(f);
        Files.writeString(f, text);
    }

    private static void commit(Path repo, String subject) {
        git(repo, "add", "-A");
        git(repo, "-c", "user.name=selftest", "-c", "user.email=selftest@example.com", "-c", "commit.gpgsign=false", "-c", "core.hooksPath=/dev/null", "commit", "-q", "-m", subject);
    }

    private static void git(Path repo, String... args) {
        String[] cmd = new String[args.length + 1];
        cmd[0] = "git";
        System.arraycopy(args, 0, cmd, 1, args.length);
        Proc p = Proc.run(repo, cmd);
        if (!p.ok()) throw new IllegalStateException("git " + String.join(" ", args) + ": " + p.err());
    }
}
