package sdlc.lesson;

import java.io.PrintStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import sdlc.core.UsageException;
import sdlc.lesson.Fix.Place;
import sdlc.lesson.Fix.Proof;
import sdlc.util.SafeOut;

// sdlc lesson learn: from the change that corrected a mistake to a check that finds the mistake again. sdlc lesson list: what the kit watches.
public final class LessonCli {
    private static final int SHOWN = 8, MANY = 20;
    private static final String WITHOUT = "--without '<code>' keeps the check quiet where that code is there too: inside the piece that --find finds when that has a ... of its own, else anywhere in the file.";

    private final PrintStream out = SafeOut.stream(System.out);

    private LessonCli() {}

    public static int run(String[] a, Map<String, String> opt) {
        LessonCli cli = new LessonCli();
        String word = a.length > 1 ? a[1] : "";
        return switch (word) {
            case "learn" -> cli.learn(commit(a), opt);
            case "list" -> cli.list();
            default -> throw new UsageException("usage: java .agent/Sdlc.java lesson learn [<fix commit>] --find CODE [--without CODE] [--files GLOBS] [--except GLOBS] [--say TEXT] [--many] | lesson list");
        };
    }

    // The word that is no option and no value of one, wherever it stands; "" with none.
    private static String commit(String[] a) {
        String commit = "";
        for (int i = 2; i < a.length; i++) {
            if (a[i].startsWith("--")) {
                if (!a[i].equals("--many") && i + 1 < a.length && !a[i + 1].startsWith("--")) i++;
            } else if (commit.isEmpty()) commit = a[i];
            else throw new UsageException("a lesson is learned from one commit, and here are two: " + commit + " and " + a[i] + ". Put a text with spaces between quotes");
        }
        return commit;
    }

    private static String value(Map<String, String> opt, String key) {
        String v = opt.getOrDefault(key, "").strip();
        if (v.equals("true") || opt.containsKey(key) && v.isEmpty()) throw new UsageException("--" + key + " needs a value");
        return v;
    }

    private int learn(String ref, Map<String, String> opt) {
        String find = value(opt, "find"), without = value(opt, "without"), say = value(opt, "say").replaceAll("\\s+", " ");
        List<String> files = globs(opt, "files"), except = globs(opt, "except");
        if (find.isEmpty()) throw new UsageException("write the code of the mistake: lesson learn " + (ref.isEmpty() ? "<fix commit>" : ref) + " --find '<code>', where $X stands for one expression and ... for anything");
        Fix fix = Fix.of(ref);
        if (fix.change.isEmpty()) throw new UsageException(fix.name() + " changes nothing");
        return byCheck(fix, new Lesson(say.isEmpty() ? "?" : say, files.isEmpty() ? globs(fix, except, find, without) : files, except, find, without, fix.id, List.of()), say, opt.containsKey("many"));
    }

    private static List<String> globs(Map<String, String> opt, String key) {
        List<String> globs = Arrays.stream(value(opt, key).split(",(?![^{]*\\})")).map(String::strip).filter(s -> !s.isEmpty()).map(s -> s.contains("/") ? s : "**/" + s).toList();
        globs.forEach(Lesson::readable);
        return globs;
    }

    // Without --files: every file of the kind the mistake was in.
    private static List<String> globs(Fix fix, List<String> except, String find, String without) {
        List<String> kinds = fix.before.keySet().stream().map(LessonCli::glob).distinct().toList();
        List<String> hit = kinds.stream().filter(g -> {
            return fits(find, g) && !fix.prove(new Lesson("?", List.of(g), except, find, without, "", List.of()).finder()).gone().isEmpty();
        }).toList();
        if (!hit.isEmpty()) return hit;
        // where no kind of file proves it, the kinds whose language can hold it, so that the answer is about the check and not about brackets in prose
        List<String> fit = kinds.stream().filter(g -> fits(find, g)).toList();
        return !fit.isEmpty() ? fit : !kinds.isEmpty() ? kinds : List.of("**");
    }

    private static String glob(String path) {
        String name = path.substring(path.lastIndexOf('/') + 1), ext = name.contains(".") ? "*" + name.substring(name.lastIndexOf('.')) : name;
        for (String root : List.of("src/main/", "src/test/")) if (path.startsWith(root) || path.contains("/" + root)) return "**/" + root + "**/" + ext;
        return "**/" + ext;
    }

    private static boolean fits(String find, String glob) {
        try {
            CodePattern.of(find, Tokens.style(glob));
            return true;
        } catch (UsageException e) {
            return false;
        }
    }

