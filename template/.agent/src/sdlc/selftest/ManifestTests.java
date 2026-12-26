package sdlc.selftest;

import static sdlc.selftest.Asserts.check;
import static sdlc.selftest.TestRepo.commit;
import static sdlc.selftest.TestRepo.git;
import static sdlc.selftest.TestRepo.write;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import sdlc.cli.Hooks;
import sdlc.core.Ctx;
import sdlc.guard.Decision;
import sdlc.workflow.Checks;

// An edit of package.json is judged by what it changes: a version or a text needs no question, everything that can run or install
// something asks as before, and so does every edit whose result the guard cannot be certain of.
final class ManifestTests {
    private ManifestTests() {}

    private static final String PACKAGE = """
            {
              "name": "harbour",
              "version": "0.9.1",
              "description": "Berths and moorings",
              "keywords": [
                "boats"
              ],
              "license": "MIT",
              "type": "module",
              "main": "src/index.js",
              "exports": {
                "import": "./src/index.js",
                "default": "./src/old.cjs"
              },
              "scripts": {
                "test": "node --test"
              },
              "dependencies": {
                "ms": "2.1.3"
              }
            }
            """;
    private static final String LOCK = """
            {
              "name": "harbour",
              "version": "0.9.1",
              "lockfileVersion": 3,
              "packages": {
                "": {
                  "name": "harbour",
                  "version": "0.9.1",
                  "dependencies": {
                    "ms": "2.1.3"
                  }
                },
                "node_modules/ms": {
                  "version": "2.1.3",
                  "resolved": "https://registry.npmjs.org/ms/-/ms-2.1.3.tgz",
                  "integrity": "sha512-abc"
                }
              }
            }
            """;

    static void run() throws IOException {
        TestRepo.run(repos -> {
            Path repo = repos.temp("sdlc-manifest");
            write(repo, ".agent/sdlc.yml", "stack: node\nworkflow:\n  enabled: false\npaths:\n  ask+: [\"ledger/**\"]\n");
            for (String f : List.of("package.json", "berth/package.json", "ledger/package.json")) write(repo, f, PACKAGE);
            write(repo, "package-lock.json", LOCK);
            git(repo, "init", "-q", "-b", "develop");
            commit(repo, "chore: start");
            git(repo, "switch", "-q", "-c", "next-version");
            Ctx.init(repo);
            harmless(repo);
            asked(repo);
            unsure(repo);
            patches(repo);
            around(repo);
            ownLines(repo);
        });
    }

    private static void harmless(Path repo) throws IOException {
        for (String[] c : new String[][] {
                {"the version", "\"0.9.1\"", "\"0.10.0\""}, {"a version before a release", "\"0.9.1\"", "\"1.0.0-rc.1+build.7\""},
                {"the description", "Berths and moorings", "Berths, moorings and tides"}, {"the description taken out", "  \"description\": \"Berths and moorings\",\n", ""},
                {"a keyword more", "\"boats\"", "\"boats\",\n    \"tides\""}, {"the license", "\"MIT\"", "\"Apache-2.0\""},
                {"an author, people and addresses to write to", "  \"license\"", "  \"author\": {\n    \"name\": \"Ada\"\n  },\n  \"contributors\": [],\n  \"bugs\": \"https://example.com/b\",\n  \"funding\": \"https://example.com/f\",\n  \"license\""},
                {"the version and the description at once", "\"0.9.1\",\n  \"description\": \"Berths", "\"0.9.2\",\n  \"description\": \"All berths"}}) {
            expect(repo, "package.json", PACKAGE.replace(c[1], c[2]), true, c[0]);
        }
        expect(repo, "package.json", PACKAGE.replace("0.9.1", "0.9.2").replace("  ", "\t"), true, "the version, with other blanks between the fields");
        expect(repo, "package.json", PACKAGE.replace("Berths and moorings", "Berths\u2028and\u00a0\u2003 \\\"moorings\\\\"), true, "such signs inside a text");
        expect(repo, "berth/package.json", PACKAGE.replace("moorings", "buoys"), true, "the description of a package below the root");
        expect(repo, "package-lock.json", LOCK.replace("0.9.1", "0.10.0"), true, "the project's version in both places of the lock file");
        write(repo, "package.json", PACKAGE.replace("\n", "\r\n"));
        expect(repo, "package.json", PACKAGE.replace("0.9.1", "0.9.2"), true, "the version of a file with Windows line ends");
        write(repo, "package.json", PACKAGE);
        String version = "  \"version\": \"0.9.1\",\n";
        check("manifest: one line of the version needs no question, also with every place of it replaced",
                edit(repo, "Edit", "package.json", version, version.replace("0.9.1", "0.9.2")).kind() == Decision.Kind.ALLOW
                        && allowed(repo, "Edit", Map.of("file_path", repo + "/package-lock.json", "old_string", "0.9.1", "new_string", "0.9.2", "replace_all", true)));
    }

