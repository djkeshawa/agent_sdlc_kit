package sdlc.selftest;

import static sdlc.selftest.Asserts.check;
import static sdlc.selftest.TestRepo.commit;
import static sdlc.selftest.TestRepo.git;
import static sdlc.selftest.TestRepo.write;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import sdlc.Main;
import sdlc.check.Change;
import sdlc.check.Integrity;
import sdlc.core.Ctx;
import sdlc.core.Trusted;
import sdlc.workflow.Checks;

/** Every message that prints a line of the change: when the line also holds a token, the message shows nothing of the token. One row for each. */
final class MaskedLinesTests {
    private MaskedLinesTests() {}

    private static final String VALUE = "q8Zk2" + "LmP0wXr9", TOKEN = "gh" + "p_" + VALUE.repeat(3);

    static void run() throws IOException {
        TestRepo.run(repos -> {
            Trusted.env = name -> null;
            Path repo = repos.temp("sdlc-masked-lines");
            git(repo, "init", "-q", "-b", "develop");
            write(repo, ".agent/sdlc.yml", "stack: java-maven\njira:\n  projectKeys: [PROJ]\ntests:\n  disabledPatterns: [\"@Later\"]\n");
            write(repo, "src/main/java/A.java", "class A {}\n");
            commit(repo, "chore(PROJ-1): start");
            git(repo, "update-ref", "refs/remotes/origin/develop", "HEAD");
            git(repo, "switch", "-q", "-c", "feature/PROJ-1-lines");
            files().forEach((file, text) -> put(repo, file, text));
            git(repo, "add", "-A");
            Ctx.init(repo);
            String hook = TestOutput.merged(() -> Main.run(new String[] {"git-hook", "pre-commit"}, "", repo)).out();
            commit(repo, "feat(PROJ-1): add the lines");
            Ctx.init(repo);
            Checks.Result pr = Checks.prPolicy(null, false);
            List<String> scan = new ArrayList<>();
            Integrity.scan(Change.of(null)).forEach(f -> scan.add(f.kind() + ": " + f.path() + ": " + f.detail()));
            rows(hook, String.join("\n", pr.fails()), String.join("\n", pr.warns()), String.join("\n", scan));
        });
    }

    private static Map<String, String> files() {
        Map<String, String> files = new java.util.LinkedHashMap<>();
        // The commit check does not read these forms in a test file, and an address is no form of it: a message hides them all the same.
        files.put("src/test/java/FormTest.java", "@Later @Disabled @Test void b() { u.setPassword(\"" + VALUE + "\"); }\n");
        files.put("src/test/java/TextTest.java", "@Disabled @Test void c() { String password = \"" + VALUE + "\"; }\n");
        files.put("web/api.test.ts", "it.only('api', () => get('https://bob:" + VALUE + "@example.com/a'));\n");
        files.put("lib/package.json", "{\"dependencies\": {\"their\": \"git+https://bob:" + VALUE + "@example.com/own.git\"}}\n");
        files.put("web/plain.test.ts", "it.only('reads https://bob:${PASS}@example.com', () => {});\n");
        files.putAll(withToken());
        return files;
    }

    private static Map<String, String> withToken() {
        return Map.of("src/test/java/OwnTest.java", "@Later(\"" + TOKEN + "\")\n",
                "src/test/java/OffTest.java", "@Disabled(\"" + TOKEN + "\")\n",
                "web/only.test.ts", "it.only('" + TOKEN + "', () => {});\n",
                "web/maybe.test.ts", "if (isCI) { describe.skip('" + TOKEN + "', () => {}); }\n",
                "flags/pom.xml", "<project>\n<skipTests>true</skipTests><a>" + TOKEN + "</a>\n<testFailureIgnore>true</testFailureIgnore><b>" + TOKEN + "</b>\n",
                "plugin/pom.xml", "<project>\n<plugin>\n<artifactId>maven-surefire-plugin</artifactId>\n<skip>true</skip><a>" + TOKEN + "</a>\n</plugin>\n",
                "ci/skip.sh", "mvn verify -DskipTests -Da=" + TOKEN + "\n",
                "ci/empty.sh", "A=" + TOKEN + " vitest run --passWithNoTests\n",
                "ci/pass.sh", "A=" + TOKEN + " mvn test || true\n",
                "web/package.json", "{\"dependencies\": {\"own\": \"git+https://" + TOKEN + "@example.com/own.git\"}}\n");
    }

