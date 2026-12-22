package sdlc.check;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import sdlc.util.Digests;
import sdlc.util.Fs;
import sdlc.util.GitQuote;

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
    static final String RANGE = "@@ -(\\d{1,9})(?:,(\\d{1,9}))? \\+(\\d{1,9})(?:,(\\d{1,9}))? @@";
    private static final Pattern HEADER = Pattern.compile(RANGE + ".*");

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
        var binary = new LinkedHashSet<String>();
        String problem = null, path = null;
        for (int at = 0, next; at < text.length(); at = next) {
            int end = Fs.lineEnd(text, at);
            next = end + 1;
            String l = text.substring(at, end);
            if (l.startsWith("diff --git ")) path = header(l.substring("diff --git ".length()));
            else if (l.startsWith("--- ") && !l.equals("--- /dev/null") || l.startsWith("+++ ") && !l.equals("+++ /dev/null")) path = side(l.substring(4));
            else if (l.startsWith("Binary files ") && l.endsWith(" differ") || l.equals("GIT binary patch")) {
                if (path != null) binary.add(path);
            } else if (l.startsWith("@@ ")) {
                Matcher m = HEADER.matcher(l);
                if (!m.matches() || path == null) {
                    if (problem == null) problem = "a hunk header that cannot be read: " + PrReport.code(l);
                    continue;
                }
                List<String> lines = new ArrayList<>();
                Body body = readBody(text, next, m, (sign, start, stop, nr) -> lines.add(start == stop ? " " : text.substring(start, stop)));
                next = body.next;
                if (!body.complete && problem == null) problem = "a hunk of " + PrReport.code(path) + " ends before the lines its header counts";
                if (!lines.isEmpty()) hunks.add(new Hunk(path, Integer.parseInt(m.group(1)), body.oldCount, body.newStart, body.newCount, List.copyOf(lines)));
            }
        }
        return new Patch(List.copyOf(hunks), List.copyOf(binary), problem);
    }

    interface Edit {
        void line(char sign, int start, int end, long newLine);
    }

    record Body(int next, boolean complete, int oldCount, int newStart, int newCount) {}

    // Coverage needs only the new line numbers. The spot check needs the text, and resumes at the first line outside a broken hunk.
    static Body readBody(String text, int at, Matcher m, Edit visit) {
        int oldCount = m.group(2) == null ? 1 : Integer.parseInt(m.group(2)), newCount = m.group(4) == null ? 1 : Integer.parseInt(m.group(4));
        int first = Integer.parseInt(m.group(3)), old = oldCount, added = newCount;
        long nr = first;
        while (at < text.length() && (old > 0 || added > 0)) {
            int end = Fs.lineEnd(text, at);
            char sign = at == end ? ' ' : text.charAt(at); // diff.suppressBlankEmpty
            if (sign != '\\') {
                if (sign == ' ' && old > 0 && added > 0) {
                    old--;
                    added--;
                } else if (sign == '-' && old > 0) old--;
                else if (sign == '+' && added > 0) added--;
                else break;
                visit.line(sign, at, end, nr);
                if (sign != '-') nr++;
            }
            at = end + 1;
        }
        return new Body(at, old == 0 && added == 0, oldCount, first, newCount);
    }

    // The smallest ticket of the lines of every file but those of skip (the mandate's own file); null where no line has one.
    public static Pick pick(Patch patch, Collection<String> skip) {
        MessageDigest sha = Digests.sha256();
        Map<String, Integer> seen = new HashMap<>();
        Hunk best = null;
        byte[] low = null;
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
                byte[] t = sha.digest((key + k).getBytes(StandardCharsets.UTF_8));
                if (low == null || java.util.Arrays.compareUnsigned(t, low) < 0) {
                    low = t;
                    best = h;
                    line = i;
                    bestPart = part;
                }
            }
        }
        return best == null ? null : new Pick(best, bestPart, part, changed, line, HexFormat.of().formatHex(low));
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
            int width = 3;
            for (String line : h.lines().subList(from, to)) {
                var value = PrReport.literal(line, MAX_CHARS, true);
                shown.add(value.text());
                width = Math.max(width, value.fence());
            }
            String fence = "`".repeat(width);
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
            if (i == from) {
                oldBefore = oldIn;
                newBefore = newIn;
                oldIn = newIn = 0;
            }
            char sign = h.lines().get(i).charAt(0);
            if (sign != '+') oldIn++;
            if (sign != '-') newIn++;
        }
        return "@@ -" + range(h.oldStart(), h.oldCount(), oldBefore, oldIn) + " +" + range(h.newStart(), h.newCount(), newBefore, newIn) + " @@";
    }

    // As git counts: a side with no line in the window starts at the line before it.
    private static String range(int start, int count, int before, int in) {
        int first = count == 0 ? start : start + before - (in > 0 ? 0 : 1);
        return first + "," + in;
    }

    // The path of "diff --git a/P b/P": with --no-renames both sides name one path, so a path with spaces splits at its middle.
    private static String header(String rest) {
        if (rest.startsWith("\"")) return strip(GitQuote.hunkPath(rest));
        int n = rest.length();
        if (n % 2 != 0) {
            String a = rest.substring(0, n / 2), b = rest.substring(n / 2 + 1);
            if (a.length() > 2 && b.length() > 2 && a.substring(2).equals(b.substring(2))) return a.substring(2);
        }
        return rest;
    }

    private static String side(String name) {
        if (name.startsWith("\"")) return strip(GitQuote.hunkPath(name));
        int tab = name.indexOf('\t');
        return strip(tab < 0 ? name : name.substring(0, tab));
    }

    private static String strip(String p) {
        return p.length() > 2 && p.charAt(1) == '/' ? p.substring(2) : p;
    }
}
