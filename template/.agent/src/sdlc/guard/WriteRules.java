package sdlc.guard;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import sdlc.util.Glob;
import sdlc.util.SafeOut;
import sdlc.util.ShellWords;

final class WriteRules {
    private static final Set<String> WRITERS = Set.of("rm", "rmdir", "mv", "tee", "truncate", "touch", "chmod", "ln", "unlink", "shred",
            "set-content", "add-content", "out-file", "remove-item", "move-item", "new-item", "rename-item", "clear-content",
            "del", "erase", "move", "rename", "ren", "rd", "sc", "ac", "ri", "mi", "ni");
    private static final Set<String> REMOVERS = Set.of("rm", "remove-item", "ri", "rd", "rmdir", "del");
    // cp, mv, ln and install put a file in the folder given with -t (or --target-directory), or in the last word when it is a folder
    private static final Set<String> LANDERS = Set.of("cp", "mv", "ln", "install");
    private static final Set<String> GIT_WRITES = Set.of("rm", "mv", "checkout", "restore");
    private static final Pattern BASE64 = Pattern.compile("(?im)^content-transfer-encoding:\\s*base64\\s*$");
    private static final Pattern QUOTED_PRINTABLE = Pattern.compile("(?im)^content-transfer-encoding:\\s*quoted-printable\\s*$");
    private static final int TREE_LIMIT = 50_000;

    private final Guard g;

    WriteRules(Guard g) {
        this.g = g;
    }

    Decision targets(ShellCommand c) {
        String name = c.name();
        List<String> args = c.args(), raw = c.raw();
        List<String> targets = new ArrayList<>();
        for (int i = 0; i < raw.size() - 1; i++) {
            if (raw.get(i).matches("^[0-9]*>>?$|^&>$")) targets.add(raw.get(i + 1));
        }
        if (WRITERS.contains(name)) targets.addAll(args.stream().filter(a -> !a.startsWith("-")).toList());
        if (ShellRules.COPIERS.contains(name) && !args.isEmpty()) targets.add(args.get(args.size() - 1));
        if (LANDERS.contains(name)) {
            Decision d = landing(name, args, targets);
            if (d != null) return d;
        }
        if ((name.equals("sed") || name.equals("perl")) && args.stream().anyMatch(a -> a.startsWith("-i") || a.equals("--in-place"))) {
            targets.addAll(args.stream().filter(a -> !a.startsWith("-")).toList());
        }
        if (name.equals("git")) {
            Decision d = gitPaths(args, targets);
            if (d != null) return d;
        }
        List<String> expanded = new ArrayList<>();
        for (String t : targets) {
            for (String b : ShellWords.braces(t)) {
                expanded.add(b);
                if (!FileRules.isGlob(b)) continue;
                List<Path> hits = g.files.expandGlob(b.replace("~", System.getProperty("user.home")));
                if (hits == null) return Decision.deny("`" + SafeOut.oneLine(t) + "` matches too many files to check.");
                hits.forEach(h -> expanded.add(h.toString()));
            }
        }
        for (String t : expanded) wrote(t);
        for (String t : expanded) {
            Decision odd = g.files.oddName(t);
            if (odd != null) return odd;
        }
        for (String t : expanded) {
            Decision d = path(t);
            if (d != null) return d;
        }
        if (name.equals("mkdir")) {
            for (String folder : operands(args, "m", Set.of("--mode"))) {
                Decision d = folder(folder);
                if (d != null) return d;
            }
        }
        return null;
    }

