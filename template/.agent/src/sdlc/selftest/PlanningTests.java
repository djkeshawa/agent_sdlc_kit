package sdlc.selftest;

import static sdlc.selftest.Asserts.check;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import sdlc.Main;
import sdlc.check.ReviewPlanning;

final class PlanningTests {
    private PlanningTests() {}

    private record Result(int exit, String text) {}

    private static Result cli(Path project, String... args) {
        var bytes = new ByteArrayOutputStream();
        // Main's planning entry point sends the report to stdout, like the portable CLI.
        var saved = System.out;
        try (var stream = new PrintStream(bytes, false, StandardCharsets.UTF_8)) {
            System.setOut(stream);
            int exit = Main.run(args, "", project);
            return new Result(exit, bytes.toString(StandardCharsets.UTF_8));
        } finally {
            System.setOut(saved);
        }
    }

    static void run(Path scratch) throws IOException {
        Path project = Files.createDirectory(scratch.resolve("public-planning-fixture"));
        check("planning leaves the existing review recorder in the workflow dispatcher",
                !ReviewPlanning.handles(new String[] {"review", "record", "RULE-101", "--file", "review.md"}));
        Result help = cli(project, "review", "help");
        check("planning help lists the local commands", help.exit == 0 && help.text.contains("review plan-diff"));
        Result quota = cli(project, "cases", "quota", "7");
        Result rank = cli(project, "cases", "rank", "deadline:max", "key:lex-desc");
        check("planning offers deterministic rank and interleaving examples outside Git",
                quota.exit == 0 && quota.text.contains("oversized reversal") && rank.exit == 0
                        && rank.text.contains("key | A=[1, B] B=[1, A]"));
        Result budget = cli(project, "review", "budget", "RULE-101", "bounds.test.cjs",
                "baseline", "12", "1500", "1000", "2000");
        check("planning emits the rounded median with headroom", budget.exit == 0 && budget.text.contains("\"medianBudgetMs\":1680"));
        Path before = Files.writeString(project.resolve("before.json"), budget.text);
        Path after = Files.writeString(project.resolve("after.json"), """
                {"version":1,"requirements":{"RULE-101":{"file":"new.test.cjs","medianBudgetMs":500},
                "RULE-102":{"file":"bounds.test.cjs"}}}
                """);
        Result diff = cli(project, "review", "plan-diff", before.toString(), after.toString());
        check("planning reports added evidence, remaps and tightened budgets", diff.exit == 1
                && diff.text.contains("ADDED | RULE-102") && diff.text.contains("REMAPPED | RULE-101")
                && diff.text.contains("BUDGET TIGHTENED | RULE-101"));
        Path code = Files.writeString(project.resolve("clock.js"), """
                // Threshold and sort behavior
                export function adjust(values, fee) {
                    for (const value of values) {
                        if (value <= fee) return values.sort();
                    }
                }
                """);
        Result faults = cli(project, "review", "faults", "clock.js");
        Result clean = cli(project, "review", "complexity", "clock.js");
        check("plain source gives a unique boundary mutation and a contextual sort hint", faults.exit == 0
                && faults.text.contains("\"find\":\"<=\"") && clean.exit == 0 && clean.text.contains("inside the loop from line 3"));
        Files.writeString(code, Files.readString(code) + """
                const units = fee / 2n;
                values.sort();
                """);
        Result ambiguous = cli(project, "review", "complexity", "clock.js");
        check("ambiguous source retains line hints after division without a mutation",
                ambiguous.exit == 0 && ambiguous.text.contains("Best-effort") && ambiguous.text.contains("Line 8 | potential sort")
                        && !ambiguous.text.contains("inside the loop") && cli(project, "review", "faults", "clock.js").text.strip().equals("[]"));
    }
}
