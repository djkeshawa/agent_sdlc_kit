package sdlc.guard;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import sdlc.core.Locks;
import sdlc.util.Fs;
import sdlc.util.Glob;
import sdlc.util.SafeOut;
import sdlc.util.ShellWords;

// Input redirects belong to one command, including its wrappers and any second reading with shell word splitting.
record WriteRules(Guard g, Set<String> inputFiles) {
    private static final Set<String> WRITERS = Set.of("rm", "rmdir", "mv", "tee", "truncate", "touch", "chmod", "ln", "unlink", "shred", "install",
            "set-content", "add-content", "out-file", "remove-item", "move-item", "new-item", "rename-item", "clear-content",
            "del", "erase", "move", "rename", "ren", "rd", "sc", "ac", "ri", "mi", "ni");
    private static final Set<String> REMOVERS = Set.of("rm", "remove-item", "ri", "rd", "rmdir", "del");
    // Programs that make or fill each file they name, and programs whose last operand is the file or folder they write to.
    private static final Set<String> MAKERS = Set.of("tee", "touch", "truncate", "set-content", "add-content", "out-file", "new-item", "sc", "ac", "ni");
    private static final Set<String> TO_THE_LAST = Set.of("mv", "ln", "install", "move", "move-item", "mi");
    private static final Pattern REDIRECT = Pattern.compile("^[0-9]?>>?$|^&>$");
    private static final Set<String> NO_FILE = Set.of("/dev/null", "/dev/stdout", "/dev/stderr", "/dev/tty", "nul");

    // A variable still standing in a word after the line's own values went in: $F, ${F}, $1, $@, $*.
    private static final Pattern BASENAME = Pattern.compile("\\$\\(basename ([A-Za-z0-9_./@%+,:=*?~-]+)\\)");
    private static final Pattern NO_PATH = Pattern.compile("\\$\\(((date|hostname|whoami|uuidgen)( [^()$`]*)?|git rev-parse( --short(=[0-9]+)?)? HEAD)\\)");
    static final Pattern ANY_BASENAME = Pattern.compile("\\$\\(basename [^()`]*\\)");
    private static final Pattern MKTEMP = Pattern.compile("\\$\\(mktemp((?: [A-Za-z0-9_./~=>-]+)*)\\)(/[^$`]*)?");
    private static final Pattern ALL_WORDS = Pattern.compile("\\$\\{?[@*]");
    private static final Pattern UNKNOWN_VALUE = Pattern.compile("\\$\\{?([A-Za-z_]|[0-9@*])");
    // What a command writes, as its words say it. made: what the shell or the command itself makes (asked whether it lies outside
    // the repository). inFolder: the file a copy into a folder makes there, as {folder, file}. edited: the files sed -i or perl -i changes.
    // output: the files a program makes that is given their name (tar -cf FILE). blind: the folders a copy puts files into whose names the guard cannot see.
    record Written(List<String> targets, List<String> made, List<String> output, List<String[]> inFolder, List<String> edited, List<String> blind) {}

    static boolean redirect(String word) {
        return word.endsWith(">") && REDIRECT.matcher(word).matches();
    }

    static List<String> redirects(List<String> words, int first) {
        List<String> targets = new ArrayList<>();
        for (int i = first; i + 1 < words.size(); i++) if (redirect(words.get(i))) targets.add(words.get(i + 1));
        return targets;
    }

    // A path relative to pwd or the Git root, or a name produced by basename (including patterns).
    private String fixed(String word) {
        if (!word.contains("$(") && !word.contains("`pwd`")) return word;
        String here = g.folders.base().toString();
        String path = word.replace("$(pwd)", here).replace("`pwd`", here).replace("$(git rev-parse --show-toplevel)", g.root.toString());
        return BASENAME.matcher(path).replaceAll(m -> Matcher.quoteReplacement(Fs.fileName(Fs.stripTrailingSlashes(m.group(1)))));
    }

    private static boolean copies(String name) {
        return ShellRules.COPIERS.contains(name) || TO_THE_LAST.contains(name);
    }

    private static boolean inPlace(String name, List<String> args) {
        // sed -Ei, sed -ni.bak and perl -pi change the file too: i may stand behind other letters that take no value
        return (name.equals("sed") || name.equals("perl")) && args.stream().anyMatch(a -> a.matches("(?s)-[nErsuzplaw0-9]*i.*")
                || a.length() >= 4 && "--in-place".startsWith(a.split("=", 2)[0]));
    }

    Written written(String name, List<String> original, int firstArg) {
        List<String> raw = original.stream().map(this::fixed).toList();
        List<String> args = raw.subList(firstArg, raw.size());
        List<String> targets = redirects(raw, 0);
        List<String> made = new ArrayList<>(targets);
        List<String[]> inFolder = new ArrayList<>();
        List<String> blind = new ArrayList<>();
        OutputRules rules = new OutputRules(g, inputFiles);
        List<String> output = rules.written(name, raw.subList(0, firstArg), args);
        targets.addAll(output);
        targets.addAll(rules.changed(name, args));
        boolean copy = copies(name);
        List<String> operands = copy || MAKERS.contains(name) ? operands(args) : List.of();
        if (WRITERS.contains(name)) args.stream().filter(a -> !a.startsWith("-")).forEach(targets::add);
        if (copy) {
            // cp a b 2>/dev/null, cp a b -v, cp a b < c all write b: the redirect, the option and the input file are no operand.
            // cp a b # note writes b too where # starts a comment, and writes "note" where it does not: both are checked.
            List<String> to = new ArrayList<>(destinations(args, operands));
            int comment = 0;
            while (comment < args.size() && !args.get(comment).startsWith("#")) comment++;
            if (comment < args.size()) {
                List<String> before = args.subList(0, comment);
                to.addAll(destinations(before, operands(before)));
            }
            targets.addAll(to);
            made.addAll(to);
            // cp /tmp/x/AGENTS.md . writes ./AGENTS.md: a copy into a folder makes a file there with the name of each source
            boolean contents = name.equals("cp") && args.stream().anyMatch(a -> ShellCommand.shortFlag(a, "T") || a.equals("--no-target-directory")); // cp -rT x folder too
            for (String folder : to) {
                if (!isFolder(folder)) continue;
                String prefix = folder.replaceAll("(?<![/\\\\])[/\\\\]++$", "") + "/";
                for (String from : operands) {
                    if (from.equals(folder)) continue;
                    // cp -r x/. folder copies what x holds: read as x/*
                    String source = from.replace('\\', '/').endsWith("/.") ? from.substring(0, from.length() - 1) + "*" : contents && isFolder(from) ? Fs.stripTrailingSlashes(from) + "/*" : from;
                    List<Path> hits = FileRules.isGlob(source) ? g.files.expandGlob(ShellRules.expandHome(source)) : null;
                    // a pattern that matches nothing now may match when the command runs: its last part is then read as a pattern in the folder
                    List<String> names = hits == null || hits.isEmpty() ? List.of(source) : hits.stream().map(Path::toString).toList();
                    // x/* and x/. bring any name; x/*.html brings names the pattern shows, checked below like any target
                    if ((hits == null || hits.isEmpty()) && source.replace('\\', '/').matches("(.*/)?\\.?\\*+")) blind.add(folder);
                    for (String n : names) {
                        String last = Fs.fileName(Fs.stripTrailingSlashes(n.replace('\\', '/')));
                        if (!last.isEmpty() && !last.equals(".") && !last.equals("..")) inFolder.add(new String[] {folder, prefix + last});
                    }
                }
            }
            // ln -s /tmp/x/AGENTS.md makes ./AGENTS.md
            if (name.equals("ln") && operands.size() == 1 && to.isEmpty()) {
                String last = Fs.fileName(Fs.stripTrailingSlashes(operands.get(0).replace('\\', '/')));
                inFolder.add(new String[] {".", "./" + last});
            }
            // cp -l a b, cp -s a b make b a link to a, so a write to b changes a: a is checked like the file ln names
            if (ShellRules.COPIERS.contains(name) && args.stream().anyMatch(a -> ShellCommand.shortFlag(a, "ls") || a.equals("--link") || a.equals("--symbolic-link"))) targets.addAll(operands);
        }
        if (MAKERS.contains(name)) {
            made.addAll(operands);
            // tee ~/x < ~/x: the word stands twice, so one of the two is a file the command makes
            for (String in : inputFiles) if (java.util.Collections.frequency(args, in) > 1) made.add(in);
        }
        List<String> edited = new ArrayList<>();
        if (inPlace(name, args)) {
            // the script is no file: the word after -e or -f, or else the first word that is no option
            boolean given = false;
            for (int i = 0; i < args.size(); i++) {
                String a = args.get(i);
                if (a.matches("-[A-Za-z0-9]*[ef]|--expression|--file")) {
                    given = true;
                    i++;
                } else if (!a.startsWith("-")) {
                    edited.add(a);
                }
            }
            if (!given && !edited.isEmpty()) edited.remove(0);
            // sed -i s/a/b/ f 2>/dev/null < list: what stands behind a redirect, or only comes in, is no file that is edited
            List<String> streams = redirects(raw, 0);
            edited.removeIf(e -> streams.contains(e) || inputFiles.contains(e) && java.util.Collections.frequency(args, e) == 1);
        }
        return new Written(targets, made, output, inFolder, edited, blind);
    }