    private static void asked(Path repo) throws IOException {
        String next = PACKAGE.replace("0.9.1", "0.9.2"), scripts = "  \"scripts\"";
        Map<String, String> cases = new LinkedHashMap<>();
        cases.put("a script changed", PACKAGE.replace("node --test", "node --test || true"));
        cases.put("the version and a script changed", next.replace("node --test", "node x.js"));
        cases.put("a script that runs at every install", next.replace("\"test\":", "\"prepare\": \"node x.js\",\n    \"test\":"));
        cases.put("the scripts taken out", PACKAGE.replace("  \"scripts\": {\n    \"test\": \"node --test\"\n  },\n", ""));
        cases.put("another version of a dependency", PACKAGE.replace("2.1.3", "2.1.2"));
        cases.put("the main file", PACKAGE.replace("\"src/index.js\"", "\"src/x.js\""));
        cases.put("the order of the exports", PACKAGE.replace("    \"import\": \"./src/index.js\",\n    \"default\": \"./src/old.cjs\"", "    \"default\": \"./src/old.cjs\",\n    \"import\": \"./src/index.js\""));
        cases.put("the type", PACKAGE.replace("\"type\": \"module\"", "\"type\": \"commonjs\""));
        cases.put("the name", PACKAGE.replace("harbour", "harbor"));
        for (String field : List.of("\"devDependencies\": {\"x\": \"1.0.0\"}", "\"peerDependencies\": {\"x\": \"1.0.0\"}", "\"optionalDependencies\": {\"x\": \"1.0.0\"}", "\"bundleDependencies\": [\"x\"]",
                "\"overrides\": {\"ms\": \"1.0.0\"}", "\"resolutions\": {\"ms\": \"1.0.0\"}", "\"pnpm\": {\"overrides\": {}}", "\"engines\": {\"node\": \">=1\"}", "\"packageManager\": \"npm@9.0.0\"",
                "\"bin\": \"x.js\"", "\"browser\": \"x.js\"", "\"imports\": {\"#x\": \"./x.js\"}", "\"workspaces\": [\"berth\"]", "\"files\": [\".env\"]", "\"private\": true", "\"config\": {\"x\": \"1\"}",
                "\"publishConfig\": {\"registry\": \"https://example.com\"}", "\"homepage\": \"https://example.com\"", "\"repository\": \"a/b\"", "\"gypfile\": true", "\"jest\": {}", "\"Version\": \"1.0.0\"",
                "\"notKnown\": 1", "\"\\u0073cripts\": {\"test\": \"true\"}")) {
            cases.put("the field " + field, next.replace(scripts, "  " + field + ",\n" + scripts));
        }
        cases.put("a second version field", next.replace(scripts, "  \"version\": \"1.0.0\",\n" + scripts));
        cases.put("a version with words of a shell", PACKAGE.replace("0.9.1", "0.9.1; id"));
        cases.put("a version that is no version", PACKAGE.replace("0.9.1", "latest"));
        cases.put("a version that is a number", PACKAGE.replace("\"0.9.1\"", "2"));
        cases.put("no version any more", PACKAGE.replace("  \"version\": \"0.9.1\",\n", ""));
        cases.put("text that is no JSON", next.replace("\"license\"", "license"));
        cases.put("a comment in the file", next.replace("  \"license\"", "  // free\n  \"license\""));
        for (String blank : List.of("\f", "\u2028", "\u2003", "\u001c", "\u000b")) {
            cases.put("a sign between two fields that npm takes for no blank: " + (int) blank.charAt(0), next.replace("  \"license\"", blank + "  \"license\""));
        }
        cases.put("an empty file", "\n");
        cases.put("a list", "[]\n");
        for (Map.Entry<String, String> c : cases.entrySet()) {
            check("manifest: the case is another text: " + c.getKey(), !c.getValue().equals(PACKAGE));
            expect(repo, "package.json", c.getValue(), false, c.getKey());
        }
        expect(repo, "berth/package.json", next, false, "the version of a package below the root, by which npm picks the folder or the registry");
        expect(repo, "ledger/package.json", PACKAGE.replace("moorings", "buoys"), false, "a file that a line of the team's own names");
        for (String[] c : new String[][] {{"a dependency's version", "\"version\": \"2.1.3\"", "\"version\": \"2.1.2\""}, {"where a package comes from", "registry.npmjs.org", "example.com"},
                {"a package's hash", "sha512-abc", "sha512-abd"}, {"the lock file's format", "\"lockfileVersion\": 3", "\"lockfileVersion\": 1"}, {"the name", "\"harbour\"", "\"harbor\""},
                {"a dependency the project names", "\"ms\": \"2.1.3\"", "\"ms\": \"2.1.2\""}, {"a script that runs at the install", "\"integrity\"", "\"hasInstallScript\": true,\n      \"integrity\""},
                {"a version that is no version", "0.9.1", "x y"}}) {
            expect(repo, "package-lock.json", LOCK.replace("0.9.1", "0.9.2").replace("0.9.2".equals(c[1]) ? "" : c[1].replace("0.9.1", "0.9.2"), c[2]), false, "in the lock file, " + c[0]);
        }
    }

