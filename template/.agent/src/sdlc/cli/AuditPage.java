package sdlc.cli;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import sdlc.core.Store;
import sdlc.util.Json;
import sdlc.util.SafeOut;

/** An audit report as terminal text, as one page that needs nothing from anywhere, or as JSON. */
public final class AuditPage {
    private AuditPage() {}

    // how every page of this command begins: only such a file is written over
    static final String START = "<!doctype html>\n<html lang=\"en\"><head><meta charset=\"utf-8\"><meta name=\"generator\" content=\"sdlc audit\">";
    private static final int WIDTH = 100, ROWS = 40, NAMED = 6, LINKED = 12;
    // a look that does not mark a commit: it is about the range or the host, or only tells
    private static final Set<String> NO_MARK = Set.of("approval", "approval-unknown", "host-checks", "refused", "tests-deleted");
    private static final String NOTHING = "Nothing in the records asks for a look. That says nothing about the quality of the code.";

    // A commit's sign, readable without colour: the terminal's, the page's, the page's class.
    private enum Sign {
        BAD("!!", "\u2715", "tests failed or record not valid"), LOOK(" !", "!", "needs a look"), OK("ok", "\u2713", "tested on its files, or before only documents changed"),
        NO_SIGN(" -", "\u2013", "no sign of an agent"), UNKNOWN(" ?", "?", "not known"), INFO(" i", "i", "for information");

        final String text, mark, says;

        Sign(String text, String mark, String says) {
            this.text = text;
            this.mark = mark;
            this.says = says;
        }
    }

    private static Sign sign(Audit.Commit c, Audit.Report r) {
        if (c.by() == Audit.By.INVALID || Audit.red(c)) return Sign.BAD;
        if (r.looks().stream().anyMatch(l -> !NO_MARK.contains(l.kind()) && l.ids().contains(c.id()))) return Sign.LOOK;
        if (c.tests() == Audit.Tests.PASSED || Audit.passedBefore(c)) return Sign.OK;
        return c.by() == Audit.By.NO_SIGN_OF_AGENT || c.by() == Audit.By.MERGE ? Sign.NO_SIGN : Sign.UNKNOWN;
    }

    // Control, format and other characters that do not show, written out: none of another's text moves the cursor or turns the line.
    static String visible(String text) {
        if (!SafeOut.hasUnprintable(text)) return text;
        StringBuilder out = new StringBuilder();
        text.codePoints().forEach(c -> {
            if (SafeOut.unprintable(c)) out.append(String.format("<U+%04X>", c));
            else out.appendCodePoint(c);
        });
        return out.toString();
    }

    private static String shown(String text) {
        return visible(text.length() > 300 ? text.substring(0, 300) + "..." : text);
    }

    private static boolean onlyTells(Audit.Report r) {
        return r.looks().stream().allMatch(l -> l.sign().equals("i"));
    }

    private static List<String> facts(Audit.Commit c) {
        List<String> out = new ArrayList<>();
        out.add(shown(c.committer()) + (c.committer().equals(c.author()) ? "" : " (written by " + shown(c.author()) + ")"));
        out.add(c.record() != null ? c.record().program() + ", " + c.record().model() : c.by().says);
        return out;
    }

    private static Map<String, Audit.Commit> byId(Audit.Report r) {
        return r.commits().stream().collect(Collectors.toMap(Audit.Commit::id, c -> c));
    }

    // ---- terminal ----

