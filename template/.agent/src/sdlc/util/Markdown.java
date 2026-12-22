package sdlc.util;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Set;
import java.util.regex.MatchResult;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class Markdown {
    private static final Pattern HEADING = Pattern.compile("^(#{1,6})\\s+(.*)$");
    private static final Pattern ITEM = Pattern.compile("^(\\s*)([-*+]|\\d+[.)])\\s+(.*)$");
    private static final Pattern RULE = Pattern.compile("^(-{3,}|\\*{3,}|_{3,})$");
    private static final Pattern END_PIPE = Pattern.compile("\\|$");
    private static final Pattern CELLS = Pattern.compile("(?<!\\\\)\\|");
    private static final Pattern IMAGE = Pattern.compile("^!\\[([^\\]]*)\\]\\(([^)\\s]+)\\)$");
    private static final Set<String> CODE_LANGS = Set.of("java", "javascript", "js", "typescript", "ts", "sql", "xml", "html", "bash", "sh", "shell", "json", "yaml", "yml", "python", "groovy", "kotlin", "css", "text");
    private static final Pattern COMMENT = Pattern.compile("<!--.*?-->");
    private static final Pattern CODE_SPAN = Pattern.compile("`([^`]+)`");
    private static final Pattern BARE_MARK = Pattern.compile("\\s*([-*+]|\\d+[.)]|#{1,6})\\s*");

    private Markdown() {}

    public record Converted(String storage, List<String> images) {}

    /** The draft without the HTML comments that open and close on one line (the hints of a template): a page would show them as text.
     *  A comment goes whole, backticks in it too. A comment that starts in a code span stays, as does one in a fenced block or over
     *  several lines. A line that held only comments, or only a list mark or heading mark and comments, goes. A draft without a
     *  comment comes back as it is. */
    public static String withoutComments(String md) {
        if (!md.contains("<!--")) return md;
        List<String> kept = new ArrayList<>();
        boolean fenced = false;
        for (String line : md.split("\n", -1)) {
            boolean fence = line.trim().startsWith("```");
            String cut = fenced || fence ? line : withoutComment(line);
            if (fence) fenced = !fenced;
            if (cut != null) kept.add(cut);
        }
        return String.join("\n", kept);
    }

    /** Null for a line left with nothing to show. Whether a comment starts in a code span is read from the text before it, by the
     *  converter's rule for a span. A backtick before a comment that no later backtick on the line closes may open a span that the
     *  next line of the paragraph closes: then the line stays whole. */
    private static String withoutComment(String line) {
        if (line.indexOf("<!--") < 0) return line;
        StringBuilder sb = new StringBuilder();
        Matcher code = CODE_SPAN.matcher(line);
        Matcher comment = COMMENT.matcher(line);
        int at = 0;
        for (int i = 0; i < line.length(); i++) {
            if (line.charAt(i) == '`') {
                if (code.find(i)) i = code.end() - 1;
                else if (line.indexOf("<!--", i) >= 0) return line;
                else break;
            } else if (line.charAt(i) == '<' && line.startsWith("<!--", i)) {
                if (!comment.find(i)) break;
                sb.append(line, at, i);
                at = comment.end();
                i = at - 1;
            }
        }
        if (at == 0) return line;
        String s = sb.append(line, at, line.length()).toString();
        return s.isBlank() || BARE_MARK.matcher(s).matches() ? null : s.stripTrailing() + (line.endsWith("\r") ? "\r" : "");
    }

    public static Converted toStorage(String md) {
        return toStorage(md, "");
    }

    public static Converted toStorage(String md, String mermaidMacro) {
        Storage page = new Storage();
        List<String> images = new ArrayList<>();
        String[] lines = md.replace("\r\n", "\n").split("\n", -1);
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i], t = line.trim();
            Matcher m;
            if (t.isEmpty()) {
                page.block();
            } else if (t.startsWith("```")) {
                String lang = t.substring(3).trim().toLowerCase();
                StringBuilder code = new StringBuilder();
                while (++i < lines.length && !lines[i].trim().startsWith("```")) code.append(lines[i]).append('\n');
                page.block().append(codeMacro(lang, code.toString(), mermaidMacro));
            } else if (line.startsWith("#") && (m = HEADING.matcher(t)).matches()) {
                int n = m.group(1).length();
                page.block().append("<h").append(n).append('>').append(inline(m.group(2))).append("</h").append(n).append('>');
            } else if (RULE.matcher(t).matches()) {
                page.block().append("<hr/>");
            } else if (t.startsWith("![") && (m = IMAGE.matcher(t)).matches()) {
                String src = m.group(2);
                if (src.startsWith("http")) page.block().append("<p><ac:image><ri:url ri:value=\"").append(escape(src)).append("\"/></ac:image></p>");
                else {
                    String name = src.substring(src.replace('\\', '/').lastIndexOf('/') + 1);
                    images.add(src);
                    page.block().append("<p><ac:image ac:alt=\"").append(escape(m.group(1))).append("\"><ri:attachment ri:filename=\"").append(escape(name)).append("\"/></ac:image></p>");
                }
            } else if (t.startsWith("|")) {
                int first = i;
                while (i + 1 < lines.length && lines[i + 1].trim().startsWith("|")) i++;
                table(page.block(), lines, first, i);
            } else if (t.startsWith(">")) {
                page.block().append("<blockquote><p>").append(inline(t.replaceFirst("^>\\s?", ""))).append("</p></blockquote>");
            } else if ((m = ITEM.matcher(line)).matches()) {
                page.item(m.group(1).length(), Character.isDigit(m.group(2).charAt(0)) ? "ol" : "ul", m.group(3));
            } else if (!page.stack.isEmpty() && line.startsWith("  ")) {
                page.out.append(' ').append(inline(t));
            } else {
                if (!page.stack.isEmpty()) page.block();
                page.para.add(t);
            }
        }
        return new Converted(page.block().toString(), images);
    }

    private static final class Storage {
        private record Level(int indent, String kind) {}

        private final StringBuilder out = new StringBuilder();
        private final Deque<Level> stack = new ArrayDeque<>();
        private final List<String> para = new ArrayList<>();

        StringBuilder block() {
            return finish(-1, "");
        }

        // A new item keeps its parent lists and any matching level. A block closes them all.
        StringBuilder finish(int indent, String kind) {
            if (!para.isEmpty()) {
                out.append("<p>").append(inline(String.join(" ", para))).append("</p>");
                para.clear();
            }
            while (!stack.isEmpty()) {
                Level top = stack.peek();
                if (top.indent < indent || top.indent == indent && top.kind.equals(kind)) break;
                out.append("</li></").append(stack.pop().kind).append('>');
            }
            return out;
        }

        void item(int indent, String kind, String text) {
            finish(indent, kind);
            if (stack.isEmpty() || stack.peek().indent < indent) {
                out.append('<').append(kind).append('>');
                stack.push(new Level(indent, kind));
            } else {
                out.append("</li>");
            }
            String box = "";
            if (text.startsWith("[ ] ") || text.startsWith("[x] ") || text.startsWith("[X] ")) {
                box = text.charAt(1) == ' ' ? "&#9744; " : "&#9745; ";
                text = text.substring(4);
            }
            out.append("<li>").append(box).append(inline(text));
        }
    }

    private static String codeMacro(String lang, String code, String mermaidMacro) {
        String cdata = "<![CDATA[" + code.replace("]]>", "]]]]><![CDATA[>") + "]]>";
        if (lang.equals("mermaid") && !mermaidMacro.isBlank()) {
            return "<ac:structured-macro ac:name=\"" + escape(mermaidMacro) + "\"><ac:plain-text-body>" + cdata + "</ac:plain-text-body></ac:structured-macro>";
        }
        String param = CODE_LANGS.contains(lang) ? "<ac:parameter ac:name=\"language\">" + escape(lang.equals("yml") ? "yaml" : lang) + "</ac:parameter>" : "";
        String title = lang.equals("mermaid") ? "<ac:parameter ac:name=\"title\">Mermaid diagram (paste into a Mermaid viewer)</ac:parameter>" : "";
        return "<ac:structured-macro ac:name=\"code\">" + param + title + "<ac:plain-text-body>" + cdata + "</ac:plain-text-body></ac:structured-macro>";
    }

    private static void table(StringBuilder out, String[] lines, int first, int last) {
        out.append("<table><tbody>");
        boolean header = last > first && lines[first + 1].trim().matches("^\\|?\\s*:?-{2,}.*");
        for (int r = first; r <= last; r++) {
            if (header && r == first + 1) continue;
            String row = END_PIPE.matcher(lines[r].trim().substring(1)).replaceFirst("");
            String cell = header && r == first ? "th" : "td";
            out.append("<tr>");
            for (String c : CELLS.split(row, -1)) out.append('<').append(cell).append('>').append(inline(c.trim().replace("\\|", "|"))).append("</").append(cell).append('>');
            out.append("</tr>");
        }
        out.append("</tbody></table>");
    }

    private static final Pattern BOLD = Pattern.compile("\\*\\*([^*]+)\\*\\*");
    private static final Pattern ITALIC = Pattern.compile("(?<![\\w*])\\*([^*\\s][^*]*)\\*(?![\\w*])");
    private static final Pattern LINK = Pattern.compile("\\[([^\\]]+)\\]\\((https?://[^)\\s]+)\\)");

    static String inline(String text) {
        if (text.indexOf('`') < 0 && text.indexOf('*') < 0 && text.indexOf('[') < 0) return escape(text);
        List<String> code = new ArrayList<>();
        String s = each(escape(text), CODE_SPAN, m -> {
            code.add("<code>" + m.group(1) + "</code>");
            return "\u0000" + (code.size() - 1) + "\u0000";
        });
        s = BOLD.matcher(s).replaceAll("<strong>$1</strong>");
        s = ITALIC.matcher(s).replaceAll("<em>$1</em>");
        s = LINK.matcher(s).replaceAll("<a href=\"$2\">$1</a>");
        return restore(s, code, '\u0000');
    }

    // Spans and blocks normally come back in order. If markup moved a marker or the input
    // itself used one, keep the original numbered replacements, including repeated markers.
    private static String restore(String s, List<String> parts, char marker) {
        if (parts.isEmpty()) return s;
        if (parts.size() == 1) return s.replace(marker + "0" + marker, parts.get(0));
        StringBuilder out = new StringBuilder(s.length());
        int at = 0;
        for (int i = 0; i < parts.size(); i++) {
            int pos = s.indexOf(marker, at);
            String id = marker + Integer.toString(i) + marker;
            if (pos < 0 || !s.startsWith(id, pos) || parts.get(i).indexOf(marker) >= 0) break;
            // Digits between spans can share their delimiters (e.g. `a`0`b`).
            if (at > 0 && pos > at && Character.isDigit(s.charAt(at))) break;
            out.append(s, at, pos).append(parts.get(i));
            at = pos + id.length();
            if (i + 1 == parts.size() && s.indexOf(marker, at) < 0) return out.append(s, at, s.length()).toString();
        }
        for (int i = 0; i < parts.size(); i++) s = s.replace(marker + Integer.toString(i) + marker, parts.get(i));
        return s;
    }

    static String escape(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }

    private static final Pattern CODE_BLOCK = Pattern.compile("<ac:structured-macro[^>]*ac:name=\"(code|noformat|[a-z-]*mermaid[a-z-]*)\"[^>]*>(.*?)</ac:structured-macro>", Pattern.DOTALL);
    private static final Pattern CDATA = Pattern.compile("<!\\[CDATA\\[(.*?)]]>", Pattern.DOTALL);
    private static final Pattern LANG = Pattern.compile("<ac:parameter ac:name=\"language\">([^<]*)</ac:parameter>");

    public static List<String[]> codeBlocks(String storage) {
        List<String[]> out = new ArrayList<>();
        Matcher m = CODE_BLOCK.matcher(storage);
        while (m.find()) out.add(codeBlock(m));
        return out;
    }

    private static String[] codeBlock(MatchResult m) {
        StringBuilder body = new StringBuilder();
        String parameters = m.group(2);
        Matcher c = CDATA.matcher(parameters);
        while (c.find()) body.append(c.group(1));
        Matcher l = LANG.matcher(parameters);
        return new String[] {m.group(1).contains("mermaid") ? "mermaid" : l.find() ? l.group(1) : "", body.toString().replace("]]]]><![CDATA[>", "]]>")};
    }

    public static String toMarkdown(String storage) {
        List<String> blocks = new ArrayList<>();
        String s = each(storage, CODE_BLOCK, m -> {
            String[] b = codeBlock(m);
            blocks.add("\n```" + b[0] + "\n" + b[1] + (b[1].endsWith("\n") ? "" : "\n") + "```\n");
            return "\u0001" + (blocks.size() - 1) + "\u0001";
        });
        s = listsAndTables(s.contains("ac:") ? macros(s) : s);
        s = s.replaceAll("(?s)<ac:structured-macro[^>]*ac:name=\"(toc|children|anchor)\".*?</ac:structured-macro>", "");
        s = s.replaceAll("<ac:image[^>]*>\\s*<ri:attachment ri:filename=\"([^\"]+)\"\\s*/>\\s*</ac:image>", "[image: $1]");
        s = s.replaceAll("<ri:user[^>]*/>", "@user");
        s = s.replaceAll("<h([1-6])[^>]*>", "\n\n\u0002$1 ").replaceAll("</h[1-6]>", "\n");
        s = s.replaceAll("<tr[^>]*>", "\n|").replaceAll("</t[hd]>", " |").replaceAll("<t[hd][^>]*>", " ");
        s = LIST_ITEM.matcher(s).replaceAll("\n- ").replaceAll("<(p|br|div)[^>]*/?>", "\n");
        s = inlineMarkdown(s, false);
        s = s.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&nbsp;", " ").replace("&#9744;", "[ ]").replace("&#9745;", "[x]").replace("&amp;", "&");
        s = Pattern.compile("\u0002([1-6]) ").matcher(s).replaceAll(m -> "#".repeat(Integer.parseInt(m.group(1))) + " ");
        s = restore(s.replace("\u0005", "\n"), blocks, '\u0001');
        return s.replaceAll("(?<![ \\t])[ \\t]++\n", "\n").replaceAll("\n{3,}", "\n\n").trim() + "\n";
    }

    private static final Pattern STATUS = Pattern.compile("(?s)<ac:structured-macro[^>]*ac:name=\"status\"[^>]*>(.*?)</ac:structured-macro>");
    private static final Pattern TITLE_PARAM = Pattern.compile("<ac:parameter ac:name=\"title\">([^<]*)</ac:parameter>");
    private static final Pattern PANEL = Pattern.compile("(?s)<ac:structured-macro[^>]*ac:name=\"(info|note|warning|tip|panel|success|error)\"[^>]*>(.*?)<ac:rich-text-body>(.*?)</ac:rich-text-body>\\s*</ac:structured-macro>");
    private static final Pattern EXPAND = Pattern.compile("(?s)<ac:structured-macro[^>]*ac:name=\"expand\"[^>]*>(.*?)<ac:rich-text-body>(.*?)</ac:rich-text-body>\\s*</ac:structured-macro>");
    private static final Pattern ADF_PANEL = Pattern.compile("(?s)<ac:adf-node type=\"panel\">(.*?)<ac:adf-content>(.*?)</ac:adf-content>\\s*</ac:adf-node>");
    private static final Pattern ADF_DECISION = Pattern.compile("(?s)<ac:adf-node type=\"decision-item\">(.*?)<ac:adf-content>(.*?)</ac:adf-content>\\s*</ac:adf-node>");
    private static final Pattern ADF_ATTR = Pattern.compile("<ac:adf-attribute key=\"([^\"]+)\">([^<]*)</ac:adf-attribute>");
    private static final Pattern TASK = Pattern.compile("(?s)<ac:task>.*?<ac:task-status>(\\w+)</ac:task-status>.*?<ac:task-body>(.*?)</ac:task-body>.*?</ac:task>");
    private static final Pattern LIST_ITEM = Pattern.compile("<li[^>]*>");
    private static final Pattern ORDERED = Pattern.compile("(?s)<ol[^>]*>(.*?)</ol>");
    private static final Pattern TABLE = Pattern.compile("(?s)<table[^>]*>(.*?)</table>");
    private static final Pattern ROW = Pattern.compile("(?s)<tr[^>]*>(.*?)</tr>");
    private static final Pattern CELL = Pattern.compile("(?s)<t([hd])[^>]*>(.*?)</t[hd]>");

    private static String macros(String s) {
        s = s.replaceAll("(?s)<ac:adf-fallback>.*?</ac:adf-fallback>", "");
        s = each(s, STATUS, mt -> {
            Matcher t = TITLE_PARAM.matcher(mt.group(1));
            return t.find() ? "[" + t.group(1) + "]" : "";
        });
        s = each(s, PANEL, mt -> panel(mt.group(1)) + mt.group(3));
        s = each(s, ADF_PANEL, mt -> panel(attribute(mt, "panel-type")) + mt.group(2));
        s = each(s, EXPAND, mt -> {
            Matcher t = TITLE_PARAM.matcher(mt.group(1));
            return "<p><strong>" + (t.find() ? t.group(1) : "Details") + "</strong></p>" + mt.group(2);
        });
        s = each(s, ADF_DECISION, mt -> {
            String state = attribute(mt, "state");
            return "<li>Decision" + (state.isEmpty() ? "" : " (" + state.toLowerCase(java.util.Locale.ROOT) + ")") + ": " + mt.group(2) + "</li>";
        });
        s = s.replace("<ac:adf-node type=\"decision-list\">", "<ul>").replace("</ac:adf-node>", "</ul>");
        s = s.replaceAll("<ac:adf-attribute[^>]*>[^<]*</ac:adf-attribute>", "").replaceAll("</?ac:adf-(extension|content)>", "");
        s = each(s, TASK, mt -> "<li>" + (mt.group(1).equals("complete") ? "[x] " : "[ ] ") + mt.group(2) + "</li>");
        s = s.replaceAll("<ac:task-list[^>]*>", "<ul>").replace("</ac:task-list>", "</ul>");
        return s.replaceAll("(?s)<ac:parameter[^>]*>.*?</ac:parameter>", "");
    }

    private static String attribute(MatchResult node, String key) {
        String value = "";
        Matcher a = ADF_ATTR.matcher(node.group(1));
        while (a.find()) if (a.group(1).equals(key)) value = a.group(2);
        return value;
    }

    private static String listsAndTables(String s) {
        s = s.replaceAll("<li([^>]*)>\\s*<p[^>]*>", "<li$1>").replaceAll("</p>\\s*</li>", "</li>");
        s = each(s, ORDERED, mt -> {
            int[] n = {0};
            String items = mt.group(1).replace("</li>", "");
            return "<p></p>" + LIST_ITEM.matcher(items).replaceAll(r -> "\u0005" + (++n[0]) + ". ") + "<p></p>";
        });
        return each(s, TABLE, mt -> {
            StringBuilder t = new StringBuilder("\u0005\u0005");
            Matcher row = ROW.matcher(mt.group(1));
            boolean first = true;
            while (row.find()) {
                Matcher c = CELL.matcher(row.group(1));
                int columns = 0;
                while (c.find()) t.append(columns++ == 0 ? "| " : " | ").append(cellText(c.group(2)));
                if (columns == 0) continue;
                t.append(" |\u0005");
                if (first) t.append("|").append(" --- |".repeat(columns)).append("\u0005");
                first = false;
            }
            return t.append("\u0005").toString();
        });
    }

    private static String panel(String type) {
        return "<p><strong>" + switch (type) {
            case "warning", "error" -> "Warning";
            case "tip", "success" -> "Tip";
            case "info" -> "Info";
            default -> "Note";
        } + ":</strong></p>";
    }

    private static final Pattern ANCHOR = Pattern.compile("<a [^>]*href=\"([^\"]+)\"[^>]*>(.*?)</a>");
    private static final Pattern TAG = Pattern.compile("<[^>]+>");
    private static final Pattern BREAK = Pattern.compile("<(br|/p|/li)[^>]*>");
    private static final Pattern SPACE = Pattern.compile("\\s+");

    private static String inlineMarkdown(String html, boolean cell) {
        if (html.indexOf('<') < 0) return html;
        String s = html.replace("<strong>", "**").replace("</strong>", "**").replace("<b>", "**").replace("</b>", "**")
                .replace("<code>", "`").replace("</code>", "`");
        s = ANCHOR.matcher(s).replaceAll("[$2]($1)");
        if (cell) s = BREAK.matcher(s).replaceAll(" ");
        return TAG.matcher(s).replaceAll("");
    }

    private static String cellText(String html) {
        String c = inlineMarkdown(html, true);
        return SPACE.matcher(c).replaceAll(" ").trim().replace("|", "\\|");
    }

    private static String each(String s, Pattern p, java.util.function.Function<MatchResult, String> f) {
        return p.matcher(s).replaceAll(m -> Matcher.quoteReplacement(f.apply(m)));
    }
}
