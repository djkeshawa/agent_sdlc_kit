package sdlc.util;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class Glob {
    // First required literal, before any alternatives. A slash in **/ need not be present.
    private static final Pattern LITERAL = Pattern.compile("^[*/?]*+([^/*?{]++)");
    private static final Map<String, Rule> CACHE = new ConcurrentHashMap<>();

    private Glob() {}

    public static boolean any(List<String> globs, String path) {
        String p = normalize(path);
        for (String g : globs) {
            Rule rule = CACHE.computeIfAbsent(g, Glob::compile);
            if (rule.possible(p) && rule.pattern().matcher(p).matches()) return true;
        }
        return false;
    }

    /** For a single sequential scan. Reuse matchers across paths, keeping the same short-circuit order as any(). */
    public static Predicate<String> matching(List<String> globs) {
        Rule[] rules = new Rule[globs.size()];
        Matcher[] matchers = new Matcher[rules.length];
        return path -> {
            String p = normalize(path);
            for (int i = 0; i < rules.length; i++) {
                Rule r = rules[i];
                if (r == null) rules[i] = r = CACHE.computeIfAbsent(globs.get(i), Glob::compile);
                if (r.folder != null) {
                    if (p.endsWith(r.required) || p.contains(r.folder)) return true;
                } else if (r.possible(p)) {
                    if (matchers[i] == null) matchers[i] = r.pattern.matcher("");
                    if (matchers[i].reset(p).matches()) return true;
                }
            }
            return false;
        };
    }

    public static String normalize(String path) {
        String p = path.replace('\\', '/');
        return p.startsWith("./") ? p.substring(2) : p;
    }

    private record Rule(Pattern pattern, String required, boolean prefix, String folder) {
        boolean possible(String path) {
            return prefix ? path.startsWith(required) : path.contains(required);
        }
    }

    // DOTALL: ** takes a line break in a name as * does. Without it src/** would not take src/a<LF>b.java, while *.java does.
    private static Rule compile(String glob) {
        String s = normalize(glob);
        if (s.endsWith("/**")) s = s.substring(0, s.length() - 3);
        Matcher literal = LITERAL.matcher(s);
        String required = literal.find() ? literal.group(1) : "";
        // **/*suffix can match the last component or an ancestor. Keep the regex for partial surrogate pairs.
        String folder = glob.equals("**/*" + required) && required.chars().allMatch(c -> c < 128) ? required + "/" : null;
        return new Rule(translate(s, false), required, s.startsWith(required), folder);
    }

    // A file named by a project glob. No implicit descendants or normalization. Reject unknown syntax.
    public static Pattern filePattern(String glob) {
        return translate(glob, true);
    }

    private static Pattern translate(String s, boolean file) {
        StringBuilder re = new StringBuilder();
        int braces = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (s.startsWith("**/", i)) {
                re.append(file ? "(?:[^/]*/)*" : "(?:.*/)?");
                i += 2;
            } else if (s.startsWith("**", i)) {
                re.append(".*");
                i++;
            } else if (c == '*') re.append("[^/]*");
            else if (!file && c == '?') re.append("[^/]");
            else if (c == '{') {
                braces++;
                re.append("(?:");
            } else if (c == '}' && braces > 0) {
                braces--;
                re.append(')');
            } else if (c == ',' && braces > 0) re.append('|');
            else if (file && "?[](){}!".indexOf(c) >= 0) return null;
            else re.append(Pattern.quote(String.valueOf(c)));
        }
        if (file) return braces == 0 ? Pattern.compile(re.toString()) : null;
        return Pattern.compile(re + "(?:/.*)?", Pattern.DOTALL);
    }
}