    private int byCheck(Fix fix, Lesson lesson, String say, boolean many) {
        lesson.valid();
        Lesson.Finder finder = lesson.finder();
        Proof proof = fix.prove(finder);
        if (!proof.proven()) {
            out.println("Not proven, so nothing was saved.");
            if (!proof.wrote().isEmpty()) {
                out.println("The check also finds what the fix itself wrote:");
                places(proof.wrote());
                helper(proof.wrote());
            } else if (fix.before.keySet().stream().noneMatch(finder::watches)) out.println("The fix (" + fix.name() + ") changes no file of " + String.join(", ", lesson.files()) + ".");
            else if (fix.before.entrySet().stream().allMatch(e -> !finder.watches(e.getKey()) || finder.hits(e.getKey(), e.getValue()).isEmpty())) out.println("The check finds nothing in the code before the fix (" + fix.name() + ").");
            else {
                out.println("The check finds the same places before and after the fix (" + fix.name() + "), so it does not see what the fix changed:");
                List<Place> same = fix.after.entrySet().stream().filter(e -> finder.watches(e.getKey())).flatMap(e -> finder.hits(e.getKey(), e.getValue()).stream().map(h -> new Place(e.getKey(), h))).toList();
                places(same);
                if (same.stream().noneMatch(p -> fix.before.containsKey(p.path()) && !finder.hits(p.path(), fix.before.get(p.path())).isEmpty())) helper(same);
            }
            if (!lesson.without().isEmpty()) out.println(WITHOUT);
            out.println("Change the check, or keep the lesson as a plain line in " + Lessons.PLAIN + ".");
            return 1;
        }
        out.println("Proven: the check finds the mistake before " + fix.name() + " and not after it.");
        places(proof.gone());
        Lesson full = lesson.with(fix.lines(lesson, proof));
        if (full.diff().isEmpty()) {
            out.println("Not saved: the lines that show it are too long or too far apart to keep with the lesson as its proof. Keep it as a plain line in " + Lessons.PLAIN + ".");
            return 1;
        }
        if (secret(full, proof.gone())) {
            out.println("Not saved: this lesson looks like it holds a password or a token, and a lesson is committed. Write it as a plain line without that in " + Lessons.PLAIN + ".");
            return 1;
        }
        out.println("Kept with the lesson as its proof:");
        for (String l : full.diff()) out.println("  " + l);
        out.println("It watches " + String.join(", ", lesson.files()) + (lesson.except().isEmpty() ? "" : ", except " + String.join(", ", lesson.except())) + ".");
        List<Place> today = Places.today(List.of(finder)).get(0);
        if (today.isEmpty()) out.println("The code today has no other place like it.");
        else {
            out.println("Still in the code today: " + count(today.size(), "place") + " like it. Look at each: the same mistake, or a sign that the check is too wide.");
            places(today);
        }
        if (today.isEmpty() && proof.gone().size() == 1) out.println("So far it has found only this one place. Would it also find the mistake in another file, with other names? If not, cut more out of it.");
        if (say.isEmpty()) {
            out.println("Not saved yet. To keep it, add: --say \"<what to do instead, in one sentence>\"");
            return 0;
        }
        if (today.size() > MANY && !many) {
            out.println("Not saved: more than " + MANY + " places match. Narrow the check or --files, or add --many if they are all wrong and only new ones matter.");
            return 1;
        }
        Lessons.add(full);
        out.println("Saved in " + Lessons.FILE + ". Commit it with your change: a person reviews it there.");
        return 0;
    }

    private static boolean secret(Lesson l, List<Place> gone) {
        List<String> own = List.of(l.find(), l.without()), globs = new ArrayList<>(l.files());
        gone.forEach(p -> globs.add(p.path()));
        // it is committed, so its lines are held to the stricter rule, whatever file they are from
        return Shown.config(l.diff()) || Shown.secret(globs, l.say(), l.diff()) || Shown.secret(globs, l.say(), own);
    }

    // Many a fix moves the risky code into one place that does it right, and every other place calls that.
    private void helper(List<Place> places) {
        List<String> paths = places.stream().map(Place::path).distinct().toList();
        if (paths.size() == 1) out.println("If that file is the one place where this code is right, add: --except " + SafeOut.oneLine(paths.get(0)));
    }

    private void places(List<Place> places) {
        for (Place p : places.subList(0, Math.min(SHOWN, places.size()))) out.println("  " + Shown.code(p));
        if (places.size() > SHOWN) out.println("  and " + (places.size() - SHOWN) + " more");
    }

    private static String count(int n, String what) {
        return n + " " + what + (n == 1 ? "" : "s");
    }

    private int list() {
        Lessons.Read read = Lessons.ofCheckout();
        if (read.empty()) {
            out.println("No proven lesson yet. After a fix: java .agent/Sdlc.java lesson learn <commit> --find '<code of the mistake>'");
            return 0;
        }
        List<List<Place>> today = Places.today(read.lessons().stream().map(Lesson::finder).toList());
        boolean lost = !read.problems().isEmpty();
        for (int i = 0; i < read.lessons().size(); i++) {
            Lesson l = read.lessons().get(i);
            String why = l.unproven();
            lost |= !why.isEmpty();
            out.println(l.say());
            out.println(!why.isEmpty() ? "  NOT PROVEN: " + why + ", so it says nothing" : "  proven by its check: " + l.find() + (l.without().isEmpty() ? "" : "  without: " + l.without()));
            if (l.commitMissing()) out.println("  its commit " + l.fix() + " is not in this repository (a squash merge or a shallow clone?)");
            if (!today.get(i).isEmpty()) {
                out.println("  " + count(today.get(i).size(), "place") + " in the code today:");
                places(today.get(i));
            }
        }
        for (String p : read.problems()) out.println("NOT USED: " + p);
        return lost ? 1 : 0;
    }
}
