// Compile against the full kit classes and run as sdlc.check.ReviewPlanTest.
package sdlc.check;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;

import sdlc.check.JUnitXml.Case;
import sdlc.check.JUnitXml.Status;
import sdlc.check.MandateVerdict.State;
import sdlc.check.Runner.FileRun;
import sdlc.core.UsageException;

public final class ReviewPlanTest {
    private static final String FILE = "price.test.js";
    private static final String BODY = """
            {"file":"price.test.js","case":"limit","knownFault":{"file":"src/price.js","find":">","replace":">="}}
            """;

    private static ReviewPlan plan(String body) {
        return ReviewPlan.parse("{\"version\":1,\"requirements\":{\"ORD-402\":" + body + "}}", Set.of(FILE));
    }

    private static void check(boolean ok, String label) {
        if (!ok) throw new AssertionError(label);
        System.out.println("PASS " + label);
    }

    private static void rejects(String label, String input) {
        boolean rejected = false;
        try {
            ReviewPlan.parse(input, Set.of(FILE));
        } catch (UsageException expected) {
            rejected = true;
        }
        check(rejected, label);
    }

    private static void rejectsBody(String label, String input) {
        rejects(label, "{\"version\":1,\"requirements\":{\"ORD-402\":" + input + "}}");
    }

    private static String faultRefusal(String target) {
        try {
            ReviewPlan.parse("{\"version\":1,\"requirements\":{\"ORD-402\":" + BODY.replace("src/price.js", target) + "}}", Set.of(FILE));
            return null;
        } catch (UsageException e) {
            return e.getMessage();
        }
    }

    // A fault goes into production code only. Names that merely end in a tool or test word are production code.
    private static void sources() {
        for (String path : List.of("src/main/java/com/acme/config/Limits.java", "src/main/java/com/acme/build/Steps.java",
                "src/main/java/com/acme/scripts/Runner.java", "src/main/java/com/acme/setup/Wizard.java",
                "src/main/java/com/acme/pricing/Latest.java", "src/main/java/com/acme/pricing/Contest.java",
                "src/main/java/com/acme/AppConfig.java", "src/main/java/com/acme/BuildService.java",
                "src/main/java/com/acme/Config.java", "src/main/java/com/acme/query/Spec.java",
                "config/src/main/java/com/acme/Limits.java", "Value.java", "src/price.js", "shipping.cjs", "lib/latest.js",
                "src/contest.ts", "src/rebuild.js", "src/inspect.mjs", "src/latest-prices.mts", "src/app.tsx",
                "src/appConfig.js", "src/protest.jsx")) {
            String message = faultRefusal(path);
            check(message == null, "production source " + path + (message == null ? "" : " (" + message + ")"));
        }
        Map<String, List<String>> refused = new java.util.LinkedHashMap<>();
        refused.put("a test or test helper", List.of("src/price.test.js", "src/price.spec.ts", "x.test.js", "tests/price.js",
                "src/__tests__/price.js", "src/__mocks__/api.js", "src/fixtures/data.js", "test-utils/render.js",
                "src/test/java/Price.java", "src/main/java/com/acme/PriceTest.java", "src/main/java/com/acme/PriceIT.java",
                "src/main/java/com/acme/test/Price.java"));
        refused.put("a build or tool configuration file", List.of("jest.config.js", "vite.config.ts", "setup.js", "jest-setup.ts",
                "gulpfile.js", "Gruntfile.js", "webpack.config.cjs", "babel.config.cjs", "eslint.config.mjs", "rollup.config.mjs",
                "postcss.config.js", "tailwind.config.ts", "src/vite.config.js", "config/settings.js", "scripts/release.js",
                "build-tools/x.js"));
        refused.put("in a generated or dependency folder", List.of("build/build.js", "build/custom.js", "node_modules/lib/index.js",
                "src/node_modules/price.js", "dist/app.js", "out/app.js", "vendor/lib.js", "coverage/x.js",
                "target/src/main/java/X.java", "build/src/main/java/X.java", "node_modules/x/src/main/java/X.java"));
        refused.put("not a supported file type", List.of("price.py", "README.md", "src/main/java/module-info.java",
                "src/main/java/com/acme/package-info.java"));
        refused.put("not a plain repository-relative path", List.of("src/../price.js", "/price.js", ".git/price.js",
                "src/.hidden/x.js", "src//price.js", "src/price js.js"));
        refused.put("a Java file outside src/main/java/", List.of("tools/Gen.java", "src/Gen.java"));
        for (var rule : refused.entrySet()) {
            for (String path : rule.getValue()) {
                String message = faultRefusal(path);
                check(message != null && message.contains("invalid known fault for " + path + " (" + rule.getKey() + ")"),
                        "refused " + path + " as " + rule.getKey() + " (" + message + ")");
            }
        }
    }

