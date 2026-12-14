package sdlc.selftest;

import static sdlc.selftest.Asserts.check;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import sdlc.core.Config;
import sdlc.core.Ctx;
import sdlc.core.Work;
import sdlc.workflow.Approvals;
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
            parentOnly();
            otherTypes();
            unreadType();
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
        code = cli("PROJ-31", "lld");
        check("one page: before the page, the next step is /design with the template, and no test design",
                code == 1 && err().contains("Next for PROJ-31: /design PROJ-31 (PROJ-31 is a Bug, which takes the one-page route: one page from " + Approvals.ONE_PAGE
                        + " with exactly one task, and no test design), then /feature PROJ-31.") && !err().contains("/test-design"));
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
        check("two tasks: approval check test-design is the normal check, with the reason first", cli("PROJ-32", "test-design") == 1 && !out().contains("NOT NEEDED")
                && err().startsWith(note + "\nNOT APPROVED:"));
        wiki.approvedTestDesign(tracker, "PROJ-32");
        check("two tasks: with the test design approved the tasks are made, on the full route",
                w.tasks.create("PROJ-32") == 0 && "full".equals(Work.state("PROJ-32").get("route")) && Work.tasks(Work.state("PROJ-32")).size() == 2);
    }

    private static void parentOnly() {
        tracker.types.put("PROJ-33", "Bug");
        tracker.parent.put("PROJ-33", "PROJ-30");
        said.err.clear();
        int before = tracker.created.size();
        String own = "PROJ-33 is a Bug, which takes the one-page route: it needs its own LLD titled 'PROJ-33 - LLD - pay' in space DEV, and the LLD of a parent issue"
                + " does not count. Write it with /design PROJ-33";
        check("parent only: tasks create refuses a bug with only its parent's pages, and says it needs its own page",
                create("PROJ-33") == 1 && err().contains(own) && tracker.created.size() == before);
        check("parent only: approval check lld gives the same answer, with /design as the next step", cli("PROJ-33", "lld") == 1 && err().contains(own)
                && err().contains("Next for PROJ-33: /design PROJ-33 (PROJ-33 is a Bug"));
        tracker.types.put("PROJ-37", "Bug");
        check("one page: a bug with no page and no parent is told to write its own page", cli("PROJ-37", "lld") == 1
                && err().contains("PROJ-37 is a Bug, which takes the one-page route: it needs its own LLD titled 'PROJ-37 - LLD - pay' in space DEV. Write it with /design PROJ-37"));
    }

    private static void otherTypes() {
        tracker.types.put("PROJ-34", "Story");
        tracker.parent.put("PROJ-34", "PROJ-30");
        said.out.clear();
        check("not in the list: a story still takes its parent's approved pages", w.tasks.create("PROJ-34") == 0 && out().contains("Test design of PROJ-30 APPROVED")
                && out().contains("LLD of PROJ-30 APPROVED") && "full".equals(Work.state("PROJ-34").get("route")));
        check("not in the list: approval check test-design is the normal check", cli("PROJ-34", "test-design") == 0 && out().startsWith("APPROVED: Test design"));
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
            check("type not read: the full route, said in one line", cli("PROJ-37", "test-design") == 1
                    && err().startsWith("Could not read the type of PROJ-37 from Jira (the tracker is down), so it takes the full route: a test design and an LLD.\nNOT APPROVED:"));
        } finally {
            tracker.typeDown = false;
        }
        tracker.types.put("PROJ-38", " ");
        check("type empty: the full route, said in one line", cli("PROJ-38", "test-design") == 1
                && err().startsWith("Jira gives no type for PROJ-38, so it takes the full route: a test design and an LLD."));
    }

    private static void config() {
        Config optional = Config.parse(ON.replace("approvers:", "lld: optional\n  approvers:"));
        check("config check: a non-empty gates.onePage needs gates.lld required", optional.problems().stream().anyMatch(p -> p.startsWith("gates.onePage names [Bug], but gates.lld is optional")));
        check("config check: gates.onePage with gates.lld required is fine", Config.parse(ON).problems().stream().noneMatch(p -> p.contains("onePage")));
        check("config check: an empty gates.onePage is fine with gates.lld off", Config.parse(RULES.replace("approvers:", "lld: off\n  approvers:"))
                .problems().stream().noneMatch(p -> p.contains("onePage")));
    }

    // The kit's own texts: the template the route names makes one task with no scenario to link, and the shipped sdlc.yml takes bugs this way.
    static void texts(Path kit) throws IOException {
        Path template = kit.resolve(Approvals.ONE_PAGE);
        if (!Files.isRegularFile(kit.resolve(".github/prompts/mandate.prompt.md"))) return;
        List<Map<String, Object>> tasks = sdlc.workflow.Tasks.parse(Files.readString(template));
        check("one page: the template has exactly one task, with no scenarios line (no test links asked)", tasks.size() == 1 && !tasks.get(0).containsKey("scenarios"));
        Path yml = kit.resolve(".agent/sdlc.yml");
        check("one page: the shipped sdlc.yml sends bugs the one-page route", Config.parse(Files.readString(yml)).list("gates.onePage").equals(List.of("Bug")));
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
        StringBuilder md = new StringBuilder("# " + key + " - LLD - pay\n\n```yaml\n# sdlc-tasks\ntasks:\n");
        for (int i = 1; i <= tasks; i++) {
            md.append("  - id: T").append(i).append("\n    title: Part ").append(i).append("\n    scope: [src/main/java/com/acme/bill/Part").append(i)
                    .append(".java]\n    acceptance:\n      - Given a rollover, then 3 units\n");
        }
        Path draft = tmp.resolve(".sdlc/" + key + "/drafts/lld.md");
        sdlc.util.Fs.makeParent(draft);
        Files.writeString(draft, md.append("```\n").toString());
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
}
