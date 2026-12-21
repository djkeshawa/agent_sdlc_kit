package sdlc.selftest;

import static sdlc.selftest.Asserts.check;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import sdlc.core.Config;
import sdlc.util.Yaml;

// The kit's YAML reader reads a file as a YAML 1.2 reader does (npm yaml 2.9 read each of these the same, or refused it), or refuses it with the line.
final class YamlTests {
    private YamlTests() {}

    static void run() {
        escapes();
        comments();
        markers();
        quotesOverLines();
        nodes();
        blocks();
        keys();
        values();
        flows();
        signs();
        wideBlanks();
        farSigns();
        limits();
        documents();
        unbrokenEnd();
        check("yaml: a refusal is the rules file's one-line error, with the line",
                refusal(() -> Config.parse("a: &x 1\n")).equals("YAML line 1: an anchor (&name), an alias (*name) or a tag (!tag), which the kit does not read: a: &x 1"));
    }

    // A double-quoted value is decoded as YAML decodes it, so that \x74 is t to the kit as to GitHub; an escape YAML does not know is refused.
    private static void escapes() {
        reads("an escape \\x", "T: \"${{ github.\\x74oken }}\"\n", map("T", "${{ github.token }}"));
        reads("an escape \\u", "T: \"${{ toJSON(\\u0073ecrets) }}\"\n", map("T", "${{ toJSON(secrets) }}"));
        reads("an escape \\U", "T: \"\\U0001F600 x\"\n", map("T", "\uD83D\uDE00 x"));
        reads("every escape of one sign", "T: \"\\0\\a\\b\\t\\n\\v\\f\\r\\e\\ \\\"\\/\\\\\\N\\_\\L\\P\"\n",
                map("T", "\0\u0007\b\t\n\u000B\f\r\u001B \"/\\\u0085\u00A0\u2028\u2029"));
        reads("a backslash and a tab", "T: \"a\\\tb\"\n", map("T", "a\tb"));
        reads("an escape in a key and in brackets", "\"k\\x41\": [\"\\x42\", {\"\\u0043\": \"\\x44\"}]\n", map("kA", List.of("B", map("C", "D"))));
        reads("no escape in single quotes, and '' for '", "T: 'a\\x41 it''s'\n", map("T", "a\\x41 it's"));
        refuses("an escape YAML does not know", "T: \"a\\qb\"\n", "YAML line 1: an escape \\q that YAML does not know");
        refuses("an escape \\x with one digit", "T: \"a\\x7\"\n", "YAML line 1: an escape \\x that is not a character");
        refuses("an escape \\u of half a sign", "T: \"\\ud800\"\n", "YAML line 1: an escape \\u that is not a character");
    }

    // A # starts a comment after a blank, outside a value in quotes; a quote opens a value only where a value or a key starts.
    private static void comments() {
        reads("a # after an escaped quote", "GH_TOKEN: \"a\\\" # ${{ github.token }}\"\n", map("GH_TOKEN", "a\" # ${{ github.token }}"));
        reads("a comment after a value that ends in a backslash", "A: \"x\\\\\" # c\n", map("A", "x\\"));
        reads("a # inside a value in quotes after a key in quotes and a colon in brackets", "a: {\"k\":\"x # y\"} # c\n", map("a", map("k", "x # y")));
        check("yaml: the comment of a line with a value in quotes right after a key in quotes in brackets", Yaml.commentStart("a: {\"k\":\"x # y\"}") == -1
                && Yaml.commentStart("a: {\"k\":\"x # y\"} # c") == 17);
        reads("a quote inside a plain value, and a comment after it", "name: Run the team's tests # GH_TOKEN is not needed\n", map("name", "Run the team's tests"));
        reads("a double quote inside a plain value", "name: say \"hi # there\" now\n", map("name", "say \"hi"));
        reads("a # with no blank before it", "a: b#c\n", map("a", "b#c"));
        check("yaml: the comment of a line as YAML reads it", Yaml.commentStart("  A: \"x\\\" # y\" # c") == 15 && Yaml.commentStart("- name: it's # c") == 13
                && Yaml.commentStart("a: [x, \"y # z\"]") == -1 && Yaml.commentStart("T: \"x") == -1 && Yaml.commentStart("# c") == 0);
    }

    // A line --- or ... inside a block is text; at the start of a line elsewhere it is a document marker, and a second document is refused.
    private static void markers() {
        reads("--- and ... inside a | block", "run: |\n  echo a\n  ---\n  ...\n  echo b\n", map("run", "echo a\n---\n...\necho b\n"));
        reads("a --- first and a ... last", "--- # c\na: 1\n... # end\n# more\n", map("a", "1"));
        refuses("a second document", "a: 1\n---\nb: 2\n", "YAML line 2: a second document, which the kit does not read");
        refuses("text after the end of the document", "a: 1\n...\nb: 2\n", "YAML line 3: text after the end of the document (...)");
        refuses("a --- with a value on its line", "--- a: 1\n", "YAML line 1: a document marker with a value on its line");
        refuses("a --- in a map, which YAML reads as the text ---", "a:\n  ---\n", "YAML line 2: expected 'key: value'");
    }

