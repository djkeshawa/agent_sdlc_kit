package sdlc.selftest;

import static sdlc.selftest.Asserts.check;
import static sdlc.selftest.TestRepo.git;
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
import sdlc.util.Json;
import sdlc.workflow.Approvals;
import sdlc.workflow.Checks;
import sdlc.workflow.Gates;
import sdlc.workflow.Loops;
import sdlc.workflow.Verify;
import sdlc.workflow.Workflow;

// A design page that gets a new version after its tasks were made: no pull request until a person approved it, tasks create took it, and a review read it.
final class PageVersionTests {
    private PageVersionTests() {}

    private static final String RULES = "stack: java-maven\nproject:\n  team: pay\njira:\n  projectKeys: [PROJ]\nbuild:\n  verify: \"true\"\n  verifyWindows: \"exit 0\"\n"
            + "confluence:\n  publish:\n    lld: {space: DEV}\n    testDesign: {space: QE}\ngates:\n  onePage: [Bug]\n  approvers:\n    lld: [lead]\n    testDesign: [qe]\n";

    private static Fakes.Tracker tracker;
    private static Fakes.Wiki wiki;
    private static Fakes.Recorder said;
    private static Workflow w;
    private static Path repo;
    private static int reports;

    static void run() throws IOException {
        TestRepo.run(repos -> {
            repo = repos.temp("sdlc-page-version");
            write(repo, ".agent/sdlc.yml", RULES);
            write(repo, ".gitignore", ".sdlc/\n");
            write(repo, "src/main/java/com/acme/bill/Units.java", "class Units {}\n");
            git(repo, "init", "-q", "-b", "develop");
            commit("base");
            git(repo, "update-ref", "refs/remotes/origin/develop", "HEAD");
            sdlc.core.Trusted.env = name -> null;
            Ctx.init(repo);
            tracker = new Fakes.Tracker();
            wiki = new Fakes.Wiki();
            said = new Fakes.Recorder();
            w = new Workflow(tracker, wiki, said);
            tracker.types.put("PROJ-1", "Bug");
            wiki.approvedTestDesign(tracker, "PROJ-2");
            newVersion("the one page", "PROJ-1");
            newVersion("the full route", "PROJ-2");
            parentsPage();
            eachTask();
            byHand();
        });
    }

    private static void newVersion(String route, String story) throws IOException {
        String at = route + ": ";
        String task = started(story);
        check(at + "an unchanged page asks for nothing", review(task, "APPROVE") == 0 && problems(story).isEmpty() && checked().fails().isEmpty()
                && checked().passes().contains("The LLD of " + story + " is still the one its tasks were made from (v1)"));

        publish(story, "50.00 EUR ships free");
        String old = "the LLD of " + story + " is at v2, but its tasks were made from v1. Publishing it again does not help: a person approves v2 (java .agent/Sdlc.java approval check " + story
                + " lld), then run java .agent/Sdlc.java tasks create " + story + " and bring the change in line with it.";
        int reads = wiki.reads;
        check(at + "v2 without an approval: status names it, and the guard opens no pull request", problems(story).equals(List.of(old)) && TestOutput.stdout(Status::run).contains("  - " + old)
                && Asserts.shell("gh pr create --fill").reason().contains(old));
        check(at + "the gates ask Confluence nothing", wiki.reads == reads);
        check(at + "v2 without an approval: check-pr fails with the same words, once", checked().fails().equals(List.of(old)));
        check(at + "tasks create without the approval changes nothing", w.tasks.create(story) == 1 && problems(story).equals(List.of(old)));
        check(at + "before a pull request is open a push stays free", !Asserts.shell("git push origin HEAD").denied());
        openPullRequest(story);
        check(at + "with a pull request open, no push while v2 has no approval", Asserts.shell("git push origin HEAD").reason().contains(old));

        approve(story);
        check(at + "v2 approved, tasks create not run: still refused", problems(story).equals(List.of(old)));
        said.out.clear();
        String changed = "The page changed since the tasks were made: v1 -> v2. Bring the change in line with it, then verify and review again.";
        check(at + "tasks create takes v2, and says that the page changed", w.tasks.create(story) == 0 && said.out.contains(changed) && checked().fails().isEmpty());
        said.out.clear();
        String unread = "the page changed to v2 after the last review (" + head().substring(0, 7) + "): review the current HEAD against it";
        check(at + "v2 approved, the old code: status asks for a review with the reason, and the guard opens no pull request", problems(story).equals(List.of(unread))
                && TestOutput.stdout(Status::run).contains("  - " + unread) && Asserts.shell("gh pr create --fill").reason().contains(unread));
        check(at + "v2 approved, the old code: no push to the open pull request", Asserts.shell("git push origin HEAD").reason().contains(unread));
        check(at + "the reviewer reads in status that the whole change is judged again", Gates.summary(story).stream()
                .anyMatch(l -> l.startsWith("Next review: the page changed to v2 after the last review (") && l.endsWith("Review the whole change against it, not only later commits.")));
        check(at + "the same version taken again still asks for the review", w.tasks.create(story) == 0 && said.out.stream().noneMatch(l -> l.contains("page changed")) && problems(story).equals(List.of(unread)));

        check(at + "a page whose change needs no code can be reviewed on the same commit", review(task, "APPROVE") == 0 && problems(story).isEmpty());
        check(at + "a second review on that commit is a duplicate again", review(task, "APPROVE") == 1);
        check(at + "after the review of v2 the push goes", !Asserts.shell("git push origin HEAD").denied());
        check(at + "the same version taken after the review asks for nothing", w.tasks.create(story) == 0 && problems(story).isEmpty()
                && Gates.summary(story).stream().noneMatch(l -> l.startsWith("Next review")));

        // A folder of an older kit: no time in the state, and no record of a publish, or one without a version.
        Map<String, Object> state = Work.state(story);
        Json.obj(state.get("lld")).remove("changedAt");
        Work.save(story, state);
        check(at + "a state of an older kit asks for nothing", problems(story).isEmpty() && w.tasks.create(story) == 0 && problems(story).isEmpty());
        publish(story, "40.00 EUR ships free");
        Path record = Work.storyDir(story).resolve("published-lld.json");
        check(at + "v3 is seen", problems(story).size() == 1 && problems(story).get(0).contains(" is at v3, but its tasks were made from v2."));
        Files.writeString(record, "{\"id\": \"" + Json.str(Work.state(story), "lld.id") + "\"}\n");
        check(at + "a record without a version asks for nothing", problems(story).isEmpty());
        Files.delete(record);
        check(at + "no record asks for nothing", problems(story).isEmpty());
    }