    private static Case observed(String name, Status status, String type) {
        return new Case("price", name, status, type, "");
    }

    private static void isolationDiagnostics(FileRun clean, Case failure) {
        var mixed = new IsolationFeedback();
        var fault = FileRun.reported(List.of(failure, observed("other", Status.ERRORED, "TypeError")), null);
        check(mixed.problem(FILE, clean, fault) == null
                && mixed.mixed().equals("1 assertion failure, 1 other error (TypeError). Check declarations and exports used by " + FILE + "."),
                "count mixed errors without crediting the assertion");
        check(mixed.problem("flat.cjs", clean, FileRun.failed("runtime failure").withHint("ReferenceError")) == null
                && mixed.mixed().contains("1 assertion failure, 2 other errors (TypeError, ReferenceError)"),
                "a standalone failure remains visible alongside another file's assertion");
        var result = new IsolationFeedback();
        check(result.problem(FILE, clean, clean) == null && result.mixed() == null
                && result.problem(FILE, clean, FileRun.reported(List.of(failure), null)) != null
                && result.problem(FILE, clean, FileRun.timedOut(2)).equals("Timeout")
                && result.problem(FILE, clean, FileRun.reported(List.of(failure, observed("other", Status.SKIPPED, "")), null)).contains("Skipped")
                && result.problem(FILE, clean, FileRun.reported(List.of(failure, new Case("price", "other", Status.PASSED, "", "", true)), null)).equals("Retry"),
                "isolation still requires complete case identities, no skips, timeouts or retries");
        String compiler = "cannot find symbol\n  symbol:   method amount(PrivateValue)\n  location: undisclosed";
        String hint = IsolationFeedback.compiler(compiler);
        String call = IsolationFeedback.compiler("method adjust in class Rate cannot be applied to given types;");
        check(hint.equals("missing symbol amount")
                && IsolationFeedback.compiler("cannot find symbol\n[ERROR]   symbol: class Tax\n").equals("missing symbol Tax")
                && call.equals("incompatible call to adjust")
                && IsolationFeedback.compiler("cannot find symbol\n  symbol: method name|more") == null
                && IsolationFeedback.compiler("cannot find symbol\n  symbol: class " + "a".repeat(65)) == null,
                "compiler hints take one bounded name without arguments or diagnostic text");
        check(IsolationFeedback.describe(hint).equals("The baseline cannot resolve amount. This is expected if the patch introduces it.")
                && IsolationFeedback.describe(call).contains("expected if the patch changes the method signature")
                && result.problem(FILE, clean, FileRun.broken(Witness.DOES_NOT_COMPILE).withHint(call))
                        .equals("Compilation failed, incompatible call to adjust. Check the arguments against the declaration.")
                && result.problem(FILE, clean, FileRun.broken(Witness.DOES_NOT_COMPILE).withHint(hint))
                        .equals("Compilation failed, missing symbol amount. Check its import or declaration and callers."),
                "distinguish new APIs on the baseline from a broken call after undoing an edit");
        check(IsolationFeedback.runtime("details\nTypeError: do not display this").equals("TypeError")
                && IsolationFeedback.runtime("Error: TypeError: more") == null
                && IsolationFeedback.runtime("Exception in thread \"main\" java.lang.IllegalArgumentException") != null
                && IsolationFeedback.runtime("AssertionError: boom") == null, "only recognized runtime types can be printed");
    }