    // echo x > "$1", cp a "$F": a file named by a variable the guard does not know ($1 of a function, a name the line does not
    // set) can be any file. A word with a path in it was asked before; this asks for the bare variable too. It is asked beside
    // every other rule, so it never stands in place of a refusal.
    Decision unknownTarget(ShellCommand c) {
        Written w = c.written();
        List<String> named = new ArrayList<>(w.targets());
        named.addAll(w.made());
        named.addAll(w.edited());
        // cp "$f" docs/ makes a file in that folder whatever $f names: asked only where a guardrail file lies in the folder
        for (String[] in : w.inFolder()) if (guardrails(in[0], Reach.DIRECT)) named.add(in[1]);
        if (copies(c.name())) {
            // cp "$@", cp "$1": all the words of the copy come from outside the line, also the one it writes to
            List<String> operands = operands(c.args());
            // with -t DIR the folder is fixed: a second -t among "$@" makes cp fail
            boolean fixed = c.args().stream().anyMatch(a -> a.equals("-t") || a.equalsIgnoreCase("-destination")
                    || a.length() >= 3 && "--target-directory".startsWith(a.contains("=") ? a.substring(0, a.indexOf('=')) : a));
            if (!fixed && (operands.stream().anyMatch(o -> ALL_WORDS.matcher(o).find()) || destinations(c.args(), operands).isEmpty())) named.addAll(operands);
        }
        for (String t : named) {
            if (t.indexOf('$') < 0 && t.indexOf('`') < 0) continue;
            // "docs/$(basename "$f" .txt).md": basename gives one name, never a path, so the file lies in the folder the word
            // names. Free where no guardrail file can lie in that folder.
            String plain = ANY_BASENAME.matcher(t).replaceAll("x");
            if (!plain.equals(t) && plain.indexOf('$') < 0 && plain.indexOf('`') < 0 && !t.contains("..")) {
                int slash = Math.max(plain.lastIndexOf('/'), plain.lastIndexOf('\\'));
                String folder = slash < 0 ? "." : slash == 0 ? "/" : plain.substring(0, slash);
                if (t.startsWith(folder.equals(".") ? "" : folder) && (belowTemp(ShellRules.expandHome(folder)) || !guardrails(folder, Reach.DIRECT))) continue;
            }
            // the output of a command in the name: free where the fixed start of the name lies in the temp folder (/tmp/out-$(date +%s).log)
            // also free: a new temp file or folder ($(mktemp), "$(mktemp -d)/x"), and output that names no path ($(date +%s), $(whoami))
            int sub = Math.min(t.indexOf("$(") < 0 ? t.length() : t.indexOf("$("), t.indexOf('`') < 0 ? t.length() : t.indexOf('`'));
            boolean output = sub < t.length() && !newTemp(t) && !(sub > 0 && belowTemp(ShellRules.expandHome(t.substring(0, sub))))
                    && !NO_PATH.matcher(t).replaceAll("").matches("[^$`]*");
            if (t.contains("..")) output |= sub < t.length();
            if (UNKNOWN_VALUE.matcher(t).find() || output) {
                return Decision.ask("`" + SafeOut.oneLine(t) + "` names the file to write through a variable the guard cannot resolve. Approve only if it cannot name a guardrail file. "
                        + "To go on without a question, write the path out in the command.");
            }
        }
        return Decision.allow();
    }