    private static void rows(String hook, String fails, String warns, String scan) {
        String hidden = "(masked)";
        String[][] rows = {{"the commit hook, a secret", hook, "Possible secret: ci/pass.sh: " + hidden}, {"the commit hook, a switch", hook, "Disabled or focused test: src/test/java/OwnTest.java: " + hidden},
                {"the pull request, a secret", fails, "ci/pass.sh: " + hidden}, {"the pull request, a switch of the team", fails, "src/test/java/OwnTest.java: " + hidden},
                {"the pull request, a known switch", fails, "src/test/java/OffTest.java: " + hidden}, {"the pull request, a condition", warns, "stopped running): [" + hidden + "]"},
                {"the check, a condition", scan, "may switch a test off: web/maybe.test.ts: the run of the file judges it: " + hidden}, {"the check, a focused test", scan, "test focused: web/only.test.ts: only this test runs, the others in the file are skipped: " + hidden},
                {"the check, a known switch", scan, "test switched off: src/test/java/OffTest.java: " + hidden}, {"the check, a switch of the team", scan, "test switched off: src/test/java/OwnTest.java: " + hidden},
                {"the check, a setting that skips", scan, "tests skipped by the build: flags/pom.xml: " + hidden}, {"the check, a setting that ignores", scan, "test failures ignored by the build: flags/pom.xml: " + hidden},
                {"the check, a flag", scan, "tests skipped by the build: ci/skip.sh: " + hidden}, {"the check, no tests", scan, "the test run passes even when it finds no tests: " + hidden},
                {"the check, a command made to pass", scan, "a failing test command still counts as success: " + hidden}, {"the check, a plugin", scan, "Surefire is told to skip: " + hidden},
                {"the check, a dependency", scan, "dependency added: web/package.json: own (dependencies) " + hidden}, {"the check, a secret", scan, "possible secret: ci/pass.sh: " + hidden},
                {"the commit hook, a password in a test", hook, "Disabled or focused test: src/test/java/FormTest.java: " + hidden}, {"the pull request, a password in a test", fails, "src/test/java/FormTest.java: " + hidden},
                {"the check, a password in a test", scan, "test switched off: src/test/java/FormTest.java: " + hidden}, {"the check, a text in a test", scan, "test switched off: src/test/java/TextTest.java: " + hidden},
                {"the check, an address in a test", scan, "test focused: web/api.test.ts: only this test runs, the others in the file are skipped: " + hidden},
                {"the check, a dependency with a login", scan, "dependency added: lib/package.json: their (dependencies) " + hidden}, {"not an address with a variable", scan, "skipped: it.only('reads https://bob:${PASS}@example.com'"}};
        for (String[] r : rows) check("masked: " + r[0] + (r[1].contains(r[2]) ? "" : " (said " + r[1].replace(VALUE, "VALUE") + ")"), r[1].contains(r[2]));
        check("masked: what the commit check finds in a test file stays as it is", !hook.contains("Possible secret: src/test/java/FormTest") && !scan.contains("possible secret: src/test/java/FormTest"));
        for (String text : List.of(hook, fails, warns, scan)) check("masked: no message shows a part of the token", !text.contains(VALUE.substring(0, 5)) && !text.contains("gh" + "p_"));
    }

    private static void put(Path repo, String file, String text) {
        try {
            write(repo, file, text);
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }
}