    // A file a command writes: refused when it may be a guardrail or state file, or code outside the task's scope. Null: allowed.
    Decision path(String t) {
        if (t.isBlank() || t.equals("/dev/null") || t.equalsIgnoreCase("nul")) return null;
        for (String alt : g.files.otherReadings(t)) {
            if (g.files.isProtected(alt)) return Decision.deny("`" + t + "` may name `" + alt + "`, a guardrail or state file. Only a human or the sdlc tool changes it.");
        }
        for (String rel : g.files.writeTargets(t)) {
            if (g.files.isProtected(rel)) return Decision.deny("`" + rel + "` is a guardrail or state file. Only a human or the sdlc tool changes it.");
            if (rel.startsWith("..") || !Glob.any(g.cfg.list("paths.code"), rel) || Glob.any(g.cfg.list("paths.agentWritable"), rel)) continue;
            Decision scope = g.files.scope(rel);
            if (scope.denied()) return scope;
        }
        return null;
    }

    // A folder mkdir makes: only a guardrail place refuses it, as a folder holds no code yet.
    private Decision folder(String t) {
        Decision odd = g.files.oddName(t);
        if (odd != null) return odd;
        List<String> names = new ArrayList<>(g.files.otherReadings(t));
        names.addAll(g.files.writeTargets(t));
        for (String rel : names) {
            if (g.files.isProtected(rel)) return Decision.deny("`" + SafeOut.oneLine(rel) + "` is a guardrail or state folder. Only a human or the sdlc tool makes folders there.");
        }
        return null;
    }

    private void wrote(String t) {
        try {
            if (!t.isBlank()) g.folders.wrote(g.folders.base().resolve(ShellRules.expandHome(t).replace('\\', '/')).normalize());
        } catch (RuntimeException e) {
        }
    }

    // The words that are no option nor an option's value: shortValued holds the one-letter options with a value (-m 644 or -m644).
    static List<String> operands(List<String> args, String shortValued, Set<String> longValued) {
        List<String> out = new ArrayList<>();
        boolean ended = false;
        for (int k = 0; k < args.size(); k++) {
            String a = args.get(k);
            if (ended || !a.startsWith("-") || a.equals("-")) {
                out.add(a);
            } else if (a.equals("--")) {
                ended = true;
            } else if (a.startsWith("--")) {
                if (!a.contains("=") && longValued.contains(a)) k++;
            } else {
                for (int p = 1; p < a.length(); p++) {
                    if (shortValued.indexOf(a.charAt(p)) < 0) continue;
                    if (p + 1 == a.length()) k++;
                    break;
                }
            }
        }
        return out;
    }

