package sdlc.guard;

import java.io.IOException;
import java.nio.file.FileVisitOption;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import sdlc.core.Locks;
import sdlc.util.Glob;
import sdlc.util.SafeOut;

// Commands that write files no word of theirs names as such: find's actions, the names xargs and parallel are fed, and the
// programs of sed and awk. Each file is judged as if the line named it. What the guard cannot read gets the answer it had.
record FeedRules(Guard g, ShellRules shell) {
    private static final Set<String> EXEC = Set.of("-exec", "-execdir", "-ok", "-okdir");
    private static final Set<String> FILE_OUT = Set.of("-fprint", "-fprint0", "-fprintf", "-fls");
    private static final Pattern OF_FILE = Pattern.compile("\"?\\$(?:[0-9@*]|\\{[0-9@*][^}]*\\})[A-Za-z0-9_.-]*\"?");
    private static final int MOST_ENTRIES = 50_000, MOST_RUNS = 50;

    Decision check(ShellCommand c) {
        Decision d = switch (c.name()) {
            case "find", "gfind" -> find(c);
            case "sed", "gsed" -> sed(plain(c.args()));
            case "awk", "gawk", "mawk", "nawk" -> awk(plain(c.args()));
            case "parallel" -> parallel(c.args(), List.of());
            default -> null;
        };
        return d == null ? Decision.allow() : d;
    }

    // The words of a command without its redirects
    private List<String> plain(List<String> args) {
        List<String> out = new ArrayList<>();
        for (int i = 0; i < args.size(); i++) {
            if (WriteRules.redirect(args.get(i))) i++;
            else if (!shell.inputFile(args.get(i))) out.add(args.get(i));
        }
        return out;
    }

    // The program writes this file itself, as a redirect to it does
    private Decision writes(String file) {
        return file.isBlank() || file.startsWith("/dev/std") ? Decision.allow() : shell.command(List.of(":", ">", file));
    }

    // A guardrail file, or code the task may not change: the only files whose answer differs from that of any other name
    private boolean guarded(String rel, Locks.Snapshot locks, boolean code) {
        if (rel.isEmpty() || rel.startsWith("..")) return false;
        if (g.files.isProtected(rel, locks)) return true;
        return code && Glob.any(g.cfg.list("paths.code"), rel) && !Glob.any(g.cfg.list("paths.agentWritable"), rel) && g.files.scope(rel).denied();
    }

    // ---- find

    // What one test of find says of a file: true, false or, where the guard does not know, both
    private static final int TRUE = 1, FALSE = 2, EITHER = 3;
    private static final Set<String> NO_VALUE = Set.of("-print", "-print0", "-ls", "-depth", "-d", "-xdev", "-mount", "-noleaf", "-daystart", "-follow", "-warn", "-nowarn", "-true",
            "-ignore_readdir_race", "-noignore_readdir_race");
    private static final Set<String> UNREAD = Set.of("-readable", "-writable", "-executable", "-nouser", "-nogroup", "-quit");

    private static final class Expression {
        private final List<String> words;
        private final Map<Integer, Pattern> patterns = new HashMap<>();
        private int at;
        private Path entry;
        private String shown, name, type;
        private final Set<Integer> reached = new LinkedHashSet<>(); // the actions this file may come to
        private boolean pruned;

        Expression(List<String> words) {
            this.words = words;
        }

        void read(Path path, String file, String kind) {
            entry = path;
            shown = file;
            String plain = file.length() > 1 && file.endsWith("/") ? file.substring(0, file.length() - 1) : file;
            name = plain.substring(plain.lastIndexOf('/') + 1);
            type = kind;
            at = 0;
            reached.clear();
            pruned = false;
            while (at < words.size()) {
                list(TRUE);
                if (at < words.size()) at++; // a ) with no ( before it
            }
        }

        // More brackets in brackets than anyone types
        boolean deep() {
            int open = 0;
            for (String w : words) {
                if (w.equals("(") && ++open > 100) return true;
                if (w.equals(")")) open--;
            }
            return false;
        }

        private boolean next(String... any) {
            return at < words.size() && List.of(any).contains(words.get(at));
        }

        // how: whether find gets to this part (TRUE it does, FALSE it does not, EITHER)
        private int list(int how) {
            int value = either(how);
            while (next(",")) {
                at++;
                value = either(how);
            }
            return value;
        }

        private static int and(int a, int b) {
            return (a & b & TRUE) | ((a | b) & FALSE);
        }

        private static int not(int a) {
            return (a & TRUE) << 1 | (a & FALSE) >> 1;
        }