    // The tasks of PROJ-3 come from its parent's page: that page's own folder keeps what was published.
    private static void parentsPage() throws IOException {
        publish("PROJ-4", "100.00 EUR ships free");
        approve("PROJ-4");
        wiki.approvedTestDesign(tracker, "PROJ-4");
        tracker.parent.put("PROJ-3", "PROJ-4");
        branch("PROJ-3");
        w.tasks.create("PROJ-3");
        Work.setCurrent("PROJ-3", "");
        publish("PROJ-4", "50.00 EUR ships free");
        check("a parent's page: its new version is seen for the child", problems("PROJ-3").size() == 1 && problems("PROJ-3").get(0).startsWith("the LLD of PROJ-3 is at v2, but"));
        publish("PROJ-3", "its own page, later");
        publish("PROJ-3", "its own page, again");
        approve("PROJ-4");
        check("a parent's page: another page is no version of it", w.tasks.create("PROJ-4") == 0 && problems("PROJ-3").size() == 1);
    }

    // With a review per task, the review of one task says nothing about another one's code against the new page.
    private static void eachTask() throws IOException {
        String story = "PROJ-6", other = "PROJ-998";
        tracker.types.put(story, "Bug");
        Ctx.cfg = Config.parse(RULES + "loops:\n  review: {each: task}\n");
        String task = started(story);
        review(task, "APPROVE");
        publish(story, "50.00 EUR ships free");
        approve(story);
        w.tasks.create(story);
        Map<String, Object> state = Work.state(story);
        Work.taskState(state, other).put("status", "started");
        Work.save(story, state);
        openPullRequest(story);
        String behind = task + ": the page changed to v2 after the last review (" + head().substring(0, 7) + "): review the current HEAD against it";
        check("a review per task: the review of another task does not cover this one", review(other, "APPROVE") == 0 && problems(story).equals(List.of(behind))
                && Asserts.shell("git push origin HEAD").reason().contains(behind));
        check("a review per task: its own review does", review(task, "APPROVE") == 0 && problems(story).isEmpty() && !Asserts.shell("git push origin HEAD").denied());
        Ctx.cfg = Config.parse(RULES);
    }