    // Where cp, mv, ln and install put each file: in the -t folder, in the last word when it is a folder (or ends in /, or more
    // than one file goes), else at the last word. A folder copied with -r, or moved, puts each file below it there too. With -b,
    // --backup or -S, a file that is replaced is kept under its name and a suffix (~, the -S word, SIMPLE_BACKUP_SUFFIX, .~1~).
    private Decision landing(String name, List<String> args, List<String> targets) {
        String dir = null, suffix = null;
        boolean noDir = false, tree = name.equals("mv"), makeDirs = false, ended = false, backup = false;
        String valued = name.equals("install") ? "mogS" : "S";
        List<String> ops = new ArrayList<>();
        for (int k = 0; k < args.size(); k++) {
            String a = args.get(k);
            if (ended || !a.startsWith("-") || a.equals("-")) {
                ops.add(a);
                continue;
            }
            if (a.equals("--")) {
                ended = true;
                continue;
            }
            if (a.startsWith("--")) {
                String flag = a.contains("=") ? a.substring(0, a.indexOf('=')) : a;
                String value = a.contains("=") ? a.substring(a.indexOf('=') + 1) : null;
                if (flag.length() > 3 && "--target-directory".startsWith(flag)) dir = value != null ? value : k + 1 < args.size() ? args.get(++k) : "";
                else if (flag.length() > 5 && "--no-target-directory".startsWith(flag)) noDir = true;
                else if (flag.length() > 4 && ("--recursive".startsWith(flag) || "--archive".startsWith(flag))) tree |= name.equals("cp");
                else if (flag.equals("--directory")) makeDirs = name.equals("install");
                else if (GitRules.abbrev(flag, "--backup", 3)) backup = value == null || !value.equals("none") && !value.equals("off");
                else if (GitRules.abbrev(flag, "--suffix", 4)) {
                    suffix = value != null ? value : k + 1 < args.size() ? args.get(++k) : "";
                    backup = true;
                } else if (value == null && Set.of("--mode", "--owner", "--group", "--strip-program").contains(flag)) k++;
                continue;
            }
            for (int p = 1; p < a.length(); p++) {
                char o = a.charAt(p);
                if (o == 't') {
                    dir = p + 1 < a.length() ? a.substring(p + 1) : k + 1 < args.size() ? args.get(++k) : "";
                    break;
                }
                if (o == 'T') noDir = true;
                if ("rRa".indexOf(o) >= 0) tree |= name.equals("cp");
                if (o == 'd') makeDirs |= name.equals("install");
                if (o == 'b') backup = true;
                if (valued.indexOf(o) >= 0) {
                    String value = p + 1 < a.length() ? a.substring(p + 1) : k + 1 < args.size() ? args.get(++k) : "";
                    if (o == 'S') {
                        suffix = value;
                        backup = true;
                    }
                    break;
                }
            }
        }
        if (makeDirs) {
            targets.addAll(ops);
            return null;
        }
        if (dir == null && ops.size() < 2) return null;
        String dest = dir != null ? dir : ops.get(ops.size() - 1);
        List<String> sources = dir != null ? ops : ops.subList(0, ops.size() - 1);
        int first = targets.size();
        Decision d = landing(name, dest, dir != null, noDir, tree, sources, targets);
        if (d != null || !backup) return d;
        for (String t : new ArrayList<>(targets.subList(first, targets.size()))) {
            targets.add(t + ".~1~");
            if (suffix != null) {
                targets.add(t + suffix);
            } else if (!isFolder(t) && nearGuardrail(t)) {
                return Decision.deny("`" + name + " -b` keeps the replaced `" + SafeOut.oneLine(t) + "` under a suffix the guard cannot see (SIMPLE_BACKUP_SUFFIX), "
                        + "and a guardrail file's name starts with it. Give the suffix with -S, or copy without -b.");
            }
        }
        return null;
    }

    private Decision landing(String name, String dest, boolean dir, boolean noDir, boolean tree, List<String> sources, List<String> targets) {
        targets.add(dest);
        List<String> files = new ArrayList<>();
        for (String s : sources) {
            for (String b : ShellWords.braces(s)) {
                if (!FileRules.isGlob(b)) {
                    files.add(b);
                    continue;
                }
                List<Path> hits = g.files.expandGlob(b.replace("~", System.getProperty("user.home")));
                if (hits == null) return Decision.deny("`" + SafeOut.oneLine(s) + "` matches too many files to check.");
                hits.forEach(h -> files.add(h.toString()));
            }
        }
        boolean into = dir || !noDir && (files.size() > 1 || dest.endsWith("/") || isFolder(dest));
        for (String s : files) {
            String land = into ? dest.replaceAll("/+$", "") + "/" + baseName(s) : dest;
            targets.add(land);
            if (!tree) continue;
            Decision d = tree(name, s, land, targets);
            if (d != null) return d;
        }
        return null;
    }

    // A name that a guardrail file's name, or a guardrail folder's, starts with: a suffix added to it may name that file.
    private boolean nearGuardrail(String t) {
        List<String> names = new ArrayList<>(g.files.writeTargets(t));
        names.addAll(g.files.otherReadings(t));
        for (String rel : names) {
            if (rel.startsWith("..")) continue;
            for (String glob : g.cfg.list("paths.protected")) {
                String p = Glob.normalize(glob);
                int wild = p.length();
                for (char ch : new char[] {'*', '?', '[', '{'}) if (p.indexOf(ch) >= 0) wild = Math.min(wild, p.indexOf(ch));
                if (wild == 0 || p.substring(0, wild).startsWith(rel)) return true;
            }
        }
        return false;
    }

