package sdlc.guard;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import sdlc.core.Locks;
import sdlc.guard.TypedWords.Code;
import sdlc.guard.TypedWords.Part;
import sdlc.guard.TypedWords.Unsure;
import sdlc.guard.TypedWords.Word;

// Code typed into a command (python3 - <<'EOF', node - <<'EOF'), without the workflow. It runs without a question when the guard can see that it only
// reads and writes files that it names itself: every name in it is on a list, so it reaches no other module, no program and no network, and every
// file name is written out in it. The names a variable, a loop or a function of the program hands on are followed, as if the program had no order:
// a name stands for each value it is ever given. What the guard does not know, it asks about; nothing here refuses.
abstract sealed class TypedCode permits TypedPython, TypedJs {
    // What a piece of code may give: a text, a list, a mapping, or anything else
    sealed interface Value {}

    record Text(String text) implements Value {}

    record Items(List<Set<Value>> items) implements Value {}

    record Mapping(List<Set<Value>> keys, List<Set<Value>> values) implements Value {}

    enum Other implements Value { VALUE }

    /** What the name gives whose values are being looked for: sub(p, ...) hands p on under the name p. */
    record Again(String name) implements Value {}

    static final Set<Value> UNKNOWN = Set.of(Other.VALUE);
    private static final int MOST_VALUES = 400, MOST_STEPS = 200_000;
    private static final Pattern NAME_WORD = Pattern.compile("[A-Za-z0-9_./@~+-]+");
    private static final Pattern PLAIN_PATH = Pattern.compile("[A-Za-z0-9_./@+,=-]+");
    // e.key and process.env in the text of a program are no files: only a text that is nothing but this word is read as a name
    private static final Pattern MEMBER = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*(?:\\.[A-Za-z_][A-Za-z0-9_]*)*\\.(?:key|env)\\.?");

    final Guard g;
    private final boolean js;
    final List<Code> codes = new ArrayList<>();
    final Map<String, List<Supplier<Set<Value>>>> given = new HashMap<>();
    final Map<String, Integer> functions = new HashMap<>();
    final Set<String> changed = new HashSet<>(); // lists that the program changes after it made them
    boolean allChanged;
    final Set<String> written = new LinkedHashSet<>();
    private final Map<String, Set<Value>> known = new HashMap<>();
    private final Set<String> busy = new HashSet<>();
    private int steps;

    TypedCode(Guard g, boolean js) {
        this.g = g;
        this.js = js;
    }

    /** Why the guard has to ask about this program, or null. alone: python3 -I. quiet: nothing in the line before it can have made a file. wrote: gets
        the files it writes. */
    static String question(Guard g, boolean js, boolean alone, boolean quiet, String text, Set<String> wrote) {
        try {
            TypedCode program = js ? new TypedJs(g) : new TypedPython(g, alone, quiet);
            program.add(TypedWords.read(text, js));
            program.read();
            for (Code c : program.codes) program.texts(c);
            wrote.addAll(program.written);
            return null;
        } catch (Unsure e) {
            return e.getMessage();
        } catch (RuntimeException | StackOverflowError e) {
            return "has a form the guard cannot read";
        }
    }

    abstract void read();

    private void add(Code code) {
        codes.add(code);
        for (Word w : code.words()) if (w.parts() != null) for (Part p : w.parts()) if (p.code() != null) add(p.code());
    }

    // ---- the words of the program that name a file

    // No text of the program names a guardrail file or one with credentials, whether it is used as a name or not: a name put together from pieces is
    // the one thing this cannot see, and the values below see most of those.
    private void texts(Code code) {
        Locks.Snapshot locks = Locks.current(g.root);
        for (Word w : code.words()) {
            if (w.kind() != 's') continue;
            Matcher m = NAME_WORD.matcher(w.text());
            while (m.find()) if (guarded(m.group(), locks, w.text().strip().equals(m.group()))) throw new Unsure("names `" + m.group() + "`, a guardrail file or one with credentials");
        }
    }