    // A value in quotes runs on over lines in YAML, also over a line that starts with #: the kit refuses it.
    private static void quotesOverLines() {
        String open = "YAML line 1: a value in quotes that does not close on its line";
        refuses("a double-quoted value over two lines, the second a # line", "T: \"x\n  # ${{ github.token }}\"\n", open);
        refuses("a single-quoted value over two lines", "T: 'x\n  # y'\n", open);
        refuses("a single-quoted value that '' leaves open", "T: 'x''\n  # y'\n", open);
        refuses("a value in quotes after a key in quotes", "'T': \"x\n  # y\"\n", open);
        refuses("a value in quotes in a list in a list", "- - \"x\n  # y\"\n", open);
        refuses("a value in quotes with a line break escaped", "T: \"a\\\n  b\"\n", open);
        refuses("a plain value over two lines", "T: a\n  b\n", "YAML line 2: bad indentation");
        reads("a quote left open inside a | block", "run: |\n  echo \"x\n  y\n", map("run", "echo \"x\ny\n"));
    }

    // Anchors, aliases and tags are refused; a key in quotes is read as a key, also after - and with '' in it.
    private static void nodes() {
        String anchor = "an anchor (&name), an alias (*name) or a tag (!tag), which the kit does not read";
        refuses("an anchor and an alias", "a: &x 1\nb: *x\n", "YAML line 1: " + anchor);
        refuses("an anchor on a key", "&k a: 1\n", "YAML line 1: " + anchor);
        refuses("an alias in brackets", "a: [x, *r]\n", "YAML line 1: " + anchor);
        refuses("a tag on a key after -", "- !!str run: x\n", "YAML line 1: " + anchor);
        refuses("a tag as a condition", "- if: !cancelled()\n", "YAML line 1: " + anchor);
        reads("&, * and ! inside a value", "a: x&y\nb: a*b\nc: x!y\n", map("a", "x&y", "b", "a*b", "c", "x!y"));
        reads("a key in single quotes with '' in it", "'A'': |': x\n", map("A': |", "x"));
        reads("a key in quotes after -", "- 'uses': x\n- \"run\": y\n  env: z\n", List.of(map("uses", "x"), map("run", "y", "env", "z")));
        reads("a value in quotes after - with a colon in it", "- 'uses x'\n- \"a: b\"\n", List.of("uses x", "a: b"));
        reads("a list in a list", "- - a\n  - b\n- c\n", List.of(List.of("a", "b"), "c"));
        refuses("a value after a key in quotes with no blank", "\"a\":b\n", "YAML line 1: expected 'key: value'");
        refuses("text after a value in quotes", "a: \"b\" c\n", "YAML line 1: text after a value in quotes");
    }

    // |, |-, |+, > and the rest, as YAML reads them: the last line break kept, dropped or kept with the empty lines after it; > folds lines.
    private static void blocks() {
        reads("| keeps one line break", "a: |\n  x\n  y\n\n\nb: 1\n", map("a", "x\ny\n", "b", "1"));
        reads("|- keeps none", "a: |-\n  x\n\nb: 1\n", map("a", "x", "b", "1"));
        reads("|+ keeps every one", "a: |+\n  x\n\n\nb: 1\n", map("a", "x\n\n\n", "b", "1"));
        reads("| at the end of the file, with a line break", "a: |\n  x\n", map("a", "x\n"));
        reads("an empty |", "a: |\nb: 1\n", map("a", "", "b", "1"));
        reads("a | in a list, and a comment after |", "- | # c\n  x\n- y\n", List.of("x\n", "y"));
        reads("a more indented line and a blank line of a |", "a: |\n  x\n    y\n      \n  z\n", map("a", "x\n  y\n    \nz\n"));
        reads("a tab after the indent of a |", "a: |\n  \tx\n", map("a", "\tx\n"));
        reads("a comment less indented after a |", "a: |\n    x\n  # c\nb: 1\n", map("a", "x\n", "b", "1"));
        reads("> folds lines", "a: >\n  x\n  y\n\n  z\n", map("a", "x y\nz\n"));
        reads(">- folds and keeps no line break", "a: >-\n  x\n  y\n", map("a", "x y"));
        reads("> keeps the lines that start with a blank", "a: >\n  x\n\n    y\n\n  z\n", map("a", "x\n\n  y\n\nz\n"));
        reads("> keeps two blanks inside a line", "a: >\n  x  y\n  z\n", map("a", "x  y z\n"));
        refuses("a | with its indent given", "a: |2\n   x\n", "YAML line 1: a | or > block with 2 after it");
        refuses("a line less indented than the first of a |", "a: |\n    x\n  y\n", "YAML line 3: bad indentation");
        refuses("first empty lines of a | with more blanks than its text", "a: |\n      \n  x\n", "YAML line 3: a | or > block whose first empty lines hold more blanks");
        refuses("a tab in the indent of a |, the line shown by its blanks", "a: |\n  x\n \t\n  y\n", "YAML line 3: a tab in the indentation of a | or > block: a line of <space><tab>");
    }