    // The files below a folder that is copied or moved, where they land; a folder the guard cannot list yet (made earlier in the
    // same line) may not land where guardrail files live.
    private Decision tree(String name, String source, String land, List<String> targets) {
        Path from;
        try {
            from = g.folders.base().resolve(ShellRules.expandHome(source).replace('\\', '/')).normalize();
        } catch (RuntimeException e) {
            return null;
        }
        String landing = g.files.relative(land);
        if (landing.startsWith("..") || ShellRules.BUILD_OUTPUT.matcher(landing).matches() && !g.files.holdsGuardrails(landing)) return null;
        for (Path w : g.folders.written()) {
            if (w.startsWith(from) && !w.equals(from)) targets.add(land + "/" + from.relativize(w).toString().replace('\\', '/'));
        }
        if (!Files.exists(from)) {
            return !g.files.isProtected(landing) && g.files.holdsGuardrails(landing)
                    ? Decision.deny("`" + name + "` puts `" + SafeOut.oneLine(source) + "`, which the guard cannot list yet, into `" + SafeOut.oneLine(land)
                            + "`, which holds guardrail files. Copy the files by name.") : null;
        }
        if (!Files.isDirectory(from)) return null;
        try (Stream<Path> s = Files.walk(from)) {
            List<Path> below = s.limit(TREE_LIMIT + 1L).toList();
            if (below.size() > TREE_LIMIT) return Decision.deny("`" + SafeOut.oneLine(source) + "` holds more files than the guard can check. Copy smaller folders.");
            for (Path p : below) if (!p.equals(from)) targets.add(land + "/" + from.relativize(p).toString().replace('\\', '/'));
        } catch (IOException | RuntimeException e) {
            return Decision.deny("the guard cannot list `" + SafeOut.oneLine(source) + "`, so it cannot tell where its files land. Copy the files by name.");
        }
        return null;
    }

