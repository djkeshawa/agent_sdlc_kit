package sdlc.selftest;

import static sdlc.selftest.Asserts.check;
import static sdlc.selftest.TestRepo.write;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import sdlc.cli.Status;
import sdlc.core.Config;
import sdlc.core.Ctx;
import sdlc.core.Work;
import sdlc.util.Proc;
import sdlc.workflow.Approvals;
import sdlc.workflow.Gates;
import sdlc.workflow.Verify;
import sdlc.workflow.Workflow;

// The one-page route: a tracker type in gates.onePage needs one page of its own with one task, and no test design.
final class OnePageTests {
    private OnePageTests() {}

    private static final String RULES = "stack: java-maven\nproject:\n  team: pay\njira:\n  projectKeys: [PROJ]\nconfluence:\n  publish:\n    lld: {space: DEV}\n"
            + "    testDesign: {space: QE}\ngates:\n  approvers:\n    lld: [lead]\n    testDesign: [qe]\n";
    private static final String ON = RULES + "  onePage: [Bug]\n";

    private static Fakes.Tracker tracker;
    private static Fakes.Wiki wiki;
    private static Fakes.Recorder said;
    private static Workflow w;
    private static Path tmp;

    static void run(Path root) throws IOException {
        Config saved = Ctx.cfg;
        tmp = root;
        tracker = new Fakes.Tracker();
        wiki = new Fakes.Wiki();
        said = new Fakes.Recorder();
        w = new Workflow(tracker, wiki, said);
        try {
            Ctx.cfg = Config.parse(ON);
            // A story with both pages approved, the parent of the bugs below.
            publish("PROJ-30", 1);
            approveLld("PROJ-30");
            wiki.approvedTestDesign(tracker, "PROJ-30");
            oneTask();
            twoTasks();
            changedBetweenReads();
            parentOnly();
            otherTypes();
            unreadType();
            smallStory();
            config();
        } finally {
            Ctx.cfg = saved;
        }
    }

    private static void oneTask() throws IOException {
        tracker.types.put("PROJ-31", "Bug");
        int code = cli("PROJ-31", "test-design");
        String out = out();
        check("one page: approval check test-design of a Bug says NOT NEEDED and exits 0", code == 0 && out.startsWith("NOT NEEDED: PROJ-31 is a Bug, which takes the one-page route"));
        check("one page: the NOT NEEDED answer names the template, the draft, the publish command and one task", out.contains(Approvals.ONE_PAGE)
                && out.contains(".sdlc/PROJ-31/drafts/lld.md") && out.contains("java .agent/Sdlc.java docs publish PROJ-31 lld --file .sdlc/PROJ-31/drafts/lld.md")
                && out.contains("with exactly one task") && out.contains("open questions to a person before the first publish"));
        check("one page: the NOT NEEDED answer names the one command that takes the ticket on, before and after the approval",
                out.contains(" /story PROJ-31 takes the ticket from here to its pull request, before and after that approval.") && !out.contains("/design") && !out.contains("/feature"));
        int reads = tracker.typeReads;
        code = cli("PROJ-31", "lld");
        check("one page: the LLD command uses the type it just read", tracker.typeReads == reads + 1);
        check("one page: before the page, the next step is /story with the template, and no other command",
                code == 1 && err().contains("Next for PROJ-31: /story PROJ-31 (PROJ-31 is a Bug, which takes the one-page route: one page from " + Approvals.ONE_PAGE
                        + " with exactly one task, and no test design).") && !err().contains("/test-design") && !err().contains("/design") && !err().contains("/feature"));
        publish("PROJ-31", 1);
        String only = "This is the only approval for PROJ-31: a Bug takes the one-page route, so no test design and no QE approval follow.";
        check("one page: publishing says the page is the only approval, also in the approver's comment", out().contains(only) && lastComment("PROJ-31").contains(only));
        said.err.clear();
        check("one page: tasks create refuses the page before its approval, and does not ask for a test design",
                w.tasks.create("PROJ-31") == 1 && err().contains("LLD of PROJ-31 is NOT approved") && !err().contains("Test design"));
        approveLld("PROJ-31");
        said.out.clear();
        int before = tracker.created.size();
        check("one page: the approved page alone makes the task", w.tasks.create("PROJ-31") == 0 && tracker.created.size() == before + 1
                && out().contains("PROJ-31 is a Bug: it takes the one-page route (gates.onePage), so no test design is needed."));
        Map<String, Object> state = Work.state("PROJ-31");
        check("one page: the story state keeps the route, and no QA scenarios", "one-page".equals(state.get("route")) && Work.strings(state.get("qaScenarios")).isEmpty());
        check("one page: approval check test-design still answers NOT NEEDED once the page is approved", cli("PROJ-31", "test-design") == 0 && out().startsWith("NOT NEEDED:"));
        // A parent's test design with an integration scenario asks for no QA round of a bug on its own page.
        wiki.publish("QE", "", "PROJ-39 - Test scenarios", sdlc.util.Markdown.toStorage("# PROJ-39\n\n### TS-01 Billing end to end\n\n- Level: integration\n").storage());
        tracker.types.put("PROJ-36", "Bug");
        tracker.parent.put("PROJ-36", "PROJ-39");
        publish("PROJ-36", 1);
        approveLld("PROJ-36");
        check("one page: a bug under a story takes no QA scenarios from the story's test design", w.tasks.create("PROJ-36") == 0
                && Work.strings(Work.state("PROJ-36").get("qaScenarios")).isEmpty() && "one-page".equals(Work.state("PROJ-36").get("route")));
    }

    private static void twoTasks() throws IOException {
        tracker.types.put("PROJ-32", "Bug");
        publish("PROJ-32", 2);
        String note = "PROJ-32 is a Bug, but its LLD has 2 tasks. The one-page route takes exactly one, so PROJ-32 also needs an approved test design.";
        check("two tasks: publishing says the bug also needs a test design, also in the approver's comment", out().contains(note) && lastComment("PROJ-32").contains(note)
                && !lastComment("PROJ-32").contains("only approval"));
        approveLld("PROJ-32");
        said.err.clear();
        check("two tasks: tasks create asks for the test design, and says why in one sentence",
                w.tasks.create("PROJ-32") == 1 && err().contains(note) && err().contains("Test design of PROJ-32 is NOT approved"));
        int reads = tracker.typeReads;
        check("two tasks: approval check test-design is the normal check, with the reason first", cli("PROJ-32", "test-design") == 1 && !out().contains("NOT NEEDED")
                && err().startsWith(note + "\nNOT APPROVED:"));
        check("two tasks: listing the next steps needs only one type lookup", tracker.typeReads == reads + 1);
        wiki.approvedTestDesign(tracker, "PROJ-32");
        check("two tasks: with the test design approved the tasks are made, on the full route",
                w.tasks.create("PROJ-32") == 0 && "full".equals(Work.state("PROJ-32").get("route")) && Work.tasks(Work.state("PROJ-32")).size() == 2);
    }

    // The route is read from the page once, the tasks a second time: a page edited in between to two tasks makes none on the one-page route.
    private static void changedBetweenReads() throws IOException {
        tracker.types.put("PROJ-40", "Bug");
        publish("PROJ-40", 1);
        approveLld("PROJ-40");
        String two = wiki.page(wiki.byTitle("DEV", "PROJ-32 - LLD - pay").id()).storage();
        wiki.read = p -> p == null || !"sdlc.workflow.Tasks".equals(StackWalker.getInstance().walk(s -> s.map(StackWalker.StackFrame::getClassName)
                .filter(c -> !c.startsWith("sdlc.selftest.")).findFirst().orElse(""))) ? p
                : new sdlc.workflow.Wiki.Page(p.id(), p.title(), p.space(), p.version(), two, p.url(), p.author());
        said.err.clear();
        int before = tracker.created.size();
        try {
            check("one page: a page that has two tasks by the time tasks create reads them makes no task", w.tasks.create("PROJ-40") == 1 && tracker.created.size() == before
                    && err().contains("Tasks NOT created: the LLD of PROJ-40 changed while they were made. Run tasks create PROJ-40 again."));
        } finally {
            wiki.read = p -> p;
        }
    }

    private static void parentOnly() {
        tracker.types.put("PROJ-33", "Bug");
        tracker.parent.put("PROJ-33", "PROJ-30");
        said.err.clear();
        int before = tracker.created.size();
        String own = "PROJ-33 is a Bug, which takes the one-page route: it needs its own LLD titled 'PROJ-33 - LLD - pay' in space DEV, and the LLD of a parent issue"
                + " does not count. Write it with /story PROJ-33";
        check("parent only: tasks create refuses a bug with only its parent's pages, and says it needs its own page",
                create("PROJ-33") == 1 && err().contains(own) && tracker.created.size() == before);
        check("parent only: approval check lld gives the same answer, with /story as the next step", cli("PROJ-33", "lld") == 1 && err().contains(own)
                && err().contains("Next for PROJ-33: /story PROJ-33 (PROJ-33 is a Bug"));
        tracker.types.put("PROJ-37", "Bug");
        check("one page: a bug with no page and no parent is told to write its own page", cli("PROJ-37", "lld") == 1
                && err().contains("PROJ-37 is a Bug, which takes the one-page route: it needs its own LLD titled 'PROJ-37 - LLD - pay' in space DEV. Write it with /story PROJ-37"));
    }

    private static void otherTypes() {
        int parentReads = tracker.parentReads, initialTypes = tracker.typeReads;
        check("direct pages: checking a story's own approved pages does not need its Jira ancestors",
                cli("PROJ-30", "lld") == 0 && cli("PROJ-30", "test-design") == 0 && tracker.parentReads == parentReads);
        check("direct pages: each command gets its own type exactly once", tracker.typeReads == initialTypes + 2);
        tracker.types.put("PROJ-34", "Story");
        tracker.parent.put("PROJ-34", "PROJ-30");
        said.out.clear();
        check("not in the list: a story still takes its parent's approved pages", w.tasks.create("PROJ-34") == 0 && out().contains("Test design of PROJ-30 APPROVED")
                && out().contains("LLD of PROJ-30 APPROVED") && "full".equals(Work.state("PROJ-34").get("route")));
        parentReads = tracker.parentReads;
        check("a missing test design still uses the parent's approved page", cli("PROJ-34", "test-design") == 0
                && out().startsWith("APPROVED: Test design") && tracker.parentReads == parentReads + 1);
        tracker.types.put("PROJ-35", "Bug");
        tracker.parent.put("PROJ-35", "PROJ-30");
        for (String rules : List.of(RULES, RULES + "  onePage: []\n")) {
            Ctx.cfg = Config.parse(rules);
            String how = rules.contains("onePage") ? "with an empty gates.onePage" : "without gates.onePage";
            int reads = tracker.typeReads;
            said.out.clear();
            check(how + ": a bug takes the full route as before, and its parent's pages count", w.tasks.create("PROJ-35") == 0 && out().contains("Test design of PROJ-30 APPROVED"));
            check(how + ": approval check test-design asks for the test design of a bug with none", cli("PROJ-37", "test-design") == 1
                    && err().contains("Next for PROJ-37: /test-design PROJ-37, then /design PROJ-37, then /feature PROJ-37."));
            check(how + ": the tracker is never asked for a type", tracker.typeReads == reads);
        }
        Ctx.cfg = Config.parse(ON.replace("approvers:", "lld: optional\n  approvers:"));
        int reads = tracker.typeReads;
        check("with gates.lld optional the route is off and the type is not read", cli("PROJ-37", "test-design") == 1 && !out().contains("NOT NEEDED") && tracker.typeReads == reads);
        Ctx.cfg = Config.parse(ON);
    }

