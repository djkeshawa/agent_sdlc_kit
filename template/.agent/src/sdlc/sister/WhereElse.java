package sdlc.sister;

import java.io.PrintStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import java.util.regex.Pattern;

import sdlc.check.Change;
import sdlc.core.Ctx;
import sdlc.core.Git;
import sdlc.core.UsageException;
import sdlc.sister.Functions.Function;
import sdlc.sister.Sisters.Changed;
import sdlc.sister.Sisters.Sister;
import sdlc.util.SafeOut;

// sdlc where-else: after a fix, the other places that do the same job and may have the same mistake. A hint to look, never a verdict: with the
// workflow on it is one note at a commit, and nothing fails on it.
public final class WhereElse {
    private static final int SHOWN = 20, AT_COMMIT = 10, MANY = 6, MAX_FILES = 40;
    private static final long LIMIT_MS = 3000;
    // alike enough to name at a commit nobody asked about, and to name when asked
    private static final double CLEAR = 0.4, FAINT = 0.2;
    private static final Pattern FIX = Pattern.compile("(?i)\\b(fix(e[sd])?|bug(fix)?|hotfix|defect)\\b");

    private WhereElse() {}

    public static int run(String[] a) {
        if (a.length > 2 || a.length == 2 && a[1].startsWith("-")) throw new UsageException("usage: java .agent/Sdlc.java where-else [<fix commit>]");
        PrintStream out = SafeOut.stream(System.out);
        Change change = change(a.length == 2 ? a[1] : "");
        Sisters s = Sisters.changedBy(change.files.stream().map(Change.File::path).toList(), change::before, change::after);
        if (s.changed.isEmpty()) {
            out.println("This change edits no function that the kit can read (Java, Kotlin, Groovy, Scala, C#, Go, Rust, JavaScript, TypeScript or Python), so it has nothing to compare. A change of only a text in quotes or a Python decorator is not seen.");
            return 0;
        }
        s.lookIn(change.head);
        List<String> lines = lines(s, FAINT, SHOWN);
        out.println(lines.isEmpty() ? "No other function does a job like " + names(s) + "." : text(s, lines));
        List<Function> right = s.found.stream().filter(x -> x.cured() && x.score() >= FAINT).map(Sister::function).toList();
        if (!right.isEmpty()) out.println("Already with what the change added: " + right.get(0).name() + " in " + SafeOut.oneLine(right.get(0).path()) + (right.size() > 1 ? " and " + (right.size() - 1) + " more" : "") + ".");
        return 0;
    }

    private static Change change(String ref) {
        if (ref.isEmpty()) {
            Change open = Change.of("HEAD");
            if (!open.isEmpty()) return open;
            ref = "HEAD";
        }
        String commit = Git.commitId(ref);
        if (commit.isEmpty()) throw new UsageException(ref + " is not a commit of this repository. Name the commit of the fix");
        return Change.ofCommit(commit);
    }

    // At a commit whose subject speaks of a fix, with the workflow on: the note, or an empty text. It never stops a commit: it reads only, and a
    // failure of its own or more time than the limit is silence.
    public static String atCommit(String subject, Supplier<List<String>> staged) {
        return atCommit(subject, staged, LIMIT_MS);
    }

    public static String atCommit(String subject, Supplier<List<String>> staged, long limitMillis) {
        if (!FIX.matcher(subject).find() || !Ctx.cfg.workflow()) return "";
        String[] note = {""};
        Thread work = new Thread(() -> {
            try {
                note[0] = note(staged.get());
            } catch (Throwable ignored) {
            }
        });
        work.setDaemon(true);
        work.start();
        try {
            work.join(limitMillis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return work.isAlive() ? "" : note[0];
    }

    // HEAD against the index: what the commit holds, whatever else is open.
    private static String note(List<String> staged) {
        String head = Git.head();
        if (staged.isEmpty() || staged.size() > MAX_FILES || head.isEmpty()) return "";
        Map<String, String> before = new HashMap<>(), after = new HashMap<>();
        Git.readFiles(Ctx.root, head, staged, before::put);
        Git.readFiles(Ctx.root, "", staged, after::put);
        Sisters s = Sisters.changedBy(staged, before::get, after::get);
        if (s.changed.isEmpty() || s.changed.size() > MANY) return "";
        List<String> lines = lines(s.lookIn(""), CLEAR, AT_COMMIT);
        return lines.isEmpty() ? "" : text(s, lines);
    }

    private static String text(Sisters s, List<String> lines) {
        return "Where else? This fix changes " + names(s) + ". These do a similar job and do not have what it added:\n" + String.join("\n", lines)
                + "\nLook at each: does it have the same mistake? Correct those too, and tell the person which you left and why.";
    }

    private static String names(Sisters s) {
        List<String> names = s.changed.stream().map(Changed::before).map(f -> f.name()).distinct().toList();
        return String.join(", ", names.subList(0, Math.min(4, names.size()))) + (names.size() > 4 ? " and " + (names.size() - 4) + " more" : "");
    }

    // One line a file, as sisters often live together.
    private static List<String> lines(Sisters s, double least, int most) {
        Map<String, List<String>> files = new LinkedHashMap<>();
        s.found.stream().filter(x -> !x.cured() && x.score() >= least).limit(most).map(Sister::function).forEach(f -> files.computeIfAbsent(f.path(), p -> new ArrayList<>()).add(f.name() + ":" + f.at()));
        return files.entrySet().stream().map(e -> "  " + SafeOut.oneLine(e.getKey()) + "  " + String.join(", ", e.getValue())).toList();
    }
}
