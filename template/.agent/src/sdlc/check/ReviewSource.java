package sdlc.check;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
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
        if (file.length() > 512 || !file.matches(".*\\.(java|[cm]?js)") || !ReviewPlan.source(file)) {
            throw new UsageException("Select a regular Java or JavaScript production source inside the repository.");
        }
        Path source = ReviewPlan.regular(project.resolve(file), "review source");
        boolean java = file.endsWith(".java");
        String raw = ReviewPlan.read(source, MAX_SOURCE);
        String code = mask(raw, java);
        if (faults) {
            out.println(Json.write(code == null ? List.of() : suggest(file, raw, code, java)));
        } else if (code == null) {
            out.println("Complexity hints unavailable for this lexical form. Review the loops manually.");
        } else {
            hints(lf(raw), lf(code), out);
        }
    }

    private static List<Map<String, String>> suggest(String file, String raw, String code, boolean java) {
        var matches = OPERATOR.matcher(code);
        var suggestions = new ArrayList<Map<String, String>>();
        while (matches.find()) {
            String original = matches.group();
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

    private static String lf(String source) {
        return source.replace("\r\n", "\n").replace('\r', '\n');
    }

    private static void hints(String raw, String code, PrintStream out) {
        var matcher = WORK.matcher(code);
        var blocks = new ArrayList<Integer>();
        var headers = new HashMap<String, Integer>();
        int loop = 0, line = 1, pos = 0, hints = 0;
        while (matcher.find() && hints < MAX_HINTS) {
            String token = matcher.group();
            while (pos < matcher.start()) if (code.charAt(pos++) == '\n') line++;
            if (token.equals("}")) {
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

    // Preserve offsets and lines, hide literal/comment content, and decline lexical forms we cannot classify.
    private static String mask(String raw, boolean java) {
        if (java && raw.contains("\\u")) return null;
        char[] code = raw.toCharArray();
        for (int at = 0; at < code.length;) {
            char ch = code[at];
            int end = at + 1;
            if (raw.startsWith("//", at)) {
                int newline = raw.indexOf('\n', at);
                int carriage = raw.indexOf('\r', at);
                end = newline < 0 ? code.length : newline;
                if (carriage >= 0) end = Math.min(end, carriage);
            } else if (raw.startsWith("/*", at)) {
                int close = raw.indexOf("*/", at + 2);
                if (close < 0) return null;
                end = close + 2;
            } else if (ch == '"' || ch == '\'') {
                String quote = java && raw.startsWith("\"\"\"", at) ? "\"\"\"" : String.valueOf(ch);
                end = quoted(raw, at, quote);
                if (end < 0) return null;
            } else {
                // A slash can start a regex and a template can contain nested expressions.
                if (!java && (ch == '/' || ch == '`')) return null;
                at = end;
                continue;
            }
            while (at < end) {
                if (code[at] != '\n' && code[at] != '\r') code[at] = ' ';
                at++;
            }
        }
        return new String(code);
    }

    private static int quoted(String raw, int at, String quote) {
        for (int i = at + quote.length(); i < raw.length(); i++) {
            if (raw.startsWith(quote, i)) return i + quote.length();
            if (raw.charAt(i) == '\\') i++;
        }
        return -1;
    }
}
