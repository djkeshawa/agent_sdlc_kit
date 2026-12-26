package sdlc.lesson;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

import sdlc.core.UsageException;
import sdlc.lesson.CodePattern.Hit;
import sdlc.lesson.Tokens.Style;
import sdlc.util.Glob;

// One lesson that proved itself. say: what to do instead, in the team's words. files, except: globs. find: the wrong code. without: code that
// makes it right: looked for in the code found where that has a "..." for it to stand in, else anywhere in the file. test: a test file that fails with the mistake, in place of find. fix: the commit that corrected it.
// diff: the lines of that fix which show the mistake (-) and its correction (+), so the proof goes with the lesson.
record Lesson(String say, List<String> files, List<String> except, String find, String without, String test, String fix, List<String> diff) {
    Lesson {
        files = List.copyOf(files);
        except = List.copyOf(except);
        diff = List.copyOf(diff);
    }

    boolean byTest() {
        return !test.isEmpty();
    }

    // What the lesson looks for, ready to run. The style of a language decides how a check is read, so there is one per style.
    Finder finder() {
        return new Finder(this);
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
            List<Hit> hits = anyway(path, text);
            if (hits.isEmpty() || lesson.without.isEmpty()) return hits;
            CodePattern wrong = pattern(find, lesson.find, path);
            CodePattern right = pattern(without, lesson.without, path);
            if (right == null) return hits;
            if (wrong.open()) return hits.stream().filter(h -> right.find(h.source()).isEmpty()).toList();
            return right.find(text).isEmpty() ? hits : List.of();
        }

        // The code of the check whether or not the code of --without is there.
        List<Hit> anyway(String path, String text) {
            CodePattern wrong = text == null || lesson.find.isEmpty() ? null : pattern(find, lesson.find, path);
            return wrong == null ? List.of() : wrong.find(text);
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

    // The hits of now that were not there before, by their code: a place that only moved is not new.
    static List<Hit> added(List<Hit> now, List<Hit> before) {
        List<String> left = new ArrayList<>(before.stream().map(Hit::code).toList());
        return now.stream().filter(h -> !left.remove(h.code())).toList();
    }

    void valid() {
        if (say.isBlank() || say.length() > 300) throw new UsageException("a lesson says in one sentence of at most 300 signs what to do instead");
        if (files.isEmpty()) throw new UsageException("a lesson names the files it is for");
        if (find.isEmpty() == test.isEmpty()) throw new UsageException("a lesson has one proof: `find` or `test`");
        if (find.isEmpty()) return;
        for (Style style : files.stream().map(Tokens::style).distinct().toList()) {
            CodePattern.of(find, style);
            if (!without.isEmpty()) CodePattern.of(without, style);
        }
    }
}