    private boolean guarded(String word, Locks.Snapshot locks, boolean whole) {
        String root = g.root + "/", name = word.replaceFirst("(?<=[^./])\\.+$", "");
        if (name.startsWith(root)) name = name.substring(root.length()); // the project may lie in PROJECT/.claude/worktrees
        if (!whole && MEMBER.matcher(name).matches()) return false;
        // x/.claude/settings.json too: x may be a link to the project's folder
        for (int from = 0; from >= 0 && from < name.length(); from = name.indexOf('/', from) < 0 ? -1 : name.indexOf('/', from) + 1) {
            String rest = name.substring(from);
            if (!rest.isEmpty() && !rest.startsWith("/") && !rest.startsWith("./") && g.files.named(rest, locks)) return true;
        }
        return false;
    }

    // ---- files

    // Judged as the same write in the shell (cat > FILE) and as the edit tool, whichever says more; a read as cat FILE.
    void file(Set<Value> names, boolean write) {
        for (Value v : names) {
            if (!(v instanceof Text t)) throw new Unsure("opens a file whose name is not written out in it");
            file(t.text(), write);
        }
    }

    private void file(String name, boolean write) {
        if (name.isBlank() || name.startsWith("~") || name.indexOf('\\') >= 0 || sdlc.util.SafeOut.breaksLine(name)) throw new Unsure("opens a file with an odd name");
        Path path = Path.of(name), here;
        for (int k = 1; k < path.getNameCount(); k++) {
            if (path.getName(k).toString().equals("..") && !path.getName(k - 1).toString().equals("..")) throw new Unsure("goes up with .. in the middle of `" + name + "`");
        }
        try {
            here = g.folders.base().toRealPath();
        } catch (IOException e) {
            throw new Unsure("runs in a folder that is not there yet");
        }
        Path full = here.resolve(path).normalize();
        for (Path at : new Path[] {full, real(full)}) {
            if (at.startsWith("/proc") || at.startsWith("/dev") || at.startsWith("/sys")) throw new Unsure("opens `" + name + "`, which is no plain file");
        }
        if (guarded(name, Locks.current(g.root), true) || guarded(g.files.relative(full.toString()), Locks.current(g.root), true)) throw new Unsure("names `" + name + "`, a guardrail file or one with credentials");
        boolean plain = PLAIN_PATH.matcher(name).matches(), outside = g.files.relative(full.toString()).startsWith("..");
        for (String p : List.of(name, full.toString())) {
            Decision d = g.files.checkRead(List.of(p));
            if (write) d = d.strictest(plain ? g.shell.written(p) : g.files.checkEdit(List.of(p)));
            if (write && !outside) d = d.strictest(g.files.scope(g.files.relative(p)));
            if (d.kind() != Decision.Kind.ALLOW) throw new Unsure("opens `" + name + "`: " + d.reason().replaceFirst("^[^:]*: ", "").replaceFirst("\\.$", ""));
        }
        if (!write) return;
        if (g.cfg.isProtectedBranch(g.branch())) throw new Unsure("writes `" + name + "` on the protected branch `" + g.branch() + "`; make a branch of your own first, in a command of its own");
        written.add(g.files.relative(full.toString()));
    }

    private static Path real(Path full) {
        try {
            Path real = Folders.real(full);
            return real == null ? full : real;
        } catch (IOException e) {
            throw new Unsure("opens a file behind a broken link");
        }
    }

    // ---- values

    void give(String name, Supplier<Set<Value>> value) {
        given.computeIfAbsent(name, k -> new ArrayList<>()).add(value);
    }

    // Every value the name is ever given. A name that is made longer by itself (p = p + x) could be anything.
    Set<Value> value(String name) {
        Set<Value> before = known.get(name);
        if (before != null) return before;
        List<Supplier<Set<Value>>> from = given.get(name);
        if (from == null) return UNKNOWN;
        if (!busy.add(name)) return Set.of(new Again(name));
        Set<Value> out = new LinkedHashSet<>();
        for (Supplier<Set<Value>> s : from) out.addAll(s.get());
        busy.remove(name);
        out.remove(new Again(name)); // handed on unchanged it brings no new value; put together with something it is Other
        if ((allChanged || changed.contains(name)) && out.stream().anyMatch(v -> v instanceof Items || v instanceof Mapping)) out = UNKNOWN;
        if (out.stream().noneMatch(Again.class::isInstance)) known.put(name, out);
        return out;
    }