    Decision targets(ShellCommand c) {
        String name = c.name();
        List<String> args = c.args();
        Written w = c.written();
        List<String> targets = new ArrayList<>(w.targets()), made = w.made();
        remember(c);
        // the files the command puts text into, which the write tool could do as well: not those it only marks, takes away or changes the mode of
        Set<String> texts = new java.util.HashSet<>(w.edited());
        if (!name.equals("touch")) texts.addAll(made);
        if (!name.equals("mkdir") && !name.equals("mktemp")) texts.addAll(w.output());
        for (String[] in : w.inFolder()) {
            targets.add(in[1]);
            texts.add(in[1]);
        }
        texts = texts.stream().map(ShellRules::expandHome).collect(java.util.stream.Collectors.toSet());
        // AGENTS$(date +).md is AGENTS.md when the command prints nothing: the name is read without the output as well
        for (String t : List.copyOf(targets)) if (t.contains("$(") && NO_PATH.matcher(t).find()) targets.add(NO_PATH.matcher(t).replaceAll(""));
        for (String folder : w.blind()) {
            if (guardrails(folder, Reach.TREE)) {
                return Decision.deny("`" + SafeOut.oneLine(folder) + "` holds guardrail or state files, and the guard cannot see the names of the files this copy puts there. Name each file.");
            }
        }
        OutputRules output = new OutputRules(g, inputFiles);
        Decision taken = output.taken(name, args);
        if (taken != null) return taken;
        targets.addAll(output.removed(name, args));
        if (!w.edited().isEmpty() || inPlace(name, args)) args.stream().filter(a -> !a.startsWith("-")).forEach(targets::add);
        targets.replaceAll(ShellRules::expandHome);
        Decision over = null;
        for (String t : w.output()) {
            Decision d = outside(t);
            if (d != null && d.denied()) return d;
            if (d != null) over = d;
        }
        for (String t : made) {
            String to = ShellRules.expandHome(t);
            if (to.isBlank() || to.contains("$") || to.contains("`") || NO_FILE.contains(to.toLowerCase(java.util.Locale.ROOT)) || to.startsWith("/dev/fd/")) continue;
            to = oneOf(to);
            if (FileRules.isGlob(to)) continue;
            String lands = lands(c, to);
            String real = last(g.files.writeTargets(lands));
            if (real.startsWith("..") && !temp(real)) return outsideDeny(t);
        }
        // sed -i and perl -i change a file that is there: refused where it really lies in a hidden place or a system folder, free beside
        // the project and in the home folder
        for (String t : w.edited()) {
            for (String b : ShellWords.braces(ShellRules.expandHome(t))) {
                List<Path> hits = FileRules.isGlob(b) ? g.files.expandGlob(b) : null;
                for (String file : hits == null ? List.of(b) : hits.stream().filter(h -> g.files.matchedHere(b, h)).map(Path::toString).toList()) {
                    String real = last(g.files.writeTargets(lands(c, file)));
                    Path there = real.startsWith("..") ? place(real) : null;
                    if (there != null && Files.isRegularFile(there) && !temp(real) && !FileRules.openPlace(there, g.root, Path.of(System.getProperty("user.home")))) return outsideDeny(t);
                }
            }
        }
        if (name.equals("git") || name.equals("git-lfs")) {
            // git checkout -f < file: the file is the shell's; git reset {--hard,}: the shell writes the words out
            List<String> words = new ArrayList<>(name.equals("git-lfs") ? List.of("lfs") : List.of());
            for (String a : args) if (!inputFiles.contains(a)) ShellWords.braces(a).stream().filter(b -> !b.isEmpty() || a.isEmpty()).forEach(words::add);
            Decision d = gitWrites(c, words, targets);
            // a question does not hide what else the command writes: git apply x.patch > AGENTS.md
            Written all = new Written(targets, made, w.output(), List.of(), List.of(), List.of());
            if (d != null) return d.denied() ? d : d.strictest(targets(new ShellCommand(c.raw(), c.words(), "git output", List.of(), all)));
        }
        List<String> expanded = new ArrayList<>();
        Set<String> text = new java.util.HashSet<>();
        for (String t : targets) {
            for (String b : ShellWords.braces(t)) {
                expanded.add(b);
                if (texts.contains(t)) text.add(b);
                if (!FileRules.isGlob(b)) continue;
                String pattern = b.replace("~", System.getProperty("user.home"));
                List<Path> hits = g.files.expandGlob(pattern);
                if (hits == null) return Decision.deny("`" + SafeOut.oneLine(t) + "` matches too many files to check.");
                for (Path h : hits) {
                    expanded.add(h.toString());
                    if (texts.contains(t) && g.files.matchedHere(pattern, h)) text.add(h.toString());
                }
            }
        }
        if (expanded.isEmpty()) return over;
        Decision odd = g.files.oddName(expanded);
        if (odd != null) return odd;
        Locks.Snapshot locks = Locks.current(g.root);
        List<String> redirected = redirects(c.words(), 0).stream().map(ShellRules::expandHome).toList();
        Decision asked = null;
        for (String t : expanded) {
            // a new temp folder: cp -r src "$(mktemp -d)/" writes nothing in the repository
            if (t.isBlank() || t.equals("/dev/null") || t.equalsIgnoreCase("nul") || newTemp(t)) continue;
            // a pattern that stands for names to come (the name of each file a loop or a copy brings) may name a guardrail file
            if (FileRules.isGlob(t)) {
                for (String rel : g.files.writeTargets(t)) {
                    if (!rel.matches("[A-Za-z0-9_./@%+,=~*?-]+")) continue; // a plain pattern only: any other word is no name to come
                    for (String guarded : g.cfg.list("paths.protected")) {
                        if (!FileRules.isGlob(guarded) && Glob.any(List.of(rel), Glob.normalize(guarded)) && g.files.isProtected(Glob.normalize(guarded), locks)) {
                            return Decision.deny("`" + SafeOut.oneLine(t) + "` may name `" + guarded + "`, a guardrail or state file. Only a human or the sdlc tool changes it.");
                        }
                    }
                }
            }
            for (String alt : g.files.otherReadings(t)) {
                if (g.files.mayBeProtected(alt, locks)) return Decision.deny("`" + t + "` may name `" + alt + "`, a guardrail or state file. Only a human or the sdlc tool changes it.");
            }
            for (String rel : g.files.writeTargets(t)) {
                // rm -rf vendor/x/.git after a clone or a scaffolder: remove() asks about it, and a person may say yes
                Path there = place(rel);
                boolean gitFolder = recursive(c) && FileRules.gitFolder(rel) && !redirected.contains(t)
                        && (there == null || !Files.isRegularFile(there) && !Files.isSymbolicLink(there));
                if (!gitFolder && g.files.otherRepository(rel)) return Decision.deny(FileRules.otherRepositoryReason(rel));
                if (gitFolder ? g.files.listed(rel, locks) : g.files.isProtected(rel, locks)) return Decision.deny("`" + rel + "` is a guardrail or state file. Only a human or the sdlc tool changes it.");
                if (rel.startsWith("..") || Glob.any(g.cfg.list("paths.agentWritable"), rel)) continue;
                // A file of paths.ask gets the write tool's question. Else the shell is refused what the scope refuses in the code.
                boolean ask = text.contains(t) && Glob.any(g.cfg.list("paths.ask"), rel);
                if (!ask && !Glob.any(g.cfg.list("paths.code"), rel)) continue;
                Decision scope = g.files.scope(rel);
                if (scope.denied()) return scope;
                if (ask && scope.kind() == Decision.Kind.ASK) asked = scope;
            }
        }
        Decision carried = carried(c);
        if (asked != null) over = over == null ? asked : over.strictest(asked);
        return over == null ? carried : over.strictest(carried);
    }

    private Decision outsideDeny(String word) {
        return Decision.deny("`" + SafeOut.oneLine(word) + "` is outside the repository. Write files in the project or in the session's scratch folder" + g.scratch.named() + ".");
    }

    // The place a write really goes to is the last of its targets: the file itself, or where its links lead.
    private static String last(List<String> targets) {
        return targets.get(targets.size() - 1);
    }

    private boolean temp(String rel) {
        Path there = place(rel);
        return there != null && belowTemp(there.toString());
    }

