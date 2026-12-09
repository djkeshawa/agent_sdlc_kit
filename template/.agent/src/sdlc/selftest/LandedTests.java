package sdlc.selftest;

import static sdlc.selftest.Asserts.check;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.stream.Stream;

import sdlc.Main;
import sdlc.check.Check;
import sdlc.core.Config;
import sdlc.core.Ctx;
import sdlc.core.Trusted;
import sdlc.core.UsageException;
import sdlc.util.Json;
import sdlc.util.Proc;

// sdlc check --landed: each commit that landed on the base branch, first parent only, against the records of verdicts on its tree.
final class LandedTests {
    private LandedTests() {}

    private static final String KEEP = "src/test/java/demo/KeepTest.java";
    private static final String FORGED_FILE = "docs/x`\n# FORGED HEADING |.md";
    private static final String FORGED_LOGIN = "lead`\n## Covered by everyone";
    private static final Map<String, String> ENV = Map.of("SDLC_BASE_BRANCH", "main");

    private static int code;
    private static String error = "";
    // the landed commits by name, and the tip of main
    private static final Map<String, String> at = new LinkedHashMap<>();

    static void run() throws IOException {
        Path savedRoot = Ctx.root;
        Config savedCfg = Ctx.cfg;
        Path repo = Files.createTempDirectory("sdlc-landed").toRealPath();
        Path records = Files.createTempDirectory("sdlc-landed-records").toRealPath();
        Path away = Files.createTempDirectory("sdlc-landed-away").toRealPath();
        try {
            Trusted.env = name -> null;
            build(repo, away);
            format();
            options(repo, records, away);
            landings(repo, records);
            forged(repo, records, away);
            escaped(repo, records);
            runsNothing(records, away);
            replaced(repo, records);
            settings(repo, records);
            brokenBase(repo, records);
            max(records);
            moved(repo, records);
        } finally {
            Trusted.env = System::getenv;
            Proc.watch(null);
            Ctx.root = savedRoot;
            Ctx.cfg = savedCfg;
            for (Path p : List.of(repo, records, away)) delete(p);
        }
    }

    // main, newest last: the first commit; a merge (a); a squash (b); a direct push; a rebase merge of two commits (c, a branch that left main
    // before the direct push); a merge with a file outside its mandate (e); an edit of mandate a pushed straight; a merge that brings two mandates
    // (g); a merge whose file outside its mandate has a forged name (h).
    private static void build(Path repo, Path away) throws IOException {
        write(repo, ".agent/sdlc.yml", "delivery:\n  baseBranch: main\n");
        write(repo, "pom.xml", "<project/>\n");
        write(repo, "mvnw", "#!/bin/sh\ntouch '" + away.resolve("mvnw-ran") + "'\n");
        repo.resolve("mvnw").toFile().setExecutable(true);
        write(repo, "src/main/java/demo/Prod.java", "package demo;\nclass Prod { int v() { return 1; } }\n");
        write(repo, KEEP, "package demo;\nclass KeepTest {}\n");
        git(repo, "init", "-q", "-b", "main");
        commit(repo, "base");
        at.put("base", head(repo));
        Ctx.init(repo);
        String keep = Proc.run(repo, "git", "hash-object", "--", KEEP).out().strip();

        branch(repo, "a");
        mandate(repo, "a", keep);
        commit(repo, "mandate a");
        write(repo, "src/main/java/demo/A.java", "package demo;\nclass A {}\n");
        commit(repo, "work a");
        git(repo, "switch", "-q", "main");
        git(repo, "merge", "-q", "--no-ff", "-m", "Merge a", "a");
        at.put("merge", head(repo));

        branch(repo, "b");
        mandate(repo, "b", keep);
        commit(repo, "mandate b");
        write(repo, "src/main/java/demo/B.java", "package demo;\nclass B {}\n");
        commit(repo, "work b");
        git(repo, "switch", "-q", "main");
        git(repo, "merge", "-q", "--squash", "b");
        commit(repo, "Squash b");
        at.put("squash", head(repo));

        branch(repo, "c");
        mandate(repo, "c", keep);
        commit(repo, "mandate c");
        write(repo, "src/main/java/demo/C.java", "package demo;\nclass C {}\n");
        commit(repo, "work c");
        git(repo, "switch", "-q", "main");
        write(repo, "src/main/java/demo/Prod.java", "package demo;\nclass Prod { int v() { return 3; } }\n");
        commit(repo, "direct push");
        at.put("direct", head(repo));
        git(repo, "-c", "user.name=selftest", "-c", "user.email=selftest@example.com", "-c", "core.hooksPath=/dev/null", "rebase", "-q", "main", "c");
        git(repo, "switch", "-q", "main");
        git(repo, "merge", "-q", "--ff-only", "c");
        at.put("rebase2", head(repo));
        at.put("rebase1", rev(repo, "HEAD~1"));

        branch(repo, "e");
        mandate(repo, "e", keep);
        write(repo, "docs/notes.md", "outside\n");
        write(repo, "src/main/java/demo/E.java", "package demo;\nclass E {}\n");
        commit(repo, "mandate and work e");
        git(repo, "switch", "-q", "main");
        git(repo, "merge", "-q", "--no-ff", "-m", "Merge e", "e");
        at.put("outside", head(repo));

        write(repo, "docs/mandates/a.json", Files.readString(repo.resolve("docs/mandates/a.json")).replace("The a work is done", "The a work is done again"));
        commit(repo, "edit mandate a");
        at.put("edit", head(repo));

        branch(repo, "g");
        mandate(repo, "g1", keep);
        mandate(repo, "g2", keep);
        write(repo, "src/main/java/demo/G.java", "package demo;\nclass G {}\n");
        commit(repo, "two mandates");
        git(repo, "switch", "-q", "main");
        git(repo, "merge", "-q", "--no-ff", "-m", "Merge g", "g");
        at.put("several", head(repo));

        branch(repo, "h");
        mandate(repo, "h", keep);
        try {
            write(repo, FORGED_FILE, "forged\n");
            at.put("forged name", "made");
        } catch (java.nio.file.InvalidPathException e) {
            System.out.println("  (landed: this system makes no file whose name holds a line break, as Windows, so the check of a forged file name is not made)");
        }
        commit(repo, "mandate h");
        git(repo, "switch", "-q", "main");
        git(repo, "merge", "-q", "--no-ff", "-m", "Merge h` | x\n# FORGED SUBJECT", "h");
        at.put("forged", head(repo));
        git(repo, "update-ref", "refs/remotes/origin/main", "main");
        at.put("tip", head(repo));
    }