        private int either(int how) {
            int value = all(how);
            while (next("-o", "-or")) {
                at++;
                value = not(and(not(value), not(all(and(how, not(value))))));
            }
            return value;
        }

        private int all(int how) {
            int value = TRUE;
            while (at < words.size() && !next("-o", "-or", ")", ",")) {
                if (next("-a", "-and")) at++;
                else value = and(value, one(and(how, value)));
            }
            return value;
        }

        private int one(int how) {
            String w = words.get(at++);
            if (w.equals("!") || w.equals("-not")) {
                boolean not = true;
                for (; next("!", "-not"); at++) not = !not;
                int value = at < words.size() ? one(how) : EITHER;
                return not ? not(value) : value;
            }
            if (w.equals("(")) {
                int value = list(how);
                if (next(")")) at++;
                return value;
            }
            if (NO_VALUE.contains(w)) return TRUE;
            if (UNREAD.contains(w)) return EITHER;
            if (w.equals("-false")) return FALSE;
            if (w.equals("-empty")) return empty() ? TRUE : FALSE;
            if (w.equals("-prune")) {
                pruned |= how == TRUE;
                return TRUE;
            }
            if (w.equals("-delete") || EXEC.contains(w) || FILE_OUT.contains(w)) {
                if ((how & TRUE) != 0) reached.add(at - 1);
                if (w.equals("-delete")) return TRUE;
                if (!EXEC.contains(w)) {
                    at += w.equals("-fprintf") ? 2 : 1;
                    return TRUE;
                }
                at = end(words, at) + 1;
                return EITHER;
            }
            if (!w.startsWith("-") || at >= words.size()) return EITHER;
            int value = at++;
            return switch (w) {
                case "-maxdepth", "-mindepth", "-printf" -> TRUE;
                case "-type" -> words.get(value).matches("[a-z](,[a-z])*") ? words.get(value).contains(type) ? TRUE : FALSE : EITHER;
                case "-name", "-iname" -> matches(value, name, w.equals("-iname"));
                case "-path", "-wholename", "-ipath", "-iwholename" -> matches(value, shown, w.startsWith("-i"));
                default -> EITHER;
            };
        }

        private boolean empty() {
            try {
                if (!type.equals("d")) return type.equals("f") && Files.size(entry) == 0;
                try (var below = Files.list(entry)) {
                    return below.findAny().isEmpty();
                }
            } catch (IOException | RuntimeException e) {
                return true;
            }
        }

        private int matches(int value, String text, boolean anyCase) {
            Pattern p = patterns.computeIfAbsent(value, k -> fnmatch(words.get(k), anyCase));
            return p == null ? EITHER : p.matcher(text).matches() ? TRUE : FALSE;
        }

        // The end of the command after -exec
        static int end(List<String> words, int from) {
            int end = from;
            while (end < words.size() && !words.get(end).equals(";") && !(words.get(end).equals("+") && words.get(end - 1).equals("{}"))) end++;
            return end;
        }
    }

    // A pattern as find and git read it: * and ? take a / too. Null: one the guard does not follow.
    private static Pattern fnmatch(String glob, boolean anyCase) {
        StringBuilder re = new StringBuilder();
        for (int i = 0; i < glob.length(); i++) {
            char c = glob.charAt(i);
            if (c == '$' || c == '`') return null;
            if (c == '*') re.append(".*");
            else if (c == '?') re.append('.');
            else if (c == '\\' && i + 1 < glob.length()) re.append(Pattern.quote(String.valueOf(glob.charAt(++i))));
            else if (c == '[') {
                Matcher set = Pattern.compile("\\[([!^]?)([A-Za-z0-9._ -]+)\\]").matcher(glob).region(i, glob.length());
                if (!set.lookingAt()) return null;
                re.append(set.group(1).isEmpty() ? "[" : "[^").append(set.group(2).replaceAll("-$", "\\\\-").replaceAll("^-", "\\\\-")).append(']');
                i = set.end() - 1;
            } else re.append(Pattern.quote(String.valueOf(c)));
        }
        try {
            return Pattern.compile(re.toString(), Pattern.DOTALL | (anyCase ? Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE : 0));
        } catch (java.util.regex.PatternSyntaxException e) { // [z-a]
            return null;
        }
    }