    private static void unreadType() {
        tracker.typeDown = true;
        try {
            said.err.clear();
            check("type not read: not checked, try again, and no other command is named", cli("PROJ-37", "test-design") == 1
                    && err().startsWith("NOT CHECKED: the type of PROJ-37 in Jira could not be checked (the tracker is down).") && err().contains("try again when the server answers") && !err().contains("Next for"));
            check("type not read: an approved test design still counts", cli("PROJ-30", "test-design") == 0 && out().startsWith("APPROVED: Test design"));
        } finally {
            tracker.typeDown = false;
        }
        tracker.types.put("PROJ-38", " ");
        check("type empty: the full route, said in one line", cli("PROJ-38", "test-design") == 1
                && err().startsWith("Jira gives no type for PROJ-38, so it takes the full route: a test design and an LLD."));
    }

    private static final String SMALL = ON.replace("    testDesign: {space: QE}\n", "    testDesign: {space: QE}\n    solution: {space: ARCH}\n") + "  onePageSmall: [Story]\n";
    private static final String BILL = "src/main/java/com/acme/bill/";

    // A story takes the one page only while it is small: the tool says so, or gives one sentence with the reason and the file.
    private static void smallStory() throws IOException {
        Ctx.cfg = Config.parse(SMALL);
        int code = cli("PROJ-61", "test-design");
        String out = out();
        check("small story: before a page exists, approval check test-design says NOT NEEDED with the words of a bug's answer first", code == 0
                && out.startsWith("NOT NEEDED: PROJ-61 is a Story, which takes the one-page route") && !out.contains("\n" + "NOT"));
        check("small story: that answer spells out the conditions, the template, the commands and what to do when the story is bigger",
                out.contains("exactly one task") && out.contains("no API contract, security, build or database file") && out.contains("paths.fullRoute") && out.contains("paths.ask")
                && out.contains("no solution design governs it") && out.contains(Approvals.SMALL_STORY) && !out.contains(Approvals.ONE_PAGE)
                && out.contains("java .agent/Sdlc.java docs publish PROJ-61 lld --file .sdlc/PROJ-61/drafts/lld.md") && out.contains("/test-design PROJ-61"));
        check("small story: before the page the next step is /story with its template, and no test design", cli("PROJ-61", "lld") == 1
                && err().contains("Next for PROJ-61: /story PROJ-61 (PROJ-61 is a Story, which takes the one-page route: one page from " + Approvals.SMALL_STORY
                        + " with exactly one task, and no test design)."));
        publish("PROJ-61", List.of(BILL + "Units.java", "src/test/java/com/acme/bill/UnitsTest.java"));
        String only = "This is the only approval for PROJ-61: a small Story takes the one-page route, so no test design and no QE approval follow.";
        check("small story: publishing ends with the next step", said.out.get(said.out.size() - 1).equals("Next for PROJ-61: a person approves the page, then /story PROJ-61."));
        check("small story: publishing says the page is the only approval, also to the approver", out().contains(only) && lastComment("PROJ-61").contains(only));
        String byName = "The tool knows an API contract, security, build or database file by its name only: check that the page changes none under another name.";
        check("small story: the approver reads that files are known by their names only", lastComment("PROJ-61").contains(byName));
        check("small story: tasks create refuses the page before its approval, and asks for no test design", w.tasks.create("PROJ-61") == 1
                && err().contains("LLD of PROJ-61 is NOT approved") && !err().contains("Test design"));
        approveLld("PROJ-61");
        check("small story: the approved page alone makes the task", w.tasks.create("PROJ-61") == 0
                && out().contains("PROJ-61 is a small Story: it takes the one-page route (gates.onePageSmall), so no test design is needed."));
        check("small story: the state keeps the route and that it was a small story", "one-page".equals(Work.state("PROJ-61").get("route")) && small("PROJ-61"));
        check("small story: once its task is made it is still NOT NEEDED, and tasks create runs again", cli("PROJ-61", "test-design") == 0 && w.tasks.create("PROJ-61") == 0 && small("PROJ-61"));
        tracker.types.put("PROJ-62", "Bug");
        publish("PROJ-62", List.of("pom.xml"));
        approveLld("PROJ-62");
        check("small story: a bug is judged as before, by its one task alone, and is no small story", cli("PROJ-62", "test-design") == 0
                && out().startsWith("NOT NEEDED: PROJ-62 is a Bug, which takes the one-page route (gates.onePage in .agent/sdlc.yml): no test design.\nWrite one page from " + Approvals.ONE_PAGE)
                && w.tasks.create("PROJ-62") == 0 && "one-page".equals(Work.state("PROJ-62").get("route")) && !small("PROJ-62"));
        tooManyTasks();
        limitFiles();
        fullRouteChosen();
        failedLookups();
        visibleSpaces();
        limitBetweenReads();
        Ctx.cfg = Config.parse(ON);
    }

    private static boolean small(String key) {
        return Boolean.TRUE.equals(Work.state(key).get("smallStory"));
    }

    private static void tooManyTasks() throws IOException {
        publish("PROJ-63", 2);
        check("small story, two tasks: publishing ends with the steps of the full route, and does not name /story", said.out.get(said.out.size() - 1)
                .equals("Next for PROJ-63: /test-design PROJ-63, then a person approves the LLD, then /feature PROJ-63."));
        String note = "PROJ-63 is a Story, but its LLD has 2 tasks. The one-page route takes exactly one, so PROJ-63 also needs an approved test design.";
        check("small story, two tasks: publishing says it needs a test design, also to the approver", out().contains(note) && lastComment("PROJ-63").contains(note)
                && !lastComment("PROJ-63").contains("only approval"));
        approveLld("PROJ-63");
        said.err.clear();
        check("small story, two tasks: tasks create asks for the test design", w.tasks.create("PROJ-63") == 1 && err().contains(note)
                && err().contains("Test design of PROJ-63 is NOT approved") && Work.tasks(Work.state("PROJ-63")).isEmpty());
        check("small story, two tasks: approval check is the normal check, with the reason first", cli("PROJ-63", "test-design") == 1 && err().startsWith(note + "\nNOT APPROVED:"));
        wiki.approvedTestDesign(tracker, "PROJ-63");
        check("small story, two tasks: with the test design approved it is on the full route", w.tasks.create("PROJ-63") == 0
                && "full".equals(Work.state("PROJ-63").get("route")) && !small("PROJ-63") && Work.tasks(Work.state("PROJ-63")).size() == 2);
        // A second task after the approval of the first: on the same page, or on a page that names only the new one.
        publish("PROJ-61", 2);
        approveLld("PROJ-61");
        said.err.clear();
        check("small story: a second task added to the page after its approval needs the test design", w.tasks.create("PROJ-61") == 1
                && err().contains("its LLD has 2 tasks") && Work.tasks(Work.state("PROJ-61")).size() == 1);
        Path draft = draft("PROJ-61", List.of(List.of(BILL + "Units.java")));
        Files.writeString(draft, Files.readString(draft).replace("id: T1", "id: T2"));
        w.docs.publish("PROJ-61", "lld", draft);
        approveLld("PROJ-61");
        said.err.clear();
        check("small story: a page that names only a second task after the first was made needs the test design", w.tasks.create("PROJ-61") == 1
                && err().contains("PROJ-61 is a Story, but its LLD names task T2 after T1 was made. The one-page route takes exactly one, so PROJ-61 also needs an approved test design.")
                && Work.tasks(Work.state("PROJ-61")).size() == 1);
    }

