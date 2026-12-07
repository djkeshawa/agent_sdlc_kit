package sdlc.check;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

// One part of a change, picked by a rule that reads none of the verdict. Every added or removed line gets a ticket, SHA-256 of its path, its sign,
// its text and how many lines of the same path, sign and text came before it in that file; the line with the smallest ticket is picked, and the
// lines around it in its hunk are shown. Nothing of the commits counts (not their ids, messages or order), nor where a file or a line sits in the
// patch, so a rerun, a squash, an amended message or another order of files shows the same line; a hunk with more changed lines is picked more
// often. It is a spot check, not proof: anyone who knows the rule can add a line to move the pick.
// The caller reads the patch with git diff --unified=3 --inter-hunk-context=0 --no-color --no-ext-diff --no-textconv --no-renames
// --ignore-submodules=none --src-prefix=a/ --dst-prefix=b/ and -c core.quotePath=false -c diff.algorithm=myers, without --text: a binary
// file is never turned into lines, it is listed by name.
public final class ChangeHunk {
    private ChangeHunk() {}

    public static final int MAX_LINES = 40;
    public static final int MAX_CHARS = 300;
    public static final int MAX_BINARY = 50;
    private static final Pattern HEADER = Pattern.compile("@@ -(\\d{1,9})(?:,(\\d{1,9}))? \\+(\\d{1,9})(?:,(\\d{1,9}))? @@.*");

    // lines: each with its sign (' ', '-' or '+') first; the "\ No newline at end of file" lines are left out.
    public record Hunk(String path, int oldStart, int oldCount, int newStart, int newCount, List<String> lines) {}

    // problem: what of the patch could not be read, else null.
    public record Patch(List<Hunk> hunks, List<String> binary, String problem) {}

    // part: the hunk's place among the parts, from 1. changed: the lines that got a ticket. line: the picked line's place in the hunk's lines.
    public record Pick(Hunk hunk, int part, int parts, int changed, int line, String ticket) {}

    // Bytes that are not UTF-8 become U+FFFD; nothing of them stops the parse.
    public static Patch parse(byte[] bytes) {
        return parse(new String(bytes, StandardCharsets.UTF_8));
    }

    public static Patch parse(String text) {
        List<Hunk> hunks = new ArrayList<>();
        List<String> binary = new ArrayList<>();
        String problem = null, path = null;
        // an empty line is a context line (diff.suppressBlankEmpty writes it so), but not the end after the last line break
        String[] all = text.split("\n", -1);
        int end = text.endsWith("\n") ? all.length - 1 : all.length;
        for (int i = 0; i < end; i++) {
            String l = all[i];
            if (l.startsWith("diff --git ")) path = header(l.substring("diff --git ".length()));
            else if (l.startsWith("--- ") && !l.equals("--- /dev/null") || l.startsWith("+++ ") && !l.equals("+++ /dev/null")) path = side(l.substring(4));
            else if (l.startsWith("Binary files ") && l.endsWith(" differ") || l.equals("GIT binary patch")) {
                if (path != null && !binary.contains(path)) binary.add(path);
            } else if (l.startsWith("@@ ")) {
                Matcher m = HEADER.matcher(l);
                if (!m.matches() || path == null) {
                    problem = problem != null ? problem : "a hunk header that cannot be read: " + PrReport.code(l);
                    continue;
                }
                int oldStart = Integer.parseInt(m.group(1)), oldCount = m.group(2) == null ? 1 : Integer.parseInt(m.group(2));
                int newStart = Integer.parseInt(m.group(3)), newCount = m.group(4) == null ? 1 : Integer.parseInt(m.group(4));
                int oldLeft = oldCount, newLeft = newCount;
                List<String> lines = new ArrayList<>();
                while ((oldLeft > 0 || newLeft > 0) && i + 1 < end) {
                    String h = all[i + 1];
                    char sign = h.isEmpty() ? ' ' : h.charAt(0);
                    if (sign == '\\') {
                        i++;
                        continue;
                    }
                    if (sign == ' ' && oldLeft > 0 && newLeft > 0) {
                        oldLeft--;
                        newLeft--;
                    } else if (sign == '-' && oldLeft > 0) oldLeft--;
                    else if (sign == '+' && newLeft > 0) newLeft--;
                    else break;
                    lines.add(h.isEmpty() ? " " : h);
                    i++;
                }
                if (oldLeft > 0 || newLeft > 0) problem = problem != null ? problem : "a hunk of " + PrReport.code(path) + " ends before the lines its header counts";
                if (!lines.isEmpty()) hunks.add(new Hunk(path, oldStart, oldCount, newStart, newCount, List.copyOf(lines)));
            }
        }
        return new Patch(List.copyOf(hunks), List.copyOf(binary), problem);
    }

