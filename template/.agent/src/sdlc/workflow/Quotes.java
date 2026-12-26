package sdlc.workflow;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A text in which copied words are found again, however they were copied: line breaks, kinds of spaces, dashes and quotation marks
 * and, in a document, the marks of Markdown do not count. Every other sign does. What a person is shown is the whole sentence of
 * the file, not the words that were copied: a quote cannot leave out the "not" before it.
 */
final class Quotes {
    // from and to: where the words stand among all words of the text, so that two quotes of one line can be told apart.
    record Found(int line, int from, int to, String sentence) {}

    private static final int HITS = 1000, SHOWN = 400;
    private static final Pattern END = Pattern.compile("[.!?]['\")]*\\s"), ALONE = Pattern.compile("\\s*(?:[-*+]\\s|\\d+[.)]\\s|#|\\||>).*");

    private final boolean document;
    private final String[] raw;
    private final StringBuilder all = new StringBuilder();
    private final List<Integer> starts = new ArrayList<>(), numbers = new ArrayList<>();
    private final BitSet cuts = new BitSet(); // where no sentence runs over: a paragraph, a list item, a row, and each line of code

    Quotes(String text, boolean document) {
        this.document = document;
        raw = text.split("\\R", -1);
        boolean cut = true;
        for (int i = 0; i < raw.length; i++) {
            String line = clean(raw[i]);
            if (line.isEmpty()) {
                cut = true;
                continue;
            }
            if (all.length() > 0) all.append(' ');
            if (cut || !document || ALONE.matcher(raw[i]).matches()) cuts.set(all.length());
            starts.add(all.length());
            numbers.add(i + 1);
            all.append(line);
            cut = raw[i].startsWith("#");
        }
    }

    String clean(String s) {
        String t = Normalizer.normalize(s, Normalizer.Form.NFC).replaceAll("[\\u200b-\\u200d\\u2060\\ufeff\\u00ad]", "").replaceAll("[\\u2018\\u2019\\u201a]", "'").replaceAll("[\\u201c\\u201d\\u201e]", "\"")
                .replaceAll("[\\u2010-\\u2015\\u2212]", "-");
        return (document ? t.replaceAll("[*`]", "") : t).replaceAll("[\\s\\u00a0\\u2007\\u202f]+", " ").strip();
    }

    List<Found> find(String words) {
        String wanted = clean(words);
        List<Found> out = new ArrayList<>();
        for (int i = wanted.isEmpty() ? -1 : all.indexOf(wanted); i >= 0 && out.size() < HITS; i = all.indexOf(wanted, i + 1)) {
            int to = i + wanted.length();
            if (inWord(i) || inWord(to) || document && cuts.nextSetBit(i + 1) >= 0 && cuts.nextSetBit(i + 1) < to) continue;
            out.add(new Found(number(i), i, to, sentence(i, to)));
        }
        return out;
    }

    // Line n as it stands, empty where there is none.
    String line(int n) {
        return n < 1 || n > raw.length ? "" : raw[n - 1].strip();
    }

    private boolean inWord(int i) {
        return i > 0 && i < all.length() && Character.isLetterOrDigit(all.charAt(i - 1)) && Character.isLetterOrDigit(all.charAt(i));
    }

    private int number(int at) {
        int k = java.util.Collections.binarySearch(starts, at);
        return numbers.get(k >= 0 ? k : -k - 2);
    }

    private String sentence(int from, int to) {
        int start = Math.max(0, cuts.previousSetBit(from)), next = cuts.nextSetBit(to), end = next < 0 ? all.length() : next;
        if (document) {
            Matcher m = END.matcher(all).region(start, end);
            while (m.find() && m.end() <= from) start = m.end();
            m.region(Math.max(from, to - 1), end);
            if (m.find()) end = m.end();
        }
        int first = Math.max(start, from - SHOWN / 2), last = Math.min(end, to + SHOWN / 2);
        String said = all.substring(first, last).strip();
        return (first > start ? "..." : "") + (document ? said.replaceFirst("^(?:[-+]|\\d+[.)]) ", "") : said) + (last < end ? "..." : "");
    }
}
