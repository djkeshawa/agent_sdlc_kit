package sdlc.check;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import sdlc.core.UsageException;
import sdlc.util.Json;

/** Bounded lexical review of explicitly selected, regular production source. */
final class ReviewSource {
    private static final int MAX_SOURCE = 256 * 1024;
    private static final int MAX_HINTS = 20;
    private static final Pattern OPERATOR = Pattern.compile("(?<![!<>=])(?:<=|>=|===|!==)(?![=<>])");
    private static final Pattern WORK = Pattern.compile("(?<!\\.)\\b(?:for|while)\\s*\\(|\\bdo\\s*\\{|[{}]"
            + "|\\.\\s*(?:sort|sorted|filter|find|findIndex|indexOf|includes|some|every|reduce|forEach)\\s*\\(");

    private ReviewSource() {}

    static void run(Path project, String file, boolean faults, PrintStream out) throws IOException {
        String why = file.length() > 512 ? "a path longer than 512 characters"
                : !file.matches(".*\\.(java|[cm]?js)") ? "not a supported file type" : ReviewPlan.notSource(file);
        if (why != null) {
            throw new UsageException("Not a production source (" + why + "). Select a regular Java or JavaScript production source inside the repository.");
        }
        Path source = ReviewPlan.inside(project, file, "review source");
        boolean java = file.endsWith(".java");
        String raw = ReviewPlan.read(source, MAX_SOURCE);
        Masked code = mask(raw, java, !faults);
        if (faults) {
            out.println(Json.write(code == null ? List.of() : suggest(file, raw, code.text(), java)));
        } else if (code == null) {
            out.println("Complexity hints unavailable for this lexical form. Review the loops manually.");
        } else {
            hints(lf(raw, java), lf(code.text(), java), code.partial(), out);
        }
    }

    private static List<Map<String, String>> suggest(String file, String raw, String code, boolean java) {
        var matches = OPERATOR.matcher(code);
        var suggestions = new ArrayList<Map<String, String>>();
        var seen = new HashSet<String>();
        while (matches.find()) {
            String original = matches.group();
            if (!seen.add(original)) continue;
            String replacement = switch (original) {
                case "<=" -> "<";
                case ">=" -> ">";
                case "===" -> java ? "" : "!==";
                case "!==" -> java ? "" : "===";
                default -> "";
            };
            if (!replacement.isEmpty() && raw.indexOf(original) == raw.lastIndexOf(original)) {
                suggestions.add(Map.of("file", file, "find", original, "replace", replacement));
            }
        }
        return suggestions;
    }

    private static String lf(String source, boolean java) {
        String lines = source.replace("\r\n", "\n").replace('\r', '\n');
        return java ? lines : lines.replace('\u2028', '\n').replace('\u2029', '\n');
    }

    private static void hints(String raw, String code, boolean partial, PrintStream out) {
        if (partial) {
            out.println("Best-effort JavaScript hints. Ambiguous spans were skipped; check the indicated lines manually.");
        }
        var matcher = WORK.matcher(code);
        var blocks = new ArrayList<Integer>();
        var headers = new HashMap<String, Integer>();
        int loop = 0, line = 1, pos = 0, hints = 0;
        while (matcher.find() && hints < MAX_HINTS) {
            String token = matcher.group();
            while (pos < matcher.start()) if (code.charAt(pos++) == '\n') line++;
            if (partial && !token.startsWith(".")) {
                if (token.startsWith("do") || token.endsWith("(") && loopBrace(code, matcher.end()) >= 0) {
                    out.println("Line " + line + " | possible braced loop");
                    hints++;
                }
            } else if (token.equals("}")) {
                if (!blocks.isEmpty()) loop = blocks.remove(blocks.size() - 1);
            } else if (token.equals("{")) {
                blocks.add(loop);
            } else if (token.charAt(0) != '.') {
                boolean postTest = token.startsWith("do");
                int brace = postTest ? matcher.end() - 1 : loopBrace(code, matcher.end());
                if (brace < 0) continue;
                if (loop != 0) {
                    out.println("Line " + line + " | loop inside a braced loop from line " + loop);
                    hints++;
                }
                if (!postTest && hints < MAX_HINTS) {
                    String header = raw.substring(matcher.start(), brace).stripTrailing();
                    Integer earlier = headers.putIfAbsent(header, line);
                    if (earlier != null) {
                        out.println("Line " + line + " | same loop header as line " + earlier + "; check repeated work");
                        hints++;
                    }
                }
                blocks.add(loop);
                loop = line;
                matcher.region(brace + 1, code.length());
            } else {
                boolean sort = token.matches("\\.\\s*sort(?:ed)?\\s*\\(");
                out.println("Line " + line + " | potential " + (sort ? "sort" : "collection scan")
                        + (loop == 0 ? "" : " inside the loop from line " + loop));
                hints++;
            }
        }
        if (hints == MAX_HINTS) out.println("Stopped after " + MAX_HINTS + " hints.");
        if (hints == 0) out.println("No matching loop, sort or scan hints.");
        out.println("Lexical hints only. Check the called APIs, loop bounds and whether an input can repeat the work.");
        out.println("Try dense inputs, many equal keys and late matches or misses. Measure N, 2N and 4N with the same runner and machine.");
    }