    // The smallest ticket of the lines of every file but those of skip (the mandate's own file); null where no line has one.
    public static Pick pick(Patch patch, Collection<String> skip) {
        MessageDigest sha = sha256();
        Map<String, Integer> seen = new HashMap<>();
        Hunk best = null;
        String low = null;
        int line = -1, part = 0, bestPart = 0, changed = 0;
        for (Hunk h : patch.hunks()) {
            if (skip.contains(h.path())) continue;
            boolean any = false;
            for (int i = 0; i < h.lines().size(); i++) {
                String l = h.lines().get(i);
                char sign = l.charAt(0);
                if (sign != '+' && sign != '-') continue;
                if (!any) part++;
                any = true;
                changed++;
                String key = h.path() + "\0" + sign + "\0" + l.substring(1) + "\0";
                int k = seen.merge(key, 1, Integer::sum) - 1;
                String t = HexFormat.of().formatHex(sha.digest((key + k).getBytes(StandardCharsets.UTF_8)));
                if (low == null || t.compareTo(low) < 0) {
                    low = t;
                    best = h;
                    line = i;
                    bestPart = part;
                }
            }
        }
        return best == null ? null : new Pick(best, bestPart, part, changed, line, low);
    }

    // The picked part as Markdown: its file and place, then at most MAX_LINES lines around the picked line in a fence that no line can close; and
    // the binary files by name.
    public static List<String> render(Patch patch, Pick pick) {
        List<String> md = new ArrayList<>();
        if (pick == null) md.add("No part of the change has a line to show.");
        else {
            Hunk h = pick.hunk();
            int size = h.lines().size(), from = Math.max(0, Math.min(pick.line() - MAX_LINES / 2, size - MAX_LINES)), to = Math.min(size, from + MAX_LINES);
            md.add("- file: " + PrReport.code(h.path()));
            md.add("- part " + pick.part() + " of " + pick.parts() + "; the change has " + pick.changed() + " changed line" + (pick.changed() == 1 ? "" : "s"));
            if (to - from < size) md.add("- shown: lines " + (from + 1) + " to " + to + " of the part's " + size + ", around the line the rule picked");
            md.add("");
            List<String> shown = new ArrayList<>();
            for (String l : h.lines().subList(from, to)) shown.add(clean(l));
            int longest = 2;
            for (String l : shown) {
                int run = 0;
                for (int i = 0; i < l.length(); i++) {
                    run = l.charAt(i) == '`' ? run + 1 : 0;
                    longest = Math.max(longest, run);
                }
            }
            String fence = "`".repeat(longest + 1);
            md.add(fence + "diff");
            md.add(window(h, from, to));
            md.addAll(shown);
            md.add(fence);
        }
        if (!patch.binary().isEmpty()) {
            md.add("");
            md.add("Binary files, which are not shown as lines:");
            md.add("");
            for (String b : patch.binary().subList(0, Math.min(patch.binary().size(), MAX_BINARY))) md.add("- " + PrReport.code(b));
            if (patch.binary().size() > MAX_BINARY) md.add("- and " + (patch.binary().size() - MAX_BINARY) + " more");
        }
        return md;
    }