    private static void limitFiles() throws IOException {
        String billing = BILL + "Units.java";
        write(tmp, "src/main/java/com/shop/front/SecurityConfig.java", "class SecurityConfig {}\n");
        write(tmp, "services/a/core/app/pom.xml", "<project/>\n");
        write(tmp, "catalog-info.yaml", "kind: Component\nmetadata:\n  name: pay\nspec:\n  providesApis: [orders]\n---\nkind: API\nmetadata:\n  name: orders\nspec:\n  definition:\n    $text: ./docs/orders-v1.yaml\n");
        try {
            for (String ok : List.of(billing, BILL + "**", BILL + "Author.java", "src/main/java/com/acme/authors/AuthorService.java", BILL + "{Units,Rates}.java", "docs/orders-v2.yaml",
                    "src/main/java/com/shop/front/Greeting.java", "docs/security/{rules,login}.md")) {
                publish("PROJ-64", List.of(billing, ok));
                check("small story: the scope " + ok + " touches no limit file", lastComment("PROJ-64").contains("This is the only approval for PROJ-64: a small Story"));
            }
            for (String[] hit : new String[][] {
                    {"pom.xml", "pom.xml (paths.ask)"},
                    {"./pom.xml", "./pom.xml (paths.ask)"},
                    {"src/main/resources/db/migration/V2__units.sql", "src/main/resources/db/migration/V2__units.sql (paths.fullRoute)"},
                    {"src/main/resources/db/migration/V2__units.java", "src/main/resources/db/migration/V2__units.java (paths.fullRoute)"},
                    {"src/main/java/com/acme/security/**", "src/main/java/com/acme/security/** (paths.fullRoute)"},
                    {"src/main/java/com/acme/{bill,security}/Rules.java", "src/main/java/com/acme/{bill,security}/Rules.java (paths.fullRoute)"},
                    {"src/main/java/com/acme/**/auth/Login.java", "src/main/java/com/acme/**/auth/Login.java (paths.fullRoute)"},
                    {BILL + "*Security*.java", BILL + "*Security*.java (paths.fullRoute)"},
                    {BILL + "TokenAuthentication.java", BILL + "TokenAuthentication.java (paths.fullRoute)"},
                    {BILL + "AuthorizationRules.java", BILL + "AuthorizationRules.java (paths.fullRoute)"},
                    {BILL + "AuthService.java", BILL + "AuthService.java (paths.fullRoute)"},
                    {"src/main/resources/static/openapi.yaml", "src/main/resources/static/openapi.yaml (paths.fullRoute)"},
                    {"src/main/proto/units.proto", "src/main/proto/units.proto (paths.fullRoute)"},
                    {"src/main/resources/units.graphqls", "src/main/resources/units.graphqls (paths.fullRoute)"},
                    {"src/main/avro/units.avsc", "src/main/avro/units.avsc (paths.fullRoute)"},
                    {"docs/orders-v1.yaml", "docs/orders-v1.yaml (a contract of catalog-info.yaml)"},
                    {"docs", "docs/orders-v1.yaml (a contract of catalog-info.yaml, in its scope docs)"},
                    {"src/main/java/com/shop/**", "src/main/java/com/shop/front/SecurityConfig.java (paths.fullRoute, in its scope src/main/java/com/shop/**)"},
                    {"src/main/java/com/shop/front", "src/main/java/com/shop/front/SecurityConfig.java (paths.fullRoute, in its scope src/main/java/com/shop/front)"},
                    // Braces as Glob reads them: one name, a list, a list in a list.
                    {"src/main/java/com/acme/{auth}/Rules.java", "src/main/java/com/acme/{auth}/Rules.java (paths.fullRoute)"},
                    {"src/main/java/com/acme/{bill,auth}/Rules.java", "src/main/java/com/acme/{bill,auth}/Rules.java (paths.fullRoute)"},
                    {"src/main/java/com/acme/{bill,{rates,iam}}/Rules.java", "src/main/java/com/acme/{bill,{rates,iam}}/Rules.java (paths.fullRoute)"},
                    {"services/a/core/app/*", "services/a/core/app/pom.xml (paths.ask, in its scope services/a/core/app/*)"}}) {
                publish("PROJ-64", List.of(billing, hit[0]));
                String note = "PROJ-64 is a Story, but task T1 may change " + hit[1] + ". The one-page route takes no API contract, security, build or database file, so PROJ-64 also needs"
                        + " an approved test design.";
                check("small story: the scope " + hit[0] + " needs the test design, and the sentence names the file and the rule", lastComment("PROJ-64").contains(note)
                        && !lastComment("PROJ-64").contains("only approval") && cli("PROJ-64", "test-design") == 1 && err().startsWith(note));
            }
            approveLld("PROJ-64");
            said.err.clear();
            check("small story: tasks create decides from the approved page, and makes no task for a scope that hides a build file", w.tasks.create("PROJ-64") == 1
                    && err().contains("services/a/core/app/pom.xml (paths.ask") && Work.tasks(Work.state("PROJ-64")).isEmpty());
            publish("PROJ-64", List.of(BILL + "{Units.java"));
            check("small story: a scope with a brace that never closes is not known to be small, and is named", !lastComment("PROJ-64").contains("only approval") && err().contains(BILL + "{Units.java"));
            StringBuilder many = new StringBuilder(BILL + "{Part0");
            for (int i = 1; i <= 2000; i++) many.append(",Part").append(i);
            publish("PROJ-64", List.of(many + "}.java"));
            check("small story: a scope that spells out more names than the tool reads is not known to be small", err().contains("PROJ-64 takes the full route, a test design and an LLD:"
                    + " whether it is small could not be checked (the scope ") && err().contains("spells out more than 2000 names") && !lastComment("PROJ-64").contains("only approval"));
            Path index = tmp.resolve(".git/index");
            byte[] kept = Files.readAllBytes(index);
            Files.writeString(index, "broken");
            publish("PROJ-64", List.of(BILL + "Rates.java"));
            Files.write(index, kept);
            check("small story: files that git cannot list mean the full route", err().contains("whether it is small could not be checked (git ls-files failed (exit ")
                    && !lastComment("PROJ-64").contains("only approval"));
            Files.writeString(tmp.resolve("catalog-info.yaml"), "kind: [\n");
            publish("PROJ-64", List.of(billing));
            check("small story: a catalog that cannot be read hides its contracts, so the story takes the full route", err().contains("PROJ-64 takes the full route, a test design and an LLD:"
                    + " whether it is small could not be checked (catalog-info.yaml: ") && !lastComment("PROJ-64").contains("only approval"));
        } finally {
            Files.delete(tmp.resolve("catalog-info.yaml"));
            Files.delete(tmp.resolve("services/a/core/app/pom.xml"));
            Files.delete(tmp.resolve("src/main/java/com/shop/front/SecurityConfig.java"));
        }
        names();
        Ctx.cfg = Config.parse(SMALL + "paths:\n  fullRoute: []\n  fullRoute+: [\"**/ledger/**\"]\n");
        publish("PROJ-64", List.of(BILL + "AuthService.java"));
        boolean own = lastComment("PROJ-64").contains("only approval");
        publish("PROJ-64", List.of("src/main/java/com/acme/ledger/Entry.java"));
        check("small story: paths.fullRoute is the team's to set", own && lastComment("PROJ-64").contains("src/main/java/com/acme/ledger/Entry.java (paths.fullRoute)"));
        Ctx.cfg = Config.parse(SMALL);
    }

    // paths.fullRoute as the kit ships it: files known by their names, and ordinary names left alone.
    private static void names() throws IOException {
        for (String stack : List.of("java-maven", "java-gradle", "node")) {
            Ctx.cfg = Config.parse(SMALL.replace("java-maven", stack));
            for (String f : """
                    p/JWTFilter.java p/JwtFilter.java p/OAUTH2Client.java p/OAuth2Config.java p/SSOConfig.java p/OktaSSOConfig.java p/SamlConfig.java p/SAMLConfig.java
                    p/authn/A.java p/authz/A.java p/authn.ts p/authz.ts p/AuthzFilter.java src/migration/1.ts p/iam/Roles.java p/identity/Users.java p/SECURITY/A.java p/Auth/A.java p/BasicAuthFilter.java p/ApiKeyAuthFilter.java p/AuthEntryPoint.java
                    p/AuthUtils.java p/AuthController.java p/Authenticator.java p/PasswordEncoder.java p/PermissionRules.java p/CredentialStore.java p/LoginController.java p/CsrfFilter.java
                    p/CorsConfig.java p/CryptoUtil.java p/EncryptionService.java p/useAuth.ts p/requireAuth.ts p/requireAuth/index.ts p/withAuth.tsx p/authUtils.ts p/auth.ts p/auth.service.ts
                    p/auth-guard.js p/api.auth.ts p/auth0.ts p/nextauth.ts p/passport.ts p/rbac.ts p/acl.ts p/sso.ts p/cors.ts p/middleware.ts middleware.js p/securityHeaders.js
                    p/schema.sql p/V1.SQL prisma/schema.prisma drizzle/0001_x.ts knexfile.js db/migrations/001.js p/db/changelog/1.xml
                    p/orders.wsdl p/orders.xsd p/openapi.yaml p/OpenApiConfig.java p/orders-asyncapi.json p/b.proto p/schema.graphql p/b.avsc docs/openapi.yaml docs/orders.xsd
                    gradle.properties app/gradle.properties buildSrc/src/main/java/X.java app/settings.gradle.kts settings.gradle p/package-lock.json p/yarn.lock p/pnpm-lock.yaml
                    pnpm-workspace.yaml Dockerfile p/Dockerfile.dev
                    p/OIDCConfig.java p/OidcConfig.java p/MyOIDCFilter.java p/oidc.ts p/oidc/client.ts p/KeycloakConfig.java p/keycloak.ts p/ApiKeyFilter.java p/apiKey.ts p/api-key.ts p/API_KEY.ts
                    p/SignInController.java p/signin.ts p/SigninForm.tsx app/sign-in/page.tsx compose.yml GNUmakefile p/signIn.ts p/sign-in.tsx p/useSignIn.ts p/RoleGuard.java p/AdminRoleGuard.java p/role.guard.ts p/roles.guard.ts p/admin.role.guard.ts
                    p/AUTH.java p/AUTH_RULES.java p/BASIC_AUTH.java
                    Jenkinsfile ci/Jenkinsfile.release docker-compose.yml p/docker-compose.dev.yaml Makefile next.config.js web/next.config.mjs""".strip().split("\\s+")) {
                publish("PROJ-64", List.of(f));
                if (!lastComment("PROJ-64").contains("task T1 may change " + f + " (paths.")) check("small story: on " + stack + " the name " + f + " needs the full route", false);
            }
            publish("PROJ-64", List.of("""
                    p/Author.java p/AuthorService.java p/AuthoringTool.java p/authors.ts p/authors/list.ts p/author.ts p/SecuritiesTrade.java p/Tokenizer.java p/Pricing.java p/Order.java p/Invoice.java
                    p/Refund.java p/Units.java p/Processor.java p/Lesson.java p/OracleClient.java p/ORACLEClient.java p/Diameter.java p/Corset.java p/LogInterceptor.java p/BlogInput.java
                    p/TokenBucket.java p/ParoleGuardian.java p/roleGuardian.ts p/AssignInvoice.java p/Signing.java p/designing.ts p/compose.ts p/DesignInput.java p/SignInput.java p/design-input.ts p/VoidCheck.java p/voidCommand.ts p/AUTHORS.java p/SessionPlanner.java p/orders.ts p/middlewareList.ts README.md AUTHORS.md docs/security/rules.md docs/auth.md docs/db/schema.sql""".strip().split("\\s+")));
            check("small story: on " + stack + " the names of paths.fullRoute need the full route, and ordinary names and texts under docs/ do not", lastComment("PROJ-64").contains("only approval"));
        }
        Ctx.cfg = Config.parse(SMALL + "paths:\n  fullRoute+: [\"!**/legacy/**\", \"**/legacy/Keys.java\"]\n");
        publish("PROJ-64", List.of("p/legacy/AuthUtils.java"));
        boolean out = lastComment("PROJ-64").contains("only approval");
        publish("PROJ-64", List.of("p/legacy/pom.xml"));
        boolean ask = lastComment("PROJ-64").contains("p/legacy/pom.xml (paths.ask)");
        publish("PROJ-64", List.of("p/legacy/Keys.java"));
        check("small story: a line with ! takes files out again, none of paths.ask, and a line below it takes them back", out && ask && lastComment("PROJ-64").contains("p/legacy/Keys.java (paths.fullRoute)"));
        Ctx.cfg = Config.parse(SMALL);
    }

