package sdlc.selftest;

import static sdlc.selftest.Asserts.check;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import sdlc.check.ChangeHunk;
import sdlc.check.ChangeHunk.Patch;
import sdlc.check.ChangeHunk.Pick;

// The part of a change shown in Exception review: the pick by the smallest ticket, recomputed here by a SHA-256 of the test's own, stays where the
// changed lines stay; what is shown is the lines around the picked line, in a fence the change cannot close.
final class ChangeHunkTests {
    private ChangeHunkTests() {}

    private static final String A = file("src/main/java/a/Search.java", "@@ -41,4 +41,7 @@ public List<Result> search(String query) {",
            "     public List<Result> search(String query) {", "+        if (query == null || query.isBlank()) {", "+            return List.of();", "+        }",
            "         return index.find(query);", "     }", "-    // old", "+    // new");
    private static final String B = file("src/main/java/a/Index.java", "@@ -10,3 +10,3 @@", " class Index {", "-    int size = 0;", "+    int size = 1;", " }")
            + "@@ -30,2 +30,3 @@\n" + " void a() {\n" + "+    b();\n" + " }\n";
    private static final String C = file("src/test/java/a/SearchTest.java", "@@ -1,2 +1,4 @@", " class SearchTest {", "+    @Test void empty() {}", "+    @Test void blank() {}",
            " }");

    static void run() {
        sha();
        pick();
        stable();
        large();
        render();
        binary();
        bytes();
        broken();
    }

    private static String file(String path, String header, String... lines) {
        return "diff --git a/" + path + " b/" + path + "\nindex 1111111..2222222 100644\n--- a/" + path + "\n+++ b/" + path + "\n" + header + "\n" + String.join("\n", lines) + "\n";
    }

    private static void sha() {
        check("change hunk: the test's own SHA-256 is SHA-256", hex(sha256("abc".getBytes(StandardCharsets.UTF_8)))
                .equals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad")
                && hex(sha256(new byte[0])).equals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855")
                && hex(sha256("a".repeat(1000).getBytes(StandardCharsets.UTF_8))).equals("41edece42d63e8d9bf515a9ba6932e1c20cbc9f5a5d134645adb5db1b9737ea3"));
    }

    // The smallest ticket, recomputed: path, sign, text and the count of the same before it in that file, each line of the patch in turn.
    private static String[] expected(String patch, Set<String> skip) {
        String path = null, low = null, line = null;
        Map<String, Integer> seen = new HashMap<>();
        boolean hunk = false;
        for (String l : patch.split("\n")) {
            if (l.startsWith("diff --git ")) {
                path = l.substring(l.indexOf(" b/") + 3);
                hunk = false;
            } else if (l.startsWith("@@")) hunk = true;
            else if (hunk && !skip.contains(path) && (l.startsWith("+") || l.startsWith("-"))) {
                String key = path + "\0" + l.charAt(0) + "\0" + l.substring(1) + "\0";
                int k = seen.merge(key, 1, Integer::sum) - 1;
                String t = hex(sha256((key + k).getBytes(StandardCharsets.UTF_8)));
                if (low == null || t.compareTo(low) < 0) {
                    low = t;
                    line = l;
                }
            }
        }
        return new String[] {low, line};
    }

    private static boolean same(Pick p, String patch, Set<String> skip) {
        String[] e = expected(patch, skip);
        return p != null && p.ticket().equals(e[0]) && p.hunk().lines().get(p.line()).equals(e[1]);
    }

    private static void pick() {
        String patch = A + B + C;
        Patch p = ChangeHunk.parse(patch);
        check("change hunk: the patch is read into its hunks", p.hunks().size() == 4 && p.problem() == null && p.binary().isEmpty()
                && p.hunks().get(0).path().equals("src/main/java/a/Search.java") && p.hunks().get(0).lines().size() == 8 && p.hunks().get(2).newStart() == 30);
        Pick pick = ChangeHunk.pick(p, Set.of());
        check("change hunk: the pick is the line with the smallest SHA-256, recomputed by a second implementation", same(pick, patch, Set.of()));
        check("change hunk: the pick counts the changed lines and the parts", pick.changed() == 10 && pick.parts() == 4);
        check("change hunk: the same patch gives the same pick", ChangeHunk.pick(ChangeHunk.parse(patch), Set.of()).equals(pick));
        String twice = file("x.txt", "@@ -1,2 +1,5 @@", " a", "+same", "+same", "+same", " b");
        check("change hunk: identical lines in one file get tickets of their own", same(ChangeHunk.pick(ChangeHunk.parse(twice), Set.of()), twice, Set.of()));
        String skipped = pick.hunk().path();
        Pick other = ChangeHunk.pick(p, Set.of(skipped));
        check("change hunk: the mandate's own file gets no ticket", other != null && !other.hunk().path().equals(skipped) && same(other, patch, Set.of(skipped)));
        String mandate = file("docs/mandates/fix-search.json", "@@ -0,0 +1,1 @@", "+{}");
        check("change hunk: a change of only the mandate's own file has no pick", ChangeHunk.pick(ChangeHunk.parse(mandate), Set.of("docs/mandates/fix-search.json")) == null
                && ChangeHunk.pick(ChangeHunk.parse(mandate), Set.of()) != null);
    }

