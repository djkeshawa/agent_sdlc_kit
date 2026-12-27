package sdlc.guard;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import sdlc.core.Locks;
import sdlc.guard.TypedWords.Code;
import sdlc.guard.TypedWords.Part;
import sdlc.guard.TypedWords.Unsure;
import sdlc.guard.TypedWords.Word;
import sdlc.util.Fs;

// Python typed into a command (python3 - <<'EOF'), without the workflow. It runs without a question when the guard can see that it only reads and
// writes files that it names itself: every name in it is on a list, so it reaches no other module, no program and no network, and every file name is
// written out in it. The names a variable, a loop or a function of the program hands on are followed, as if the program had no order: a name stands
// for each value it is ever given. What the guard does not know, it asks about; nothing here refuses.
final class TypedPython {
    private static Set<String> words(String text) {
        return Set.of(text.strip().split("\\s+"));
    }

    private static final Set<String> KEYWORDS = words("""
            False None True and as assert break continue def del elif else except finally for from global if import in is lambda nonlocal not or pass raise return try while with""");
    private static final Set<String> BLOCKS = words("if elif else for while try except finally with def");
    // Every name Python has before a program gives one, so that a program that uses one of the others under a name of its own is asked about too
    private static final Set<String> BUILT_IN = words("""
            abs aiter all anext any ascii bin bool breakpoint bytearray bytes callable chr classmethod compile complex copyright credits delattr dict dir divmod enumerate eval exec exit
            filter float format frozenset getattr globals hasattr hash help hex id input int isinstance issubclass iter len license list locals map max memoryview min next object oct
            open ord pow print property quit range repr reversed round set setattr slice sorted staticmethod str sum super tuple type vars zip Ellipsis NotImplemented""");
    private static final Set<String> CALLS = words("""
            abs all any ascii bin bool bytes chr dict divmod enumerate exit filter float format frozenset hash hex id input int isinstance iter len list map max min next oct open ord pow
            print range repr reversed round set sorted str sum tuple zip Exception AssertionError AttributeError FileNotFoundError IndexError KeyError OSError RuntimeError StopIteration SystemExit TypeError UnicodeDecodeError
            ValueError __name__""");
    private static final Set<String> MODULES = words("re json pathlib sys textwrap collections itertools math string difflib csv");
    // No name here is a module that one of these modules has loaded (pathlib.os, json.codecs), nor a way from an object to its class or its variables
    private static final Set<String> MEMBERS = words("""
            replace count index rindex find rfind split rsplit splitlines partition rpartition strip lstrip rstrip startswith endswith join lower upper title capitalize isdigit isalpha
            isspace isupper islower isalnum isidentifier zfill ljust rjust center expandtabs removeprefix removesuffix encode decode casefold swapcase
            append extend insert pop remove clear sort reverse copy get items keys values setdefault update add discard union intersection difference issubset popitem appendleft popleft
            most_common elements read readline readlines write writelines close flush seek tell truncate
            read_text write_text read_bytes write_bytes open exists is_file is_dir mkdir touch name stem suffix as_posix Path
            sub subn search match fullmatch findall finditer compile escape group groups groupdict start end span lastindex DOTALL MULTILINE IGNORECASE VERBOSE ASCII S M I X
            loads dumps load dump exit stdout stderr dedent indent fill shorten wrap Counter defaultdict OrderedDict deque floor ceil sqrt log chain product permutations combinations
            zip_longest from_iterable accumulate repeat islice groupby unified_diff ndiff context_diff reader writer DictReader DictWriter writerow writerows writeheader fieldnames
            ascii_letters ascii_lowercase ascii_uppercase digits punctuation""");
    // Handed on as a value, one of these could be called where the guard does not see it
    private static final Set<String> ONLY_CALLED = words("""
            replace open read_text write_text read_bytes write_bytes mkdir touch copy append extend insert pop remove clear sort reverse setdefault update add discard popitem
            appendleft popleft Path""");
    private static final Set<String> CHANGES = words("append extend insert pop remove clear sort reverse setdefault update add discard popitem appendleft popleft");
    private static final Set<String> NEW = words("splitlines split rsplit read readlines readline read_text replace strip lstrip rstrip join copy findall sub partition rpartition loads load lower upper");
    private static final Set<String> SAME_ITEMS = words("list tuple sorted set reversed");
    private static final Set<String> NUMBERS = words("len int float round abs");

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
    final List<Code> codes = new ArrayList<>();
    final Map<String, List<Supplier<Set<Value>>>> given = new HashMap<>();
    final Map<String, Integer> functions = new HashMap<>();
    final Set<String> changed = new HashSet<>(); // lists that the program changes after it made them
    boolean allChanged;
    final Set<String> written = new LinkedHashSet<>();
    private final Map<String, Set<Value>> known = new HashMap<>();
    private final Set<String> busy = new HashSet<>();
    private int steps;