    // The team is on the full route already: as before the setting, with one sentence that says why.
    private static void fullRouteChosen() throws IOException {
        said.out.clear();
        said.err.clear();
        check("small story: a story with an approved test design takes the full route as before", w.tasks.create("PROJ-30") == 0 && "full".equals(Work.state("PROJ-30").get("route"))
                && out().contains("Test design of PROJ-30 APPROVED") && !small("PROJ-30")
                && err().equals("PROJ-30 takes the full route, a test design and an LLD: the test design 'PROJ-30 - Test scenarios' counts for it."));
        publish("PROJ-30", 2);
        check("small story: the approver of a story on the full route reads the comment as before", !lastComment("PROJ-30").contains("route"));
        publish("PROJ-30", 1);
        wiki.testDesign("PROJ-65");
        check("small story: a test design that is not approved yet is the team's choice too", cli("PROJ-65", "test-design") == 1
                && err().startsWith("PROJ-65 takes the full route, a test design and an LLD: the test design 'PROJ-65 - Test scenarios' counts for it.\nNOT APPROVED: no approval comment yet"));
        tracker.parent.put("PROJ-66", "PROJ-65");
        publish("PROJ-66", 1);
        check("small story: a parent's test design counts, also with a page of its own", cli("PROJ-66", "test-design") == 1
                && err().startsWith("PROJ-66 takes the full route, a test design and an LLD: the test design 'PROJ-65 - Test scenarios' counts for it."));
        publish("PROJ-67", 1);
        tracker.parent.put("PROJ-68", "PROJ-67");
        check("small story: the LLD of a parent that it would use today keeps the full route", cli("PROJ-68", "test-design") == 1
                && err().startsWith("PROJ-68 takes the full route, a test design and an LLD: the LLD of a parent issue, 'PROJ-67 - LLD - pay', counts for it."));
        publish("PROJ-68", 1);
        check("small story: with a page of its own the parent's LLD is not used, so it is small", lastComment("PROJ-68").contains("a small Story"));
        approveLld("PROJ-68");
        check("small story: and it stays small once that page is there", cli("PROJ-68", "test-design") == 0 && w.tasks.create("PROJ-68") == 0 && small("PROJ-68"));
        tracker.types.put("PROJ-75", "sTORY");
        check("small story: the letter case of the type does not matter", cli("PROJ-75", "test-design") == 0 && out().startsWith("NOT NEEDED: PROJ-75 is a sTORY"));
        wiki.publish("ARCH", "", "PROJ-69 - Solution design", "<p>x</p>");
        tracker.parent.put("PROJ-70", "PROJ-69");
        check("small story: a solution design of its epic keeps the full route", cli("PROJ-70", "test-design") == 1
                && err().startsWith("PROJ-70 takes the full route, a test design and an LLD: the solution design 'PROJ-69 - Solution design' governs it."));
        String off = SMALL.replace("approvers:", "testDesign: \"off\"\n  approvers:");
        Ctx.cfg = Config.parse(off.replace("  onePageSmall: [Story]\n", ""));
        publish("PROJ-71", 1);
        approveLld("PROJ-71");
        boolean before = w.tasks.create("PROJ-71") == 0 && "full".equals(Work.state("PROJ-71").get("route"));
        Ctx.cfg = Config.parse(off);
        said.err.clear();
        check("small story: a story whose tasks were made on the full route before the setting stays there", before && w.tasks.create("PROJ-71") == 0
                && "full".equals(Work.state("PROJ-71").get("route")) && err().equals("PROJ-71 takes the full route, a test design and an LLD: its tasks were made on it."));
        Ctx.cfg = Config.parse(SMALL);
    }

    private static void failedLookups() throws IOException {
        String full = "PROJ-72 takes the full route, a test design and an LLD: whether it is small could not be checked (";
        tracker.parentsDown = true;
        outage("parents that cannot be read", "the parents cannot be read");
        tracker.parentsDown = false;
        wiki.searchDown = true;
        outage("a failed lookup of the solution design", "the search is down");
        publish("PROJ-77", 1);
        check("small story, an outage: publishing promises no route", err().startsWith("NOT CHECKED: whether PROJ-77 is small enough") && !out().contains("Next for") && !lastComment("PROJ-77").contains("only approval"));
        approveLld("PROJ-77");
        said.err.clear();
        check("small story, an outage: tasks create makes nothing, so the story is not put on the full route", w.tasks.create("PROJ-77") == 1
                && err().startsWith("Tasks NOT created. NOT CHECKED: whether PROJ-77 is small enough for one page could not be checked (the search is down).") && !Work.state("PROJ-77").containsKey("route"));
        wiki.searchDown = false;
        check("small story, after the outage: the same page is a small story's", w.tasks.create("PROJ-77") == 0 && small("PROJ-77"));
        wiki.titlesDown = true;
        outage("Confluence down", "the wiki is down");
        wiki.titlesDown = false;
        for (String space : List.of("QE", "ARCH", "DEV", "PROD")) {
            Ctx.cfg = Config.parse(SMALL.replace("confluence:\n", "confluence:\n  searchSpaces: [PROD]\n"));
            wiki.hidden.add(space);
            check("small story: the space " + space + " that the account cannot see is no empty space: full route, and the space is named", cli("PROJ-72", "test-design") == 1
                    && err().contains(full + "the Confluence space " + space + " is not found or not visible to this account)."));
            tracker.types.put("PROJ-76", "Bug");
            check("small story: a bug asks for no space, as before (" + space + ")", cli("PROJ-76", "test-design") == 0 && out().startsWith("NOT NEEDED: PROJ-76 is a Bug"));
            wiki.hidden.clear();
        }
        Ctx.cfg = Config.parse(SMALL);
        tracker.typeDown = true;
        outage("a type that cannot be read", "the tracker is down");
        tracker.typeDown = false;
        wiki.publish("DEV", "", "PROJ-72 - LLD - pay", "<p>no tasks here</p>");
        check("small story: a page whose tasks cannot be read means the full route", cli("PROJ-72", "test-design") == 1 && err().contains(full + "the approved LLD page has no '# sdlc-tasks' code block)."));
        Ctx.cfg = Config.parse(SMALL.replace("approvers:", "lld: optional\n  approvers:"));
        int reads = tracker.typeReads;
        check("small story: with gates.lld optional the route is off and the type is not read", cli("PROJ-73", "test-design") == 1 && tracker.typeReads == reads);
        Ctx.cfg = Config.parse(SMALL);
    }

    private static void outage(String what, String why) {
        check("small story, an outage: " + what + ", so nothing is known: try again, and no command of the full route is named", cli("PROJ-72", "test-design") == 1 && err().lines().anyMatch(l -> l.startsWith("NOT CHECKED: "))
                && err().contains(" could not be checked (" + why + "). This is not the answer that it takes the full route: try again when the server answers.")
                && !err().contains("Next for") && !err().contains("/test-design") && !out().contains("NOT NEEDED"));
    }

    // Data Center finds a space by its key, Cloud by a list of keys: an unknown one is an empty list in both.
    private static void visibleSpaces() {
        for (String[] site : new String[][] {{"datacenter", "/rest/api/space?spaceKey="}, {"cloud", "/api/v2/spaces?keys="}}) {
            List<String> asked = new java.util.ArrayList<>();
            var confluence = new sdlc.integrations.Confluence(Config.parse("jira:\n  deployment: " + site[0] + "\n"), (method, path, body) -> {
                asked.add(method + " " + path);
                return sdlc.util.Json.parse(path.endsWith("=DEV%2FA") ? "{\"results\": [{\"id\": 7, \"key\": \"DEV/A\"}]}" : "{\"results\": [], \"size\": 0}");
            });
            check("spaces on " + site[0] + ": one that is there is visible, one that is not is not", confluence.visible("DEV/A") && !confluence.visible("GONE")
                    && asked.equals(List.of("GET " + site[1] + "DEV%2FA", "GET " + site[1] + "GONE")));
        }
    }

    // The route reads the page, the gate reads it again: an approved version with a limit file in its scope, saved in between, makes no task.
    private static void limitBetweenReads() throws IOException {
        publish("PROJ-74", 1);
        String id = wiki.byTitle("DEV", "PROJ-74 - LLD - pay").id(), harmless = wiki.page(id).storage();
        publish("PROJ-74", List.of("pom.xml"));
        approveLld("PROJ-74");
        int[] reads = {0};
        wiki.read = p -> p == null || !p.id().equals(id) || reads[0]++ > 0 ? p
                : new sdlc.workflow.Wiki.Page(p.id(), p.title(), p.space(), p.version(), harmless, p.url(), p.author());
        said.err.clear();
        try {
            check("small story: a page that takes a build file by the time tasks create reads it makes no task", w.tasks.create("PROJ-74") == 1
                    && err().contains("Tasks NOT created: the LLD of PROJ-74 changed while they were made.") && Work.tasks(Work.state("PROJ-74")).isEmpty());
        } finally {
            wiki.read = p -> p;
        }
    }