    // Nothing but the changed lines moves the pick: not the order of the files, not where a hunk sits, not the blob ids or what git writes after @@.
    private static void stable() {
        Pick first = ChangeHunk.pick(ChangeHunk.parse(A + B + C), Set.of());
        String line = first.hunk().lines().get(first.line());
        for (String order : List.of(C + B + A, B + C + A, C + A + B)) {
            Pick p = ChangeHunk.pick(ChangeHunk.parse(order), Set.of());
            check("change hunk: the pick is the same on reordered files", p.hunk().path().equals(first.hunk().path()) && p.hunk().lines().get(p.line()).equals(line)
                    && p.ticket().equals(first.ticket()) && same(p, order, Set.of()));
        }
        String moved = (A + B + C).replace("@@ -41,4 +41,7 @@ public List<Result> search(String query) {", "@@ -90,4 +97,7 @@")
                .replace("@@ -10,3 +10,3 @@", "@@ -12,3 +12,3 @@ class Index").replace("index 1111111..2222222", "index abcdef0..0fedcba");
        Pick p = ChangeHunk.pick(ChangeHunk.parse(moved), Set.of());
        check("change hunk: the pick is the same where the hunks moved and the blob ids changed", p.ticket().equals(first.ticket()) && p.hunk().lines().get(p.line()).equals(line));
        String one = A + B + C, squash = "From 0123 Mon Sep 17 00:00:00 2001\nSubject: [PATCH] another message\n\n" + one;
        Pick s = ChangeHunk.pick(ChangeHunk.parse(squash), Set.of());
        check("change hunk: a squash or an amended message, which changes no line, changes no pick", s.ticket().equals(first.ticket()));
    }

    // A new file of 2,000 lines is one hunk: what is shown is the 40 lines around the picked line, not its first 40.
    private static void large() {
        List<String> lines = new ArrayList<>();
        for (int i = 0; i < 2000; i++) lines.add("+line " + i + " of a large new file");
        String patch = "diff --git a/big.txt b/big.txt\nnew file mode 100644\nindex 0000000..1111111\n--- /dev/null\n+++ b/big.txt\n@@ -0,0 +1,2000 @@\n"
                + String.join("\n", lines) + "\n";
        Pick p = ChangeHunk.pick(ChangeHunk.parse(patch), Set.of());
        check("change hunk: the picked line of a large file is the smallest SHA-256", same(p, patch, Set.of()));
        check("change hunk: the picked line is far from the top of the large file", p.line() >= ChangeHunk.MAX_LINES);
        List<String> md = ChangeHunk.render(ChangeHunk.parse(patch), p);
        List<String> block = block(md);
        int from = Math.max(0, Math.min(p.line() - 20, 2000 - 40));
        check("change hunk: 40 lines are shown around the picked line", block.size() == 41 && block.contains(lines.get(p.line())) && !block.contains(lines.get(0))
                && block.get(1).equals(lines.get(from)));
        check("change hunk: the header counts the lines shown", block.get(0).equals("@@ -0,0 +" + (from + 1) + ",40 @@"));
        check("change hunk: the reader is told which lines of the part are shown", md.contains("- shown: lines " + (from + 1) + " to " + (from + 40) + " of the part's 2000, around the line the rule picked"));
    }

    // The lines between the fences, the @@ line first.
    private static List<String> block(List<String> md) {
        int open = -1;
        for (int i = 0; i < md.size(); i++) if (md.get(i).startsWith("```") && md.get(i).endsWith("diff")) open = i;
        String fence = md.get(open).substring(0, md.get(open).length() - 4);
        int close = md.subList(open + 1, md.size()).indexOf(fence) + open + 1;
        return close <= open ? List.of() : md.subList(open + 1, close);
    }