    private record Search(List<String> roots, Expression expression, boolean follow, int min, int max) {
        static Search of(List<String> args) {
            int k = 0;
            boolean follow = args.contains("-follow");
            while (k < args.size() && args.get(k).matches("-([HLP]+|D|O\\d*)")) {
                follow |= args.get(k).contains("L");
                k += args.get(k).equals("-D") ? 2 : 1;
            }
            List<String> roots = new ArrayList<>();
            while (k < args.size() && !args.get(k).startsWith("-") && !Set.of("(", "!").contains(args.get(k))) roots.add(args.get(k++));
            List<String> words = args.subList(Math.min(k, args.size()), args.size());
            return new Search(roots.isEmpty() ? List.of(".") : roots, new Expression(words), follow, depth(words, "-mindepth", 0), depth(words, "-maxdepth", Integer.MAX_VALUE));
        }

        private static int depth(List<String> words, String option, int none) {
            int i = words.indexOf(option);
            return i >= 0 && i + 1 < words.size() && words.get(i + 1).matches("\\d{1,6}") ? Integer.parseInt(words.get(i + 1)) : none;
        }
    }

    private Decision find(ShellCommand c) {
        List<String> args = plain(c.args()).stream().map(a -> ShellRules.inFolder(a, shell.here())).toList();
        if (args.stream().noneMatch(a -> a.equals("-delete") || EXEC.contains(a) || FILE_OUT.contains(a))) return null;
        Search search = Search.of(args);
        List<String> words = search.expression().words;
        Decision[] result = {Decision.allow()};
        for (int i = 0; i < words.size(); i++) {
            if (FILE_OUT.contains(words.get(i)) && i + 1 < words.size()) result[0] = result[0].strictest(writes(words.get(i + 1)));
            // a command that names a guardrail file itself needs no file found
            if (EXEC.contains(words.get(i))) {
                // sh -c 'mv "$1" "${1%.js}.ts"' _ {}: a name made of the file found is judged below, for each file
                Decision d = shell.command(words.subList(i + 1, Math.max(i + 1, Expression.end(words, i + 1))).stream().map(w -> OF_FILE.matcher(w).replaceAll("{}")).toList());
                if (d.denied()) return d;
            }
        }
        if (result[0].denied()) return result[0];
        if (search.expression().deep()) return Decision.ask("the search of `find` has more brackets in brackets than the guard can follow.");
        Locks.Snapshot locks = Locks.current(g.root);
        Set<Path> folders = new HashSet<>();
        int[] runs = new int[words.size()];
        boolean whole = walk(search, (file, shown) -> {
            if (result[0].denied() || search.expression().reached.isEmpty()) return;
            String rel = g.files.relative(file.toString());
            boolean guarded = guarded(rel, locks, true);
            for (int action : search.expression().reached) {
                String a = words.get(action);
                boolean inFolder = a.endsWith("dir"), newFolder = inFolder && folders.size() < MOST_RUNS && folders.add(file.getParent());
                // find deletes a folder only when it is empty, and judges what was in it here file by file
                if (FILE_OUT.contains(a) || a.equals("-delete") && Files.isDirectory(file, LinkOption.NOFOLLOW_LINKS) || !guarded && !newFolder || runs[action] > 2 * MOST_RUNS) continue;
                runs[action]++;
                List<String> command = a.equals("-delete") ? List.of("rm", "-f", file.toString())
                        : with(words.subList(action + 1, Expression.end(words, action + 1)), "{}", inFolder ? "./" + file.getFileName() : shown);
                Path before = g.folders.cd();
                Decision d;
                try {
                    if (inFolder) g.folders.enter(file.getParent());
                    d = shell.command(command);
                } finally {
                    g.folders.returnTo(before);
                }
                if (d.denied()) d = Decision.deny("`find " + a + "` reaches `" + SafeOut.oneLine(rel) + "`: " + d.reason());
                result[0] = result[0].strictest(d);
            }
        });
        if (!whole && !result[0].denied()) {
            result[0] = Decision.ask("`find " + SafeOut.oneLine(String.join(" ", search.roots())) + "` reaches more files than the guard can check. Point it at a smaller folder.");
        }
        return result[0];
    }

    private static List<String> with(List<String> command, String token, String value) {
        return command.stream().map(w -> w.replace(token, value)).toList();
    }