    // mv, ln, install, sed -i and perl -i put a new file in the place of a link to a file: they write into the folder the link is in.
    // Every other write follows the link to its end.
    private String lands(ShellCommand c, String word) {
        String anew = anew(word);
        if (!anew.equals(word)) return anew;
        boolean replaces = TO_THE_LAST.contains(c.name()) || inPlace(c.name(), c.args()) && !c.args().contains("--follow-symlinks");
        // a target with a slash at the end goes into the folder a link leads to
        if (!replaces || slashed(word) || !g.files.isLink(word)) return word;
        Path led = place(last(g.files.writeTargets(word))); // a link the line makes is one too, and may lead to a folder
        return led != null && Files.isDirectory(led) && !keepsLink(c) ? word : String.valueOf(g.folders.standIn(word).normalize().getParent());
    }

    // ln -n, and -T of mv, ln and install: a link to a folder is taken as the file it is
    private static boolean keepsLink(ShellCommand c) {
        return c.args().stream().anyMatch(a -> ShellCommand.shortFlag(a, c.name().equals("ln") ? "nT" : "T") || a.equals("--no-dereference") || a.equals("--no-target-directory"));
    }

    // What the command makes is kept for the commands behind it: the files it writes, and where its new links lead.
    private void remember(ShellCommand c) {
        Written w = c.written();
        List<String> words = new ArrayList<>(w.made());
        words.addAll(w.edited());
        words.addAll(w.output());
        for (String[] in : w.inFolder()) words.add(in[1]);
        for (String t : words) {
            String to = ShellRules.expandHome(t);
            if (!to.isBlank() && !to.contains("$") && !to.contains("`") && !FileRules.isGlob(to)) g.folders.willWrite(g.files.writeTargets(to));
        }
        names(c);
        boolean copy = ShellRules.COPIERS.contains(c.name()) && c.args().stream().anyMatch(a -> ShellCommand.shortFlag(a, "ls") || a.equals("--link") || a.equals("--symbolic-link"));
        if (!c.name().equals("ln") && !copy) return;
        boolean symbolic = c.args().stream().anyMatch(a -> ShellCommand.shortFlag(a, "s") || a.equals("--symbolic") || a.equals("--symbolic-link"));
        List<String> args = c.args().stream().map(this::fixed).toList(), operands = operands(args);
        List<String> to = destinations(args, operands);
        String into = to.isEmpty() ? "." : to.get(to.size() - 1); // ln -s /etc makes ./etc
        boolean folder = isFolder(into) && !(keepsLink(c) && g.files.isLink(into));
        for (String from : operands) {
            String source = ShellRules.expandHome(from);
            if (from.equals(into) || source.contains("$") || source.contains("`") || FileRules.isGlob(source)) continue;
            String name = folder ? into + "/" + Fs.fileName(Fs.stripTrailingSlashes(source.replace('\\', '/'))) : into;
            try {
                // where the line took the name away before, ln may make that name itself or an entry of the folder: both are kept.
                // With a slash at the end it can only make an entry.
                boolean gone = folder && !slashed(into) && g.folders.gone(named(into));
                for (String made : gone ? List.of(name, into) : List.of(name)) {
                    Path at = g.folders.standIn(ShellRules.expandHome(made)).normalize();
                    // a symbolic link is read from the folder it is in, a hard link from the folder of the command
                    g.folders.willLink(at, symbolic ? at.resolveSibling(source) : g.folders.standIn(source).normalize()); // a ".." of a symbolic link is read when it is followed
                }
            } catch (RuntimeException e) {
                // no name of this system: the command makes no link
            }
        }
    }

    // tar -czf ../backup.tgz src, go build -o ~/go/bin/api: a new file beside the project or in the home folder harms nothing. A hidden
    // place (~/.bashrc, ../other/.git) and the system's folders are refused as with >, and a file that would be lost is asked about.
    private Decision outside(String word) {
        String typed = ShellRules.expandHome(word), to = anew(oneOf(typed));
        List<String> rels = g.files.writeTargets(to);
        String real = last(rels);
        if (!(real.startsWith("..") || absolute(real)) || temp(real) || NO_FILE.contains(to.toLowerCase(java.util.Locale.ROOT)) || to.startsWith("/dev/fd/")) return null;
        for (String rel : rels) {
            if (!(rel.startsWith("..") || absolute(rel))) continue; // the name of a link in the project that leads out
            Path file = place(rel);
            if (file == null || !FileRules.openPlace(file, g.root, Path.of(System.getProperty("user.home")))) return outsideDeny(word);
        }
        if (FileRules.isFile(g.root, g.files.writeTargets(typed))) {
            return Decision.ask("`" + SafeOut.oneLine(word) + "` is a file outside the repository, and this command replaces it. Approve only if nobody needs the old one.");
        }
        return null;
    }

    // "$HOME/.ssh/*", the names a loop over a pattern brings: a pattern stands for names in its folder, read as one of them.
    // Windows takes no * or ? in a path.
    private static String oneOf(String word) {
        return FileRules.isGlob(word) ? word.replaceAll("\\[[^\\]/]*\\]|[*?]+", "x") : word;
    }

    private Path place(String rel) {
        return FileRules.place(g.root, rel);
    }

    private static boolean absolute(String rel) {
        try {
            return Path.of(rel).isAbsolute();
        } catch (java.nio.file.InvalidPathException e) { // a name Windows holds no file of
            return rel.matches("[A-Za-z]:.*");
        }
    }

    private static final Set<String> MOVERS = Set.of("mv", "move", "move-item", "mi", "rename-item", "ren", "rename");

    // A copy or move of a folder that holds a git folder or gitfile puts another repository's settings into the work tree, where
    // git status of this repository may run the programs they name; the target alone does not show it (cp -R /tmp/x lib).
    private Decision carried(ShellCommand c) {
        String name = c.name();
        boolean copy = ShellRules.COPIERS.contains(name);
        if (!copy && !MOVERS.contains(name)) return null;
        List<String> args = new ArrayList<>();
        for (String a : c.args()) args.add(fixed(a));
        int comment = 0;
        while (comment < args.size() && !args.get(comment).startsWith("#")) comment++;
        Decision all = carried(name, args, copy);
        // cp -R x lib # /tmp/y: read with the words after # and, where # starts a comment, without them
        if (comment == args.size() || all != null && all.denied()) return all;
        Decision before = carried(name, args.subList(0, comment), copy);
        return before == null ? all : before;
    }