    private static void render() {
        List<String> plain = ChangeHunk.render(ChangeHunk.parse(B), ChangeHunk.pick(ChangeHunk.parse(B), Set.of()));
        check("change hunk: the part is said with its file and place", plain.get(0).equals("- file: `src/main/java/a/Index.java`") && plain.get(1).startsWith("- part ")
                && plain.get(1).endsWith("; the change has 3 changed lines") && plain.stream().noneMatch(l -> l.startsWith("- shown")));
        check("change hunk: a short fence where no line has backticks", plain.contains("```diff") && plain.get(plain.size() - 1).equals("```"));
        String header = file("h.txt", "@@ -1,3 +1,3 @@ ### a heading\u001b[31m", " ``````` x", "-a", "+### heading", " end");
        List<String> md = ChangeHunk.render(ChangeHunk.parse(header), ChangeHunk.pick(ChangeHunk.parse(header), Set.of()));
        List<String> block = block(md);
        check("change hunk: the fence is longer than any run of backticks in the lines", md.contains("````````diff") && md.get(md.size() - 1).equals("````````")
                && block.size() == 5);
        check("change hunk: what git writes after @@ is not shown", block.get(0).equals("@@ -1,3 +1,3 @@"));
        check("change hunk: no line becomes a heading", md.stream().noneMatch(l -> l.startsWith("#")) && block.contains("+### heading"));
        String control = file("c.txt", "@@ -1 +1 @@", "-a\u001b[2J‮", "+b\rc\u0000d\te󠁁");
        List<String> shown = block(ChangeHunk.render(ChangeHunk.parse(control), ChangeHunk.pick(ChangeHunk.parse(control), Set.of())));
        check("change hunk: control characters are shown as escapes", shown.contains("-a\\u{1B}[2J\\u{202E}") && shown.contains("+b\\u{D}c\\u{0}d\te\\u{E0041}"));
        check("change hunk: no control character is left", shown.stream().allMatch(l -> l.codePoints().allMatch(c -> c == '\t' || !Character.isISOControl(c) && Character.getType(c) != Character.FORMAT)));
        List<String> many = new ArrayList<>();
        for (int i = 0; i < 41; i++) many.add("+n" + i);
        String fortyOne = file("f.txt", "@@ -0,0 +1,41 @@", many.toArray(new String[0]));
        Pick p = ChangeHunk.pick(ChangeHunk.parse(fortyOne), Set.of());
        List<String> cut = ChangeHunk.render(ChangeHunk.parse(fortyOne), p);
        check("change hunk: 41 lines are cut to 40", block(cut).size() == 41 && block(cut).contains(many.get(p.line())) && cut.stream().anyMatch(l -> l.startsWith("- shown: lines ")));
        String wide = file("w.txt", "@@ -0,0 +1 @@", "+" + "x".repeat(400));
        List<String> w = block(ChangeHunk.render(ChangeHunk.parse(wide), ChangeHunk.pick(ChangeHunk.parse(wide), Set.of())));
        check("change hunk: a long line is cut", w.get(1).equals("+" + "x".repeat(299) + "...") && w.get(0).equals("@@ -0,0 +1,1 @@"));
        String quoted = "diff --git \"a/sp ace\\tq\\303\\251.txt\" \"b/sp ace\\tq\\303\\251.txt\"\nindex 1..2 100644\n--- \"a/sp ace\\tq\\303\\251.txt\"\n"
                + "+++ \"b/sp ace\\tq\\303\\251.txt\"\n@@ -1 +1 @@\n-a\n+b\n";
        Patch q = ChangeHunk.parse(quoted);
        check("change hunk: a quoted path is read as git wrote it", q.hunks().get(0).path().equals("sp ace\tqé.txt"));
        List<String> qmd = ChangeHunk.render(q, ChangeHunk.pick(q, Set.of()));
        check("change hunk: the path is put in a code span", qmd.get(0).equals("- file: `sp ace?qé.txt`"));
        String spaced = "diff --git a/a b.txt b/a b.txt\nnew file mode 100644\nindex 0..1\nBinary files /dev/null and b/a b.txt differ\n";
        check("change hunk: a path with a space is read from the diff line", ChangeHunk.parse(spaced).binary().equals(List.of("a b.txt")));
        String deleted = "diff --git a/gone.txt b/gone.txt\ndeleted file mode 100644\nindex 1..0\n--- a/gone.txt\n+++ /dev/null\n@@ -1,2 +0,0 @@\n-x\n-y\n";
        List<String> d = block(ChangeHunk.render(ChangeHunk.parse(deleted), ChangeHunk.pick(ChangeHunk.parse(deleted), Set.of())));
        check("change hunk: a deleted file is read", d.get(0).equals("@@ -1,2 +0,0 @@") && ChangeHunk.parse(deleted).hunks().get(0).path().equals("gone.txt"));
    }