    private final boolean quiet, alone; // python3 -I: no module comes from the folder it runs in
    private final java.util.Map<Code, BitSet> imports = new java.util.IdentityHashMap<>();
    private final Set<String> loaded = new java.util.HashSet<>(); // the names that only an import gives
    private boolean paths, pathWrites;

    private TypedPython(Guard g, boolean alone, boolean quiet) {
        this.g = g;
        this.alone = alone;
        this.quiet = quiet;
    }

    /** Why the guard has to ask about this program, or null. alone: python3 -I. quiet: nothing in the line before it can have made a file. wrote: gets
        the files it writes. */
    static String question(Guard g, boolean alone, boolean quiet, String text, Set<String> wrote) {
        try {
            TypedPython program = new TypedPython(g, alone, quiet);
            program.add(TypedWords.read(text));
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

    private void read() {
        for (Code c : codes) imports.put(c, new BitSet());
        int start = 0;
        Code main = codes.get(0);
        for (int k = 0; k <= main.size(); k++) {
            if (k < main.size() && main.at(k).kind() != 'e') continue;
            statement(main, start, k);
            start = k + 1;
        }
        codes.forEach(this::bindings);
        settle();
        for (Code c : codes) paths |= c.words().stream().anyMatch(w -> w.named("Path"));
        for (Code c : codes) for (int i = 0; i < c.size(); i++) writesPath(c, i);
        for (Code c : codes) for (int i = 0; i < c.size(); i++) word(c, i);
        if (!alone) ownModules();
    }

    private void add(Code code) {
        codes.add(code);
        for (Word w : code.words()) if (w.parts() != null) for (Part p : w.parts()) if (p.code() != null) add(p.code());
    }

    // ---- names

    private void statement(Code c, int from, int to) {
        if (from >= to) return;
        Word first = c.at(from);
        if (first.kind() == 'a' && BLOCKS.contains(first.text())) {
            int colon = colon(c, from, to);
            if (colon == to) throw new Unsure("has a line the guard cannot read");
            if (first.text().equals("def")) definition(c, from, colon);
            statement(c, colon + 1, to);
            return;
        }
        if (first.named("import") || first.named("from")) {
            imports(c, from, to);
            return;
        }
        // x: int = 1, match x:, case x:
        if (colon(c, from, to) < to) throw new Unsure("has a line the guard cannot read");
        List<int[]> parts = split(c, from, to, "=");
        int[] value = parts.get(parts.size() - 1);
        for (int[] target : parts.subList(0, parts.size() - 1)) {
            boolean one = parts.size() == 2; // a = b = []: two names for one list
            if (one && target[1] == target[0] + 1 && c.at(target[0]).kind() == 'a') gives(c.at(target[0]).text(), c, value[0], value[1]);
            else target(c, target[0], target[1], () -> value(c, value[0], value[1]));
        }
        if (first.named("del")) for (int[] p : split(c, from + 1, to, ",")) {
            if (p[1] <= p[0] + 1) continue; // del name
            if (c.at(p[1] - 1).is("]")) change(c, c.match()[p[1] - 1] - 1); // del names[0]
            else allChanged = true;
        }
    }

    // What stands left of a = or between for and in
    private void target(Code c, int from, int to, Supplier<Set<Value>> value) {
        if (to == from + 1 && c.at(from).kind() == 'a') {
            hands(c.at(from).text(), value);
            return;
        }
        if ((c.at(from).is("(") || c.at(from).is("[")) && c.match()[from] == to - 1) {
            target(c, from + 1, to - 1, value);
            return;
        }
        List<int[]> parts = split(c, from, to, ",");
        if (parts.size() == 1) {
            if (!c.at(to - 1).is("]") || c.match()[to - 1] == from) throw new Unsure("gives a value in a way the guard cannot follow");
            change(c, c.match()[to - 1] - 1); // names[0] = x
            return;
        }
        for (int k = 0; k < parts.size(); k++) {
            int[] p = parts.get(k);
            int at = k;
            if (p[0] < p[1]) target(c, p[0], p[1], () -> place(value.get(), at));
        }
    }

    // def name(a, b='x', *rest):
    private void definition(Code c, int from, int colon) {
        String name = c.at(from + 1).text();
        if (c.at(from + 1).kind() != 'a' || !c.at(from + 2).is("(") || c.at(from + 3).is("/") ) throw new Unsure("has a line the guard cannot read");
        unknown(name);
        functions.merge(name, 1, Integer::sum);
        List<int[]> names = split(c, from + 3, c.match()[from + 2], ",");
        boolean plain = names.stream().noneMatch(p -> c.at(p[0]).is("*") || c.at(p[0]).is("**") || c.at(p[0]).is("/"));
        for (int k = 0; k < names.size(); k++) {
            int[] p = names.get(k);
            if (p[0] >= p[1] || c.at(p[0]).is("/")) continue;
            int at = k;
            boolean many = c.at(p[0]).kind() == 'o';
            String one = c.at(p[0] + (many ? 1 : 0)).text();
            if (one.isEmpty() || c.at(p[0]).is("*") && p[1] == p[0] + 1) continue;
            if (many || !plain) unknown(one);
            else hands(one, () -> passed(name, at, one));
            List<int[]> other = split(c, p[0], p[1], "=");
            if (other.size() > 1) hands(one, () -> value(c, other.get(1)[0], other.get(1)[1]));
        }
    }

    private void imports(Code c, int from, int to) {
        imports.get(c).set(from, to);
        if (c.at(from).named("import")) {
            for (int[] p : split(c, from + 1, to, ",")) {
                String module = c.at(p[0]).text();
                boolean as = p[1] == p[0] + 3 && c.at(p[0] + 1).named("as") && c.at(p[0] + 2).kind() == 'a';
                if (!MODULES.contains(module) || p[1] != p[0] + 1 && !as) throw new Unsure("loads `" + shown(c, p[0], p[1]) + "`");
                load(c.at(as ? p[0] + 2 : p[0]).text());
            }
            return;
        }
        String module = c.at(from + 1).text();
        if (!MODULES.contains(module) || !c.at(from + 2).named("import")) throw new Unsure("loads `" + shown(c, from + 1, to) + "`");
        boolean open = c.at(from + 3).is("(");
        for (int[] p : split(c, open ? from + 4 : from + 3, open ? c.match()[from + 3] : to, ",")) {
            if (p[0] >= p[1]) continue;
            String name = c.at(p[0]).text();
            if (p[1] != p[0] + 1 || !MEMBERS.contains(name) || name.equals("open") || name.equals("Path") && !module.equals("pathlib")) {
                throw new Unsure("loads `" + shown(c, p[0], p[1]) + "` from " + module);
            }
            load(name);
        }
    }

    private void load(String name) {
        unknown(name);
        loaded.add(name);
    }

    private boolean python(String name) {
        return !given.containsKey(name) || loaded.contains(name) && given.get(name).size() == 1;
    }

    // for x in ..., with ... as x, lambda x: ..., x += ...: wherever they stand
    private void bindings(Code c) {
        for (int i = 0; i < c.size(); i++) {
            Word w = c.at(i);
            if (imports.get(c).get(i)) continue;
            if (w.named("for")) {
                int in = i + 1;
                while (in < c.size() && !c.at(in).named("in")) in = c.opens(in) ? c.match()[in] + 1 : in + 1;
                boolean statement = i == 0 || c.at(i - 1).kind() == 'e';
                int end = in + 1;
                while (end < c.size() && !c.closes(end) && c.at(end).kind() != 'e' && !(statement ? c.at(end).is(":") : c.at(end).named("for") || c.at(end).named("if"))) {
                    end = c.opens(end) ? c.match()[end] + 1 : end + 1;
                }
                int over = in + 1, last = end;
                target(c, i + 1, in, () -> each(value(c, over, last)));
            } else if (w.named("as")) {
                if (c.at(i + 1).kind() != 'a' || c.at(i + 2).is(".") || c.at(i + 2).is("[")) throw new Unsure("gives a value in a way the guard cannot follow");
                unknown(c.at(i + 1).text());
            } else if (w.named("lambda")) {
                for (int[] p : split(c, i + 1, colon(c, i + 1, c.size()), ",")) {
                    for (int k = p[0]; k < p[1] && !c.at(k).is("="); k++) if (c.at(k).kind() == 'a') unknown(c.at(k).text());
                }
            } else if (w.is(":=")) {
                throw new Unsure("gives a value in a way the guard cannot follow");
            } else if (w.kind() == 'o' && w.text().endsWith("=") && !Set.of("=", "==", "!=", "<=", ">=").contains(w.text())) {
                if (c.at(i - 1).is("]")) change(c, c.match()[i - 1] - 1);
                else if (c.at(i - 1).kind() != 'a' || c.at(i - 2).is(".")) throw new Unsure("gives a value in a way the guard cannot follow");
                else {
                    change(c, i - 1);
                    unknown(c.at(i - 1).text());
                }
            } else if (c.at(i - 1).is(".") && CHANGES.contains(w.text())) {
                change(c, i - 2);
            }
        }
    }

    // Each word of the program has to be one the guard knows
    private void word(Code c, int i) {
        Word w = c.at(i);
        if (imports.get(c).get(i)) return;
        if (w.is("/") && paths) division(c, i);
        if (w.is("/=") && paths) throw new Unsure("puts a file name together with /=");
        if (w.kind() != 'a') return;
        String name = w.text();
        boolean called = c.at(i + 1).is("(");
        if (c.at(i - 1).is(".")) {
            if (!MEMBERS.contains(name)) throw new Unsure("uses `." + name + "`, which is not on the guard's list");
            if (ONLY_CALLED.contains(name) && !called) throw new Unsure("hands on `." + name + "`");
        } else if (KEYWORDS.contains(name)) {
            return;
        } else if (argument(c, i)) {
            if (name.equals("opener")) throw new Unsure("opens files in a way of its own");
            return;
        } else if (BUILT_IN.contains(name) || name.contains("__") || !given.containsKey(name)) {
            if (!CALLS.contains(name)) throw new Unsure("uses `" + name + "`, which is not on the guard's list");
            if (name.equals("open") && !called) throw new Unsure("hands on `open`");
        } else if (name.equals("Path") && (!called || !python(name))) {
            throw new Unsure("hands on `Path`");
        }
        if (!called) return;
        List<int[]> args = split(c, i + 2, c.match()[i + 1], ",");
        if (c.at(i - 1).is(".") && (name.equals("replace") || name.equals("copy"))) {
            // Path.replace(target) takes one value and Path.copy(target) takes one or more; a text's replace takes two or three, a list's copy none
            boolean many = args.stream().anyMatch(a -> c.at(a[0]).is("*") || c.at(a[0]).is("**"));
            long count = args.stream().filter(a -> a[0] < a[1]).count();
            if (many || (name.equals("copy") ? count > 0 : count < 2)) throw new Unsure("may move or copy a file (`." + name + "`)");
        }
        if (name.equals("open") && !c.at(i - 1).is(".")) open(c, args);
        if (name.equals("Path")) path(value(c, c.at(i - 1).is(".") ? i - 2 : i, c.match()[i + 1] + 1));
    }

    // print(x, end=''), def f(a='x')
    private static boolean argument(Code c, int i) {
        return c.at(i + 1).is("=") && (c.at(i - 1).is("(") || c.at(i - 1).is(",")) && c.at(c.inside()[i]).is("(");
    }

    // ---- files

    private void open(Code c, List<int[]> args) {
        boolean write = false;
        for (int k = 0; k < args.size(); k++) {
            int[] a = args.get(k);
            boolean named = keyword(c, a);
            if (c.at(a[0]).is("*") || c.at(a[0]).is("**") || named && c.at(a[0]).named("file") || k == 0 && named) throw new Unsure("opens a file in a way the guard cannot follow");
            if (named ? c.at(a[0]).named("mode") : k == 1) write = writes(c, named ? a[0] + 2 : a[0], a[1]);
        }
        file(value(c, args.get(0)[0], args.get(0)[1]), write);
    }

    private static boolean writes(Code c, int from, int to) {
        if (to != from + 1 || c.at(from).kind() != 's' || c.at(from).parts() != null) return true; // a mode the guard does not see may be any
        return !c.at(from).text().matches("[rbt]+");
    }

    // Which files a Path of the program opens in which way is not followed: with one that writes, each counts as written
    private void writesPath(Code c, int i) {
        Word w = c.at(i);
        if (w.kind() != 'a' || !c.at(i - 1).is(".") || !c.at(i + 1).is("(")) return;
        if (Set.of("write_text", "write_bytes", "mkdir", "touch").contains(w.text())) pathWrites = true;
        if (!w.text().equals("open")) return;
        List<int[]> args = split(c, i + 2, c.match()[i + 1], ",");
        for (int k = 0; k < args.size(); k++) {
            int[] a = args.get(k);
            boolean named = keyword(c, a);
            if (a[0] < a[1] && (named ? c.at(a[0]).named("mode") : true)) pathWrites |= k > 0 && !named || writes(c, named ? a[0] + 2 : a[0], a[1]);
        }
    }

    private void path(Set<Value> names) {
        Set<Value> files = new LinkedHashSet<>();
        for (Value v : names) {
            // Path('docs') / 'a.md': the folder alone is no file that anything can write
            boolean folder = v instanceof Text t && !t.text().startsWith("~") && t.text().indexOf('\0') < 0 && Files.isDirectory(g.folders.base().resolve(t.text()));
            if (folder) file(Set.of(v), false);
            else files.add(v);
        }
        file(files, pathWrites);
    }

    // a / b, where one of them may be a Path: from the first part to the last. With a number on the right it is a division or an error: no text or
    // Path can be divided by one. A number on the left says nothing: '%c' % 46 / p is a file name.
    private void division(Code c, int i) {
        int from = i, to = i;
        while (c.at(from).is("/")) from = before(c, from - 1) - 1;
        while (c.at(to).is("/")) to = after(c, to + 1);
        if (number(c, i + 1, after(c, i + 1))) return;
        if (Set.of("*", "%", "//", "-").stream().anyMatch(c.at(from)::is)) throw new Unsure("puts a file name together in a way the guard cannot follow");
        path(value(c, from + 1, to));
    }

    // Where the value that ends at this word begins: name.name(...)[...]
    private static int before(Code c, int at) {
        int k = at;
        while (true) {
            if (c.closes(k)) k = c.match()[k];
            Word w = c.at(k - 1);
            boolean goes = c.at(k).is(".") || w.is(".") || c.opens(k) && k != at && (w.kind() == 'a' && !KEYWORDS.contains(w.text()) || w.is(")") || w.is("]"));
            if (c.at(k).kind() == 's' && w.kind() == 's') goes = true;
            if (!goes || k <= 0) return Math.max(k, 0);
            k--;
        }
    }

    // The word behind the value that begins here
    private static int after(Code c, int at) {
        int k = at;
        while (k < c.size()) {
            k = c.opens(k) ? c.match()[k] + 1 : k + 1;
            Word w = c.at(k);
            boolean goes = w.is(".") || c.at(k - 1).is(".") || w.is("(") || w.is("[") || w.kind() == 's' && c.at(k - 1).kind() == 's';
            if (!goes) return k;
        }
        return c.size();
    }

    private boolean number(Code c, int from, int to) {
        if (c.at(from).kind() == 'n' && to == from + 1) return true;
        return NUMBERS.contains(c.at(from).text()) && !given.containsKey(c.at(from).text()) && c.at(from + 1).is("(") && c.match()[from + 1] == to - 1;
    }

    // Python looks for each module in the folder it runs in first: a file there would run, and nobody has looked at a new one. It loads some without
    // an import in the program: 'a'.encode('idna') does, and so does an error that nothing catches.
    private void ownModules() {
        if (!quiet) throw new Unsure("may load a file that the line put there before it in place of a module of Python; write `python3 -I - <<'EOF'`, which loads none from the folder it runs in");
        Path here = g.folders.base();
        for (String file : written) {
            Path folder = Fs.parent(g.root.resolve(file).normalize());
            if (importable(Fs.fileName(file)) && (here.equals(folder) || here.equals(Fs.parent(folder)))) throw new Unsure(own(file));
        }
        try (Stream<Path> files = Files.list(here)) {
            for (Path p : (Iterable<Path>) files::iterator) {
                boolean folder = Files.isDirectory(p), module = false;
                if (folder) try (Stream<Path> in = Files.list(p)) {
                    module = in.anyMatch(f -> Fs.name(f).startsWith("__init__."));
                }
                else module = importable(Fs.name(p));
                if (!module) continue;
                String rel = g.files.relative(p.toString()) + (folder ? "/__init__.py" : "");
                if (rel.startsWith("..") || !g.repo.inHead(rel) || g.repo.changedSinceHead(rel)) throw new Unsure(own(rel));
            }
        } catch (IOException e) {
            throw new Unsure("runs in a folder the guard cannot list");
        }
    }

    private static boolean importable(String name) {
        return name.matches(".*\\.(py|pyc|so|pyd)");
    }

    private static String own(String file) {
        return "may load `" + file + "` in place of a module of Python; write `python3 -I - <<'EOF'`, which loads none from the folder it runs in";
    }

    // ---- the words of the program that name a file

    // No text of the program names a guardrail file or one with credentials, whether it is used as a name or not: a name put together from pieces is
    // the one thing this cannot see, and the values below see most of those.
    private void texts(Code code) {
        Locks.Snapshot locks = Locks.current(g.root);
        for (Word w : code.words()) {
            if (w.kind() != 's' && w.kind() != 'b') continue;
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

    // Every value the name is ever given. A name that is made longer by itself (p = p + x) could be anything, and so could __name__: Python gives it
    // a value before the program does.
    Set<Value> value(String name) {
        Set<Value> before = known.get(name);
        if (before != null) return before;
        List<Supplier<Set<Value>>> from = given.get(name);
        if (from == null || name.equals("__name__")) return UNKNOWN;
        if (!busy.add(name)) return Set.of(new Again(name));
        Set<Value> out = new LinkedHashSet<>();
        for (Supplier<Set<Value>> s : from) out.addAll(s.get());
        busy.remove(name);
        // handed on to itself it brings no new value (put together with something it is Other), but it may have been made a Path: p = Path(p)
        if (out.remove(new Again(name))) for (Value v : List.copyOf(out)) if (v instanceof Text t) out.add(new Text(tidy(t.text())));
        if ((allChanged || changed.contains(name)) && out.stream().anyMatch(v -> v instanceof Items || v instanceof Mapping)) out = UNKNOWN;
        if (out.stream().noneMatch(Again.class::isInstance)) known.put(name, out);
        return out;
    }

    private static boolean defines(Code c, int i) {
        return c.at(i - 1).named("def");
    }

    private static boolean keyword(Code c, int[] arg) {
        return arg[1] > arg[0] + 1 && c.at(arg[0]).kind() == 'a' && c.at(arg[0] + 1).is("=");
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

    // What the words from..to give; anything but the plain forms below is Other
    Set<Value> value(Code c, int from, int to) {
        if (++steps > MOST_STEPS) throw new Unsure("is too long for the guard to follow");
        if (from >= to) return UNKNOWN;
        List<int[]> list = split(c, from, to, ",");
        if (list.size() > 1) return items(c, list); // a, b is a tuple
        Set<Value> sum = null;
        for (int[] part : split(c, from, to, "+")) {
            Set<Value> one = joined(c, part[0], part[1]);
            sum = sum == null ? one : pairs(sum, one, this::plus);
        }
        return sum;
    }

    // a / b with a Path in it
    Set<Value> joined(Code c, int from, int to) {
        Set<Value> out = null;
        for (int[] part : split(c, from, to, "/")) {
            Set<Value> one = simple(c, part[0], part[1]);
            out = out == null ? one : pairs(out, one, TypedPython::below);
        }
        return out;
    }

    private static Value below(Value a, Value b) {
        if (!(a instanceof Text x) || !(b instanceof Text y)) return Other.VALUE;
        return new Text(tidy(y.text().startsWith("/") || x.text().isEmpty() ? y.text() : x.text() + "/" + y.text()));
    }

    // str(Path(path)) as Python writes it: 'a//./b/' is 'a/b', '' is '.'
    private static String tidy(String path) {
        String root = path.startsWith("//") && !path.startsWith("///") ? "//" : path.startsWith("/") ? "/" : "";
        String rest = Arrays.stream(path.split("/")).filter(p -> !p.isEmpty() && !p.equals(".")).collect(Collectors.joining("/"));
        return root.isEmpty() && rest.isEmpty() ? "." : root + rest;
    }

    private Set<Value> simple(Code c, int from, int to) {
        if (from >= to) return UNKNOWN;
        Word first = c.at(from);
        if (first.kind() == 's') {
            Set<Value> out = null;
            for (int k = from; k < to; k++) {
                if (c.at(k).kind() != 's') return UNKNOWN;
                out = out == null ? text(c.at(k)) : pairs(out, text(c.at(k)), this::plus);
            }
            return out;
        }
        if (first.kind() == 'a' && to == from + 1) return value(first.text());
        if (first.is("(") && c.match()[from] == to - 1) return to == from + 2 ? Set.of(new Items(List.of())) : value(c, from + 1, to - 1);
        if (first.is("[") && c.match()[from] == to - 1) return items(c, split(c, from + 1, to - 1, ","));
        return call(c, from, to);
    }

    Set<Value> call(Code c, int from, int to) {
        if (c.at(from).is("{") && c.match()[from] == to - 1) return mapping(c, from, to);
        if (!c.at(to - 1).is(")")) return UNKNOWN;
        int open = c.match()[to - 1];
        if (open == from + 1 && c.at(from).kind() == 'a' || open == from + 3 && c.at(from).kind() == 'a' && c.at(from + 1).is(".") && c.at(from + 2).named("Path")) return function(c, open, to);
        if (open < from + 3 || !c.at(open - 2).is(".") || open + 1 != to - 1) return UNKNOWN; // names.items()
        String name = c.at(open - 1).text();
        if (!Set.of("items", "keys", "values").contains(name)) return UNKNOWN;
        List<Set<Value>> out = new ArrayList<>();
        for (Value v : value(c, from, open - 2)) {
            if (!(v instanceof Mapping m)) return UNKNOWN;
            for (int k = 0; k < m.keys().size(); k++) {
                out.add(name.equals("keys") ? m.keys().get(k) : name.equals("values") ? m.values().get(k) : Set.of(new Items(List.of(m.keys().get(k), m.values().get(k)))));
            }
        }
        return Set.of(new Items(out));
    }

    private Set<Value> function(Code c, int open, int to) {
        String name = c.at(open - 1).text();
        List<int[]> args = new ArrayList<>(split(c, open + 1, to - 1, ","));
        args.removeIf(a -> a[0] >= a[1]);
        if (args.stream().anyMatch(a -> c.at(a[0]).is("*") || c.at(a[0]).is("**"))) return UNKNOWN;
        if (name.equals("Path") && args.size() == 1) {
            Set<Value> out = new LinkedHashSet<>();
            for (Value v : value(c, args.get(0)[0], args.get(0)[1])) out.add(v instanceof Text t ? new Text(tidy(t.text())) : v);
            return out;
        }
        if (name.equals("Path")) {
            Set<Value> out = Set.of(new Text(args.isEmpty() ? "." : ""));
            for (int[] a : args) out = pairs(out, value(c, a[0], a[1]), TypedPython::below);
            return out;
        }
        if (given.containsKey(name) || args.isEmpty()) return UNKNOWN;
        Set<Value> first = value(c, args.get(0)[0], args.get(0)[1]);
        if (name.equals("str") && args.size() == 1) return first.stream().allMatch(v -> v instanceof Text || v instanceof Again) ? first : UNKNOWN;
        if (SAME_ITEMS.contains(name)) { // in any order: each place may hold each of them
            Set<Value> any = each(first);
            int most = first.stream().mapToInt(v -> v instanceof Items i ? i.items().size() : v instanceof Mapping m ? m.keys().size() : 0).max().orElse(0);
            return any.contains(Other.VALUE) && any.size() == 1 ? UNKNOWN : Set.of(new Items(java.util.Collections.nCopies(most, any)));
        }
        if (name.equals("enumerate")) return Set.of(new Items(List.of(Set.of(new Items(List.of(UNKNOWN, each(first)))))));
        if (!name.equals("zip")) return UNKNOWN;
        List<Set<Value>> beside = new ArrayList<>();
        for (int[] a : args) beside.add(keyword(c, a) ? UNKNOWN : each(value(c, a[0], a[1])));
        return Set.of(new Items(List.of(Set.of(new Items(beside)))));
    }

    private Set<Value> mapping(Code c, int from, int to) {
        List<Set<Value>> keys = new ArrayList<>(), values = new ArrayList<>();
        List<int[]> parts = split(c, from + 1, to - 1, ",");
        for (int[] p : parts) {
            if (p[0] >= p[1]) continue;
            int colon = colon(c, p[0], p[1]);
            if (colon == p[1] && !c.at(p[0]).is("**")) return items(c, parts); // {'a', 'b'}
            if (colon == p[1]) return UNKNOWN;
            keys.add(value(c, p[0], colon));
            values.add(value(c, colon + 1, p[1]));
        }
        return Set.of(new Mapping(keys, values));
    }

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
        if (a.stream().anyMatch(TypedPython::open) || b.stream().anyMatch(TypedPython::open)) return UNKNOWN;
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
        if (!(a instanceof Items x) || !(b instanceof Items y)) return Other.VALUE;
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

    boolean fresh(Code c, int from, int to) {
        if (to == from + 1 && c.at(from).kind() != 'a' || (c.at(from).is("[") || c.at(from).is("{")) && c.match()[from] == to - 1) return true;
        if (!c.at(to - 1).is(")")) return false;
        int open = c.match()[to - 1];
        if (c.at(open - 2).is(".") && open > from + 2) return NEW.contains(c.at(open - 1).text()) || c.at(open - 1).named("Counter") || c.at(open - 1).named("defaultdict");
        return open == from + 1 && Set.of("list", "sorted", "dict", "set", "str", "len", "int", "Counter", "defaultdict").contains(c.at(from).text()) && python(c.at(from).text());
    }

    // A value that came from somewhere else: a loop, a call, a part of a list
    void hands(String name, Supplier<Set<Value>> value) {
        give(name, value);
        own.computeIfAbsent(name, k -> new ArrayList<>()).add(() -> false);
    }

    void unknown(String name) {
        hands(name, () -> UNKNOWN);
    }

    private static String shown(Code c, int from, int to) {
        StringBuilder out = new StringBuilder();
        for (int k = from; k < Math.min(to, from + 6); k++) out.append(k > from && c.at(k).kind() == 'a' && c.at(k - 1).kind() == 'a' ? " " : "").append(c.at(k).text());
        return out.toString();
    }
}