    private static void mandate(Path repo, String id, String keep) throws IOException {
        write(repo, "docs/mandates/" + id + ".json", """
                {
                  "mandate": "v0",
                  "id": "%s",
                  "intent": "The %s work is done",
                  "scope": { "paths": ["src/**"] },
                  "oracle": { "scenarios": ["src/test/java/demo/KeepTest.java#holds"], "locked": { "%s": "%s" } }
                }
                """.formatted(id, id, KEEP, keep));
    }

    // The record's file format, read and written again: what --pr-report --record is to write.
    private static void format() {
        String good = record(Map.of());
        check("landed: a record is read and written again as it was", same(good, again(good)));
        check("landed: a record written again is read again", same(again(good), again(again(good))));
        Map<String, Object> nulls = fields(Map.of());
        nulls.put("mandate", null);
        nulls.put("mandateBlob", null);
        nulls.put("scope", null);
        nulls.put("tool", null);
        nulls.put("image", null);
        nulls.put("approval", approvalOf("not run", null, null, null));
        check("landed: a record of a pull request with no mandate, no review and no tool version is read", same(Json.pretty(nulls), again(Json.pretty(nulls))));
        Map<String, String> bad = new LinkedHashMap<>();
        bad.put("\"record\" other than draft", record(Map.of("record", "final")));
        bad.put("\"record\" missing", Json.pretty(without(fields(Map.of()), "record")));
        bad.put("an unknown key", Json.pretty(with(fields(Map.of()), "verdict", "INSIDE")));
        bad.put("a duplicate key", record(Map.of()).replaceFirst("\"head\"", "\"tree\": \"" + "a".repeat(40) + "\",\n  \"head\""));
        bad.put("a tree id in capitals", record(Map.of("tree", "A".repeat(40))));
        bad.put("a tree id of 39 digits", record(Map.of("tree", "a".repeat(39))));
        bad.put("a tree id that is a number", record(Map.of("tree", 1.0)));
        bad.put("a blob of 50 digits", record(Map.of("mandateBlob", "a".repeat(50))));
        bad.put("a review id as text", record(Map.of("approval", approvalOf("satisfied", "101", "lead", "b".repeat(40)))));
        bad.put("a review id that is not whole", record(Map.of("approval", approvalOf("satisfied", 1.5, "lead", "b".repeat(40)))));
        bad.put("an approval word it does not know", record(Map.of("approval", approvalOf("approved", 101.0, "lead", "b".repeat(40)))));
        bad.put("a scope word it does not know", record(Map.of("scope", "inside")));
        bad.put("a mandate id that is a path", record(Map.of("mandate", "../x")));
        bad.put("a mandate with no blob", Json.pretty(with(fields(Map.of()), "mandateBlob", null)));
        bad.put("a blob with no mandate", Json.pretty(with(fields(Map.of()), "mandate", null)));
        bad.put("obligations that are not a list", record(Map.of("obligations", "satisfied")));
        bad.put("an obligation of a state it does not know", record(Map.of("obligations", List.of(Map.of("what", "x", "state", "ok")))));
        bad.put("rules with a third file", record(Map.of("rules", Map.of(".agent/sdlc.yml", "c".repeat(40), ".agent/org.yml", "c".repeat(40), "x", "c".repeat(40)))));
        bad.put("a list in place of the object", "[" + record(Map.of()) + "]");
        bad.put("text after the object", record(Map.of()) + "{}");
        for (Map.Entry<String, String> e : bad.entrySet()) check("landed: a record with " + e.getKey() + " is refused", refused(e.getValue()));
        check("landed: the refusal of another value of \"record\" says that only draft is read", refused(record(Map.of("record", "final"))) && error.contains("only \"draft\""));
    }

