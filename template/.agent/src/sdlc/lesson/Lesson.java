package sdlc.lesson;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import java.util.regex.PatternSyntaxException;

import sdlc.core.Ctx;
import sdlc.core.Git;
import sdlc.core.UsageException;
import sdlc.lesson.CodePattern.Hit;
import sdlc.lesson.Tokens.Style;
import sdlc.util.Glob;
import sdlc.util.Proc;
import sdlc.util.SafeOut;

// One lesson that proved itself. say: what to do instead, in the team's words. files, except: globs. find: the wrong code. without: code that
// makes it right: looked for in the code found where that has a "..." for it to stand in, else anywhere in the file. fix: the commit that corrected
// it, "" where it was learned from open edits. diff: the lines of that fix which show the mistake (-) and its correction (+): the proof.
record Lesson(String say, List<String> files, List<String> except, String find, String without, String fix, List<String> diff) {
    // An agent is shown the sentence and the lines, so neither may be long.
    static final int SAY = 300, LINES = 40, CHARS = 2000;

    Lesson {
        files = List.copyOf(files);
        except = List.copyOf(except);
        diff = List.copyOf(diff);
    }

    // What the lesson looks for, ready to run. The style of a language decides how a check is read, so there is one per style.
    Finder finder() {
        return new Finder(this);
    }

    Lesson with(List<String> lines) {
        return new Lesson(say, files, except, find, without, fix, lines);
    }

    static final class Finder {
        final Lesson lesson;
        private final Predicate<String> files, except;
        private final Map<Style, CodePattern> find = new HashMap<>(), without = new HashMap<>();

        private Finder(Lesson lesson) {
            this.lesson = lesson;
            files = Glob.matching(lesson.files);
            except = Glob.matching(lesson.except);
        }

        boolean watches(String path) {
            return files.test(path) && !except.test(path) && !path.equals(Lessons.FILE);
        }

        List<Hit> hits(String path, String text) {
            CodePattern wrong = pattern(find, lesson.find, path);
            List<Hit> hits = wrong == null ? List.of() : wrong.find(text);
            CodePattern right = hits.isEmpty() || lesson.without.isEmpty() ? null : pattern(without, lesson.without, path);
            if (right == null) return hits;
            if (wrong.open()) return hits.stream().filter(h -> right.find(h.source()).isEmpty()).toList();
            return right.find(text).isEmpty() ? hits : List.of();
        }

        // null in a language whose brackets or quotes the check does not fit: there it finds nothing.
        private static CodePattern pattern(Map<Style, CodePattern> known, String source, String path) {
            Style style = Tokens.style(path);
            if (!known.containsKey(style)) {
                try {
                    known.put(style, CodePattern.of(source, style));
                } catch (UsageException e) {
                    known.put(style, null);
                }
            }
            return known.get(style);
        }

        // Whether the lines kept with the lesson still show what it says: the check finds the mistake in the lines before and not after.
        boolean shownByItsLines(String path) {
            return !hits(path, side('-')).isEmpty() && hits(path, side('+')).isEmpty();
        }

        private String side(char sign) {
            StringBuilder text = new StringBuilder();
            for (String line : lesson.diff) if (line.charAt(0) == ' ' || line.charAt(0) == sign) text.append(line, 1, line.length()).append('\n');
            return text.toString();
        }
    }

    boolean linesFit() {
        return diff.size() <= LINES && diff.stream().mapToInt(l -> l.length() + 1).sum() <= CHARS;
    }

    // Why the lesson has no proof here and so says nothing; "" when it has one.
    String unproven() {
        if (diff.isEmpty()) return "it does not hold the lines of a fix";
        Finder finder = finder();
        if (files.stream().flatMap(g -> Tokens.samples(g).stream()).noneMatch(finder::shownByItsLines)) return "its check does not find the mistake in its own lines, or finds it in the corrected ones";
        return commitMissing() && !shallow() ? "its commit " + fix + " is not in this repository" : "";
    }

    boolean commitMissing() {
        return !fix.isEmpty() && Git.commitId(fix).isEmpty();
    }

    // A shallow clone lacks old commits, so there a missing one says nothing about the lesson.
    private static boolean shallow() {
        return Proc.run(Ctx.root, "git", "rev-parse", "--is-shallow-repository").out().strip().equals("true");
    }

    void valid() {
        if (say.isBlank() || say.length() > SAY) throw new UsageException("a lesson says in one sentence of at most " + SAY + " signs what to do instead");
        if (files.isEmpty()) throw new UsageException("a lesson names the files it is for");
        for (List<String> globs : List.of(files, except)) for (String glob : globs) readable(glob);
        if (find.isEmpty()) throw new UsageException("a lesson has a check: `find`");
        if (!fix.isEmpty() && !fix.matches("[0-9a-f]{7,64}")) throw new UsageException("`fix` takes the id of a commit");
        if (!linesFit()) throw new UsageException("its lines are more than " + LINES + " or longer than " + CHARS + " signs");
        for (String glob : files) fits(Tokens.samples(glob).stream().map(Tokens::style).toList());
    }

    // The check is code in one of these styles, else what is wrong with it in the first.
    private void fits(List<Style> styles) {
        UsageException wrong = null;
        for (Style style : styles) {
            try {
                CodePattern.of(find, style);
                if (!without.isEmpty()) CodePattern.of(without, style);
                return;
            } catch (UsageException e) {
                if (wrong == null) wrong = e;
            }
        }
        if (wrong != null) throw wrong;
    }

    static void readable(String glob) {
        try {
            Glob.any(List.of(glob), "");
        } catch (PatternSyntaxException e) {
            throw new UsageException("the file pattern `" + SafeOut.oneLine(SafeOut.abbreviate(glob, 80)) + "` cannot be read: a { in it is not closed");
        }
    }
}