    private static void linkedSelection() {
        String text = "const next = n => n + 1;\n// next(1)\nconst s = 'next(2)';\n" + "use(next(3));\n".repeat(5);
        List<Isolation.Edit> edits = new java.util.ArrayList<>();
        for (int at = 0; at < text.length();) {
            int end = text.indexOf('\n', at) + 1;
            edits.add(new Isolation.Edit("a.js", text, at, end, "", "a.js:" + (edits.size() + 1)));
            at = end;
        }
        String java = "private int step(int n) {return n;}\nint use() {return step(2);}";
        int cut = java.indexOf('\n') + 1;
        var instance = List.of(new Isolation.Edit("C.java", java, 0, cut, "", "C.java:1"),
                new Isolation.Edit("C.java", java, cut, java.length(), "", "C.java:2"));
        check(LinkedEdits.find(instance, java, true).size() == 1, "a private instance method and a changed caller");
        String literal = "const s = `call ${next(n)}`;\nconst n = next(3);";
        String hints = ReviewSource.linkHints(literal);
        check(ReviewSource.codeOnly(literal, false) == null && hints.length() == literal.length()
                && !hints.contains("next(n)") && hints.contains("next(3)")
                && !ReviewSource.linkHints("`${`nested`}`\nnext(4)").contains("next(4)"),
                "only linked selection can resume after a simple masked template");
        String record = "public record Item(int n) {}\nItem a = new Item(2);";
        int newline = record.indexOf('\n') + 1;
        var constructor = List.of(new Isolation.Edit("C.java", record, 0, newline, "", "C.java:1"),
                new Isolation.Edit("C.java", record, newline, record.length(), "", "C.java:2"));
        check(LinkedEdits.find(constructor, record, true).isEmpty(), "a record is not a method");
        String code = ReviewSource.codeOnly(text, false);
        var single = LinkedEdits.find(edits.subList(0, 4), code, false);
        check(single.size() == 1 && single.get(0).right().equals(edits.get(3)) && single.get(0).name().equals("next"),
                "changed arrow calls exclude strings and comments");
        check(LinkedEdits.find(edits, code, false).isEmpty(), "avoid partial groups with multiple changed callers");
        var pairs = edits.subList(3, edits.size()).stream().map(e -> new LinkedEdits.Pair(edits.get(0), e, "next")).toList();
        var out = new PrintStream(new ByteArrayOutputStream());
        var declaration = List.of(edits.get(0));
        check(LinkedEdits.select(pairs, declaration, declaration, 2, out).size() == 4
                && LinkedEdits.select(pairs, declaration, declaration, 1, out).isEmpty()
                && LinkedEdits.select(pairs, declaration, List.of(), 2, out).isEmpty()
                && LinkedEdits.select(pairs, edits, declaration, 2, out).isEmpty(),
                "limit four joint trials, require an inconclusive edit and exclude every decisive edit");
        var reversed = LinkedEdits.select(pairs, List.of(edits.get(4)), List.of(edits.get(4)), 2, out);
        check(reversed.size() == 1 && reversed.get(0).original().equals(text.substring(edits.get(0).to(), edits.get(4).from())),
                "the caller may be pending, and the intervening edits must stay unchanged");
    }

    private static void verdict(ReviewPlan p, FileRun clean, ReviewPlan.Replay replay, State state, String expected) {
        var log = new ByteArrayOutputStream();
        var output = new PrintStream(log, false, StandardCharsets.UTF_8);
        State result = p.report(Map.of(FILE, clean), Map.of(), replay, 900, output);
        String actual = log.toString(StandardCharsets.UTF_8);
        check(result == state && actual.contains(expected), expected + " (" + actual.strip() + ")");
    }

