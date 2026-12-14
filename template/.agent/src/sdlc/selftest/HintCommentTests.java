package sdlc.selftest;

import static sdlc.selftest.Asserts.check;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import sdlc.core.Config;
import sdlc.core.Ctx;
import sdlc.core.Store;
import sdlc.core.Work;
import sdlc.util.Markdown;
import sdlc.workflow.Approvals;
import sdlc.workflow.Wiki;
import sdlc.workflow.Workflow;

/** The hints of a template (one-line HTML comments) never reach a page, and a page approved while they still did keeps its approval. */
final class HintCommentTests {
    private HintCommentTests() {}

    // A test design as the tool before this change published it: the hints went onto the page as text.
    static final String DRAFT = "# PROJ-91 refunds\n\n## Overview for the approver\n\n"
            + "- Decided by a person: none <!-- or a line each: D-01 {the decision} -->\n- Still open: none <!-- only a question a person said to leave open -->\n\n"
            + "<!-- The mind map is generated from the \"## area\" and \"### TS-..\" headings below. -->\n\n## Refunds\n\n### TS-01 Refund on day 30\n\n"
            + "- Level: integration          <!-- unit | integration | e2e -->\n- Given an order paid 30 days ago\n- Then the refund is 201\n";
    // The hash of DRAFT's page as that tool sent it, with the mind map and without. Pages approved then are recorded with such a hash:
    // a change of the converter or of the mind map's text that gives another one voids those approvals on their next publish.
    static final String SENT_BEFORE = "105c794c2f0ddcdf56ba99343d0e3ab5768791022f8de7f59855fc3993e803d3";
    static final String STORAGE_BEFORE = "ebed4854fbfb558542da2eb8da4d318d055308c87bb6b1ea71356cfa7b773c20";

    static void run(Path kit) throws IOException {
        stripper();
        Config saved = Ctx.cfg;
        Ctx.cfg = Config.parse("stack: java-maven\nproject:\n  team: pay\njira:\n  projectKeys: [PROJ]\nconfluence:\n  publish:\n    lld: {space: DEV}\n    testDesign: {space: QE}\n"
                + "gates:\n  approvers:\n    lld: [lead]\n    testDesign: [qe]\n  botAccounts: [bot]\n");
        try {
            approvedBefore();
            firstPublish();
            if (kit != null) templates(kit);
        } finally {
            Ctx.cfg = saved;
        }
    }

    private static void stripper() {
        String plain = "# T\n\n- Level: unit\r\n";
        check("hints: a draft without a comment comes back as it is", Markdown.withoutComments(plain) == plain);
        check("hints: a comment at the end of a list line goes, with the blanks before it",
                Markdown.withoutComments("- Level: integration          <!-- unit | integration -->\n- Given x\n").equals("- Level: integration\n- Given x\n"));
        check("hints: a line that held only comments goes", Markdown.withoutComments("a\n  <!-- one --> <!-- two -->\nb\n").equals("a\nb\n"));
        String fenced = "```html\n<!-- build:js app.js -->\n```\n\n```yaml\n# sdlc-tasks <!-- kept -->\n```\n";
        check("hints: a comment in a fenced block stays", Markdown.withoutComments(fenced + "<!-- x -->\n").equals(fenced));
        check("hints: a comment in a code span stays, one beside it goes",
                Markdown.withoutComments("Write `<!-- note -->` and ``<!-- x -->`` here <!-- hint -->\n").equals("Write `<!-- note -->` and ``<!-- x -->`` here\n"));
        check("hints: a line with half of a code span stays", Markdown.withoutComments("`a <!-- x -->\n").equals("`a <!-- x -->\n"));
        String several = "<!-- a hint\n## Heading\n-->\n";
        check("hints: a comment over several lines stays", Markdown.withoutComments(several).equals(several));
        String crlf = "# T\r\n\r\n- Level: unit <!-- hint -->\r\n<!-- only -->\r\n- Given x\r\n";
        check("hints: a draft with CRLF line ends keeps them, and gives the page of the same draft with LF",
                Markdown.withoutComments(crlf).equals("# T\r\n\r\n- Level: unit\r\n- Given x\r\n")
                        && Markdown.toStorage(Markdown.withoutComments(crlf)).storage().equals(Markdown.toStorage(Markdown.withoutComments(crlf.replace("\r\n", "\n"))).storage()));
        check("hints: a hint with a pipe in a table row makes no extra cell",
                Markdown.toStorage(Markdown.withoutComments("| Id | Meaning <!-- a | b --> |\n|---|---|\n| R-01 | x |\n")).storage()
                        .startsWith("<table><tbody><tr><th>Id</th><th>Meaning</th></tr>"));
        check("hints: the converter gives the page of the fixed draft as before (" + STORAGE_BEFORE.substring(0, 12) + ")",
                Approvals.hash(Markdown.toStorage(DRAFT).storage()).equals(STORAGE_BEFORE));
    }