    private Decision carried(String name, List<String> args, boolean copy) {
        List<String> sources = new ArrayList<>(operands(args));
        List<String> to;
        if (name.equals("robocopy") || name.equals("xcopy")) {
            sources.removeIf(a -> a.matches("/[A-Za-z+-]+(:.*)?"));
            to = sources.size() > 1 ? List.of(sources.get(1)) : List.of(".");
            sources = sources.isEmpty() ? sources : new ArrayList<>(sources.subList(0, 1));
        } else {
            to = destinations(args, sources);
            // the first is the folder; of a group such as -vt DIR a the guard also gets a, which is a source then
            int folder = to.isEmpty() ? -1 : sources.lastIndexOf(to.get(0));
            if (folder >= 0) sources.remove(folder);
        }
        if (to.stream().allMatch(t -> newTemp(t) || g.files.writeTargets(ShellRules.expandHome(t)).stream().allMatch(rel -> rel.startsWith("..")))) return null;
        Decision unknown = null;
        for (String s : sources) {
            for (String b : ShellWords.braces(ShellRules.expandHome(s))) {
                List<Path> found = g.files.expandGlob(b);
                if (found == null) return Decision.deny("`" + SafeOut.oneLine(s) + "` matches too many files to check.");
                for (Path p : found) {
                    // onto itself, as the COPY . . of a Dockerfile in a here-document reads
                    if (to.stream().allMatch(t -> g.folders.standIn(ShellRules.expandHome(t)).normalize().equals(p.toAbsolutePath().normalize()))) continue;
                    FileRules.Brings brings = g.files.bringsGit(p, copy);
                    if (brings == FileRules.Brings.YES) {
                        return Decision.deny("`" + SafeOut.oneLine(s) + "` holds a git folder or gitfile, the settings of another repository: " + (copy ? "copied" : "moved")
                                + " into the work tree, git status of this repository could run the programs they name. Use git submodule or git mv instead"
                                + (copy ? ", or remove that git folder in a command of its own first, not on this line." : "."));
                    }
                    if (brings == FileRules.Brings.NO && madeOnTheLine(s)) unknown = Decision.ask("the line writes into a git folder below `" + SafeOut.oneLine(s) + "` and then puts that folder into the work tree, "
                            + "where git status of this repository could run the programs its settings name. Approve only if you know what it writes.");
                    if (brings == FileRules.Brings.UNKNOWN) unknown = Decision.ask("`" + SafeOut.oneLine(s) + "` holds too many files, or a folder the guard cannot read, "
                            + "to look for a git folder or gitfile in it. Approve only if it holds no other repository's git settings.");
                }
            }
        }
        return unknown;
    }

    // The files a git command writes or removes. Paths go to `targets`, which are checked like those of rm; what git is told to write
    // (--output, archive -o) is read like the file of a redirect. null: nothing found here.
    private Decision gitWrites(ShellCommand c, List<String> args, List<String> targets) {
        GitWords git = GitWords.read(g.root, args);
        Decision found = null;
        List<String> out = git.outputs();
        if (!out.isEmpty()) {
            ShellCommand writes = new ShellCommand(c.raw(), c.words(), "git output", List.of(), new Written(out, List.of(), out, List.of(), List.of(), List.of()));
            found = unknownTarget(writes).strictest(targets(writes));
        }
        if (Set.of("rm", "mv", "checkout", "restore").contains(git.sub())) {
            if ("".equals(git.folder())) git.args().stream().filter(a -> !a.startsWith("-")).forEach(targets::add);
            found = gitPaths(git, targets);
        } else if (Set.of("apply", "am").contains(git.sub()) && git.folder() != null) {
            Path cd = g.folders.cd();
            List<String> applied = new ArrayList<>(git.applied());
            // git apply < x.patch: the shell opens the file, in the folder before -C. The end word of a here-document is no file.
            if (g.scratch.line == null || !g.scratch.line.contains("<<")) {
                for (String a : c.args()) if (inputFiles.contains(a)) applied.add(g.folders.standIn(ShellRules.expandHome(a)).toString());
            }
            if (!git.folder().isEmpty()) g.folders.enter(g.folders.standIn(git.folder()).normalize());
            found = patch("git", applied, List.of());
            g.folders.returnTo(cd);
        }
        if (!args.equals(c.args())) found = g.git.check(args).strictest(found);
        return found == null || found.kind() == Decision.Kind.ALLOW ? null : found.strictest(g.git.check(args));
    }

    // Git reads a path as a pattern: `*` takes in folders, a backslash escapes, `:/x` starts at the top, `:!x` is all but x. The files it
    // stands for are asked of git; what git does not track, checkout, restore and rm leave alone.
    private Decision gitPaths(GitWords git, List<String> targets) {
        if (git.unstages()) return null;
        Path base = g.folders.base();
        // checkout and restore of the whole tree are a question of GitRules
        boolean whole = git.whole(base), removes = git.sub().equals("rm"), ask = git.icase();
        if (removes && whole && git.has("--cached", 5)) { // git rm -r --cached . && git add .: the usual step after a change of .gitignore
            return Decision.ask("`git rm --cached` takes every file out of the index, the guardrail files too. Approve it if `git add` puts them back before the commit.");
        }
        List<String> paths = new ArrayList<>(git.paths());
        String into = git.sub().equals("mv") && paths.size() > 1 ? paths.remove(paths.size() - 1) : null;
        if (into != null && git.folder() != null) {
            String t = git.path(GitWords.spec(""), into);
            targets.add(t);
            if (isFolder(t)) paths.forEach(p -> targets.add(Fs.stripTrailingSlashes(t) + "/" + Fs.fileName(Fs.stripTrailingSlashes(p))));
        }
        String either = git.branchOrPath();
        if (!either.isEmpty() && !paths.contains(either)) paths.add(either);
        for (String word : paths) {
            GitWords.Spec s = GitWords.spec(word);
            ask |= s.magic() || FileRules.isGlob(word) || word.indexOf('\\') >= 0;
            if (s.exclude() || whole && !removes) continue;
            for (String p : new LinkedHashSet<>(List.of(s.path(), s.path().replaceAll("\\\\(.)", "$1")))) {
                String t = git.path(s, p);
                if (t == null || t.indexOf('$') >= 0) continue;
                if (word.equals(either) && !s.magic() && !Files.exists(g.folders.standIn(t))) {
                    ask |= !git.folder().isEmpty(); // a branch, or a file that is gone: git knows
                    continue;
                }
                targets.add(t);
                ask |= isFolder(t);
                String held = new OutputRules(g, inputFiles).below(t);
                if (held != null) return Decision.deny("`" + SafeOut.oneLine(t) + "` holds guardrail or state files (`" + held + "`). Name the files of the task.");
            }
        }
        String commit = git.commit();
        if (!commit.matches("[A-Za-z0-9_.@/][A-Za-z0-9_.@/~^{}-]*")) commit = "";
        if (!ask && commit.isEmpty() || git.folder() == null || whole && !removes) return null;
        List<String> list = new ArrayList<>(List.of("git"));
        if (git.icase()) list.add("--icase-pathspecs");
        list.addAll(List.of("ls-files", "-z", "--"));
        list.addAll(paths);
        String tracked;
        Path in;
        try {
            in = base.resolve(git.folder()).normalize();
            tracked = Files.isDirectory(in) ? sdlc.util.Proc.run(in, list.toArray(String[]::new)).out() : "";
            // git checkout develop -- .github brings files that are not here yet
            if (Files.isDirectory(in) && !commit.isEmpty()) {
                List<String> there = new ArrayList<>(List.of("git", "ls-tree", "-r", "-z", "--name-only", commit, "--"));
                for (String p : paths) if (!GitWords.spec(p).magic()) there.add(p);
                if (there.size() > 7) tracked += sdlc.util.Proc.run(in, there.toArray(String[]::new)).out();
            }
        } catch (RuntimeException e) {
            return null; // no path of this system
        }
        Locks.Snapshot locks = Locks.current(g.root);
        for (String file : tracked.split("\0")) {
            if (file.isEmpty()) continue;
            String rel = g.files.relative(in.resolve(file).normalize().toString());
            if (rel.startsWith("..")) continue; // another repository
            if (g.files.isProtected(rel, locks)) return Decision.deny("`" + SafeOut.oneLine(rel) + "` is a guardrail or state file. Only a human or the sdlc tool changes it.");
            if (!Glob.any(g.cfg.list("paths.code"), rel) || Glob.any(g.cfg.list("paths.agentWritable"), rel)) continue;
            Decision scope = g.files.scope(rel);
            if (scope.denied()) return scope;
        }
        return null;
    }