    private boolean isFolder(String word) {
        try {
            return Files.isDirectory(g.folders.base().resolve(ShellRules.expandHome(word).replace('\\', '/')));
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static String baseName(String path) {
        String p = path.replace('\\', '/').replaceAll("/+$", "");
        return p.isEmpty() ? "" : p.substring(p.lastIndexOf('/') + 1);
    }

    // The paths git rm, mv, checkout and restore change: the words after the subcommand (and after git's own options). Pathspec
    // magic is read (:/x and :(top)x name x from the root), a pattern is matched as git matches it (* takes a / too), and a folder
    // that holds guardrail files is refused whole, as it is when another commit's files are taken out into one.
    private Decision gitPaths(List<String> args, List<String> targets) {
        int at = GitRules.subcommand(args);
        if (at >= args.size() || !GIT_WRITES.contains(args.get(at))) return null;
        String sub = args.get(at);
        List<String> rest = args.subList(at + 1, args.size());
        List<String> paths = new ArrayList<>();
        boolean source = false, ended = false;
        int beforeDashes = 0;
        for (int k = 0; k < rest.size(); k++) {
            String a = rest.get(k);
            if (!ended && a.equals("--")) {
                ended = true;
                source |= sub.equals("checkout") && beforeDashes > 0;
                continue;
            }
            if (!ended && a.startsWith("-")) {
                if (GitRules.longOption(a, "--pathspec-from-file")) {
                    return Decision.deny("`git " + sub + " --pathspec-from-file` takes the names from a file the guard does not read. Name the files in the command.");
                }
                if (sub.equals("restore") && (a.startsWith("-s") || GitRules.longOption(a, "--source"))) {
                    source = true;
                    if (a.equals("-s") || !a.startsWith("-s") && !a.contains("=")) k++;
                } else if (sub.equals("checkout") && Set.of("-b", "-B", "--orphan").contains(a)) {
                    k++;
                }
                continue;
            }
            if (!ended) beforeDashes++;
            paths.add(a);
        }
        source |= sub.equals("checkout") && !ended && paths.size() > 1;
        paths.stream().filter(p -> !p.startsWith(":")).forEach(targets::add);
        // git takes pathspecs that only leave files out as the whole folder less those files
        if (!paths.isEmpty() && paths.stream().allMatch(p -> p.startsWith(":") && magic(p) == null)) {
            return Decision.deny("`git " + sub + " " + SafeOut.oneLine(String.join(" ", paths)) + "` only leaves files out, so git takes every other file, guardrail files too. Name the files you mean.");
        }
        for (String p : paths) {
            String path = p;
            if (p.startsWith(":")) {
                path = magic(p);
                if (path == null) continue;
                if (path.isEmpty() && !p.matches("^:[/!^]*:?$")) {
                    return Decision.deny("`git " + sub + " " + SafeOut.oneLine(p) + "` uses pathspec magic the guard does not follow. Name the files plainly.");
                }
                targets.add(path);
            }
            if (FileRules.isGlob(path)) {
                List<String> hits = gitGlob(path);
                if (hits == null) return Decision.deny("`" + SafeOut.oneLine(p) + "` matches too many files to check. Name the files.");
                targets.addAll(hits);
            }
            if ((sub.equals("rm") || sub.equals("mv") || source) && isFolder(path)) {
                if (g.files.holdsGuardrails(g.files.relative(path))) {
                    return Decision.deny("`git " + sub + "` of the folder `" + SafeOut.oneLine(p) + "` takes the guardrail files below it too. Name the files you mean.");
                }
                Decision d = tree("git " + sub, path, path, targets);
                if (d != null) return d;
            }
        }
        if (sub.equals("mv") && paths.size() >= 2) {
            List<String> moved = new ArrayList<>(List.of("--"));
            moved.addAll(paths);
            return landing("mv", moved, targets);
        }
        return null;
    }

    // A pathspec with magic, as the path it names: :/x and :(top)x from the root; null for :!x and :^x, which leave x out; "" for
    // magic the guard does not follow (glob, icase, attr).
    private String magic(String spec) {
        String path;
        boolean top = false;
        if (spec.startsWith(":(")) {
            int close = spec.indexOf(')');
            if (close < 0) return "";
            List<String> words = new ArrayList<>();
            for (String m : spec.substring(2, close).split(",")) words.add(m.strip().toLowerCase(Locale.ROOT));
            if (words.contains("exclude")) return null;
            for (String word : words) {
                if (word.equals("top")) top = true;
                else if (!word.equals("literal")) return "";
            }
            path = spec.substring(close + 1);
        } else {
            int k = 1;
            while (k < spec.length() && "/!^".indexOf(spec.charAt(k)) >= 0) {
                if (spec.charAt(k) != '/') return null;
                top = true;
                k++;
            }
            if (k < spec.length() && spec.charAt(k) == ':') k++;
            path = spec.substring(k);
        }
        if (!top) return path;
        String rooted = g.root.resolve(path).normalize().toString();
        return rooted.isEmpty() ? "." : rooted;
    }

    // The files a git pathspec pattern takes: as git matches it, from the folder git runs in, a * takes a / too, and a folder
    // the pattern takes brings every file below it. Null: too many to check.
    private List<String> gitGlob(String pattern) {
        String glob = pattern.replace('\\', '/');
        int wild = glob.length();
        for (char ch : new char[] {'*', '?', '['}) if (glob.indexOf(ch) >= 0) wild = Math.min(wild, glob.indexOf(ch));
        int cut = glob.lastIndexOf('/', wild);
        Path from;
        try {
            from = g.folders.base().resolve(cut < 0 ? "" : glob.substring(0, cut + 1)).normalize();
        } catch (RuntimeException e) {
            return null;
        }
        if (!from.startsWith(g.root) || !Files.isDirectory(from)) return List.of();
        Pattern match = FindRules.fnmatch(glob.substring(cut + 1), false);
        if (match == null) match = Pattern.compile(".*", Pattern.DOTALL);
        List<String> out = new ArrayList<>();
        try (Stream<Path> s = Files.walk(from)) {
            List<Path> all = s.limit(TREE_LIMIT + 1L).toList();
            if (all.size() > TREE_LIMIT) return null;
            for (Path p : all) {
                String rel = from.relativize(p).toString().replace('\\', '/');
                if (rel.isEmpty() || g.root.relativize(p).toString().replace('\\', '/').matches("^\\.git(/.*)?$")) continue;
                for (String part = rel; part != null; part = part.contains("/") ? part.substring(0, part.lastIndexOf('/')) : null) {
                    if (match.matcher(part).matches()) {
                        out.add(p.toString());
                        break;
                    }
                }
            }
        } catch (IOException | RuntimeException e) {
            return null;
        }
        return out;
    }

    Decision patchOrArchive(ShellCommand c) {
        String name = c.name();
        List<String> args = c.args();
        String first = c.firstArg();
        if (name.equals("git")) {
            int at = GitRules.subcommand(args);
            String sub = at < args.size() ? args.get(at) : "";
            return sub.equals("apply") || sub.equals("am") ? patch("git " + sub, args.subList(at + 1, args.size())) : null;
        }
        if (name.equals("patch")) return patch(name, args);
        boolean extract = switch (name) {
            case "tar", "bsdtar" -> first.matches("^-?[a-zA-Z]*x[a-zA-Z]*$") || args.stream().anyMatch(a -> a.equals("--extract") || a.equals("--get") || a.matches("^-[a-zA-Z]*x[a-zA-Z]*$"));
            case "unzip" -> args.stream().noneMatch(a -> a.matches("^-[a-zA-Z]*[lptvzZ][a-zA-Z]*$"));
            case "7z", "7za" -> first.equals("x") || first.equals("e");
            case "jar" -> first.matches("^-?[a-zA-Z]*x[a-zA-Z]*$") || args.contains("--extract");
            case "cpio" -> args.stream().anyMatch(a -> a.equals("--extract") || a.matches("^-[a-zA-Z]*i[a-zA-Z]*$"));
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
        Decision odd = g.files.oddName(ShellRules.expandHome(dest));
        if (odd != null) return odd;
        String rel = g.files.relative(ShellRules.expandHome(dest));
        if (rel.startsWith("..") || ShellRules.BUILD_OUTPUT.matcher(rel).matches() || Glob.any(g.cfg.list("paths.agentWritable"), rel + "/x")) return null;
        return Decision.ask("`" + name + "` unpacks files the guard cannot list into `" + SafeOut.oneLine(dest) + "`. Approve only if nothing lands outside the task scope or on a guardrail file.");
    }

    // GNU patch: [options] [originalfile [patchfile]], the patch on its input unless -i names it; -p strips parts of each name, and
    // without -p it takes the last part alone; -d changes folder; -o and -r write files of their own; -B, -Y and -z name backups.
    // git apply and git am: the patch files, -p, --directory. A patch the guard cannot read, or one an earlier command of the same
    // line writes, is not taken as the one that runs.
    private static final String PATCH_VALUED = "BdDFgioprVxYz";

    private Decision patch(String what, List<String> rest) {
        boolean git = what.startsWith("git ");
        if (rest.stream().anyMatch(a -> Set.of("--check", "--stat", "--numstat", "--summary", "--dry-run").contains(a))) return null;
        Integer strip = null;
        String dir = "", backup = null, baseBackup = null, suffix = null;
        List<String> inputs = new ArrayList<>(), outputs = new ArrayList<>(), positional = new ArrayList<>();
        boolean ended = false, unknownStrip = false;
        for (int k = 0; k < rest.size(); k++) {
            String a = rest.get(k);
            if (ended || !a.startsWith("-") || a.equals("-")) {
                positional.add(a);
                continue;
            }
            if (a.equals("--")) {
                ended = true;
                continue;
            }
            if (a.startsWith("--")) {
                String flag = a.contains("=") ? a.substring(0, a.indexOf('=')) : a;
                String value = a.contains("=") ? a.substring(a.indexOf('=') + 1) : null;
                boolean takes = GitRules.abbrev(flag, "--directory", 5) || GitRules.abbrev(flag, "--strip", 4)
                        || !git && (GitRules.abbrev(flag, "--input", 4) || GitRules.abbrev(flag, "--output", 4) || GitRules.abbrev(flag, "--reject-file", 4)
                                || GitRules.abbrev(flag, "--prefix", 4) || GitRules.abbrev(flag, "--basename-prefix", 4) || GitRules.abbrev(flag, "--suffix", 4))
                        || git && GitRules.abbrev(flag, "--build-fake-ancestor", 4);
                if (!takes) {
                    if (value == null && (git ? Set.of("--include", "--exclude", "--whitespace", "--patch-format", "--resolvemsg", "--quoted-cr")
                            : Set.of("--ifdef", "--fuzz", "--get", "--version-control", "--debug", "--quoting-style", "--reject-format", "--read-only")).contains(flag)) k++;
                    continue;
                }
                if (value == null) value = k + 1 < rest.size() ? rest.get(++k) : "";
                if (GitRules.abbrev(flag, "--directory", 5)) dir = value;
                else if (GitRules.abbrev(flag, "--strip", 4)) {
                    strip = value.matches("\\d{1,4}") ? Integer.valueOf(value) : null;
                    unknownStrip |= strip == null;
                } else if (GitRules.abbrev(flag, "--input", 4)) inputs.add(value);
                else if (GitRules.abbrev(flag, "--basename-prefix", 4)) baseBackup = value;
                else if (GitRules.abbrev(flag, "--prefix", 4)) backup = value;
                else if (GitRules.abbrev(flag, "--suffix", 4)) suffix = value;
                else outputs.add(value);
                continue;
            }
            String valued = git ? "pC" : PATCH_VALUED;
            for (int p = 1; p < a.length(); p++) {
                char o = a.charAt(p);
                if (valued.indexOf(o) < 0) continue;
                String value = p + 1 < a.length() ? a.substring(p + 1) : k + 1 < rest.size() ? rest.get(++k) : "";
                switch (o) {
                    case 'p' -> {
                        strip = value.matches("\\d{1,4}") ? Integer.valueOf(value) : null;
                        unknownStrip |= strip == null;
                    }
                    case 'd' -> dir = value;
                    case 'i' -> inputs.add(value);
                    case 'o', 'r' -> outputs.add(value);
                    case 'B' -> backup = value;
                    case 'Y' -> baseBackup = value;
                    case 'z' -> suffix = value;
                    default -> {
                    }
                }
                break;
            }
        }
        if (unknownStrip) return Decision.deny("`" + what + "` strips a number of folders from the names that the guard cannot read. Give -p a plain number.");
        List<String> files = new ArrayList<>(inputs);
        files.addAll(positional);
        if (!git) outputs.addAll(positional);
        int s = strip != null ? strip : git ? 1 : -1;
        Set<String> names = new LinkedHashSet<>();
        boolean unread = files.isEmpty() || files.contains("-");
        for (String f : files) {
            if (f.equals("-")) continue;
            Path p;
            try {
                p = g.folders.base().resolve(ShellRules.expandHome(f).replace('\\', '/')).normalize();
            } catch (RuntimeException e) {
                unread = true;
                continue;
            }
            if (g.folders.written().contains(p)) {
                return Decision.deny("`" + SafeOut.oneLine(f) + "` is written by an earlier command of this line, so the guard cannot read the patch that `" + what
                        + "` applies. Write the patch first, then apply it in a command of its own.");
            }
            String text;
            try {
                if (!Files.isRegularFile(p) || Files.size(p) >= 5_000_000) {
                    unread = true;
                    continue;
                }
                text = Files.readString(p);
            } catch (IOException | RuntimeException e) {
                unread = true;
                continue;
            }
            List<String> readings = new ArrayList<>(List.of(text));
            if (what.equals("git am")) {
                if (BASE64.matcher(text).find()) unread = true;
                if (QUOTED_PRINTABLE.matcher(text).find()) readings.add(quotedPrintable(text));
            }
            for (String r : readings) {
                names.addAll(FileRules.diffTargets(r, s));
                names.addAll(FileRules.headerTargets(r, s));
            }
        }
        if (!git && strip == null) new ArrayList<>(names).forEach(n -> names.add(baseName(n)));
        String prefix = dir.isEmpty() ? "" : dir.replaceAll("/+$", "") + "/";
        List<String> changed = new ArrayList<>();
        for (String n : names) {
            if (n.isEmpty()) continue;
            String t = prefix + n;
            changed.add(t);
            if (backup != null) changed.add(backup + t);
            if (baseBackup != null) changed.add(t.contains("/") ? t.substring(0, t.lastIndexOf('/') + 1) + baseBackup + baseName(t) : baseBackup + t);
            if (suffix != null) changed.add(t + suffix);
        }
        for (String o : outputs) {
            if (o.equals("-")) continue;
            Decision odd = g.files.oddName(o);
            if (odd != null) return odd;
            Decision d = path(o);
            if (d != null) return d;
        }
        if (changed.isEmpty() && !unread) unread = true;
        Decision d = changed.isEmpty() ? Decision.allow() : g.files.checkEdit(changed);
        if (d.denied() || !unread) return d;
        return Decision.ask("`" + what + "` applies a patch the guard cannot read. Approve only if every file it changes is inside the task scope.");
    }

    // A mail's text as git am reads it when it is sent quoted-printable: =2E is a dot, and = at a line's end joins the next line.
    private static String quotedPrintable(String text) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '=' && text.startsWith("\r\n", i + 1)) {
                i += 2;
            } else if (c == '=' && i + 1 < text.length() && text.charAt(i + 1) == '\n') {
                i++;
            } else if (c == '=' && i + 2 < text.length() && hex(text.charAt(i + 1)) >= 0 && hex(text.charAt(i + 2)) >= 0) {
                out.write(hex(text.charAt(i + 1)) << 4 | hex(text.charAt(i + 2)));
                i += 2;
            } else {
                out.writeBytes(String.valueOf(c).getBytes(StandardCharsets.UTF_8));
            }
        }
        return out.toString(StandardCharsets.UTF_8);
    }