    // The real change against the base branch, held to the same limits at the end.
    static void change() throws IOException {
        TestRepo.run(repos -> {
            Path r = repos.temp("sdlc-small-story");
            Path origin = r.resolve("origin.git"), repo = r.resolve("work");
            Files.createDirectories(repo);
            Proc.run(r, "git", "init", "-q", "--bare", "-b", "develop", origin.toString());
            git(repo, "init", "-q", "-b", "develop");
            write(repo, ".agent/sdlc.yml", SMALL.replace("stack: java-maven\n", "stack: java-maven\nbuild:\n  verify: \"true\"\n  verifyWindows: \"exit 0\"\n"));
            write(repo, ".gitignore", ".sdlc/\n");
            write(repo, "pom.xml", "<project/>\n");
            write(repo, "prod.txt", "v1\n");
            write(repo, BILL + "Units.java", "class Units {}\n");
            write(repo, "src/main/java/com/acme/security/Login.java", "class Login {\n  int tries = 3;\n  int wait = 10;\n}\n");
            write(repo, "docs/orders-v1.yaml", "openapi: 3.0.0\n");
            write(repo, "catalog-info.yaml", "kind: Component\nmetadata:\n  name: pay\nspec:\n  providesApis: [orders]\n---\nkind: API\nmetadata:\n  name: orders\nspec:\n  definition:\n    $text: ./docs/orders-v1.yaml\n");
            commit(repo, "base");
            git(repo, "remote", "add", "origin", origin.toString());
            git(repo, "push", "-q", "origin", "develop");
            git(repo, "switch", "-q", "-c", "feature/PROJ-61-units");
            sdlc.core.Trusted.env = name -> null;
            Ctx.init(repo);
            Map<String, Object> state = new java.util.LinkedHashMap<>(Map.of("route", "one-page", "smallStory", true));
            Work.save("PROJ-61", state);
            Work.setCurrent("PROJ-61", "");
            write(repo, BILL + "Units.java", "class Units { int n; }\n");
            commit(repo, "small");
            String start = Proc.run(repo, "git", "rev-parse", "HEAD").out().strip();
            check("small change: a change inside the limits is not refused, and check-pr says so", outgrown().isEmpty() && policy().passes()
                    .contains("The change of PROJ-61 is still a small story's: no file of it is named like an API contract, security, build or database file"));

            String login = "src/main/java/com/acme/security/Login.java";
            late(repo, start, "a contract file touched late", List.of("docs/orders-v1.yaml (a contract of catalog-info.yaml)"), () -> write(repo, "docs/orders-v1.yaml", "openapi: 3.0.1\n"));
            late(repo, start, "a build file edited", List.of("pom.xml (paths.ask)"), () -> write(repo, "pom.xml", "<project></project>\n"));
            late(repo, start, "a security file deleted", List.of(login + " (paths.fullRoute)"), () -> Files.delete(repo.resolve(login)));
            late(repo, start, "a security file moved to a plain folder", List.of(login + " (paths.fullRoute)"), () -> git(repo, "mv", login, BILL + "Entry.java"));
            late(repo, start, "a plain file moved into a security folder", List.of("src/main/java/com/acme/security/Units.java (paths.fullRoute)"),
                    () -> git(repo, "mv", BILL + "Units.java", "src/main/java/com/acme/security/Units.java"));
            late(repo, start, "a database migration added, beside a build file", List.of("services/a/pom.xml (paths.ask), src/main/resources/db/migration/V1__units.sql (paths.fullRoute)"), () -> {
                write(repo, "src/main/resources/db/migration/V1__units.sql", "select 1;\n");
                write(repo, "services/a/pom.xml", "<project/>\n");
            });
            late(repo, start, "a contract taken out of the catalog and changed in the same branch", List.of("docs/orders-v1.yaml (a contract of catalog-info.yaml)"), () -> {
                write(repo, "catalog-info.yaml", "kind: Component\nmetadata:\n  name: pay\n");
                write(repo, "docs/orders-v1.yaml", "openapi: 3.0.2\n");
            });

            late(repo, start, "a contract the branch adds to its own catalog", List.of("docs/bills.yaml (a contract of catalog-info.yaml)"), () -> {
                write(repo, "catalog-info.yaml", Files.readString(repo.resolve("catalog-info.yaml")).replace("orders-v1", "bills"));
                write(repo, "docs/bills.yaml", "openapi: 3.0.0\n");
            });
            String catalog = Files.readString(repo.resolve("catalog-info.yaml"));
            write(repo, "catalog-info.yaml", catalog.replace("orders-v1", "bills"));
            write(repo, "docs/bills.yaml", "openapi: 3.0.0\n");
            commit(repo, "late");
            write(repo, "catalog-info.yaml", catalog);
            check("small change: a catalog put back without a commit does not hide the committed contract", outgrown().size() == 1 && outgrown().get(0).contains("touches docs/bills.yaml"));
            git(repo, "reset", "-q", "--hard", start);
            late(repo, start, "a security submodule moved on, with ignore = all in .gitmodules,", List.of("libs/security (paths.fullRoute)"), () -> {
                write(repo, ".gitmodules", "[submodule \"libs/security\"]\n\tpath = libs/security\n\turl = ../security.git\n\tignore = all\n");
                git(repo, "update-index", "--add", "--cacheinfo", "160000," + start + ",libs/security");
                // The folder of a submodule that is not checked out: git add -A keeps the entry.
                Files.createDirectories(repo.resolve("libs/security"));
            });
            // The base moves on and takes a build file: no change of this story.
            git(repo, "switch", "-q", "-c", "other", "origin/develop");
            write(repo, "pom.xml", "<project>other</project>\n");
            commit(repo, "other");
            git(repo, "push", "-q", "origin", "other:develop");
            git(repo, "fetch", "-q", "origin");
            git(repo, "switch", "-q", "feature/PROJ-61-units");
            check("small change: what the base branch got since is not the story's change", outgrown().isEmpty());
            pushAfterPullRequest(repo, state);

            write(repo, "pom.xml", "<project></project>\n");
            commit(repo, "late build file");
            String refusal = "PROJ-61 took the one-page route as a small story, but its change touches pom.xml (paths.ask). The one-page route takes no API contract, security, build or"
                    + " database file: the story needs an approved test design (/test-design PROJ-61), then java .agent/Sdlc.java tasks create PROJ-61.";
            check("small change: check-pr, status and the guard's pull request gate all refuse, with the file and the way out", policy().fails().contains(refusal)
                    && TestOutput.stdout(Status::run).contains("  - " + refusal) && Asserts.shell("gh pr create --fill").reason().contains(refusal));
            check("small change: the pull request gate says it once", outgrown().equals(List.of(refusal)));
            for (String name : List.of("CHANGE_TARGET", "GITHUB_BASE_REF")) {
                sdlc.core.Trusted.env = v -> v.equals(name) ? "develop" : null;
                check("small change: " + name + " does not switch the gate's refusal off", outgrown().equals(List.of(refusal)));
            }
            sdlc.core.Trusted.env = name -> null;
            git(repo, "branch", "origin/develop", "HEAD");
            check("small change: a local branch origin/develop does not hide the change", outgrown().equals(List.of(refusal)));
            git(repo, "branch", "-D", "-q", "origin/develop");
            String base = Proc.run(repo, "git", "rev-parse", "refs/remotes/origin/develop").out().strip();
            git(repo, "replace", base, Proc.run(repo, "git", "-c", "user.name=t", "-c", "user.email=t@example.com", "-c", "commit.gpgsign=false", "commit-tree", "-m", "y", "HEAD^{tree}").out().strip());
            check("small change: a replace ref over the base commit does not hide the change", outgrown().equals(List.of(refusal)));
            git(repo, "replace", "-d", base);
            git(repo, "update-ref", "-d", "refs/remotes/origin/develop");
            check("small change: without the base branch here the change cannot be compared, and the gate refuses", outgrown().size() == 1
                    && outgrown().get(0).startsWith("the change of PROJ-61 could not be compared with origin/develop"));
            git(repo, "fetch", "-q", "origin");

            Ctx.cfg = Config.parse(SMALL.replace("approvers:", "testDesign: \"off\"\n  approvers:"));
            check("small change: with gates.testDesign off the way out asks for no test design", outgrown().size() == 1 && !outgrown().get(0).contains("test design")
                    && outgrown().get(0).endsWith("database file: the story takes the full route once its page names that file in the scope of the task and is published and approved again,"
                            + " then java .agent/Sdlc.java tasks create PROJ-61."));
            wayOutWithoutTestDesign(repo);
            Ctx.cfg = Config.parse(SMALL);
            Work.save("PROJ-61", new java.util.LinkedHashMap<>(Map.of("route", "one-page")));
            check("small change: a bug is not held to the limits", outgrown().isEmpty() && policy().passes().stream().noneMatch(p -> p.contains("small story")));
            Work.save("PROJ-61", state);

            // The way out: an approved test design, then tasks create.
            tracker = new Fakes.Tracker();
            wiki = new Fakes.Wiki();
            said = new Fakes.Recorder();
            w = new Workflow(tracker, wiki, said);
            tmp = repo;
            publish("PROJ-61", List.of(BILL + "Units.java"));
            approveLld("PROJ-61");
            check("small change: tasks create alone does not lift the refusal", w.tasks.create("PROJ-61") == 0 && outgrown().equals(List.of(refusal)));
            wiki.testDesign("PROJ-61");
            check("small change: neither does a test design nobody approved", w.tasks.create("PROJ-61") == 1 && outgrown().equals(List.of(refusal)));
            tracker.say("PROJ-61", Approvals.line("PROJ-61", "testDesign", wiki.page(wiki.byTitle("QE", "PROJ-61 - Test scenarios").id())), "qe", false);
            check("small change: with the test design approved, tasks create puts the story on the full route and the refusal is gone", w.tasks.create("PROJ-61") == 0
                    && "full".equals(Work.state("PROJ-61").get("route")) && !Work.state("PROJ-61").containsKey("smallStory") && outgrown().isEmpty()
                    && policy().fails().stream().noneMatch(f -> f.contains("small story")));
        });
    }

    // The pull request is open: a fix that touches a limit file is not pushed on the one approval. Before the pull request a push is free.
    private static void pushAfterPullRequest(Path repo, Map<String, Object> small) throws IOException {
        String start = Proc.run(repo, "git", "rev-parse", "HEAD").out().strip(), rules = "src/main/java/com/acme/security/Rules.java";
        write(repo, rules, "class Rules {}\n");
        commit(repo, "fix the build");
        Map<String, Object> state = new java.util.LinkedHashMap<>(small);
        Work.save("PROJ-61", state);
        check("small push: before the pull request a push is free", !Asserts.shell("git push origin HEAD").denied());
        String head = Proc.run(repo, "git", "rev-parse", "HEAD").out().strip();
        state.put("tasks", new java.util.LinkedHashMap<>(Map.of("PROJ-161", new java.util.LinkedHashMap<>(Map.of("id", "T1", "reviews",
                List.of(Map.of("verdict", "APPROVE", "commit", head, "at", "2026-12-01T10:00:00Z", "file", "r.md")))))));
        state.put("pr", new java.util.LinkedHashMap<>(Map.of("number", 7)));
        Work.save("PROJ-61", state);
        TestOutput.stdout(Verify::run);
        String reason = Asserts.shell("git push origin HEAD").reason();
        check("small push: with the pull request open, a security file is refused in the words of the other gates, though it was reviewed and verified", reason.contains("PROJ-61 took the one-page"
                + " route as a small story, but its change touches " + rules + " (paths.fullRoute).") && outgrown().size() == 1 && reason.contains(outgrown().get(0)));
        Map<String, Object> full = new java.util.LinkedHashMap<>(Work.state("PROJ-61"));
        full.put("route", "full");
        full.remove("smallStory");
        Work.save("PROJ-61", full);
        check("small push: on the full route the same push is allowed", !Asserts.shell("git push origin HEAD").denied());
        git(repo, "reset", "-q", "--hard", start);
        Work.save("PROJ-61", small);
    }

    private static void wayOutWithoutTestDesign(Path repo) throws IOException {
        Path before = tmp;
        tracker = new Fakes.Tracker();
        wiki = new Fakes.Wiki();
        said = new Fakes.Recorder();
        w = new Workflow(tracker, wiki, said);
        tmp = repo;
        publish("PROJ-61", List.of(BILL + "Units.java", "pom.xml"));
        check("small change: with gates.testDesign off a page that names the file takes the full route", lastComment("PROJ-61").contains("may change pom.xml (paths.ask).")
                && lastComment("PROJ-61").contains("so PROJ-61 takes the full route.") && !lastComment("PROJ-61").contains("test design"));
        approveLld("PROJ-61");
        check("small change: and that page, approved, lifts the refusal", w.tasks.create("PROJ-61") == 0 && "full".equals(Work.state("PROJ-61").get("route")) && outgrown().isEmpty());
        tmp = before;
    }

    private interface Edit {
        void run() throws IOException;
    }

    private static void late(Path repo, String start, String what, List<String> files, Edit edit) throws IOException {
        edit.run();
        commit(repo, "late");
        List<String> said = outgrown();
        check("small change: " + what + " is refused, and named", said.size() == 1
                && said.get(0).startsWith("PROJ-61 took the one-page route as a small story, but its change touches " + files.get(0) + ". The one-page route"));
        git(repo, "reset", "-q", "--hard", start);
    }

    private static void commit(Path repo, String subject) {
        git(repo, "add", "-A");
        git(repo, "-c", "user.name=t", "-c", "user.email=t@example.com", "-c", "commit.gpgsign=false", "-c", "core.hooksPath=/dev/null", "commit", "-q", "-m", subject);
    }

    private static List<String> outgrown() {
        return Gates.prProblems("PROJ-61", null).stream().filter(p -> p.contains("small story")).toList();
    }

    private static sdlc.workflow.Checks.Result policy() {
        return sdlc.workflow.Checks.prPolicy(null, false);
    }