    // printf x > DIR/.git/config && cp -r DIR lib: the git folder is not there yet when the guard looks. rm -rf DIR/.git names no file in it.
    private boolean madeOnTheLine(String source) {
        String line = g.scratch.line, dir = Fs.stripTrailingSlashes(source.replace('\\', '/'));
        if (line == null || dir.isEmpty()) return false;
        return java.util.regex.Pattern.compile("(?i)" + java.util.regex.Pattern.quote(dir) + "/([^\\s;&|]*/)?(\\.git|git~1)/[^\\s;&|]").matcher(line.replaceAll("[\"']", "").replace('\\', '/')).find();
    }

    // A file created directly in the folder can also match a wildcard. A tree operation
    // includes folders with protected descendants, such as .github holding .github/workflows.
    private enum Reach { DIRECT, TREE }

    private boolean guardrails(String folder, Reach reach) {
        boolean direct = reach == Reach.DIRECT;
        Locks.Snapshot locks = Locks.current(g.root);
        for (String rel : g.files.writeTargets(ShellRules.expandHome(folder))) {
            if (rel.startsWith("..")) continue;
            String r = rel.equals(".") ? "" : Fs.stripTrailingSlashes(rel);
            if (r.isEmpty() || g.files.isProtected(r, locks) || direct && g.files.isProtected(r + "/x", locks)) return true;
            String prefix = r + "/";
            for (String glob : g.cfg.list("paths.protected")) {
                String n = Glob.normalize(glob);
                if (direct && n.startsWith("*")) return true;
                if (n.startsWith(prefix) && (!direct || n.indexOf('/', prefix.length()) < 0)) return true;
            }
        }
        return false;
    }

    // "$(mktemp)", "$(mktemp -d)/x", "$(mktemp /tmp/notes.XXXXXX)": a new file or folder in the temp folder. mktemp -p DIR and a
    // pattern outside the temp folder make it elsewhere.
    boolean newTemp(String word) {
        Matcher m = MKTEMP.matcher(word);
        // "$(mktemp -d)/../../home" leaves the new folder again
        if (!m.matches() || m.group(2) != null && m.group(2).contains("..")) return false;
        boolean inTemp = false;
        String[] args = m.group(1).strip().split("\\s+");
        for (int i = 0; i < args.length; i++) {
            String a = args[i];
            if (a.isEmpty() || Set.of("-d", "-q", "-u", "-t", "-dq", "-qd", "--directory", "--quiet", "--dry-run", "--tmpdir").contains(a)) {
                inTemp |= a.equals("-t") || a.equals("--tmpdir");
            } else if (a.startsWith("--suffix=") && !a.contains("/")) {
                continue; // mktemp --suffix=.json: the end of the name
            } else if (a.equals("2>") && i + 1 < args.length && args[i + 1].equals("/dev/null")) {
                i++; // mktemp -d 2>/dev/null
            } else if ((a.equals("-p") && i + 1 < args.length || a.startsWith("--tmpdir=")) && belowTemp(ShellRules.expandHome(a.equals("-p") ? args[++i] : a.substring(9)))) {
                inTemp = true; // mktemp -p /tmp x.XXXX: the folder is named, and the pattern is a name in it
            } else if (a.startsWith("-") || a.contains(">") || !(inTemp && !a.contains("/")) && !belowTemp(ShellRules.expandHome(a))) {
                return false;
            }
        }
        return true;
    }

    private boolean isFolder(String word) {
        if (word.endsWith("/") || word.endsWith("\\") || word.equals(".") || word.equals("..")) return true;
        try {
            return Files.isDirectory(g.folders.resolve(ShellRules.expandHome(word)));
        } catch (RuntimeException e) {
            return false;
        }
    }

    // rm, rmdir, unlink and mv (git's too) take names away; what a command makes puts them there again.
    private void names(ShellCommand c) {
        String name = c.name().equals("git") ? c.args().stream().filter(a -> a.equals("rm") || a.equals("mv")).findFirst().orElse("") : c.name();
        Written w = c.written();
        List<String> args = c.args().stream().map(this::fixed).flatMap(a -> ShellWords.braces(a).stream()).toList(), operands = operands(args);
        List<String> made = new ArrayList<>(w.made());
        made.addAll(w.output());
        for (String[] in : w.inFolder()) made.add(in[1]);
        if (name.equals("mkdir") || name.equals("install") && args.stream().anyMatch(a -> ShellCommand.shortFlag(a, "d") || a.equals("--directory"))) made.addAll(operands);
        if (MOVERS.contains(name)) {
            made.addAll(destinations(args, operands));
            operands.removeAll(destinations(args, operands));
        }
        if (REMOVERS.contains(name) || MOVERS.contains(name) || name.equals("unlink")) for (String n : operands) g.folders.willTake(named(n));
        for (String m : made) {
            for (String b : ShellWords.braces(m)) {
                if (b.contains("$") || b.contains("`") || FileRules.isGlob(b)) g.folders.willMakeUnseen();
                else g.folders.willMake(named(b));
            }
        }
    }

    // The programs whose words and redirects show every file and folder they make; of git, the subcommands that do.
    private static final Set<String> SHOWN = Set.of("rm", "rmdir", "unlink", "del", "rd", "ri", "remove-item", "mv", "move", "move-item", "mi", "rename-item", "ren", "rename",
            "cp", "copy", "copy-item", "cpi", "ln", "install", "mkdir", "touch", "tee", "truncate", "chmod", "chown", "echo", "printf", "true", "false", ":", "cd", "pushd",
            "popd", "pwd", "ls", "cat", "head", "tail", "grep", "wc", "test", "[", "[[", "sleep", "date", "for", "fi", "done", "esac", "{", "}", "exit", "set", "export", "stat");
    private static final Set<String> SHOWN_GIT = Set.of("rm", "mv", "add", "status", "log", "diff", "show");

    void runs(ShellCommand c) {
        boolean shown = c.name().equals("git") ? !c.args().isEmpty() && SHOWN_GIT.contains(c.args().get(0)) : SHOWN.contains(c.name());
        if (!shown) g.folders.willMakeUnseen();
    }