    public static void main(String[] args) throws Exception {
        rejects("unsupported version", "{\"version\":2,\"requirements\":{}}");
        rejects("duplicate requirement ID", "{\"version\":1,\"requirements\":{\"ORD-402\":" + BODY + ",\"ORD-402\":" + BODY + "}}");
        rejectsBody("duplicate JSON key", "{\"file\":\"price.test.js\",\"file\":\"price.test.js\"}");
        rejectsBody("unknown field", "{\"file\":\"price.test.js\",\"command\":\"no\"}");
        rejectsBody("unloaded test", BODY.replace("price.test.js", "missing.test.js"));
        rejectsBody("reviewer path escape", BODY.replace("price.test.js", "../price.test.js"));
        sources();
        for (String value : List.of("0", "1.5", "-1", "120001", "1e999", "\"10\"", "null")) {
            rejectsBody("invalid budget " + value, "{\"file\":\"price.test.js\",\"medianBudgetMs\":" + value + "}");
        }

        Case limit = observed("limit", Status.PASSED, ""), other = observed("other", Status.PASSED, "");
        FileRun clean = FileRun.reported(List.of(limit, other), null);
        var r = plan(BODY).requirements().get(0);
        var selected = new MandateVerdict.TestRun(r.file(), clean).test(r.name());
        check(ReviewPlan.detection(selected, clean).equals("SURVIVED"), "unchanged suite survives");
        var failure = observed("limit", Status.FAILED, "AssertionError");
        check(ReviewPlan.detection(selected, FileRun.reported(List.of(failure, other), null)).equals("DETECTED"), "selected assertion detects");
        isolationDiagnostics(clean, failure);
        linkedSelection();
        Case junit4 = observed("limit", Status.FAILED, "org.junit.internal.ArrayComparisonFailure");
        check(ReviewPlan.detection(selected, FileRun.reported(List.of(junit4, other), null)).equals("DETECTED"), "JUnit 4 array comparison detects");
        for (FileRun fault : List.of(
                FileRun.reported(List.of(limit, observed("other", Status.FAILED, "AssertionError")), null),
                FileRun.reported(List.of(failure, observed("other", Status.ERRORED, "TypeError")), null),
                FileRun.reported(List.of(observed("limit", Status.FAILED, "Unknown"), other), null),
                FileRun.reported(List.of(observed("limit", Status.FAILED, "org.opentest4j.MultipleFailuresError"), other), null),
                FileRun.reported(List.of(failure), null),
                FileRun.broken(Witness.DOES_NOT_COMPILE), FileRun.timedOut(1))) {
            check(ReviewPlan.detection(selected, fault).equals("INCONCLUSIVE"), "unrelated or missing result cannot detect");
        }
        ReviewPlan.Replay unused = (req, fault, timeout) -> { throw new AssertionError("unexpected rerun"); };
        verdict(plan(BODY.replace("\"limit\"", "\"missing\"")), clean, unused, State.UNKNOWN, "not found");
        verdict(plan(BODY), FileRun.reported(List.of(limit, limit), null), unused, State.UNKNOWN, "duplicate case");
        verdict(plan(BODY), FileRun.reported(List.of(observed("limit", Status.SKIPPED, "")), null), unused, State.UNKNOWN, "INCOMPLETE");
        verdict(plan("{\"file\":\"price.test.js\"}"), clean, unused, State.SATISFIED, "PASS");
        verdict(plan(BODY), clean, (req, fault, timeout) -> new ReviewPlan.Sample(clean, 0, null), State.VIOLATED, "SURVIVED");
        for (int budget : List.of(9, 10, 11)) {
            ReviewPlan timed = plan("{\"file\":\"price.test.js\",\"medianBudgetMs\":" + budget + "}");
            long[] samples = {900_000_000L, 10_000_000L, 1_000_000L};
            int[] count = {0};
            verdict(timed, clean, (req, fault, timeout) -> {
                check(fault == null && timeout == 120, "isolated bounded timing call");
                return new ReviewPlan.Sample(clean, samples[count[0]++], null);
            }, budget >= 10 ? State.SATISFIED : State.VIOLATED, "median 10.000 ms / " + budget + " ms (3 samples)");
            check(count[0] == 3, "uses three samples");
        }
        int[] calls = {0};
        ReviewPlan reused = plan("{\"file\":\"price.test.js\",\"medianBudgetMs\":10}");
        check(reused.report(Map.of(FILE, clean), Map.of(FILE, 10_000_000L), (req, fault, timeout) -> {
            calls[0]++;
            return new ReviewPlan.Sample(clean, 10_000_000L, null);
        }, 900, System.out) == State.SATISFIED && calls[0] == 2, "reuses a clean initial single-file sample");
        var joined = FileRun.reported(List.of(new Case("a#b", "c", Status.PASSED, "", ""),
                new Case("a", "b#c", Status.PASSED, "", "")), null);
        var shared = ReviewPlan.parse("""
                {"version":1,"requirements":{
                    "ORD-1":{"file":"price.test.js","case":"c","medianBudgetMs":9},
                    "ORD-2":{"file":"price.test.js","case":"b#c","medianBudgetMs":10}}}
                """, Set.of(FILE));
        calls[0] = 0;
        var results = new ByteArrayOutputStream();
        State state = shared.report(Map.of(FILE, joined), Map.of(), (req, fault, timeout) -> {
            calls[0]++;
            return new ReviewPlan.Sample(joined, 10_000_000L, null);
        }, 900, new PrintStream(results, false, StandardCharsets.UTF_8));
        String text = results.toString(StandardCharsets.UTF_8);
        check(state == State.VIOLATED && calls[0] == 3 && text.contains("FAIL | ORD-1") && text.contains("PASS | ORD-2"),
                "same timing samples, separate case identities and budgets");
        strictAndPlanning(clean);
        if (!sdlc.util.Proc.WINDOWS) links();
    }