    // The result of these calls is not certain, whatever the text says.
    private static void unsure(Path repo) throws IOException {
        String file = repo + "/package.json", next = PACKAGE.replace("0.9.1", "0.9.2");
        Map<String, Map<String, Object>> calls = new LinkedHashMap<>();
        calls.put("a text that is not in the file", Map.of("file_path", file, "old_string", "0.9.0", "new_string", "0.9.2"));
        calls.put("a text that is there twice", Map.of("file_path", file, "old_string", "\"./src/", "new_string", "\"./src/"));
        calls.put("no text to replace", Map.of("file_path", file, "old_string", "", "new_string", next));
        calls.put("a blank at a line's end, which the tool takes away", Map.of("file_path", file, "old_string", "Berths and", "new_string", "Berths and "));
        calls.put("an argument the guard does not know", Map.of("file_path", file, "old_string", "0.9.1", "new_string", "0.9.2", "mode", "regex"));
        calls.put("a list of edits", Map.of("file_path", file, "edits", List.of(Map.of("old_string", "0.9.1", "new_string", "0.9.2"))));
        calls.put("two names for the file", Map.of("file_path", file, "path", file, "old_string", "0.9.1", "new_string", "0.9.2"));
        calls.put("the whole text and a part", Map.of("file_path", file, "content", next, "old_string", "0.9.1", "new_string", "0.9.2"));
        calls.put("no text at all", Map.of("file_path", file));
        calls.forEach((what, args) -> check("manifest: asks, as the result is not certain: " + what, asks(Hooks.decide("Edit", args, repo))));
        check("manifest: asks, as the result is not certain: a tool the guard does not know", asks(Hooks.decide("insert_edit_into_file", Map.of("filePath", file, "content", next), repo)));
        check("manifest: a short name is read from the root only", allowed(repo, "Write", Map.of("file_path", "package.json", "content", next))
                && asks(Hooks.decide("Write", Map.of("file_path", "../package.json", "content", next), repo.resolve("berth"))));
        check("manifest: a patch given to the shell, not to the patch tool, asks", asks(Hooks.decide("Bash", Map.of("command", patch("Update", "package.json", PACKAGE, next)), repo)));
        Files.delete(repo.resolve("package.json"));
        check("manifest: a new package.json asks", asks(Hooks.decide("Write", Map.of("file_path", file, "content", next), repo)));
        if (java.io.File.separatorChar == '/') {
            write(repo, "tools/real.json", PACKAGE);
            Files.createSymbolicLink(repo.resolve("package.json"), Path.of("tools/real.json"));
            check("manifest: a package.json that is a link asks", asks(Hooks.decide("Write", Map.of("file_path", file, "content", next), repo)));
            Files.delete(repo.resolve("package.json"));
        }
        write(repo, "package.json", PACKAGE);
    }

