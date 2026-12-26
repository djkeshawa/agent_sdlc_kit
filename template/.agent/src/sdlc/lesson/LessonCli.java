package sdlc.lesson;

import java.io.PrintStream;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

import sdlc.check.Change;
import sdlc.check.Check;
import sdlc.check.DiffRules;
import sdlc.core.Ctx;
import sdlc.core.UsageException;
import sdlc.lesson.Fix.Place;
import sdlc.lesson.Fix.Proof;
import sdlc.lesson.Places.Wrote;
import sdlc.util.Glob;
import sdlc.util.SafeOut;

// sdlc lesson learn: from the change that corrected a mistake to a check that finds the mistake again. sdlc lesson list: what the kit watches.
public final class LessonCli {
    private static final int SHOWN = 8;
    private static final String WITHOUT = "--without '<code>' keeps the check quiet where that code is there too: inside the piece that --find finds when that has a ... of its own, else anywhere in the file.";

    private final PrintStream out = SafeOut.stream(System.out);

    private LessonCli() {}

    public static int run(String[] a, Map<String, String> opt) {
        LessonCli cli = new LessonCli();
        String word = a.length > 1 ? a[1] : "";
        return switch (word) {
            case "learn" -> cli.learn(a.length > 2 && !a[2].startsWith("--") ? a[2] : "", opt);
            case "list" -> cli.list();
            default -> throw new UsageException("usage: java .agent/Sdlc.java lesson learn [<fix commit>] [--find CODE [--without CODE] [--except GLOBS] | --test FILE] [--files GLOBS] [--say TEXT] [--many] | lesson list");
        };
    }

    private static String value(Map<String, String> opt, String key) {
        String v = opt.getOrDefault(key, "").strip();
        if (v.equals("true") || opt.containsKey(key) && v.isEmpty()) throw new UsageException("--" + key + " needs a value");
        return v;
    }

    private int learn(String ref, Map<String, String> opt) {
        String find = value(opt, "find"), without = value(opt, "without"), test = Glob.normalize(value(opt, "test")), say = value(opt, "say").replaceAll("\\s+", " ");
        List<String> files = globs(opt, "files"), except = globs(opt, "except");
        if (!find.isEmpty() && !test.isEmpty()) throw new UsageException("give --find or --test: a lesson has one proof");
        if (find.isEmpty() && !(without.isEmpty() && except.isEmpty())) throw new UsageException((without.isEmpty() ? "--except" : "--without") + " goes with --find");
        Fix fix = Fix.of(ref);
        if (fix.change.isEmpty()) throw new UsageException(fix.name() + " changes nothing");
        if (!test.isEmpty()) return byTest(fix, test, files, say);
        return find.isEmpty() ? drafts(fix, ref) : byCheck(fix, new Lesson(say.isEmpty() ? "?" : say, files.isEmpty() ? globs(fix, except, find, without) : files, except, find, without, "", fix.id, List.of()), say, opt.containsKey("many"));
    }

    private static List<String> globs(Map<String, String> opt, String key) {
        return Arrays.stream(value(opt, key).split(",(?![^{]*\\})")).map(String::strip).filter(s -> !s.isEmpty()).map(s -> s.contains("/") ? s : "**/" + s).toList();
    }