    private static void options(Path repo, Path records, Path away) throws IOException {
        for (String other : List.of("base", "mandate", "reports", "runs", "no-run", "stop-hook")) {
            check("landed: --" + other + " with --landed is a usage error", usage(ENV, Map.of(other, other.equals("base") ? "main" : "true"))
                    && error.contains("--" + other + " does not go with --landed"));
        }
        check("landed: --landed with --pr-report is a usage error", usage(ENV, Map.of("pr-report", "true")) && error.contains("--landed does not go with --pr-report"));
        check("landed: --landed takes no value", usage(ENV, Map.of("landed", "main")));
        check("landed: --records needs a folder", usage(ENV, Map.of("records", "true")));
        check("landed: --out needs a file", usage(ENV, Map.of("out", "true")));
        check("landed: --since needs a commit", usage(ENV, Map.of("since", "true")));
        check("landed: --since that looks like an option is a usage error", usage(ENV, Map.of("since", "-all")) && error.contains("takes a commit"));
        for (String n : List.of("0", "-1", "x", "1.5")) check("landed: --max " + n + " is a usage error", usage(ENV, Map.of("max", n)) && error.contains("--max takes"));
        check("landed: without a base branch in the environment it is a usage error", usage(Map.of(), Map.of()) && error.contains("SDLC_BASE_BRANCH"));
        check("landed: a base branch that is not in the checkout is a usage error", usage(Map.of("SDLC_BASE_BRANCH", "nope"), Map.of()) && error.contains("is not in this checkout"));
        String r = landed(ENV, Map.of());
        check("landed: without --records it is a report, every commit without a record", code == 0 && r.contains("- records: none given (--records)")
                && r.contains("- with a record: 0 of 10") && r.contains("- fully covered: 0 of 10") && r.contains("- walked: 10 commits of `origin/main`, first parent only"));
        r = landed(ENV, Map.of("records", away.resolve("none").toString()));
        check("landed: a records folder that is not there is a line of the report", code == 0 && r.contains(": there is no such folder, so no record was read"));
        Path link = away.resolve("records-link");
        Files.createSymbolicLink(link, records);
        r = landed(ENV, Map.of("records", link.toString()));
        check("landed: a records folder that is a link is not read", code == 0 && r.contains(": the folder is a link, so no record was read"));
        Path inside = repo.resolve("in-link");
        Files.createSymbolicLink(inside, records);
        r = landed(ENV, Map.of("records", inside.resolve(".").toString()));
        // Windows reads in-link\. as in-link itself, so there the folder is a link of its own; either way no record is read.
        check("landed: a records folder through a link inside the checkout is not read", code == 0 && (r.contains("a link inside the checkout, so no record was read")
                || java.io.File.separatorChar == '\\' && r.contains(": the folder is a link, so no record was read")));
        Files.delete(inside);
        Path file = away.resolve("report.md");
        String said = landed(ENV, Map.of("out", file.toString()));
        check("landed: --out writes the report to the file, and says where", code == 0 && said.contains("the report is in " + file)
                && Files.readString(file).startsWith("## sdlc check --landed: what landed on `origin/main`"));
        Path outLink = away.resolve("report-link.md");
        Files.createSymbolicLink(outLink, away.resolve("elsewhere.md"));
        check("landed: --out does not write through a link", usage(ENV, Map.of("out", outLink.toString())) && error.contains("it is a link") && !Files.exists(away.resolve("elsewhere.md")));
    }

