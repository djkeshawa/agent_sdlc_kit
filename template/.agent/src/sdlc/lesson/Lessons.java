package sdlc.lesson;

import java.io.IOException;
import java.nio.charset.CharacterCodingException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

import sdlc.core.Ctx;
import sdlc.core.UsageException;
import sdlc.util.SafeOut;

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

    private static final Pattern MERGE = Pattern.compile("(<{7}|\\|{7}|>{7})( .*)?|={7}");

    // problems: a section that cannot be used, with the reason. The others still count.
    record Read(List<Lesson> lessons, List<String> problems) {
        boolean empty() {
            return lessons.isEmpty() && problems.isEmpty();
        }
    }

    static boolean there() {
        return Files.isRegularFile(Ctx.root.resolve(FILE), LinkOption.NOFOLLOW_LINKS);
    }

    // The file as it is on disk, everywhere: a lesson only informs, so a change that edits it takes nothing away that would hold it back.
    static Read ofCheckout() {
        if (!there()) return new Read(List.of(), List.of());
        try {
            Path file = Ctx.root.resolve(FILE);
            if (Files.size(file) > Fix.MAX_CHARS) return new Read(List.of(), List.of(FILE + " is larger than 1 MB, so no lesson is used"));
            return parse(Files.readString(file));
        } catch (CharacterCodingException e) {
            return new Read(List.of(), List.of(FILE + " is not UTF-8 text, so no lesson is used"));
        } catch (IOException e) {
            return new Read(List.of(), List.of(FILE + " cannot be read, so no lesson is used: " + e.getMessage()));
        }
    }

    // A line "## " always starts the next lesson, so a section that is not closed costs only itself. Every line of a diff starts with a sign or a
    // space, so one that starts with ## or with a merge marker is none of it.
    static Read parse(String text) {
        List<Lesson> lessons = new ArrayList<>();
        List<String> problems = new ArrayList<>();
        if (text == null) return new Read(lessons, problems);
        String say = null;
        List<String> body = new ArrayList<>();
        int nr = 0, from = 1, conflict = 0, marker = 0; // the line of the open <<<<<<<, and of a marker that touches this section
        for (String line : (text.replace("\r\n", "\n") + "\n## ").split("\n", -1)) {
            nr++;
            if (MERGE.matcher(line).matches()) {
                if (line.charAt(0) == '<') conflict = nr;
                else if (marker == 0 && (say != null || line.charAt(0) == '>')) marker = nr;
                if (line.charAt(0) == '>') conflict = 0;
                continue;
            }
            if (!line.startsWith("## ")) {
                body.add(line);
                if (marker == 0 && !line.isBlank()) marker = conflict;
                continue;
            }
            if (say != null && Shown.secret(named(body), say, body)) problems.add("the lesson in line " + from + " of " + FILE + " looks like it holds a password or a token, so it is neither used nor shown");
            else try {
                if (marker > 0) throw new UsageException("a merge left its markers in the file (line " + marker + ")");
                if (say != null) lessons.add(section(say, body));
            } catch (UsageException e) {
                problems.add((say == null ? "" : "\"" + SafeOut.abbreviate(say, 80) + "\" in ") + FILE + ": " + e.getMessage());
            }
            say = line.substring(3).strip();
            body.clear();
            from = nr;
            marker = conflict;
        }
        return new Read(lessons, problems);
    }

    // The files a section says it is for, whether or not the rest of it can be read.
    private static List<String> named(List<String> body) {
        return body.stream().filter(l -> l.startsWith("- files:")).flatMap(l -> codes(l).stream()).toList();
    }

    private static Lesson section(String say, List<String> body) {
        String find = "", without = "", fix = "";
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
                    case "fix" -> fix = one(key, value);
                    default -> throw new UsageException("`" + SafeOut.abbreviate(key, 40) + "` is no part of a lesson");
                }
            }
        }
        if (fenced) throw new UsageException("the ``` that closes its lines is missing");
        Lesson lesson = new Lesson(say, files, except, find, without, fix, diff);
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
        md.append("- find: ").append(code(l.find())).append('\n');
        if (!l.without().isEmpty()) md.append("- without: ").append(code(l.without())).append('\n');
        if (!l.fix().isEmpty()) md.append("- fix: ").append(code(l.fix())).append('\n');
        return md.append("```diff\n").append(String.join("\n", l.diff())).append("\n```\n").toString();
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