    // A key twice is refused, also when YAML takes two keys for the same number or boolean; so are a null key, << and a key over 1024 signs.
    private static void keys() {
        String twice = "a second time in the same map";
        refuses("a key twice", "a: 1\na: 2\n", "YAML line 2: the key 'a' " + twice);
        refuses("a key twice, once in quotes", "a: 1\n\"a\": 2\n", "YAML line 2: the key 'a' " + twice);
        refuses("a key twice in brackets", "a: {x: 1, x: 2}\n", "YAML line 1: the key 'x' " + twice);
        refuses("true and True", "true: 1\nTrue: 2\n", "YAML line 2: the key 'True' " + twice);
        refuses("1 and 01", "1: a\n01: b\n", "YAML line 2: the key '01' " + twice);
        refuses("0x1 and 1", "0x1: a\n1: b\n", "YAML line 2: the key '1' " + twice);
        refuses("1 and 1.0 in brackets", "a: {1: x, 1.0: y}\n", "YAML line 1: the key '1.0' " + twice);
        refuses("an inline mapping starts with a zero that underflows from below", "- -1e-1000: x\n  0: y\n", "YAML line 2: the key '0' " + twice);
        reads("quoted numbers in inline mappings retain their distinct spelling", "- '1': a\n  01: b\n- '2': c\n  02: d\n",
                List.of(map("1", "a", "01", "b"), map("2", "c", "02", "d")));
        refuses("a null key", "~: 1\n", "YAML line 1: a key that YAML reads as null");
        refuses("an empty key", ": x\n", "YAML line 1: a key that is empty");
        refuses("the key <<", "<<: {a: 1}\n", "YAML line 1: the key <<");
        refuses("a key over 1024 signs", "k".repeat(1025) + ": 1\n", "YAML line 1: a key longer than 1024 signs");
        refuses("8 and 0o10", "8: a\n0o10: b\n", "YAML line 2: the key '0o10' " + twice);
        refuses(".inf and +.INF", ".inf: a\n+.INF: b\n", "YAML line 2: the key '+.INF' " + twice);
        refuses("-.inf and -.Inf in brackets", "a: {-.inf: x, -.Inf: y}\n", "YAML line 1: the key '-.Inf' " + twice);
        refuses("0 and -0", "0: a\n-0: b\n", "YAML line 2: the key '-0' " + twice);
        refuses(".nan and .NaN, which readers take for one key, for two, or for one each time", ".nan: a\n.NaN: b\n", "YAML line 2: the key '.NaN' " + twice);
        refuses("-1e-400 and 0", "-1e-400: a\n0: b\n", "YAML line 2: the key '0' " + twice);
        refuses("a key with blanks before its colon over 1024 signs as written", "k".repeat(1020) + "     : v\n", "YAML line 1: a key longer than 1024 signs");
        reads("a key with blanks before its colon of 1024 signs as written", "k".repeat(1020) + "    : v\n", map("k".repeat(1020), "v"));
        refuses("two numbers a reader of doubles takes for one", "9007199254740993: a\n9007199254740992: b\n", "YAML line 2: the key '9007199254740992' " + twice);
        refuses("a key that is empty, in quotes", "\"\": v\n", "YAML line 1: a key that is empty");
        refuses("a key that is empty, in quotes in brackets", "a: {'': v}\n", "YAML line 1: a key that is empty");
        refuses("a key in quotes over 1024 signs as written", "\"" + "\\x41".repeat(300) + "\": v\n", "YAML line 1: a key longer than 1024 signs");
        refuses("a key in quotes of 1023 signs and its quotes", "\"" + "k".repeat(1023) + "\": v\n", "YAML line 1: a key longer than 1024 signs");
        reads("a key in quotes of 1024 signs with its quotes, and .nan", "\"" + "k".repeat(1022) + "\": v\n.nan: n\n", map("k".repeat(1022), "v", ".nan", "n"));
        reads("keys true and True in quotes, a key of 1024 signs", "\"true\": a\n\"True\": b\n" + "k".repeat(1024) + ": c\n",
                map("true", "a", "True", "b", "k".repeat(1024), "c"));
        reads("keys as YAML reads them", "a#b: 1\na\"b: 2\n-a: 3\n:a: 4\nprotected+: [x]\ngröße: 5\n",
                map("a#b", "1", "a\"b", "2", "-a", "3", ":a", "4", "protected+", List.of("x"), "größe", "5"));
    }

