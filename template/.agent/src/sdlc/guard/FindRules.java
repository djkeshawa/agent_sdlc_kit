package sdlc.guard;

import java.io.IOException;
import java.nio.file.FileVisitOption;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

import sdlc.util.SafeOut;

// find deletes, writes and runs commands on files the command line does not name: the guard walks the folders as find would and
// checks each file the action could reach. A test it does not know takes every file.
final class FindRules {
    private static final Set<String> EXEC = Set.of("-exec", "-execdir", "-ok", "-okdir");
    private static final Set<String> FILE_OUT = Set.of("-fprint", "-fprint0", "-fprintf", "-fls");
    private static final Set<String> NAME_TESTS = Set.of("-name", "-iname", "-path", "-ipath", "-wholename", "-iwholename");
    private static final Set<String> PLAIN = Set.of("-print", "-print0", "-ls", "-prune", "-depth", "-d", "-xdev", "-mount", "-noleaf", "-ignore_readdir_race",
            "-noignore_readdir_race", "-daystart", "-follow", "-nowarn", "-warn", "-true", "-a", "-and", "-empty", "-readable", "-writable", "-executable");
    private static final int LIMIT = 50_000;

    private final Guard g;
    private final ShellRules shell;
    private final WriteRules write;

    FindRules(Guard g, ShellRules shell, WriteRules write) {
        this.g = g;
        this.shell = shell;
        this.write = write;
    }

    // find with an action that deletes, writes or runs a command
    static boolean acts(List<String> args) {
        return args.stream().anyMatch(a -> a.equals("-delete") || EXEC.contains(a) || FILE_OUT.contains(a));
    }

    Decision check(ShellCommand c) {
        if (!c.name().equals("find")) return null;
        // find >/dev/null -name x -delete starts at .: a redirection's file is no folder find is given
        List<String> args = c.plainArgs();
        int k = 0;
        boolean follow = false;
        while (k < args.size() && args.get(k).matches("^-([HLP]+|D|O\\d*)$")) {
            follow |= args.get(k).contains("L");
            k += args.get(k).equals("-D") ? 2 : 1;
        }
        List<String> roots = new ArrayList<>();
        while (k < args.size() && !args.get(k).startsWith("-") && !args.get(k).equals("(") && !args.get(k).equals("!")) roots.add(args.get(k++));
        if (roots.isEmpty()) roots.add(".");
        List<String> expr = args.subList(Math.min(k, args.size()), args.size());
        if (expr.stream().noneMatch(a -> a.equals("-delete") || EXEC.contains(a) || FILE_OUT.contains(a))) return null;
        Filter filter = filter(expr);
        follow |= expr.contains("-follow");
        List<Found> found = new ArrayList<>();
        for (String root : roots) {
            if (!walk(root, filter, follow, found)) return Decision.deny("`find " + SafeOut.oneLine(root) + "` reaches more files than the guard can check. Point find at a smaller folder.");
        }
        Decision result = Decision.allow();
        for (int i = 0; i < expr.size(); i++) {
            String a = expr.get(i);
            if (FILE_OUT.contains(a) && i + 1 < expr.size()) {
                String file = expr.get(++i);
                Decision odd = g.files.oddName(file);
                if (odd != null) return odd;
                Decision d = write.path(file);
                if (d != null) return d;
                if (write.outsideTheProject(file)) {
                    result = result.strictest(Decision.ask("`find " + a + " " + SafeOut.oneLine(file) + "` writes a file outside the repository and the folders for "
                            + "temporary files, where programs keep their settings (~/.bashrc, ~/.gitconfig). Write it to build output or /tmp."));
                }
            } else if (a.equals("-delete")) {
                for (Found f : found) {
                    Decision d = write.path(f.abs);
                    if (d != null) return Decision.deny("`find -delete` reaches `" + SafeOut.oneLine(g.files.relative(f.abs)) + "`: " + d.reason());
                }
            } else if (EXEC.contains(a)) {
                int end = i + 1;
                while (end < expr.size() && !expr.get(end).equals(";") && !(expr.get(end).equals("+") && expr.get(end - 1).equals("{}"))) end++;
                List<String> command = expr.subList(i + 1, end);
                i = end;
                if (command.isEmpty()) continue;
                Decision d = exec(a, command, found);
                if (d.denied()) return d;
                result = result.strictest(d);
            }
        }
        return result;
    }