    private static void config() {
        Config optional = Config.parse(ON.replace("approvers:", "lld: optional\n  approvers:"));
        check("config check: a non-empty gates.onePage needs gates.lld required", optional.problems().stream().anyMatch(p -> p.startsWith("gates.onePage names [Bug], but gates.lld is optional")));
        check("config check: gates.onePage with gates.lld required is fine", Config.parse(ON).problems().stream().noneMatch(p -> p.contains("onePage")));
        check("config check: an empty gates.onePage is fine with gates.lld off", Config.parse(RULES.replace("approvers:", "lld: off\n  approvers:"))
                .problems().stream().noneMatch(p -> p.contains("onePage")));
        check("config check: gates.onePageSmall is empty by default, so an existing installation changes nothing", Config.parse(RULES).list("gates.onePageSmall").isEmpty());
        check("config check: gates.onePageSmall needs gates.lld required too", Config.parse(SMALL.replace("approvers:", "lld: optional\n  approvers:")).problems().stream()
                .anyMatch(p -> p.startsWith("gates.onePageSmall names [Story], but gates.lld is optional")));
        check("config check: a type in both lists is refused, in any case", Config.parse(ON + "  onePageSmall: [Story, bug]\n").problems().stream()
                .anyMatch(p -> p.startsWith("gates.onePage and gates.onePageSmall both name [bug]")));
        for (String broken : List.of("**/{ledger,vault/**", "**/ledger}/**", "**/}ledger{/**")) {
            check("config check: a brace of paths.fullRoute that does not match is named: " + broken, Config.parse(SMALL + "paths:\n  fullRoute+: [\"" + broken + "\"]\n").problems().stream()
                    .anyMatch(p -> p.equals("paths.fullRoute: the braces of " + broken + " do not match, so no file name can be compared with it")));
        }
        check("config check: the kit's own paths.fullRoute has no such brace", Config.parse(SMALL).problems().stream().noneMatch(p -> p.contains("paths.fullRoute")));
        check("config check: two lists without a common type are fine", Config.parse(SMALL).problems().stream().noneMatch(p -> p.contains("onePage")));
    }

    // The kit's own texts: the template the route names makes one task with no scenario to link, and the shipped sdlc.yml takes bugs this way.
    static void texts(Path kit) throws IOException {
        Path template = kit.resolve(Approvals.ONE_PAGE);
        if (!Files.isRegularFile(kit.resolve(".github/prompts/mandate.prompt.md"))) return;
        List<Map<String, Object>> tasks = sdlc.workflow.Tasks.parse(Files.readString(template));
        check("one page: the template has exactly one task, with no scenarios line (no test links asked)", tasks.size() == 1 && !tasks.get(0).containsKey("scenarios"));
        List<Map<String, Object>> small = sdlc.workflow.Tasks.parse(Files.readString(kit.resolve(Approvals.SMALL_STORY)));
        check("small story: the template has exactly one task, with no scenarios line, and its files are no limit files", small.size() == 1 && !small.get(0).containsKey("scenarios")
                && Work.strings(small.get(0).get("scope")).stream().noneMatch(f -> sdlc.util.Glob.any(Config.parse("").list("paths.fullRoute"), f)));
        Path yml = kit.resolve(".agent/sdlc.yml");
        check("one page: the shipped sdlc.yml sends bugs the one-page route", Config.parse(Files.readString(yml)).list("gates.onePage").equals(List.of("Bug")));
        check("small story: the shipped sdlc.yml lets a story take the one-page route while it is small", Config.parse(Files.readString(yml)).list("gates.onePageSmall").equals(List.of("Story")));
    }

    private static int create(String key) {
        try {
            return w.tasks.create(key);
        } catch (sdlc.core.UsageException e) {
            said.err.add(e.getMessage());
            return -1;
        }
    }

    private static int cli(String key, String type) {
        said.out.clear();
        said.err.clear();
        return w.approvals.cli("check", key, Approvals.fromCli(type));
    }

    private static void publish(String key, int tasks) throws IOException {
        List<List<String>> scopes = new java.util.ArrayList<>();
        for (int i = 1; i <= tasks; i++) scopes.add(List.of("src/main/java/com/acme/bill/Part" + i + ".java"));
        send(key, draft(key, scopes));
    }

    // One task with this scope.
    private static void publish(String key, List<String> scope) throws IOException {
        send(key, draft(key, List.of(scope)));
    }

    private static Path draft(String key, List<List<String>> scopes) throws IOException {
        StringBuilder md = new StringBuilder("# " + key + " - LLD - pay\n\n```yaml\n# sdlc-tasks\ntasks:\n");
        for (int i = 1; i <= scopes.size(); i++) {
            md.append("  - id: T").append(i).append("\n    title: Part ").append(i).append("\n    scope:\n");
            for (String s : scopes.get(i - 1)) md.append("      - \"").append(s).append("\"\n");
            md.append("    acceptance:\n      - Given a rollover, then 3 units\n");
        }
        Path draft = tmp.resolve(".sdlc/" + key + "/drafts/lld.md");
        sdlc.util.Fs.makeParent(draft);
        Files.writeString(draft, md.append("```\n").toString());
        return draft;
    }

    private static void send(String key, Path draft) throws IOException {
        said.out.clear();
        said.err.clear();
        w.docs.publish(key, "lld", draft);
    }

    private static void approveLld(String key) {
        tracker.say(key, Approvals.line(key, "lld", wiki.page(wiki.byTitle("DEV", key + " - LLD - pay").id())), "lead", false);
    }

    private static String lastComment(String key) {
        List<sdlc.workflow.IssueTracker.Comment> cs = tracker.comments.get(key);
        return cs.get(cs.size() - 1).body();
    }

    private static String out() {
        return String.join("\n", said.out);
    }

    private static String err() {
        return String.join("\n", said.err);
    }