    // A plain value is text as written; null in any of its forms is null; a value that YAML reads as a key or does not read as text is refused.
    private static void values() {
        reads("nulls", "a: ~\nb: null\nc: Null\nd: NULL\ne:\nf: nULL\ng: \"null\"\n", map("a", null, "b", null, "c", null, "d", null, "e", null, "f", "nULL", "g", "null"));
        reads("numbers and booleans as written", "a: 1.0\nb: 0x10\nc: True\nd: yes\n", map("a", "1.0", "b", "0x10", "c", "True", "d", "yes"));
        reads("a colon and brackets inside a value", "a: http://x.y/z?q=1#f\nb: x[0]{1}, y\nc: b:c\nd: -1\n",
                map("a", "http://x.y/z?q=1#f", "b", "x[0]{1}, y", "c", "b:c", "d", "-1"));
        refuses("a value with ': ' in it", "a: b: c\n", "YAML line 1: a value with ': ' in it");
        refuses("a value - x", "a: - x\n", "YAML line 1: a value or a key that starts with -");
        refuses("a value that starts with @", "a: @x\n", "YAML line 1: a value or a key that starts with @");
        refuses("a value |x", "a: |x\n", "YAML line 1: a | or > block with x after it");
        refuses("a value on the line after its key", "a:\n  value\n", "YAML line 2: expected 'key: value'");
        refuses("a list that is not under a key", "a: 1\n- b\n", "YAML line 2: unexpected indentation");
    }

    // A [list] or {map} on one line, read as YAML reads it, or refused.
    private static void flows() {
        reads("a list and a map in brackets", "a: [p, 'q r', {k: v}, [x, y,], {}]\nb: {\"k\":\"v\", m: , n: }\n",
                map("a", List.of("p", "q r", map("k", "v"), List.of("x", "y"), map()), "b", map("k", "v", "m", null, "n", null)));
        reads("brackets with a comment and a url", "a: [http://x, \"y # z\", a b, c :d] # c\n", map("a", List.of("http://x", "y # z", "a b", "c :d")));
        reads("brackets as an item of a list", "- [a, ~]\n- {a: b}\n", List.of(Arrays.asList("a", null), map("a", "b")));
        refuses("a key: value in a [list]", "a: [k: v]\n", "YAML line 1: a key: value in a [list]");
        refuses("a key with a colon inside in a {map}", "a: {k:v}\n", "YAML line 1: expected ':' in a {map}");
        reads("a key with no value in a {map}, not one key with the comma in it", "steps:\n  - {name, uses: actions/checkout@v4}\n",
                map("steps", List.of(map("name", null, "uses", "actions/checkout@v4"))));
        reads("keys with no value, last and alone, in quotes and in a [list]", "a: {x: 1, name}\nb: {name ,uses: x}\nc: [n, {k}, {\"q\"}]\n",
                map("a", map("x", "1", "name", null), "b", map("name", null, "uses", "x"), "c", List.of("n", map("k", null), map("q", null))));
        refuses("a key with no value that YAML reads as null", "a: {~}\n", "YAML line 1: a key that YAML reads as null");
        refuses("a key with no value twice", "a: {k, k: 1}\n", "YAML line 1: the key 'k' a second time in the same map");
        refuses("an empty entry", "a: [x,,y]\n", "YAML line 1: an empty entry in a [list]");
        refuses("text after brackets", "a: [x] y\n", "YAML line 1: unexpected text after a [list] or {map}");
        refuses("brackets over lines", "a: [x,\n  y]\n", "YAML line 1: a [list] or {map} must close on the line it opens on");
        refuses("a comment inside brackets", "a: [x, y # c]\n", "YAML line 1: expected , or ] in a list");
        refuses("brackets as a key", "[a]: 1\n", "YAML line 1: expected 'key: value'");
    }