    public static String text(Audit.Report r) {
        StringBuilder out = new StringBuilder();
        wrap(out, "", "Audit of " + shown(r.range()) + " (" + shown(r.repo()) + " " + r.from() + ".." + r.to() + ", " + r.made() + ")");
        out.append('\n');
        wrap(out, "", r.verdict());
        Map<String, Audit.Commit> commits = byId(r);
        if (!r.commits().isEmpty()) out.append("\nNeeds a look, worst first\n");
        if (onlyTells(r) && !r.commits().isEmpty()) wrap(out, "  ", NOTHING);
        for (int i = 0; i < r.looks().size(); i++) {
            Audit.Look look = r.looks().get(i);
            out.append(String.format("%3d. %-2s %s%n", i + 1, look.sign(), look.title()));
            wrap(out, "        ", visible(look.why()));
            look.ids().stream().limit(NAMED).forEach(id -> out.append("         ").append(commits.get(id).shortId()).append("  ").append(cut(shown(commits.get(id).subject()), 72)).append('\n'));
            if (look.ids().size() > NAMED) out.append("         and ").append(look.ids().size() - NAMED).append(" more\n");
        }
        if (!r.commits().isEmpty()) out.append("\nCommits, oldest first   (ok tested  !! failed or not valid  ! needs a look  ? not known  - no sign of an agent)\n");
        for (Audit.Commit c : r.commits().subList(Math.max(0, r.commits().size() - ROWS), r.commits().size())) {
            out.append(' ').append(sign(c, r).text).append("  ").append(c.shortId()).append("  ").append(c.when()).append("  ").append(cut(shown(c.subject()), 64)).append('\n');
            wrap(out, "                ", (c.tests().says.isEmpty() ? "" : c.tests().says + " | ") + String.join(" | ", facts(c)));
            c.notes().forEach(n -> wrap(out, "                ", visible(n)));
        }
        if (r.commits().size() > ROWS) out.append("     ").append(r.commits().size() - ROWS).append(" older commits are not shown here; --html and --json have all.\n");
        if (!r.answers().isEmpty()) out.append("\nQuestions an auditor asks\n");
        for (int i = 0; i < r.answers().size(); i++) {
            Audit.Answer a = r.answers().get(i);
            out.append(String.format("%3d. %s%n", i + 1, a.question()));
            wrap(out, "     ", visible(a.answer()) + " [" + a.source() + "]");
            a.lines().forEach(l -> wrap(out, "       ", "- " + visible(l)));
        }
        out.append('\n');
        r.limits().forEach(l -> wrap(out, "", l));
        return out.toString();
    }