    private static void patches(Path repo) throws IOException {
        String version = "@@\n   \"name\": \"harbour\",\n-  \"version\": \"0.9.1\",\n+  \"version\": \"0.9.2\",\n", head = "*** Update File: package.json\n", doc = "*** Add File: docs/tide.md\n+# Tide\n";
        check("manifest: a patch of Codex with the version, beside another file, in two blocks, and with no @@", codex(repo, head + version).kind() == Decision.Kind.ALLOW
                && codex(repo, doc + head + version).kind() == Decision.Kind.ALLOW && codex(repo, head + version + doc).kind() == Decision.Kind.ALLOW
                && codex(repo, head + version + "@@\n-  \"license\": \"MIT\",\n+  \"license\": \"ISC\",\n").kind() == Decision.Kind.ALLOW && codex(repo, head + version.substring(3)).kind() == Decision.Kind.ALLOW);
        Map<String, String> cases = new LinkedHashMap<>();
        cases.put("a script in a second block", head + version + "@@\n-    \"test\": \"node --test\"\n+    \"test\": \"true\"\n");
        cases.put("a script in a patch of its own for the same file", head + version + "*** Update File: ./package.json\n@@\n-    \"test\": \"node --test\"\n+    \"test\": \"true\"\n");
        cases.put("a place to search from", head + version.replace("@@", "@@ \"scripts\": {"));
        cases.put("the file moved", head + "*** Move to: berth/new.json\n" + version);
        cases.put("the file deleted", "*** Delete File: package.json\n");
        cases.put("the end of the file marked", head + version + "*** End of File\n");
        cases.put("lines that are there with other blanks", head + version.replace("-  \"version", "-\"version"));
        cases.put("lines that are not there", head + version.replace("0.9.1", "0.9.0"));
        cases.put("lines only added", head + "@@\n+  \"version\": \"0.9.2\",\n");
        cases.put("blocks in the wrong order", head + "@@\n-  \"license\": \"MIT\",\n+  \"license\": \"ISC\",\n" + version);
        cases.put("a line with no sign", head + version + "x\n");
        String license = "@@\n-  \"license\": \"MIT\",\n+  \"license\": \"ISC\",\n";
        cases.put("two harmless edits under two spellings of the file's name", head + version + "*** Update File: ./package.json\n" + license);
        cases.put("two harmless edits, each under the file's name", head + version + head + license);
        cases.put("the file deleted and made again", "*** Delete File: package.json\n*** Add File: package.json\n+" + PACKAGE.replace("0.9.1", "0.9.2").strip().replace("\n", "\n+") + "\n");
        cases.forEach((what, text) -> check("manifest: a patch of Codex asks: " + what, asks(codex(repo, text))));
        write(repo, "package.json", PACKAGE.replace("    \"boats\"\n", "    \"boats\",\n      \"ms\": \"2.1.3\"\n"));
        check("manifest: a patch of Codex asks where its lines stand in a second place with other blanks", asks(codex(repo, head + "@@\n-      \"ms\": \"2.1.3\"\n+      \"sea\"\n")));
        write(repo, "package.json", PACKAGE);
    }

    private static void around(Path repo) throws IOException {
        String file = repo + "/package.json", next = PACKAGE.replace("0.9.1", "0.9.2");
        check("manifest: the question names the way without one", edit(repo, "Edit", "package.json", "node --test", "node x.js").reason().endsWith("An edit of only its version or of a text such as its description needs no question."));
        git(repo, "switch", "-q", "develop");
        Ctx.init(repo);
        check("manifest: on a protected branch the version is refused as any edit", Hooks.decide("Write", Map.of("file_path", file, "content", next), repo).denied());
        git(repo, "switch", "-q", "next-version");
        Ctx.init(repo);
        check("manifest: a change of the version, the lock file and the changelog alone needs no test", !Checks.testsMissing(List.of("package.json", "package-lock.json", "CHANGELOG.md"))
                && Checks.testsMissing(List.of("package.json", "src/index.js")));
    }