    // The PR gate of a one-page ticket: verify runs the change's tests before and after it (the stand-in runner here) for the files it verified.
    static void proof() throws IOException {
        Config savedCfg = Ctx.cfg;
        Path savedRoot = Ctx.root;
        Path repo = Files.createTempDirectory("sdlc-one-page").toRealPath();
        try {
            Path origin = repo.resolve("origin.git");
            Path r = repo.resolve("work");
            Files.createDirectories(r);
            write(r, ".agent/sdlc.yml", "stack: java-maven\njira:\n  projectKeys: [PROJ]\nbuild:\n  verify: \"true\"\n  verifyWindows: \"exit 0\"\n"); // the stack's Windows command is mvnw.cmd
            write(r, ".gitignore", ".sdlc/\n");
            write(r, "prod.txt", "v1\n");
            write(r, "checks/bug.t", "kept: pass\n");
            // An abstract test file and the files that extend it, as sdlc check's self tests have them: halves runs in each of broken.t and sound.t.
            write(r, "cn/base.t", "abstract\nzero: pass\n");
            write(r, "cn/broken.t", "extends: cn/base.t\n");
            write(r, "cn/mid.t", "abstract\nextends: cn/base.t\n");
            write(r, "cn/sound.t", "extends: cn/mid.t\nimport FIX;\n");
            Proc.run(repo, "git", "init", "-q", "--bare", "-b", "develop", origin.toString());
            git(r, "init", "-q", "-b", "develop");
            git(r, "add", "-A");
            git(r, "-c", "user.name=t", "-c", "user.email=t@example.com", "-c", "commit.gpgsign=false", "-c", "core.hooksPath=/dev/null", "commit", "-q", "-m", "base");
            git(r, "remote", "add", "origin", origin.toString());
            git(r, "push", "-q", "origin", "develop");
            git(r, "switch", "-q", "-c", "bugfix/PROJ-41-rollover");
            Ctx.init(r);
            sdlc.check.Check.proofRunners("stand-in");
            Work.save("PROJ-41", new java.util.LinkedHashMap<>(Map.of("route", "one-page")));
            Work.setCurrent("PROJ-41", "");
            String exit = ". Add a test that fails without the fix. If the fix cannot be tested that way, stop and tell the person: they open the pull request.";
            String refusal = "PROJ-41 takes the one-page route, and no test fails before the change and passes after it: its 1 new test passes before and after it;"
                    + " 1 test that was there before passes before and after it" + exit;

            write(r, "prod.txt", "FIX\n");
            write(r, "checks/bug.t", "kept: pass\nfixed: needs FIX\nstays: pass\n");
            String said = verify();
            check("proof: verify of a one-page story runs its tests before and after the change, and says what it found",
                    said.contains("1 fail before the change and pass after it, 1 new and 1 older pass on both sides, 0 could not be judged"));
            check("proof: a test that fails before the fix opens the gate, though another new one passes on both sides",
                    Verify.proof("PROJ-41").refusal() == null && Verify.proof("PROJ-41").warning() == null && !String.join("\n", gate()).contains("one-page route"));

            write(r, "checks/bug.t", "kept: pass\nstays: pass\n");
            check("proof: the result of an older tree does not open the gate", Verify.proof("PROJ-41").refusal() == null
                    && String.join("\n", gate()).contains("the build was not verified for the current files"));
            verify();
            check("proof: with no new test that fails before the fix, the PR gate refuses, says what it saw and names the way out", gate().contains(refusal)
                    && Verify.proof("PROJ-41").warning() == null);
            check("proof: check-pr gives no warning then, the gate refuses", sdlc.workflow.Checks.prPolicy(null, false).warns().stream().noneMatch(x -> x.contains("PROJ-41")));
            write(r, "checks/bug.t", "kept: pass\nfixed: needs FIX\n");
            check("proof: once a file changed, that refusal is of an older tree: the gate asks for verify again", Verify.proof("PROJ-41").refusal() == null
                    && !gate().contains(refusal) && gate().contains("the build was not verified for the current files (java .agent/Sdlc.java verify)"));
            write(r, "checks/bug.t", "kept: pass\nstays: pass\n");

            // A file that changes while verify measures: what was measured is no longer the tree verify stores, so nothing is stored.
            sdlc.check.Check.beforeProof(() -> {
                try {
                    write(r, "checks/bug.t", "kept: pass\nfixed: needs FIX\nstays: pass\n");
                } catch (IOException e) {
                    throw new java.io.UncheckedIOException(e);
                }
            });
            try {
                said = verify();
            } finally {
                sdlc.check.Check.beforeProof(() -> {});
            }
            write(r, "checks/bug.t", "kept: pass\nstays: pass\n");
            check("proof: a file changed while verify ran the tests before and after the change: verify fails and stores nothing, so the gate still refuses",
                    said.contains("files changed while the build ran; run verify again.") && !said.contains("VERIFY PASSED") && gate().contains(refusal));
            verify();

            // The base of the measure is the project's: a CI variable on the agent's own command line does not move it.
            java.util.function.Function<String, String> env = sdlc.core.Trusted.env;
            try {
                for (String name : List.of("CHANGE_TARGET", "GITHUB_BASE_REF")) {
                    sdlc.core.Trusted.env = v -> v.equals(name) ? "nope" : env.apply(v);
                    said = verify();
                    check("proof: " + name + " of the command line does not set the base of the measure: the change against develop is measured, and the gate refuses",
                            said.contains("VERIFY PASSED") && gate().contains(refusal) && "origin/develop".equals(proofMap().get("base")));
                }
                sdlc.core.Trusted.env = v -> v.equals("SDLC_BASE_BRANCH") ? "nope" : env.apply(v);
                said = verify();
                String fetch = "verify could not run the tests of PROJ-41 before and after the change: the base branch origin/nope is not in this checkout: fetch it first"
                        + " (git fetch origin). Then run java .agent/Sdlc.java verify again.";
                check("proof: a usage error of the measure (a base branch that is not here) passes verify, and the gate refuses with it", said.contains("VERIFY PASSED")
                        && fetch.equals(Verify.proof("PROJ-41").refusal()) && gate().contains(fetch) && Verify.proof("PROJ-41").warning() == null);

                // A local branch named origin/develop at the branch's first commit does not move the base: it is read from refs/remotes/origin. Against
                // that commit, where prod.txt is BROKEN, the weak test would fail before the change.
                write(r, "prod.txt", "BROKEN\n");
                git(r, "add", "prod.txt");
                git(r, "-c", "user.name=t", "-c", "user.email=t@example.com", "-c", "commit.gpgsign=false", "-c", "core.hooksPath=/dev/null", "commit", "-q", "-m", "x");
                String x = Proc.run(r, "git", "rev-parse", "HEAD").out().strip();
                write(r, "prod.txt", "FIX\n");
                write(r, "checks/bug.t", "kept: pass\nweak: fails-with BROKEN\n");
                git(r, "branch", "origin/develop", x);
                for (String person : List.of("", "develop")) {
                    sdlc.core.Trusted.env = v -> v.equals("SDLC_BASE_BRANCH") && !person.isEmpty() ? person : env.apply(v);
                    said = verify();
                    check("proof: a local branch origin/develop does not move the base" + (person.isEmpty() ? "" : " that SDLC_BASE_BRANCH names")
                            + ": the new test passes on both sides, and the gate refuses", said.contains("VERIFY PASSED") && refusal.equals(Verify.proof("PROJ-41").refusal())
                            && "origin/develop".equals(proofMap().get("base")));
                }
                sdlc.core.Trusted.env = v -> sdlc.core.Trusted.BASE_VARIABLES.contains(v) ? null : env.apply(v);
                String develop = Proc.run(r, "git", "rev-parse", "refs/remotes/origin/develop").out().strip();
                sdlc.check.Change local = sdlc.check.Change.of(null);
                check("sdlc check: a local branch origin/develop does not move its base either", develop.equals(local.base) && "origin/develop".equals(local.baseName));
                git(r, "branch", "-D", "-q", "origin/develop");
                git(r, "update-ref", "-d", "refs/remotes/origin/develop");
                check("sdlc check: with no origin/develop fetched it still takes the local branch develop", "develop".equals(sdlc.check.Change.of(null).baseName));
                sdlc.core.Trusted.env = env;
                said = verify();
                check("proof: with no origin/develop fetched, the local branch develop is not the base: the gate refuses until it is fetched", said.contains("VERIFY PASSED")
                        && ("verify could not run the tests of PROJ-41 before and after the change: the base branch origin/develop is not in this checkout: fetch it first"
                        + " (git fetch origin). Then run java .agent/Sdlc.java verify again.").equals(Verify.proof("PROJ-41").refusal()));
                git(r, "fetch", "-q", "origin");

                // A proof counts only against the base the gate would measure against now: one of the branch's own pushed commit, where prod.txt is
                // BROKEN, measured while SDLC_BASE_BRANCH named it, does not count once the variable is gone.
                git(r, "push", "-q", "origin", "HEAD:refs/heads/bugfix/PROJ-41-rollover");
                git(r, "fetch", "-q", "origin");
                java.util.function.Function<String, String> none = v -> sdlc.core.Trusted.BASE_VARIABLES.contains(v) ? null : env.apply(v);
                sdlc.core.Trusted.env = v -> v.equals("SDLC_BASE_BRANCH") ? "bugfix/PROJ-41-rollover" : none.apply(v);
                said = verify();
                boolean own = said.contains("1 fail before the change and pass after it") && "origin/bugfix/PROJ-41-rollover".equals(proofMap().get("base"));
                check("proof: a proof measured against the base the gate measures against opens it", own && Verify.proof("PROJ-41").refusal() == null
                        && Verify.proof("PROJ-41").warning() == null);
                sdlc.core.Trusted.env = none;
                String moved = "verify measured the tests of PROJ-41 before and after the change against origin/bugfix/PROJ-41-rollover, not against origin/develop,"
                        + " the base it measures against now: run java .agent/Sdlc.java verify again.";
                check("proof: the same proof against another base than the gate's refuses, and names both bases", own && moved.equals(Verify.proof("PROJ-41").refusal())
                        && gate().contains(moved) && Verify.proof("PROJ-41").warning() == null);
                sdlc.core.Trusted.env = v -> v.equals("SDLC_BASE_BRANCH") ? "a..b" : none.apply(v);
                check("proof: with a base variable that names no branch at the gate, the gate cannot tell the base and refuses",
                        ("verify cannot tell the base it measures the tests of PROJ-41 against: SDLC_BASE_BRANCH does not hold a branch name: a..b."
                        + " Then run java .agent/Sdlc.java verify again.").equals(Verify.proof("PROJ-41").refusal()));
                sdlc.core.Trusted.env = none;
                said = verify();
                check("proof: verify again measures against origin/develop, where the weak test passes on both sides: the gate refuses",
                        "origin/develop".equals(proofMap().get("base")) && refusal.equals(Verify.proof("PROJ-41").refusal()));

                // A replace ref over the base commit, to a commit whose prod.txt is BROKEN, does not change the tree the tests run against before the change.
                String fake = Proc.run(r, "git", "-c", "user.name=t", "-c", "user.email=t@example.com", "-c", "commit.gpgsign=false", "commit-tree", "-m", "y",
                        "HEAD^{tree}").out().strip();
                git(r, "replace", develop, fake);
                boolean replaced = "BROKEN".equals(Proc.run(r, "git", "show", develop + ":prod.txt").out().strip());
                try {
                    said = verify();
                    check("proof: a replace ref over the base commit does not change the measure: the weak test passes on both sides, and the gate refuses",
                            replaced && said.contains("0 fail before the change and pass after it") && refusal.equals(Verify.proof("PROJ-41").refusal())
                            && !Proc.ENV.containsKey("GIT_NO_REPLACE_OBJECTS"));
                } finally {
                    git(r, "replace", "-d", develop);
                }
                sdlc.core.Trusted.env = env;
                write(r, "checks/bug.t", "kept: pass\nstays: pass\n");
                verify();
            } finally {
                sdlc.core.Trusted.env = env;
            }

            write(r, "checks/bug.t", "kept: pass and more\n");
            verify();
            check("proof: a test that was there before and passes before and after the change, edited or not, does not open the gate: it refuses and says so",
                    ("PROJ-41 takes the one-page route, and no test fails before the change and passes after it: 1 test that was there before passes before and after it" + exit)
                    .equals(Verify.proof("PROJ-41").refusal()));
            write(r, "checks/bug.t", "kept: pass\n");
            verify();
            check("proof: a change with no test does not open the gate: it refuses and says so",
                    ("PROJ-41 takes the one-page route, and no test fails before the change and passes after it: the change against origin/develop has no test" + exit)
                    .equals(Verify.proof("PROJ-41").refusal()) && Verify.proof("PROJ-41").warning() == null);
            write(r, "checks/off.t", "skips: skip\n");
            verify();
            check("proof: a new test that is skipped does not open the gate either",
                    ("PROJ-41 takes the one-page route, and no test fails before the change and passes after it: 1 other test is skipped, moved, or not passing after it" + exit)
                    .equals(Verify.proof("PROJ-41").refusal()));
            Files.delete(r.resolve("checks/off.t"));
            write(r, "checks/bug.t", "kept: pass\nlater: skip\n");
            verify();
            check("proof: a skipped test added to a test file that was there is a skipped test, not one that could not be judged: the gate refuses",
                    ("PROJ-41 takes the one-page route, and no test fails before the change and passes after it: 1 test that was there before passes before and after it;"
                    + " 1 other test is skipped, moved, or not passing after it" + exit).equals(Verify.proof("PROJ-41").refusal()) && Verify.proof("PROJ-41").warning() == null);
            write(r, "checks/bug.t", "kept: pass\nfixed: jsthrows-unless FIX TypeError - twice is not a function\n");
            verify();
            String absent = Verify.proof("PROJ-41").warning();
            check("proof: a test that threw before the change as what it calls did not exist yet still warns, and nothing is refused", Verify.proof("PROJ-41").refusal() == null
                    && absent != null && absent.startsWith("1 test(s) of PROJ-41 could not be judged before and after the change (checks/bug.t: before the change it threw TypeError"));
            write(r, "checks/bug.t", "kept: pass\n");

            write(r, "checks/bug.t", "kept: pass\nthrows: error-unless FIX\n");
            said = verify();
            check("proof: a test that fails before the change by an exception and passes after it is a proof: the gate opens",
                    said.contains("1 fail before the change and pass after it") && Verify.proof("PROJ-41").refusal() == null && Verify.proof("PROJ-41").warning() == null);
            // A new feature's test that does not compile on the old code, alone and beside one that passes on both sides: a person looks, it is no proof.
            Work.save("PROJ-41", new java.util.LinkedHashMap<>(Map.of("route", "one-page", "smallStory", true)));
            write(r, "checks/bug.t", "kept: pass\n");
            write(r, "cn/feature.t", "added: compile-needs FIX\n");
            for (String beside : List.of("kept: pass\n", "kept: pass\nstays: pass\n")) {
                write(r, "checks/bug.t", beside);
                said = verify();
                String look = Verify.proof("PROJ-41").warning();
                check("proof: a small story's new test that does not compile before the change is no proof: a warning for a person, not silence" + (beside.contains("stays") ? ", also beside an idle one" : ""),
                        said.contains("0 fail before the change and pass after it") && Verify.proof("PROJ-41").refusal() == null && look != null
                        && look.contains("could not be judged before and after the change (cn/feature.t: before the change the file does not compile")
                        && look.endsWith("A person checks that a test fails without the fix."));
            }
            Files.delete(r.resolve("cn/feature.t"));
            verify();
            check("proof: a small story whose new test passes on both sides is refused as a bug is", gate().contains(refusal));
            Work.save("PROJ-41", new java.util.LinkedHashMap<>(Map.of("route", "one-page")));
            write(r, "checks/bug.t", "kept: pass\n");
            write(r, "cn/base.t", "abstract\nzero: pass\nhalves: needs FIX\n");
            verify();
            check("proof: a test of an abstract file counts in each file that extends it, also where it fails before the change only in another one",
                    proofMap().get("failBefore") instanceof Number n && n.longValue() == 2 && Verify.proof("PROJ-41").refusal() == null);
            write(r, "cn/base.t", "abstract\nzero: pass\n");
            verify();

            // The test that proves the fix must be there, unchanged, at the gate: verify's fingerprint leaves out folders such as build/.
            write(r, "checks/build/proof.t", "fixed: needs FIX\n");
            List<List<String>> lookups = new java.util.ArrayList<>();
            Proc.watch(cmd -> { if (cmd.contains("rev-parse") && cmd.get(cmd.size() - 1).endsWith(":checks/build/proof.t")) lookups.add(cmd); });
            try {
                said = verify();
            } finally {
                Proc.watch(null);
            }
            check("proof reuses the changed test's blob id from the measured tree", lookups.isEmpty());
            check("proof: verify keeps the test files that prove the fix, with a hash of each", said.contains("1 fail before the change and pass after it")
                    && proofMap().get("proofFiles") instanceof Map<?, ?> kept && kept.keySet().equals(java.util.Set.of("checks/build/proof.t"))
                    && Verify.proof("PROJ-41").refusal() == null && Verify.proof("PROJ-41").warning() == null);
            String again = ": run java .agent/Sdlc.java verify again.";
            Files.delete(r.resolve("checks/build/proof.t"));
            check("proof: the proving test deleted after verify, in a folder the fingerprint leaves out: the gate refuses and names it", Verify.current()
                    && ("PROJ-41 takes the one-page route, and checks/build/proof.t, the test file that failed before the change and passed after it, was deleted after verify ran it" + again)
                    .equals(Verify.proof("PROJ-41").refusal()));
            write(r, "checks/build/proof.t", "fixed: needs FIX\nmore: pass\n");
            check("proof: the proving test changed after verify: the gate refuses and names it", Verify.current()
                    && ("PROJ-41 takes the one-page route, and checks/build/proof.t, the test file that failed before the change and passed after it, changed after verify ran it" + again)
                    .equals(Verify.proof("PROJ-41").refusal()));
            write(r, "checks/build/proof.t", "fixed: needs FIX\n");
            check("proof: the proving test as verify ran it opens the gate again", Verify.proof("PROJ-41").refusal() == null);
            proofGroup(r, again);
            Map<String, Object> unkept = new java.util.LinkedHashMap<>(Verify.last());
            Map<Object, Object> measured = new java.util.LinkedHashMap<>(proofMap());
            measured.remove("proofFiles");
            unkept.put("proof", measured);
            sdlc.core.Store.write(Ctx.work("verify.json"), unkept);
            check("proof: a verify.json of the earlier version with a test that fails before the change refuses: verify did not keep its file",
                    ("PROJ-41 takes the one-page route, and verify did not keep which test file failed before the change and passed after it" + again).equals(Verify.proof("PROJ-41").refusal()));
            Files.delete(r.resolve("checks/build/proof.t"));
            verify();

            // A verify.json of the version before passBothOld, other and base were kept reads as it is.
            Map<String, Object> older = new java.util.LinkedHashMap<>(Verify.last());
            older.put("proof", new java.util.LinkedHashMap<>(Map.of("failBefore", 0, "passBoth", 0, "unclear", 0, "why", "", "noRunner", List.of(), "seconds", 1)));
            sdlc.core.Store.write(Ctx.work("verify.json"), older);
            check("proof: a verify.json of the earlier version reads, and a change with no test refuses",
                    ("PROJ-41 takes the one-page route, and no test fails before the change and passes after it: the change has no test" + exit).equals(Verify.proof("PROJ-41").refusal()));

            write(r, "checks/slow.t", "hangs: timeout\n");
            verify();
            String unclear = Verify.proof("PROJ-41").warning();
            check("proof: a test that could not be judged warns, and nothing is refused", Verify.proof("PROJ-41").refusal() == null && unclear != null
                    && unclear.startsWith("1 test(s) of PROJ-41 could not be judged before and after the change (checks/slow.t: ")
                    && unclear.endsWith("). A person checks that a test fails without the fix."));
            java.util.function.Function<String, String> runner = sdlc.core.Trusted.env;
            sdlc.core.Trusted.env = v -> sdlc.core.Trusted.BASE_VARIABLES.contains(v) ? null : runner.apply(v); // a CI runner's own base is not this project's
            try {
                check("proof: check-pr prints the warning", sdlc.workflow.Checks.prPolicy(null, false).warns().contains(unclear));
                List<List<String>> commands = new java.util.ArrayList<>();
                Proc.watch(commands::add);
                String status = TestOutput.stdout(Status::run);
                check("proof: status reports the current build and its warning without making it a refusal",
                        status.contains("Build verified for the current files: yes") && status.contains("WARN  " + unclear) && !status.contains("- " + unclear));
                check("proof: status scans the tree once for the build, the PR gate and the warning",
                        commands.stream().filter(c -> c.contains("--stdin-paths")).count() == 1);
            } finally {
                Proc.watch(null);
                sdlc.core.Trusted.env = runner;
            }

            Files.delete(r.resolve("checks/slow.t"));
            String changed = TestOutput.stdout(Status::run);
            check("proof: the next status drops the obsolete warning and refuses the changed tree",
                    changed.contains("Build verified for the current files: no") && !changed.contains(unclear) && changed.contains("- the build was not verified"));
            write(r, "checks/bug.t", "kept: pass\n");
            write(r, "src/bill.test.js", "test('rollover', () => {})\n");
            verify();
            check("proof: with no runner for the test file, a warning names it and nothing is refused", Verify.proof("PROJ-41").refusal() == null
                    && "no test of PROJ-41 was run before and after the change: no runner here runs src/bill.test.js. A person checks that a test fails without the fix."
                    .equals(Verify.proof("PROJ-41").warning()));
            write(r, "checks/bug.t", "kept: pass\nstays: pass\n");
            verify();
            check("proof: and where other tests ran and none fails before the change, the warning says what they showed",
                    Verify.proof("PROJ-41").refusal() == null && ("no test of PROJ-41 that ran fails before the change and passes after it (its 1 new test passes before and after it;"
                    + " 1 test that was there before passes before and after it): no runner here runs src/bill.test.js. A person checks that a test fails without the fix.")
                    .equals(Verify.proof("PROJ-41").warning()));
            write(r, "checks/bug.t", "kept: pass\n");

            sdlc.check.Check.proofRunners("fails");
            write(r, "src/bill.test.js", "test('rollover', () => { expect(1).toBe(1) })\n");
            check("proof: an engine that fails does not fail verify, and warns", verify().contains("VERIFY PASSED") && Verify.proof("PROJ-41").refusal() == null
                    && Verify.proof("PROJ-41").warning().startsWith("the tests of PROJ-41 could not be run before and after the change (IllegalStateException: planted)"));
            sdlc.check.Check.proofRunners("stand-in");

            Work.save("PROJ-41", new java.util.LinkedHashMap<>(Map.of("route", "full")));
            write(r, "src/bill.test.js", "test('rollover', () => {})\n");
            check("proof: a story on the full route is not measured", !verify().contains("one-page route") && !Verify.last().containsKey("proof")
                    && Verify.proof("PROJ-41").refusal() == null);
            Map<String, Object> saved = Verify.last();
            Ctx.cfg = Config.parse(Files.readString(r.resolve(".agent/sdlc.yml")) + "  mutation: \"echo altered > prod.txt\"\n");
            TestOutput ran = TestOutput.merged(Verify::run);
            said = ran.out();
            check("verify: a mutation command that leaves source changes does not certify the build", ran.code() == 1 && said.contains("VERIFY REFUSED: files changed while the mutation command")
                    && !said.contains("VERIFY PASSED") && saved.equals(Verify.last()) && !Verify.current());
            write(r, "prod.txt", "FIX\n");
            Ctx.cfg = Config.parse(Files.readString(r.resolve(".agent/sdlc.yml")) + "  mutation: \"git status -s -- no-such-file\"\n");
            ran = TestOutput.merged(Verify::run);
            said = ran.out();
            check("verify: a mutation command that changes nothing certifies the build", ran.code() == 0 && said.contains("VERIFY PASSED") && !saved.equals(Verify.last()) && Verify.current());
            Ctx.init(r);
            verify();
            Work.save("PROJ-41", new java.util.LinkedHashMap<>(Map.of("route", "one-page")));
            check("proof: a verify that measured nothing for a one-page story does not open the gate",
                    gate().contains("verify did not run the tests of PROJ-41 before and after the change: run java .agent/Sdlc.java verify"));
        } finally {
            sdlc.check.Check.proofRunners("");
            Ctx.root = savedRoot;
            Ctx.cfg = savedCfg;
            sdlc.check.Check.removeLeft();
            try (java.util.stream.Stream<Path> s = Files.walk(repo)) {
                for (Path p : s.sorted(java.util.Comparator.reverseOrder()).toList()) {
                    p.toFile().setWritable(true); // git's objects are read-only, and Windows deletes no read-only file
                    Files.deleteIfExists(p);
                }
            }
        }
    }