    // What a function of the program gets in this place. It is followed only when the program calls it by its name and does nothing else with it.
    Set<Value> passed(String function, int place, String name) {
        if (functions.getOrDefault(function, 0) != 1 || given.get(function).size() != 1) return UNKNOWN;
        Set<Value> out = new LinkedHashSet<>();
        for (Code c : codes) {
            for (int i = 0; i < c.size(); i++) {
                if (!c.at(i).named(function) || c.at(i - 1).is(".") || defines(c, i)) continue;
                if (!c.at(i + 1).is("(")) return UNKNOWN;
                List<int[]> args = split(c, i + 2, c.match()[i + 1], ",");
                int[] mine = place < args.size() && !keyword(c, args.get(place)) ? args.get(place) : null;
                for (int[] a : args) {
                    if (a[0] >= a[1]) return UNKNOWN; // name()
                    if (c.at(a[0]).is("*") || c.at(a[0]).is("**") || c.at(a[0]).is("...")) return UNKNOWN;
                    if (keyword(c, a) && c.at(a[0]).text().equals(name)) mine = new int[] {a[0] + 2, a[1]};
                }
                if (mine != null) out.addAll(value(c, mine[0], mine[1]));
            }
        }
        return out;
    }

    abstract boolean defines(Code c, int i);

    abstract boolean keyword(Code c, int[] arg);

    // What the words from..to give; anything but the plain forms below is Other
    Set<Value> value(Code c, int from, int to) {
        if (++steps > MOST_STEPS) throw new Unsure("is too long for the guard to follow");
        if (from >= to) return UNKNOWN;
        List<int[]> list = split(c, from, to, ",");
        if (list.size() > 1) return js ? UNKNOWN : items(c, list); // a, b is a tuple in Python, and b in JavaScript
        Set<Value> sum = null;
        for (int[] part : split(c, from, to, "+")) {
            Set<Value> one = joined(c, part[0], part[1]);
            sum = sum == null ? one : pairs(sum, one, this::plus);
        }
        return sum;
    }

    Set<Value> joined(Code c, int from, int to) {
        return simple(c, from, to);
    }

    private Set<Value> simple(Code c, int from, int to) {
        if (from >= to) return UNKNOWN;
        Word first = c.at(from);
        if (first.kind() == 's') {
            Set<Value> out = null;
            for (int k = from; k < to; k++) {
                if (c.at(k).kind() != 's' || js && k > from) return UNKNOWN;
                out = out == null ? text(c.at(k)) : pairs(out, text(c.at(k)), this::plus);
            }
            return out;
        }
        if (first.kind() == 'a' && to == from + 1) return value(first.text());
        if (first.is("(") && c.match()[from] == to - 1) return to == from + 2 ? Set.of(new Items(List.of())) : value(c, from + 1, to - 1);
        if (first.is("[") && c.match()[from] == to - 1) return items(c, split(c, from + 1, to - 1, ","));
        return call(c, from, to);
    }

    abstract Set<Value> call(Code c, int from, int to);

    private Set<Value> text(Word w) {
        if (w.parts() == null) return Set.of(new Text(w.text()));
        Set<Value> out = Set.of(new Text(""));
        for (Part p : w.parts()) {
            Set<Value> piece = p.code() == null ? Set.of(new Text(p.text())) : p.plain() ? value(p.code(), 0, p.code().size()) : UNKNOWN;
            out = pairs(out, piece, (a, b) -> a instanceof Text x && b instanceof Text y ? new Text(x.text() + y.text()) : Other.VALUE);
        }
        return out;
    }

    Set<Value> items(Code c, List<int[]> parts) {
        List<Set<Value>> out = new ArrayList<>();
        for (int[] p : parts) {
            if (p[0] >= p[1] && p == parts.get(parts.size() - 1)) break; // the comma at the end
            if (p[0] >= p[1]) return UNKNOWN; // [, x]
            if (c.at(p[0]).is("*") || c.at(p[0]).is("...")) return UNKNOWN;
            out.add(value(c, p[0], p[1]));
        }
        return Set.of(new Items(out));
    }

