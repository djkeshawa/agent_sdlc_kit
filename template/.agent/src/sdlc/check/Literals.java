package sdlc.check;

import java.util.ArrayDeque;

// The build-file reader stops ordinary strings and regexes at newlines and consumes regex flags.
// The test-switch reader accepts triple quotes and keeps scanning across lines.
enum Literals {
    BUILD, TEST;

    static final int UNCLOSED = -2;

    int regexEnd(CharSequence s, int at) {
        boolean inClass = false;
        for (int i = at + 1; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\') i++;
            else if (c == '\n' && this == BUILD) return UNCLOSED;
            else if (c == '[') inClass = true;
            else if (c == ']') inClass = false;
            else if (c == '/' && !inClass) {
                if (this == BUILD) while (i + 1 < s.length() && Character.isLetter(s.charAt(i + 1))) i++;
                return i + 1;
            }
        }
        return UNCLOSED;
    }

    int stringEnd(CharSequence s, int at) {
        if (s.charAt(at) != '`') return quoted(s, at);
        // Depth zero is template text. Each nested template saves the brace depth of its enclosing expression.
        var parents = new ArrayDeque<Integer>();
        int depth = 0;
        for (int i = at + 1; i < s.length(); i++) {
            char c = s.charAt(i);
            if (depth == 0) {
                if (c == '\\') i++;
                else if (c == '`') {
                    if (parents.isEmpty()) return i + 1;
                    depth = parents.pop();
                } else if (c == '$' && i + 1 < s.length() && s.charAt(i + 1) == '{') {
                    depth = 1;
                    i++;
                }
            } else if (c == '{') depth++;
            else if (c == '}') depth--;
            else if (c == '\'' || c == '"') i = quoted(s, i) - 1;
            else if (c == '`') {
                parents.push(depth);
                depth = 0;
            }
        }
        return s.length();
    }

    private int quoted(CharSequence s, int at) {
        char q = s.charAt(at);
        if (this == TEST && at + 2 < s.length() && s.charAt(at + 1) == q && s.charAt(at + 2) == q) {
            int end = indexOf(s, String.valueOf(q).repeat(3), at + 3);
            return end < 0 ? s.length() : end + 3;
        }
        for (int i = at + 1; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\') i++;
            else if (c == q) return i + 1;
            else if (c == '\n' && this == BUILD) return i;
        }
        return s.length();
    }

    static int indexOf(CharSequence s, String text, int from) {
        int n = s.length(), m = text.length();
        outer:
        for (int i = Math.max(0, from); i + m <= n; i++) {
            for (int k = 0; k < m; k++) if (s.charAt(i + k) != text.charAt(k)) continue outer;
            return i;
        }
        return -1;
    }
}