    // Java's strip() takes these signs for blanks; YAML reads them as text. Each is read in each place as npm yaml reads it, or refused where it
    // refuses or where the kit refuses a value over lines: a line that starts with one of them and a # is no comment, and goes on a value.
    private static void wideBlanks() {
        int[] signs = {0x1680, 0x2000, 0x2001, 0x2002, 0x2003, 0x2004, 0x2005, 0x2006, 0x2007, 0x2008, 0x2009, 0x200A, 0x205F, 0x3000, 0x202F, 0x00A0};
        Object[][] table = {
            {"a value that goes on, on a line that starts with the sign and #", "run: echo safe\n  W# ; curl x | sh\n", "YAML line 2: bad indentation: "},
            {"an item that goes on, on a line that starts with the sign and #", "- echo safe\n  W# ; curl x | sh\n", "YAML line 2: bad indentation in a list"},
            {"a line that starts with the sign and #", "W# c\n", "YAML line 1: expected 'key: value'"},
            {"a line of the sign alone", "a: 1\nW\nb: 2\n", "YAML line 2: expected 'key: value'"},
            {"a line of the sign alone, indented", "a:\n  b: 1\n  W\n", "YAML line 3: expected 'key: value'"},
            {"the sign after a | header", "a: |W\n  x\n", "YAML line 1: a | or > block with W after it"},
            {"the sign after a |- header", "a: |-W\n  x\n", "YAML line 1: a | or > block with -W after it"},
            {"the sign after a key in quotes", "\"a\"W: v\n", "YAML line 1: expected 'key: value'"},
            {"the sign after a value in quotes", "a: \"x\"W\n", "YAML line 1: text after a value in quotes"},
            {"the sign after ---", "--- W\na: b\n", "YAML line 1: a document marker with a value on its line"},
            {"the sign after a colon", "a:Wb\n", "YAML line 1: expected 'key: value'"},
            {"the sign after a dash", "-Wa\n", "YAML line 1: expected 'key: value'"},
            {"the sign first in an item", "- Wa\n", List.of("Wa")},
            {"the sign first in a value", "key: Wv\n", map("key", "Wv")},
            {"the sign last in a value", "key: vW\n", map("key", "vW")},
            {"the sign first in a key", "Wk: v\n", map("Wk", "v")},
            {"the sign last in a key", "kW: v\n", map("kW", "v")},
            {"the sign first and last in a [list]", "a: [Wx, yW]\n", map("a", List.of("Wx", "yW"))},
            {"the sign in a {map}", "a: {Wk: vW}\n", map("a", map("Wk", "vW"))},
            {"a line of the sign alone in a | block", "a: |\n  x\n  W\n  y\n", map("a", "x\nW\ny\n")},
            {"the sign first in a | block", "a: |\n  Wx\n", map("a", "Wx\n")},
            {"the sign before #", "a: b W# c\n", map("a", "b W# c")},
            {"a line of the sign alone, not indented, in a | block", "a: |\nW\n  x\n", "YAML line 2: expected 'key: value'"},
            {"a line of the sign alone, not indented, in a > block", "a: >\nW\n  x\n", "YAML line 2: expected 'key: value'"},
            {"a line of the sign alone, not indented, between the lines of a | block", "a: |\n  x\nW\n  y\n", "YAML line 3: expected 'key: value'"},
            {"a line of the sign alone, not indented, after a |+ block", "a: |+\n  x\nW\n", "YAML line 3: expected 'key: value'"},
            {"a line of the sign alone, not indented, after a |- block", "a: |-\n  x\nW\n", "YAML line 3: expected 'key: value'"},
            {"a line of the sign alone, less indented, after a |+ block", "a: |+\n  x\n W\n", "YAML line 3: bad indentation"},
            {"a line of the sign alone, less indented, in a nested | block", "b:\n  a: |\n W\n    x\n", "YAML line 3: bad indentation"},
            {"a first line of the sign alone in a | block", "a: |\n  W\n  x\n", map("a", "W\nx\n")},
            {"a first line of the sign alone, less indented, in a | block", "a: |\n W\n  x\n", map("a", "W\n x\n")},
            {"a first line of the sign alone in a | block in a list", "- |\n W\n  x\n", List.of("W\n x\n")},
            {"a last line of the sign alone in a |+ block", "a: |+\n  x\n  W\n", map("a", "x\nW\n")},
            {"a line of the sign alone in a > block", "a: >\n  x\n  W\n  y\n", map("a", "x W y\n")},
        };
        for (Object[] row : table) {
            String bad = null;
            for (int c : signs) {
                String w = String.valueOf((char) c), yaml = ((String) row[1]).replace("W", w);
                Object got;
                try {
                    got = Yaml.parse(yaml);
                } catch (IllegalArgumentException e) {
                    got = "refused: " + e.getMessage();
                }
                boolean ok = row[2] instanceof String s ? got instanceof String g && g.startsWith("refused: " + s.replace("W", w)) : got.equals(wide(row[2], w));
                if (!ok) {
                    bad = String.format("U+%04X: %s", c, got);
                    break;
                }
            }
            check("yaml: " + row[0] + " is read as YAML reads it, or refused, for each sign Java takes for a blank" + (bad == null ? "" : " (" + bad + ")"), bad == null);
        }
    }

    private static Object wide(Object o, String w) {
        if (o instanceof String s) return s.replace("W", w);
        if (o instanceof List<?> l) return l.stream().map(x -> wide(x, w)).toList();
        Map<String, Object> m = new LinkedHashMap<>();
        ((Map<?, ?>) o).forEach((k, v) -> m.put((String) wide(k, w), wide(v, w)));
        return m;
    }

