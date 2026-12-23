package sdlc.workflow;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import sdlc.util.SafeOut;

/** What a BLOCKING finding of a review report cites: it blocks for a criterion, a scenario or a defect class, never for a rule alone (RV-02).
 *  Its file and what it cites also say whether it is the finding of an earlier round. */
public final class Findings {
    public enum Citation { CLEAR, UNCLEAR, NONE }

    private static final Pattern CITED = Pattern.compile("(?i)\\bcit(?:es?|ing)\\b:?\\s*(.*?)(?=\\s[-\u2013\u2014]\\s|\\brepro:|$)");
    private static final Pattern ID = Pattern.compile("(?i)\\b(?:TS-|AC[- ]?)[0-9]+\\b"); // TS2345 is an error of the TypeScript compiler
    private static final Pattern DEFECT = Pattern.compile("(?i)\\b(?:criteri(?:on|a)|correctness|security|data[- ]loss|regression|performance)\\b");
    // The rule ids of the project profile (P, T) and of the kit's skills. An id of another shape is not known to be a rule, so it is unclear.
    private static final String RULES = "P|T|JV|JT|JS|JST|SQ|RV";
    private static final Pattern RULE = Pattern.compile("(?i)\\b(?:" + RULES + ")-[0-9]+\\b");
    // "design" only by itself: "the approved design" is the LLD, which holds more than taste.
    private static final Pattern TASTE = Pattern.compile("(?i)design(?: (?:rules?|principles?))?"
            + "|(?:(?:the|our|project|team|code|coding) )*(?:style|naming|readability|maintainability|formatting|conventions?|clean code|preference)(?: (?:rules?|guide|conventions?))?");
    private static final Pattern REPRO = Pattern.compile("(?i)\\brepro:.*");
    // These two start only where a word starts. Tried from each letter, a long word such as base64 text in a repro would take seconds.
    private static final Pattern FILE = Pattern.compile("(?<![\\w./\\\\-])[\\w./\\\\-]+\\.[A-Za-z]+(?::[0-9]+)?");
    private static final Pattern PLACE = Pattern.compile("(?<![^\\s`*\"',;:])[^\\w.@/\\\\\\s`*\"',;:]*+([\\w.@/\\\\][^\\s`*\"',;:]*\\.[A-Za-z]\\w*)(:[0-9]+)?");
    private static final Pattern KNOWN = Pattern.compile("(?i)\\b(?:(TS|" + RULES + ")-|AC[- ]?|criterion #?)([0-9]+)\\b");
    private static final String SHORT_ID = "(?:[A-Z]{1,2}[0-9]{1,3}|F-[0-9]+)\\b"; // F1, B1; never TS-19 or P-03
    private static final Pattern NUMBER = Pattern.compile("(?i)^\\W{0,9}(" + SHORT_ID + ")");
    private static final Pattern LEAD = Pattern.compile("(?i)^\\W{0,9}(?:" + SHORT_ID + "\\W{0,9})?");
    private static final Pattern DASH = Pattern.compile("\\s[-\u2013\u2014]\\s");
    private static final Pattern SAME_CLASS = Pattern.compile("(?i)^\\W{0,9}same class as\\b");

    private Findings() {}

    /**
     * How a finding is known again in a later round: its file with each scenario, criterion or rule it cites, like "src/A.java TS-02".
     * The words are left out, as each round words a finding anew, and the line number, as a fix moves it. The defect class is left out
     * too: two findings of "correctness" in one file are often two defects. A finding that comes back in another file or under another
     * citation is not guessed: the reviewer marks it SAME CLASS AS (Loops.noProgress reads that mark too).
     */
    public static List<String> keys(String finding) {
        String file = firstPlace(finding, false), text = REPRO.matcher(finding).replaceFirst(""), cited = cited(finding);
        if (file.isEmpty()) return List.of();
        return KNOWN.matcher(cited.isBlank() ? text : cited).results()
                .map(m -> file + " " + (m.group(1) == null ? "AC" : m.group(1).toUpperCase(Locale.ROOT)) + "-" + m.group(2)).distinct().toList();
    }