    // A binary file is listed by name; it is never turned into lines, and it never takes the pick.
    private static void binary() {
        String bin = "diff --git a/img.png b/img.png\nnew file mode 100644\nindex 0000000..1111111\nBinary files /dev/null and b/img.png differ\n";
        Patch only = ChangeHunk.parse(bin);
        check("change hunk: a binary file has no lines and no pick", only.hunks().isEmpty() && only.binary().equals(List.of("img.png")) && ChangeHunk.pick(only, Set.of()) == null);
        List<String> md = ChangeHunk.render(only, null);
        check("change hunk: a binary file is listed by name", md.get(0).equals("No part of the change has a line to show.") && md.contains("- `img.png`"));
        Patch mixed = ChangeHunk.parse(bin + B);
        Pick p = ChangeHunk.pick(mixed, Set.of());
        check("change hunk: beside a binary file the pick is of the text", p.hunk().path().equals("src/main/java/a/Index.java") && same(p, B, Set.of()));
        StringBuilder many = new StringBuilder();
        for (int i = 0; i < 52; i++) many.append(bin.replace("img.png", "img" + i + ".png"));
        List<String> listed = ChangeHunk.render(ChangeHunk.parse(many.toString()), null);
        check("change hunk: at most 50 binary files are named", listed.stream().filter(l -> l.startsWith("- `img")).count() == 50 && listed.contains("- and 2 more"));
    }

