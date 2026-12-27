package sdlc.lesson;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;

import sdlc.check.DiffRules;
import sdlc.core.Config;
import sdlc.core.Ctx;
import sdlc.lesson.Fix.Place;
import sdlc.util.SafeOut;

// What a lesson may show, as it ends in an agent's transcript or in the log of a CI job: no line that looks like it holds a password or a token.
// Every line of code that a lesson shows comes from here, and every text of a lesson passes here before it is used.
final class Shown {
    private static final Config ANY = Config.parse("stack: java-maven\ntests:\n  codeExtensions: [java]\n");

    private Shown() {}

    // The code that a check found.
    static String code(Place p) {
        return at(p, SafeOut.abbreviate(p.hit().shown(), 120));
    }

    // The line it starts on; of a very long line only the code found.
    static String line(Place p) {
        String line = p.hit().lines().get(0).strip();
        return at(p, line.length() <= 160 ? line : SafeOut.abbreviate(p.hit().shown(), 160));
    }

    private static String at(Place p, String code) {
        return SafeOut.oneLine(p.path()) + ":" + p.hit().line() + "  " + (secret(List.of(p.path()), p.hit().lines()) ? "(not shown: looks like a password or a token)" : SafeOut.oneLine(code));
    }

    // The rule for the file itself knows only the project's own code and no tests. So a quoted value counts in every file, and the rule for config
    // files in every file that is not code.
    static boolean secret(Collection<String> files, List<String> lines) {
        for (String file : files) {
            List<String> all = new ArrayList<>(lines);
            // a statement may go on in the next line; in a file whose lines end statements the next line is another one
            if (!Tokens.style(file).linesEnd()) all.add(String.join(" ", lines));
            if (found(Ctx.cfg, file, all) || found(ANY, "x.java", all) || !code(file) && config(lines)) return true;
        }
        return false;
    }

    static boolean config(List<String> lines) {
        return found(ANY, "x.yml", lines);
    }

    private static boolean code(String file) {
        String ext = DiffRules.ext(file);
        return switch (Tokens.style(file)) {
            case C, SCRIPT, SQL -> true;
            default -> ext.equals("py") || ext.equals("rb") || Ctx.cfg.list("tests.codeExtensions").contains(ext);
        };
    }

    private static boolean found(Config rules, String file, List<String> lines) {
        return !DiffRules.secrets(rules, Map.of(file, lines)).isEmpty();
    }

    // A lesson's own texts, for the kinds of file it is for. body: its section, or its parts; the sign of a diff is no part of a line.
    static boolean secret(List<String> globs, String say, List<String> body) {
        List<String> files = globs.stream().flatMap(g -> Tokens.samples(g).stream()).distinct().toList(), lines = new ArrayList<>(List.of(say));
        for (String line : body) lines.add(!line.isEmpty() && " +-".indexOf(line.charAt(0)) >= 0 ? line.substring(1) : line);
        // a sentence can hold password=... for any kind of file; a colon and a space are part of the sentence
        return DiffRules.said(say) || config(List.of(say.replace(": ", " "))) || secret(files.isEmpty() ? Tokens.samples("**") : files, lines);
    }
}