    // Gives each file the search comes to with the name find prints for it. False: there are too many.
    private boolean walk(Search search, BiConsumer<Path, String> each) {
        int[] count = {0};
        for (String root : search.roots()) {
            if (root.indexOf('$') >= 0 || root.indexOf('`') >= 0) continue;
            String word = ShellRules.expandHome(root);
            List<Path> starts;
            try {
                starts = FileRules.isGlob(word) ? g.files.expandGlob(word) : List.of(g.folders.resolve(word).normalize());
            } catch (RuntimeException e) {
                continue; // no name this system takes
            }
            if (starts == null) return false;
            for (Path start : starts) {
                // outside the repository nothing is a guardrail file; a link followed from there is not looked for
                if (!Files.exists(start) || !start.startsWith(g.root) && !g.root.startsWith(start)) continue;
                String prefix = FileRules.isGlob(word) ? start.toString() : word;
                try {
                    Files.walkFileTree(start, search.follow() ? EnumSet.of(FileVisitOption.FOLLOW_LINKS) : EnumSet.noneOf(FileVisitOption.class), search.max(), new SimpleFileVisitor<>() {
                        private FileVisitResult visit(Path p, String type) {
                            if (++count[0] > MOST_ENTRIES) return FileVisitResult.TERMINATE;
                            if (type.equals("d") && !p.startsWith(g.root) && !g.root.startsWith(p)) return FileVisitResult.SKIP_SUBTREE;
                            String below = start.relativize(p).toString().replace('\\', '/');
                            String shown = below.isEmpty() ? prefix : (prefix.endsWith("/") ? prefix : prefix + "/") + below;
                            search.expression().read(p, shown, type);
                            if (!below.isEmpty() && start.relativize(p).getNameCount() >= search.min() || search.min() == 0) each.accept(p, shown);
                            String rel = g.files.relative(p.toString());
                            boolean output = !below.isEmpty() && type.equals("d") && (ShellRules.BUILD_OUTPUT.matcher(rel).matches() || rel.equals(".git/objects"));
                            return output || search.expression().pruned && type.equals("d") ? FileVisitResult.SKIP_SUBTREE : FileVisitResult.CONTINUE;
                        }

                        @Override
                        public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                            return visit(dir, "d");
                        }

                        @Override
                        public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                            return visit(file, attrs.isSymbolicLink() ? "l" : attrs.isDirectory() ? "d" : "f");
                        }

                        @Override
                        public FileVisitResult visitFileFailed(Path file, IOException e) {
                            return FileVisitResult.CONTINUE;
                        }
                    });
                } catch (IOException | RuntimeException e) {
                    return false;
                }
                if (count[0] > MOST_ENTRIES) return false;
            }
        }
        return true;
    }

    // ---- xargs and parallel

    private static final Pattern XARGS_VALUE = Pattern.compile("-[InPLdEsaJ]|--(arg-file|delimiter|eof|max-lines|max-args|max-procs|max-chars|process-slot-var)");

    // feeder | words: the names the feeder prints, as operands of the command that xargs or parallel runs
    Decision piped(List<String> feeder, List<String> words) {
        int at = 0;
        while (at < words.size() && (ShellRules.KEYWORDS.contains(words.get(at)) || Set.of("command", "builtin", "exec", "time", "nohup").contains(words.get(at)))) at++;
        while (!feeder.isEmpty() && ShellRules.KEYWORDS.contains(feeder.get(0))) feeder = feeder.subList(1, feeder.size());
        String program = at < words.size() ? ShellRules.baseName(words.get(at)) : "";
        if (!program.equals("xargs") && !program.equals("parallel") || feeder.isEmpty()) return Decision.allow();
        List<String> args = plain(words.subList(at + 1, words.size())), names = new ArrayList<>();
        boolean typed = Set.of("echo", "printf").contains(feeder.get(0));
        if (typed) printed(feeder, names);
        else listed(plain(feeder), names);
        if (names.isEmpty()) return Decision.allow();
        if (program.equals("parallel")) {
            Decision d = parallel(args, names);
            return d == null || !typed && !d.denied() ? Decision.allow() : d;
        }
        String token = null;
        int k = 0;
        while (k < args.size() && args.get(k).startsWith("-")) {
            String a = args.get(k++);
            if (a.equals("--")) break;
            if ((a.equals("-I") || a.equals("-J")) && k < args.size()) token = args.get(k);
            else if (a.matches("-[IJi].+")) token = a.substring(2);
            else if (a.equals("-i") || a.matches("--rep[a-z]*")) token = "{}";
            else if (a.matches("--rep[a-z]*=.+")) token = a.substring(a.indexOf('=') + 1);
            if (XARGS_VALUE.matcher(a).matches()) k++;
        }
        Decision d = each(args.subList(Math.min(k, args.size()), args.size()), token, names);
        return !typed && !d.denied() ? Decision.allow() : d;
    }

    private Decision each(List<String> command, String token, List<String> names) {
        if (command.isEmpty()) return Decision.allow();
        if (token == null) {
            List<String> all = new ArrayList<>(command);
            all.addAll(names);
            return shell.command(all);
        }
        Decision result = Decision.allow();
        for (String n : names.subList(0, Math.min(names.size(), MOST_RUNS))) {
            result = result.strictest(shell.command(with(command, token, n)));
            if (result.denied()) return result;
        }
        if (names.size() > MOST_RUNS) result = result.strictest(Decision.ask("the line runs a command for " + names.size() + " names, and the guard has looked at the first " + MOST_RUNS + ". Approve only if you know the others."));
        return result;
    }

    // parallel rm ::: a b, and what is piped in
    private Decision parallel(List<String> args, List<String> fed) {
        List<String> names = new ArrayList<>(fed);
        int k = 0;
        while (k < args.size() && args.get(k).startsWith("-")) k += Set.of("-j", "--jobs", "-P", "-a", "-I", "-d", "-N", "-n", "-S", "--colsep", "-C", "--joblog", "--results", "--delay", "--timeout").contains(args.get(k)) ? 2 : 1;
        List<String> command = new ArrayList<>();
        boolean input = false;
        for (String a : args.subList(Math.min(k, args.size()), args.size())) {
            if (a.startsWith(":::")) input = true;
            else (input ? names : command).add(a);
        }
        if (names.isEmpty() || command.isEmpty()) return null;
        // parallel 'rm {}' ::: a: one word is a command line of its own
        if (command.size() == 1 && command.get(0).indexOf(' ') > 0) command = List.of("sh", "-c", command.get(0) + (command.get(0).contains("{}") ? "" : " {}"));
        return each(command, command.stream().anyMatch(w -> w.contains("{}")) ? "{}" : null, names);
    }

    private static void printed(List<String> feeder, List<String> names) {
        String text = String.join(" ", feeder.subList(1, feeder.size()).stream().takeWhile(w -> !WriteRules.redirect(w)).toList());
        for (String w : text.replaceAll("\\\\[nt0]|%[sb]", " ").strip().split("\\s+")) if (!w.isEmpty() && !w.startsWith("-") && w.indexOf('$') < 0 && w.indexOf('`') < 0) names.add(w);
    }

    // The guardrail files that ls, find or git ls-files lists, without the credential files, which git does not track. Another
    // feeder, or an option that changes what is listed: none.
    private void listed(List<String> feeder, List<String> names) {
        Locks.Snapshot locks = Locks.current(g.root);
        BiConsumer<Path, String> add = (file, shown) -> {
            if (names.size() < MOST_RUNS && Files.isRegularFile(file) && !g.files.isSecret(shown) && guarded(g.files.relative(file.toString()), locks, false)) names.add(shown);
        };
        String program = ShellRules.baseName(feeder.get(0));
        List<String> args = feeder.subList(1, feeder.size());
        if (program.equals("find")) {
            // the action of a search that only prints is reached where -print would be
            Search s = Search.of(args);
            if (s.expression().deep() || s.expression().words.stream().anyMatch(w -> w.equals("-delete") || EXEC.contains(w) || FILE_OUT.contains(w))) return;
            List<String> words = new ArrayList<>(s.expression().words);
            boolean prints = false;
            for (int i = 0; i < words.size(); i++) {
                if (!words.get(i).equals("-print") && !words.get(i).equals("-print0")) continue;
                words.set(i, "-delete");
                prints = true;
            }
            if (!prints) {
                words.add(0, "(");
                if (words.size() == 1) words.add("-true");
                words.addAll(List.of(")", "-delete"));
            }
            Search printing = new Search(s.roots(), new Expression(words), s.follow(), s.min(), s.max());
            walk(printing, (file, shown) -> {
                if (!printing.expression().reached.isEmpty()) add.accept(file, shown);
            });
        } else if (program.equals("ls") && args.stream().noneMatch(a -> a.startsWith("-") && !a.equals("-1"))) {
            for (String a : args) {
                List<Path> hits = FileRules.isGlob(a) ? g.files.expandGlob(ShellRules.expandHome(a)) : null;
                if (hits != null) hits.forEach(h -> add.accept(h, h.toString()));
                else if (a.indexOf('$') < 0) add.accept(g.folders.standIn(ShellRules.expandHome(a)).normalize(), a);
            }
        } else if (program.equals("git") && !args.isEmpty() && args.get(0).equals("ls-files")) {
            List<String> specs = args.stream().skip(1).filter(a -> !Set.of("-z", "-c", "--cached", "--").contains(a)).toList();
            if (specs.stream().anyMatch(a -> a.startsWith("-") || a.startsWith(":") || a.indexOf('$') >= 0)) return;
            List<Pattern> globs = specs.stream().map(a -> fnmatch(a, false)).toList();
            if (globs.contains(null)) return;
            walk(Search.of(List.of(".")), (file, shown) -> {
                String rel = shown.replaceFirst("^\\./", "");
                boolean named = specs.isEmpty();
                for (int i = 0; i < specs.size() && !named; i++) named = globs.get(i).matcher(rel).matches() || rel.startsWith(specs.get(i).replaceAll("/+$", "") + "/") || specs.get(i).equals(".");
                // git keeps neither its own folder nor the state of the stories
                if (named && !g.files.relative(file.toString()).matches("\\.(git|sdlc)/.*")) add.accept(file, rel);
            });
        }
    }

    // ---- the programs of sed and awk

    private Decision sed(List<String> args) {
        List<String> scripts = new ArrayList<>(), operands = new ArrayList<>();
        boolean file = false, inPlace = false;
        for (int i = 0; i < args.size(); i++) {
            String a = args.get(i);
            inPlace |= a.matches("--i(n(-(p(l(a(ce?)?)?)?)?)?)?(=.*)?"); // GNU sed takes the start of a long option
            Matcher m = Pattern.compile("(?s)-[nErsuz]*([efl])(.*)").matcher(a);
            if (a.startsWith("--expression")) {
                if (a.contains("=")) scripts.add(a.substring(a.indexOf('=') + 1));
                else if (++i < args.size()) scripts.add(args.get(i));
            } else if (a.startsWith("--file") || m.matches() && m.group(1).equals("f")) {
                file = true; // a script the guard does not read
                if (!a.contains("=") && (a.equals("--file") || m.group(2).isEmpty())) i++;
            } else if (m.matches()) {
                String value = !m.group(2).isEmpty() ? m.group(2) : ++i < args.size() ? args.get(i) : "";
                if (m.group(1).equals("e")) scripts.add(value);
            } else if (!a.startsWith("-") || a.equals("-")) {
                operands.add(a);
            }
        }
        if (scripts.isEmpty() && !file && !operands.isEmpty()) scripts.add(operands.remove(0));
        List<String> files = new ArrayList<>(), commands = new ArrayList<>();
        Decision result = Decision.allow();
        if (!scripts.isEmpty()) SedScript.read(String.join("\n", scripts), files, commands);
        if (inPlace) files.addAll(operands);
        for (String f : files) result = result.strictest(writes(f));
        for (String c : commands) result = result.strictest(shell.check(c));
        return result;
    }

    // A sed script, read only as far as it takes to tell its commands from the text in them: the files w, W and s///w write, and
    // the commands e and s///e run. It stops at what sed itself would not take.
    private static final class SedScript {
        private final String s;
        private int i;

        private SedScript(String s) {
            this.s = s;
        }

        static void read(String script, List<String> files, List<String> commands) {
            SedScript r = new SedScript(script);
            while (r.i < script.length() && r.command(files, commands)) continue;
        }

        private void skip(String any) {
            while (i < s.length() && any.indexOf(s.charAt(i)) >= 0) i++;
        }

        private String restOfLine() {
            int eol = s.indexOf('\n', i);
            if (eol < 0) eol = s.length();
            String rest = s.substring(i, eol);
            i = eol;
            return rest.strip();
        }

        // The text up to the sign, which a \ or a [...] keeps from ending it; null with none
        private String upTo(char sign, boolean sets) {
            StringBuilder out = new StringBuilder();
            while (i < s.length()) {
                char c = s.charAt(i++);
                if (c == sign) return out.toString();
                out.append(c);
                if (c == '\\' && i < s.length()) out.append(s.charAt(i++));
                else if (c == '[' && sets) {
                    // []x], [^]x] and [[:alpha:]/]: a ] at the start and one that ends a class close nothing
                    int close = s.startsWith("^", i) ? i + 1 : i;
                    if (s.startsWith("]", close)) close++;
                    while (close < s.length() && s.charAt(close) != ']') {
                        int end = s.startsWith("[:", close) ? s.indexOf(":]", close + 2) : -1;
                        close = end < 0 ? close + 1 : end + 2;
                    }
                    if (close >= s.length()) continue;
                    out.append(s, i, close + 1);
                    i = close + 1;
                }
            }
            return null;
        }

        private boolean address() {
            char c = i < s.length() ? s.charAt(i) : 0;
            if (c == '/' || c == '\\') {
                i++;
                if (c == '\\' && i < s.length()) c = s.charAt(i++);
                if (upTo(c, true) == null) return false;
                skip("IM");
            } else {
                skip("0123456789$~+");
            }
            return true;
        }

        private boolean command(List<String> files, List<String> commands) {
            skip(" \t\n;");
            if (!address()) return false;
            skip(" \t");
            if (i < s.length() && s.charAt(i) == ',') {
                i++;
                skip(" \t");
                if (!address()) return false;
            }
            skip(" \t!");
            if (i >= s.length()) return false;
            char c = s.charAt(i++);
            switch (c) {
                case '{', '}', '=', 'd', 'D', 'g', 'G', 'h', 'H', 'n', 'N', 'p', 'P', 'x', 'z', 'F' -> {}
                case 'l', 'L', 'q', 'Q' -> skip(" \t0123456789");
                case '#', 'r', 'R', 'v' -> restOfLine();
                case ':', 'b', 't', 'T' -> {
                    while (i < s.length() && s.charAt(i) != '\n' && s.charAt(i) != ';' && s.charAt(i) != '}') i++;
                }
                case 'w', 'W' -> files.add(restOfLine());
                case 'e' -> commands.add(restOfLine());
                case 'a', 'i', 'c' -> { // the text goes on after a line that ends in a backslash
                    do {
                        if (s.startsWith("\n", i)) i++;
                    } while (restOfLine().endsWith("\\") && i < s.length());
                }
                case 's', 'y' -> {
                    if (i >= s.length()) return false;
                    char sign = s.charAt(i++);
                    if (upTo(sign, c == 's') == null) return false;
                    String to = upTo(sign, false);
                    if (to == null) return false;
                    while (c == 's' && i < s.length() && "gpiIemM0123456789w".indexOf(s.charAt(i)) >= 0) {
                        char flag = s.charAt(i++);
                        if (flag == 'e') commands.add(to);
                        if (flag == 'w') files.add(restOfLine());
                    }
                }
                default -> {
                    return false;
                }
            }
            return true;
        }
    }

    private static final Pattern AWK_VALUE = Pattern.compile("([A-Za-z_][A-Za-z0-9_]*)=(.*)", Pattern.DOTALL);

    private Decision awk(List<String> args) {
        Map<String, String> values = new HashMap<>();
        List<String> programs = new ArrayList<>(), operands = new ArrayList<>();
        boolean file = false, inPlace = false;
        for (int i = 0; i < args.size(); i++) {
            String a = args.get(i);
            boolean next = i + 1 < args.size();
            if (!operands.isEmpty() || !a.startsWith("-") || a.equals("-")) operands.add(a);
            else if (a.startsWith("-v") || a.equals("--assign")) {
                Matcher m = AWK_VALUE.matcher(a.length() > 2 && !a.startsWith("--") ? a.substring(2) : next ? args.get(++i) : "");
                if (m.matches()) values.put(m.group(1), m.group(2));
            } else if (a.equals("-e") || a.equals("--source")) {
                if (next) programs.add(args.get(++i));
            } else if (a.startsWith("--source=")) programs.add(a.substring(9));
            else if (a.equals("-i") || a.equals("--include")) inPlace |= next && args.get(++i).startsWith("inplace");
            else if (a.matches("(-i|--include=)inplace.*")) inPlace = true;
            else if (a.startsWith("-f") || a.startsWith("--file")) {
                file = true;
                if (a.equals("-f") || a.equals("--file")) i++;
            } else if (a.equals("-F") || a.equals("--field-separator")) i++;
            else if (a.equals("--") && next && !file && programs.isEmpty()) operands.add(args.get(++i));
        }
        if (programs.isEmpty() && !file && !operands.isEmpty()) programs.add(operands.remove(0));
        Decision result = Decision.allow();
        if (inPlace) for (String o : operands) if (!AWK_VALUE.matcher(o).matches()) result = result.strictest(writes(o));
        for (String p : programs) result = result.strictest(awkProgram(p, values));
        return result;
    }

    // One word of an awk program: a text (its value), or a name, a number or a sign as written
    private record Token(boolean text, String value) {}

    // print > "FILE", print | "command", system("command") and "command" | getline, where the file or the command is written out
    // (print > $1 ".csv" stays as it was). A > in brackets or outside print compares.
    private Decision awkProgram(String program, Map<String, String> values) {
        List<Token> tokens = tokens(program);
        values = assigned(tokens, values);
        Decision result = Decision.allow();
        boolean print = false;
        int depth = 0;
        for (int i = 0; i < tokens.size(); i++) {
            Token t = tokens.get(i);
            if (t.text()) {
                if (i + 2 < tokens.size() && sign(tokens, i + 1, "|") && sign(tokens, i + 2, "getline")) result = result.strictest(shell.check(t.value()));
                continue;
            }
            String v = t.value();
            if (v.equals("print") || v.equals("printf")) {
                print = true;
                depth = 0;
            } else if (Set.of(";", "\n", "{", "}").contains(v)) print = false;
            else if (v.equals("(")) depth++;
            else if (v.equals(")")) depth--;
            boolean out = print && depth == 0 && (v.equals(">") || v.equals(">>")), run = print && depth == 0 && (v.equals("|") || v.equals("|&"));
            boolean system = v.equals("system") && sign(tokens, i + 1, "(");
            if (!out && !run && !system) continue;
            String word = written(tokens, i + (system ? 2 : 1), values);
            if (word != null) result = result.strictest(out ? writes(word) : shell.check(word));
        }
        return result;
    }

    // f = "FILE": a name the program itself gives one text
    private static Map<String, String> assigned(List<Token> tokens, Map<String, String> values) {
        Map<String, String> out = new HashMap<>(values);
        Set<String> several = new HashSet<>(values.keySet());
        for (int i = 1; i + 1 < tokens.size(); i++) {
            Token name = tokens.get(i - 1), to = tokens.get(i + 1);
            if (!sign(tokens, i, "=") || name.text() || !name.value().matches("[A-Za-z_][A-Za-z0-9_]*") || sign(tokens, i + 1, "=")) continue;
            boolean alone = to.text() && (i + 2 == tokens.size() || Set.of(";", "\n", "}").contains(tokens.get(i + 2).value()));
            if (several.add(name.value()) && alone) out.put(name.value(), to.value());
            else if (!alone || !to.value().equals(out.get(name.value()))) out.remove(name.value());
        }
        return out;
    }

    private static boolean sign(List<Token> tokens, int i, String value) {
        return i < tokens.size() && !tokens.get(i).text() && tokens.get(i).value().equals(value);
    }

    // The texts from here to the end of the expression, joined as awk joins them; null where another value takes part
    private static String written(List<Token> tokens, int from, Map<String, String> values) {
        StringBuilder out = new StringBuilder();
        for (int i = from; i < tokens.size(); i++) {
            Token t = tokens.get(i);
            if (t.text()) out.append(t.value());
            else if (values.containsKey(t.value())) out.append(values.get(t.value()));
            else if (Set.of(";", "\n", "}", ")").contains(t.value())) break;
            else if (!t.value().equals("(")) return null;
        }
        return out.isEmpty() ? null : out.toString();
    }

    private static List<Token> tokens(String program) {
        List<Token> out = new ArrayList<>();
        for (int i = 0; i < program.length(); i++) {
            char c = program.charAt(i);
            Token last = out.isEmpty() ? null : out.get(out.size() - 1);
            if (c == '\\' && program.startsWith("\n", i + 1)) i++;
            else if (c == '#') {
                while (i + 1 < program.length() && program.charAt(i + 1) != '\n') i++;
            } else if (c == '"') {
                StringBuilder text = new StringBuilder();
                for (i++; i < program.length() && program.charAt(i) != '"'; i++) {
                    char x = program.charAt(i);
                    if (x == '\\' && i + 1 < program.length()) {
                        x = program.charAt(++i);
                        x = x == 'n' ? '\n' : x == 't' ? '\t' : x;
                    }
                    text.append(x);
                }
                out.add(new Token(true, text.toString()));
            } else if (c == '/' && (last == null || !last.text() && !last.value().matches("[A-Za-z0-9_.]+|\\)|\\]|\\$") || last.value().matches("print|printf|return|in"))) {
                boolean set = false;
                for (i++; i < program.length() && (set || program.charAt(i) != '/') && program.charAt(i) != '\n'; i++) {
                    char x = program.charAt(i);
                    if (x == '\\') i++;
                    else if (x == '[') set = true;
                    else if (x == ']') set = false;
                }
                out.add(new Token(false, "/"));
            } else if (Character.isLetterOrDigit(c) || c == '_') {
                int end = i;
                while (end < program.length() && (Character.isLetterOrDigit(program.charAt(end)) || program.charAt(end) == '_' || program.charAt(end) == '.')) end++;
                out.add(new Token(false, program.substring(i, end)));
                i = end - 1;
            } else if (c == '\n' || !Character.isWhitespace(c)) {
                boolean pair = program.startsWith(">>", i) || program.startsWith("|&", i) || program.startsWith("||", i) || program.startsWith(">=", i);
                out.add(new Token(false, program.substring(i, i + (pair ? 2 : 1))));
                if (pair) i++;
            }
        }
        return out;
    }
}