    private static int loopBrace(String code, int start) {
        int depth = 1, end = Math.min(code.length(), start + 512);
        for (int i = start; i < end; i++) {
            char ch = code.charAt(i);
            if (ch == '(') depth++;
            if (ch == ')' && --depth == 0) {
                while (++i < end && Character.isWhitespace(code.charAt(i))) {
                    // Find the first token after the loop header.
                }
                return i < end && code.charAt(i) == '{' ? i : -1;
            }
            if (ch == '{' || ch == '}') return -1;
        }
        return -1;
    }

    private record Masked(String text, boolean partial) {}

    // Preserve offsets, including those inside multiline comments and literals.
    // A null result means the caller cannot safely identify code on each line.
    static String codeOnly(String raw, boolean java) {
        Masked code = mask(raw, java, false);
        return code == null ? null : code.text();
    }

    // Only for selecting extra advisory pairs. Recover past masked division and
    // regex lines where possible. Never use this to split or rewrite an edit.
    static String linkHints(String raw) {
        Masked masked = mask(raw, false, true, true);
        return masked == null ? null : masked.text();
    }

    // Strict mutation discovery declines ambiguous syntax. Hints may recover at a safe lexical boundary.
    private static Masked mask(String raw, boolean java, boolean bestEffort) {
        return mask(raw, java, bestEffort, false);
    }

    private static Masked mask(String raw, boolean java, boolean bestEffort, boolean links) {
        if (java && raw.contains("\\u")) return null;
        char[] code = raw.toCharArray();
        boolean partial = false;
        for (int at = 0; at < code.length;) {
            char ch = code[at];
            int end = at + 1;
            if (raw.startsWith("//", at)) {
                end = lineEnd(raw, at + 2, java);
            } else if (raw.startsWith("/*", at)) {
                int close = raw.indexOf("*/", at + 2);
                if (close < 0) return null;
                end = close + 2;
            } else if (ch == '"' || ch == '\'') {
                String quote = java && raw.startsWith("\"\"\"", at) ? "\"\"\"" : String.valueOf(ch);
                end = quoted(raw, at, quote);
                if (end < 0) return null;
            } else if (!java && (ch == '/' || ch == '`')) {
                if (!bestEffort) return null;
                partial = true;
                end = ch == '/' ? slashEnd(raw, at + 1) : quoted(raw, at, "`");
                if (end < 0 && links && ch == '`') end = simpleTemplateEnd(raw, at + 1);
                if (end < 0) end = code.length;
            } else {
                at = end;
                continue;
            }
            while (at < end) {
                if (!lineBreak(code[at], java)) code[at] = ' ';
                at++;
            }
        }
        return new Masked(new String(code), partial);
    }

    private static boolean lineBreak(char ch, boolean java) {
        return ch == '\n' || ch == '\r' || !java && (ch == '\u2028' || ch == '\u2029');
    }

    private static int lineEnd(String raw, int at, boolean java) {
        while (at < raw.length() && !lineBreak(raw.charAt(at), java)) at++;
        return at;
    }

    // Neither regex literals nor division span raw line breaks. If this line also
    // contains a possible multiline opener, there is no safe place to resume.
    private static int slashEnd(String raw, int at) {
        for (; at < raw.length() && !lineBreak(raw.charAt(at), false); at++) {
            char ch = raw.charAt(at);
            if (ch == '\'' || ch == '"' || ch == '`' || raw.startsWith("/*", at)) return raw.length();
        }
        return at;
    }

    // Mask the whole template, expressions included. Give up on nested
    // templates, blocks, comments or a possible regex in an interpolation.
    private static int simpleTemplateEnd(String raw, int at) {
        boolean expression = false;
        for (int i = at; i < raw.length(); i++) {
            char ch = raw.charAt(i);
            if (lineBreak(ch, false)) return -1;
            if (!expression) {
                if (ch == '`') return i + 1;
                if (ch == '\\') i++;
                else if (raw.startsWith("$" + "{", i)) {
                    expression = true;
                    i++;
                }
            } else if (ch == '}') expression = false;
            else if (ch == '`' || ch == '{' || ch == '\\') return -1;
            else if (ch == '"' || ch == '\'') {
                int end = quoted(raw, i, String.valueOf(ch));
                if (end < 0) return -1;
                i = end - 1;
            } else if (ch == '/') {
                // Accept only the unambiguous division of an operand by a number.
                int left = i - 1, right = i + 1;
                while (left >= at && raw.charAt(left) == ' ') left--;
                while (right < raw.length() && raw.charAt(right) == ' ') right++;
                if (left < at || !Character.isJavaIdentifierPart(raw.charAt(left))
                        || right == raw.length() || !Character.isDigit(raw.charAt(right))) return -1;
            }
        }
        return -1;
    }

    private static int quoted(String raw, int at, String quote) {
        for (int i = at + quote.length(); i < raw.length(); i++) {
            if (quote.equals("`") && raw.startsWith("$" + "{", i)) return -1;
            if (raw.startsWith(quote, i)) return i + quote.length();
            if (raw.charAt(i) == '\\') i++;
        }
        return -1;
    }
}