    // mkdir without -p fails on a name that is taken, by a link too: what runs only after it worked finds a folder there.
    void makesFolders(List<String> words) {
        if (words.size() < 2 || !words.get(0).equals("mkdir") || words.stream().anyMatch(w -> w.startsWith("-") || w.contains("$") || w.contains("`"))) return;
        for (String n : operands(words.subList(1, words.size()))) g.folders.willMakeFolder(named(n));
    }

    private Path named(String word) {
        return g.folders.standIn(ShellRules.expandHome(word)).normalize();
    }

    private static boolean slashed(String word) {
        return word.endsWith("/") || word.endsWith("\\");
    }

    // Where the line removed a name of the project before, the command that makes it again writes into the folder it lies in, not
    // where the old link led.
    private String anew(String word) {
        if (slashed(word) || !g.folders.tookAway(named(word))) return word;
        String rel = g.files.relative(word);
        return rel.startsWith("..") || absolute(rel) ? word : String.valueOf(named(word).getParent());
    }

    // The words of a command that are no option, no redirect sign and no file a redirect names.
    private List<String> operands(List<String> args) {
        List<String> out = new ArrayList<>();
        for (int i = 0; i < args.size(); i++) {
            String a = args.get(i);
            if (redirect(a)) i++;
            else if (!a.startsWith("-") && !inputFiles.contains(a)) out.add(a);
        }
        return out;
    }

    // What a copy writes to. The folder an option names (cp -t DIR a b, cp --target-directory=DIR a, Copy-Item a -Destination
    // DIR; --target-directory in every short form the tools take), or else the last operand. Where a group of short options holds a t (cp -vt DIR a, install -ostaff a b) the guard
    // cannot tell which of the two it is, so both are returned.
    private List<String> destinations(List<String> args, List<String> operands) {
        List<String> perhaps = new ArrayList<>();
        for (int i = 0; i < args.size(); i++) {
            String a = args.get(i);
            // the tools take every short form of the long option that no other option shares: --target=DIR, --tar DIR, --t=DIR
            int eq = a.indexOf('=');
            String option = eq < 0 ? a : a.substring(0, eq);
            boolean target = option.length() >= 3 && "--target-directory".startsWith(option);
            if (target && eq >= 0) return List.of(a.substring(eq + 1));
            if ((a.equals("-t") || target || a.equalsIgnoreCase("-destination")) && i + 1 < args.size()) return List.of(args.get(i + 1));
            if (!a.startsWith("-") || a.startsWith("--") || !a.matches("^-[a-zA-Z]*t.*$")) continue;
            String rest = a.substring(a.indexOf('t') + 1);
            if (!rest.isEmpty()) perhaps.add(rest);
            else if (i + 1 < args.size()) perhaps.add(args.get(i + 1));
        }
        if (operands.size() > 1 || !perhaps.isEmpty() && !operands.isEmpty()) perhaps.add(operands.get(operands.size() - 1));
        // cp a b < b: a word that is also the file of an input redirect may still be the operand, so it is checked as well
        for (String a : args) if (inputFiles.contains(a)) perhaps.add(a);
        return perhaps;
    }

    // ~/.claude, ~/.bashrc, ~/.gitconfig: an entry of the home folder whose name starts with a dot holds the settings of the user's tools.
    // It is no temp file, also where the home folder lies in the temp folder (a container with HOME=/tmp).
    private static boolean homeSettings(Path real) {
        // $HOME as the shell expands it, and Java's own home folder
        for (String h : new String[] {System.getenv("HOME"), System.getProperty("user.home")}) {
            if (h == null || h.isBlank() || !Path.of(h).isAbsolute()) continue;
            Path home = Path.of(h).normalize();
            try {
                home = home.toRealPath();
            } catch (IOException | RuntimeException e) {
                // a home folder that is not there is compared as named
            }
            if (real.startsWith(home) && !real.equals(home) && home.relativize(real).getName(0).toString().startsWith(".")) return true;
        }
        return false;
    }

    // Below the system's temp folder, by the real path: build logs and the agent's scratch folder lie there.
    boolean belowTemp(String word) {
        try {
            Path real = Folders.real(g.folders.resolve(word).normalize());
            if (real == null || real.startsWith(g.root.toRealPath())) return false; // the repository itself may be in temp
            if (homeSettings(real)) return false;
            List<String> temps = new ArrayList<>(List.of("/tmp", "/var/tmp", "/dev/shm", System.getProperty("java.io.tmpdir")));
            // the temp folder the user's own session names, unless it is a folder that holds the home folder or the repository
            String named = System.getenv("TMPDIR");
            if (named != null && Path.of(named).isAbsolute()) {
                Path n = Path.of(named).normalize();
                if (!Path.of(System.getProperty("user.home")).startsWith(n) && !g.root.startsWith(n)) temps.add(named);
            }
            for (String t : temps) {
                Path temp = Path.of(t);
                if (!Files.isDirectory(temp)) continue;
                if (real.startsWith(temp.toRealPath())) return true; // the folder itself too: cp a /tmp/ makes /tmp/a
            }
        } catch (IOException | RuntimeException e) {
            return false;
        }
        return false;
    }

    Decision patchOrArchive(ShellCommand c) {
        String name = c.name();
        List<String> args = c.args();
        String first = c.firstArg();
        if (name.equals("patch") || name.equals("git") && (first.equals("apply") || first.equals("am"))) return patch(name, args, c.raw().subList(0, c.raw().size() - c.words().size()));
        boolean extract = switch (name) {
            case "tar", "bsdtar" -> first.matches("^-?[a-zA-Z]*x[a-zA-Z]*$") || args.stream().anyMatch(a -> a.equals("--extract") || a.equals("--get") || ShellCommand.shortFlag(a, "x"));
            case "unzip" -> args.stream().noneMatch(a -> ShellCommand.shortFlag(a, "lptvzZ"));
            case "7z", "7za" -> first.equals("x") || first.equals("e");
            case "jar" -> first.matches("^-?[a-zA-Z]*x[a-zA-Z]*$") || args.contains("--extract");
            case "cpio" -> args.stream().anyMatch(a -> a.equals("--extract") || ShellCommand.shortFlag(a, "i"));
            default -> false;
        };
        if (!extract) return null;
        String dest = ".";
        for (int i = 0; i < args.size(); i++) {
            String a = args.get(i);
            boolean flag = name.equals("unzip") ? a.equals("-d") : a.equals("-C") || a.equals("--directory");
            if (flag && i + 1 < args.size()) dest = args.get(i + 1);
            else if (a.startsWith("--directory=")) dest = a.substring("--directory=".length());
            else if (name.startsWith("7z") && a.startsWith("-o") && a.length() > 2) dest = a.substring(2);
        }
        String path = ShellRules.expandHome(dest);
        Decision odd = g.files.oddName(List.of(path));
        if (odd != null) return odd;
        String rel = g.files.relative(path);
        if (rel.startsWith("..") || ShellRules.BUILD_OUTPUT.matcher(rel).matches() || Glob.any(g.cfg.list("paths.agentWritable"), rel + "/x")) return null;
        return Decision.ask("`" + name + "` unpacks files the guard cannot list into `" + SafeOut.oneLine(dest) + "`. Approve only if nothing lands outside the task scope or on a guardrail file.");
    }