    // The hunk header of the lines shown, with both counts and nothing after the second @@: what git writes there is a line of the file.
    private static String window(Hunk h, int from, int to) {
        int oldBefore = 0, newBefore = 0, oldIn = 0, newIn = 0;
        for (int i = 0; i < to; i++) {
            char sign = h.lines().get(i).charAt(0);
            boolean old = sign != '+', now = sign != '-';
            if (i < from) {
                oldBefore += old ? 1 : 0;
                newBefore += now ? 1 : 0;
            } else {
                oldIn += old ? 1 : 0;
                newIn += now ? 1 : 0;
            }
        }
        return "@@ -" + start(h.oldStart(), h.oldCount(), oldBefore, oldIn) + "," + oldIn + " +" + start(h.newStart(), h.newCount(), newBefore, newIn) + "," + newIn + " @@";
    }

    // As git counts: a side with no line in the window starts at the line before it.
    private static int start(int start, int count, int before, int in) {
        if (count == 0) return start;
        return in > 0 ? start + before : start + before - 1;
    }

    // At most MAX_CHARS characters, and every character that is not printed as an escape: none of the change's text can act on the page.
    private static String clean(String line) {
        String t = line.codePointCount(0, line.length()) > MAX_CHARS ? line.substring(0, line.offsetByCodePoints(0, MAX_CHARS)) + "..." : line;
        StringBuilder out = new StringBuilder(t.length());
        t.codePoints().forEach(c -> {
            if (c != '\t' && sdlc.util.SafeOut.unprintable(c)) out.append("\\u{").append(Integer.toHexString(c).toUpperCase(java.util.Locale.ROOT)).append('}');
            else out.appendCodePoint(c);
        });
        return out.toString();
    }

    // The path of "diff --git a/P b/P": with --no-renames both sides name one path, so a path with spaces splits at its middle.
    private static String header(String rest) {
        if (rest.startsWith("\"")) {
            int end = quoted(rest);
            return strip(unquote(rest.substring(0, end)));
        }
        int n = rest.length();
        if (n % 2 != 0) {
            String a = rest.substring(0, n / 2), b = rest.substring(n / 2 + 1);
            if (a.length() > 2 && b.length() > 2 && a.substring(2).equals(b.substring(2))) return a.substring(2);
        }
        return rest;
    }

    private static String side(String name) {
        String p = name.startsWith("\"") ? unquote(name.substring(0, quoted(name))) : name;
        int tab = name.startsWith("\"") ? -1 : p.indexOf('\t');
        return strip(tab < 0 ? p : p.substring(0, tab));
    }

    private static String strip(String p) {
        return p.length() > 2 && p.charAt(1) == '/' ? p.substring(2) : p;
    }

    // The end of a name git put in double quotes, after its closing quote.
    private static int quoted(String s) {
        for (int i = 1; i < s.length(); i++) {
            if (s.charAt(i) == '\\') i++;
            else if (s.charAt(i) == '"') return i + 1;
        }
        return s.length();
    }

    // A name as git quotes it: C escapes, and octal for the bytes of a character that is not ASCII.
    private static String unquote(String q) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int end = q.length() > 1 && q.endsWith("\"") ? q.length() - 1 : q.length();
        for (int i = 1; i < end; i++) {
            if (q.charAt(i) == '\\' && i + 3 < end && octal(q, i + 1)) {
                out.write(Integer.parseInt(q.substring(i + 1, i + 4), 8) & 0xff);
                i += 3;
                continue;
            }
            if (q.charAt(i) == '\\' && i + 1 < end) {
                int e = "abtnvfr".indexOf(q.charAt(++i));
                if (e >= 0) {
                    out.write(new byte[] {7, 8, 9, 10, 11, 12, 13}[e]);
                    continue;
                }
            }
            int c = q.codePointAt(i);
            byte[] b = new String(Character.toChars(c)).getBytes(StandardCharsets.UTF_8);
            out.write(b, 0, b.length);
            i += Character.charCount(c) - 1;
        }
        return out.toString(StandardCharsets.UTF_8);
    }

    private static boolean octal(String s, int at) {
        if (at + 3 > s.length()) return false;
        for (int i = at; i < at + 3; i++) if (s.charAt(i) < '0' || s.charAt(i) > '7') return false;
        return true;
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