    /** The reviewer's mark SAME CLASS AS stands first, after the number of the finding, or after its place and a dash. In the text the same words can say the opposite. */
    public static boolean sameClass(String finding) {
        Matcher lead = LEAD.matcher(finding), dash = DASH.matcher(finding);
        int start = lead.find() ? lead.end() : 0;
        if (SAME_CLASS.matcher(finding.substring(start)).find()) return true;
        // The place is all before the first dash: "src/A.java:3 and :9 (TS-17) - SAME CLASS AS round 1".
        return dash.find(start) && SAME_CLASS.matcher(finding.substring(dash.end())).find() && !firstPlace(finding.substring(0, dash.start()), false).isEmpty();
    }

    /** How many findings these lines are: reports often write one in the body and again under FINDINGS. */
    public static int count(List<String> lines) {
        List<Line> found = new ArrayList<>();
        // The complete lines first: a line without a number or a place then joins one of them, and cannot join two into one.
        lines.stream().map(Line::of).sorted(Comparator.comparing(line -> line.number.isEmpty() || line.place.isEmpty())).forEach(line -> {
            if (found.stream().noneMatch(line::same)) found.add(line);
        });
        return found.size();
    }

    private record Line(String number, String place, String cites, String text) {
        static Line of(String finding) {
            Matcher number = NUMBER.matcher(finding);
            return new Line(number.find() ? number.group(1).toUpperCase(Locale.ROOT) : "", firstPlace(finding, true), cited(finding).strip().toLowerCase(Locale.ROOT), finding.replaceAll("\\s+", " "));
        }

        // The number alone is not enough: a report may call five findings in five places F2. No number on one side: the same place and citation.
        boolean same(Line other) {
            if (text.equals(other.text)) return true;
            if (!number.isEmpty() && !other.number.isEmpty()) return number.equals(other.number) && (place.equals(other.place) || place.isEmpty() || other.place.isEmpty());
            return number.isEmpty() != other.number.isEmpty() && !place.isEmpty() && place.equals(other.place) && !cites.isEmpty() && cites.equals(other.cites);
        }
    }

    // The first file a finding names, with a folder or a line number ("BigDecimal.scale" is no file); empty when it names none. A stop prints it.
    private static String firstPlace(String finding, boolean withLine) {
        return PLACE.matcher(REPRO.matcher(finding).replaceFirst("")).results().filter(m -> m.group(2) != null || m.group(1).matches(".*[/\\\\].*"))
                .map(m -> SafeOut.oneLine(m.group(1).replace('\\', '/').replaceFirst("^\\./", "")) + (withLine && m.group(2) != null ? m.group(2) : "")).findFirst().orElse("");
    }

    /**
     * CLEAR: a criterion, a scenario or a defect class stands after "cites". NONE: nothing does, or only rule ids and words of taste.
     * All between is UNCLEAR, and accepted with a warning: a real defect must not be lost because of its wording.
     */
    public static Citation citation(String finding) {
        String cited = cited(finding);
        if (ID.matcher(cited).find() || DEFECT.matcher(cited).find()) return Citation.CLEAR;
        // Named, but not after "cites". A word such as security also stands in paths and in what a command printed: that says nothing.
        String prose = FILE.matcher(REPRO.matcher(finding).replaceFirst("")).replaceAll(" ");
        if (ID.matcher(finding).find() || DEFECT.matcher(prose).find()) return Citation.UNCLEAR;
        // A rule may bring its title: "P-03 (short names)" and "P-03 short names" are the rule alone.
        for (String item : cited.replaceAll("\\([^)]*\\)", " ").split("(?i)[,;/&+]|\\band\\b")) {
            String what = item.replaceAll("[^\\p{L}\\p{N}-]+", " ").strip();
            if (!what.isEmpty() && !RULE.matcher(what).find() && !TASTE.matcher(what).matches()) return Citation.UNCLEAR;
        }
        return Citation.NONE;
    }

    /** The text after each "cites" of a finding, up to the next " - ". */
    private static String cited(String finding) {
        return CITED.matcher(finding).results().map(m -> m.group(1)).collect(Collectors.joining(", "));
    }
}