    @FunctionalInterface
    private interface Action {
        void run() throws Exception;
    }

    private static String refusal(Action action) throws Exception {
        try {
            action.run();
            return null;
        } catch (UsageException e) {
            return e.getMessage();
        }
    }

    private static void refused(Action action, String expected, String label) throws Exception {
        String message = refusal(action);
        check(message != null && message.contains(expected), label + " (" + message + ")");
    }

    private static void accepted(Action action, String label) throws Exception {
        String message = refusal(action);
        check(message == null, label + (message == null ? "" : " (" + message + ")"));
    }

    // A link above the reviewer's files is their own layout; the file or folder itself, a link inside the
    // acceptance tree and a link inside the repository stay refused.
    private static void links() throws Exception {
        Path root = Files.createTempDirectory("review-links-"), previous = sdlc.core.Ctx.root;
        try {
            Path real = Files.createDirectory(root.resolve("real"));
            Path link = Files.createSymbolicLink(root.resolve("link"), real);
            Path repo = Files.createDirectories(real.resolve("repo/src")).getParent();
            sdlc.core.Ctx.root = repo;
            Files.createDirectory(real.resolve("rev"));
            Files.writeString(real.resolve("rev/a.test.cjs"), "require('node:assert');\n");
            String body = "{\"version\":1,\"requirements\":{\"ORD-402\":{\"file\":\"a.test.cjs\"}}}";
            Files.writeString(real.resolve("plan.json"), body);
            Set<String> tests = Set.of("a.test.cjs");
            String plan = link.resolve("plan.json").toString();
            accepted(() -> ReviewPlan.load(plan, tests), "plan under a linked folder loads");
            accepted(() -> ReviewPlan.forComparison(plan), "plan under a linked folder compares");
            accepted(() -> Acceptance.load(link.resolve("rev").toString(), plan, false), "acceptance under a linked folder loads with a plan");
            accepted(() -> Acceptance.load(link.resolve("rev").toString(), null, false), "acceptance under a linked folder loads without a plan");

            String planLink = Files.createSymbolicLink(real.resolve("plan-link.json"), real.resolve("plan.json")).toString();
            refused(() -> ReviewPlan.load(planLink, tests), "review plan must not be a symbolic link", "a plan that is a link is refused");
            refused(() -> ReviewPlan.forComparison(planLink), "review plan must not be a symbolic link", "a compared plan that is a link is refused");
            Files.createSymbolicLink(real.resolve("rev-link"), real.resolve("rev"));
            for (Path folder : List.of(real.resolve("rev-link"), link.resolve("rev-link"))) {
                refused(() -> Acceptance.load(folder.toString(), plan, false), "acceptance directory must not be a symbolic link",
                        "an acceptance directory that is a link is refused: " + folder);
            }
            Path inner = Files.createDirectory(real.resolve("rev-inner"));
            Files.writeString(inner.resolve("a.test.cjs"), "require('node:assert');\n");
            Path alias = Files.createSymbolicLink(inner.resolve("b.test.cjs"), inner.resolve("a.test.cjs"));
            refused(() -> Acceptance.load(link.resolve("rev-inner").toString(), plan, false),
                    "regular acceptance test files: b.test.cjs", "a linked file inside the acceptance tree is refused");
            Files.delete(alias);
            Files.createSymbolicLink(inner.resolve("more"), real.resolve("rev"));
            refused(() -> Acceptance.load(link.resolve("rev-inner").toString(), plan, false),
                    "regular acceptance test files: more", "a linked folder inside the acceptance tree is refused");

            Files.writeString(repo.resolve("plan.json"), body);
            Path toRepo = Files.createSymbolicLink(root.resolve("repo-link"), repo);
            refused(() -> ReviewPlan.load(toRepo.resolve("plan.json").toString(), tests), "keep the review plan outside the repository",
                    "a plan inside the repository reached through an outside link is refused");
            refused(() -> ReviewPlan.load(repo.resolve("plan.json").toString(), tests), "keep the review plan outside the repository",
                    "a plan inside the repository is refused");
            Path out = Files.createSymbolicLink(repo.resolve("out"), real);
            refused(() -> ReviewPlan.load(out.resolve("plan.json").toString(), tests), "keep the review plan outside the repository",
                    "a plan reached through a link inside the repository is refused");
            refused(() -> Acceptance.load(out.resolve("rev").toString(), plan, false), "separate from the repository",
                    "acceptance tests reached through a link inside the repository are refused");
            Files.delete(out);

            Files.writeString(repo.resolve("src/price.js"), "module.exports = n => n >= 50;\n");
            Path linkedRepo = link.resolve("repo");
            accepted(() -> new ReviewPlan.Fault("src/price.js", ">=", ">").apply(linkedRepo, false),
                    "known-fault source in a repository reached through a link");
            accepted(() -> planning(linkedRepo, 0, "review", "faults", "src/price.js"), "review source in a repository reached through a link");
            Files.createSymbolicLink(repo.resolve("lib"), repo.resolve("src"));
            Files.createSymbolicLink(repo.resolve("src/alias.js"), repo.resolve("src/price.js"));
            for (String source : List.of("lib/price.js", "src/alias.js")) {
                refused(() -> new ReviewPlan.Fault(source, ">=", ">").apply(linkedRepo, false), "must not use symbolic links",
                        "known-fault source through a link inside the repository is refused: " + source);
                refused(() -> planning(linkedRepo, 0, "review", "complexity", source), "must not use symbolic links",
                        "review source through a link inside the repository is refused: " + source);
            }
        } finally {
            sdlc.core.Ctx.root = previous;
            try (var paths = Files.walk(root)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.delete(path);
            }
        }
    }

