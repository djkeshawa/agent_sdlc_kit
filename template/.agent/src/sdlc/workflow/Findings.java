package sdlc.workflow;

import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** What a BLOCKING finding of a review report cites: it blocks for a criterion, a scenario or a defect class, never for a rule alone (RV-02). */
final class Findings {
    enum Citation { CLEAR, UNCLEAR, NONE }

    private static final Pattern CITED = Pattern.compile("(?i)\\bcit(?:es?|ing)\\b:?\\s*(.*?)(?=\\s[-\u2013\u2014]\\s|\\brepro:|$)");
    private static final Pattern ID = Pattern.compile("(?i)\\b(?:TS-|AC[- ]?)[0-9]+\\b"); // TS2345 is an error of the TypeScript compiler
    private static final Pattern DEFECT = Pattern.compile("(?i)\\b(?:criteri(?:on|a)|correctness|security|data[- ]loss|regression|performance)\\b");
    // The rule ids of the project profile and of the kit's skills. An id of another shape is not known to be a rule, so it is unclear.
    private static final Pattern RULE = Pattern.compile("(?i)\\b(?:P|T|JV|JT|JS|SQ|RV)-[0-9]+\\b");
    // "design" only by itself: "the approved design" is the LLD, which holds more than taste.
    private static final Pattern TASTE = Pattern.compile("(?i)design(?: (?:rules?|principles?))?"
            + "|(?:(?:the|our|project|team|code|coding) )*(?:style|naming|readability|maintainability|formatting|conventions?|clean code|preference)(?: (?:rules?|guide|conventions?))?");
    private static final Pattern REPRO = Pattern.compile("(?i)\\brepro:.*");
    private static final Pattern FILE = Pattern.compile("[\\w./\\\\-]+\\.[A-Za-z]+(?::[0-9]+)?");

    private Findings() {}

    /**
     * CLEAR: a criterion, a scenario or a defect class stands after "cites". NONE: nothing does, or only rule ids and words of taste.
     * All between is UNCLEAR, and accepted with a warning: a real defect must not be lost because of its wording.
     */
    static Citation citation(String finding) {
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