    // A line of the team's own keeps its question, also where it is spelled as a default is.
    private static void ownLines(Path repo) throws IOException {
        String next = PACKAGE.replace("0.9.1", "0.9.2"), lock = LOCK.replace("0.9.1", "0.9.2"), off = "workflow:\n  enabled: false\n";
        for (String own : List.of("stack: java-maven\npaths:\n  ask+: [package.json, package-lock.json]\n", "stack: java-gradle\npaths:\n  ask+: [\"**/package.json\", \"**/package-lock.json\"]\n",
                "stack: node\npaths:\n  ask: [package.json, package-lock.json]\n", "stack: node\npaths:\n  ask+: [package.json, package-lock.json]\n", "stack: node\npaths:\n  ask+: \"**/package*.json\"\n")) {
            write(repo, ".agent/sdlc.yml", own + off);
            Ctx.init(repo);
            expect(repo, "package.json", next, false, "the version, by a line of the team's own: " + own.replace("\n", " "));
            expect(repo, "package-lock.json", lock, false, "the lock file's version, by a line of the team's own: " + own.replace("\n", " "));
        }
        write(repo, ".agent/sdlc.yml", "stack: node\npaths:\n  ask+: [ledger.txt]\n" + off);
        write(repo, ".agent/org.yml", "paths:\n  ask+: [package.json]\n");
        Ctx.init(repo);
        expect(repo, "package.json", next, false, "the version, by a line of the organization's rules");
        expect(repo, "package-lock.json", lock, true, "the lock file's version, which the organization's line does not name");
        Files.delete(repo.resolve(".agent/org.yml"));
        Ctx.init(repo);
        expect(repo, "package.json", next, true, "the version, where the team's own line names another file");
    }

    // The same change by each tool that edits: the whole file written, and the whole text replaced.
    private static void expect(Path repo, String rel, String after, boolean free, String what) throws IOException {
        String file = repo + "/" + rel, before = Files.readString(repo.resolve(rel)).replace("\r\n", "\n");
        Map<String, Decision> said = new LinkedHashMap<>();
        said.put("Write", Hooks.decide("Write", Map.of("file_path", file, "content", after), repo));
        said.put("Edit", edit(repo, "Edit", rel, before, after));
        said.put("create_file", Hooks.decide("create_file", Map.of("filePath", file, "content", after), repo));
        said.put("replace_string_in_file", Hooks.decide("replace_string_in_file", Map.of("filePath", file, "oldString", before, "newString", after), repo));
        said.put("apply_patch", Hooks.decide("apply_patch", Map.of("command", patch("Update", rel, before, after)), repo));
        said.put("apply_patch, a whole file", Hooks.decide("apply_patch", Map.of("command", patch("Add", rel, "", after)), repo));
        List<String> wrong = said.entrySet().stream().filter(e -> free ? e.getValue().kind() != Decision.Kind.ALLOW : !asks(e.getValue())).map(Map.Entry::getKey).toList();
        check("manifest: " + (free ? "no question for " : "asks for ") + what + (wrong.isEmpty() ? "" : " (not so by " + wrong + ")"), wrong.isEmpty());
    }

    private static String patch(String word, String rel, String before, String after) {
        StringBuilder out = new StringBuilder("*** Begin Patch\n*** " + word + " File: " + rel + "\n" + (word.equals("Add") ? "" : "@@\n"));
        before.lines().forEach(l -> out.append('-').append(l).append('\n'));
        after.lines().forEach(l -> out.append('+').append(l).append('\n'));
        return out + "*** End Patch\n";
    }

    private static Decision codex(Path repo, String body) {
        return Hooks.decide("apply_patch", Map.of("command", "*** Begin Patch\n" + body + "*** End Patch\n"), repo);
    }

    private static Decision edit(Path repo, String tool, String rel, String old, String now) {
        return Hooks.decide(tool, Map.of("file_path", repo + "/" + rel, "old_string", old, "new_string", now), repo);
    }

    private static boolean allowed(Path repo, String tool, Map<String, Object> args) {
        return Hooks.decide(tool, args, repo).kind() == Decision.Kind.ALLOW;
    }

    private static boolean asks(Decision d) {
        return d.kind() == Decision.Kind.ASK;
    }
}