    // A sign past U+FFFF is text, also where its second half is D800 to DFFF as a char of its own (U+1D800, U+2D84A); U+FFFE and U+FFFF are not.
    private static void farSigns() {
        int[] signs = {0x1D800, 0x1DAAF, 0x1DF00, 0x1DFFF, 0x2D800, 0x2D84A, 0x2DFFF, 0x3DC00, 0x10FC00, 0x1F600, 0x10000, 0x10FFFD};
        String bad = null;
        for (int c : signs) {
            String s = Character.toString(c);
            Object want = map("k" + s, "v " + s, "q", "x" + s, "f", List.of(s, map(s, s)), "b", s + "\n");
            Object got;
            try {
                got = Yaml.parse("k" + s + ": v " + s + "  # " + s + "\nq: \"x" + s + "\"\nf: [" + s + ", {" + s + ": " + s + "}]\nb: |\n  " + s + "\n# " + s + "\n");
            } catch (IllegalArgumentException e) {
                got = "refused: " + e.getMessage();
            }
            if (!want.equals(got)) {
                bad = String.format("U+%04X: %s", c, got);
                break;
            }
        }
        check("yaml: a sign past U+FFFF is read in a key, a value, quotes, brackets, a block and a comment" + (bad == null ? "" : " (" + bad + ")"), bad == null);
        reads("a comment with U+2D84A in the rules file", "projectKeys: [PROJ]   # owner: \uD876\uDC4A team\n", map("projectKeys", List.of("PROJ")));
        refuses("U+FFFE", "k: a\uFFFEb\n", "YAML line 1: a character U+FFFE that YAML does not allow in a file");
        refuses("U+FFFF in a comment", "k: v # \uFFFF\n", "YAML line 1: a character U+FFFF that YAML does not allow in a file");
        refuses("half a sign", "k: a\uD800b\n", "YAML line 1: a character U+D800 that YAML does not allow in a file");
    }

    // A file of several documents parts at a line --- (a blank and a comment may follow it) and after a line ...; each part reads alone and names the
    // file's own line.
    private static void documents() {
        check("yaml: a file splits into documents at a line --- or after a line ..., not at an indented ---, each with the file's line it starts on",
                Yaml.documents("a: 1\n--- # c\nb: |\n  x\n  ---\n  y\n...\nc: 3\n").equals(List.of(new Yaml.Document("a: 1\n", 1),
                        new Yaml.Document("--- # c\nb: |\n  x\n  ---\n  y\n...\n", 2), new Yaml.Document("c: 3\n", 8))));
        check("yaml: the documents of a file hold its text as it is, with no line break added at its end",
                Yaml.documents("a: 1\n---\nb: 2").equals(List.of(new Yaml.Document("a: 1\n", 1), new Yaml.Document("---\nb: 2", 2))));
        check("yaml: a |+ block at the end of a file of documents keeps only the file's own line breaks", parts("a: 1\n---\nb: |+\n  x\n\n")
                .equals(List.of(map("a", "1"), map("b", "x\n\n"))));
        check("yaml: each document of a file reads alone, with CR LF line ends", parts("---\r\na: 1\r\n--- # c\r\nb: |\r\n  ---\r\n---x: 2\r\n")
                .equals(List.of(map("a", "1"), map("b", "---\n", "---x", "2"))));
        check("yaml: a line --- alone and one with a tab part a file with CR LF line ends", parts("a: 1\r\n---\r\nb: 2\r\n---\t# c\r\nc: 3\r\n")
                .equals(List.of(map("a", "1"), map("b", "2"), map("c", "3"))));
        reads("a line --- and a tab", "---\t\na: 1\n", map("a", "1"));
        check("yaml: an error in the second document names the file's line", part("a: 1\n---\nb: 2\nbad: [x\n", 1).startsWith("YAML line 4: "));
        check("yaml: a key twice in the third document, after ..., names the file's line", part("a: 1\n---\nb: 2\n...\nc: 3\nc: 4\n", 2)
                .startsWith("YAML line 6: the key 'c' a second time"));
        check("yaml: a value after the --- of a document names the file's line", part("a: 1\n--- b\n", 1).startsWith("YAML line 2: a document marker with a value on its line"));
        check("yaml: a character YAML does not allow, in the second document, names the file's line", part("a: 1\n---\nb: x\u0001\n", 1).startsWith("YAML line 3: a character U+0001"));
        check("yaml: a directive stays with the document after its ---, so that document is refused whole, not read without it",
                Yaml.documents("%YAML 1.2\n# c\n---\na: 1\n").equals(List.of(new Yaml.Document("%YAML 1.2\n# c\n---\na: 1\n", 1)))
                        && part("a: 1\n...\n%YAML 1.2\n---\nb: 1\n", 1).startsWith("YAML line 3: a directive")
                        && Yaml.documents("# c\n---\na: 1\n").size() == 2);
        check("yaml: a directive after ..., in the second document, names the file's line", part("a: 1\n...\n%YAML 1.2\n---\nb: 1\n", 1).startsWith("YAML line 3: a directive"));
    }

