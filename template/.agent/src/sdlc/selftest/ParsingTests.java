package sdlc.selftest;

import static sdlc.selftest.Asserts.check;

import java.util.List;

import sdlc.cli.Setup;
import sdlc.core.Config;
import sdlc.util.Glob;
import sdlc.util.Json;
import sdlc.util.Yaml;

final class ParsingTests {
    private ParsingTests() {}

    static void run() {
        Object y = Yaml.parse("""
                a: 1   # comment
                b:
                  - x
                  - "y # not a comment"
                c: [p, 'q r', {k: v}]
                d:
                  - id: T1
                    scope: [src/a/**]
                    acceptance:
                      - Given x, when y, then z
                  - id: T2
                e: |
                  line one
                  line two
                url: https://x.example.com/wiki
                """);
        check("yaml scalars", "1".equals(Json.at(y, "a")) && "https://x.example.com/wiki".equals(Json.at(y, "url")));
        check("yaml list + quoted #", Json.list(Json.at(y, "b")).equals(List.of("x", "y # not a comment")));
        check("yaml flow", Json.list(Json.at(y, "c")).size() == 3 && "v".equals(Json.at(Json.list(Json.at(y, "c")).get(2), "k")));
        check("yaml list of maps", Json.list(Json.at(y, "d")).size() == 2 && "Given x, when y, then z".equals(Json.list(Json.at(Json.list(Json.at(y, "d")).get(0), "acceptance")).get(0)));
        check("yaml block scalar", "line one\nline two\n".equals(Json.at(y, "e")));
        Config c = Config.parse("stack: node\npaths:\n  protected+: [docs/legal/**]\nloops:\n  review: {min: 1, max: 3}\n");
        check("config preset node", c.verifyCommand().contains("npm test"));
        check("config append list", c.list("paths.protected").contains("docs/legal/**") && c.list("paths.protected").contains(".agent/**"));
        check("config flow override", c.num("loops.review.max", 0) == 3 && c.num("loops.ci.max", 0) == 3);
        Config plain = Config.parse("stack: js\n");
        Config local = Config.parseLayers("stack: node\npaths:\n  main+: [internal/**]\n", "build:\n  verify: local-command\n");
        Config fresh = Config.parse("stack: node\n");
        check("config: an alias and a later load of the same preset stay independent of both layers",
                local.list("paths.main").contains("internal/**") && local.str("build.verify").equals("local-command")
                && !plain.list("paths.main").contains("internal/**") && fresh.list("paths.main").equals(plain.list("paths.main"))
                && fresh.str("build.verify").equals(plain.str("build.verify")) && !fresh.str("build.verify").equals("local-command")
                && !fresh.list("paths.protected").contains("docs/legal/**"));
        Config over = Config.parseLayers("loops:\n  review: {min: 2}\npaths:\n  code+: [org/**]\n",
                "loops:\n  review: {max: 7}\npaths:\n  code+: [local/**]\n");
        List<String> code = over.list("paths.code");
        check("config: nested values and list extensions in both layers stay local",
                over.num("loops.review.min", 0) == 2 && over.num("loops.review.max", 0) == 7
                && code.subList(code.size() - 2, code.size()).equals(List.of("org/**", "local/**"))
                && !Config.parse("").list("paths.code").contains("org/**") && Config.parse("").num("loops.review.max", 0) != 7);
        check("glob braces", Glob.any(List.of("**/*.{test,spec}.{ts,tsx}"), "src/a/b.spec.tsx") && !Glob.any(List.of("**/*.{test,spec}.ts"), "src/a/b.ts"));
        check("glob folder", Glob.any(List.of(".agent/**"), ".agent") && Glob.any(List.of("**/pom.xml"), "pom.xml"));
        var matches = Glob.matching(List.of(".agent/**", "**/*.{test,spec}.{ts,tsx}"));
        check("glob: a scan resets each matcher on every path", matches.test("src/a.spec.ts") && matches.test("./.agent/bin")
                && !matches.test("src/a.ts") && matches.test("src\\a.test.tsx"));
        check("glob: a rule past a match is not evaluated", Glob.matching(List.of("src/**", "{")).test("src/App.java"));
        var suffix = Glob.matching(List.of("**/*.env"));
        check("a matching suffix may be on a directory or a file, and must end the component",
                suffix.test("café/.env") && suffix.test("a\nb.env/child") && suffix.test("x\\dev.env\\y") && !suffix.test("a.env.old/child"));
        List<String> choices = List.of("**/team/{one,two}/config", "file?.{txt,md}", "{top,lib}/**");
        var pick = Glob.matching(choices);
        check("a glob's optional directory and alternatives need no literal from the other branch",
                List.of("team/two/config", "./x/team/one/config", "file2.md", "lib", "top/readme").stream().allMatch(p -> pick.test(p) && Glob.any(choices, p))
                && !pick.test("x/team/three/config") && !pick.test("src/file2.md"));
        check("json roundtrip", Json.write(Json.parse("{\"a\":[1,\"x\\n\",true,null]}")).equals("{\"a\":[1,\"x\\n\",true,null]}"));
        String compact = "{\"café\":[{},[],\"x\\\"y\\\\z\\u0001\",null,3.5]}";
        String pretty = "{\n  \"café\": [\n    {},\n    [],\n    \"x\\\"y\\\\z\\u0001\",\n    null,\n    3.5\n  ]\n}";
        check("json: both layouts preserve escapes, Unicode, field order and empty containers",
                Json.pretty(Json.parseStrict(compact)).equals(pretty) && Json.write(Json.parse(pretty)).equals(compact));
        String nested = "[{\"x\":".repeat(100) + "true" + "}]".repeat(100);
        boolean refused = false;
        try {
            Json.parseStrict("[" + nested + "]");
        } catch (IllegalArgumentException e) {
            refused = e.getMessage().contains("nested deeper than 200");
        }
        check("json: arrays and objects share the 200-level depth limit", refused && Json.write(Json.parseStrict(nested)).equals(nested));
        check("setModel adds", Setup.setModel("---\nname: x\ndescription: d\ntools: []\n---\nbody", "GPT-5 (copilot)").contains("description: d\nmodel: 'GPT-5 (copilot)'\ntools"));
        check("setModel removes", !Setup.setModel("---\nname: x\nmodel: 'a'\n---\nbody", "").contains("model:"));
    }
}