    // The ways a branch lands: each record the workflow would write for the tree it judged.
    private static void landings(Path repo, Path records) throws IOException {
        for (String name : List.of("merge", "squash", "rebase2", "several")) put(records, name, Map.of());
        put(records, "outside", Map.of("mandate", "e", "mandateBlob", blob(repo, "outside", "e")));
        String r = landed(ENV, Map.of("records", records.toString(), "since", at.get("base")));
        check("landed: the report says what it walked, how many have a record and how many are covered", code == 0
                && r.contains("- walked: 9 commits of `origin/main`, first parent only, newest first, after " + at.get("base"))
                && r.contains("- with a record: 5 of 9") && r.contains("- fully covered: 3 of 9"));
        check("landed: a merge commit with its record is covered", covered(r, "merge") && line(r, "merge").contains("mandate `a`, blob " + brief(blob(repo, "merge", "a")))
                && line(r, "merge").contains("approval satisfied in review 101 by `lead` on "));
        check("landed: a squash with its record is covered", covered(r, "squash"));
        check("landed: a rebase merge: its last commit, whose tree was judged, is covered with the mandate of the commit before it", covered(r, "rebase2")
                && line(r, "rebase2").contains("the mandate came with an earlier commit of the base branch"));
        check("landed: a rebase merge: its earlier commit has no record for its tree", !covered(r, "rebase1") && about(r, "rebase1").contains("no record for this tree"));
        check("landed: a direct push has no record and brings no mandate", about(r, "direct").contains("  - no record for this tree")
                && about(r, "direct").contains("  - the commit brings no mandate"));
        check("landed: a merge with a file outside its mandate: git shows it, and the record's scope does not match", about(r, "outside").contains("git shows 1 changed file outside the scope of the mandate `e`: `docs/notes.md`")
                && about(r, "outside").contains("the record says the scope is INSIDE, and git shows changed files outside it"));
        check("landed: an edit of a mandate that was there before is an exception", about(r, "edit").contains("the commit edits a mandate that was there before it (`a`)"));
        check("landed: a commit that brings two mandates is an exception, record or not", about(r, "several").contains("the commit brings 2 mandates (`g1`, `g2`)"));
        check("landed: the first commit is not walked after --since", about(r, "base").isEmpty() && !covered(r, "base"));
        check("landed: the report says what it does not say", r.contains("### What this report does not say")
                && r.contains("- that the approval and the test results of a covered commit are true: they are taken from its record")
                && r.contains("- that a record is true: a record is only as trustworthy as the workflow that wrote it")
                && r.contains("- who merged or pushed a commit, or whether a rule of the code host was bypassed: git does not know"));

        put(records, "squash", Map.of("scope", "OUTSIDE"));
        put(records, "rebase2", Map.of("approval", approvalOf("unknown", 102.0, "lead", rev(repo, "c~1"))));
        put(records, "merge", Map.of("obligations", List.of(Map.of("what", "locked tests are the files the mandate names (1)", "state", "violated"))));
        r = landed(ENV, Map.of("records", records.toString(), "since", at.get("base")));
        check("landed: a record that says OUTSIDE is an exception, and so is a scope that git does not show", about(r, "squash").contains("  - the record says OUTSIDE\n")
                && about(r, "squash").contains("the record says OUTSIDE, and git shows every changed file inside the scope"));
        check("landed: a record whose approval is not satisfied is an exception", about(r, "rebase2").contains("the record says the approval is unknown in review 102 by `lead`"));
        check("landed: a record with a violated obligation is an exception", about(r, "merge").contains("the record says that this obligation is violated: `locked tests are"));
        put(records, "squash", Map.of("scope", "AMENDED"));
        r = landed(ENV, Map.of("records", records.toString(), "since", at.get("base")));
        check("landed: a record whose scope is not INSIDE is an exception", about(r, "squash").contains("the record says the scope is AMENDED, not INSIDE an approved mandate"));
        for (String name : List.of("merge", "squash", "rebase2")) put(records, name, Map.of());
    }

