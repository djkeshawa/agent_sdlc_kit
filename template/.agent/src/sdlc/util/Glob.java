package sdlc.util;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class Glob {
    private static final Map<String, Pattern> CACHE = new ConcurrentHashMap<>();

    private Glob() {}

    public static boolean any(List<String> globs, String path) {
        String p = normalize(path);
        for (String g : globs) if (compile(g).matcher(p).matches()) return true;
        return false;
    }

    /** For a single sequential scan. Reuse matchers across paths, keeping the same short-circuit order as any(). */
    public static Predicate<String> matching(List<String> globs) {
        Matcher[] matchers = new Matcher[globs.size()];
        return path -> {
            String p = normalize(path);
            for (int i = 0; i < matchers.length; i++) {
                if (matchers[i] == null) matchers[i] = compile(globs.get(i)).matcher("");
                if (matchers[i].reset(p).matches()) return true;
            }
            return false;
        };
    }

    public static String normalize(String path) {
        String p = path.replace('\\', '/');
        return p.startsWith("./") ? p.substring(2) : p;
    }

    static Pattern compile(String glob) {
        return CACHE.computeIfAbsent(glob, Glob::toRegex);
    }

    // DOTALL: ** takes a line break in a name as * does. Without it src/** would not take src/a<LF>b.java, while *.java does.
    private static Pattern toRegex(String glob) {
        String s = normalize(glob);
        if (s.endsWith("/**")) s = s.substring(0, s.length() - 3);
        StringBuilder re = new StringBuilder();
        int braces = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '*' && i + 1 < s.length() && s.charAt(i + 1) == '*') {
                boolean slash = i + 2 < s.length() && s.charAt(i + 2) == '/';
                re.append(slash ? "(?:.*/)?" : ".*");
                i += slash ? 2 : 1;
            } else if (c == '*') {
                re.append("[^/]*");
            } else if (c == '?') {
                re.append("[^/]");
            } else if (c == '{') {
                braces++;
                re.append("(?:");
            } else if (c == '}' && braces > 0) {
                braces--;
                re.append(')');
            } else if (c == ',' && braces > 0) {
                re.append('|');
            } else {
                re.append(Pattern.quote(String.valueOf(c)));
            }
        }
        return Pattern.compile(re + "(?:/.*)?", Pattern.DOTALL);
    }
}