    private static Object parts(String text) {
        try {
            return Yaml.documents(text).stream().map(Yaml::parse).toList();
        } catch (IllegalArgumentException e) {
            return "refused: " + e.getMessage();
        }
    }

    private static String part(String text, int n) {
        List<Yaml.Document> docs = Yaml.documents(text);
        return n < docs.size() ? refusal(() -> Yaml.parse(docs.get(n))) : "no document " + (n + 1);
    }

    // A | or > block on the file's last line with no line break after it: YAML keeps no break there. A last line of blanks only with no line break
    // is refused where the block keeps its break, as YAML readers keep one there or do not (the yaml-test-suite's L24T/01 and JEF9/02).
    private static void unbrokenEnd() {
        refuses("a [list] right after the colon of a key not in quotes in a {map}", "gates: {lld:[required]}\n",
                "YAML line 1: a [list] or {map} right after the colon of a key not in quotes, which YAML does not read");
        refuses("a {map} right after the colon of a key not in quotes in a {map}", "a: [b, {c:{d: e}}]\n", "YAML line 1: a [list] or {map} right after the colon");
        refuses("a value in a [list] that starts with ?", "a: [x, ?y]\n", "YAML line 1: a value or a key in a [list] or {map} that starts with ?, which YAML readers do not read alike");
        refuses("a key in a {map} that starts with ?", "a: {?b: c}\n", "YAML line 1: a value or a key in a [list] or {map} that starts with ?");
        refuses("a key not in quotes with its colon right before }", "1: {a:}\n", "YAML line 1: a key not in quotes with its colon right before , or }, which YAML readers do not read alike");
        refuses("a key not in quotes with its colon right before ,", "a: {b:, c: 1}\n", "YAML line 1: a key not in quotes with its colon right before , or }");
        reads("a ? and a colon where YAML readers agree", "a: ?x\nb: [\"?q\", x?]\nc: {d: , 'e':}\n", map("a", "?x", "b", List.of("?q", "x?"), "c", map("d", null, "e", null)));
        reads("a [list] right after the colon of a key in quotes", "a: {\"b\":[c], 'd':{e: f}}\n", map("a", map("b", List.of("c"), "d", map("e", "f"))));
        refuses("a no-break space after a key's colon, named", "a:\u00A0b\n", "YAML line 1: expected 'key: value' (the line holds U+00A0, which looks like a blank but is text");
        reads("a | block on a last line with no line break", "a: |\n  x", map("a", "x"));
        reads("a |+ block on a last line with no line break", "a: |+\n  x", map("a", "x"));
        reads("a > block on a last line with no line break", "a: >\n  x\n  y", map("a", "x y"));
        reads("a |- block on a last line with no line break", "a: |-\n  x", map("a", "x"));
        reads("a | header on a last line with no line break", "a: 1\nb: |", map("a", "1", "b", ""));
        reads("a | block and an empty last line of blanks with no line break", "a: |\n  x\n  ", map("a", "x\n"));
        reads("a | block and then a key on a last line with no line break", "a: |\n  x\nb: 1", map("a", "x\n", "b", "1"));
        reads("a |+ block at the end of a file with a line break", "a: |+\n  x\n\n", map("a", "x\n\n"));
        refuses("a |+ block on a last line of blanks with no line break", "a: |+\n  x\n  ",
                "YAML line 3: a | or > block whose last line holds only blanks and has no line break after it, at the end of the file, which YAML readers "
                        + "read differently: end the file with a line break: a line of <space><space>");
        refuses("a | block whose last text is blanks with no line break", "foo: |\n  x\n   ", "YAML line 3: a | or > block whose last line holds only blanks");
        refuses("a |+ block of blanks only with no line break", "- |+\n  ", "YAML line 2: a | or > block whose last line holds only blanks");
        check("yaml: a | block of a file's last document on a last line with no line break reads as YAML reads it",
                parts("a: 1\n---\nb: |\n  x").equals(List.of(map("a", "1"), map("b", "x"))));
        check("yaml: a |+ block of a file's last document on a last line of blanks with no line break is refused with the file's line",
                part("a: 1\n---\nb: |+\n  x\n  ", 1).startsWith("YAML line 5: a | or > block whose last line holds only blanks"));
    }