    private static void proofGroup(Path r, String again) throws IOException {
        List<List<String>> lookups = new java.util.ArrayList<>();
        String other = "checks/build/second proof.t";
        write(r, other, "another: needs FIX\n");
        verify();
        Proc.watch(cmd -> { if (cmd.contains("hash-object")) lookups.add(cmd); });
        try {
            check("proof: one tree hash and one Git read cover all proving tests, including a space in the path",
                    proofMap().get("proofFiles") instanceof Map<?, ?> files && files.size() == 2
                    && Verify.proof("PROJ-41").refusal() == null && lookups.size() == 2);
        } finally {
            Proc.watch(null);
        }
        write(r, other, "another: pass\n");
        String changed = "PROJ-41 takes the one-page route, and " + other + ", the test file that failed before the change and passed after it, changed after verify ran it" + again;
        check("proof: a later file with different contents is still named", Verify.current() && changed.equals(Verify.proof("PROJ-41").refusal()));
        Files.delete(r.resolve(other));
        check("proof: a missing test after another is named", Verify.current()
                && ("PROJ-41 takes the one-page route, and " + other + ", the test file that failed before the change and passed after it, was deleted after verify ran it" + again)
                .equals(Verify.proof("PROJ-41").refusal()));
        write(r, "checks/build/proof.t", "fixed: pass\n");
        check("proof: an earlier change takes precedence over a later deletion",
                changed.replace(other, "checks/build/proof.t").equals(Verify.proof("PROJ-41").refusal()));
        write(r, "checks/build/proof.t", "fixed: needs FIX\n");
        Files.createDirectory(r.resolve(other));
        check("proof: Git cannot read the group, so the gate reports the unreadable file", changed.equals(Verify.proof("PROJ-41").refusal()));
        Files.delete(r.resolve(other));
    }

    private static Map<?, ?> proofMap() {
        return Verify.last().get("proof") instanceof Map<?, ?> m ? m : Map.of();
    }

    private static List<String> gate() {
        return Gates.prProblems("PROJ-41", null);
    }

    private static String verify() {
        return TestOutput.merged(Verify::run).out();
    }

    private static void git(Path r, String... args) {
        String[] cmd = new String[args.length + 1];
        cmd[0] = "git";
        System.arraycopy(args, 0, cmd, 1, args.length);
        Proc.run(r, cmd);
    }
}
