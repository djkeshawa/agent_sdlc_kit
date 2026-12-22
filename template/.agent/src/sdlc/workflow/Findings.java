package sdlc.workflow;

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
    private static final Pattern PLACE = Pattern.compile("(?<![^\\s`*\"',;:])[^\\w.@/\\\\\\s`*\"',;:]*+([\\w.@/\\\\][^\\s`*\"',;:]*\\.[A-Za-z]\\w*)(:[0-9])?");
    private static final Pattern KNOWN = Pattern.compile("(?i)\\b(?:(TS|" + RULES + ")-|AC[- ]?|criterion #?)([0-9]+)\\b");
    private static final Pattern NUMBER = Pattern.compile("(?i)^\\W{0,9}(F-?[0-9]+)\\b");
    // The reviewer's mark stands first or right after the number of the finding. In the text the same words can say the opposite.
    private static final Pattern SAME_CLASS = Pattern.compile("(?i)^\\W{0,9}(?:F-?[0-9]+\\b\\W{0,9})?same class as\\b");

    private Findings() {}

    /**
     * How a finding is known again in a later round: its file with each scenario, criterion or rule it cites, like "src/A.java TS-02".
     * The words are left out, as each round words a finding anew, and the line number, as a fix moves it. The defect class is left out
     * too: two findings of "correctness" in one file are often two defects. A finding that comes back in another file or under another
     * citation is not guessed: the reviewer marks it SAME CLASS AS (Loops.noProgress reads that mark too).
     */
    public static List<String> keys(String finding) {
        String text = REPRO.matcher(finding).replaceFirst(""), cited = cited(finding);
        // With a folder or a line number: "BigDecimal.scale" is no file.
        String place = PLACE.matcher(text).results().filter(m -> m.group(2) != null || m.group(1).matches(".*[/\\\\].*")).map(m -> m.group(1)).findFirst().orElse("");
        if (place.isEmpty()) return List.of();
        String file = SafeOut.oneLine(place.replace('\\', '/').replaceFirst("^\\./", "")); // a stop prints it
        return KNOWN.matcher(cited.isBlank() ? text : cited).results()
                .map(m -> file + " " + (m.group(1) == null ? "AC" : m.group(1).toUpperCase(Locale.ROOT)) + "-" + m.group(2)).distinct().toList();
    }

    static boolean sameClass(String finding) {
        return SAME_CLASS.matcher(finding).find();
    }

    /** How many findings these lines are: reports often write one in the body and again under FINDINGS. The number (F1) tells them apart, else the text. */
    static int count(List<String> lines) {
        return (int) lines.stream().map(line -> {
            Matcher number = NUMBER.matcher(line);
            return number.find() ? number.group(1).toUpperCase(Locale.ROOT) : line.replaceAll("\\s+", " ");
        }).distinct().count();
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