    private static String cut(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max - 3) + "...";
    }

    private static void wrap(StringBuilder out, String indent, String text) {
        int column = 0;
        for (String word : text.split(" ")) {
            if (column > 0 && column + 1 + word.length() > WIDTH - indent.length()) {
                out.append('\n');
                column = 0;
            }
            out.append(column == 0 ? indent : " ").append(word);
            column += (column == 0 ? 0 : 1) + word.length();
        }
        out.append('\n');
    }

    // ---- JSON ----

    static String json(Audit.Report r) {
        List<Object> looks = r.looks().stream().<Object>map(l -> Store.map("kind", l.kind(), "sign", l.sign(), "title", l.title(), "why", l.why(), "commits", l.ids())).toList();
        List<Object> commits = r.commits().stream().<Object>map(c -> Store.map("id", c.id(), "tree", c.tree(), "time", c.when(), "subject", c.subject(), "author", c.author(),
                "committer", c.committer(), "by", c.by().name().toLowerCase(java.util.Locale.ROOT), "tests", c.tests().name().toLowerCase(java.util.Locale.ROOT),
                "record", c.record() == null ? null : Store.map("tree", c.record().tree(), "agent", c.record().program(), "model", c.record().model(),
                        "session", c.record().session(), "commands", known(c.record().commands()), "refused", known(c.record().refused()), "asked", known(c.record().asked()),
                        "askedAbout", c.record().kinds().isEmpty() ? null : List.of(c.record().kinds().split(", ")), "allowed", known(c.record().allowed()),
                        "verify", c.record().verify(), "testsSwitchedOff", known(c.record().off()), "secretChecksWaived", known(c.record().waived()),
                        "guardrailFilesChanged", known(c.record().guardrail()), "rules", c.record().rules()),
                "notes", c.notes())).toList();
        List<Object> answers = r.answers().stream().<Object>map(a -> Store.map("question", a.question(), "answer", a.answer(), "source", a.source(), "known", a.known(), "lines", a.lines())).toList();
        String text = Json.pretty(Store.map("repo", r.repo(), "range", r.range(), "from", r.from(), "to", r.to(), "made", r.made(), "verdict", r.verdict(),
                "needsALook", looks, "commits", commits, "questions", answers, "limits", r.limits()));
        StringBuilder out = new StringBuilder(text.length());
        text.codePoints().forEach(c -> {
            if (c != '\n' && SafeOut.unprintable(c)) for (char unit : Character.toChars(c)) out.append(String.format("\\u%04x", (int) unit));
            else out.appendCodePoint(c);
        });
        return out.toString();
    }

    private static Integer known(int n) {
        return n < 0 ? null : n;
    }

    // ---- the page: no script, no font, no picture from anywhere ----

    private static final String STYLE = """
            :root{--ink:#1d2024;--soft:#5d636b;--rule:#dde0e4;--paper:#fff;--accent:#1f4f8b;color-scheme:light dark}
            @media (prefers-color-scheme:dark){:root{--ink:#e6e4df;--soft:#a3a8b0;--rule:#34383e;--paper:#15171a;--accent:#93bbe9}}
            *{box-sizing:border-box}
            body{margin:0;background:var(--paper);color:var(--ink);font:16px/1.55 system-ui,-apple-system,"Segoe UI",Roboto,sans-serif;overflow-wrap:break-word}
            main{max-width:47rem;margin:0 auto;padding:4.5rem 1.5rem 5rem}
            h1,h2,.verdict{font-family:"Iowan Old Style","Palatino Linotype",Palatino,"Source Serif 4",Georgia,serif}
            h1{font-size:2.1rem;line-height:1.15;font-weight:600;margin:.35rem 0}
            h2{font-size:1.3rem;font-weight:600;color:var(--accent);margin:3.5rem 0 .25rem;padding-bottom:.5rem;border-bottom:2px solid var(--accent)}
            h3{font-size:1rem;margin:0}
            p{margin:.25rem 0}
            .kind{font-size:.75rem;letter-spacing:.16em;text-transform:uppercase;color:var(--accent);font-weight:600}
            .soft,.meta,.facts,.source,.legend,footer{color:var(--soft);font-size:.875rem}
            .verdict{font-size:1.55rem;line-height:1.4;margin:2.5rem 0 0;padding:.15rem 0 .15rem 1.25rem;border-left:4px solid var(--accent)}
            ol,ul{list-style:none;margin:0;padding:0}
            .rows>li{display:grid;grid-template-columns:1.6rem minmax(0,1fr);column-gap:1rem;padding:1.1rem 0;border-bottom:1px solid var(--rule)}
            .sign{display:flex;align-items:center;justify-content:center;width:1.5rem;height:1.5rem;border:1.5px solid var(--ink);border-radius:3px;font-weight:700;font-size:.85rem;line-height:1}
            .bad{background:var(--ink);color:var(--paper)}
            .look{border-color:var(--accent);color:var(--accent);border-width:2.5px}
            .ok{border-color:transparent;font-size:1.1rem}
            .no_sign{border-color:transparent;color:var(--soft)}
            .info{border-color:var(--soft);color:var(--soft);border-radius:50%}
            .unknown{border-style:dashed;border-color:var(--soft);color:var(--soft)}
            .number{font-variant-numeric:tabular-nums;color:var(--accent);font-weight:600}
            .ids{margin-top:.5rem;font-size:.9rem}
            .ids li{padding:.1rem 0}
            a{color:inherit;text-decoration-color:var(--rule);text-underline-offset:3px}
            code{font-family:ui-monospace,"SF Mono",Menlo,Consolas,monospace;font-size:.85em;color:var(--soft)}
            .ids code{margin-right:.5rem}
            .facts span:not(:last-child)::after{content:"\\00B7";margin:0 .45rem}
            .facts .result{color:var(--ink)}
            .facts .result::after{color:var(--soft)}
            .note{font-size:.9rem;border-left:2px solid var(--rule);padding-left:.6rem;margin-top:.4rem}
            h2+p{margin-top:1rem}
            .legend{break-inside:avoid;break-after:avoid}
            .legend>span{display:inline-flex;align-items:center;gap:.4rem;margin:0 1.25rem .4rem 0}
            .legend .sign{width:1.25rem;height:1.25rem;font-size:.75rem}
            .source{margin-top:.35rem}
            footer{margin-top:3.5rem;border-top:1px solid var(--rule);padding-top:1rem}
            @media (max-width:520px){main{padding:2rem 1rem 3rem}h1{font-size:1.6rem}.verdict{font-size:1.25rem;padding-left:.9rem}.rows>li{column-gap:.7rem}}
            @media print{:root{--ink:#000;--soft:#444;--rule:#bbb;--paper:#fff;--accent:#16365f}body{font-size:10.5pt;-webkit-print-color-adjust:exact;print-color-adjust:exact}
            main{max-width:none;padding:0}.rows>li{break-inside:avoid;padding:.6rem 0}h2,h3{break-after:avoid}h2{margin-top:1.75rem}.verdict{font-size:14pt;margin-top:1.25rem}}
            @page{margin:16mm}
            """;

    private static String escape(String s) {
        return visible(s).replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&#39;");
    }

    private static String mark(Sign sign) {
        return "<span class=\"sign " + sign.name().toLowerCase(java.util.Locale.ROOT) + "\" role=\"img\" aria-label=\"" + sign.says + "\" title=\"" + sign.says + "\">" + sign.mark + "</span>";
    }

    static String html(Audit.Report r) {
        StringBuilder out = new StringBuilder(START + "<meta http-equiv=\"Content-Security-Policy\" content=\"default-src 'none'; style-src 'unsafe-inline'; base-uri 'none'; form-action 'none'\">"
                + "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\"><title>Audit of " + escape(shown(r.range())) + "</title>\n<style>\n" + STYLE + "</style></head><body><main>\n");
        out.append("<header><p class=\"kind\">Audit report</p><h1>").append(escape(shown(r.repo()))).append("</h1><p class=\"meta\">").append(escape(shown(r.range())))
                .append(" &middot; ").append(r.from()).append("..").append(r.to()).append(" &middot; made ").append(r.made()).append(" with sdlc audit</p></header>\n");
        out.append("<p class=\"verdict\">").append(escape(r.verdict())).append("</p>\n");
        Map<String, Audit.Commit> commits = byId(r);
        if (!r.commits().isEmpty()) {
            out.append("<h2>What needs a look</h2>\n");
            if (onlyTells(r)) out.append("<p>").append(NOTHING).append("</p>\n");
            out.append("<ol class=\"rows\">\n");
            for (Audit.Look look : r.looks()) {
                out.append("<li>").append(mark(switch (look.sign()) {
                    case "!!" -> Sign.BAD;
                    case "?" -> Sign.UNKNOWN;
                    case "i" -> Sign.INFO;
                    default -> Sign.LOOK;
                })).append("<div><h3>").append(escape(look.title())).append("</h3><p class=\"soft\">")
                        .append(escape(look.why())).append("</p><ul class=\"ids\">");
                for (String id : look.ids().subList(0, Math.min(LINKED, look.ids().size()))) {
                    out.append("<li><a href=\"#c").append(id).append("\"><code>").append(commits.get(id).shortId()).append("</code>").append(escape(shown(commits.get(id).subject()))).append("</a></li>");
                }
                if (look.ids().size() > LINKED) out.append("<li class=\"soft\">and ").append(look.ids().size() - LINKED).append(" more</li>");
                out.append("</ul></div></li>\n");
            }
            out.append("</ol>\n<h2>Commits</h2>\n<p class=\"legend\">");
            for (Sign sign : Sign.values()) if (sign != Sign.INFO) out.append("<span>").append(mark(sign)).append(sign.says).append("</span>");
            out.append("</p>\n<ol class=\"rows\">\n");
            for (Audit.Commit c : r.commits()) {
                out.append("<li id=\"c").append(c.id()).append("\">").append(mark(sign(c, r))).append("<div><h3>").append(escape(shown(c.subject()))).append("</h3><p class=\"facts\">");
                if (!c.tests().says.isEmpty()) out.append("<span class=\"result\">").append(c.tests().says).append("</span>");
                out.append("<span><code>").append(c.shortId()).append("</code></span><span>").append(escape(c.when())).append("</span>");
                for (String fact : facts(c)) out.append("<span>").append(escape(fact)).append("</span>");
                out.append("</p>");
                c.notes().forEach(n -> out.append("<p class=\"note\">").append(escape(n)).append("</p>"));
                out.append("</div></li>\n");
            }
            out.append("</ol>\n<h2>Questions an auditor asks</h2>\n<ol class=\"rows\">\n");
            for (int i = 0; i < r.answers().size(); i++) {
                Audit.Answer a = r.answers().get(i);
                String known = a.known().equals("yes") ? "Answered" : a.known().equals("part") ? "Answered in part" : "Not known";
                out.append("<li><span class=\"number\">").append(i + 1).append("</span><div><h3>").append(escape(a.question())).append("</h3><p>").append(escape(a.answer()))
                        .append("</p>");
                if (!a.lines().isEmpty()) out.append("<ul class=\"ids\">").append(a.lines().stream().map(l -> "<li>" + escape(l) + "</li>").collect(Collectors.joining())).append("</ul>");
                out.append("<p class=\"source\">").append(known).append(" &middot; source: ").append(escape(a.source())).append("</p></div></li>\n");
            }
            out.append("</ol>\n");
        }
        out.append("<footer>");
        r.limits().forEach(l -> out.append("<p>").append(escape(l)).append("</p>"));
        return out.append("</footer>\n</main></body></html>\n").toString();
    }
}
