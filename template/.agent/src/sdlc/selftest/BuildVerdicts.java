package sdlc.selftest;

import static sdlc.selftest.TestRepo.reset;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import sdlc.check.Check;

/** Fixture shared by the suites that change one file at a time and inspect obligation 2. */
final class BuildVerdicts {
    private BuildVerdicts() {}

    static final String MANDATE = "{\"mandate\":\"v0\",\"id\":\"m\",\"intent\":\"Change one thing\",\"scope\":{\"paths\":[\"**\"]},"
            + "\"oracle\":{\"scenarios\":[\"test/KeepTest.java\"]}}\n";

    interface Step {
        void on(Path repo) throws IOException;
    }

    static int code;

    // The line of obligation 2 and its details, for a change made over the base; the change is then taken back.
    static String said(Path repo, Step step) throws IOException {
        step.on(repo);
        String verdict;
        try {
            verdict = TestOutput.stdout(() -> code = Check.run(Map.of("mandate", "m", "no-run", "true")));
        } finally {
            reset(repo);
        }
        StringBuilder out = new StringBuilder();
        boolean in = false;
        for (String line : verdict.split("\n")) {
            if (line.endsWith("build files and test configuration are unchanged   [read from git]")) {
                in = true;
                out.append(line.strip()).append('\n');
            } else if (in && line.startsWith("              ")) out.append(line.strip()).append('\n');
            else if (in) break;
        }
        String said = out.length() == 0 ? "(no line)" : out.toString();
        said = said.startsWith("violated") == (code == 1) ? said : "(exit " + code + ") " + said;
        heard(out.length() == 0 ? said + "\n" + verdict : said);
        return said;
    }

    // What obligation 2 said since the checks before (its line, or all the check printed where a check reads all of it), printed under a check
    // that fails, so that a run on another system shows it.
    private static final List<String> HEARD = new ArrayList<>();
    private static boolean checked;

    private static void heard(String said) {
        if (checked) HEARD.clear();
        checked = false;
        HEARD.add(said);
    }

    static void check(String name, boolean ok) {
        int failed = Asserts.failed;
        Asserts.check(name, ok);
        if (Asserts.failed > failed) for (String s : HEARD) System.out.println("     said: " + s.strip().replace("\n", "\n           "));
        checked = true;
    }

    static String verdict(Map<String, String> opt) {
        String all = TestOutput.stdout(() -> code = Check.run(opt));
        heard(all);
        return all;
    }
}