    private static void rejected(Runnable action, String label) {
        boolean rejected = false;
        try {
            action.run();
        } catch (UsageException expected) {
            rejected = true;
        }
        check(rejected, label);
    }

    private static String planning(Path root, int exit, String... args) {
        var text = new ByteArrayOutputStream();
        var output = new PrintStream(text, false, StandardCharsets.UTF_8);
        int result = ReviewPlanning.run(args, root, output);
        if (result != exit) throw new AssertionError(text.toString(StandardCharsets.UTF_8));
        return text.toString(StandardCharsets.UTF_8);
    }

    private static void strictAndPlanning(FileRun clean) throws Exception {
        plan(BODY).requireStrictCoverage(Set.of(FILE));
        rejected(() -> plan(BODY).requireStrictCoverage(Set.of(FILE, "extra.test.js")), "strict rejects an uncovered file");
        rejected(() -> plan("{\"file\":\"price.test.js\"}").requireStrictCoverage(Set.of(FILE)),
                "strict rejects an unmapped fault");
        check(ReviewPlan.strictClean(clean) && !ReviewPlan.strictClean(null)
                && !ReviewPlan.strictClean(FileRun.reported(List.of(), null))
                && !ReviewPlan.strictClean(FileRun.reported(List.of(observed("skip", Status.SKIPPED, "")), null))
                && !ReviewPlan.strictClean(FileRun.broken(Witness.DOES_NOT_COMPILE))
                && !ReviewPlan.strictClean(FileRun.timedOut(1)), "strict clean requires a complete, unskipped run");

        Path root = Files.createTempDirectory("planning-test-");
        try {
            String rank = planning(root, 0, "cases", "rank", "time:min", "score:max", "id:lex-asc");
            check(rank.contains("time | A=[0, 0, B] B=[2, 2, A] | B,A -> A | A,B -> A")
                    && rank.contains("score | A=[1, 2, B] B=[1, 0, A]")
                    && rank.contains("id | A=[1, 1, A] B=[1, 1, B]")
                    && rank.contains("9007199254740993") && rank.contains("A vs A-") && rank.contains("Exact tie"),
                    "all rank witnesses isolate priority, reverse order and include boundaries");
            rejected(() -> planning(root, 0, "cases", "rank", "dup:asc", "Dup:desc"), "duplicate rank field");
            rejected(() -> planning(root, 0, "cases", "rank", "priority:invalid"), "invalid rank order");
            rejected(() -> planning(root, 0, "cases", "rank"), "rank requires a field");
            String target = planning(root, 0, "review", "budget", "ORD-402", FILE, "target", "500");
            String baseline = planning(root, 0, "review", "budget", "ORD-402", FILE, "baseline", "25", "500", "400", "401");
            var stronger = ReviewPlan.parse(target, Set.of(FILE));
            var relaxed = ReviewPlan.parse(baseline, Set.of(FILE));
            check(stronger.requirements().get(0).budgetMs() == 500 && relaxed.requirements().get(0).budgetMs() == 502,
                    "budget JSON parses, using median and rounded-up headroom");
            rejected(() -> planning(root, 0, "review", "budget", "ORD-402", FILE, "baseline", "100", "120000", "120000", "1"),
                    "budget refuses values beyond the strict plan limit");
            rejected(() -> planning(root, 0, "review", "budget", "bad id", FILE, "target", "1"), "invalid budget requirement ID");
            Path before = Files.writeString(root.resolve("old.json"), target);
            Path after = Files.writeString(root.resolve("new.json"), baseline);
            check(planning(root, 1, "review", "plan-diff", before.toString(), after.toString()).contains("BUDGET RELAXED"),
                    "plan comparison reports relaxation");
            check(planning(root, 0, "review", "plan-diff", before.toString(), before.toString()).contains("say nothing about test contents"),
                    "comparison reports equality with the content caveat");
            Files.writeString(after, baseline.replace("price.test.js", "../price.test.js"));
            rejected(() -> planning(root, 0, "review", "plan-diff", before.toString(), after.toString()), "comparison rejects unsafe test paths");
            Files.writeString(before, "{\"version\":1,\"requirements\":{\"ORD-402\":" + BODY
                    + ",\"ORD-403\":{\"file\":\"price.test.js\"}}}");
            Files.writeString(after, "{\"version\":1,\"requirements\":{\"ORD-402\":{\"file\":\"price.test.js\"},"
                    + "\"ORD-404\":{\"file\":\"price.test.js\"}}}");
            String changed = planning(root, 1, "review", "plan-diff", before.toString(), after.toString());
            check(List.of("LOST | ORD-403", "ADDED | ORD-404", "REMAPPED | ORD-402", "FAULT LOST | ORD-402")
                    .stream().allMatch(changed::contains), "comparison classifies losses, additions, remaps and lost controls");

            Path source = root.resolve("price.js");
            String program = """
                    throw new Error("source must never execute");
                    const masked = 'not-a-secret <=';
                    // another redacted ===
                    function price(n, items) {
                      for (const item of items) {
                        while (n > 0) {
                          items.sort();
                          if (n >= 1) break;
                        }
                      }
                    }
                    """;
            Files.writeString(source, program);
            String faults = planning(root, 0, "review", "faults", "price.js");
            check(faults.contains("\"find\":\">=\"") && faults.contains("\"replace\":\">\"")
                    && !faults.contains("not-a-secret") && !faults.contains("<=") && !faults.contains("==="),
                    "fault hints only expose the unique code operator");
            String hints = planning(root, 0, "review", "complexity", "price.js");
            check(hints.contains("Line 6 | loop inside") && hints.contains("Line 7 | potential sort")
                    && !hints.contains("not-a-secret") && Files.readString(source).equals(program),
                    "complexity hints give locations without executing or writing");
            Files.writeString(source, program + "while (n > 0) { }\nwhile (n > 0) step();\nif (ready) { }");
            hints = planning(root, 0, "review", "complexity", "price.js");
            check(hints.contains("same loop header as line 6") && !hints.contains("Line 13 |"),
                    "repeated braced loop header gets a hint and an unbraced loop stays unclassified");
            Files.writeString(source, "while (same('x')) {}\nwhile (same('y')) {}");
            check(!planning(root, 0, "review", "complexity", "price.js").contains("same loop header"),
                    "masked string contents do not create a repeated header");
            Files.writeString(source, program + "// >= repeats the literal in raw source");
            check(planning(root, 0, "review", "faults", "price.js").strip().equals("[]"), "ambiguous literal yields no mutation");
            String ambiguous = """
                    for (const item of before) {
                      const fare = item / 2n;
                      later.sort();
                    }
                    const regex = /private-pattern/;
                    while (ready) { next.sort(); }
                    const template = %sprivate-text%s;
                    tail.sort();
                    """.formatted((char) 96, (char) 96);
            Files.writeString(source, ambiguous);
            check(planning(root, 0, "review", "faults", "price.js").strip().equals("[]"), "ambiguous JavaScript lexer form yields no mutation");
            hints = planning(root, 0, "review", "complexity", "price.js");
            check(hints.contains("Best-effort JavaScript hints") && hints.contains("Line 1 | possible braced loop")
                    && hints.contains("Line 3 | potential sort") && hints.contains("Line 6 | possible braced loop")
                    && hints.contains("Line 8 | potential sort") && !hints.contains("inside the loop")
                    && !hints.contains("private-"), "ambiguous syntax preserves independent, sanitized line hints");
            Files.writeString(source, ambiguous + "const start = /x/; /*\nwhile (ignored) { ignored.sort(); }\n*/\n");
            hints = planning(root, 0, "review", "complexity", "price.js");
            check(hints.contains("Line 8 | potential sort") && !hints.contains("Line 10 |"), "no recovery past an uncertain multiline opener");
            Files.writeString(source, "// n <= 1\n".repeat(5000) + "const good = n => n >= 1;\n"
                    + "const duplicate = n => n === 1;\n".repeat(4000));
            faults = planning(root, 0, "review", "faults", "price.js");
            check(faults.contains(">=") && !faults.contains("<=") && !faults.contains("==="), "many LF comments and duplicate operators stay filtered");
            for (String path : List.of("src/../price.js", "/price.js", "price.test.js", "config/settings.js", "build/custom.js")) {
                rejected(() -> planning(root, 0, "review", "faults", path), "unsafe production path " + path);
            }
            Map<String, String> why = Map.of("price.test.js", "(a test or test helper)", "config/settings.js",
                    "(a build or tool configuration file)", "build/custom.js", "(in a generated or dependency folder)",
                    "src/price.ts", "(not a supported file type)", "src/../price.js", "(not a plain repository-relative path)");
            for (var rule : why.entrySet()) {
                refused(() -> planning(root, 0, "review", "complexity", rule.getKey()), "Not a production source " + rule.getValue(),
                        "review source refusal names its rule: " + rule.getKey());
            }
            for (String path : List.of("src/main/java/com/acme/config/Limits.java", "src/main/java/com/acme/pricing/Latest.java", "lib/latest.js")) {
                Files.createDirectories(root.resolve(path).getParent());
                Files.writeString(root.resolve(path), path.endsWith(".js") ? "module.exports = a => a >= 3;\n"
                        : "class X { int max(int a) { return a >= 3 ? 1 : 0; } }\n");
                accepted(() -> planning(root, 0, "review", "complexity", path), "review source accepts " + path);
            }
            if (!sdlc.util.Proc.WINDOWS) {
                Files.createSymbolicLink(root.resolve("link.js"), source);
                Files.createDirectory(root.resolve("linked"));
                Files.createSymbolicLink(root.resolve("linked/next"), root);
                rejected(() -> planning(root, 0, "review", "faults", "link.js"), "linked source rejected");
                rejected(() -> planning(root, 0, "review", "complexity", "linked/next/price.js"), "linked parent rejected");
                Files.createSymbolicLink(root.resolve("plan-link.json"), before);
                rejected(() -> planning(root, 0, "review", "plan-diff", root.resolve("plan-link.json").toString(), after.toString()),
                        "linked plan rejected");
            }
        } finally {
            try (var paths = Files.walk(root)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.delete(path);
            }
        }
    }
}
