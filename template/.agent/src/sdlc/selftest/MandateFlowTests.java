package sdlc.selftest;

import static sdlc.selftest.Asserts.check;
import static sdlc.selftest.TestRepo.commit;
import static sdlc.selftest.TestRepo.git;
import static sdlc.selftest.TestRepo.write;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import sdlc.check.Check;
import sdlc.core.Ctx;
import sdlc.core.Trusted;
import sdlc.mandate.Mandate;
import sdlc.mandate.MandateCli;
import sdlc.mandate.SelfApproval;
import sdlc.util.Json;
import sdlc.util.Proc;

final class MandateFlowTests {
    private MandateFlowTests() {}

    static void run() throws IOException {
        TestRepo.run(repos -> {
            Path repo = repos.temp("sdlc-mandateflow");
            Trusted.env = name -> null;
            flow(repo);
        });
    }

    private static void flow(Path repo) throws IOException {
        write(repo, "prod.txt", "v1\n");
        write(repo, "tests/keep.t", "stays: pass\n");
        write(repo, "tests/other.t", "on: pass\ngoes: pass\n");
        write(repo, "tests/hurt.t", "guards: fails-with fixed\n");
        write(repo, "tests/hurts.t", "a: fails-with fixed\nb: fails-with fixed\nc: fails-with fixed\nd: pass\n");
        write(repo, "tests/three.t", "x: pass\ny: pass\nz: pass\n");
        git(repo, "init", "-q", "-b", "main");
        commit(repo, "base");
        Ctx.init(repo);
        String keep = Proc.run(repo, "git", "hash-object", "--", "tests/keep.t").out().strip();
        String mandate = """
                {
                  "mandate": "v0",
                  "id": "fix",
                  "intent": "The fix is applied",
                  "mustStayTrue": [ { "is": "the old behaviour holds", "test": "tests/keep.t" } ],
                  "scope": { "paths": ["prod.txt", "tests/**"] },
                  "oracle": { "scenarios": ["tests/fix.t#fixed"], "locked": { "tests/keep.t": "%s" } }
                }
                """.formatted(keep);
        write(repo, "docs/mandates/fix.json", mandate);
        write(repo, "prod.txt", "v1\nfixed\n");
        write(repo, "tests/fix.t", "fixed: needs fixed\n");

        String first = verdict();
        check("mandate: a mandate nobody approved gives scope AMENDED, and the command does not fail", first.contains("Scope     AMENDED") && first.contains("not approved") && code == 0);
        Map<String, Object> saved = lastSaved(repo);
        check("mandate: a verdict is saved with the mandate's blob, the tree it judged, its scope and its exit code", savedCount(repo) == 1
                && "v0".equals(saved.get("verdict")) && "fix".equals(saved.get("id")) && Mandate.blobId(repo, "fix").equals(saved.get("blob"))
                && workingTree(repo).equals(saved.get("tree")) && Proc.run(repo, "git", "rev-parse", "HEAD").out().strip().equals(saved.get("base"))
                && "AMENDED".equals(saved.get("scope")) && Double.valueOf(0).equals(saved.get("exit")) && java.time.Instant.parse((String) saved.get("at")) != null);
        check("mandate: the saved verdict has each line of the evidence under a fixed name, in its state and words", obligations(saved).equals(
                "locked_tests satisfied, build_unchanged satisfied, scenarios satisfied, must_stay_true satisfied, witness satisfied")
                && Json.list(saved.get("obligations")).stream().allMatch(o -> first.contains("satisfied " + Json.str(o, "what") + "   [")));
        String denied = strict();
        check("mandate: required approval prevents running an unapproved project", code == 1 && denied.contains("AMENDED") && denied.contains("BLOCKED")
                && denied.contains("not run") && !denied.contains("1 fails before"));
        check("mandate: a blocked check is saved as one that failed and ran no test", savedCount(repo) == 2 && Double.valueOf(1).equals(lastSaved(repo).get("exit"))
                && obligations(lastSaved(repo)).equals("locked_tests satisfied, build_unchanged satisfied, scenarios not run, must_stay_true not run, witness not run"));
        check("mandate: the mandate's own file is not counted against the scope", !first.contains("docs/mandates/fix.json"));
        check("mandate: locked tests and build files are read from git", first.contains("satisfied locked tests are the files the mandate names (1)   [read from git]")
                && first.contains("satisfied build files and test configuration are unchanged   [read from git]"));
        check("mandate: scenarios, what must stay true and the change's own tests are results of the change's test run",
                first.contains("satisfied scenarios found, ran and passed: 1 of 1   [from the change's own test run]")
                && first.contains("satisfied what must stay true passes before and after: 1 of 1")
                && first.contains("1 fails before it and passes after it (0 approved with the mandate, 1 written with the change)"));
        check("mandate: every verdict says what it does not say", first.contains("that the change is correct") && first.contains("approved before the work"));

        write(repo, "docs/mandates/drafted.json", """
                {
                  "intent": "The fix is applied",
                  "mustStayTrue": [ { "is": "the old behaviour holds", "test": "tests/keep.t" } ],
                  "scope": { "paths": ["prod.txt", "tests/**", "docs/mandates/fix.json"] },
                  "oracle": { "scenarios": ["tests/fix.t#fixed"] }
                }
                """);
        String drafting = draft("drafted");
        String draftedText = Files.readString(repo.resolve("docs/mandates/drafted.json"));
        check("mandate draft: it locks the test that must stay true at the blob the verdict reads", code == 0 && drafting.contains("It is not approved")
                && draftedText.contains("\"tests/keep.t\": \"" + keep + "\""));
        String byTool = verdictOf("drafted");
        check("mandate draft: the verdict of a mandate it finished is the verdict of the same mandate written by hand", evidence(byTool).equals(evidence(first))
                && byTool.contains("satisfied locked tests are the files the mandate names (1)") && byTool.contains("Scope     AMENDED") && byTool.contains("not approved"));
        Deque<String> draftAnswers = new ArrayDeque<>(List.of("the old behaviour breaks", "1", "drafted"));
        int draftApproved;
        try {
            draftApproved = MandateCli.approve(repo, "drafted", q -> draftAnswers.poll(), new PrintStream(new ByteArrayOutputStream(), false, StandardCharsets.UTF_8));
        } catch (sdlc.core.UsageException e) {
            draftApproved = -1;
        }
        SelfApproval.Record draftRecord = SelfApproval.of(repo, "drafted");
        check("mandate draft: a person approves what it finished, and the verdict then finds the change inside it", draftApproved == 0 && draftRecord != null
                && draftRecord.blob().equals(Mandate.blobId(repo, "drafted")) && verdictOf("drafted").contains("Scope     INSIDE"));
        String approvedDraft = Files.readString(repo.resolve("docs/mandates/drafted.json"));
        check("mandate draft: run on the approved mandate, it changes nothing", draft("drafted").contains("already approved") && code == 0
                && Files.readString(repo.resolve("docs/mandates/drafted.json")).equals(approvedDraft));
        Files.delete(repo.resolve("docs/mandates/drafted.json"));

        ByteArrayOutputStream said = new ByteArrayOutputStream();
        String draftText = Files.readString(repo.resolve("docs/mandates/fix.json"));
        Deque<String> slow = new ArrayDeque<>(List.of("it breaks", "1", "fix"));
        ByteArrayOutputStream swapped = new ByteArrayOutputStream();
        int raced = MandateCli.approve(repo, "fix", q -> {
            try {
                if (slow.size() == 1) Files.writeString(repo.resolve("docs/mandates/fix.json"), draftText.replace("\"tests/**\"", "\"tests/**\", \"**\""));
            } catch (IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
            return slow.poll();
        }, new PrintStream(swapped, true, StandardCharsets.UTF_8));
        check("mandate: a mandate that changes while the person decides is not approved",
                raced == 1 && swapped.toString(StandardCharsets.UTF_8).replace("\r\n", "\n").contains("changed while you were deciding") && SelfApproval.of(repo, "fix") == null);
        Files.writeString(repo.resolve("docs/mandates/fix.json"), draftText);

        Deque<String> answers = new ArrayDeque<>(List.of("the fix is applied twice", "1", "fix"));
        StringBuilder order = new StringBuilder();
        boolean[] blind = {true};
        int approved = MandateCli.approve(repo, "fix", q -> {
            String shown = said.toString(StandardCharsets.UTF_8).replace("\r\n", "\n");
            if (order.length() == 0) blind[0] = !shown.contains("The fix is applied") && !shown.contains("May change");
            order.append(shown.contains("May change") ? "card;" : "blind;");
            return answers.poll();
        }, new PrintStream(said, true, StandardCharsets.UTF_8));
        check("mandate: the approver is asked how it fails before the card is shown", approved == 0 && order.toString().startsWith("blind;card;"));
        check("mandate: and before anything of the draft, its intent included", blind[0]);
        check("mandate: the approver's sentence is written into the mandate", Mandate.load(repo, "fix").failsIf().equals("the fix is applied twice"));
        SelfApproval.Record rec = SelfApproval.of(repo, "fix");
        check("mandate: the approval names the blob that was approved and the test that covers the sentence",
                rec != null && rec.blob().equals(Mandate.blobId(repo, "fix")) && rec.covers().equals("tests/fix.t#fixed"));
        check("mandate: the approval is kept outside the working tree", Proc.run(repo, "git", "status", "--porcelain").out().lines().noneMatch(l -> l.contains("approval")));
        check("mandate: and so are the saved verdicts", Proc.run(repo, "git", "status", "--porcelain", "-uall").out().lines().noneMatch(l -> l.contains("verdict")));
        String inside = verdict();
        check("mandate: an approved mandate and a change inside it give scope INSIDE", inside.contains("Scope     INSIDE") && inside.contains("their own approval, recorded on this machine") && code == 0);
        check("mandate: and the saved verdict says INSIDE", "INSIDE".equals(lastSaved(repo).get("scope")));
        cannotSave(repo, inside);

        String enabled = strict();
        check("mandate: current approval and complete evidence pass together", code == 0 && enabled.contains("INSIDE") && enabled.contains("1 fails before"));
        acceptance(repo);
        savedStates(repo);
        cutOff(repo);

        write(repo, "elsewhere.txt", "x\n");
        String outside = verdict();
        check("mandate: a file outside the paths gives scope OUTSIDE and fails", outside.contains("Scope     OUTSIDE") && outside.contains("            elsewhere.txt") && code == 1);
        check("mandate: and the saved verdict says OUTSIDE and exit 1", "OUTSIDE".equals(lastSaved(repo).get("scope")) && Double.valueOf(1).equals(lastSaved(repo).get("exit")));
        check("mandate: required scope blocks project execution outside the plan", strict().contains("Project tests were not started") && code == 1);
        Files.delete(repo.resolve("elsewhere.txt"));

        String approvedText = Files.readString(repo.resolve("docs/mandates/fix.json"));
        write(repo, "docs/mandates/fix.json", approvedText.replace("The fix is applied", "The fix is applied, and more"));
        String edited = verdict();
        check("mandate: a mandate edited after approval is AMENDED", edited.contains("Scope     AMENDED") && edited.contains("edited since it was approved"));
        check("mandate: an edit invalidates a required approval", strict().contains("edited since") && code == 1);
        write(repo, "docs/mandates/fix.json", approvedText);

        write(repo, "tests/keep.t", "stays: pass\nextra: pass\n");
        String locked = verdict();
        check("mandate: a changed locked test violates the first obligation", locked.contains("violated  locked tests are the files the mandate names") && locked.contains("tests/keep.t is not the file the mandate names") && code == 1);
        write(repo, "tests/keep.t", "stays: pass\n");

        // a link whose target text is the locked test's bytes has the same blob id, but it is not that file
        Path lockedFile = repo.resolve("tests/keep.t");
        try {
            Files.delete(lockedFile);
            Files.createSymbolicLink(lockedFile, Path.of("stays: pass\n"));
            String linked = verdict();
            check("mandate: a locked test replaced by a link with the same blob id violates the first obligation, which says it is a link",
                    linked.contains("violated  locked tests are the files the mandate names") && linked.contains("tests/keep.t is a link, not a file") && code == 1);
        } catch (UnsupportedOperationException | IOException | java.nio.file.InvalidPathException e) {
            System.out.println("(the self test of a locked test replaced by a link was not run: this file system makes no such link: " + e.getMessage() + ")");
        } finally {
            Files.deleteIfExists(lockedFile);
            write(repo, "tests/keep.t", "stays: pass\n");
        }
        if (lockedFile.toFile().setExecutable(true) && Files.isExecutable(lockedFile)) {
            String executable = verdict();
            check("mandate: a locked test made executable is still the file the mandate names: its bytes are the same",
                    executable.contains("satisfied locked tests are the files the mandate names"));
        }
        lockedFile.toFile().setExecutable(false);

        write(repo, "tests/package.json", "{}\n");
        String build = verdict();
        check("mandate: a changed build file violates the second obligation and makes the test results unknown",
                build.contains("violated  build files and test configuration are unchanged") && build.contains("tests/package.json")
                && build.contains("unknown   scenarios found, ran and passed") && build.contains("the build changed, so no test result of this run can be relied on") && code == 1);
        Files.delete(repo.resolve("tests/package.json"));
        write(repo, "web/vite.config.ts", "export default {}\n");
        check("mandate: the configuration vitest reads by default is a build file too", verdict().contains("violated  build files and test configuration are unchanged"));
        Files.delete(repo.resolve("web/vite.config.ts"));
        Files.delete(repo.resolve("web"));
        runnerConfiguration(repo);

        write(repo, "tests/fix.t", "fixed: fail\n");
        String failing = verdict();
        check("mandate: a failing scenario is violated", failing.contains("violated  scenarios found, ran and passed: 0 of 1") && code == 1);
        write(repo, "tests/fix.t", "fixed: fail-retried\n");
        String spent = verdict();
        check("mandate: a scenario that failed every time the build ran it is violated", spent.contains("violated  scenarios found, ran and passed: 0 of 1") && code == 1);
        write(repo, "tests/fix.t", "fixed: pass-retried\n");
        String again = verdict();
        check("mandate: a scenario that passed only when the build ran it again is unknown, not passed",
                again.contains("unknown   scenarios found, ran and passed: 0 of 1") && again.contains("gave different results when the build ran it again"));
        write(repo, "tests/fix.t", "fixed: needs fixed\nretries not said\n");
        String untold = verdict();
        check("mandate: a scenario that passed in a run that does not say whether it passed at the first try is unknown, not passed",
                untold.contains("unknown   scenarios found, ran and passed: 0 of 1") && code == 0);
        write(repo, "tests/fix.t", "one(a) > fixed: needs fixed\none(b) > fixed: needs fixed\n");
        String twoHomes = verdict();
        check("mandate: a scenario name that fits two tests of one file names neither", twoHomes.contains("unknown   scenarios found, ran and passed: 0 of 1") && twoHomes.contains("more than one test has that name"));
        write(repo, "tests/fix.t", "fixed: needs fixed\nfixed: pass\n");
        String twins = verdict();
        check("mandate: nor does a name that two tests report alike", twins.contains("unknown   scenarios found, ran and passed: 0 of 1"));
        write(repo, "tests/fix.t", "other: pass\n");
        String missing = verdict();
        check("mandate: a scenario that is not found is unknown, not passed", missing.contains("unknown   scenarios found, ran and passed: 0 of 1") && missing.contains("was not found among the tests that ran"));
        write(repo, "docs/mandates/norunner.json", """
                {
                  "mandate": "v0",
                  "id": "norunner",
                  "intent": "A scenario this version has no runner for",
                  "scope": { "paths": ["prod.txt", "tests/**", "docs/mandates/**"] },
                  "oracle": { "scenarios": ["tests/example.py#works"] }
                }
                """);
        String noRunner = verdictOf("norunner");
        check("mandate: a scenario in a file no runner owns is unknown and says so, with no run to read",
                noRunner.contains("unknown   scenarios found, ran and passed: 0 of 1") && noRunner.contains("tests/example.py#works has no runner in this version, or does not exist"));
        Files.delete(repo.resolve("docs/mandates/norunner.json"));
        write(repo, "tests/fix.t", "fixed: throws-unless fixed java.lang.NullPointerException\n");
        String thrown = verdict();
        check("mandate: a test that throws before the change and passes after it satisfies the witness, said with the exception it threw",
                thrown.contains("satisfied the change's own tests: 1 fails before it and passes after it (0 approved with the mandate, 1 written with the change; 1 of them by an "
                        + "exception, not by a check)   [from the change's own test run]")
                && thrown.contains("tests/fix.t  fixed: fails before by an exception, not by a check (threw NullPointerException before the change), passes after (a test written with "
                        + "the change)") && !thrown.contains("could not be judged") && code == 0);
        write(repo, "tests/fix.t", "fixed: needs fixed\ncrash: throws-unless fixed java.lang.IllegalArgumentException\n");
        String both = verdict();
        check("mandate: and is counted beside a test that fails by a check",
                both.contains("satisfied the change's own tests: 2 fail before it and pass after it (0 approved with the mandate, 2 written with the change; 1 of them by an "
                        + "exception, not by a check)") && both.contains("tests/fix.t  fixed: fails before, passes after (a test written with the change)") && code == 0);
        write(repo, "tests/fix.t", "fixed: throws-unless fixed java.lang.NoSuchMethodError\n");
        String absent = verdict();
        check("mandate: a test that throws before the change because the code it calls did not exist does not satisfy the witness",
                absent.contains("unknown   the change's own tests: 0 fail before it and pass after it   [") && absent.contains("1 of the change's tests could not be judged")
                && !absent.contains("by an exception") && code == 0);
        write(repo, "tests/fix.t", "fixed: jsthrows-unless fixed TypeError tests/fix.t:3:5 (0 , twice) is not a function\n");
        String notThere = verdict();
        check("mandate: a test whose call before the change met a TypeError of a thing that is not a function, thrown in the test, does not satisfy the witness",
                notThere.contains("unknown   the change's own tests: 0 fail before it and pass after it   [") && notThere.contains("1 of the change's tests could not be judged")
                && !notThere.contains("by an exception") && code == 0);
        write(repo, "tests/fix.t", "fixed: jsthrows-unless fixed TypeError Module.deep~src/calc.js:10:14 Cannot read properties of null (reading 'y')\n");
        String inCode = verdict();
        check("mandate: one thrown inside the code under test counts as sensitive, said with the exception it threw",
                inCode.contains("satisfied the change's own tests: 1 fails before it and passes after it (0 approved with the mandate, 1 written with the change; 1 of them by an "
                        + "exception, not by a check)") && inCode.contains("(threw TypeError before the change)") && code == 0);
        write(repo, "tests/fix.t", "fixed: needs fixed\n");

        write(repo, "tests/newer.t", "twice: folder-needs fixed\n");
        String beside = verdict();
        check("mandate: what must stay true is run before the change on the base with only its own file over it: a new test of the change that does not compile there "
                + "does not make it fail", beside.contains("satisfied what must stay true passes before and after: 1 of 1") && !beside.contains("does not describe what was true"));
        Files.delete(repo.resolve("tests/newer.t"));
        write(repo, "tests/held.t", "kept: folder-needs fixed\n");
        String held = Proc.run(repo, "git", "hash-object", "--", "tests/held.t").out().strip();
        write(repo, "docs/mandates/pair.json", """
                {
                  "mandate": "v0",
                  "id": "pair",
                  "intent": "Two things stay true",
                  "mustStayTrue": [ { "is": "it stays", "test": "tests/keep.t" }, { "is": "it is held", "test": "tests/held.t" } ],
                  "scope": { "paths": ["prod.txt", "tests/**", "docs/**"] },
                  "oracle": { "scenarios": ["tests/fix.t#fixed"], "locked": { "tests/keep.t": "%s", "tests/held.t": "%s" } }
                }
                """.formatted(keep, held));
        String pair = verdictOf("pair");
        check("mandate: tests that must stay true and do not compile together before the change are run each alone there: the one that compiles holds, the other is violated",
                pair.contains("violated  what must stay true passes before and after: 1 of 2") && pair.contains("\"it is held\": tests/held.t does not compile on the code before the "
                        + "change, as the change has it (run alone, as the tests that must stay true did not compile or load together there), so it does not describe what was true")
                && !pair.contains("\"it stays\""));
        StringBuilder many = new StringBuilder(), lockedMany = new StringBuilder();
        for (int i = 1; i <= 9; i++) {
            write(repo, "tests/many" + i + ".t", "m" + i + ": folder-needs fixed\n");
            many.append(i == 1 ? "" : ", ").append("{ \"is\": \"m").append(i).append(" holds\", \"test\": \"tests/many").append(i).append(".t\" }");
            lockedMany.append(", \"tests/many").append(i).append(".t\": \"").append(Proc.run(repo, "git", "hash-object", "--", "tests/many" + i + ".t").out().strip()).append('"');
        }
        write(repo, "docs/mandates/pair.json", """
                {
                  "mandate": "v0",
                  "id": "pair",
                  "intent": "Many things stay true",
                  "mustStayTrue": [ %s ],
                  "scope": { "paths": ["prod.txt", "tests/**", "docs/**"] },
                  "oracle": { "scenarios": ["tests/fix.t#fixed"], "locked": { "tests/keep.t": "%s"%s } }
                }
                """.formatted(many, keep, lockedMany));
        List<List<String>> commands = new ArrayList<>();
        Proc.watch(commands::add);
        try {
            String locks = report(Map.of("mandate", "pair", "no-run", "true"));
            check("mandate: a single listing of the head tree supplies every locked file",
                    locks.contains("satisfied locked tests are the files the mandate names (10)")
                    && commands.stream().noneMatch(c -> c.contains("ls-tree") && c.get(c.size() - 1).startsWith("tests/")));
        } finally {
            Proc.watch(null);
        }
        String manyOut = verdictOf("pair");
        check("mandate: more than eight of them that do not compile together are not run alone, and are unknown with the reason",
                manyOut.contains("unknown   what must stay true passes before and after: 0 of 9") && manyOut.contains("\"m9 holds\": tests/many9.t does not compile or load beside the "
                        + "other tests that must stay true, and more than 8 did not, so none was run alone before the change"));
        Files.delete(repo.resolve("tests/many9.t"));
        String eight = Files.readString(repo.resolve("docs/mandates/pair.json")).replace(", { \"is\": \"m9 holds\", \"test\": \"tests/many9.t\" }", "")
                .replaceAll(", \"tests/many9.t\": \"[0-9a-f]+\"", "");
        write(repo, "docs/mandates/pair.json", eight);
        commands.clear();
        Proc.watch(commands::add);
        String eightOut;
        try {
            eightOut = verdictOf("pair");
        } finally {
            Proc.watch(null);
        }
        check("mandate: the eight separate runs do not read every other test from git again to check its presence",
                commands.stream().filter(c -> c.contains("ls-tree") && c.contains("--name-only") && c.get(c.size() - 1).startsWith("tests/many")).count() <= 8);
        check("mandate: a failure before the change uses the entries already read for the locked tests",
                commands.stream().noneMatch(c -> c.contains("ls-tree") && !c.contains("--name-only") && c.get(c.size() - 1).startsWith("tests/many")));
        check("mandate: eight of them that do not compile together are each run alone",
                eightOut.contains("violated  what must stay true passes before and after: 0 of 8") && eightOut.contains("\"m8 holds\": tests/many8.t does not compile on the code before "
                        + "the change, as the change has it (run alone,") && !eightOut.contains("none was run alone"));
        for (int i = 1; i <= 8; i++) Files.delete(repo.resolve("tests/many" + i + ".t"));
        write(repo, "tests/keep.t", "stays: folder-needs fixed\n");
        write(repo, "tests/held.t", "kept: pass\n");
        write(repo, "docs/mandates/pair.json", """
                {
                  "mandate": "v0",
                  "id": "pair",
                  "intent": "Two things stay true",
                  "mustStayTrue": [ { "is": "it stays", "test": "tests/keep.t" }, { "is": "it is held", "test": "tests/held.t" } ],
                  "scope": { "paths": ["prod.txt", "tests/**", "docs/**"] },
                  "oracle": { "scenarios": ["tests/fix.t#fixed"], "locked": { "tests/keep.t": "%s", "tests/held.t": "%s" } }
                }
                """.formatted(keep, Proc.run(repo, "git", "hash-object", "--", "tests/held.t").out().strip()));
        String editedPair = verdictOf("pair");
        check("mandate: a test that must stay true run alone before the change has the others there as the base has them, not as the change edited them",
                editedPair.contains("violated  what must stay true passes before and after: 1 of 2") && editedPair.contains("\"it stays\": tests/keep.t does not compile on the code before the "
                        + "change, as the change has it (run alone,") && !editedPair.contains("\"it is held\""));
        write(repo, "tests/keep.t", "stays: pass\n");
        Files.delete(repo.resolve("docs/mandates/pair.json"));
        Files.delete(repo.resolve("tests/held.t"));
        write(repo, "tests/keep.t", "stays: needs fixed\n");
        String asChanged = verdict();
        check("mandate: a test that must stay true, edited so that it fails on the base, is said to fail there as the change has it",
                asChanged.contains("violated  what must stay true passes before and after: 0 of 1") && asChanged.contains("\"the old behaviour holds\": tests/keep.t fails on the code "
                        + "before the change, as the change has it, so it does not describe what was true") && code == 1);
        write(repo, "tests/keep.t", "stays: fails-later fixed\n");
        String laterKept = verdict();
        check("mandate: a test that must stay true and fails in any run after the change fails after it, said with the runs",
                laterKept.contains("violated  what must stay true passes before and after: 0 of 1") && laterKept.contains("tests/keep.t fails after the change (in 1 of 2 runs after "
                        + "the change)") && code == 1);
        write(repo, "tests/keep.t", "stays: pass\n");
        write(repo, "tests/fix.t", "fixed: fails-later fixed\n");
        String later = verdict();
        check("mandate: a scenario that passes in the run of the mandate's tests and fails in a later run after the change is violated, said with the runs",
                later.contains("violated  scenarios found, ran and passed: 0 of 1") && later.contains("tests/fix.t#fixed fails: expected something else (in 1 of 2 runs after the "
                        + "change)") && code == 1);
        write(repo, "tests/fix.t", "tests/fix.t: jsthrows-unless never Error - Cannot find module './twice.js' imported from 'tests/fix.t'\n");
        String unloaded = verdict();
        check("mandate: a scenario whose file does not load after the change (vitest's one failed case named after the file) is violated, and the line says it did not load",
                unloaded.contains("violated  scenarios found, ran and passed: 0 of 1") && unloaded.contains("tests/fix.t#fixed is in a file that did not load (Cannot find module "
                        + "'./twice.js' imported from 'tests/fix.t')") && code == 1);
        write(repo, "docs/mandates/whole.json", "{\"mandate\":\"v0\",\"id\":\"whole\",\"intent\":\"The file runs\",\"scope\":{\"paths\":[\"tests/**\",\"prod.txt\",\"docs/**\"]},"
                + "\"oracle\":{\"scenarios\":[\"tests/fix.t\"]}}");
        String wholeUnloaded = verdictOf("whole");
        check("mandate: and so is a whole file named as a scenario that does not load", wholeUnloaded.contains("violated  scenarios found, ran and passed: 0 of 1")
                && wholeUnloaded.contains("tests/fix.t did not load (Cannot find module './twice.js'"));
        Files.delete(repo.resolve("docs/mandates/whole.json"));
        write(repo, "tests/fix.t", "tests/fix.t: jsthrows-unless never Error - No test suite found in file /work/tests/fix.t\n");
        String empty = verdict();
        check("mandate: a scenario named in a file that loads and holds no test is not found, not violated",
                empty.contains("unknown   scenarios found, ran and passed: 0 of 1") && empty.contains("tests/fix.t#fixed was not found among the tests that ran"));
        write(repo, "tests/fix.t", "tests/fix.t: fails-with fixed\na test titled like its file\n");
        String titled = verdict();
        check("mandate: a failed test titled like its file is not a file that did not load: a scenario that names another test of it is not found",
                titled.contains("unknown   scenarios found, ran and passed: 0 of 1") && titled.contains("tests/fix.t#fixed was not found among the tests that ran")
                && !titled.contains("did not load"));
        write(repo, "tests/fix.t", "tests/fix.t: pass\n");
        String passing = verdict();
        check("mandate: nor is a passing case named after its file", passing.contains("unknown   scenarios found, ran and passed: 0 of 1") && !passing.contains("did not load"));
        write(repo, "tests/fix.t", "fixed: breaks-once fixed\n");
        String firstRun = verdict();
        check("mandate: a scenario that fails only in the run of the mandate's tests is violated, said with the runs",
                firstRun.contains("violated  scenarios found, ran and passed: 0 of 1") && firstRun.contains("tests/fix.t#fixed fails: expected something else (in 1 of 2 runs after the change)"));
        write(repo, "tests/fix.t", "fixed: fails-call 3 fixed\n");
        String third = report(Map.of("mandate", "fix", "selftest-runner", "true", "runs", "2"));
        check("mandate: and so is one that fails only in a repeat run the witness made after the change",
                third.contains("violated  scenarios found, ran and passed: 0 of 1") && third.contains("tests/fix.t#fixed fails: expected something else (in 1 of 3 runs after the change)"));
        write(repo, "tests/fix.t", "fixed: needs fixed\n");
        Files.delete(repo.resolve("tests/keep.t"));
        String keptGone = verdict();
        check("mandate: a test that must stay true that the change deletes is unknown, and the line says the change deleted it",
                keptGone.contains("unknown   what must stay true passes before and after: 0 of 1") && keptGone.contains("\"the old behaviour holds\": tests/keep.t was deleted by the change, "
                        + "so it does not run after it") && keptGone.contains("tests/keep.t is gone"));
        write(repo, "tests/keep.t", "stays: pass\n");

        String jvm = "tests/jvm/demo/HalfTest.java", jvmKeep = "tests/jvm/demo/KeepTest.java";
        write(repo, jvm, "package demo;\n\n: fails-with fixed\nzero: pass-without fixed\n");
        write(repo, jvmKeep, "package demo;\n\n: needs fixed\nkept: pass\n");
        String jvmLock = Proc.run(repo, "git", "hash-object", "--", jvmKeep).out().strip();
        write(repo, "docs/mandates/setup.json", """
                {
                  "mandate": "v0",
                  "id": "setup",
                  "intent": "The set-up holds",
                  "mustStayTrue": [ { "is": "it is kept", "test": "%s" } ],
                  "scope": { "paths": ["prod.txt", "tests/**", "docs/**"] },
                  "oracle": { "scenarios": ["%s#zero", "%s"], "locked": { "%s": "%s" } }
                }
                """.formatted(jvmKeep, jvm, jvm, jvmKeep, jvmLock));
        String setUp = verdictOf("setup");
        check("mandate: a JVM scenario whose class stops in its set-up after the change is violated, by name and as a whole file, and the line says the class ran none of its tests",
                setUp.contains("violated  scenarios found, ran and passed: 0 of 2") && setUp.contains(jvm + "#zero is in a class that stopped in its set-up (AssertionError: expected "
                        + "something else), so the class ran none of its tests") && setUp.contains(jvm + " stopped in its set-up (AssertionError: expected something else), so the "
                        + "class ran none of its tests"));
        check("mandate: a test that must stay true whose class stops in its set-up before the change does not describe what was true",
                setUp.contains("violated  what must stay true passes before and after: 0 of 1") && setUp.contains("\"it is kept\": " + jvmKeep + " stopped in its set-up (AssertionError: "
                        + "expected something else) on the code before the change, as the change has it, so it does not describe what was true"));
        write(repo, jvm, "package demo;\n\ninitializationError: fails-with fixed\nzero: pass-without fixed\n");
        write(repo, jvmKeep, "package demo;\n\n: fails-with fixed\nkept: pass-without fixed\n");
        write(repo, "docs/mandates/setup.json", Files.readString(repo.resolve("docs/mandates/setup.json")).replace(jvmLock,
                Proc.run(repo, "git", "hash-object", "--", jvmKeep).out().strip()));
        String init = verdictOf("setup");
        check("mandate: so is one that JUnit 4 reports as initializationError", init.contains(jvm + "#zero is in a class that stopped in its set-up"));
        check("mandate: and a test that must stay true whose class stops in its set-up after the change fails after it, said so",
                init.contains("\"it is kept\": " + jvmKeep + " stopped in its set-up after the change (AssertionError: expected something else)"));
        write(repo, jvm, "package demo;\n\n: skip\nzero: skip\n");
        String skippedClass = verdictOf("setup");
        check("mandate: a class skipped whole is not a set-up that failed: its scenario stays unknown", skippedClass.contains(jvm + "#zero is skipped")
                && !skippedClass.contains(jvm + "#zero is in a class that stopped"));
        write(repo, "docs/mandates/setupone.json", "{\"mandate\":\"v0\",\"id\":\"setupone\",\"intent\":\"The set-up holds\",\"scope\":{\"paths\":[\"tests/**\",\"prod.txt\",\"docs/**\"]},"
                + "\"oracle\":{\"scenarios\":[\"" + jvm + "#zero\"]}}");
        write(repo, jvm, "package demo;\n\n: fails-with fixed\nzero: pass-without fixed\n");
        String byName = verdictOf("setupone");
        check("mandate: by name alone, a scenario whose class stops in its set-up after the change is violated", byName.contains("violated  scenarios found, ran and passed: 0 of 1")
                && byName.contains(jvm + "#zero is in a class that stopped in its set-up"));
        write(repo, jvm, "package demo;\n\n: skip\n");
        String ignoredClass = verdictOf("setupone");
        check("mandate: a class skipped whole that reports one skipped case with no name (JUnit 4's @Ignore) stays unknown: its scenario is not found",
                ignoredClass.contains("unknown   scenarios found, ran and passed: 0 of 1") && ignoredClass.contains(jvm + "#zero was not found among the tests that ran"));
        Files.delete(repo.resolve("docs/mandates/setupone.json"));
        Files.delete(repo.resolve(jvm));
        Files.delete(repo.resolve(jvmKeep));
        Files.delete(repo.resolve("docs/mandates/setup.json"));

        write(repo, "tests/other.t", "on: skip\n");
        String weakened = verdict();
        check("mandate: a test that ran before the change and is skipped now violates the witness, and so does the test gone beside it: both counted, in one line",
                weakened.contains("violated  the change's own tests: 1 fails before it and passes after it") && weakened.contains("; at least 2 ran before it and do not run now   [")
                && weakened.contains("tests/other.t: the file as it was passed 2 of its tests, and after the change it runs 0: at least 2 tests that ran before the change do not run now "
                        + "(no longer reported: goes; skipped now under a name that ran before: on)") && code == 1);
        check("mandate: and nothing of that file is left could not be judged", !weakened.contains("could not be judged"));
        write(repo, "tests/other.t", "on: pass\n");
        String gone = verdict();
        check("mandate: a test that is gone, said of its file, violates the witness", gone.contains("violated  the change's own tests") && gone.contains("tests/other.t: the file as it "
                + "was passed 2 of its tests, and after the change it runs 1: at least 1 test that ran before the change does not run now (no longer reported: goes)") && code == 1);
        write(repo, "tests/other.t", "on: pass\nreturns: pass\n");
        String renamed = verdict();
        check("mandate: a test renamed leaves the witness unknown, not violated", renamed.contains("unknown   the change's own tests: 1 fails before it and passes after it")
                && renamed.contains("2 of the change's tests could not be judged") && !renamed.contains("it is gone") && code == 0);
        write(repo, "tests/other.t", "arrives: pass\non: pass\n");
        String replaced = verdict();
        check("mandate: and so does a test deleted and another written in its stead", replaced.contains("unknown   the change's own tests: 1 fails before it and passes after it")
                && replaced.contains("2 of the change's tests could not be judged") && !replaced.contains("does not test the change") && code == 0);
        write(repo, "tests/other.t", "on: pass\ngoes: pass\n");
        write(repo, "tests/hurt.t", "guarded: pass\n");
        String hurt = verdict();
        check("mandate: an old test that the change breaks and takes out of the way violates the witness", hurt.contains("violated  the change's own tests")
                && hurt.contains("tests/hurt.t  guards: passed before the change; as the test was, on the code after the change guards fails: expected something else") && code == 1);
        write(repo, "tests/hurt.t", "guards anew: needs fixed\n");
        String rewritten = verdict();
        check("mandate: an old test the change breaks, renamed and rewritten as a sensitive test, leaves the witness unknown, not violated",
                rewritten.contains("unknown   the change's own tests: 2 fail before it and pass after it") && rewritten.contains("could not be judged")
                && !rewritten.contains("violated  the change's own tests") && code == 0);
        write(repo, "tests/hurt.t", "guards: fails-with fixed\n");

        write(repo, "tests/three.t", "z: pass\n");
        String twoRemoved = verdict();
        check("mandate: two tests removed are counted as two", twoRemoved.contains("violated  the change's own tests: 1 fails before it and passes after it (0 approved with the mandate, "
                + "1 written with the change); at least 2 ran before it and do not run now   [") && code == 1);
        write(repo, "tests/three.t", "x: pass\ny: pass\nz: pass\n");
        write(repo, "tests/other.t", "on: skip\ngoes: skip\n");
        String twoOff = verdict();
        check("mandate: two tests switched off are counted as two", twoOff.contains("written with the change); at least 2 ran before it and do not run now   [") && code == 1);
        write(repo, "tests/other.t", "on: pass\ngoes: pass\nnew one: pass\nnew two: pass\n");
        String twoIdle = verdict();
        check("mandate: two new tests that pass on both sides are counted as two", twoIdle.contains("written with the change); at least 2 new tests pass on both sides   [") && code == 1);
        write(repo, "tests/other.t", "on: pass\ngoes: pass\n");
        write(repo, "tests/hurts.t", "a again: pass\nb again: pass\nc again: needs fixed\nd: pass\n");
        String twoTaken = verdict();
        check("mandate: two old tests taken out of the way are counted as two", twoTaken.contains("; at least 2 passed before it, fail on it as they were and were taken out of the way   [")
                && code == 1);
        write(repo, "tests/hurts.t", "a: fails-with fixed\nb: fails-with fixed\nc: fails-with fixed\nd: pass\n");

        write(repo, "prod.txt", "v1\nfixed\nbroken\n");
        Files.writeString(repo.resolve("docs/mandates/fix.json"), approvedText);
        String noRun = report(Map.of("mandate", "fix", "no-run", "true"));
        check("mandate: --no-run reads git only and marks the rest not run", noRun.contains("not run   scenarios found, ran and passed") && noRun.contains("satisfied locked tests"));

        Deque<String> none = new ArrayDeque<>(List.of("it breaks search", "0", "fix"));
        check("mandate: approving with no covering test is allowed", MandateCli.approve(repo, "fix", q -> none.poll(), new PrintStream(new ByteArrayOutputStream(), false, StandardCharsets.UTF_8)) == 0);
        check("mandate: and every verdict then says the sentence is unresolved", verdict().contains("unresolved \"this fails if it breaks search\": the approver named no test that covers it"));
        check("mandate: and so does the saved verdict, as an obligation nobody checked", obligations(lastSaved(repo)).endsWith(", approval_concern unknown"));
        String asApproved = Files.readString(repo.resolve("docs/mandates/fix.json"));
        Files.writeString(repo.resolve("docs/mandates/fix.json"), asApproved + "\n");
        check("mandate: a mandate edited since that approval is not in force, so its sentence is not called unresolved",
                verdict().contains("Scope     AMENDED") && !verdict().contains("unresolved \"this fails if"));
        Files.writeString(repo.resolve("docs/mandates/fix.json"), asApproved);
        check("mandate: and with the approved text back the sentence is unresolved again", verdict().contains("unresolved \"this fails if it breaks search\""));
        Deque<String> blank = new ArrayDeque<>(List.of(""));
        check("mandate: an empty sentence approves nothing", MandateCli.approve(repo, "fix", q -> blank.poll(), new PrintStream(new ByteArrayOutputStream(), false, StandardCharsets.UTF_8)) == 1);
        Deque<String> wrongId = new ArrayDeque<>(List.of("it breaks", "1", "yes"));
        String before = Files.readString(repo.resolve("docs/mandates/fix.json"));
        check("mandate: anything but the id cancels, and the file is left as it was",
                MandateCli.approve(repo, "fix", q -> wrongId.poll(), new PrintStream(new ByteArrayOutputStream(), false, StandardCharsets.UTF_8)) == 1 && Files.readString(repo.resolve("docs/mandates/fix.json")).equals(before));
        check("mandate: an id that is not a mandate is refused", Asserts.throwsUsage(() -> Check.run(Map.of("mandate", "../x"))));

        write(repo, "tests/reg.t", "holds: needs more\n");
        commit(repo, "everything so far, and a test that the base does not pass");
        String reg = Proc.run(repo, "git", "hash-object", "--", "tests/reg.t").out().strip();
        write(repo, "docs/mandates/prodonly.json", """
                {
                  "mandate": "v0",
                  "id": "prodonly",
                  "intent": "More is added",
                  "mustStayTrue": [ { "is": "this held before", "test": "tests/reg.t" } ],
                  "scope": { "paths": ["prod.txt"] },
                  "oracle": { "scenarios": ["tests/reg.t"], "locked": { "tests/reg.t": "%s" } }
                }
                """.formatted(reg));
        write(repo, "prod.txt", Files.readString(repo.resolve("prod.txt")) + "more\n");
        String prodOnly = report(Map.of("mandate", "prodonly", "selftest-runner", "true", "runs", "1"));
        check("mandate: with only production code changed, a test that fails on the base is seen to fail before the change",
                prodOnly.contains("violated  what must stay true passes before and after: 0 of 1") && prodOnly.contains("fails before the change"));

        // the folder of mandates is itself a link to a folder outside the repository: the file in it is a plain file, reached through the link
        Path outsideDir = Files.createTempDirectory("sdlc-elsewhere-dir"), mandates = repo.resolve("docs/mandates"), kept = repo.resolve("docs/mandates.kept");
        try {
            Files.writeString(outsideDir.resolve("away.json"), Files.readString(mandates.resolve("prodonly.json")).replace("prodonly", "away"));
            Files.move(mandates, kept);
            try {
                Files.createSymbolicLink(mandates, outsideDir);
                String why = "";
                try {
                    Mandate.load(repo, "away");
                } catch (sdlc.core.UsageException e) {
                    why = e.getMessage();
                }
                check("mandate: a mandate reached through a linked folder that leaves the repository is refused", why.contains("is reached through a link that leaves the repository"));
            } finally {
                Files.deleteIfExists(mandates);
                Files.move(kept, mandates);
            }
        } catch (IOException | UnsupportedOperationException e) {
            if (Files.exists(kept) && !Files.exists(mandates)) Files.move(kept, mandates);
        } finally {
            Files.deleteIfExists(outsideDir.resolve("away.json"));
            Files.deleteIfExists(outsideDir);
        }

        Path outsideFile = Files.createTempFile("sdlc-elsewhere", ".json");
        try {
            Files.writeString(outsideFile, Files.readString(repo.resolve("docs/mandates/prodonly.json")).replace("prodonly", "linked"));
            Files.createSymbolicLink(repo.resolve("docs/mandates/linked.json"), outsideFile);
            check("mandate: a mandate that is a link is refused", Asserts.throwsUsage(() -> Mandate.load(repo, "linked")));
        } catch (IOException | UnsupportedOperationException e) {
        } finally {
            Files.deleteIfExists(repo.resolve("docs/mandates/linked.json"));
            Files.deleteIfExists(outsideFile);
        }
        StringBuilder paths = new StringBuilder();
        for (int i = 0; i < 22_000; i++) paths.append(i == 0 ? "" : ",").append("\"p/").append(i).append('"');
        write(repo, "docs/mandates/sizey.json", "{\"mandate\":\"v0\",\"id\":\"sizey\",\"intent\":\"Many paths\",\"scope\":{\"paths\":[" + paths + "]},\"oracle\":{\"scenarios\":[\"tests/fix.t#fixed\"]}}");
        String compact = Files.readString(repo.resolve("docs/mandates/sizey.json"));
        Deque<String> sizey = new ArrayDeque<>(List.of("it breaks", "0", "sizey"));
        ByteArrayOutputStream tooLarge = new ByteArrayOutputStream();
        check("mandate: a mandate that fits as written is read", Mandate.load(repo, "sizey").scopePaths().size() == 22_000);
        check("mandate: approval that would write a mandate too large to read approves nothing and leaves the file",
                MandateCli.approve(repo, "sizey", q -> sizey.poll(), new PrintStream(tooLarge, true, StandardCharsets.UTF_8)) == 1
                && tooLarge.toString(StandardCharsets.UTF_8).replace("\r\n", "\n").contains("would be larger than") && Files.readString(repo.resolve("docs/mandates/sizey.json")).equals(compact)
                && SelfApproval.of(repo, "sizey") == null);
        Files.delete(repo.resolve("docs/mandates/sizey.json"));

        write(repo, "tests/fx.t", "old shape: pass\n");
        commit(repo, "a fixture as one file");
        Files.delete(repo.resolve("tests/fx.t"));
        write(repo, "tests/fx.t/case.t", "new shape: pass\n");
        String reshaped = report(Map.of("mandate", "prodonly", "selftest-runner", "true", "runs", "1"));
        check("mandate: a fixture file turned into a folder does not stop the check", reshaped.contains("Evidence") && reshaped.contains("what must stay true"));
        Files.delete(repo.resolve("tests/fx.t/case.t"));
        Files.delete(repo.resolve("tests/fx.t"));
        write(repo, "tests/fx.t", "old shape: pass\n");

        write(repo, "tests/mv/a.t", "stays: pass\n");
        commit(repo, "a test file to move");
        write(repo, "docs/mandates/move.json", """
                {
                  "mandate": "v0",
                  "id": "move",
                  "intent": "A test file is moved",
                  "scope": { "paths": ["tests/**", "prod.txt", "docs/mandates/prodonly.json"] },
                  "oracle": { "scenarios": ["tests/reg.t"] }
                }
                """);
        Files.delete(repo.resolve("tests/mv/a.t"));
        write(repo, "tests/mv/b/a.t", "stays: pass\n");
        String movedOnly = report(Map.of("mandate", "move", "selftest-runner", "true", "runs", "1"));
        check("mandate: a test file only moved is said, and counts neither as new tests nor as tests that do not run now: the line is unknown (no sensitive test), not violated",
                movedOnly.contains("unknown   the change's own tests: 0 fail before it and pass after it   [from the change's own test run]")
                && movedOnly.contains("              tests/mv/b/a.t: moved from tests/mv/a.t (its lines are the same). Its tests are named after its path or its package, so the file "
                        + "as it was is compared with it by how many tests it reports and runs, not by their names: it reports as many tests as it had\n")
                && !movedOnly.contains("violated  the change's own tests"));
        Files.delete(repo.resolve("tests/mv/b/a.t"));
        write(repo, "tests/mv/a.t", "stays: pass\n");
        Files.delete(repo.resolve("tests/mv/a.t"));
        String deletedOnly = report(Map.of("mandate", "move", "selftest-runner", "true", "runs", "1"));
        check("mandate: a test file deleted is a test that ran and does not run now: the witness line is violated, with the file and the count",
                deletedOnly.contains("violated  the change's own tests") && deletedOnly.contains("tests/mv/a.t")
                && deletedOnly.contains("the file passed 1 of its tests before the change and was deleted: at least 1 test that ran before the change does not run now"));
        write(repo, "tests/mv/a.t", "stays: pass\n");
        String rows = "package a;\n\nimport real.Calc;\n\nadds: pass\nmore: pass-with real.Rows\n";
        write(repo, "tests/jvm/mv/a/RowsTest.java", rows);
        commit(repo, "a test class to move");
        Files.delete(repo.resolve("tests/jvm/mv/a/RowsTest.java"));
        write(repo, "tests/jvm/mv/b/RowsTest.java", rows.replace("package a;", "package b;").replace("import real.Calc;", "import real.Rows;"));
        String movedMore = report(Map.of("mandate", "move", "selftest-runner", "true", "runs", "1"));
        check("mandate: a test file moved that reports more tests than it had, the new one passing on both sides, is violated as for any new test that does",
                movedMore.contains("violated  the change's own tests: 0 fail before it and pass after it; at least 1 new test passes on both sides   [from the change's own test run]")
                && movedMore.contains("              tests/jvm/mv/b/RowsTest.java: the file reports 2 tests where it reported 1 as it was, at the path it had: at least 1 new test passes")
                && code == 1);
        Files.delete(repo.resolve("tests/jvm/mv/b/RowsTest.java"));
        write(repo, "tests/jvm/mv/a/RowsTest.java", rows);
        Files.delete(repo.resolve("docs/mandates/move.json"));

        Path elsewhere = Files.createTempDirectory("sdlc-elsewhere").toRealPath();
        Path sentinel = elsewhere.resolve("sub");
        try {
            Files.writeString(sentinel, "not ours\n");
            Files.createSymbolicLink(repo.resolve("tests/linked"), elsewhere);
            commit(repo, "a fixture folder that is a link");
            Files.delete(repo.resolve("tests/linked"));
            write(repo, "tests/linked/sub/case.t", "inside: pass\n");
            String overLink = report(Map.of("mandate", "prodonly", "selftest-runner", "true", "runs", "1"));
            check("mandate: preparing the checkout never removes a file behind a link", Files.isRegularFile(sentinel) && overLink.contains("Evidence"));
            Files.delete(repo.resolve("tests/linked/sub/case.t"));
            Files.delete(repo.resolve("tests/linked/sub"));
            Files.delete(repo.resolve("tests/linked"));
            Files.createSymbolicLink(repo.resolve("tests/linked"), elsewhere);
        } catch (IOException | UnsupportedOperationException e) {
        } finally {
            Files.deleteIfExists(sentinel);
            Files.deleteIfExists(elsewhere);
        }

        write(repo, "docs/mandates/odd.json", "{\"mandate\": \"v0\", \"id\": \"odd\", \"intent\": \"All is \u202ellew\u001b[2J\"}");
        PrintStream console = System.out;
        ByteArrayOutputStream listed = new ByteArrayOutputStream();
        System.setOut(new PrintStream(listed, true, StandardCharsets.UTF_8));
        try {
            MandateCli.run(new String[] {"mandate", "list"}, Map.of());
            MandateCli.run(new String[] {"mandate", "check", "odd"}, Map.of());
        } finally {
            System.setOut(console);
        }
        String shownList = listed.toString(StandardCharsets.UTF_8).replace("\r\n", "\n");
        check("mandate: the list and the diagnostics never print a direction mark or an escape of a file that is not valid",
                shownList.contains("odd") && shownList.contains("not valid") && shownList.indexOf('\u202e') < 0 && shownList.indexOf('\u001b') < 0);
        Files.delete(repo.resolve("docs/mandates/odd.json"));

        Path linked = Files.createTempDirectory("sdlc-linked").toRealPath();
        Files.delete(linked);
        git(repo, "worktree", "add", "-q", "--detach", linked.toString());
        try {
            Ctx.init(linked);
            Path store = linked.resolve(Proc.run(linked, "git", "rev-parse", "--git-path", "sdlc/mandate-approvals.json").out().strip()).normalize();
            Path hook = linked.resolve(Proc.run(linked, "git", "rev-parse", "--git-path", "hooks/pre-commit").out().strip()).normalize();
            check("guard: in a linked worktree the approval record lies outside the checkout", !store.startsWith(linked) && !hook.startsWith(linked));
            check("guard: a shell write to the approval record of a linked worktree is refused", Asserts.shell("echo '{}' > " + store).denied());
            check("guard: and one to its saved verdicts", Asserts.shell("echo '{}' >> " + store.resolveSibling("mandate-verdicts.jsonl")).denied());
            check("guard: also by a relative path", Asserts.shell("cp forged.json " + linked.relativize(store).toString().replace('\\', '/')).denied());
            check("guard: and a write to the repository's git hooks from a linked worktree", Asserts.shell("echo 'exit 0' > " + hook).denied());
            check("guard: and to the worktree's own git configuration", Asserts.shell("echo '[core] hooksPath=/tmp/none' > " + store.getParent().getParent().resolve("config.worktree")).denied());
            check("guard: and to the files that say where the git folder is", Asserts.shell("echo 'gitdir: /tmp/other' > .git").denied()
                    && Asserts.shell("echo /tmp/other > " + sdlc.util.Fs.parent(sdlc.util.Fs.parent(store)).resolve("commondir")).denied());
            Path shared = sdlc.util.Fs.parent(sdlc.util.Fs.parent(hook));
            check("guard: a copy of a tree onto the git folder itself is refused", Asserts.shell("cp -R prepared/. " + shared).denied() && Asserts.shell("mv " + shared + " " + shared + "-old").denied());
            check("guard: and onto a folder that holds it", Asserts.shell("cp -R prepared/. " + shared.getParent()).denied());
            check("guard: other files outside the checkout are judged as before", !Asserts.shell("echo x > " + linked.getParent().resolve("sdlc-elsewhere-note.txt")).denied());
        } finally {
            Ctx.init(repo);
            git(repo, "worktree", "remove", "--force", linked.toString());
        }

        String page = "{\"mandate\":\"v0\",\"id\":\"huge\",\"intent\":\"%s\",\"scope\":{\"paths\":[\"p\"]},\"oracle\":{\"scenarios\":[\"tests/fix.t#fixed\"]}}";
        write(repo, "docs/mandates/huge.json", page.formatted("x".repeat(256 * 1024)));
        String refusal = "";
        try {
            Mandate.load(repo, "huge");
        } catch (sdlc.core.UsageException e) {
            refusal = e.getMessage();
        }
        check("mandate: a mandate larger than a page is refused for its size", refusal.contains("is larger than 256 KB"));
        Files.delete(repo.resolve("docs/mandates/huge.json"));

        // pass B under a mandate: a test of an abstract test file of the change, judged in a file that extends it, is a test written with the change, though
        // the mandate locks that file unchanged
        // the link committed above would make every later change one whose test configuration may have changed
        Files.deleteIfExists(repo.resolve("tests/linked"));
        if (!Proc.run(repo, "git", "status", "--porcelain").out().isBlank()) commit(repo, "everything so far");
        write(repo, "tests/ab/base.t", "abstract\nzero: pass\n");
        write(repo, "tests/ab/one.t", "extends: tests/ab/base.t\nown: pass\n");
        commit(repo, "an abstract test file and a file that extends it");
        String one = Proc.run(repo, "git", "hash-object", "--", "tests/ab/one.t").out().strip();
        write(repo, "docs/mandates/heir.json", """
                {
                  "mandate": "v0",
                  "id": "heir",
                  "intent": "The abstract tests grow",
                  "scope": { "paths": ["prod.txt", "tests/ab/**"] },
                  "oracle": { "scenarios": ["tests/ab/one.t"], "locked": { "tests/ab/one.t": "%s" } }
                }
                """.formatted(one));
        write(repo, "prod.txt", Files.readString(repo.resolve("prod.txt")) + "grown\n");
        write(repo, "tests/ab/base.t", "abstract\nzero: pass\nhalves: needs grown\n");
        String heir = report(Map.of("mandate", "heir", "selftest-runner", "true", "runs", "1"));
        check("mandate: a test that fails before and passes after in a file that extends an abstract test file of the change is graded as written with the change, "
                + "never as approved with the mandate, though the mandate locks that file", heir.contains("tests/ab/one.t  halves: fails before, passes after (a test written with the change)")
                && heir.contains("(0 approved with the mandate, 1 written with the change)") && !heir.contains("(a test approved with the mandate)"));
        Check.throwAt("discovery");
        String failed;
        try {
            failed = report(Map.of("mandate", "heir", "selftest-runner", "true", "runs", "1"));
        } finally {
            Check.throwAt(null);
        }
        check("mandate: a line that pass B judged nothing is shown under the change's own tests",
                failed.contains("the test files that extend an abstract test file of the change: not judged, as looking for them failed (StackOverflowError)") && !failed.contains("halves"));
        write(repo, "tests/ab/base.t", "abstract\nchooses\nzero: pass\nhalves: needs grown\n");
        String chosen = report(Map.of("mandate", "heir", "selftest-runner", "true", "runs", "1"));
        check("mandate: where the build may choose its test classes itself, the file that extends the abstract file is not judged, so nothing of it is graded, and "
                + "the abstract file is counted among the change's tests that could not be judged, as on main", !chosen.contains("halves") && !chosen.contains("tests/ab/one.t")
                && chosen.contains("the change's own tests: 0 fail before it and pass after it") && chosen.contains("1 of the change's tests could not be judged"));
        git(repo, "reset", "-q", "--hard");
        git(repo, "clean", "-qfd");
    }

    private static int code;

    // Files that change how JUnit or Vite run the tests with no other build file changed, and files that only look like them.
    private static void runnerConfiguration(Path repo) throws IOException {
        List<String> config = List.of("junit-platform.properties", "tests/src/test/resources/junit-platform.properties",
                "src/test/resources/META-INF/services/org.junit.jupiter.api.extension.Extension", "META-INF/services/org.junit.platform.launcher.LauncherSessionListener",
                ".env", "web/.env.test", ".env.local", "web/.env.test.local", "src/test/resources/META-INF/services/javax.annotation.processing.Processor",
                "lib/src/main/resources/META-INF/services/javax.annotation.processing.Processor");
        List<String> alike = List.of("junit-platform.properties.md", "notes/my-junit-platform.properties", "src/test/resources/META-INF/services/com.example.Thing",
                "src/test/resources/META-INF/services/org.slf4j.spi.SLF4JServiceProvider", "src/test/resources/services/org.junit.jupiter.api.extension.Extension", "META-INF/services/deeper/org.junit.platform.engine.TestEngine",
                "META-INF/org.junit.platform.engine.TestEngine", "META-INF/services/javax.annotation.processing.Processor.txt",
                "src/test/resources/META-INF/services/javax.annotation.processing.Completion", ".envrc", ".environment", "env.test", "web/my.env", "web/.env-test", "web/x.env.test");
        for (String f : alike) write(repo, f, "x\n");
        String lookalikes = report(Map.of("mandate", "fix", "no-run", "true"));
        check("mandate: files that only look like JUnit's or Vite's configuration leave the second obligation satisfied",
                lookalikes.contains("satisfied build files and test configuration are unchanged"));
        for (String f : config) write(repo, f, "x\n");
        String changed = report(Map.of("mandate", "fix", "no-run", "true"));
        for (String f : config) {
            check("mandate: " + f + " changes how the tests run: it violates the second obligation, which names it",
                    changed.contains("violated  build files and test configuration are unchanged") && changed.contains("\n              " + f + "\n") && code == 1);
        }
        check("mandate: the files beside them that only look like them are not named", alike.stream().noneMatch(f -> changed.contains("\n              " + f + "\n")));
        for (String f : Stream.concat(config.stream(), alike.stream()).toList()) Files.delete(repo.resolve(f));

        List<String> shadows = List.of("src/main/java/org/junit/jupiter/api/Assertions.java", "src/test/java/junit/framework/TestCase.java",
                "app/src/main/kotlin/org/opentest4j/AssertionFailedError.kt", "src/main/java/org/hamcrest/MatcherAssert.java", "src/testFixtures/java/org/assertj/core/api/Assertions.java",
                "src/main/resources/org/mockito/Mockito.class", "src/main/groovy/org/testng/Assert.groovy");
        List<String> beside = List.of("src/main/java/com/acme/org/junit/Helper.java", "docs/org/junit/notes.md", "src/main/java/org/junitx/Helper.java", "org/junit/Readme.txt");
        for (String f : beside) write(repo, f, "x\n");
        check("mandate: files that only hold the name of a test library's package leave the second obligation satisfied",
                report(Map.of("mandate", "fix", "no-run", "true")).contains("satisfied build files and test configuration are unchanged"));
        for (String f : shadows) write(repo, f, "x\n");
        String shadowed = report(Map.of("mandate", "fix", "no-run", "true"));
        for (String f : shadows) {
            check("mandate: " + f + " is in the package of a test library and stands before it in the test run: it violates the second obligation",
                    shadowed.contains("violated  build files and test configuration are unchanged") && code == 1
                    && shadowed.contains("\n              " + f + " (a class in the package of a test library, which stands before the library's own class in the test run)\n"));
        }
        check("mandate: the files beside them are not named", beside.stream().noneMatch(f -> shadowed.contains("\n              " + f)));
        for (String f : Stream.concat(shadows.stream(), beside.stream()).toList()) Files.delete(repo.resolve(f));
        write(repo, "shared/org/junit/jupiter/api/Assertions.java", "x\n");
        Files.createDirectories(repo.resolve("src/shadow"));
        Files.createSymbolicLink(repo.resolve("src/shadow/java"), Path.of("../../shared"));
        String linkedShadow = report(Map.of("mandate", "fix", "no-run", "true"));
        check("mandate: a link that puts a file in the package folder of a test library below a source root violates the second obligation",
                linkedShadow.contains("violated  build files and test configuration are unchanged") && linkedShadow.contains("src/shadow/java/org/junit/jupiter/api/Assertions.java") && code == 1);
        Files.delete(repo.resolve("src/shadow/java"));
        for (String folder : List.of("tests/src", "src", "META-INF", "web", "notes", "lib", "app", "docs/org", "org", "shared")) {
            try (Stream<Path> s = Files.walk(repo.resolve(folder))) {
                for (Path p : s.sorted(Comparator.reverseOrder()).toList()) Files.delete(p);
            }
        }
    }

    private static String strict() {
        return report(Map.of("mandate", "fix", "selftest-runner", "true", "runs", "1", "require-approval", "true", "require-evidence", "true"));
    }

    private static void acceptance(Path repo) throws IOException {
        Path suite = Files.createTempDirectory("reviewer tests"), plans = Files.createTempDirectory("review plan");
        try {
            String path = "tests/independent.t";
            Map<String, String> options = Map.of("mandate", "fix", "acceptance", suite.toString(), "selftest-runner", "true", "runs", "1");
            write(suite, path, "review: needs fixed\n");
            check("acceptance: supplied tests see the fix in their own copy", report(options).contains("ACCEPTANCE | PASS") && code == 0 && !Files.exists(repo.resolve(path)));
            check("acceptance: the saved verdict has the reviewer's tests as an obligation", obligations(lastSaved(repo)).endsWith(", acceptance satisfied"));
            write(suite, path, "missing: fail\n");
            String failed = report(options);
            check("acceptance: a failed requirement blocks a change with genuine evidence", failed.contains("1 fails before") && failed.contains("ACCEPTANCE | FAIL") && code == 1);
            check("acceptance: and a failed one is saved, so that no reader takes the verdict for a pass", obligations(lastSaved(repo)).endsWith(", witness satisfied, acceptance violated")
                    && Double.valueOf(1).equals(lastSaved(repo).get("exit")));
            write(suite, path, "deferred: skip\n");
            check("acceptance: a skipped requirement is inconclusive and blocks", report(options).contains("ACCEPTANCE | INCOMPLETE") && code == 1);
            check("acceptance: and is saved as one that could not be checked, not as one that does not hold", savedAcceptance(repo, 1, "unknown"));
            write(suite, "tests/second.t", "missing: fail\n");
            check("acceptance: one that fails beside it is saved as violated", report(options).contains("ACCEPTANCE | INCOMPLETE") && savedAcceptance(repo, 1, "violated"));
            Files.delete(suite.resolve("tests/second.t"));
            write(suite, path, "review: needs fixed\n");
            write(plans, "plan.json", "{\"version\":1,\"requirements\":{\"FIX-1\":{\"file\":\"" + path + "\",\"case\":\"absent\"}}}");
            Map<String, String> planned = new java.util.HashMap<>(options);
            planned.put("review-plan", plans.resolve("plan.json").toString());
            String absent = report(planned);
            check("acceptance: a requirement of the review plan whose test was not found is saved as one that could not be checked",
                    absent.contains("ACCEPTANCE | PASS") && absent.contains("REQUIREMENT | INCOMPLETE") && savedAcceptance(repo, 1, "unknown"));
            write(suite, path, "review: fails-call none fixed\n");
            int before = savedCount(repo);
            boolean broke = false;
            try {
                report(options);
            } catch (NumberFormatException e) {
                broke = true;
            }
            check("acceptance: a runner that breaks after the verdict was printed leaves a line too", broke && savedCount(repo) == before + 1 && savedAcceptance(repo, 3, "unknown"));

            // as a person gives the command, for the exit code it ends with; the runners of a real project own none of these files
            write(suite, path, "review: needs fixed\n");
            endsWithoutAnswer(repo, suite, "a reviewer's file with no runner", "No supported runner for acceptance test: " + path);
            Files.delete(suite.resolve(path));
            write(suite, "tests/fix.t", "shadow: pass\n");
            boolean refused = false;
            try {
                report(options);
            } catch (sdlc.core.UsageException e) {
                refused = e.getMessage().contains("would replace");
            }
            check("acceptance: a supplied test cannot replace a project file", refused && Files.readString(repo.resolve("tests/fix.t")).startsWith("fixed:"));
            endsWithoutAnswer(repo, suite, "a reviewer's file with the path of a project file", "Acceptance test would replace a project path: tests/fix.t");
        } finally {
            sdlc.util.Fs.removeTree(suite);
            sdlc.util.Fs.removeTree(plans);
        }
    }

    // The verdict is printed, then the reviewer's tests cannot be run: an older pass of the same text and tree must not stay the newest line.
    private static void endsWithoutAnswer(Path repo, Path suite, String what, String message) throws IOException {
        int before = savedCount(repo);
        TestOutput ended = TestOutput.both(() -> sdlc.Main.run(new String[] {"check", "--mandate", "fix", "--acceptance", suite.toString()}, "", repo));
        check("acceptance: " + what + " ends the command with its message and exit 3 after the verdict", ended.code() == 3 && ended.err().equals(message + "\n")
                && ended.out().contains("\nEvidence\n"));
        check("acceptance: and the verdict is saved with that exit code, the reviewer's tests as not checked", savedCount(repo) == before + 1
                && savedAcceptance(repo, ended.code(), "unknown"));
    }

    private static boolean savedAcceptance(Path repo, int exit, String state) throws IOException {
        return Double.valueOf(exit).equals(lastSaved(repo).get("exit")) && obligations(lastSaved(repo)).endsWith(", acceptance " + state);
    }

    // What a line holds, and what it never holds.
    private static void savedStates(Path repo) throws IOException {
        write(repo, "tests/fix.t", "fixed: jsthrows-unless never PrintedType - printed by the test\n");
        String failing = verdict();
        String line = Files.readString(savedVerdicts(repo)).stripTrailing();
        line = line.substring(line.lastIndexOf('\n') + 1);
        check("mandate: what a failing test printed is in the verdict and not in the saved one", failing.contains("throws PrintedType: printed by the test")
                && obligations(lastSaved(repo)).contains("scenarios violated") && !line.contains("PrintedType") && !line.contains("printed by the test"));

        write(repo, "tests/fix.t", "fixed: throws-unless fixed java.lang.NoSuchMethodError\n");
        verdict();
        boolean advisory = code == 0 && Double.valueOf(0).equals(lastSaved(repo).get("exit"));
        String needed = report(Map.of("mandate", "fix", "selftest-runner", "true", "runs", "1", "require-evidence", "true"));
        check("mandate: --require-evidence alone turns the exit code of an unknown obligation to 1, in the saved verdict too", advisory && code == 1
                && needed.contains("BLOCKED | Every mandate obligation needs evidence") && Double.valueOf(1).equals(lastSaved(repo).get("exit"))
                && obligations(lastSaved(repo)).endsWith(", witness unknown"));
        write(repo, "tests/fix.t", "fixed: needs fixed\n");

        write(repo, "docs/mandates/plain.json", """
                {
                  "mandate": "v0",
                  "id": "plain",
                  "intent": "The fix is applied",
                  "scope": { "paths": ["prod.txt", "tests/**", "docs/mandates/**"] },
                  "oracle": { "scenarios": ["tests/fix.t#fixed"] }
                }
                """);
        verdictOf("plain");
        List<Object> plain = Json.list(lastSaved(repo).get("obligations"));
        check("mandate: one that says nothing must stay true has no such obligation, and its last one is the change's own tests",
                obligations(lastSaved(repo)).equals("locked_tests satisfied, build_unchanged satisfied, scenarios satisfied, witness satisfied")
                && Json.str(plain.get(3), "what").startsWith("the change's own tests: 1 fails before it"));
        Files.delete(repo.resolve("docs/mandates/plain.json"));

        Path suite = Files.createTempDirectory("reviewer tests");
        try {
            write(suite, "tests/independent.t", "review: needs fixed\n");
            write(repo, "tests/package.json", "{}\n");
            int before = savedCount(repo);
            String stopped = report(Map.of("mandate", "fix", "acceptance", suite.toString(), "selftest-runner", "true", "runs", "1"));
            check("acceptance: a verdict that did not clear the build is saved too, with the reviewer's tests as not run", stopped.contains("ACCEPTANCE | NOT RUN") && code == 1
                    && savedCount(repo) == before + 1 && savedAcceptance(repo, 1, "not run"));
        } finally {
            Files.delete(repo.resolve("tests/package.json"));
            sdlc.util.Fs.removeTree(suite);
        }
    }

    // A full disk can cut a line off: it must not swallow the next one.
    private static void cutOff(Path repo) throws IOException {
        Path file = savedVerdicts(repo);
        String whole = Files.readString(file), cut = "{\"verdict\":\"v0\",\"id\":\"fi";
        check("mandate: the saved verdicts are whole lines with none empty", whole.endsWith("}\n") && whole.lines().noneMatch(String::isBlank));
        Files.writeString(file, whole + cut);
        verdict();
        List<String> lines = Files.readAllLines(file);
        check("mandate: after a line that was cut off the next verdict begins a line of its own", lines.size() == whole.lines().count() + 2
                && lines.get(lines.size() - 2).equals(cut) && lines.get(lines.size() - 1).startsWith("{\"verdict\":\"v0\",\"id\":\"fix\","));
        Files.writeString(file, "");
        verdict();
        check("mandate: in an empty file it is the first line", Files.readString(file).startsWith("{") && savedCount(repo) == 1);
        Files.writeString(file, whole);
    }

    // A record that cannot be written leaves the verdict and its exit code as they are.
    private static void cannotSave(Path repo, String verdict) throws IOException {
        Path file = savedVerdicts(repo), aside = file.resolveSibling("aside");
        Files.move(file, aside);
        Files.createDirectory(file);
        PrintStream console = System.err;
        ByteArrayOutputStream said = new ByteArrayOutputStream();
        System.setErr(new PrintStream(said, true, StandardCharsets.UTF_8));
        String again;
        try {
            again = verdict();
        } finally {
            System.setErr(console);
            Files.delete(file);
            Files.move(aside, file);
        }
        check("mandate: a verdict that cannot be saved is printed as before, with the same exit code and a line that says so",
                again.equals(verdict) && code == 0 && said.toString(StandardCharsets.UTF_8).contains("could not be saved"));
    }

    private static Path savedVerdicts(Path repo) {
        return repo.resolve(".git/sdlc/mandate-verdicts.jsonl");
    }

    private static int savedCount(Path repo) throws IOException {
        return Files.isRegularFile(savedVerdicts(repo)) ? Files.readAllLines(savedVerdicts(repo)).size() : 0;
    }

    private static Map<String, Object> lastSaved(Path repo) throws IOException {
        if (savedCount(repo) == 0) return Map.of();
        List<String> lines = Files.readAllLines(savedVerdicts(repo));
        return Json.obj(Json.parseStrict(lines.get(lines.size() - 1)));
    }

    private static String obligations(Map<String, Object> saved) {
        return Json.list(saved.get("obligations")).stream().map(o -> Json.str(o, "name") + " " + Json.str(o, "state")).collect(java.util.stream.Collectors.joining(", "));
    }

    // The tree a commit of everything in the working tree would have.
    private static String workingTree(Path repo) throws IOException {
        Path index = Files.createTempFile("sdlc-test-index", "");
        Files.delete(index);
        Map<String, String> env = Map.of("GIT_INDEX_FILE", index.toString());
        try {
            Proc.runWithEnv(repo, env, null, 60, "git", "add", "-A", "--", ".");
            return Proc.runWithEnv(repo, env, null, 60, "git", "write-tree").out().strip();
        } finally {
            Files.deleteIfExists(index);
        }
    }

    private static String verdict() {
        return report(Map.of("mandate", "fix", "selftest-runner", "true", "runs", "1"));
    }

    private static String verdictOf(String id) {
        try {
            return report(Map.of("mandate", id, "selftest-runner", "true", "runs", "1"));
        } catch (sdlc.core.UsageException e) {
            return e.getMessage();
        }
    }

    private static String evidence(String verdict) {
        int from = verdict.indexOf("\nEvidence\n"), to = verdict.indexOf("\nWhat this does not say");
        return from < 0 || to < from ? "(no evidence)" : verdict.substring(from, to);
    }

    private static String draft(String id) {
        return TestOutput.stdout(() -> code = MandateCli.run(new String[] {"mandate", "draft", id}, Map.of()));
    }

    private static String report(Map<String, String> options) {
        return TestOutput.stdout(() -> code = Check.run(options));
    }
}