    // The head of a file in a context diff (diff -c), which patch reads too.
    private static final java.util.regex.Pattern CONTEXT_DIFF = java.util.regex.Pattern.compile("(?m)^\\*\\*\\* (\\S[^\\r\\n]*)\\r?\\n--- (\\S[^\\r\\n]*)\\r?\\n\\*{5}");

    // git apply takes only the patches it is given. patch takes [FILE [PATCH]], or the patch from <, and -o writes a file of its own.
    private Decision patch(String name, List<String> args, List<String> before) {
        boolean git = name.equals("git");
        List<String> rest = git ? args.subList(1, args.size()) : args;
        if (rest.stream().anyMatch(a -> Set.of("--check", "--stat", "--numstat", "--summary", "--dry-run").contains(a))) return null;
        int strip = git ? 1 : -1;
        String dir = "";
        List<String> files = new ArrayList<>(), named = new ArrayList<>(), ends = new ArrayList<>(), out = new ArrayList<>();
        boolean backup = false;
        for (int i = 0; i < rest.size(); i++) {
            String a = rest.get(i);
            boolean next = i + 1 < rest.size();
            if (redirect(a)) i++;
            else if (inputFiles.contains(a)) continue;
            else if (a.matches("^-p\\d+$")) strip = Integer.parseInt(a.substring(2));
            else if (a.matches("^--strip=\\d+$")) strip = Integer.parseInt(a.substring("--strip=".length()));
            else if ((a.equals("-p") || a.equals("--strip")) && next && rest.get(i + 1).matches("\\d+")) strip = Integer.parseInt(rest.get(++i));
            else if ((a.equals("-d") || a.equals("--directory")) && next) dir = rest.get(++i);
            else if (a.startsWith("--directory=")) dir = a.substring("--directory=".length());
            else if (!git && a.startsWith("--") && a.contains("=")) {
                String value = a.substring(a.indexOf('=') + 1);
                if (a.startsWith("--in")) files.add(value);
                else if (a.startsWith("--o")) out.add(value);
                else if (a.startsWith("--su")) ends.add(value);
            } else if (!git && a.matches("-[a-zA-Z].*")) { // patch -Np2, -dFOLDER, -bz .orig
                for (int k = 1; k < a.length(); k++) {
                    char c = a.charAt(k);
                    backup |= c == 'b';
                    if ("pdiozBDFgrVxY".indexOf(c) < 0) continue;
                    String value = k + 1 < a.length() ? a.substring(k + 1) : next ? rest.get(++i) : "";
                    if (c == 'p' && value.matches("\\d+")) strip = Integer.parseInt(value);
                    else if (c == 'd') dir = value;
                    else if (c == 'i') files.add(value);
                    else if (c == 'o') out.add(value);
                    else if (c == 'z') ends.add(value);
                    break;
                }
            } else if (a.startsWith("--backup")) backup = true;
            else if (!a.startsWith("-")) (git ? files : named).add(a);
        }
        if (backup) ends.addAll(OutputRules.suffixes(before));
        String prefix = dir.isEmpty() ? "" : Fs.stripTrailingSlashes(dir) + "/";
        if (named.size() > 1) files.add(named.get(1));
        // a here-document is marked like the file of <, and its end word is no file
        if (files.isEmpty() && (g.scratch.line == null || !g.scratch.line.contains("<<"))) args.stream().filter(inputFiles::contains).forEach(files::add);
        Set<String> targets = new LinkedHashSet<>();
        for (String f : files) {
            try {
                Path p = g.folders.base().resolve(ShellRules.expandHome(f));
                if (!Files.isRegularFile(p) || Files.size(p) >= 5_000_000) continue;
                String text = Files.readString(p);
                List<String> found = new ArrayList<>(FileRules.diffTargets(text, strip));
                if (!git) for (var m = CONTEXT_DIFF.matcher(text); m.find(); ) found.addAll(FileRules.diffTargets("--- " + m.group(1) + "\n+++ " + m.group(2) + "\n", strip));
                for (String t : found) {
                    String plain = t.replaceFirst("\\s+\\d{4}-\\d\\d-\\d\\d[ T].*$", ""); // diff -u writes the date behind blanks where a tab is lost
                    targets.add(plain);
                    if (!git && strip < 0) targets.add(Fs.fileName(plain)); // without -p patch looks for the last part of the name
                }
            } catch (IOException | RuntimeException e) {
            }
        }
        String what = git ? "git " + args.get(0) : name;
        if (!named.isEmpty() && (!targets.isEmpty() || files.isEmpty())) targets = new LinkedHashSet<>(List.of(named.get(0))); // the file it is given, whatever the patch says
        if (!out.isEmpty()) targets = new LinkedHashSet<>(out);
        if (targets.isEmpty()) return Decision.ask("`" + what + "` applies a patch the guard cannot read. Approve only if every file it changes is inside the task scope.");
        for (String t : List.copyOf(targets)) for (String end : ends) targets.add(t + end);
        return g.files.checkEdit(targets.stream().map(t -> prefix + t).toList());
    }

    // rm -r and its like, which take a whole folder away
    private static boolean recursive(ShellCommand c) {
        return REMOVERS.contains(c.name())
                && c.args().stream().anyMatch(a -> ShellCommand.shortFlag(a, "rR") || a.equalsIgnoreCase("--recursive") || a.equalsIgnoreCase("-recurse") || a.equalsIgnoreCase("/s"));
    }

    Decision remove(ShellCommand c) {
        if (!REMOVERS.contains(c.name())) return null;
        List<String> args = c.args();
        boolean recursive = recursive(c);
        boolean buildOutput = true;
        for (String a : args) {
            if (a.startsWith("-") || g.scratch.removable(a, recursive) || newTemp(a)) continue;
            String rel = g.files.relative(a.replace("~", System.getProperty("user.home")));
            if (recursive && buildOutput) buildOutput = ShellRules.BUILD_OUTPUT.matcher(a.contains("~") ? g.files.relative(a) : rel).matches();
            if (a.equalsIgnoreCase("/s") || a.equalsIgnoreCase("/q")) continue;
            if (a.equals("/") || a.equals("~") || a.equals("*") || a.equals(".") || a.equals("..") || a.startsWith("$HOME") || rel.startsWith("..") || rel.isEmpty() || rel.equals(".git") || rel.startsWith(".git/")) {
                String why = rel.startsWith("..") || a.startsWith("$HOME") || a.equals("/") || a.equals("~") || a.equals("..") ? "it is outside the project"
                        : rel.equals(".git") || rel.startsWith(".git/") ? "it is git's own folder" : "it is the whole project";
                return Decision.deny("refusing to delete `" + SafeOut.oneLine(a) + "`: " + why + ".");
            }
        }
        return !recursive || buildOutput ? Decision.allow() : Decision.ask("recursive delete of " + SafeOut.oneLine(String.join(" ", args)));
    }
}