    // Records that do not describe the commit that landed, or that cannot be read: each is an exception, none stops the report.
    private static void forged(Path repo, Path records, Path away) throws IOException {
        String merge = tree(repo, "merge");
        Map<String, Consumer<Path>> cases = new LinkedHashMap<>();
        cases.put("names another tree", f -> writeText(f, record(Map.of("tree", tree(repo, "squash")))));
        cases.put("names another blob of the mandate", f -> writeText(f, record(Map.of("tree", merge, "mandateBlob", blob(repo, "squash", "b")))));
        cases.put("names another mandate than the commit brings", f -> writeText(f, record(Map.of("tree", merge, "mandate", "b", "mandateBlob", blob(repo, "squash", "b")))));
        cases.put("names a mandate that is not in the tree", f -> writeText(f, record(Map.of("tree", merge, "mandate", "zz", "mandateBlob", blob(repo, "squash", "b")))));
        cases.put("says \"record\": \"final\"", f -> writeText(f, record(Map.of("tree", merge, "record", "final"))));
        cases.put("has a key twice", f -> writeText(f, record(Map.of("tree", merge)).replaceFirst("\"scope\"", "\"scope\": \"OUTSIDE\",\n  \"scope\"")));
        cases.put("is a link", f -> {
            try {
                Path real = away.resolve("real-record.json");
                writeText(real, record(Map.of("tree", merge)));
                Files.createSymbolicLink(f, real);
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
        });
        cases.put("is larger than 5 MB", f -> writeText(f, record(Map.of("tree", merge)) + " ".repeat(5 << 20)));
        cases.put("is not UTF-8", f -> {
            try {
                Files.write(f, new byte[] {'{', (byte) 0xff, '}'});
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
        });
        cases.put("is a folder", f -> {
            try {
                Files.createDirectories(f);
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
        });
        Map<String, String> said = Map.of("names another tree", "the record does not describe this tree: it names the tree " + tree(repo, "squash"),
                "names another blob of the mandate", "the record's mandate is blob " + blob(repo, "squash", "b") + ", and this tree has blob " + blob(repo, "merge", "a"),
                "names another mandate than the commit brings", "the record names the mandate `b`, and the commit brings `a`",
                "names a mandate that is not in the tree", "the record names the mandate `zz`, and the commit brings `a`",
                "says \"record\": \"final\"", "cannot be read: `\"record\" is \"final\", and this version reads only \"draft\"`",
                "has a key twice", "cannot be read: `the key \"scope\" appears twice in one object",
                "is a link", "cannot be read: `it is a link, so it was not read`",
                "is larger than 5 MB", "cannot be read: `it is larger than 5 MB, so it was not read`",
                "is not UTF-8", "cannot be read: `it is not UTF-8 text`",
                "is a folder", "cannot be read: `it is not a file`");
        Path file = records.resolve(merge + ".json");
        // the base branch as it was just after the merge, so that each run walks that one commit
        git(repo, "update-ref", "refs/remotes/origin/main", at.get("merge"));
        try {
            for (Map.Entry<String, Consumer<Path>> e : cases.entrySet()) {
                delete(file);
                e.getValue().accept(file);
                String r = landed(ENV, Map.of("records", records.toString(), "since", at.get("base")));
                check("landed: a forged record that " + e.getKey() + " is an exception, and the report is written", code == 0 && !covered(r, "merge")
                        && about(r, "merge").contains(said.get(e.getKey())) && r.contains("- walked: 1 commit of"));
            }
        } finally {
            git(repo, "update-ref", "refs/remotes/origin/main", at.get("tip"));
        }
        delete(file);
        put(records, "merge", Map.of());
        // the commit that brings two mandates, with a record of one of them at another blob
        put(records, "several", Map.of("mandate", "g2", "mandateBlob", blob(repo, "merge", "a")));
        String r = landed(ENV, Map.of("records", records.toString(), "since", at.get("base")));
        check("landed: a record of a commit with two mandates is checked against the blob git has", about(r, "several").contains("the record's mandate is blob " + blob(repo, "merge", "a")));
        put(records, "several", Map.of("mandate", "nothere", "mandateBlob", blob(repo, "merge", "a")));
        r = landed(ENV, Map.of("records", records.toString(), "since", at.get("base")));
        check("landed: a record of a commit with two mandates that names a third is an exception", about(r, "several").contains("the record names the mandate `nothere`, which is not a file of this tree"));
        put(records, "several", Map.of());
        put(records, "direct", Map.of("mandate", "a", "mandateBlob", blob(repo, "direct", "a")));
        r = landed(ENV, Map.of("records", records.toString(), "since", at.get("base")));
        check("landed: a commit that brings no mandate, with a record of its tree that names one already there, is judged by that mandate and says so",
                covered(r, "direct") && line(r, "direct").contains("mandate `a`") && line(r, "direct").contains("the mandate came with an earlier commit of the base branch"));
        delete(records.resolve(tree(repo, "direct") + ".json"));
        Map<String, Object> none = fields(Map.of("tree", tree(repo, "direct")));
        none.put("mandate", null);
        none.put("mandateBlob", null);
        none.put("scope", null);
        writeText(records.resolve(tree(repo, "direct") + ".json"), Json.pretty(none));
        r = landed(ENV, Map.of("records", records.toString(), "since", at.get("base")));
        check("landed: a record that names no mandate is an exception", about(r, "direct").contains("the record names no mandate") && about(r, "direct").contains("the commit brings no mandate"));
        delete(records.resolve(tree(repo, "direct") + ".json"));
    }

    // Text from git and from a record is printed where Markdown reads nothing in it: a file name, a subject and a login can make no line of their own.
    private static void escaped(Path repo, Path records) throws IOException {
        put(records, "forged", Map.of("mandate", "h", "mandateBlob", blob(repo, "forged", "h"), "approval", approvalOf("unknown", 103.0, FORGED_LOGIN, rev(repo, "h"))));
        String r = landed(ENV, Map.of("records", records.toString(), "since", at.get("base")));
        List<String> lines = List.of(r.split("\n"));
        check("landed: a forged file name is printed in a code span on its line", !at.containsKey("forged name")
                || about(r, "forged").contains("``docs/x`?# FORGED HEADING |.md``") && lines.stream().noneMatch(l -> l.startsWith("# FORGED")));
        check("landed: a forged login is printed in a code span on its line", about(r, "forged").contains("by ``lead`?## Covered by everyone``")
                && lines.stream().noneMatch(l -> l.startsWith("## Covered")));
        check("landed: a subject is the first line of the message only, in a code span", about(r, "forged").startsWith("- " + brief(at.get("forged")) + " ``Merge h` | x``, tree ")
                && !r.contains("FORGED SUBJECT"));
        delete(records.resolve(tree(repo, "forged") + ".json"));
    }

    private static void runsNothing(Path records, Path away) {
        List<List<String>> started = new ArrayList<>();
        Proc.watch(cmd -> {
            synchronized (started) {
                started.add(cmd);
            }
        });
        String r;
        try {
            r = landed(ENV, Map.of("records", records.toString()));
        } finally {
            Proc.watch(null);
        }
        Set<String> reads = Set.of("rev-parse", "rev-list", "merge-base", "ls-tree", "show", "cat-file", "diff", "grep", "hash-object");
        List<List<String>> others = started.stream().filter(c -> c.size() < 2 || !c.get(0).equals("git") || !reads.contains(c.get(1))).toList();
        check("landed: it starts no program but git, and git only to read", code == 0 && r.contains("### Covered") && !started.isEmpty() && others.isEmpty());
        if (!others.isEmpty()) System.out.println("    started: " + others);
        check("landed: no script of the checkout ran", !Files.exists(away.resolve("mvnw-ran")));
    }

    // A replace ref of the checkout shows another commit in the place of one that landed: the walk reads the commits as they are.
    private static void replaced(Path repo, Path records) {
        String before = landed(ENV, Map.of("records", records.toString(), "since", at.get("base")));
        git(repo, "replace", at.get("squash"), at.get("merge"));
        String r;
        try {
            r = landed(ENV, Map.of("records", records.toString(), "since", at.get("base")));
        } finally {
            git(repo, "replace", "-d", at.get("squash"));
        }
        check("landed: a replace ref changes nothing of the walk", code == 0 && covered(r, "squash") && r.equals(before));
    }

    // Run as CI runs it: the checkout's own rules are never read, so rules there that are not valid do not stop it.
    private static void settings(Path repo, Path records) throws IOException {
        Path rules = repo.resolve(".agent/sdlc.yml");
        String kept = Files.readString(rules);
        Files.writeString(rules, "stack: [\n");
        Trusted.env = ENV::get;
        PrintStream so = System.out, se = System.err;
        ByteArrayOutputStream o = new ByteArrayOutputStream(), e = new ByteArrayOutputStream();
        System.setOut(new PrintStream(o, true, StandardCharsets.UTF_8));
        System.setErr(new PrintStream(e, true, StandardCharsets.UTF_8));
        try {
            code = Main.run(new String[] {"check", "--landed", "--records", records.toString(), "--max", "1"}, "", repo);
        } finally {
            System.setOut(so);
            System.setErr(se);
            Files.writeString(rules, kept);
        }
        check("landed: run as a command, it does not read the checkout's sdlc.yml", code == 0 && o.toString(StandardCharsets.UTF_8).contains("- walked: 1 commit of `origin/main`"));
        Ctx.root = repo;
    }

    // Rules at the tip of the base branch that are not valid: the file named is the one at fault, with its line.
    private static void brokenBase(Path repo, Path records) throws IOException {
        Path rules = repo.resolve(".agent/org.yml");
        String kept = Files.exists(rules) ? Files.readString(rules) : null;
        git(repo, "branch", "-f", "broken-org", "refs/remotes/origin/main");
        git(repo, "worktree", "add", "-q", repo.resolveSibling(repo.getFileName() + "-broken").toString(), "broken-org");
        Path other = repo.resolveSibling(repo.getFileName() + "-broken");
        try {
            write(other, ".agent/org.yml", "gates:\n  lld: [required\n");
            commit(other, "broken org rules");
            git(repo, "update-ref", "refs/remotes/origin/broken-org", "broken-org");
            check("landed: a base branch whose org.yml is not valid names org.yml and its line",
                    usage(Map.of("SDLC_BASE_BRANCH", "broken-org"), Map.of("records", records.toString()))
                            && error.equals(".agent/org.yml at the tip of the base branch origin/broken-org is not valid: YAML line 2: expected , or ] in a list: lld: [required"));
        } finally {
            git(repo, "worktree", "remove", "--force", other.toString());
            git(repo, "update-ref", "-d", "refs/remotes/origin/broken-org");
            git(repo, "branch", "-D", "broken-org");
            if (kept != null) Files.writeString(rules, kept);
            Ctx.root = repo;
        }
    }

    private static void max(Path records) {
        String r = landed(ENV, Map.of("records", records.toString(), "max", "2"));
        check("landed: --max walks the newest commits and says how many were not walked", code == 0 && r.contains("- walked: 2 commits of `origin/main`, first parent only, newest first, "
                + "from its tip down; 8 older ones were not walked (--max 2)") && r.contains(brief(at.get("forged"))) && !r.contains(brief(at.get("edit"))));
    }

    // The base moves on, and then is rewritten behind the last commit an earlier run walked.
    private static void moved(Path repo, Path records) throws IOException {
        String tip = at.get("tip");
        git(repo, "switch", "-q", "main");
        write(repo, "src/main/java/demo/Prod.java", "package demo;\nclass Prod { int v() { return 4; } }\n");
        commit(repo, "after the last run");
        String later = head(repo);
        git(repo, "update-ref", "refs/remotes/origin/main", later);
        String r = landed(ENV, Map.of("records", records.toString(), "since", tip));
        check("landed: a moved base: only what landed after --since is walked", code == 0 && r.contains("- walked: 1 commit of `origin/main`, first parent only, newest first, after " + tip)
                && r.contains(brief(later)) && !r.contains("### Exceptions\n\n- --since"));

        git(repo, "reset", "-q", "--hard", at.get("several"));
        write(repo, "src/main/java/demo/Prod.java", "package demo;\nclass Prod { int v() { return 5; } }\n");
        commit(repo, "rewritten");
        String rewritten = head(repo);
        git(repo, "update-ref", "refs/remotes/origin/main", rewritten);
        r = landed(ENV, Map.of("records", records.toString(), "since", later));
        check("landed: a base rewritten behind --since is an exception, and what came after the parting is walked", code == 0
                && r.contains("- --since " + later + " is no longer in the history of `origin/main`: the branch was rewritten after it")
                && r.contains("- walked: 1 commit of `origin/main`") && r.contains(brief(rewritten)));
        r = landed(ENV, Map.of("records", records.toString(), "since", "0123456789abcdef0123456789abcdef01234567"));
        check("landed: a --since that is not in the checkout at all is an exception, and the newest commits are walked", code == 0
                && r.contains("- --since `0123456789abcdef0123456789abcdef01234567` is not a commit of this checkout") && r.contains("- walked: 10 commits of `origin/main`"));
        git(repo, "update-ref", "refs/remotes/origin/main", tip);
    }

    // A record that matches the commit by name, as the workflow would write it, with the values given in place of the usual ones.
    private static void put(Path records, String name, Map<String, Object> over) {
        Path repo = Ctx.root;
        Map<String, Object> o = new LinkedHashMap<>();
        String id = name.equals("several") ? "g1" : name.equals("forged") ? "h" : name.equals("squash") ? "b" : name.equals("rebase2") ? "c" : "a";
        o.put("tree", tree(repo, name));
        o.put("head", at.get(name));
        o.put("mandate", id);
        o.put("mandateBlob", blob(repo, name, id));
        o.putAll(over);
        writeText(records.resolve(tree(repo, name) + ".json"), record(o));
    }

    private static String record(Map<String, Object> over) {
        return Json.pretty(fields(over));
    }

    private static Map<String, Object> fields(Map<String, Object> over) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("record", "draft");
        m.put("tree", "a".repeat(40));
        m.put("head", "b".repeat(40));
        m.put("base", "main");
        m.put("baseTip", "c".repeat(40));
        m.put("mergeBase", "d".repeat(64));
        m.put("mandate", "a");
        m.put("mandateBlob", "e".repeat(40));
        m.put("scope", "INSIDE");
        m.put("approval", approvalOf("satisfied", 101.0, "lead", "f".repeat(40)));
        m.put("obligations", List.of(Map.of("what", "locked tests are the files the mandate names (1)", "state", "satisfied"),
                Map.of("what", "build files and test configuration are unchanged", "state", "satisfied")));
        Map<String, Object> rules = new LinkedHashMap<>();
        rules.put(".agent/sdlc.yml", "1".repeat(40));
        rules.put(".agent/org.yml", null);
        m.put("rules", rules);
        m.put("tool", "v1.2.3");
        m.put("image", "ghcr.io/acme/sdlc@sha256:" + "ab".repeat(32));
        m.putAll(over);
        return m;
    }

    private static Map<String, Object> approvalOf(String result, Object review, String login, String commit) {
        Map<String, Object> a = new LinkedHashMap<>();
        a.put("result", result);
        a.put("review", review);
        a.put("login", login);
        a.put("commit", commit);
        return a;
    }

    private static Map<String, Object> without(Map<String, Object> m, String key) {
        m.remove(key);
        return m;
    }

    private static Map<String, Object> with(Map<String, Object> m, String key, Object value) {
        m.put(key, value);
        return m;
    }

    private static String again(String text) {
        try {
            return Check.recordAgain(text);
        } catch (IllegalArgumentException e) {
            return "refused: " + e.getMessage();
        }
    }

    private static boolean same(String a, String b) {
        return Json.parseStrict(a).equals(Json.parseStrict(b.startsWith("refused: ") ? "null" : b));
    }

    private static boolean refused(String text) {
        try {
            Check.recordAgain(text);
            error = "";
            return false;
        } catch (IllegalArgumentException e) {
            error = String.valueOf(e.getMessage());
            return true;
        }
    }

    // The block of the Exceptions section that is about one landed commit: its line and the reasons under it.
    private static String about(String report, String name) {
        String start = "- " + brief(at.get(name)) + " ";
        int from = report.indexOf("### Exceptions");
        int at = report.indexOf(start, from);
        int end = report.indexOf("### Covered");
        if (at < 0 || at > end) return "";
        int next = report.indexOf("\n- ", at + 1);
        return report.substring(at, next < 0 || next > end ? end : next + 1);
    }

    private static boolean covered(String report, String name) {
        return !line(report, name).isEmpty();
    }

    private static String line(String report, String name) {
        int from = report.indexOf("### Covered");
        int at = report.indexOf("\n- " + brief(LandedTests.at.get(name)) + " ", from);
        int end = report.indexOf("### What this report does not say");
        if (at < 0 || at > end) return "";
        return report.substring(at + 1, report.indexOf('\n', at + 1));
    }

    private static String landed(Map<String, String> env, Map<String, String> options) {
        Trusted.env = env::get;
        Map<String, String> opt = new LinkedHashMap<>();
        opt.put("landed", "true");
        opt.putAll(options);
        code = -1;
        PrintStream out = System.out;
        ByteArrayOutputStream sink = new ByteArrayOutputStream();
        System.setOut(new PrintStream(sink, true, StandardCharsets.UTF_8));
        try {
            code = Check.run(opt);
        } finally {
            System.setOut(out);
        }
        return sink.toString(StandardCharsets.UTF_8).replace("\r\n", "\n");
    }

    private static boolean usage(Map<String, String> env, Map<String, String> options) {
        try {
            landed(env, options);
            error = "";
            return false;
        } catch (UsageException e) {
            error = e.getMessage();
            return true;
        } catch (RuntimeException e) {
            error = e.toString();
            return false;
        }
    }

    private static String tree(Path repo, String name) {
        return rev(repo, at.get(name) + "^{tree}");
    }

    private static String blob(Path repo, String name, String id) {
        return rev(repo, at.get(name) + ":docs/mandates/" + id + ".json");
    }

    private static String brief(String sha) {
        return sha.substring(0, 12);
    }

    private static String head(Path repo) {
        return rev(repo, "HEAD");
    }

    private static String rev(Path repo, String what) {
        Proc p = Proc.run(repo, "git", "rev-parse", "--verify", "-q", what);
        if (!p.ok()) throw new IllegalStateException("git rev-parse " + what + ": " + p.err());
        return p.out().strip();
    }

    private static void branch(Path repo, String name) {
        git(repo, "switch", "-q", "-c", name, "main");
    }

    private static void commit(Path repo, String subject) {
        git(repo, "add", "-A");
        git(repo, "-c", "user.name=selftest", "-c", "user.email=selftest@example.com", "-c", "commit.gpgsign=false", "-c", "core.hooksPath=/dev/null", "commit", "-q", "-m", subject);
    }

    private static void write(Path repo, String rel, String text) throws IOException {
        Path f = repo.resolve(rel);
        sdlc.util.Fs.makeParent(f);
        Files.writeString(f, text);
    }

    private static void writeText(Path f, String text) {
        try {
            Files.writeString(f, text);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void git(Path repo, String... args) {
        // a name of its own for the commits and merges it makes: a machine with no git identity (the tool's image) has none to lend
        String[] who = {"-c", "user.name=selftest", "-c", "user.email=selftest@example.com", "-c", "commit.gpgsign=false"};
        String[] cmd = new String[args.length + 1 + who.length];
        cmd[0] = "git";
        System.arraycopy(who, 0, cmd, 1, who.length);
        System.arraycopy(args, 0, cmd, 1 + who.length, args.length);
        Proc p = Proc.run(repo, cmd);
        if (!p.ok()) throw new IllegalStateException("git " + String.join(" ", args) + ": " + p.err());
    }

    private static void delete(Path dir) throws IOException {
        if (!Files.exists(dir, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return;
        try (Stream<Path> s = Files.walk(dir)) {
            for (Path p : s.sorted(Comparator.reverseOrder()).toList()) {
                p.toFile().setWritable(true);
                Files.deleteIfExists(p);
            }
        }
    }
}
