package sdlc.selftest;

import static sdlc.selftest.Asserts.check;
import static sdlc.selftest.Asserts.throwsUsage;

import java.util.List;
import java.util.Map;

import sdlc.cli.AgentTools;
import sdlc.cli.HookFormat;
import sdlc.core.Ctx;
import sdlc.guard.FileRules;
import sdlc.guard.Guard;
import sdlc.util.Json;
import sdlc.util.Markdown;
import sdlc.util.ShellWords;
import sdlc.workflow.Approvals;
import sdlc.workflow.Checks;
import sdlc.workflow.Ci;
import sdlc.workflow.Gates;
import sdlc.workflow.Loops;
import sdlc.workflow.MindMap;
import sdlc.workflow.Tasks;

final class TextTests {
    private TextTests() {}

    static void run() {
        String md = "# Title\n\nSome **bold** and `src/main/**` and `src/test/**`.\n\n- [x] done\n- item\n  - nested *em*\n- back\n\n1. one\n2. two\n\n| A | B |\n|---|---|\n| 1 | x \\| y |\n\n```java\nint a = 1; // ]]>\n```\n\n![Mind map](mindmap.png)\n";
        Markdown.Converted c = Markdown.toStorage(md);
        String h = c.storage();
        check("md heading", h.contains("<h1>Title</h1>"));
        check("md code spans untouched", h.contains("<code>src/main/**</code> and <code>src/test/**</code>"));
        check("md nested list", h.contains("<li>item<ul><li>nested <em>em</em></li></ul></li><li>back</li></ul>"));
        check("md checkbox", h.contains("<li>&#9745; done"));
        check("md ordered", h.contains("<ol><li>one</li><li>two</li></ol>"));
        check("md table", h.contains("<th>A</th>") && h.contains("<td>x | y</td>"));
        check("md code macro", h.contains("ac:name=\"code\"") && h.contains("]]]]><![CDATA[>"));
        check("md image attachment", h.contains("ri:filename=\"mindmap.png\"") && c.images().equals(List.of("mindmap.png")));
        String back = Markdown.toMarkdown(h);
        check("storage back to md", back.contains("# Title") && back.contains("- item") && back.contains("```java") && back.contains("int a = 1; // ]]>"));
        String spans = "`$2\\a *literal*` / ".repeat(12) + "`end`";
        check("markdown: numbered spans keep their own text", Markdown.toStorage(spans).storage().equals(
                "<p>" + "<code>$2\\a *literal*</code> / ".repeat(12) + "<code>end</code></p>"));
        String blocks = "```java\n$2\\a\n```\n\n".repeat(12) + "end\n";
        check("markdown: blocks restore literal dollar signs and backslashes", Markdown.toMarkdown(Markdown.toStorage(blocks).storage()).equals(blocks));
        check("markdown: a list ends before a table and a new paragraph", Markdown.toStorage("- text\n  more\n|cell|\na\nb").storage().equals(
                "<ul><li>text more</li></ul><table><tbody><tr><td>cell</td></tr></tbody></table><p>a b</p>"));
        check("markdown: switching list kinds closes only the finished levels", Markdown.toStorage("- a\n  - b\n  1. c\n- d\nend").storage().equals(
                "<ul><li>a<ul><li>b</li></ul><ol><li>c</li></ol></li><li>d</li></ul><p>end</p>"));
        String hints = "note <!-- a --> `<!-- b -->` <!-- c --> ";
        check("markdown: an unclosed span before another hint keeps the whole line", Markdown.withoutComments(hints + "` <!-- d -->").equals(hints + "` <!-- d -->")
                && Markdown.withoutComments(hints + "`\r\n").equals("note  `<!-- b -->`  `\r\n"));
        check("markdown: preserve internal blanks and strip spaces only at line ends", Markdown.toMarkdown("<p>A \t B \t\nC</p>").equals("A \t B\nC\n"));
        String decision = "<ac:adf-node type=\"decision-item\"><ac:adf-attribute key=\"state\">OPEN</ac:adf-attribute>"
                + "<ac:adf-attribute key=\"state\">DONE</ac:adf-attribute><ac:adf-content>Yes</ac:adf-content></ac:adf-node>";
        check("markdown: the last decision state wins", Markdown.toMarkdown(decision).equals("- Decision (done): Yes\n"));
        check("sonar path with colon key", Ci.componentPath("com.acme:payments:src/A.java", "com.acme:payments").equals("src/A.java")
                && Ci.componentPath("other:src/B.java", "com.acme:payments").equals("src/B.java"));
        check("approval line in code block", Approvals.plain("{noformat}SDLC-APPROVED A-1 lld 1v2 abc{noformat}").equals("SDLC-APPROVED A-1 lld 1v2 abc")
                && Approvals.plain("{code:java}SDLC-APPROVED A-1 lld 1v2 abc{code}").equals("SDLC-APPROVED A-1 lld 1v2 abc") && Approvals.plain("  `SDLC-APPROVED A-1 lld 1v2 abc`").equals("SDLC-APPROVED A-1 lld 1v2 abc"));
        check("sonar measure shapes", Ci.measureValue(Json.parse("{\"periods\":[{\"index\":1,\"value\":\"42.1\"}]}")).equals("42.1")
                && Ci.measureValue(Json.parse("{\"period\":{\"value\":\"7\"}}")).equals("7") && Ci.measureValue(Json.parse("{\"value\":\"3\"}")).equals("3"));
        check("ci picks the error line", Ci.firstError(List.of("07:13 INFO  ------------- Check Quality Gate status", "07:13 ERROR QUALITY GATE STATUS: FAILED")).contains("ERROR QUALITY"));
        check("claude tool mapping", AgentTools.claudeTools(List.of("read", "edit", "execute")).equals(List.of("Read", "Grep", "Glob", "Edit", "Write", "MultiEdit", "Bash"))
                && AgentTools.claudeTools(List.of("read", "atlassian/*")) == null);
        check("agent front matter", AgentTools.fields(AgentTools.frontMatter("---\nname: x\ndescription: 'a: b'\ntools: ['read', 'edit']\n---\nbody\n")[0]).get("tools").equals("['read', 'edit']")
                && AgentTools.listValue("['read', 'edit']").equals(List.of("read", "edit")) && AgentTools.unquote("'a: b'").equals("a: b"));
        check("strict context shape", Json.write(HookFormat.of("codex").context("SessionStart", "x")).equals("{\"hookSpecificOutput\":{\"hookEventName\":\"SessionStart\",\"additionalContext\":\"x\"}}"));
        check("copilot context shape", Json.write(HookFormat.of("copilot").context("SessionStart", "x"))
                .equals("{\"additionalContext\":\"x\",\"hookSpecificOutput\":{\"hookEventName\":\"SessionStart\",\"additionalContext\":\"x\"}}"));
        check("strict and copilot deny shape", Json.write(HookFormat.STRICT.permission("deny", "r")).equals("{\"hookSpecificOutput\":{\"hookEventName\":\"PreToolUse\",\"permissionDecision\":\"deny\",\"permissionDecisionReason\":\"r\"}}")
                && Json.write(HookFormat.COPILOT.permission("ask", "r")).startsWith("{\"permissionDecision\":\"ask\",\"permissionDecisionReason\":\"r\",\"hookSpecificOutput\":{"));
        check("strict and copilot stop shape", Json.write(HookFormat.STRICT.block("r")).equals("{\"decision\":\"block\",\"reason\":\"r\"}") && Json.write(HookFormat.of("codex").block("r")).equals("{\"decision\":\"block\",\"reason\":\"r\"}")
                && Json.write(HookFormat.COPILOT.block("r")).contains("\"hookSpecificOutput\":{\"hookEventName\":\"Stop\""));
        Guard one = Gates.guard(null), two = Gates.guard(null);
        one.shell.check("cd src && ls");
        check("guards share no state", one.folders.cd() == null && two.folders.bases().equals(List.of(Ctx.root))
                && one.shell.check("cd .agent").denied() && !two.shell.check("ls").denied());
        check("argv join quotes", ShellWords.join(List.of("bash", "-lc", "git push --force")).equals("bash -lc 'git push --force'"));
        check("ext of dot folder file", Checks.ext(".agent/bin/sdlc").isEmpty() && Checks.ext("src/A.java").equals("java") && Checks.ext(".gitignore").isEmpty());
        String lld = "# LLD\n\n## Work breakdown\n\n```yaml\n# sdlc-tasks\ntasks:\n  - id: T1\n    title: Add refund endpoint\n    scope: [src/main/java/com/acme/refund/**, src/test/java/com/acme/refund/**]\n    scenarios: [TS-01]\n    acceptance:\n      - Given a paid order, when POST /refunds, then 201\n```\n";
        List<Map<String, Object>> tasks = Tasks.parse(lld);
        check("tasks block", tasks.size() == 1 && "T1".equals(tasks.get(0).get("id")));
        check("tasks from storage", Tasks.parseStorage(Markdown.toStorage(lld).storage()).size() == 1);
        // T12: an acceptance line with ': ' in its text is a one-key map in YAML; it is text as written, never {key=value}
        List<Map<String, Object>> colon = Tasks.fromYaml("# sdlc-tasks\ntasks:\n  - id: T1\n    title: x\n    scope: [src/main/java/a/**]\n    acceptance:\n"
                + "      - Given the rules source, then it has no node: import and no process use (TS-25)\n      - Given a paid order, then 201\n");
        check("tasks: an acceptance line with a colon in its text is read as written", List.of("Given the rules source, then it has no node: import and no process use (TS-25)",
                "Given a paid order, then 201").equals(sdlc.core.Work.strings(colon.get(0).get("acceptance"))));
        check("tasks: a list item of key: value elsewhere in YAML is still a map", sdlc.util.Yaml.parse("- k: v\n") instanceof List<?> l && l.get(0) instanceof Map<?, ?>);
        check("tasks refuse broad scope", throwsUsage(() -> Tasks.fromYaml("# sdlc-tasks\ntasks:\n  - id: T1\n    title: x\n    scope: [src/**]\n    acceptance: [a]\n")));
        check("tasks refuse missing acceptance", throwsUsage(() -> Tasks.fromYaml("# sdlc-tasks\ntasks:\n  - id: T1\n    title: x\n    scope: [src/main/java/a/**]\n")));
        check("tasks refuse wildcard-first scope", throwsUsage(() -> Tasks.fromYaml("# sdlc-tasks\ntasks:\n  - id: T1\n    title: x\n    scope: [\"**/src/**\"]\n    acceptance: [a]\n")));
        check("tasks refuse the whole java source root", throwsUsage(() -> Tasks.fromYaml("# sdlc-tasks\ntasks:\n  - id: T1\n    title: x\n    scope: [src/main/java/**]\n    acceptance: [a]\n")));
        // A scope line is compared as written: "src/tariff.ts (new file)" matched no file, so the guard refused every write to src/tariff.ts
        String noted = "";
        try {
            Tasks.fromYaml("# sdlc-tasks\ntasks:\n  - id: T2\n    title: x\n    scope:\n      - src/main/java/a/**\n      - src/tariff.ts (new file)\n    acceptance: [a]\n");
        } catch (sdlc.core.UsageException e) {
            noted = e.getMessage();
        }
        check("tasks refuse a scope line with a note in brackets behind the path, and say which task and line", noted.startsWith("T2: scope 'src/tariff.ts (new file)'")
                && noted.contains("a path or a glob and nothing more"));
        check("tasks refuse a note in brackets behind a glob in a flow list", throwsUsage(() -> Tasks.fromYaml("# sdlc-tasks\ntasks:\n  - id: T1\n    title: x\n"
                + "    scope: [\"src/main/java/a/** (tests too) \"]\n    acceptance: [a]\n")));
        check("tasks keep a scope with a space in a folder name, braces, or brackets inside a file name", Tasks.fromYaml("# sdlc-tasks\ntasks:\n  - id: T1\n    title: x\n"
                + "    scope:\n      - src/main/java/my folder/a.java\n      - \"src/main/java/{a,b}/**\"\n      - docs/a(b).md\n      - docs/old (v1)/a.md\n    acceptance: [a]\n").size() == 1);
        check("scenario ids: TS- and digits only, followed by a space or the end of the heading",
                sdlc.workflow.Holdout.badIds("# PROJ-1\n\n## Refunds\n\n### TS-01 Paid order is refunded\n\n#### TS-120\n\n## TS-08b Late\n\n### TS-8.1 x\n\n"
                        + "#### TS-A1 y\n\n### TS-08:b z\n\n### TS-08b again\n\n##### TS-9x deeper\n\n- TS-7c in a line\n").equals(List.of("TS-08b", "TS-8.1", "TS-A1", "TS-08:b")));
        check("scenario titles: a colon or a stop behind the id does not cost the title, and the first heading of an id counts",
                sdlc.workflow.Holdout.titles("## Refunds\n\n### TS-01 Paid order is refunded\n\n### TS-08: With a colon\n\n#### TS-09. With a stop\n\n### TS-01 Again\n\n### TS-08b Lettered\n")
                        .equals(java.util.Map.of("TS-01", "Paid order is refunded", "TS-08", "With a colon", "TS-09", "With a stop")));
        check("scenario ids: a test design with good ids, a colon or a stop behind the digits, and headings that are not scenarios has none bad",
                sdlc.workflow.Holdout.badIds("## Refunds\n\n### TS-01 Paid order is refunded\r\n### TS-120\n### TS-08: With a colon\n#### TS-09. With a stop\n## Traceability\n\n| TS-08b | R-1 |\n").isEmpty());
        // T17: the agents' copy of the test design keeps a hold-out scenario's id and title, not its text
        String design = "# PROJ-1 - Test scenarios\n\n## Fees\n\n### TS-01 Free stay\n\n- Hold-out: yes\n- Level: e2e\n- When `fee 08:00 08:30` runs\n- Then 0.00\n\n"
                + "### TS-02 Paid stay\n\n- Hold-out: no\n- When `fee 08:00 09:31` runs\n- Then 4.00\n\n### TS-03 Lost ticket\n\n- Level: e2e\n- Hold-out: yes\n- Given `--lost`\n\n# Open questions\n\n1. Rounding?\n";
        String kept = sdlc.workflow.Holdout.withoutHeldOut(design);
        check("hold-out: the copy keeps a hold-out scenario's id and title with a note, and leaves out its text", kept.contains("### TS-01 Free stay\n\n- Hold-out: text kept from the implementer\n")
                && kept.contains("### TS-03 Lost ticket\n\n- Hold-out: text kept from the implementer\n") && !kept.contains("08:30") && !kept.contains("--lost") && !kept.contains("Level: e2e"));
        check("hold-out: the copy keeps every other scenario and section as written", kept.contains("### TS-02 Paid stay\n\n- Hold-out: no\n- When `fee 08:00 09:31` runs\n- Then 4.00\n")
                && kept.startsWith("# PROJ-1 - Test scenarios\n\n## Fees\n\n") && kept.endsWith("# Open questions\n\n1. Rounding?\n"));
        check("hold-out: a heading inside a hold-out scenario goes with it, the next one of its level stays",
                sdlc.workflow.Holdout.withoutHeldOut("## TS-04 Combined\n\n- Hold-out: yes\n\n### Steps\n\n- secret step\n\n## TS-05 Open\n\n- Then 1\n")
                        .equals("## TS-04 Combined\n\n- Hold-out: text kept from the implementer\n\n## TS-05 Open\n\n- Then 1\n"));
        check("hold-out: a test design without hold-out scenarios is copied unchanged",
                sdlc.workflow.Holdout.withoutHeldOut(design.replace("Hold-out: yes", "Hold-out: no")).equals(design.replace("Hold-out: yes", "Hold-out: no")));
        String under = "### TS-01 Late refund\n\n- Level: unit\n\n#### Data\n\n- Hold-out: yes\n- Given 31 days\n\n### TS-02 Other\n\n- Hold-out: no\n";
        String notes = "### TS-01 Late refund\n\n- Hold-out: no\n- Given 31 days\n\n# Notes\n\nA scenario with Hold-out: yes is QE's.\n";
        check("hold-out: a mark under a sub-heading of the scenario is counted as it is hidden, and a mark in a later section is neither",
                sdlc.workflow.Holdout.count(under) == 1 && !sdlc.workflow.Holdout.withoutHeldOut(under).contains("31 days")
                        && sdlc.workflow.Holdout.count(notes) == 0 && sdlc.workflow.Holdout.withoutHeldOut(notes).equals(notes)
                        && sdlc.workflow.Holdout.count(sdlc.workflow.Holdout.withoutHeldOut(under)) == 0);
        check("scope breadth", Tasks.tooBroad("{src,lib}/**") && Tasks.tooBroad("../x/**") && !Tasks.tooBroad("src/main/java/com/acme/refund/**") && !Tasks.tooBroad("pom.xml"));
        check("four eyes on approvals", Approvals.sameAccount("70121:abc", "70121:abc") && !Approvals.sameAccount("70121:abc", "") && !Approvals.sameAccount("", "") && !Approvals.sameAccount("a", "b"));
        check("patch targets", FileRules.diffTargets("--- a/src/A.java\n+++ b/src/A.java\n@@ -1 +1 @@\n--- not a file\n+x\n--- /dev/null\n+++ b/src/New.java\n", 1).equals(List.of("src/A.java", "src/New.java")));
        MindMap.Node root = MindMap.parse("# PROJ-1 Refunds\n\n## Refund API\n\n### TS-01 paid order refunded\n### TS-02 unpaid refused\n\n## Security\n\n### TS-03 other user's order refused\n\n## Open questions\n");
        check("mindmap tree", root.children().size() == 2 && root.children().get(0).children().size() == 2);
        check("mindmap mermaid", MindMap.mermaid(root).startsWith("mindmap\n  root((PROJ-1 Refunds))"));
        MindMap.Node overview = MindMap.parse("# PROJ-1 Refunds\n\n## Overview for the approver\n\n- Decided by a person: D-01 a refund needs a reason\n- Still open: none\n\n"
                + "## Refund API\n\n### TS-01 paid order refunded\n\n## Security\n\n### TS-02 other user's order refused\n");
        check("mindmap: the approver's overview of a page is no area of the map", overview.children().stream().map(MindMap.Node::text).toList().equals(List.of("Refund API", "Security"))
                && !MindMap.mermaid(overview).contains("Overview"));
        check("review cites", "JV-07".equals(Loops.cites("F1 src/A.java:12 - swallowed exception - cites JV-07 - evidence: test")));
        check("review location", "src/A.java:12".equals(Loops.location("F1 src/A.java:12 - swallowed exception")));
        check("approval hash ignores whitespace", Approvals.hash("<p>a</p>\n  <p>b</p>").equals(Approvals.hash("<p>a</p><p>b</p>")));
        check("jenkins build url", Ci.buildUrl("https://ci.x.com/job/svc/job/PR-12/5/display/redirect").equals("https://ci.x.com/job/svc/job/PR-12/5/"));
    }
}
