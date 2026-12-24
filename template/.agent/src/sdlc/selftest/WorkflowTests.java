package sdlc.selftest;

import static sdlc.selftest.Asserts.check;
import static sdlc.selftest.Asserts.expect;
import static sdlc.selftest.Asserts.json;
import static sdlc.selftest.Asserts.tool;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import sdlc.core.Config;
import sdlc.core.Ctx;
import sdlc.core.Markers;
import sdlc.core.Store;
import sdlc.guard.Decision;
import sdlc.guard.Gate;
import sdlc.guard.Guard;
import sdlc.guard.Repo;
import sdlc.util.Proc;
import sdlc.workflow.Approvals;
import sdlc.workflow.Wiki;
import sdlc.workflow.Workflow;

final class WorkflowTests {
    private WorkflowTests() {}

    static void run(Path tmp) throws IOException {
        Config saved = Ctx.cfg;
        String rules = "stack: java-maven\nproject:\n  team: pay\njira:\n  projectKeys: [PROJ]\nconfluence:\n  publish:\n    lld: {space: DEV}\n    testDesign: {space: QE}\n"
                + "gates:\n  approvers:\n    lld: [lead]\n  botAccounts: [bot]\n";
        Ctx.cfg = Config.parse(rules + "loops:\n  review: {each: task, min: 2}\n");
        try {
            Fakes.Tracker tracker = new Fakes.Tracker();
            Fakes.Wiki wiki = new Fakes.Wiki();
            Fakes.Recorder said = new Fakes.Recorder();
            Workflow w = new Workflow(tracker, wiki, said);
            Proc.run(tmp, "git", "switch", "-q", "-c", "feature/PROJ-7-refunds");
            Path draft = tmp.resolve(".sdlc/PROJ-7/drafts/lld.md");
            sdlc.util.Fs.makeParent(draft);
            // sdlc mindmap --out picture.png crashed: a path of one name has no parent, and Files.createDirectories(null) throws
            sdlc.util.Fs.makeParent(Path.of("picture.png"));
            Path top = Path.of("").toAbsolutePath().getRoot();
            check("paths: a path of one name has a parent, a root has an empty name, and a file has its own",
                    sdlc.util.Fs.parent(Path.of("picture.png")).equals(Path.of("").toAbsolutePath()) && sdlc.util.Fs.name(top).isEmpty()
                    && sdlc.util.Fs.name(Path.of("a").resolve("b.txt")).equals("b.txt") && sdlc.util.Fs.parent(top).equals(top));
            check("trailing slashes: preserve internal separators and the final line break",
                    java.util.List.of("", "/", "///a", "a//b///", "////\r\n", "a/\n\n", "a//\u2028", "a/\u0085", "a\\b\\").stream()
                            .allMatch(path -> sdlc.util.Fs.stripTrailingSlashes(path).equals(path.replaceAll("/+$", ""))));
            Files.writeString(draft, "# PROJ-7 - LLD - pay\n\n## Work breakdown\n\n```yaml\n# sdlc-tasks\ntasks:\n  - id: T1\n    title: Refund policy\n"
                    + "    scope: [src/main/java/com/acme/refund/**, src/test/java/com/acme/refund/**]\n    acceptance:\n      - Given day 31, then refused\n"
                    + "      - Given the policy source, then it has no node: import (TS-25)\n"
                    + "  - id: T2\n    title: Refund API\n    dependsOn: [T1]\n    scope: [src/main/java/com/acme/api/**]\n    acceptance:\n      - Given a paid order, then 201\n```\n");
            check("offline: LLD published to the wiki", w.docs.publish("PROJ-7", "lld", draft) == 0 && wiki.pages.size() == 1
                    && wiki.pages.values().iterator().next().title().equals("PROJ-7 - LLD - pay"));
            String page = wiki.pages.keySet().iterator().next();
            check("offline: publishing says where the page is", String.join("\n", said.out).contains("Published LLD v1: " + wiki.page(page).url()));
            check("offline: the tool asks for approval on the issue", tracker.comments.get("PROJ-7").get(0).body().contains(Approvals.BOT_MARK)
                    && tracker.comments.get("PROJ-7").get(0).body().contains(Markers.APPROVAL_WORD));
            check("offline: the tool's own comment is no approval", !w.approvals.check("PROJ-7", "lld").approved());
            check("offline: tasks refused before approval", w.tasks.create("PROJ-7") == 1 && tracker.created.isEmpty());
            check("offline: the refusal says what is missing", String.join("\n", said.err).contains("is NOT approved"));
            check("offline: with gates.testDesign required the refusal names the test design and the LLD",
                    String.join("\n", said.err).contains("Test design of PROJ-7 is NOT approved") && String.join("\n", said.err).contains("LLD of PROJ-7 is NOT approved"));
            Config required = Ctx.cfg;
            for (String mode : java.util.List.of("optional", "off")) {
                Ctx.cfg = Config.parse(rules + "  testDesign: " + mode + "\n");
                said.err.clear();
                check("offline: with gates.testDesign " + mode + " tasks create does not ask for the test design", w.tasks.create("PROJ-7") == 1 && tracker.created.isEmpty()
                        && !String.join("\n", said.err).contains("Test design") && String.join("\n", said.err).contains("LLD of PROJ-7 is NOT approved"));
            }
            Ctx.cfg = required;
            // An approval covers one version of a page, so the tool makes no version nobody needs, and says what changed since the approved one.
            check("republish: the same draft again makes no new version and no new comment", w.docs.publish("PROJ-7", "lld", draft) == 0
                    && wiki.page(page).version() == 1 && tracker.comments.get("PROJ-7").size() == 1 && String.join("\n", said.out).contains("LLD v1 is unchanged"));
            Path again = tmp.resolve(".sdlc/PROJ-9/drafts/lld.md");
            sdlc.util.Fs.makeParent(again);
            Files.writeString(again, Files.readString(draft).replace("PROJ-7", "PROJ-9"));
            w.docs.publish("PROJ-9", "lld", again);
            String nine = wiki.byTitle("DEV", "PROJ-9 - LLD - pay").id();
            tracker.say("PROJ-9", Approvals.line("PROJ-9", "lld", wiki.page(nine)), "dev", false);
            Files.writeString(again, Files.readString(again).replace("day 31", "day 32"));
            w.docs.publish("PROJ-9", "lld", again);
            java.util.List<sdlc.workflow.IssueTracker.Comment> asked = tracker.comments.get("PROJ-9");
            check("republish: a changed draft makes a new version", wiki.page(nine).version() == 2 && wiki.page(nine).storage().contains("day 32"));
            check("republish: a line from someone who is no approver names no approved version", !asked.get(asked.size() - 1).body().contains("approved v"));
            tracker.say("PROJ-9", Approvals.line("PROJ-9", "lld", wiki.page(nine)), "lead", false);
            Files.writeString(again, Files.readString(again).replace("day 32", "day 33"));
            w.docs.publish("PROJ-9", "lld", again);
            asked = tracker.comments.get("PROJ-9");
            check("republish: the request names the approved version and links the wiki's own comparison with it",
                    asked.get(asked.size() - 1).body().contains("A comment by lead approved v2") && asked.get(asked.size() - 1).body().contains("https://wiki.test/" + nine + "?compare=2..3")
                    && String.join("\n", said.out).contains("A comment by lead approved v2"));
            check("republish: the approval of the version before does not cover the new one", !w.approvals.check("PROJ-9", "lld").approved());
            wiki.edit(nine, "<p>edited in the wiki</p>", "dev");
            check("republish: after an edit in the wiki the same draft is published again", w.docs.publish("PROJ-9", "lld", again) == 0
                    && wiki.page(nine).version() == 5 && !wiki.page(nine).storage().contains("edited in the wiki"));
            Files.write(again.resolveSibling("flow.png"), new byte[] {1, 2, 3});
            Files.writeString(again, Files.readString(again) + "\n![flow](flow.png)\n");
            wiki.attachFails = true;
            w.docs.publish("PROJ-9", "lld", again);
            wiki.attachFails = false;
            check("republish: after a picture could not be uploaded, the same draft is published again as a new version, never onto the version before",
                    wiki.page(nine).version() == 6 && w.docs.publish("PROJ-9", "lld", again) == 0 && wiki.page(nine).version() == 7 && wiki.attachments == 1);
            int outBefore = said.out.size();
            check("republish: once the picture is uploaded the draft counts as unchanged, and the approval line is printed again", w.docs.publish("PROJ-9", "lld", again) == 0
                    && wiki.page(nine).version() == 7 && wiki.attachments == 1
                    && String.join("\n", said.out.subList(outBefore, said.out.size())).contains(Approvals.line("PROJ-9", "lld", wiki.page(nine))));
            Config gated = Ctx.cfg;
            Ctx.cfg = Config.parse(rules + "  lld: off\n");
            try {
                Fakes.Tracker down = new Fakes.Tracker();
                down.down = true;
                Files.writeString(again, Files.readString(again).replace("day 33", "day 34"));
                check("republish: with the gate off, publishing reads no comment from the tracker",
                        new Workflow(down, wiki, said).docs.publish("PROJ-9", "lld", again) == 0 && wiki.page(nine).version() == 8);
            } finally {
                Ctx.cfg = gated;
            }
            // Who the request names as the earlier approver: never the account that saved the page, and nothing is published twice when asking failed.
            Ctx.cfg = Config.parse("stack: java-maven\nproject:\n  team: pay\njira:\n  projectKeys: [PROJ]\nconfluence:\n  publish:\n    lld: {space: DEV}\n    testDesign: {space: QE}\n");
            try {
                tracker.say("PROJ-9", Markers.APPROVAL_WORD + " PROJ-9 lld " + nine + "v8 0123456789ab", "bot", false);
                Files.writeString(again, Files.readString(again).replace("day 34", "day 35"));
                w.docs.publish("PROJ-9", "lld", again);
                asked = tracker.comments.get("PROJ-9");
                check("republish: a line posted by the account that saved the page is not named as an approval", wiki.page(nine).version() == 9
                        && !asked.get(asked.size() - 1).body().contains("approved v8") && asked.get(asked.size() - 1).body().contains("A comment by lead approved v2"));
                tracker.down = true;
                Files.writeString(again, Files.readString(again).replace("day 35", "day 36"));
                boolean failed = false;
                try {
                    w.docs.publish("PROJ-9", "lld", again);
                } catch (IllegalStateException e) {
                    failed = true;
                }
                tracker.down = false;
                int comments = tracker.comments.get("PROJ-9").size();
                check("republish: when asking the approver failed, the same draft is not taken as unchanged: the next publish asks", failed
                        && w.docs.publish("PROJ-9", "lld", again) == 0 && tracker.comments.get("PROJ-9").size() == comments + 1);
            } finally {
                Ctx.cfg = gated;
            }
            String line = Approvals.line("PROJ-7", "lld", wiki.page(page));
            tracker.say("PROJ-7", line, "dev", false);
            check("offline: a non-approver does not count", String.join(" ", w.approvals.check("PROJ-7", "lld").reasons()).contains("not in gates.approvers"));
            tracker.say("PROJ-7", line, "lead", true);
            check("offline: an edited comment does not count", String.join(" ", w.approvals.check("PROJ-7", "lld").reasons()).contains("edited"));
            tracker.say("PROJ-7", "{noformat}" + line + "{noformat}", "lead", false);
            check("offline: the tech lead's approval counts", w.approvals.check("PROJ-7", "lld").approved());
            wiki.indexing = true;
            check("offline: pull includes the published LLD before it appears in search", w.docs.pull("PROJ-7") == 0
                    && Files.readString(tmp.resolve(".sdlc/PROJ-7/sources/index.md")).contains("lld-" + page + ".md"));
            wiki.indexing = false;
            wiki.read = p -> new Wiki.Page(p.id(), p.title(), "OTHER", p.version(), p.storage(), p.url(), p.author());
            check("offline: moving a page out of its configured space between lookup and read invalidates approval",
                    !w.approvals.check("PROJ-7", "lld").approved());
            wiki.read = p -> p;
            wiki.edit(page, "<p>late edit</p>", "lead");
            check("offline: an edit voids the approval", !w.approvals.check("PROJ-7", "lld").approved());
            tracker.say("PROJ-7", Approvals.line("PROJ-7", "lld", wiki.page(page)), "lead", false);
            check("offline: four eyes, the editor cannot approve", String.join(" ", w.approvals.check("PROJ-7", "lld").reasons()).contains("cannot approve"));
            wiki.edit(page, "<p>edit by someone else</p>", "dev");
            tracker.say("PROJ-7", Approvals.line("PROJ-7", "lld", wiki.page(page)), "lead", false);
            check("offline: approval of someone else's version counts", w.approvals.check("PROJ-7", "lld").approved());
            Wiki.Page testDesign = wiki.publish("QE", "", "PROJ-7 - Test scenarios", sdlc.util.Markdown.toStorage(
                    "### TS-01 Internal\n\n- Level: unit\n\n### TS-02 Response\n\n- Level: API\n").storage());
            said.err.clear();
            check("offline: with an approved LLD, tasks refused while the test design is not approved, with the line its approver posts",
                    w.tasks.create("PROJ-7") == 1 && tracker.created.isEmpty() && String.join("\n", said.err).contains("Test design of PROJ-7 is NOT approved")
                    && String.join("\n", said.err).contains(Approvals.line("PROJ-7", "testDesign", testDesign)));
            tracker.say("PROJ-7", Approvals.line("PROJ-7", "testDesign", testDesign), "qe", false);
            // The wiki can change between checking an approval and consuming the document.
            var reads = new java.util.HashMap<String, Integer>();
            wiki.read = p -> reads.merge(p.id(), 1, Integer::sum) == 1 ? p
                    : new Wiki.Page(p.id(), p.title(), p.space(), p.version() + 1, p.storage().replace("Refund policy", "Unapproved").replace("API", "unit"), p.url(), "dev");
            check("offline: sub-tasks created from the approved LLD", w.tasks.create("PROJ-7") == 0 && tracker.created.size() == 2
                    && tracker.created.get(0).summary().equals("[T1] Refund policy"));
            check("offline: tasks and QA use the same snapshots as their approvals", reads.get(page) == 1 && reads.get(testDesign.id()) == 1
                    && java.util.List.of("TS-02").equals(sdlc.core.Work.state("PROJ-7").get("qaScenarios")));
            reads.clear();
            check("offline: docs pull labels the exact page it saved without a second lookup", w.docs.pull("PROJ-7") == 0
                    && reads.get(testDesign.id()) == 1 && reads.get(page) == 1
                    && Files.readString(tmp.resolve(".sdlc/PROJ-7/sources/index.md")).contains("APPROVED by qe"));
            wiki.read = p -> p;
            check("offline: creating tasks again adds nothing", w.tasks.create("PROJ-7") == 0 && tracker.created.size() == 2);
            String t1 = tracker.created.get(0).key(), t2 = tracker.created.get(1).key();
            check("offline: a task waits for the one it depends on", w.tasks.start(t2) == 1);
            var pending = sdlc.core.Work.state("PROJ-7");
            var ordered = sdlc.core.Work.state("PROJ-7");
            var second = sdlc.core.Work.taskState(ordered, t2);
            sdlc.core.Work.taskState(ordered, "PROJ-901").put("id", "T3");
            second.put("dependsOn", java.util.List.of("T3", "T1"));
            sdlc.core.Work.save("PROJ-7", ordered);
            said.err.clear();
            check("offline: the first unmet dependency follows the plan, even if stored last",
                    w.tasks.start(t2) == 1 && said.err.get(0).contains("depends on T3 (PROJ-901)"));
            sdlc.core.Work.taskState(ordered, "PROJ-901").put("status", "approved");
            sdlc.core.Work.save("PROJ-7", ordered);
            said.err.clear();
            check("offline: a later dependency can still block a task when stored first",
                    w.tasks.start(t2) == 1 && said.err.get(0).contains("depends on T1 (" + t1 + ")"));
            sdlc.core.Work.save("PROJ-7", pending);
            check("offline: task start moves the task and the story", w.tasks.start(t1) == 0
                    && "In Progress".equals(tracker.status.get(t1)) && "In Progress".equals(tracker.status.get("PROJ-7")));
            check("offline: task start prints an acceptance line with a colon in its text as written (T12)",
                    said.out.contains("Acceptance criteria:\n  - Given day 31, then refused\n  - Given the policy source, then it has no node: import (TS-25)")
                    && tracker.descriptions.get(t1).contains("* Given the policy source, then it has no node: import (TS-25)\n"));
            expect("offline: edit inside the started task's scope", tool("create_file", "{\"filePath\":\"" + json(tmp) + "/src/main/java/com/acme/refund/Policy.java\"}"), Decision.Kind.ALLOW);
            expect("offline: edit in the other task's scope", tool("create_file", "{\"filePath\":\"" + json(tmp) + "/src/main/java/com/acme/api/Api.java\"}"), Decision.Kind.DENY);
            // T15: starting the next task while an earlier one has fewer review rounds than loops.review.min warns (no refusal; the PR gate refuses later)
            check("offline: task start of the first task warns of no earlier task", said.out.stream().noneMatch(l -> l.contains("review round")));
            java.util.Map<String, Object> state = sdlc.core.Work.state("PROJ-7");
            java.util.Map<String, Object> first = sdlc.core.Work.taskState(state, t1);
            first.put("status", "approved");
            sdlc.core.Work.list(first, "reviews").add(Store.map("round", 1, "verdict", "APPROVE", "commit", "abc1234"));
            sdlc.core.Work.save("PROJ-7", state);
            said.out.clear();
            check("offline: task start of the next task while an earlier one has too few review rounds starts it, with a warning",
                    w.tasks.start(t2) == 0 && said.out.stream().filter(l -> l.contains("WARNING") && l.contains(t1 + " [T1] has 1 of 2 review rounds")).count() == 1);
            state = sdlc.core.Work.state("PROJ-7");
            sdlc.core.Work.list(sdlc.core.Work.taskState(state, t1), "reviews").add(Store.map("round", 2, "verdict", "APPROVE", "commit", "abc1235"));
            sdlc.core.Work.save("PROJ-7", state);
            said.out.clear();
            check("offline: no warning once the earlier task has its review rounds", w.tasks.start(t2) == 0 && said.out.stream().noneMatch(l -> l.contains("review round")));
            // loops.review.each: story (the default): the review comes once, after the story's last task, so a started dependency is enough
            Config taskMode = Ctx.cfg;
            Ctx.cfg = Config.parse(rules);
            state = sdlc.core.Work.state("PROJ-7");
            first = sdlc.core.Work.taskState(state, t1);
            first.put("status", "started");
            sdlc.core.Work.list(first, "reviews").clear();
            sdlc.core.Work.save("PROJ-7", state);
            said.out.clear();
            check("offline: in story mode a task starts once the task it depends on is started, and task start says the review is once for the whole story",
                    w.tasks.start(t2) == 0 && said.out.contains("Review: once for the whole story, after its last task (loops.review.each: story).")
                    && said.out.stream().noneMatch(l -> l.contains("WARNING")));
            var rounds = sdlc.core.Work.list(first, "reviews");
            rounds.add(Store.map("round", 1, "verdict", "CHANGES_REQUESTED", "blocking", 2));
            rounds.add(Store.map("round", 2, "verdict", "CHANGES_REQUESTED", "blocking", 1));
            sdlc.core.Work.save("PROJ-7", state);
            check("offline: task start of a task whose review loop makes progress", w.tasks.start(t1) == 0);
            sdlc.util.Json.obj(rounds.get(1)).put("blocking", 2);
            sdlc.core.Work.save("PROJ-7", state);
            said.err.clear();
            check("offline: task start of a task whose review loop stopped is refused and says to hand over", w.tasks.start(t1) == 1
                    && said.err.get(0).contains("REFUSED: " + t1 + " cannot go on") && said.err.get(0).contains("does not fall") && said.err.get(0).contains("Hand over to the human"));
            rounds.clear();
            sdlc.core.Work.save("PROJ-7", state);
            Ctx.cfg = taskMode;
            said.err.clear();
            check("offline: in task mode the same task waits until the task it depends on is approved", w.tasks.start(t2) == 1
                    && String.join("\n", said.err).contains("which is not approved yet"));
            wiki.edit(page, "<p>changed after the tasks were created</p>", "dev");
            check("offline: task start refused once the LLD changed", w.tasks.start(t1) == 1);
            Store.write(Ctx.work("current.json"), Store.map());

            // T17: docs pull copies the test design for the agents without the text of the scenarios QE holds out
            sdlc.workflow.Wiki.Page td = wiki.publish("QE", "", "PROJ-7 - Test scenarios", sdlc.util.Markdown.toStorage("# PROJ-7 refunds\n\n## Refunds\n\n"
                    + "### TS-01 Refund on day 30\n\n- Hold-out: yes\n- Level: e2e\n- Given an order paid 30 days ago\n- Then the refund is 201\n\n"
                    + "### TS-02 Refund on day 31 is refused\n\n- Hold-out: no\n- Level: unit\n- Given an order paid 31 days ago\n- Then 422\n").storage());
            check("offline: docs pull copies the test design", w.docs.pull("PROJ-7") == 0 && Files.exists(tmp.resolve(".sdlc/PROJ-7/sources/testDesign-" + td.id() + ".md")));
            wiki.indexing = true;
            Store.write(tmp.resolve(".sdlc/PROJ-7/published-testDesign.json"), Store.map("id", td.id()));
            check("offline: the published test design also goes through the hold-out filter while search catches up",
                    w.docs.pull("PROJ-7") == 0 && Files.readString(tmp.resolve(".sdlc/PROJ-7/sources/index.md")).contains("testDesign-" + td.id() + ".md"));
            wiki.indexing = false;
            String copy = Files.readString(tmp.resolve(".sdlc/PROJ-7/sources/testDesign-" + td.id() + ".md"));
            check("offline: the copy keeps a hold-out scenario's id and title, not its text (T17)", copy.contains("### TS-01 Refund on day 30\n\n- Hold-out: text kept from the implementer")
                    && !copy.contains("30 days ago") && copy.contains("### TS-02 Refund on day 31 is refused") && copy.contains("Given an order paid 31 days ago"));
            check("offline: docs pull says in its index that the hidden scenarios have no job to run them",
                    Files.readString(tmp.resolve(".sdlc/PROJ-7/sources/index.md")).contains("NOTE: 1 hold-out scenario(s) of PROJ-7 - Test scenarios are hidden here"));
            String got = sdlc.workflow.Docs.shown(wiki.page(td.id()), false);
            check("offline: confluence get prints a hold-out scenario's id and title, not its text", got.contains("### TS-01 Refund on day 30\n\n- Hold-out: text kept from the implementer")
                    && !got.contains("30 days ago") && got.contains("Given an order paid 31 days ago"));
            boolean raw = false;
            try {
                sdlc.workflow.Docs.shown(wiki.page(td.id()), true);
            } catch (sdlc.core.UsageException e) {
                raw = e.getMessage().contains("hold-out");
            }
            check("offline: confluence get --storage is refused for a page with hold-out scenarios, and works for any other page",
                    raw && sdlc.workflow.Docs.shown(wiki.page(page), true).contains("changed after the tasks were created"));
            Path heldDraft = tmp.resolve("held-design.md");
            Files.writeString(heldDraft, "# PROJ-7 refunds\n\n## Refunds\n\n### TS-01 Refund on day 30\n\n- Hold-out: yes\n- Given an order paid 30 days ago\n- Then 201\n");
            int versionBefore = wiki.page(td.id()).version();
            boolean refusedHeld = false;
            try {
                w.docs.publish("PROJ-7", "testDesign", heldDraft);
            } catch (sdlc.core.UsageException e) {
                refusedHeld = e.getMessage().contains("1 scenario(s) are marked") && e.getMessage().contains("holdout.jenkinsJob");
            }
            check("offline: a test design with hold-out scenarios is not published while no job of QE runs them", refusedHeld && wiki.page(td.id()).version() == versionBefore);
            Path lettered = tmp.resolve("lettered-design.md");
            Files.writeString(lettered, "# PROJ-7 refunds\n\n## Refunds\n\n### TS-01 Refund on day 30\n\n- Then 201\n\n### TS-08b Refund on day 30 at midnight\n\n- Then 201\n\n### TS-8.1 x\n\n- Then 422\n");
            String idsRefused = "";
            try {
                w.docs.publish("PROJ-7", "testDesign", lettered);
            } catch (sdlc.core.UsageException e) {
                idsRefused = e.getMessage();
            }
            check("offline: a test design with a scenario id the trace cannot read is not published, and the refusal names the ids",
                    idsRefused.contains("TS-08b, TS-8.1") && idsRefused.contains("next free number") && wiki.page(td.id()).version() == versionBefore);
            // The hold-out readers see no scenario under "### TS-08b", so its "Hold-out: yes" would reach the implementer's copy unhidden
            Path heldLettered = tmp.resolve("held-lettered-design.md");
            String heldLetteredText = "# PROJ-7 refunds\n\n## Refunds\n\n### TS-08b Refund at midnight\n\n- Hold-out: yes\n- Given an order paid at 23:59\n- Then 201\n";
            Files.writeString(heldLettered, heldLetteredText);
            String heldIdRefused = "";
            try {
                w.docs.publish("PROJ-7", "testDesign", heldLettered);
            } catch (sdlc.core.UsageException e) {
                heldIdRefused = e.getMessage();
            }
            check("offline: a hold-out scenario under a lettered id, which the hold-out readers do not see, is refused for its id",
                    sdlc.workflow.Holdout.count(heldLetteredText) == 0 && heldIdRefused.contains("TS-08b") && heldIdRefused.contains("next free number")
                            && wiki.page(td.id()).version() == versionBefore);
            Path notedLld = tmp.resolve("noted-lld.md");
            Files.writeString(notedLld, "# PROJ-8 - LLD - pay\n\n```yaml\n# sdlc-tasks\ntasks:\n  - id: T1\n    title: Tariff\n    scope:\n      - src/main/java/com/acme/tariff/Tariff.java (new file)\n"
                    + "    acceptance:\n      - Given a stay, then a fee\n```\n");
            int pagesBefore = wiki.pages.size();
            String scopeRefused = "";
            try {
                w.docs.publish("PROJ-8", "lld", notedLld);
            } catch (sdlc.core.UsageException e) {
                scopeRefused = e.getMessage();
            }
            check("offline: an LLD with a note behind a scope path is not published", scopeRefused.contains("T1: scope 'src/main/java/com/acme/tariff/Tariff.java (new file)'")
                    && wiki.pages.size() == pagesBefore);

            Repo onMain = new Repo() {
                public String branch() { return "main"; }
                public boolean inHead(String rel) { return !rel.matches("(new\\.py|new/.*|http\\.server|venv|pytest|[0-9]+|.*:.*)"); }
                public boolean changedSinceHead(String rel) { return false; }
                public String alias(String name) { return name.equals("pf") ? "push --force" : ""; }
            };
            Gate closed = new Gate() {
                public Decision push() { return Decision.deny("closed"); }
                public Decision openPullRequest() { return Decision.deny("closed"); }
                public Decision anotherFixRound() { return Decision.allow(); }
                public Decision recordReview() { return Decision.allow(); }
            };
            Guard guard = new Guard(tmp, Ctx.cfg, null, onMain, () -> null, closed);
            check("fake repo: commit on a protected branch", guard.shell.check("git commit -m 'feat(PROJ-7): x'").denied());
            check("fake repo: alias expands to a force push", guard.shell.check("git pf origin x").denied());
            check("fake repo: committed script runs, new script asks", guard.shell.check("python3 tools/gen.py").kind() == Decision.Kind.ALLOW
                    && guard.shell.check("python3 new.py").kind() == Decision.Kind.ASK);
            String repoPath = tmp.toString().replace('\\', '/').replaceFirst("^/", "");
            check("a file: address is the path node reads, with the drive only on Windows", sdlc.guard.ShellRules.fileAddress("file:///C:/x/a.mjs", true).equals("C:/x/a.mjs") && sdlc.guard.ShellRules.fileAddress("file:///C:/x/a.mjs", false).equals("/C:/x/a.mjs")
                    && sdlc.guard.ShellRules.fileAddress("file:x/a.mjs", true).equals("/x/a.mjs") && sdlc.guard.ShellRules.fileAddress("tsx", true).equals("tsx"));
            for (String hidden : List.of("java new/A.java", "java -cp lib new/A.java", "java -classpath lib/a.jar new/A.java", "java --class-path lib new/A.java", "java --class-path=lib new/A.java",
                    "java -p mods new/A.java", "java --module-path mods -cp lib new/A.java", "java --add-modules java.sql new/A.java", "java --add-opens java.base/java.lang=ALL-UNNAMED new/A.java",
                    "java --add-exports a/b=c new/A.java", "java --limit-modules java.base new/A.java", "java --enable-native-access ALL-UNNAMED new/A.java", "java --source 21 new/A.java",
                    "java --source 21 new/a", "java --source=21 new/a", "java -cp lib -jar new/a.jar", "java -cp lib @new/args", "java --add-opens a/b=c @new/args", "java new/A.java -m", "java -cp tools/B.java new/A.java",
                    "env java -cp lib new/A.java", "sh -c 'java -cp lib new/A.java'", "python3 new.py -m x", "python3 -W tools/gen.py new.py", "python3 -X dev new.py", "node new/a.js -m",
                    "node --env-file tools/plain.txt new/a.js", "node -C tools new/a.js", "node --test-reporter tools/r.js new/a.js", "node --import=./new/a.mjs tools/b.js", "node --env-file new/plain.txt tools/b.js",
                    "node --test-reporter ./new/r.js tools/b.js", "node --env-file-if-exists new/plain.txt tools/b.js", "node --watch-path tools new/a.js", "node --title tools new/a.js",
                    "node --import file:///x/new/a.mjs tools/b.js", "node --import=data:text/javascript,1 tools/b.js", "node --test --test-global-setup=new/a.mjs tools/b.js", "node --openssl-config=new/o.cnf tools/b.js", "node --experimental-package-map=new/m.json tools/b.js",
                    "node --import file:x/new/a.mjs tools/b.js", "node --import 'file:\\x/new/a.mjs' tools/b.js", "node --cpu-prof-dir tools/b.js new/a.js", "nodejs -C tools new/a.js", "node --experimental-config-file=new/c.json tools/b.js",
                    "node --env-file-if-exists=new/plain.txt tools/b.js", "node --test-concurrency tools/b.js new/a.js", "node --test-timeout tools/b.js new/a.js", "node --report-directory tools new/a.js",
                    "node --trace-event-categories tools/b.js new/a.js", "node --test_skip_pattern tools/b.js new/a.js", "node --icu-data-dir tools new/a.js", "node --openssl-config new/o.cnf tools/b.js",
                    "node --test_global_setup=./new/a.mjs tools/b.js", "node --experimental_loader=./new/a.mjs tools/b.js", "node --import FILE:///x/new/a.mjs tools/b.js", "node --import file://localhost/x/new/a.mjs tools/b.js",
                    "node --import DATA:text/javascript,1 tools/b.js", "node --import ' data:text/javascript,1' tools/b.js", "python3 -RW tools/gen.py new.py", "python3 -tW tools/gen.py new.py",
                    "node --disable-warning tools/b.js new/a.js", "node --redirect-warnings tools/w new/a.js", "node --diagnostic-dir tools new/a.js", "node --report-dir tools new/a.js", "node --tls-keylog tools/k new/a.js",
                    "python3 -uW tools/gen.py new.py", "python3 -BX dev new.py", "node --require=./new/a.js tools/b.js",
                    "node --experimental-loader ./new/a.mjs tools/b.js")) {
                check("fake repo: the value of an option does not hide the new script behind it: " + hidden, guard.shell.check(hidden).kind() == Decision.Kind.ASK);
            }
            for (String plain : List.of("java tools/A.java new/a.txt", "java -cp lib tools/A.java new/a.txt", "java -cp target/classes com.acme.Main new/A.java", "java -p mods -m a/com.acme.Main new/A.java",
                    "java --module-path mods --module a new/A.java", "java -cp lib -jar tools/a.jar new/A.java", "java --source 21 tools/A.java", "java -Xmx1g -version", "python3 -m pytest new/test_a.py -m slow",
                    "python3 tools/gen.py -m x", "python3 -W ignore tools/gen.py new.py", "python3 -X dev -m pytest", "node --env-file tools/plain.txt tools/b.js new/a.txt", "node --require ts-node/register tools/b.js",
                    "node --require=ts-node/register tools/b.js", "node --import=tsx tools/b.js", "node --test-reporter spec tools/b.js", "python3 -um http.server", "python3 -Bm pytest", "node --test-shard 1/2 --test-reporter-destination 1 tools/b.js", "python3 -Im venv new", "python3 -uW ignore tools/gen.py", "node --test-concurrency 4 tools/b.js",
                    "node --import file:///" + repoPath + "/tools/r.mjs tools/b.js")) {
                Decision d = guard.shell.check(plain);
                check("fake repo: a committed program runs with its options: " + plain + (d.kind() == Decision.Kind.ALLOW ? "" : ": " + d.reason()), d.kind() == Decision.Kind.ALLOW);
            }
        } finally {
            Ctx.cfg = saved;
        }
    }
}