    private static void approvedBefore() throws IOException {
        Fakes.Tracker tracker = new Fakes.Tracker();
        Fakes.Wiki wiki = new Fakes.Wiki();
        Fakes.Recorder said = new Fakes.Recorder();
        Workflow w = new Workflow(tracker, wiki, said);
        Path draft = Work.storyDir("PROJ-91").resolve("drafts/test-design.md");
        Store.writeText(draft, DRAFT);
        Wiki.Page old = wiki.publish("QE", "", "PROJ-91 - Test scenarios", Markdown.toStorage(DRAFT).storage());
        Store.write(Work.storyDir("PROJ-91").resolve("published-testDesign.json"),
                Store.map("id", old.id(), "version", old.version(), "url", old.url(), "title", old.title(), "sent", SENT_BEFORE, "attached", true));
        tracker.say("PROJ-91", Approvals.line("PROJ-91", "testDesign", old), "qe", false);
        int comments = tracker.comments.get("PROJ-91").size();
        check("hints: a page approved while its hints showed stays as approved on the next publish of the same draft",
                w.docs.publish("PROJ-91", "testDesign", draft) == 0 && wiki.page(old.id()).version() == 1 && wiki.page(old.id()).storage().equals(old.storage())
                        && tracker.comments.get("PROJ-91").size() == comments && w.approvals.check("PROJ-91", "testDesign").approved()
                        && String.join("\n", said.out).contains("Test design v1 is unchanged"));
        Store.writeText(draft, DRAFT.replace("refund is 201", "refund is 202"));
        check("hints: a real change of that draft publishes a new version without the hints, which needs a new approval",
                w.docs.publish("PROJ-91", "testDesign", draft) == 0 && wiki.page(old.id()).version() == 2 && wiki.page(old.id()).storage().contains("refund is 202")
                        && !wiki.page(old.id()).storage().contains("&lt;!--") && !w.approvals.check("PROJ-91", "testDesign").approved());
        check("hints: the changed draft published again is unchanged", w.docs.publish("PROJ-91", "testDesign", draft) == 0 && wiki.page(old.id()).version() == 2);
    }

    private static void firstPublish() throws IOException {
        Fakes.Wiki wiki = new Fakes.Wiki();
        Workflow w = new Workflow(new Fakes.Tracker(), wiki, new Fakes.Recorder());
        Path draft = Work.storyDir("PROJ-92").resolve("drafts/test-design.md");
        Store.writeText(draft, DRAFT.replace("PROJ-91", "PROJ-92").replace("## Refunds", "## Refunds <!-- an area -->")
                + "\n| Id | Requirement <!-- quoted | with its source --> |\n|---|---|\n| R-01 | refunds |\n");
        w.docs.publish("PROJ-92", "testDesign", draft);
        String page = wiki.page(wiki.byTitle("QE", "PROJ-92 - Test scenarios").id()).storage();
        check("hints: a first publish shows no hint, also not in the mind map or a table",
                !page.contains("&lt;!--") && !page.contains("<!--") && page.contains("<li>Level: integration</li>") && page.contains("<th>Requirement</th></tr>"));
    }

    // The kit's own templates: each hint they carry is left off the page.
    private static void templates(Path kit) throws IOException {
        Fakes.Wiki wiki = new Fakes.Wiki();
        Workflow w = new Workflow(new Fakes.Tracker(), wiki, new Fakes.Recorder());
        Path draft = Work.storyDir("PROJ-93").resolve("drafts/test-design.md");
        String template = Files.readString(kit.resolve(".agent/templates/test-design.md"));
        Store.writeText(draft, template);
        w.docs.publish("PROJ-93", "testDesign", draft);
        String page = wiki.page(wiki.byTitle("QE", "PROJ-93 - Test scenarios").id()).storage();
        String lld = Markdown.toStorage(Markdown.withoutComments(Files.readString(kit.resolve(".agent/templates/lld.md")))).storage();
        check("hints: the templates hold hints, and their pages show none", template.contains("<!--") && !page.contains("&lt;!--") && !lld.contains("&lt;!--"));
    }
}