    // Without --files: every file of the kind the mistake was in.
    private static List<String> globs(Fix fix, List<String> except, String find, String without) {
        List<String> kinds = fix.before.keySet().stream().map(Drafts::glob).distinct().toList();
        List<String> hit = kinds.stream().filter(g -> {
            return fits(find, g) && !fix.prove(new Lesson("?", List.of(g), except, find, without, "", "", List.of()).finder()).gone().isEmpty();
        }).toList();
        if (!hit.isEmpty()) return hit;
        // where no kind of file proves it, the kinds whose language can hold it, so that the answer is about the check and not about brackets in prose
        List<String> fit = kinds.stream().filter(g -> fits(find, g)).toList();
        return !fit.isEmpty() ? fit : !kinds.isEmpty() ? kinds : List.of("**");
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
            out.println("Change the check, prove the lesson with a test (--test FILE), or keep it as a plain line in " + Lessons.PLAIN + ".");
            return 1;
        }
        List<String> lines = fix.lines(lesson, proof);
        Lesson full = new Lesson(lesson.say(), lesson.files(), lesson.except(), lesson.find(), lesson.without(), "", lesson.fix(), lines);
        out.println("Proven: the check finds the mistake before " + fix.name() + " and not after it.");
        places(proof.gone());
        if (!lines.isEmpty()) out.println("Kept with the lesson as its proof:");
        for (String l : lines) out.println("  " + l);
        out.println("It watches " + String.join(", ", lesson.files()) + (lesson.except().isEmpty() ? "" : ", except " + String.join(", ", lesson.except())) + ".");
        List<Place> today = Places.today(List.of(finder)).get(0);
        if (today.isEmpty()) out.println("The code today has no other place like it.");
        else {
            out.println("Still in the code today: " + count(today.size(), "place") + " like it. Look at each: the same mistake, or a sign that the check is too wide.");
            places(today);
        }
        List<Wrote> wrote = Places.history(List.of(finder), fix.id).get(0);
        history(wrote);
        if (today.isEmpty() && wrote.size() < 2 && proof.gone().size() == 1) out.println("So far it has found only this one place. Would it also find the mistake in another file, with other names? If not, cut more out of it.");
        if (say.isEmpty()) {
            out.println("Not saved yet. To keep it, add: --say \"<what to do instead, in one sentence>\"");
            return 0;
        }
        if (today.size() > Drafts.MANY && !many) {
            out.println("Not saved: more than " + Drafts.MANY + " places match. Narrow the check or --files, or add --many if they are all wrong and only new ones matter.");
            return 1;
        }
        if (lines.isEmpty() && fix.id.isEmpty()) {
            out.println("Not saved: the lines that show it are too far apart to keep with the lesson. Commit the fix, then learn from that commit.");
            return 1;
        }
        return save(full);
    }

    // Many a fix moves the risky code into one place that does it right, and every other place calls that.
    private void helper(List<Place> places) {
        List<String> paths = places.stream().map(Place::path).distinct().toList();
        if (paths.size() == 1) out.println("If that file is the one place where this code is right, add: --except " + SafeOut.oneLine(paths.get(0)));
    }

    private int byTest(Fix fix, String test, List<String> files, String say) {
        if (!fix.after.containsKey(test)) throw new UsageException(test + " is not among the files of the fix (" + fix.name() + "). A test proves a lesson when the fix adds or edits it");
        Predicate<String> tests = Glob.matching(Ctx.cfg.list("paths.test")), main = Glob.matching(Ctx.cfg.list("paths.main"));
        List<String> code = fix.change.files.stream().map(Change.File::path).filter(p -> !p.equals(test) && !tests.test(p)).toList();
        List<String> guarded = !files.isEmpty() ? files : code.stream().anyMatch(main) ? code.stream().filter(main).toList() : code;
        if (guarded.isEmpty()) throw new UsageException("the fix changes only tests. Name the code this lesson is about: --files GLOBS");
        out.println("Running " + test + " on the code before " + fix.name() + " and after it...");
        out.flush();
        Check.TestProof proof = Check.testProof(fix.change, test, 3, 900);
        if (proof.tests().isEmpty()) {
            out.println("Not proven, so nothing was saved: " + proof.why());
            return 1;
        }
        out.println("Proven: " + count(proof.tests().size(), "test") + " of it fail" + (proof.tests().size() == 1 ? "s" : "") + " before the fix and pass" + (proof.tests().size() == 1 ? "es" : "") + " after it: " + String.join(", ", proof.tests()));
        out.println("When a change touches " + String.join(", ", guarded) + ", the agent is told the lesson and this test.");
        if (say.isEmpty()) {
            out.println("Not saved yet. To keep it, add: --say \"<what to do instead, in one sentence>\"");
            return 0;
        }
        return save(new Lesson(say, guarded, List.of(), "", "", test, fix.id, List.of()));
    }

    private int save(Lesson lesson) {
        if (!DiffRules.secrets(Ctx.cfg, Map.of("application.yml", lesson.diff())).isEmpty()) {
            out.println("Not saved: the lines of this fix look like they hold a password or a token, and a lesson is committed. Write the lesson as a plain line in " + Lessons.PLAIN + ".");
            return 1;
        }
        Lessons.add(lesson);
        out.println("Saved in " + Lessons.FILE + ". Commit it with your change: a person reviews it there.");
        return 0;
    }

    private int drafts(Fix fix, String ref) {
        List<Drafts.Draft> drafts = Drafts.of(fix);
        String command = "java .agent/Sdlc.java lesson learn" + (ref.isEmpty() ? "" : " " + ref);
        Predicate<String> tests = Glob.matching(Ctx.cfg.list("paths.test"));
        List<String> changed = fix.after.keySet().stream().filter(tests).toList();
        if (drafts.isEmpty()) {
            out.println("No check could be read off this fix (" + fix.name() + "). Write the code of the mistake yourself:");
            out.println("  " + command + " --find '<code>' --say \"<what to do instead>\"");
        } else {
            out.println("Code that this fix (" + fix.name() + ") took away. Is one of these the mistake? If not, write its code yourself with --find:");
            for (Drafts.Draft d : drafts.subList(0, Math.min(Drafts.SHOWN, drafts.size()))) {
                out.println("  --find " + quoted(d.lesson().find()));
                out.println("      " + (d.today().isEmpty() ? "no other place in the code today" : count(d.today().size(), "place") + " like it in the code today: " + d.today().get(0).path() + ":" + d.today().get(0).hit().line())
                        + "; written in " + count(d.wrote().size(), "past commit"));
            }
            out.println("Keep one: " + command + " --find '...' --say \"<what to do instead>\"");
        }
        out.println("In the code, ... stands for anything (also inside the quotes of a text), $X for one expression (the same name twice: the same code), and $NUMBER, $STRING or $NAME for one of these.");
        out.println(WITHOUT);
        out.println("--files '<globs>' says where to look; without it, in every file of the kind that the fix changed.");
        if (!changed.isEmpty()) out.println("Or by the test of the fix: " + command + " --test " + changed.get(0) + " --say \"<what to do instead>\"");
        out.println("If neither code nor a test can show it, keep it as a plain line in " + Lessons.PLAIN + ".");
        return drafts.isEmpty() ? 1 : 0;
    }

    private static String quoted(String s) {
        return s.contains("'") ? '"' + s.replace("\\", "\\\\").replace("\"", "\\\"").replace("$", "\\$").replace("`", "\\`") + '"' : "'" + s + "'";
    }

    private void history(List<Wrote> wrote) {
        List<Wrote> later = wrote.stream().filter(Wrote::later).toList();
        int before = wrote.size() - later.size();
        out.println("In the last " + Places.COMMITS + " commits: written in " + count(before, "commit") + " before the fix" + (later.isEmpty() ? ", never again after it." : " and again in " + count(later.size(), "commit") + " after it:"));
        for (Wrote w : later.subList(0, Math.min(SHOWN, later.size()))) out.println("  " + w.id().substring(0, 9) + "  " + w.day() + "  " + SafeOut.oneLine(SafeOut.abbreviate(w.subject(), 80)) + "  (" + w.path() + ")");
    }

    private void places(List<Place> places) {
        for (Place p : places.subList(0, Math.min(SHOWN, places.size()))) out.println("  " + SafeOut.oneLine(p.path()) + ":" + p.hit().line() + "  " + SafeOut.oneLine(SafeOut.abbreviate(p.hit().shown(), 120)));
        if (places.size() > SHOWN) out.println("  and " + (places.size() - SHOWN) + " more");
    }

    private static String count(int n, String what) {
        return n + " " + what + (n == 1 ? "" : "s");
    }

    private int list() {
        Lessons.Read read = Lessons.ofCheckout();
        if (read.lessons().isEmpty() && read.problems().isEmpty()) {
            out.println("No proven lesson yet. After a fix: java .agent/Sdlc.java lesson learn <commit>");
            return 0;
        }
        List<List<Place>> today = Places.today(read.lessons().stream().map(Lesson::finder).toList());
        boolean lost = !read.problems().isEmpty();
        for (int i = 0; i < read.lessons().size(); i++) {
            Lesson l = read.lessons().get(i);
            out.println(l.say());
            if (l.byTest()) {
                boolean there = java.nio.file.Files.isRegularFile(Ctx.root.resolve(l.test()));
                out.println(there ? "  proven by the test " + l.test() : "  LOST: its test " + l.test() + " is gone");
                lost |= !there;
                continue;
            }
            boolean proven = Reminder.proven(l);
            lost |= !proven;
            out.println(proven ? "  proven by its check: " + l.find() + (l.without().isEmpty() ? "" : "  without: " + l.without())
                    : "  LOST: " + (l.diff().isEmpty() ? "it holds neither the lines of a fix nor its commit" : "its check no longer finds the mistake in its own lines, or finds it in the corrected ones") + ", so it says nothing");
            if (!today.get(i).isEmpty()) {
                out.println("  " + count(today.get(i).size(), "place") + " in the code today:");
                places(today.get(i));
            }
        }
        for (String p : read.problems()) out.println("NOT USED: " + p);
        return lost ? 1 : 0;
    }
}