    private Decision exec(String action, List<String> command, List<Found> found) {
        boolean inFolder = action.endsWith("dir");
        Decision result = run(command, "{}", null);
        if (result.denied()) return result;
        Set<Path> folders = new java.util.HashSet<>();
        for (Found f : found) {
            Path at = Path.of(f.abs);
            // -execdir runs the command in each file's folder: what it names there is checked once per folder
            boolean newFolder = inFolder && at.getParent() != null && folders.add(at.getParent());
            if (!newFolder && write.path(f.abs) == null && !(f.folder && g.files.holdsGuardrails(g.files.relative(f.abs)))) continue;
            Decision d = inFolder ? run(command, "./" + at.getFileName(), at.getParent()) : run(command, f.shown, null);
            if (d.denied()) {
                return Decision.deny("`find " + action + "` runs `" + ShellRules.brief(String.join(" ", command)) + "` on `" + SafeOut.oneLine(g.files.relative(f.abs)) + "`: " + d.reason());
            }
            result = result.strictest(d);
        }
        return result;
    }

    private Decision run(List<String> command, String file, Path folder) {
        List<String> words = command.stream().map(w -> w.replace("{}", file)).toList();
        Path before = g.folders.cd();
        try {
            if (folder != null) g.folders.enter(folder);
            return shell.command(words);
        } finally {
            g.folders.returnTo(before);
        }
    }

    private record Found(String shown, String abs, boolean folder) {
    }

    private record Filter(List<Pattern> names, String type, int min, int max) {
    }

    // The tests the guard follows when they are all joined by "and": -name, -iname, -type f or d, -mindepth and -maxdepth. A path
    // pattern is not followed (it takes every file); any other test, an "or", a "not" or a group, and the guard takes every file.
    private static Filter filter(List<String> expr) {
        List<Pattern> names = new ArrayList<>();
        String type = null;
        int min = 0, max = Integer.MAX_VALUE;
        boolean plain = true;
        for (int i = 0; i < expr.size(); i++) {
            String a = expr.get(i);
            if (a.equals("-delete") || FILE_OUT.contains(a) || EXEC.contains(a)) break;
            String value = i + 1 < expr.size() ? expr.get(i + 1) : "";
            if (a.equals("-maxdepth") || a.equals("-mindepth")) {
                if (!value.matches("\\d{1,6}")) return new Filter(List.of(), null, 0, Integer.MAX_VALUE);
                if (a.equals("-maxdepth")) max = Integer.parseInt(value);
                else min = Integer.parseInt(value);
                i++;
            } else if (NAME_TESTS.contains(a)) {
                Pattern p = a.equals("-name") || a.equals("-iname") ? fnmatch(value, a.equals("-iname")) : null;
                if (p != null) names.add(p);
                i++;
            } else if (a.equals("-type") && value.matches("[fd]")) {
                type = value;
                i++;
            } else if (!PLAIN.contains(a)) {
                plain = false;
                if (a.startsWith("-") && i + 1 < expr.size() && !expr.get(i + 1).startsWith("-")) i++;
            }
        }
        // the depths hold for every action; a test the guard does not follow takes every file
        return plain ? new Filter(names, type, min, max) : new Filter(List.of(), null, min, max);
    }

