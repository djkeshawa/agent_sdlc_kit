package sdlc.lesson;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import sdlc.core.Ctx;
import sdlc.core.UsageException;

// docs/agent/proven-lessons.md: one section per lesson, for people to read and review. Nobody has to read it before coding: the kit says a
// lesson when it is needed. A lesson that has no proof stays in docs/agent/lessons.md, which agents do read.
final class Lessons {
    private Lessons() {}

    static final String FILE = "docs/agent/proven-lessons.md";
    static final String PLAIN = "docs/agent/lessons.md";
    static final String TITLE = """
            # Proven lessons

            Mistakes this team corrected once, each with a check that finds the mistake in the old code and not in the
            corrected code. The kit watches these and speaks up when a change repeats one, so nobody needs to read this file
            before coding. `java .agent/Sdlc.java lesson learn` adds a lesson. People review, correct or remove them here.
            """;

    // problems: a section that cannot be used, with the reason. The others still count.
    record Read(List<Lesson> lessons, List<String> problems) {}

    static Read ofCheckout() {
        Path file = Ctx.root.resolve(FILE);
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) return new Read(List.of(), List.of());
        try {
            return parse(Files.readString(file));
        } catch (IOException e) {
            return new Read(List.of(), List.of(FILE + " cannot be read: " + e.getMessage()));
        }
    }

    static Read parse(String text) {
        List<Lesson> lessons = new ArrayList<>();
        List<String> problems = new ArrayList<>();
        if (text == null) return new Read(lessons, problems);
        String say = null;
        List<String> body = new ArrayList<>();
        boolean fenced = false;
        for (String line : (text.replace("\r\n", "\n") + "\n## ").split("\n", -1)) {
            if (line.startsWith("```")) fenced = !fenced;
            if (!line.startsWith("## ") || fenced) {
                body.add(line);
                continue;
            }
            if (say != null) {
                try {
                    lessons.add(section(say, body));
                } catch (UsageException e) {
                    problems.add("\"" + say + "\" in " + FILE + ": " + e.getMessage());
                }
            }
            say = line.substring(3).strip();
            body.clear();
        }
        return new Read(lessons, problems);
    }

    private static Lesson section(String say, List<String> body) {
        String find = "", without = "", test = "", fix = "";
        List<String> files = new ArrayList<>(), except = new ArrayList<>(), diff = new ArrayList<>();
        boolean fenced = false;
        for (String line : body) {
            if (line.startsWith("```")) fenced = !fenced;
            else if (fenced) diff.add(line.isEmpty() ? " " : line);
            else if (line.startsWith("- ") && line.contains(":")) {
                String key = line.substring(2, line.indexOf(':')).strip(), value = line.substring(line.indexOf(':') + 1).strip();
                switch (key) {
                    case "files" -> files.addAll(codes(value));
                    case "except" -> except.addAll(codes(value));
                    case "find" -> find = one(key, value);
                    case "without" -> without = one(key, value);
                    case "test" -> test = one(key, value);
                    case "fix" -> fix = one(key, value);
                    default -> throw new UsageException("`" + key + "` is no part of a lesson");
                }
            }
        }
        Lesson lesson = new Lesson(say, files, except, find, without, test, fix, diff);
        lesson.valid();
        return lesson;
    }

    private static String one(String key, String value) {
        List<String> codes = codes(value);
        if (codes.size() != 1) throw new UsageException("`" + key + "` takes one value between backticks");
        return codes.get(0);
    }

    // The parts between backticks, each closed by as many as opened it.
    private static List<String> codes(String value) {
        List<String> out = new ArrayList<>();
        for (int i = value.indexOf('`'); i >= 0; i = value.indexOf('`', i)) {
            int n = 0;
            while (i + n < value.length() && value.charAt(i + n) == '`') n++;
            int end = value.indexOf("`".repeat(n), i + n);
            if (end < 0) break;
            String code = value.substring(i + n, end);
            out.add(n > 1 ? code.strip() : code);
            i = end + n;
        }
        return out;
    }

    static String code(String text) {
        int run = 0, longest = 0;
        for (char c : text.toCharArray()) longest = Math.max(longest, run = c == '`' ? run + 1 : 0);
        String fence = "`".repeat(longest + 1);
        return longest == 0 ? "`" + text + "`" : fence + " " + text + " " + fence;
    }

    static String section(Lesson l) {
        StringBuilder md = new StringBuilder("## ").append(l.say()).append('\n');
        md.append("- files: ").append(String.join(", ", l.files().stream().map(Lessons::code).toList())).append('\n');
        if (!l.except().isEmpty()) md.append("- except: ").append(String.join(", ", l.except().stream().map(Lessons::code).toList())).append('\n');
        if (!l.find().isEmpty()) md.append("- find: ").append(code(l.find())).append('\n');
        if (!l.without().isEmpty()) md.append("- without: ").append(code(l.without())).append('\n');
        if (l.byTest()) md.append("- test: ").append(code(l.test())).append('\n');
        if (!l.fix().isEmpty()) md.append("- fix: ").append(code(l.fix())).append('\n');
        if (!l.diff().isEmpty()) md.append("```diff\n").append(String.join("\n", l.diff())).append("\n```\n");
        return md.toString();
    }

    static void add(Lesson lesson) {
        lesson.valid();
        Path file = Ctx.root.resolve(FILE);
        for (Path at = file; !at.equals(Ctx.root); at = sdlc.util.Fs.parent(at)) {
            if (Files.isSymbolicLink(at)) throw new UsageException(Ctx.rel(at) + " is a link, and the kit writes no file through a link");
        }
        try {
            sdlc.util.Fs.makeParent(file);
            String text = Files.exists(file) ? Files.readString(file) : TITLE;
            if (parse(text).lessons().stream().anyMatch(l -> l.say().equals(lesson.say()))) throw new UsageException("a lesson \"" + lesson.say() + "\" is in " + FILE + " already. Edit it there");
            Files.writeString(file, text + (text.endsWith("\n") ? "" : "\n") + "\n" + section(lesson));
        } catch (IOException e) {
            throw new UsageException(FILE + " cannot be written: " + e.getMessage());
        }
    }
}