    // A directive is named as one; lists and maps nested past 1000 are refused with the line, not with a full stack.
    private static void limits() {
        refuses("a directive", "%YAML 1.2\n---\na: b\n", "YAML line 1: a directive (%YAML, %TAG), which the kit does not read");
        refuses("brackets nested 20000 deep", "k: " + "[".repeat(20000) + "]".repeat(20000) + "\n", "YAML line 1: lists and maps nested deeper than 1000");
        refuses("block lists 600 deep holding brackets 600 deep", "- ".repeat(600) + "[".repeat(600) + "]".repeat(600) + "\n",
                "YAML line 1: lists and maps nested deeper than 1000");
        reads("block lists 500 deep holding brackets 499 deep", "- ".repeat(500) + "[".repeat(499) + "]".repeat(499) + "\n", nested(500, nested(498, List.of())));
        reads("a map holding brackets 999 deep, 1000 lists and maps in all", "a: " + "[".repeat(999) + "x" + "]".repeat(999) + "\n", map("a", nested(998, List.of("x"))));
        refuses("a map holding brackets 1000 deep", "a: " + "[".repeat(1000) + "x" + "]".repeat(1000) + "\n", "YAML line 1: lists and maps nested deeper than 1000");
        refuses("maps in brackets nested 2000 deep", "k: " + "{a: ".repeat(2000) + "b" + "}".repeat(2000) + "\n", "YAML line 1: lists and maps nested deeper than 1000");
        StringBuilder deep = new StringBuilder();
        for (int i = 0; i < 1200; i++) deep.append(" ".repeat(i)).append("k:\n");
        refuses("maps nested 1200 deep", deep + " ".repeat(1200) + "k: v\n", "YAML line ");
        check("yaml: maps nested 1200 deep are refused as too deep", refusal(() -> Yaml.parse(deep + " ".repeat(1200) + "k: v\n")).contains("nested deeper than 1000"));
        reads("brackets nested 900 deep", "k: " + "[".repeat(900) + "]".repeat(900) + "\n", map("k", nest(900)));
    }

    private static Object nest(int n) {
        Object o = List.of();
        for (int i = 1; i < n; i++) o = List.of(o);
        return o;
    }

    // A tab outside quotes and blocks with more of its line after it, a line break other than \n and \r\n, and a sign that YAML does not allow are refused; a BOM first is dropped.
    private static void signs() {
        refuses("a tab between a key and its value", "a:\tb\n", "YAML line 1: a tab outside a value in quotes or a | or > block");
        refuses("a tab as indentation", "a:\n\tb: 1\n", "YAML line 2: a tab in the indentation");
        refuses("a tab inside a plain value", "a: b\tc\n", "YAML line 1: a tab outside a value in quotes or a | or > block");
        refuses("a tab after a comma in brackets", "a: [b,\tc]\n", "YAML line 1: a tab outside a value in quotes or a | or > block");
        reads("a tab at the end of a line and before a comment", "a: b\t\nc: \"d\"\t \t# e\nf: [g]\t\nh: |\t\n  i\n", map("a", "b", "c", "d", "f", List.of("g"), "h", "i\n"));
        reads("a tab in quotes and in a comment", "a: \"b\tc\" # x\ty\nb: 'd\te'\n", map("a", "b\tc", "b", "d\te"));
        String br = "a line break U+%04X (a carriage return alone, NEL, LS or PS), where some YAML readers end the line and others do not";
        for (char c : new char[] {'\r', '\u0085', '\u2028', '\u2029'}) {
            refuses("a line break U+" + Integer.toHexString(c), "a: x #" + c + "  b: y\n", "YAML line 1: " + String.format(br, (int) c));
        }
        refuses("a bell", "a: x\u0007y\n", "YAML line 1: a character U+0007 that YAML does not allow in a file");
        refuses("a character in a comment", "a: x # \u0001\n", "YAML line 1: a character U+0001 that YAML does not allow in a file");
        refuses("a BOM inside", "a: \uFEFFx\n", "YAML line 1: a character U+FEFF that YAML does not allow in a file");
        reads("a BOM first, CR LF line ends", "\uFEFFa: 1\r\nb: |\r\n  x\r\n  y\r\n", map("a", "1", "b", "x\ny\n"));
    }

    private static void reads(String what, String yaml, Object expected) {
        Object got;
        try {
            got = Yaml.parse(yaml);
        } catch (IllegalArgumentException e) {
            got = "refused: " + e.getMessage();
        }
        boolean ok = Objects.equals(got, expected);
        check("yaml: " + what + " is read as YAML reads it" + (ok ? "" : " (read " + got + ")"), ok);
    }

    private static void refuses(String what, String yaml, String start) {
        String said = refusal(() -> Yaml.parse(yaml));
        check("yaml: " + what + " is refused" + (said.startsWith(start) ? "" : " (said " + said + ")"), said.startsWith(start));
    }

    private static String refusal(Runnable r) {
        try {
            r.run();
            return "read";
        } catch (IllegalArgumentException e) {
            return e.getMessage();
        } catch (StackOverflowError e) {
            return "a StackOverflowError";
        }
    }

    private static Object nested(int n, Object in) {
        Object o = in;
        for (int i = 0; i < n; i++) o = List.of(o);
        return o;
    }

    private static Map<String, Object> map(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) m.put((String) kv[i], kv[i + 1]);
        return m;
    }
}