    private boolean walk(String root, Filter filter, boolean follow, List<Found> found) {
        List<Path> starts = new ArrayList<>();
        String word = ShellRules.expandHome(root);
        if (FileRules.isGlob(word)) {
            List<Path> hits = g.files.expandGlob(word);
            if (hits == null) return false;
            starts.addAll(hits);
        } else {
            try {
                starts.add(g.folders.base().resolve(word.replace('\\', '/')).normalize());
            } catch (RuntimeException e) {
                return true;
            }
        }
        String shownRoot = word.replaceAll("(?<=.)/+$", "");
        int[] count = {0};
        for (Path start : starts) {
            if (!Files.exists(start) || !start.startsWith(g.root) && !follow) continue;
            boolean globbed = starts.size() > 1 || FileRules.isGlob(word);
            String prefix = globbed ? start.toString() : shownRoot;
            try {
                Files.walkFileTree(start, follow ? EnumSet.of(FileVisitOption.FOLLOW_LINKS) : EnumSet.noneOf(FileVisitOption.class), filter.max, new SimpleFileVisitor<>() {
                    @Override
                    public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                        if (++count[0] > LIMIT) return FileVisitResult.TERMINATE;
                        visit(dir, start, prefix, filter, true, found);
                        String rel = g.files.relative(dir.toString());
                        boolean output = !dir.equals(start) && ShellRules.BUILD_OUTPUT.matcher(rel).matches() && !g.files.holdsGuardrails(rel);
                        return output ? FileVisitResult.SKIP_SUBTREE : FileVisitResult.CONTINUE;
                    }

                    @Override
                    public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                        if (++count[0] > LIMIT) return FileVisitResult.TERMINATE;
                        visit(file, start, prefix, filter, attrs.isDirectory(), found);
                        return FileVisitResult.CONTINUE;
                    }

                    @Override
                    public FileVisitResult visitFileFailed(Path file, IOException e) {
                        return FileVisitResult.CONTINUE;
                    }
                });
            } catch (IOException | RuntimeException e) {
                return false;
            }
            if (count[0] > LIMIT) return false;
        }
        return true;
    }

    private void visit(Path p, Path start, String prefix, Filter filter, boolean folder, List<Found> found) {
        Path rel = start.relativize(p);
        int depth = rel.toString().isEmpty() ? 0 : rel.getNameCount();
        if (depth < filter.min || filter.type != null && filter.type.equals("d") != folder) return;
        String shown = depth == 0 ? prefix : (prefix.endsWith("/") ? prefix : prefix + "/") + rel.toString().replace('\\', '/');
        List<String> names = new ArrayList<>();
        Path file = p.getFileName();
        if (file != null) names.add(file.toString());
        if (depth == 0) names.add(prefix.substring(prefix.lastIndexOf('/') + 1));
        if (filter.names.stream().anyMatch(n -> names.stream().noneMatch(x -> n.matcher(x).matches()))) return;
        found.add(new Found(shown, p.toString(), folder));
    }

    // A shell pattern as find and git read it: * and ? take any character, a / too; [...] a set of plain characters. Null: a
    // pattern the guard does not follow.
    static Pattern fnmatch(String glob, boolean ignoreCase) {
        StringBuilder re = new StringBuilder();
        for (int i = 0; i < glob.length(); i++) {
            char ch = glob.charAt(i);
            if (ch == '*') {
                re.append(".*");
            } else if (ch == '?') {
                re.append('.');
            } else if (ch == '\\' && i + 1 < glob.length()) {
                re.append(Pattern.quote(String.valueOf(glob.charAt(++i))));
            } else if (ch == '[') {
                int close = glob.indexOf(']', i + 2);
                if (close < 0) return null;
                String body = glob.substring(i + 1, close);
                boolean not = body.startsWith("!") || body.startsWith("^");
                if (not) body = body.substring(1);
                if (!body.matches("[A-Za-z0-9._ ]+")) return null;
                re.append(not ? "[^" : "[").append(body).append(']');
                i = close;
            } else {
                re.append(Pattern.quote(String.valueOf(ch)));
            }
        }
        int flags = Pattern.DOTALL | (ignoreCase ? Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE : 0);
        return Pattern.compile(re.toString(), flags);
    }
}