    // Saved in Confluence, not through the tool: nothing here records it, so only check-pr, which reads the page, can see it.
    private static void byHand() throws IOException {
        String story = "PROJ-5";
        tracker.types.put(story, "Bug");
        started(story);
        String id = Json.str(Work.state(story), "lld.id");
        wiki.read = p -> new sdlc.workflow.Wiki.Page(p.id(), p.title(), p.space(), p.version(), p.storage() + "<ac:inline-comment-marker/>", p.url(), p.author());
        check("a mark Confluence keeps in the same version is no new page", checked().fails().isEmpty());
        wiki.read = p -> p;
        wiki.edit(id, "<p>49.99 EUR pays</p>", "someone");
        check("edited by hand: the gates do not see it, check-pr does", problems(story).isEmpty() && checked().fails().size() == 1
                && checked().fails().get(0).startsWith("the LLD of PROJ-5 is at v2, but its tasks were made from v1."));
        wiki.read = p -> {
            throw new IllegalStateException("the wiki is\ndown");
        };
        Checks.Result down = checked();
        check("Confluence cannot be read: check-pr warns in one line and does not fail", down.fails().isEmpty()
                && down.warns().stream().anyMatch(x -> x.startsWith("the LLD of PROJ-5 could not be read, so it is not known whether it changed since its tasks were made from v1: the wiki is") && x.lines().count() == 1));
        sdlc.core.Trusted.env = name -> name.equals("CHANGE_TARGET") ? "develop" : null;
        check("in CI, where there is no story state, check-pr reads no page", checked().warns().stream().noneMatch(x -> x.contains("PROJ-5 could not be read")));
        sdlc.core.Trusted.env = name -> null;
        wiki.read = p -> p;
        Ctx.cfg = Config.parse(RULES.replace("gates:\n", "gates:\n  lld: \"off\"\n"));
        publish(story, "40.00 EUR ships free");
        check("with gates.lld off a new version refuses nothing, as at task start", problems(story).isEmpty() && checked().fails().stream().noneMatch(f -> f.contains("the LLD of")));
        Ctx.cfg = Config.parse(RULES);
    }

    // A story with its page approved, its one task started, a change committed and verified.
    private static String started(String story) throws IOException {
        publish(story, "100.00 EUR ships free");
        approve(story);
        branch(story);
        check("a page version: tasks are made and started (" + story + ")", w.tasks.create(story) == 0 && w.tasks.start(task(story)) == 0);
        write(repo, "src/main/java/com/acme/bill/Units.java", "class Units { int of" + story.replace("-", "") + "; }\n");
        commit("feat(" + task(story) + "): units");
        TestOutput.merged(Verify::run);
        return task(story);
    }

    private static String task(String story) {
        return Work.tasks(Work.state(story)).keySet().iterator().next();
    }

    private static void branch(String story) {
        git(repo, "switch", "-q", "-c", "feature/" + story + "-units", "develop");
    }

    private static void openPullRequest(String story) {
        Map<String, Object> state = Work.state(story);
        state.put("pr", new java.util.LinkedHashMap<>(Map.of("number", 7)));
        Work.save(story, state);
    }

    private static int review(String task, String verdict) throws IOException {
        Path report = Work.storyDir(Work.currentStory()).resolve("inbox/page-review-" + ++reports + ".md");
        sdlc.util.Fs.makeParent(report);
        Files.writeString(report, "Report " + reports + "\n\nVERDICT: " + verdict + "\nREVIEWED_COMMIT: " + head() + "\nFINDINGS:\n");
        return TestOutput.merged(() -> Loops.recordReview(task, report)).code();
    }

    private static void publish(String story, String rule) throws IOException {
        Path draft = repo.resolve(".sdlc/" + story + "/drafts/lld.md");
        sdlc.util.Fs.makeParent(draft);
        Files.writeString(draft, "# " + story + " - LLD - pay\n\n" + rule + "\n\n```yaml\n# sdlc-tasks\ntasks:\n  - id: T1\n    title: Units\n    scope:\n      - \"src/main/java/com/acme/bill/Units.java\"\n"
                + "    acceptance:\n      - " + rule + "\n```\n");
        w.docs.publish(story, "lld", draft);
    }

    private static void approve(String story) {
        tracker.say(story, Approvals.line(story, "lld", wiki.page(wiki.byTitle("DEV", story + " - LLD - pay").id())), "lead", false);
    }

    // The gate's problems about the page alone: these scratch stories have no test that proves their change.
    private static List<String> problems(String story) {
        return Gates.prProblems(story, null).stream().filter(p -> p.contains("the LLD of") || p.contains("the page changed")).toList();
    }

    private static Checks.Result checked() {
        Checks.Result all = Checks.prPolicy(w, null, "");
        return new Checks.Result(all.passes(), all.fails().stream().filter(f -> f.contains("the LLD of") || f.contains("the page changed")).toList(), all.warns());
    }

    private static void commit(String subject) {
        TestRepo.commit(repo, subject);
    }

    private static String head() {
        return sdlc.core.Git.head();
    }
}