    interface Two {
        Value of(Value a, Value b);
    }

    static Set<Value> pairs(Set<Value> a, Set<Value> b, Two two) {
        if (a.stream().anyMatch(TypedCode::open) || b.stream().anyMatch(TypedCode::open)) return UNKNOWN;
        if (a.size() * b.size() > MOST_VALUES) throw new Unsure("puts too many names together for the guard to follow");
        Set<Value> out = new LinkedHashSet<>();
        for (Value x : a) for (Value y : b) out.add(two.of(x, y));
        return out;
    }

    private static boolean open(Value v) {
        return v instanceof Other || v instanceof Again;
    }

    private Value plus(Value a, Value b) {
        if (a instanceof Text x && b instanceof Text y) return new Text(x.text() + y.text());
        if (js || !(a instanceof Items x) || !(b instanceof Items y)) return Other.VALUE;
        List<Set<Value>> all = new ArrayList<>(x.items());
        all.addAll(y.items());
        return new Items(all);
    }

    // The values a loop goes over
    static Set<Value> each(Set<Value> all) {
        Set<Value> out = new LinkedHashSet<>();
        for (Value v : all) {
            if (v instanceof Items i) i.items().forEach(out::addAll);
            else if (v instanceof Mapping m) m.keys().forEach(out::addAll);
            else return UNKNOWN;
        }
        return out;
    }

    // a, b = ...: the value in this place
    static Set<Value> place(Set<Value> all, int at) {
        Set<Value> out = new LinkedHashSet<>();
        for (Value v : all) {
            if (!(v instanceof Items i) || at >= i.items().size()) return UNKNOWN;
            out.addAll(i.items().get(at));
        }
        return out;
    }

    // ---- places in the code

    // The parts between the signs that stand in no brackets of their own. The commas and the = of a lambda's own names cut nothing.
    static List<int[]> split(Code c, int from, int to, String sign) {
        List<int[]> out = new ArrayList<>();
        int start = from;
        for (int k = from; k < to; k++) {
            if (c.opens(k)) k = c.match()[k];
            else if (lambda(c, k)) k = colon(c, k + 1, to);
            else if (c.at(k).is(sign)) {
                out.add(new int[] {start, k});
                start = k + 1;
            }
        }
        out.add(new int[] {start, to});
        return out;
    }

    // Python's lambda; TypedJs refuses the word as a name
    private static boolean lambda(Code c, int k) {
        return c.at(k).named("lambda");
    }

    // The : that ends what begins here, or `to`
    static int colon(Code c, int from, int to) {
        for (int k = from; k < to; k++) {
            if (c.opens(k)) k = c.match()[k];
            else if (lambda(c, k)) k = colon(c, k + 1, to);
            else if (c.at(k).is(":")) return k;
        }
        return to;
    }

    // names.append(x), names[0] = x: the list has other values than the ones written where it was made. Another name may stand for the same list,
    // unless this one was given a list of its own.
    void change(Code c, int receiver) {
        Word w = c.at(receiver);
        if (w.kind() == 'a' && !c.at(receiver - 1).is(".") && given.containsKey(w.text())) changed.add(w.text());
        else allChanged = true;
    }

    // After all names are known: a changed name that was given another name's list, or a value nobody sees, may stand for any list
    void settle() {
        for (String name : changed) if (own.getOrDefault(name, List.of()).stream().anyMatch(o -> !o.getAsBoolean())) allChanged = true;
    }

    private final Map<String, List<BooleanSupplier>> own = new HashMap<>(); // whether each value the name is given is a new list, text or number

    void gives(String name, Code c, int from, int to) {
        give(name, () -> value(c, from, to));
        own.computeIfAbsent(name, k -> new ArrayList<>()).add(() -> fresh(c, from, to));
    }

    abstract boolean fresh(Code c, int from, int to);

    // A value that came from somewhere else: a loop, a call, a part of a list
    void hands(String name, Supplier<Set<Value>> value) {
        give(name, value);
        own.computeIfAbsent(name, k -> new ArrayList<>()).add(() -> false);
    }

    void unknown(String name) {
        hands(name, () -> UNKNOWN);
    }
}