    private static int hex(char c) {
        return c >= '0' && c <= '9' ? c - '0' : c >= 'a' && c <= 'f' ? c - 'a' + 10 : c >= 'A' && c <= 'F' ? c - 'A' + 10 : -1;
    }

    Decision remove(ShellCommand c) {
        if (!REMOVERS.contains(c.name())) return null;
        List<String> args = c.args();
        boolean recursive = args.stream().anyMatch(a -> a.matches("^-[a-zA-Z]*[rR][a-zA-Z]*$") || a.equalsIgnoreCase("--recursive") || a.equalsIgnoreCase("-recurse") || a.equalsIgnoreCase("/s"));
        for (String a : args) {
            if (a.startsWith("-") || a.equalsIgnoreCase("/s") || a.equalsIgnoreCase("/q")) continue;
            String rel = g.files.relative(a.replace("~", System.getProperty("user.home")));
            if (a.equals("/") || a.equals("~") || a.equals("*") || a.equals(".") || a.equals("..") || a.startsWith("$HOME") || rel.startsWith("..") || rel.isEmpty() || rel.equals(".git") || rel.startsWith(".git/")) {
                return Decision.deny("refusing to delete `" + SafeOut.oneLine(a) + "` (outside the project, the whole project, or .git).");
            }
        }
        if (!recursive) return Decision.allow();
        boolean buildOutput = args.stream().filter(a -> !a.startsWith("-")).allMatch(a -> ShellRules.BUILD_OUTPUT.matcher(g.files.relative(a)).matches());
        return buildOutput ? Decision.allow() : Decision.ask("recursive delete of " + SafeOut.oneLine(String.join(" ", args)));
    }
}