    private static void bytes() {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] head = file("latin.txt", "@@ -1 +1 @@", "-caf").getBytes(StandardCharsets.UTF_8);
        out.write(head, 0, head.length - 1);
        out.write(new byte[] {(byte) 0xE9, '\n', '+', 'c', 'a', 'f', (byte) 0xC3, '(', (byte) 0xFF, (byte) 0xFE, '\n'}, 0, 11);
        Patch p = ChangeHunk.parse(out.toByteArray());
        Pick pick = ChangeHunk.pick(p, Set.of());
        List<String> md = ChangeHunk.render(p, pick);
        check("change hunk: bytes that are not UTF-8 are read, not a crash", p.problem() == null && pick != null && p.hunks().get(0).lines().size() == 2
                && md.stream().anyMatch(l -> l.startsWith("-caf�")));
    }

    private static void broken() {
        Patch bad = ChangeHunk.parse("diff --git a/x b/x\n@@ -a +b @@\n+z\n");
        check("change hunk: a header that cannot be read is said, not a crash", bad.problem() != null && bad.problem().startsWith("a hunk header that cannot be read") && bad.hunks().isEmpty());
        Patch cut = ChangeHunk.parse("diff --git a/x b/x\n@@ -1,3 +1,3 @@\n a\n-b\n");
        check("change hunk: a hunk shorter than its header is said", cut.problem() != null && cut.problem().contains("ends before") && cut.hunks().size() == 1);
        Patch none = ChangeHunk.parse("@@ -1 +1 @@\n-a\n+b\n");
        check("change hunk: a hunk without a file is said", none.problem() != null && none.hunks().isEmpty());
        Patch noNewline = ChangeHunk.parse("diff --git a/x b/x\n@@ -1 +1 @@\n-a\n\\ No newline at end of file\n+b\n\\ No newline at end of file\n");
        check("change hunk: the line of no newline at the end is left out", noNewline.problem() == null && noNewline.hunks().get(0).lines().equals(List.of("-a", "+b")));
        check("change hunk: an empty patch has no pick", ChangeHunk.pick(ChangeHunk.parse(""), Set.of()) == null && ChangeHunk.parse(new byte[0]).hunks().isEmpty());
        Patch big = ChangeHunk.parse("diff --git a/x b/x\n@@ -1,99999999999 +1 @@\n-a\n");
        check("change hunk: a count too large to read is said", big.problem() != null);
    }

    // SHA-256 as FIPS 180-4 writes it, apart from the JDK's: the second implementation the pick is checked against.
    private static final int[] K = {
        0x428a2f98, 0x71374491, 0xb5c0fbcf, 0xe9b5dba5, 0x3956c25b, 0x59f111f1, 0x923f82a4, 0xab1c5ed5, 0xd807aa98, 0x12835b01, 0x243185be, 0x550c7dc3,
        0x72be5d74, 0x80deb1fe, 0x9bdc06a7, 0xc19bf174, 0xe49b69c1, 0xefbe4786, 0x0fc19dc6, 0x240ca1cc, 0x2de92c6f, 0x4a7484aa, 0x5cb0a9dc, 0x76f988da,
        0x983e5152, 0xa831c66d, 0xb00327c8, 0xbf597fc7, 0xc6e00bf3, 0xd5a79147, 0x06ca6351, 0x14292967, 0x27b70a85, 0x2e1b2138, 0x4d2c6dfc, 0x53380d13,
        0x650a7354, 0x766a0abb, 0x81c2c92e, 0x92722c85, 0xa2bfe8a1, 0xa81a664b, 0xc24b8b70, 0xc76c51a3, 0xd192e819, 0xd6990624, 0xf40e3585, 0x106aa070,
        0x19a4c116, 0x1e376c08, 0x2748774c, 0x34b0bcb5, 0x391c0cb3, 0x4ed8aa4a, 0x5b9cca4f, 0x682e6ff3, 0x748f82ee, 0x78a5636f, 0x84c87814, 0x8cc70208,
        0x90befffa, 0xa4506ceb, 0xbef9a3f7, 0xc67178f2};

    private static int[] sha256(byte[] msg) {
        int[] h = {0x6a09e667, 0xbb67ae85, 0x3c6ef372, 0xa54ff53a, 0x510e527f, 0x9b05688c, 0x1f83d9ab, 0x5be0cd19};
        int len = ((msg.length + 8) / 64 + 1) * 64;
        byte[] m = new byte[len];
        System.arraycopy(msg, 0, m, 0, msg.length);
        m[msg.length] = (byte) 0x80;
        long bits = (long) msg.length * 8;
        for (int i = 0; i < 8; i++) m[len - 1 - i] = (byte) (bits >>> (8 * i));
        int[] w = new int[64];
        for (int at = 0; at < len; at += 64) {
            for (int t = 0; t < 16; t++) w[t] = (m[at + 4 * t] & 0xff) << 24 | (m[at + 4 * t + 1] & 0xff) << 16 | (m[at + 4 * t + 2] & 0xff) << 8 | m[at + 4 * t + 3] & 0xff;
            for (int t = 16; t < 64; t++) {
                int s0 = Integer.rotateRight(w[t - 15], 7) ^ Integer.rotateRight(w[t - 15], 18) ^ w[t - 15] >>> 3;
                int s1 = Integer.rotateRight(w[t - 2], 17) ^ Integer.rotateRight(w[t - 2], 19) ^ w[t - 2] >>> 10;
                w[t] = w[t - 16] + s0 + w[t - 7] + s1;
            }
            int a = h[0], b = h[1], c = h[2], d = h[3], e = h[4], f = h[5], g = h[6], k = h[7];
            for (int t = 0; t < 64; t++) {
                int t1 = k + (Integer.rotateRight(e, 6) ^ Integer.rotateRight(e, 11) ^ Integer.rotateRight(e, 25)) + (e & f ^ ~e & g) + K[t] + w[t];
                int t2 = (Integer.rotateRight(a, 2) ^ Integer.rotateRight(a, 13) ^ Integer.rotateRight(a, 22)) + (a & b ^ a & c ^ b & c);
                k = g;
                g = f;
                f = e;
                e = d + t1;
                d = c;
                c = b;
                b = a;
                a = t1 + t2;
            }
            h[0] += a;
            h[1] += b;
            h[2] += c;
            h[3] += d;
            h[4] += e;
            h[5] += f;
            h[6] += g;
            h[7] += k;
        }
        return h;
    }

    private static String hex(int[] h) {
        StringBuilder s = new StringBuilder();
        for (int v : h) s.append(String.format("%08x", v));
        return s.toString();
    }
}
