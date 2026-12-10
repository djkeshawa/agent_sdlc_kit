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
import java.util.Map;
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
    // The programs whose every write the rules here read (what they remove, move, link or touch), which the name rule leaves to them
    static final Set<String> PRECISE = Set.of("rm", "rmdir", "mv", "ln", "install", "unlink", "touch", "tee", "truncate", "mkdir");
    private static final Set<String> GIT_WRITES = Set.of("rm", "mv", "checkout", "restore");
    private static final Pattern BASE64 = Pattern.compile("(?im)^content-transfer-encoding:\\s*base64\\s*$");
    private static final Pattern QUOTED_PRINTABLE = Pattern.compile("(?im)^content-transfer-encoding:\\s*quoted-printable\\s*$");
    private static final int TREE_LIMIT = 50_000;

    private final Guard g;

    WriteRules(Guard g) {
        this.g = g;
    }

    Decision targets(ShellCommand c) {
        return targets(c, new ArrayList<>());
    }

    // What a command needs a person for beside the rules: a name the shell fills in at run time, a git option or pathspec the
    // guard cannot read for sure, a sed or awk program that writes files or runs commands. A refusal found on the way stands.
    Decision questions(ShellCommand c) {
        List<Decision> asks = new ArrayList<>();
        Decision d = targets(c, asks);
        if (d != null && d.denied()) return d;
        for (Decision a : asks) d = d == null ? a : d.strictest(a);
        return d;
    }

    private Decision targets(ShellCommand c, List<Decision> asks) {
        String name = c.name();
        List<String> args = c.args(), raw = c.raw();
        List<String> targets = new ArrayList<>();
        Map<String, String> redirected = new java.util.HashMap<>();
        for (int i = 0; i < raw.size() - 1; i++) {
            if (!raw.get(i).matches("^[0-9]*>>?$|^&>$")) continue;
            targets.add(raw.get(i + 1));
            redirected.putIfAbsent(raw.get(i + 1), raw.get(i));
        }
        if (WRITERS.contains(name)) targets.addAll(args.stream().filter(a -> !a.startsWith("-")).toList());
        // landing reads where cp writes (the -t folder, else its last name); with -t its last name is a source
        if (ShellRules.COPIERS.contains(name) && !LANDERS.contains(name) && !args.isEmpty()) targets.add(args.get(args.size() - 1));
        if (LANDERS.contains(name)) {
            Decision d = landing(name, args, targets);
            if (d != null) return d;
        }
        if (name.equals("sed")) sed(args, targets, asks);
        if (name.equals("perl")) perlInPlace(args, targets);
        if (AWKS.contains(name)) awk(args, targets, asks);
        if (name.equals("find") && FindRules.acts(args)) {
            args.stream().filter(ShellRules::filledIn).findFirst().ifPresent(a -> asks.add(filledIn("find", a)));
        }
        if (name.equals("git")) {
            gitWrites(args, targets, asks);
            Decision d = gitPaths(args, targets, asks);
            if (d != null) return d;
        }
        Decision other = otherWriters(name, args, c.plainArgs(), targets, asks);
        if (other != null) return other;
        outputs(name, args, targets, asks);
        // a name found on disk may hold a $; only a word of the command can be filled in by the shell
        boolean fills = Stream.concat(args.stream(), raw.stream()).anyMatch(ShellRules::filledIn);
        for (String t : targets) {
            if (!fills || !ShellRules.filledIn(t)) continue;
            asks.add(redirected.containsKey(t) ? filledIn("the redirection `" + redirected.get(t) + " " + SafeOut.oneLine(t) + "`", t) : filledIn("`" + name + "`", t));
            String bare = ShellRules.withoutExpansions(t);
            Decision d = bare.isBlank() || bare.equals(t) ? null : path(bare);
            if (d != null) return Decision.deny("`" + SafeOut.oneLine(t) + "` is `" + SafeOut.oneLine(bare) + "` when what the shell fills in is empty: " + d.reason());
        }
        List<String> expanded = new ArrayList<>();
        for (String t : targets) {
            for (String b : ShellWords.braces(t)) {
                expanded.add(b);
                if (!FileRules.isGlob(b)) continue;
                List<Path> hits = g.files.expandGlob(ShellRules.expandHome(b));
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
        for (String t : expanded) {
            if (!outsideTheProject(t)) continue;
            asks.add(Decision.ask("`" + SafeOut.oneLine(t) + "` is outside the repository and the folders for temporary files, where programs keep their settings "
                    + "(~/.gitconfig, ~/.config, ~/.bashrc, ~/.lesskey), some of which make them run commands the guard never sees. Approve only if you know what it changes."));
            break;
        }
        for (String t : expanded) {
            if (!linked(t)) continue;
            asks.add(Decision.ask("`" + SafeOut.oneLine(t) + "` has more than one name (a hard link), so a write to it changes the file under its other names too, "
                    + "which may be a guardrail file. Approve only if you know what it links to."));
            break;
        }
        if (name.equals("mkdir")) {
            for (String folder : operands(args, "m", Set.of("--mode"))) {
                Decision d = folder(folder);
                if (d != null) return d;
            }
        }
        return null;
    }

    // A path outside the repository and outside the folders for temporary files (and /dev/null and the like).
    // A build output folder (target/, build/, dist/) the agent fills freely: not one inside code outside the task's scope, whose
    // files are code like any other there (src/main/java/demo/other/build/X.java).
    boolean freeOutput(String rel) {
        if (!ShellRules.BUILD_OUTPUT.matcher(rel).matches()) return false;
        String inner = rel.replaceAll("/+$", "") + "/x";
        return !Glob.any(g.cfg.list("paths.code"), inner) || Glob.any(g.cfg.list("paths.agentWritable"), inner) || !g.files.scope(inner).denied();
    }

    boolean outsideTheProject(String t) {
        if (t.isBlank() || ShellRules.filledIn(t)) return false;
        try {
            String home = ShellRules.expandHome(t).replace('\\', '/');
            Path p = Path.of(home);
            Path abs = (p.isAbsolute() ? p : g.folders.base().resolve(p)).normalize();
            if (abs.startsWith(g.root) || g.files.writeTargets(home).stream().noneMatch(r -> r.startsWith(".."))) return false;
            String s = abs.toString().replace('\\', '/');
            if (Set.of("/dev/null", "/dev/stdout", "/dev/stderr", "/dev/tty", "/dev/zero").contains(s) || s.startsWith("/dev/fd/") || s.startsWith("/proc/self/fd/")) return false;
            // the home folder holds the settings files, even where it lies in a folder for temporary files
            Path homeDir = Path.of(ShellRules.expandHome("~").replace('\\', '/')).normalize();
            if (abs.startsWith(homeDir) && !homeDir.equals(abs.getRoot())) return true;
            List<String> temps = new ArrayList<>(List.of("/tmp", "/var/tmp", "/dev/shm", "/private/tmp", "/private/var/tmp"));
            for (String v : new String[] {sdlc.core.Trusted.env.apply("TMPDIR"), sdlc.core.Trusted.env.apply("TMP"), sdlc.core.Trusted.env.apply("TEMP"),
                    System.getProperty("java.io.tmpdir")}) {
                if (v != null && !v.isBlank()) temps.add(v.replace('\\', '/').replaceAll("/+$", ""));
            }
            for (String tmp : temps) if (!tmp.isEmpty() && abs.startsWith(Path.of(tmp))) return false;
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static Decision filledIn(String what, String word) {
        return Decision.ask(what + " writes, deletes or walks `" + SafeOut.oneLine(word) + "`, a name the shell fills in when it runs (a variable, $(...), `...`), "
                + "which the guard cannot see. Approve only if it cannot name a guardrail file or code outside the task.");
    }

    private boolean linked(String t) {
        try {
            Path p = g.folders.base().resolve(ShellRules.expandHome(t).replace('\\', '/'));
            if (!Files.isRegularFile(p, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return false;
            return Files.getAttribute(p, "unix:nlink", java.nio.file.LinkOption.NOFOLLOW_LINKS) instanceof Integer n && n > 1;
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    // Commands that write a file named by an option or a place among their words: sort -o, uniq IN OUT, xxd IN OUT, gzip and its
    // kin (X.gz to X, and X to X.gz), an editor's files, the pieces of csplit and split. An editor run with commands, split with a
    // filter or a name format the guard does not follow needs a person.
    private static final Set<String> FORMATTERS = Set.of("prettier", "black", "isort", "gofmt", "goimports", "ruff", "clang-format", "eslint", "stylelint", "rustfmt",
            "autopep8", "yapf", "shfmt", "ktlint", "google-java-format", "standard", "dprint", "biome");
    private static final Set<String> PACKERS = Set.of("gzip", "gunzip", "bzip2", "bunzip2", "xz", "unxz", "lzma", "unlzma", "zstd", "unzstd", "lz4", "unlz4",
            "compress", "uncompress", "lzip", "pigz", "unpigz");
    private static final Set<String> EDITORS = Set.of("ed", "red", "ex", "vi", "vim", "nvim", "view", "vimdiff", "nano", "emacs", "pico", "joe", "mcedit");

    private Decision otherWriters(String name, List<String> args, List<String> plain, List<String> targets, List<Decision> asks) {
        Decision gone = packedAway(name, args, targets, asks);
        if (gone != null) return gone;
        // link A B, fallocate (makes or resizes its files), mkfifo and mknod (make a node at the names)
        if (name.equals("link")) plain.stream().filter(a -> !a.startsWith("-")).forEach(targets::add);
        if (name.equals("fallocate")) targets.addAll(operands(plain, "lo", Set.of("--length", "--offset")));
        if (name.equals("mkfifo")) targets.addAll(operands(plain, "mZ", Set.of("--mode", "--context")));
        if (name.equals("mknod")) operands(plain, "mZ", Set.of("--mode", "--context")).stream().limit(1).forEach(targets::add);
        // script writes what the session shows to its file (typescript when none is given) and its logs
        if (name.equals("script")) {
            List<String> files = operands(plain, "cEIOBTo", Set.of("--command", "--echo", "--log-in", "--log-out", "--log-io", "--log-timing", "--logging-format",
                    "--output-limit", "-c"));
            targets.add(files.isEmpty() ? "typescript" : files.get(0));
            for (int k = 0; k < plain.size(); k++) {
                String a = plain.get(k);
                for (String o : List.of("-I", "-O", "-B", "-T", "--log-in", "--log-out", "--log-io", "--log-timing", "--timing")) {
                    if (a.equals(o) && k + 1 < plain.size()) targets.add(plain.get(k + 1));
                    else if (a.startsWith(o + "=")) targets.add(a.substring(o.length() + 1));
                }
            }
        }
        // git bugreport and git diagnose leave their report in the folder of -o (else the one they run in)
        if (name.equals("git")) {
            int at = GitRules.subcommand(plain);
            String sub = at < plain.size() ? plain.get(at) : "";
            if (sub.equals("bugreport") || sub.equals("diagnose")) {
                String dir = ".";
                List<String> rest = plain.subList(at + 1, plain.size());
                for (int k = 0; k < rest.size(); k++) {
                    String a = rest.get(k);
                    boolean output = GitRules.abbrev(a, "--output-directory", 3);
                    if ((a.equals("-o") || output && !a.contains("=")) && k + 1 < rest.size()) dir = rest.get(++k);
                    else if (output && a.contains("=")) dir = a.substring(a.indexOf('=') + 1);
                    else if (a.startsWith("-o") && a.length() > 2) dir = a.substring(2);
                }
                targets.add(dir.replaceAll("/+$", "") + "/git-" + (sub.equals("bugreport") ? "bugreport.txt" : "diagnostics.zip"));
            }
        }
        // yq -i edits its files in place (after the expression, unless --from-file gives it)
        if (name.equals("yq") && plain.stream().anyMatch(a -> a.equals("--inplace") || a.matches("^-[a-zA-Z]*i[a-zA-Z]*$"))) {
            List<String> ops = operands(plain, "oIpe", Set.of("--output-format", "--input-format", "--indent", "--expression", "--from-file", "--front-matter",
                    "--output-file", "--split-exp"));
            boolean fromFile = plain.stream().anyMatch(a -> a.equals("--from-file") || a.startsWith("--from-file="));
            targets.addAll(fromFile || ops.isEmpty() ? ops : ops.subList(1, ops.size()));
        }
        // python -m json.tool INFILE OUTFILE writes OUTFILE
        if (name.matches("^python[0-9.]*$")) {
            int m = -1;
            for (int k = 0; k < plain.size() && m < 0; k++) {
                if (plain.get(k).equals("-m") && k + 1 < plain.size() && plain.get(k + 1).equals("json.tool")) m = k + 2;
                else if (plain.get(k).equals("-mjson.tool")) m = k + 1;
                else if (!plain.get(k).startsWith("-")) break;
            }
            if (m >= 0) {
                List<String> files = operands(plain.subList(m, plain.size()), "", Set.of("--indent"));
                if (files.size() >= 2 && !files.get(1).equals("-")) targets.add(files.get(1));
            }
        }
        // history -w and -a write the shell's history to the file given, else to the one $HISTFILE names, which the line may set
        if (name.equals("history") && plain.stream().anyMatch(a -> a.matches("^-[a-zA-Z]*[wa][a-zA-Z]*$"))) {
            List<String> files = plain.stream().filter(a -> !a.startsWith("-")).toList();
            targets.addAll(files);
            if (files.isEmpty()) {
                asks.add(Decision.ask("`history " + SafeOut.oneLine(String.join(" ", plain)) + "` writes the shell's history to the file $HISTFILE names, which the guard "
                        + "does not follow. Name the file: history -w FILE."));
            }
        }
        // pytest's own files: its reports, its cache (-o cache_dir=), the folder of --basetemp, which it empties first
        boolean pytest = Set.of("pytest", "py.test").contains(name)
                || name.matches("^python[0-9.]*$") && plain.size() > 1 && plain.get(0).equals("-m") && plain.get(1).equals("pytest");
        if (pytest) {
            for (int k = 0; k < plain.size(); k++) {
                String a = plain.get(k);
                String flag = a.contains("=") && a.startsWith("--") ? a.substring(0, a.indexOf('=')) : a;
                String v = a.contains("=") && a.startsWith("--") ? a.substring(a.indexOf('=') + 1) : k + 1 < plain.size() ? plain.get(k + 1) : null;
                if (a.startsWith("-o") && !a.startsWith("--") && a.length() > 2) {
                    flag = "-o";
                    v = a.substring(2);
                }
                if (v == null) continue;
                switch (flag) {
                    case "--junitxml", "--junit-xml", "--debug", "--report-log", "--resultlog", "--result-log" -> targets.add(v);
                    case "--cov-report" -> {
                        if (v.contains(":")) targets.add(v.substring(v.indexOf(':') + 1).replaceAll("/+$", "") + (v.startsWith("html:") ? "/index.html" : ""));
                    }
                    case "-o", "--override-ini" -> {
                        if (v.startsWith("cache_dir=")) targets.add(v.substring(10).replaceAll("/+$", "") + "/v/cache/nodeids");
                    }
                    case "--basetemp" -> {
                        String dir = v.replaceAll("/+$", "");
                        targets.add(dir + "/x");
                        String rel = g.files.relative(ShellRules.expandHome(dir));
                        if (!rel.startsWith("..") && !freeOutput(rel)) {
                            asks.add(Decision.ask("`pytest --basetemp " + SafeOut.oneLine(v) + "` empties that folder before the tests run. Give it a folder of build output "
                                    + "(target/, build/) or a temporary one."));
                        }
                    }
                    default -> {
                    }
                }
            }
        }
        // node's test reporter writes where --test-reporter-destination points (stdout and stderr are none)
        if (name.equals("node")) {
            for (int k = 0; k < plain.size(); k++) {
                String a = plain.get(k);
                String v = a.startsWith("--test-reporter-destination=") ? a.substring(a.indexOf('=') + 1)
                        : a.equals("--test-reporter-destination") && k + 1 < plain.size() ? plain.get(k + 1) : null;
                if (v != null && !Set.of("stdout", "stderr").contains(v)) targets.add(v);
            }
        }
        // python -m venv makes the folders it is given
        if ((name.equals("python") || name.equals("python3")) && plain.size() > 2 && plain.get(0).equals("-m") && plain.get(1).equals("venv")) {
            for (String dir : operands(plain.subList(2, plain.size()), "", Set.of("--prompt"))) if (!dir.equals("/dev/null")) targets.add(dir + "/pyvenv.cfg");
        }
        // uv venv and virtualenv make the folder they are given (uv: .venv when none)
        // uv's own options may come first (uv --directory DIR venv), and --directory/--project move the folder the names are read from
        int venvAt = -1;
        String uvDir = null;
        if (name.equals("uv")) {
            Set<String> uvValued = Set.of("--directory", "--project", "--cache-dir", "--config-file", "--color", "--python", "-p", "--allow-insecure-host");
            for (int k = 0; k < plain.size(); k++) {
                String a = plain.get(k);
                if (a.equals("--directory") || a.equals("--project")) uvDir = k + 1 < plain.size() ? plain.get(k + 1) : uvDir;
                else if (a.startsWith("--directory=") || a.startsWith("--project=")) uvDir = a.substring(a.indexOf('=') + 1);
                if (uvValued.contains(a)) k++;
                else if (!a.startsWith("-")) {
                    if (venvAt < 0 && a.equals("venv")) venvAt = k;
                    if (venvAt < 0) break;
                }
            }
        }
        boolean uvVenv = venvAt >= 0;
        if (uvVenv || name.equals("virtualenv")) {
            // --seed, --clear, --relocatable, --system-site-packages, --allow-existing and their kin take no value
            List<String> dirs = new ArrayList<>(operands(plain.subList(uvVenv ? venvAt + 1 : 0, plain.size()), uvVenv ? "pf" : "p", Set.of("--prompt", "--python",
                    "--index-url", "--extra-index-url", "--find-links", "--cache-dir", "--directory", "--project", "--config-file", "--link-mode", "--index-strategy",
                    "--keyring-provider", "--exclude-newer", "--color", "--allow-insecure-host", "--activators", "--creator", "--discovery", "--app-data",
                    "--extra-search-dir", "--pip", "--setuptools", "--wheel", "--seeder")));
            if (dirs.isEmpty() && uvVenv) dirs.add(".venv");
            for (String dir : dirs) {
                if (dir.equals("/dev/null")) continue;
                String d = uvDir != null && !ShellRules.expandHome(dir).startsWith("/") ? uvDir.replaceAll("/+$", "") + "/" + dir : dir;
                targets.add(d + "/pyvenv.cfg");
            }
        }
        // go test writes the profiles it is asked for, in -outputdir when given
        if (name.equals("go") && !args.isEmpty() && args.get(0).equals("test")) {
            String outDir = null;
            List<String> profiles = new ArrayList<>();
            for (int k = 1; k < args.size(); k++) {
                String a = args.get(k).replaceFirst("^--", "-").replaceFirst("^-test\\.", "-");
                String flag = a.contains("=") ? a.substring(0, a.indexOf('=')) : a;
                if (!Set.of("-coverprofile", "-cpuprofile", "-memprofile", "-blockprofile", "-mutexprofile", "-trace", "-outputdir", "-testlogfile", "-gocoverdir",
                        "-fuzzcachedir").contains(flag)) continue;
                String value = a.contains("=") ? a.substring(a.indexOf('=') + 1) : k + 1 < args.size() ? args.get(++k) : "";
                if (flag.equals("-gocoverdir") || flag.equals("-fuzzcachedir")) targets.add(value.replaceAll("/+$", "") + "/x");
                else if (flag.equals("-outputdir")) outDir = value;
                else profiles.add(value);
            }
            for (String p : profiles) targets.add(outDir == null || p.startsWith("/") ? p : outDir + "/" + p);
            if (outDir != null && profiles.isEmpty()) targets.add(outDir + "/x.out");
        }
        // go mod init and go work init write go.mod and go.work in the folder the line is in; cargo new and init write a package
        // in the folder given (init: or the one the line is in); cargo vendor writes the folder given (vendor/ by default)
        List<String> words = plain.stream().filter(a -> !a.startsWith("-")).toList();
        if (name.equals("go") && words.size() >= 2 && words.get(1).equals("init") && Set.of("mod", "work").contains(words.get(0))) {
            targets.add(words.get(0).equals("mod") ? "go.mod" : "go.work");
        }
        if (name.equals("cargo") && !words.isEmpty() && Set.of("new", "init", "vendor").contains(words.get(0))) {
            List<String> ops = operands(plain, "Zs", Set.of("--vcs", "--name", "--edition", "--registry", "--color", "--config", "--manifest-path", "--sync"));
            String dir = ops.size() > 1 ? ops.get(1) : words.get(0).equals("vendor") ? "vendor" : ".";
            targets.add(dir.replaceAll("/+$", "") + (words.get(0).equals("vendor") ? "/x" : "/Cargo.toml"));
        }
        // a formatter or fixer that writes rewrites the files it is given; those in the repository are the scope rule's, those outside
        // it (the home folder) are write targets here
        if (FORMATTERS.contains(name) && !NameRules.readsOnly(name, plain)) {
            plain.stream().filter(x -> x.matches("^(~|/|\\$|\\.\\./).*")).forEach(targets::add);
        }
        // cmake writes its build folder (-B, --build), the prefix it installs to (--install with --prefix, CMAKE_INSTALL_PREFIX), and an
        // install with no prefix goes to the one the build folder was set up with, which the guard does not read
        if (name.equals("cmake") && !(args.size() > 0 && args.get(0).equals("-E"))) {
            boolean install = false, prefix = false, installTarget = false;
            for (int k = 0; k < args.size(); k++) {
                String a = args.get(k);
                String v = a.equals("-B") || a.equals("--build") || a.equals("--install") || a.equals("--prefix") || a.equals("--target") || a.equals("-t")
                        ? (k + 1 < args.size() ? args.get(k + 1) : null) : null;
                if (a.startsWith("-B") && a.length() > 2) targets.add(a.substring(2).replaceAll("/+$", "") + "/CMakeCache.txt");
                if (a.startsWith("-DCMAKE_INSTALL_PREFIX") && a.contains("=")) targets.add(a.substring(a.indexOf('=') + 1).replaceAll("/+$", "") + "/x");
                if (a.startsWith("--prefix=")) {
                    prefix = true;
                    targets.add(a.substring(9).replaceAll("/+$", "") + "/x");
                }
                if (a.equals("--install") || a.startsWith("--install=")) install = true;
                if (v == null) continue;
                switch (a) {
                    case "-B", "--build", "--install" -> targets.add(v.replaceAll("/+$", "") + "/CMakeCache.txt");
                    case "--prefix" -> {
                        prefix = true;
                        targets.add(v.replaceAll("/+$", "") + "/x");
                    }
                    default -> installTarget |= v.equals("install") || v.startsWith("install/");
                }
                k++;
            }
            if (install && !prefix || installTarget) {
                asks.add(Decision.ask("`cmake " + (installTarget ? "--target install" : "--install") + "` installs into the prefix the build folder was set up with, "
                        + "which the guard does not read (/usr/local by default). Name it: cmake --install BUILD --prefix DIR."));
            }
        }
        if (name.equals("sort")) {
            for (int k = 0; k < args.size(); k++) {
                String a = args.get(k);
                if (a.startsWith("--")) {
                    String flag = a.contains("=") ? a.substring(0, a.indexOf('=')) : a;
                    String value = a.contains("=") ? a.substring(a.indexOf('=') + 1) : null;
                    boolean output = flag.length() > 3 && "--output".startsWith(flag), temp = flag.length() > 3 && "--temporary-directory".startsWith(flag);
                    if (flag.length() > 3 && "--compress-program".startsWith(flag)) asks.add(Decision.ask("`sort --compress-program` runs a program. Approve only if you know it."));
                    if (!output && !temp) continue;
                    if (value == null) value = k + 1 < args.size() ? args.get(++k) : "";
                    targets.add(temp ? value + "/sortXXXXXX" : value);
                } else if (a.startsWith("-") && a.length() > 1) {
                    for (int p = 1; p < a.length(); p++) {
                        char o = a.charAt(p);
                        if ("koStT".indexOf(o) < 0) continue;
                        String value = p + 1 < a.length() ? a.substring(p + 1) : k + 1 < args.size() ? args.get(++k) : "";
                        if (o == 'o') targets.add(value);
                        if (o == 'T') targets.add(value + "/sortXXXXXX");
                        break;
                    }
                }
            }
        } else if (name.equals("uniq")) {
            List<String> ops = operands(args, "fsw", Set.of("--skip-fields", "--skip-chars", "--check-chars"));
            if (ops.size() >= 2) targets.add(ops.get(1));
        } else if (name.equals("xxd")) {
            List<String> ops = operands(args, "cglosCn", Set.of("-cols", "-groupsize", "-len", "-seek", "-name"));
            if (ops.size() >= 2) targets.add(ops.get(1));
        } else if (PACKERS.contains(name)) {
            if (args.stream().anyMatch(a -> a.equals("-c") || a.equals("--stdout") || a.equals("--to-stdout") || a.matches("^-[a-zA-Z0-9]*c[a-zA-Z0-9]*$"))) return null;
            // -r packs or unpacks every file below a folder; -N on unpacking names the file as the archive says, which the guard does not read
            boolean recursive = args.stream().anyMatch(a -> a.equals("--recursive") || a.matches("^-[a-zA-Z0-9]*r[a-zA-Z0-9]*$"));
            boolean unpacks = name.contains("un") || args.stream().anyMatch(a -> a.equals("--decompress") || a.equals("--uncompress") || a.matches("^-[a-zA-Z0-9]*d[a-zA-Z0-9]*$"));
            if (unpacks && args.stream().anyMatch(a -> a.equals("--name") || a.matches("^-[a-zA-Z0-9]*N[a-zA-Z0-9]*$"))) {
                asks.add(Decision.ask("`" + name + " -N` gives each unpacked file the name stored in its archive, which the guard does not read and may be a guardrail "
                        + "file. Approve only if you know those names."));
            }
            for (String f : operands(args, "So", Set.of("--suffix", "--output"))) {
                if (f.equals("-")) continue;
                if (recursive) {
                    Decision d = walked(name, f, targets);
                    if (d != null) return d;
                }
                targets.add(f);
                int dot = f.lastIndexOf('.');
                if (dot > f.lastIndexOf('/') + 1) targets.add(f.substring(0, dot));
                targets.add(f + ".gz");
            }
            for (int k = 0; k + 1 < args.size(); k++) if (args.get(k).equals("-o") || args.get(k).equals("--output")) targets.add(args.get(k + 1));
        } else if (EDITORS.contains(name)) {
            boolean commands = name.equals("ed") || name.equals("red") || name.equals("ex");
            for (int k = 0; k < args.size(); k++) {
                String a = args.get(k);
                if (a.startsWith("+") || Set.of("-c", "-S", "-s", "--cmd", "-es", "-Es", "-e", "-E", "-W", "-w").contains(a) || a.startsWith("-c") || a.startsWith("--cmd=")) commands = true;
                if (Set.of("-c", "-S", "-u", "-U", "-i", "-T", "-w", "-W", "--cmd", "-r", "-t", "-q").contains(a) && !name.equals("ed")) {
                    k++;
                    continue;
                }
                if (!a.startsWith("-") && !a.startsWith("+")) targets.add(a);
            }
            if (commands) asks.add(Decision.ask("`" + name + "` runs editor commands the guard does not read (from -c, +, -s or what is piped in); they may write or run anything. "
                    + "Approve only if you read them."));
        } else if (name.equals("csplit") || name.equals("split")) {
            return pieces(name, args, targets, asks);
        }
        return null;
    }

    // Programs that write a file named by an option or a place among their words, beside those above: tar's and jar's archive,
    // zip's and ar's, mktemp's template, ssh-keygen's key, the folders javac writes class files into, and for any other program
    // the value of -o, --output, -out and the like (gcc -o, iconv -o, pandoc -o, shuf -o, openssl -out). Those names then meet
    // the same rules as a redirection: a guardrail file, code outside the task and the home folder are not written unseen.
    // Programs whose -o takes no value, and the programs that only read, are left out of the last.
    private static final Set<String> NO_OUTPUT_VALUE = Set.of("strings", "nm", "hexdump", "hd", "uname", "lsof", "xargs", "pgrep", "pkill", "unzip", "cpio",
            "rsync", "tar", "bsdtar", "gtar", "zip", "jar", "ar", "7z", "7za", "7zr", "ssh-keygen", "mktemp", "git", "sort", "uniq", "xxd", "find", "patch", "free", "w", "who", "vdir", "dir");
    private static final Set<String> OUTPUT_OPTIONS = Set.of("-o", "--output", "--output-file", "--outfile", "--out", "-out", "-output", "-keyout", "--output-document",
            "-outfile", "--log-file", "--logfile", "-MF", "--tsbuildinfofile", "--generatecpuprofile", "--redirect-warnings", "--trace-event-file-pattern", "--junit-xml", "--cache-location");
    // long options are matched in lower case: tsc spells them --outFile, --outDir, --declarationDir (and takes any case)
    private static final Set<String> OUTPUT_FOLDERS = Set.of("--generate-module-info", "--generate-open-module", "--outdir", "--output-dir", "--output-directory", "--out-dir", "-outdir", "--extract-media",
            "--declarationdir", "--generatetrace", "--cpu-prof-dir", "--heap-prof-dir", "--diagnostic-dir", "--report-directory", "--report-dir", "--pack-destination", "--target-dir",
            "--cache-dir", "--html-report", "--txt-report", "--xml-report", "--linecount-report", "--cobertura-xml-report", "--lineprecision-report", "--any-exprs-report",
            "--xslt-html-report", "--xslt-txt-report", "--memory-xml-report", "--linecoverage-report");

    private void outputs(String name, List<String> args, List<String> targets, List<Decision> asks) {
        Decision settings = settings(name, args);
        if (settings != null) asks.add(settings);
        switch (name) {
            case "tar", "bsdtar", "gtar" -> archive(args, "bCgFHIKLNTVX", targets);
            case "jar" -> archive(args, "me", targets);
            case "zip" -> {
                // the archive is the first word that is no option, read two ways: letter by letter (-qP pw) and as zip reads its options,
                // some of which are two letters (-TT cmd, -tt date, -qUN u); a word read as a value one way is the archive the other way
                Set<String> zips = new java.util.LinkedHashSet<>();
                for (List<String> ops : List.of(operands(args, "bntOPZs", Set.of("--temp-path", "--suffixes", "--from-date", "--before-date", "--output-file", "--password",
                        "--compression-method", "--split-size")), zipOperands(args))) {
                    if (!ops.isEmpty() && !ops.get(0).equals("-")) zips.add(ops.get(0));
                }
                for (String zip : zips) {
                    targets.add(zip);
                    if (!zip.substring(zip.lastIndexOf('/') + 1).contains(".")) targets.add(zip + ".zip");
                }
                // the archive written with -O and the log file of -lf: the next word, or the rest of the word (-Onew.zip, -lflog.txt)
                for (int k = 0; k < args.size(); k++) {
                    String a = args.get(k);
                    if (a.equals("--")) break;
                    if (a.startsWith("--output-file=") || a.startsWith("--logfile-path=")) targets.add(a.substring(a.indexOf('=') + 1));
                    else if (a.equals("--output-file") || a.equals("--logfile-path") || a.matches("^-[A-Za-z]*(O|lf)$")) {
                        if (k + 1 < args.size()) targets.add(args.get(k + 1));
                    } else if (a.matches("^-(O|lf).+")) targets.add(a.substring(a.startsWith("-O") ? 2 : 3));
                }
                for (String[] o : zipOptions(args)) if (Set.of("-O", "--output-file", "-lf", "--logfile-path").contains(o[0]) && o[1] != null) targets.add(o[1]);
            }
            case "cpio" -> {
                if (args.stream().noneMatch(a -> a.equals("--create") || a.matches("^-[a-zA-Z]*o[a-zA-Z]*$"))) return;
                for (int k = 0; k < args.size(); k++) {
                    String a = args.get(k);
                    if ((a.equals("-F") || a.equals("-O") || a.equals("--file")) && k + 1 < args.size()) targets.add(args.get(++k));
                    else if (a.startsWith("--file=")) targets.add(a.substring("--file=".length()));
                }
            }
            case "7z", "7za", "7zr" -> {
                List<String> ops = operands(args, "", Set.of());
                if (ops.size() >= 2 && Set.of("a", "u", "d", "rn").contains(ops.get(0))) targets.add(ops.get(1));
            }
            case "ar" -> {
                List<String> ops = operands(args, "", Set.of("--plugin", "--target", "--output"));
                if (ops.size() < 2) return;
                String key = ops.get(0).replaceFirst("^-", "");
                int at = key.matches(".*[abi].*") && key.matches(".*[rmq].*") ? 2 : 1;
                if (key.matches(".*[rqdms].*") && at < ops.size()) targets.add(ops.get(at));
                if (key.contains("x")) asks.add(Decision.ask("`ar x` unpacks members the guard cannot list into the folder it runs in. Approve only if nothing lands on a guardrail file or code outside the task."));
            }
            case "mktemp" -> {
                String dir = null;
                boolean underTemp = false;
                List<String> ops = new ArrayList<>();
                for (int k = 0; k < args.size(); k++) {
                    String a = args.get(k);
                    if (a.equals("-p")) dir = k + 1 < args.size() ? args.get(++k) : "";
                    else if (a.startsWith("--tmpdir=")) dir = a.substring("--tmpdir=".length());
                    else if (a.equals("--tmpdir") || a.equals("-t")) underTemp = true;
                    else if (a.startsWith("--suffix")) {
                        if (!a.contains("=")) k++;
                    } else if (a.startsWith("-p") && a.length() > 2) dir = a.substring(2);
                    else if (!a.startsWith("-") || a.equals("-")) ops.add(a);
                }
                // without -p, -t and --tmpdir use $TMPDIR, and no template too: what the line sets TMPDIR to is read by the variable rules
                if (dir == null && (ops.isEmpty() || underTemp)) return;
                String template = ops.isEmpty() ? "tmp.XXXXXXXXXX" : ops.get(0);
                targets.add(dir == null ? template : dir.replaceAll("/+$", "") + "/" + template);
            }
            case "ssh-keygen" -> {
                // -R and -H change the known hosts of the user, -A makes the host keys of the machine
                boolean namedFile = args.stream().anyMatch(a -> a.equals("-f") || a.matches("^-[a-zA-Z]*f.*$"));
                if (!namedFile && args.stream().anyMatch(a -> a.equals("-R") || a.equals("-H"))) targets.add("~/.ssh/known_hosts");
                if (args.contains("-A")) targets.add("/etc/ssh/ssh_host_ed25519_key");
                if (args.stream().anyMatch(a -> a.matches("^-[a-zA-Z]*[lyBFeiD][a-zA-Z]*$"))) return;
                // with no -f it makes a key in the home folder of the user (~/.ssh/id_<type>)
                if (args.stream().noneMatch(a -> a.equals("-f") || a.matches("^-[a-zA-Z]*f.*$")) && args.stream().noneMatch(a -> Set.of("-s", "-Y", "-A", "-R", "-H", "-k", "-r", "-G", "-T", "-M").contains(a))) {
                    targets.add("~/.ssh/id_key");
                }
                for (int k = 0; k + 1 < args.size(); k++) {
                    if (!args.get(k).equals("-f")) continue;
                    targets.add(args.get(k + 1));
                    targets.add(args.get(k + 1) + ".pub");
                }
                List<String> ops = operands(args, "abCDEfFgGhIjJKmMnNOPrRsStVwYzZ", Set.of());
                if (args.contains("-s")) ops.forEach(o -> targets.add(o.replaceFirst("\\.pub$", "") + "-cert.pub"));
                if (args.contains("-Y")) ops.forEach(o -> targets.add(o + ".sig"));
            }
            case "mvn", "mvnw" -> {
                // the build log: -l and --log-file (the latter is read below)
                for (int k = 0; k < args.size(); k++) {
                    if (args.get(k).equals("-l") && k + 1 < args.size()) targets.add(args.get(++k));
                    else if (args.get(k).matches("^-l[^l].*") && !args.get(k).startsWith("-llr")) targets.add(args.get(k).substring(2));
                }
            }
            case "gradle", "gradlew" -> {
                for (int k = 0; k < args.size(); k++) {
                    if (args.get(k).equals("--project-cache-dir") && k + 1 < args.size()) targets.add(args.get(++k).replaceAll("/+$", "") + "/out");
                    else if (args.get(k).startsWith("--project-cache-dir=")) targets.add(args.get(k).substring(20).replaceAll("/+$", "") + "/out");
                }
            }
            case "keytool" -> {
                // with no -keystore, the commands that change a keystore write ~/.keystore
                boolean changes = args.stream().anyMatch(a -> Set.of("-genkeypair", "-genkey", "-genseckey", "-importcert", "-import", "-importkeystore", "-importpass",
                        "-storepasswd", "-keypasswd", "-delete", "-changealias", "-keyclone", "-selfcert").contains(a));
                boolean named = args.stream().anyMatch(a -> Set.of("-keystore", "-destkeystore", "-cacerts").contains(a));
                if (changes && !named) targets.add("~/.keystore");
                if (changes) {
                    for (int k = 0; k + 1 < args.size(); k++) {
                        if (Set.of("-keystore", "-destkeystore").contains(args.get(k)) && !args.get(k + 1).equals("NONE")) targets.add(args.get(k + 1));
                    }
                }
            }
            case "scalar" -> {
                // scalar register, clone, reconfigure and the rest write the user's ~/.gitconfig and the repository's .git/config
                String sub = args.stream().filter(a -> !a.startsWith("-")).findFirst().orElse("");
                if (!sub.isEmpty() && !Set.of("list", "help", "version", "diagnose").contains(sub)) {
                    targets.add("~/.gitconfig");
                    targets.add(".git/config");
                }
            }
            case "javadoc" -> {
                for (int k = 0; k + 1 < args.size(); k++) if (args.get(k).equals("-d")) targets.add(args.get(++k).replaceAll("/+$", "") + "/index.html");
            }
            case "javac" -> {
                for (int k = 0; k + 1 < args.size(); k++) if (args.get(k).equals("-Xstdout")) targets.add(args.get(k + 1));
                for (int k = 0; k + 1 < args.size(); k++) {
                    if (!Set.of("-d", "-s", "-h", "--directory", "--source-output", "--header-output").contains(args.get(k))) continue;
                    String dir = args.get(++k);
                    targets.add(dir.replaceAll("/+$", "") + "/Out.class");
                    String rel = g.files.relative(ShellRules.expandHome(dir));
                    if (rel.startsWith("..") || freeOutput(rel) || Glob.any(g.cfg.list("paths.agentWritable"), rel + "/x")) continue;
                    asks.add(Decision.ask("`javac " + args.get(k - 1) + " " + SafeOut.oneLine(dir) + "` writes class files into folders named after each package, which the guard "
                            + "cannot list. Approve only if no package names a guardrail folder or code outside the task."));
                }
            }
            // file -C compiles each magic file of -m (else magic) into NAME.mgc in the folder file runs in
            case "file" -> {
                boolean compile = false;
                List<String> magic = new ArrayList<>();
                for (int k = 0; k < args.size(); k++) {
                    String a = args.get(k);
                    if (a.equals("--")) break;
                    if (a.startsWith("--")) {
                        compile |= a.startsWith("--comp");
                        if (a.startsWith("--magic-file=")) magic.add(a.substring("--magic-file=".length()));
                        else if (a.equals("--magic-file") && k + 1 < args.size()) magic.add(args.get(++k));
                        continue;
                    }
                    if (!a.startsWith("-")) continue;
                    for (int p = 1; p < a.length(); p++) {
                        char o = a.charAt(p);
                        compile |= o == 'C';
                        if ("eFfmP".indexOf(o) < 0) continue;
                        String value = p + 1 < a.length() ? a.substring(p + 1) : k + 1 < args.size() ? args.get(++k) : "";
                        if (o == 'm') magic.add(value);
                        break;
                    }
                }
                if (compile && magic.isEmpty()) magic.add("magic");
                for (String m : compile ? magic : List.<String>of()) {
                    for (String one : m.split(":")) if (!one.isEmpty()) targets.add(baseName(one.replaceAll("/+$", "")) + ".mgc");
                }
            }
            // iconv -co FILE: -c, -l and -s take no value, -f, -t and -o the rest of the word or the next word
            case "iconv" -> {
                for (int k = 0; k < args.size(); k++) {
                    String a = args.get(k);
                    if (a.equals("--")) break;
                    if (!a.startsWith("-") || a.startsWith("--")) continue;
                    for (int p = 1; p < a.length(); p++) {
                        char o = a.charAt(p);
                        if ("fto".indexOf(o) < 0) continue;
                        String value = p + 1 < a.length() ? a.substring(p + 1) : k + 1 < args.size() ? args.get(++k) : "";
                        if (o == 'o' && !value.isEmpty()) targets.add(value);
                        break;
                    }
                }
            }
            default -> {
            }
        }
        if (JDK_TOOLS.contains(name)) jvmFiles(args, targets);
        if (name.matches("^(gcc|g\\+\\+|cc|c\\+\\+|clang|clang\\+\\+)(-[0-9.]+)?$")) compilerFiles(args, targets);
        if (NO_OUTPUT_VALUE.contains(name) || NameRules.READERS.contains(name) || PACKERS.contains(name) || EDITORS.contains(name)) return;
        for (int k = 0; k < args.size(); k++) {
            String a = args.get(k);
            // dmypy run -- passes the rest to mypy
            if (a.equals("--") && !name.equals("dmypy")) return;
            // -o=FILE as go's flags read it, as well as --output=FILE
            String flag = a.startsWith("-") && a.contains("=") ? a.substring(0, a.indexOf('=')) : a;
            String key = flag.startsWith("--") ? flag.toLowerCase(java.util.Locale.ROOT) : flag;
            boolean file = OUTPUT_OPTIONS.contains(key), folder = OUTPUT_FOLDERS.contains(key);
            String value = null;
            if ((file || folder) && !flag.equals(a)) value = a.substring(flag.length() + 1);
            else if ((file || folder) && k + 1 < args.size() && !args.get(k + 1).startsWith("-")) value = args.get(++k);
            else if (a.startsWith("-o") && a.length() > 2 && !a.startsWith("--")) {
                value = a.substring(2);
                file = true;
            } else if (a.startsWith("-MF") && a.length() > 3) {
                value = a.substring(3);
                file = true;
            }
            if (value == null || value.isEmpty() || value.equals("-")) continue;
            targets.add(folder ? value.replaceAll("/+$", "") + "/out" : value);
        }
    }

    // A C compiler's other files: the linker's map (-Wl,-Map=FILE, -Wl,-Map,FILE, -Xlinker -Map=FILE), and the prefix of its dumps,
    // temporary and coverage files (-dumpdir PREFIX, -dumpbase NAME).
    private static void compilerFiles(List<String> args, List<String> targets) {
        // what the linker is given, in order: the parts of -Wl,A,B and the word after each -Xlinker
        List<String> linker = new ArrayList<>();
        for (int k = 0; k < args.size(); k++) {
            String a = args.get(k);
            if (a.startsWith("-Wl,")) linker.addAll(List.of(a.substring(4).split(",")));
            else if (a.equals("-Xlinker") && k + 1 < args.size()) linker.add(args.get(++k));
            else if (a.startsWith("-Wp,") || a.startsWith("-Wa,")) passed(List.of(a.substring(4).split(",")), targets);
            else if ((a.equals("-Xpreprocessor") || a.equals("-Xassembler")) && k + 1 < args.size()) {
                // the parts given one at a time: -Xpreprocessor -MD -Xpreprocessor FILE
                List<String> parts = new ArrayList<>();
                while (k + 1 < args.size() && (a.equals("-Xpreprocessor") || a.equals("-Xassembler"))) {
                    parts.add(args.get(++k));
                    if (k + 1 < args.size() && args.get(k + 1).equals(a)) k++;
                    else break;
                }
                passed(parts, targets);
            }
            else if ((a.equals("-dumpdir") || a.equals("-dumpbase")) && k + 1 < args.size()) {
                String v = args.get(++k);
                targets.add(a.equals("-dumpdir") ? v + "x.o" : v + ".x");
            }
        }
        for (int i = 0; i < linker.size(); i++) {
            String l = linker.get(i);
            if (l.matches("^--?Map=.+$")) targets.add(l.substring(l.indexOf('=') + 1));
            else if (l.matches("^--?Map$") && i + 1 < linker.size()) targets.add(linker.get(i + 1));
        }
    }

    // What a C compiler passes on to the preprocessor (-Wp,) or the assembler (-Wa,): the files they write. cpp writes the make
    // rule of -MD/-MMD/-MF FILE and -o FILE; as writes -o FILE, its listing (-a...=FILE) and --MD FILE. The target name of
    // -MT/-MQ is read as well, as a file where it looks like one of these options (the union of the readings).
    private static void passed(List<String> parts, List<String> targets) {
        for (int i = 0; i < parts.size(); i++) {
            String p = parts.get(i);
            if (Set.of("-MD", "-MMD", "-MF", "-o", "--MD").contains(p) && i + 1 < parts.size()) targets.add(parts.get(++i));
            else if (p.matches("^-(MF|o).+$")) targets.add(p.substring(p.startsWith("-MF") ? 3 : 2));
            else if (p.matches("^-a[a-z]*=.+$")) targets.add(p.substring(p.indexOf('=') + 1));
        }
    }

    // The programs of the JDK, which take JVM options (javac and the others after -J): those that write a file they name, a flight
    // recording, a log of the JVM, a heap dump or a class archive.
    static final Set<String> JDK_TOOLS = Set.of("java", "javaw", "javac", "javadoc", "jar", "jshell", "jlink", "jpackage", "jdeps", "jdeprscan", "jarsigner",
            "keytool", "jcmd", "jstat", "jmap", "jstack", "jinfo", "jfr", "jconsole", "serialver", "jwebserver", "jrunscript");

    private static void jvmFiles(List<String> args, List<String> targets) {
        for (String a : args) {
            String o = a.startsWith("-J") ? a.substring(2) : a;
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("(?i)^-XX:(StartFlightRecording|FlightRecorderOptions)[:=](.*)$").matcher(o);
            if (m.matches()) {
                for (String kv : m.group(2).split(",")) {
                    String[] p = kv.split("=", 2);
                    if (p.length == 2 && Set.of("filename", "repository", "dumppath").contains(p[0].trim().toLowerCase(java.util.Locale.ROOT))) {
                        String v = p[1].replaceAll("^[\"']|[\"']$", "");
                        targets.add(p[0].trim().equalsIgnoreCase("filename") ? v : v.replaceAll("/+$", "") + "/out");
                    }
                }
                continue;
            }
            m = java.util.regex.Pattern.compile("(?i)^-XX:(HeapDumpPath|ErrorFile|LogFile|ReplayDataFile|PerfDataSaveFile|ArchiveClassesAtExit|DumpLoadedClassList"
                    + "|SharedArchiveFile|CRaCCheckpointTo)=(.+)$").matcher(o);
            if (m.matches()) {
                targets.add(m.group(2));
                continue;
            }
            if (o.startsWith("-Xloggc:") && o.length() > 8) targets.add(o.substring(8));
            if (o.startsWith("-Xlog:")) {
                // -Xlog:what:output:decorations; the output is stdout, stderr, or file=name (a bare name too)
                String[] parts = o.substring(6).split(":", -1);
                if (parts.length < 2) continue;
                String out = parts[1].startsWith("file=") ? parts[1].substring(5) : parts[1];
                out = out.replaceAll("^[\"']|[\"']$", "");
                if (!out.isEmpty() && !Set.of("stdout", "stderr").contains(out)) targets.add(out);
            }
        }
    }

    // Commands that change a tool's own settings, kept in the home folder (~/.npmrc, ~/.config/pip/pip.conf, ~/.config/gh), where a
    // setting can make the tool run a command later (npm's script-shell, gh's editor) or fetch packages from elsewhere.
    private static final Set<String> SETTERS = Set.of("set", "unset", "delete", "rm", "edit", "add", "fix");

    // npm's global flag in its spellings: -g, --global, --global=true, -g=true, --location=global, --location global
    static boolean global(List<String> args) {
        for (int k = 0; k < args.size(); k++) {
            String a = args.get(k);
            if (a.matches("^(-g|--global)(=(?!(false|0|no)$).*)?$") || a.equals("--location=global") || a.equals("--location") && k + 1 < args.size()
                    && args.get(k + 1).equals("global")) return true;
        }
        return false;
    }

    static Decision settings(String name, List<String> args) {
        List<String> words = args.stream().filter(a -> !a.startsWith("-")).toList();
        boolean python = name.matches("python[0-9.]*") && args.size() > 1 && args.get(0).equals("-m") && args.get(1).matches("pip[0-9.]*");
        if (python) words = args.subList(2, args.size()).stream().filter(a -> !a.startsWith("-")).toList();
        boolean tool = python || Set.of("npm", "pnpm", "yarn", "bun", "pip", "pip3", "pipx", "gh", "poetry", "pdm", "uv", "conda", "rustup", "cargo", "go", "gem", "bundle",
                "composer", "dotnet", "nuget", "helm", "gcloud", "az", "aws", "docker").contains(name);
        // set-up commands that write the shell's startup files (~/.bashrc, ~/.profile), which every shell then runs
        String sub = words.isEmpty() ? "" : words.get(0), sub2 = words.size() > 1 ? words.get(1) : "";
        if (name.equals("pnpm") && sub.equals("setup") || name.equals("uv") && sub.equals("tool") && sub2.equals("update-shell") || name.equals("pipx") && sub.equals("ensurepath")
                || Set.of("conda", "mamba", "micromamba").contains(name) && Set.of("init", "shell").contains(sub) && !args.contains("--dry-run") || name.equals("volta") && sub.equals("setup")
                || name.equals("rustup") && sub.equals("self") && sub2.equals("update") || name.equals("sdk") && sub.equals("install") && sub2.equals("sdkman")) {
            return Decision.ask("`" + name + " " + String.join(" ", words.subList(0, Math.min(words.size(), 2))) + "` writes the startup files of your shell in the home "
                    + "folder (~/.bashrc, ~/.profile), which every shell then runs. Approve only if that is meant.");
        }
        // a package installed for the whole machine, or the project linked into the global folder: outside the repository
        if (Set.of("npm", "pnpm", "yarn", "bun").contains(name) && (sub.equals("link") && (words.size() == 1 || global(args))
                || name.equals("yarn") && sub.equals("global") || Set.of("install", "i", "add", "uninstall", "remove", "rm", "un", "update", "up").contains(sub)
                && global(args))) {
            return Decision.ask("`" + name + " " + sub + "` installs into the global folder of " + name + ", outside the repository (in the home folder with nvm or a "
                    + "prefix there), where its programs then run as commands. Approve only if that is meant.");
        }
        if (name.equals("corepack") && Set.of("enable", "disable").contains(sub) || name.equals("corepack") && sub.equals("install") && global(args)) {
            return Decision.ask("`corepack " + sub + "` changes the programs in the folder node is installed in, outside the repository. Approve only if that is meant.");
        }
        // a program installed for the user (~/go/bin, ~/.cargo/bin, ~/.local/bin, ~/.gem), outside the repository, where it then runs as a command
        if (name.equals("go") && sub.equals("install") && !args.contains("-n")
                || name.equals("cargo") && Set.of("install", "uninstall").contains(sub) && !args.contains("--list")
                || name.equals("pipx") && Set.of("install", "upgrade", "upgrade-all", "inject", "uninject", "reinstall", "reinstall-all", "uninstall", "uninstall-all",
                        "runpip", "install-all", "pin", "unpin").contains(sub)
                || name.equals("uv") && sub.equals("tool") && Set.of("install", "upgrade", "uninstall").contains(sub2)
                || name.equals("gem") && Set.of("install", "i", "uninstall", "update", "pristine", "cleanup").contains(sub)
                || Set.of("dotnet", "deno").contains(name) && Set.of("tool", "install", "uninstall").contains(sub)
                    && (args.contains("-g") || args.contains("--global") || args.stream().anyMatch(a -> a.startsWith("--tool-path")))) {
            return Decision.ask("`" + name + " " + String.join(" ", words.subList(0, Math.min(words.size(), name.equals("uv") ? 2 : 1))) + "` installs or removes a "
                    + "program in the home folder (~/go/bin, ~/.cargo/bin, ~/.local/bin, ~/.gem), outside the repository, where it then runs as a command. Approve only if "
                    + "that is meant.");
        }
        if (name.equals("go") && sub.equals("telemetry") && words.size() > 1) {
            return Decision.ask("`go telemetry " + sub2 + "` changes go's own settings in the home folder. Approve only if that is meant.");
        }
        if (!tool || words.isEmpty()) return null;
        int at = words.get(0).equals("config") ? 1 : 0;
        boolean sets = at == 1 && at < words.size() && SETTERS.contains(words.get(at)) || at == 0 && words.get(0).equals("set") && Set.of("npm", "pnpm").contains(name)
                || name.equals("go") && words.get(0).equals("env") && args.contains("-w")
                || name.equals("conda") && at == 1 && args.stream().anyMatch(a -> Set.of("--add", "--set", "--append", "--prepend", "--remove", "--remove-key").contains(a))
                || name.equals("bundle") && at == 1 && words.size() > 2
                // poetry and pdm set with `config KEY VALUE` and remove with --unset / -d
                || Set.of("poetry", "pdm").contains(name) && at == 1 && (words.size() > 2 || args.stream().anyMatch(a -> Set.of("--unset", "-d", "--delete").contains(a)))
                || name.equals("gem") && words.get(0).equals("sources") && args.stream().anyMatch(a -> Set.of("-a", "--add", "-r", "--remove", "-c", "--clear-all").contains(a))
                || name.equals("aws") && words.get(0).equals("configure") && (words.size() == 1 || Set.of("set", "import", "sso").contains(words.get(1)));
        if (!sets) return null;
        return Decision.ask("`" + name + (python ? " -m pip" : "") + " " + String.join(" ", words.subList(0, Math.min(words.size(), at + 1))) + "` changes the tool's own settings, "
                + "kept in the home folder, where a setting can make it run a command later or fetch packages from elsewhere. Approve only if you know the setting.");
    }

    // The archive tar or jar writes: with c, r, u (or A for tar), the value of f, read from -f, --file, or the letters of the first
    // word (tar cf x.tar, jar cfm x.jar m.txt), whose letters take their values from the words after it in turn.
    private static void archive(List<String> args, String valued, List<String> targets) {
        String file = "f";
        if (args.isEmpty()) return;
        String first = args.get(0);
        boolean old = !first.startsWith("-") && first.matches("[a-zA-Z]+");
        boolean writes = args.stream().anyMatch(a -> Set.of("--create", "--append", "--update", "--concatenate", "--catenate", "--delete").contains(a)
                || a.matches("^-[a-zA-Z]*[cruA][a-zA-Z]*$") && !a.startsWith("--")) || old && first.matches(".*[cruA].*");
        if (!writes) return;
        int next = 1;
        for (int k = 0; k < args.size(); k++) {
            String a = args.get(k);
            if (k == 0 && old) {
                for (char o : a.toCharArray()) {
                    if (file.indexOf(o) >= 0 && next < args.size() && !args.get(next).equals("-")) targets.add(args.get(next));
                    if (file.indexOf(o) >= 0 || valued.indexOf(o) >= 0) next++;
                }
                k = next - 1;
                continue;
            }
            if (a.equals("--file") && k + 1 < args.size()) targets.add(args.get(++k));
            else if (a.startsWith("--file=")) targets.add(a.substring("--file=".length()));
            else if (a.startsWith("-") && !a.startsWith("--") && a.length() > 1) {
                for (int p = 1; p < a.length(); p++) {
                    char o = a.charAt(p);
                    if (file.indexOf(o) < 0 && valued.indexOf(o) < 0) continue;
                    String value = p + 1 < a.length() ? a.substring(p + 1) : k + 1 < args.size() ? args.get(++k) : "";
                    if (file.indexOf(o) >= 0 && !value.equals("-") && !value.isEmpty()) targets.add(value);
                    break;
                }
            }
        }
    }

    // The files csplit and split write: the prefix (csplit -f, else xx; split's second word, else x) and a suffix the guard reads as
    // any name. A guardrail path that starts with the prefix is refused.
    private Decision pieces(String name, List<String> args, List<String> targets, List<Decision> asks) {
        boolean csplit = name.equals("csplit");
        String prefix = csplit ? "xx" : "x";
        String valued = csplit ? "fbn" : "abClnt";
        List<String> ops = new ArrayList<>();
        boolean ended = false;
        for (int k = 0; k < args.size(); k++) {
            String a = args.get(k);
            if (ended || !a.startsWith("-") || a.equals("-")) {
                ops.add(a);
            } else if (a.equals("--")) {
                ended = true;
            } else if (a.startsWith("--")) {
                String flag = a.contains("=") ? a.substring(0, a.indexOf('=')) : a;
                String value = a.contains("=") ? a.substring(a.indexOf('=') + 1) : null;
                boolean takes = Set.of("--prefix", "--suffix-format", "--digits", "--additional-suffix", "--suffix-length", "--bytes", "--line-bytes", "--lines",
                        "--number", "--separator", "--filter").stream().anyMatch(o -> flag.length() > 4 && o.startsWith(flag));
                if (takes && value == null) value = k + 1 < args.size() ? args.get(++k) : "";
                if (flag.length() > 4 && "--prefix".startsWith(flag)) prefix = value;
                if (flag.length() > 4 && ("--suffix-format".startsWith(flag) || "--additional-suffix".startsWith(flag) || "--filter".startsWith(flag))) {
                    asks.add(Decision.ask("`" + name + " " + SafeOut.oneLine(a) + "` names its files, or runs a command, in a way the guard does not follow. Approve only if you read it."));
                }
            } else {
                for (int p = 1; p < a.length(); p++) {
                    char o = a.charAt(p);
                    if (valued.indexOf(o) < 0) continue;
                    String value = p + 1 < a.length() ? a.substring(p + 1) : k + 1 < args.size() ? args.get(++k) : "";
                    if (o == 'f' && csplit) prefix = value;
                    if (o == 'b' && csplit) asks.add(Decision.ask("`csplit -b` names its files with a format the guard does not follow. Approve only if you read it."));
                    break;
                }
            }
        }
        if (!csplit && ops.size() >= 2) prefix = ops.get(1);
        if (nearGuardrail(prefix, false)) {
            return Decision.deny("`" + name + "` writes files named `" + SafeOut.oneLine(prefix) + "` and a suffix, and a guardrail path starts with that name. Choose another prefix.");
        }
        targets.add(prefix + "00");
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
    // zip's own reading: some of its options are two letters, and these take the next word, alone or at the end of a group (-qTT cmd)
    private static final Set<String> ZIP_VALUED = Set.of("-b", "-n", "-t", "-tt", "-O", "-P", "-Z", "-s", "-ds", "-lf", "-TT", "-UN",
            "--temp-path", "--suffixes", "--from-date", "--before-date", "--output-file", "--password", "--compression-method", "--split-size",
            "--dot-size", "--logfile-path", "--unzip-command", "--unicode");

    // zip's reading of its options, as zip -so lists them: one-letter and two-letter options share a group, a two-letter one read
    // first (-qTT is -q -TT), and an option with a value takes the rest of the word, after an = or not, or else the next word
    // (-TT=cmd, -TTcmd, -Onew.zip, -O new.zip). Each option comes as its name and its value (null when it takes none).
    private static final Set<String> ZIP_TWO = Set.of("db", "dc", "dd", "dg", "ds", "du", "dv", "DF", "FF", "FI", "FS", "fd", "fz", "h2", "ll", "lf", "la", "li", "mm",
            "MM", "nw", "RE", "sp", "sv", "sb", "sc", "sd", "sf", "so", "su", "sU", "tt", "TT", "UN", "ws");
    private static final Set<String> ZIP_SHORT_VALUED = Set.of("b", "ds", "lf", "n", "O", "P", "s", "t", "tt", "TT", "UN", "Z");

    static List<String[]> zipOptions(List<String> args) {
        List<String[]> out = new ArrayList<>();
        for (int k = 0; k < args.size(); k++) {
            String a = args.get(k);
            if (a.equals("--")) break;
            if (!a.startsWith("-") || a.equals("-")) continue;
            if (a.startsWith("--")) {
                int eq = a.indexOf('=');
                String option = eq < 0 ? a : a.substring(0, eq);
                String value = eq >= 0 ? a.substring(eq + 1) : ZIP_VALUED.contains(option) ? (k + 1 < args.size() ? args.get(++k) : "") : null;
                out.add(new String[] {option, value});
                continue;
            }
            String rest = a.substring(1);
            while (!rest.isEmpty()) {
                String o = rest.length() >= 2 && ZIP_TWO.contains(rest.substring(0, 2)) ? rest.substring(0, 2) : rest.substring(0, 1);
                rest = rest.substring(o.length());
                if (ZIP_SHORT_VALUED.contains(o)) {
                    out.add(new String[] {"-" + o, !rest.isEmpty() ? rest.replaceFirst("^=", "") : k + 1 < args.size() ? args.get(++k) : ""});
                    break;
                }
                out.add(new String[] {"-" + o, null});
                if (rest.startsWith("-")) rest = rest.substring(1);
            }
        }
        return out;
    }

    static List<String> zipOperands(List<String> args) {
        List<String> out = new ArrayList<>();
        boolean ended = false;
        for (int k = 0; k < args.size(); k++) {
            String a = args.get(k);
            if (ended || !a.startsWith("-") || a.equals("-")) out.add(a);
            else if (a.equals("--")) ended = true;
            else if (ZIP_VALUED.contains(a) || a.matches("^-[A-Za-z]*(tt|TT|UN|lf|ds)$")) k++;
        }
        return out;
    }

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
        String dir = null, suffix = null, control = null;
        boolean noDir = false, tree = name.equals("mv"), makeDirs = false, ended = false, backup = false, link = name.equals("ln"), symbolic = false;
        boolean parents = false;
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
                if (flag.length() >= 3 && "--target-directory".startsWith(flag)) dir = value != null ? value : k + 1 < args.size() ? args.get(++k) : "";
                else if (flag.length() > 5 && "--no-target-directory".startsWith(flag)) noDir = true;
                else if (flag.length() > 4 && ("--recursive".startsWith(flag) || "--archive".startsWith(flag))) tree |= name.equals("cp");
                else if (flag.length() > 3 && "--parents".startsWith(flag)) parents = name.equals("cp");
                else if (flag.equals("--directory")) makeDirs = name.equals("install");
                else if (GitRules.abbrev(flag, "--link", 3) || GitRules.abbrev(flag, "--symbolic-link", 4)) {
                    link |= name.equals("cp");
                    symbolic |= flag.startsWith("--s") && (name.equals("cp") || name.equals("ln"));
                }
                else if (GitRules.abbrev(flag, "--backup", 3)) {
                    backup = true;
                    if (value != null) control = value;
                } else if (GitRules.abbrev(flag, "--suffix", 4)) {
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
                if (o == 'l' || o == 's') link |= name.equals("cp");
                if (o == 's') symbolic |= name.equals("cp") || name.equals("ln");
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
        // ln with one name makes the link in the folder the shell is in
        if (name.equals("ln") && dir == null && ops.size() == 1) dir = ".";
        if (dir == null && ops.size() < 2) return null;
        String dest = dir != null ? dir : ops.get(ops.size() - 1);
        List<String> sources = dir != null ? ops : ops.subList(0, ops.size() - 1);
        // ln, cp -l and cp -s make links, not copies: a later write to the link writes the file it was made from, so that file counts
        // as written; a symbolic link's text is read from the link's own folder too, where the system reads it
        if (link) {
            for (String s : sources) {
                List<String> readings = new ArrayList<>(List.of(s));
                String fromLink = symbolic ? fromLinkFolder(s, dest, dir != null, noDir) : null;
                if (fromLink != null) readings.add(fromLink);
                for (String r : readings) {
                    Decision d = linkedSource(name, r, tree || symbolic, targets);
                    if (d != null) return d;
                }
            }
        }
        int first = targets.size();
        Decision d = landing(name, dest, dir != null, noDir, tree, parents, sources, targets);
        if (d != null || !backup || "none".equals(backupKind(control))) return d;
        for (String t : new ArrayList<>(targets.subList(first, targets.size()))) {
            targets.add(t + ".~1~");
            if (suffix != null) {
                targets.add(t + suffix);
            } else if (!isFolder(t) && nearGuardrail(t, true)) {
                return Decision.deny("`" + name + " -b` keeps the replaced `" + SafeOut.oneLine(t) + "` under a suffix the guard cannot see (SIMPLE_BACKUP_SUFFIX), "
                        + "and a guardrail file in that folder has a name that starts with it. Give the suffix with -S, or copy without -b.");
            }
        }
        return null;
    }

    // --backup=CONTROL as coreutils reads it: a word or any start of one that names one kind (no is none). Null: cp refuses the word.
    private static String backupKind(String control) {
        if (control == null) return "existing";
        Map<String, String> kinds = Map.of("none", "none", "off", "none", "simple", "simple", "never", "simple", "existing", "existing", "nil", "existing",
                "numbered", "numbered", "t", "numbered");
        if (kinds.containsKey(control)) return kinds.get(control);
        Set<String> hits = new LinkedHashSet<>();
        kinds.forEach((word, kind) -> {
            if (!control.isEmpty() && word.startsWith(control)) hits.add(kind);
        });
        return hits.size() == 1 ? hits.iterator().next() : null;
    }

    // cp --parents puts each file at its whole name below the folder (cp --parents a/b.txt out writes out/a/b.txt).
    private Decision landing(String name, String dest, boolean dir, boolean noDir, boolean tree, boolean parents, List<String> sources, List<String> targets) {
        targets.add(dest);
        List<String> files = new ArrayList<>();
        for (String s : sources) {
            for (String b : ShellWords.braces(s)) {
                if (!FileRules.isGlob(b)) {
                    files.add(b);
                    continue;
                }
                List<Path> hits = g.files.expandGlob(ShellRules.expandHome(b));
                if (hits == null) return Decision.deny("`" + SafeOut.oneLine(s) + "` matches too many files to check.");
                hits.forEach(h -> files.add(h.toString()));
            }
        }
        boolean into = dir || !noDir && (files.size() > 1 || dest.endsWith("/") || isFolder(dest));
        for (String s : files) {
            // mv takes the files below a folder away with it: a folder that holds guardrail files (docs, docs/agent, the root) is refused
            if (name.equals("mv")) {
                String rel;
                try {
                    rel = g.files.relative(ShellRules.expandHome(s).replace('\\', '/'));
                } catch (RuntimeException e) {
                    return Decision.deny("`mv` moves `" + SafeOut.oneLine(s) + "`, a name the guard cannot read. Name the files.");
                }
                if (!rel.startsWith("..") && !g.files.isProtected(rel.replaceAll("/+$", "")) && g.files.holdsGuardrails(rel.replaceAll("/+$", ""))) {
                    return Decision.deny("`mv` takes `" + SafeOut.oneLine(rel.isEmpty() ? "." : rel) + "` away with the guardrail files below it. Move the other files by name.");
                }
            }
            String land = parents ? dest.replaceAll("/+$", "") + "/" + s.replaceAll("^/+", "") : into ? dest.replaceAll("/+$", "") + "/" + baseName(s) : dest;
            targets.add(land);
            if (!tree) continue;
            Decision d = tree(name, s, land, targets);
            if (d != null) return d;
        }
        return null;
    }

    // A name that a suffix the guard cannot see may turn into a guardrail path. cp, mv, ln and install (gnulib) take no / in a
    // suffix, so the copy stays in the folder (sameFolder): only a guardrail file there whose name starts with the name counts.
    // patch takes any suffix: any guardrail path that starts with the name counts.
    private boolean nearGuardrail(String t, boolean sameFolder) {
        List<String> names = new ArrayList<>(g.files.writeTargets(t));
        names.addAll(g.files.otherReadings(t));
        for (String rel : names) {
            if (rel.startsWith("..") || rel.isEmpty()) continue;
            int cut = rel.lastIndexOf('/');
            List<String> folders = cut < 0 ? List.of() : List.of(rel.substring(0, cut).split("/"));
            for (String glob : g.cfg.list("paths.protected")) {
                String p = Glob.normalize(glob);
                if (sameFolder && inFolder(List.of(p.split("/")), 0, folders, 0, rel.substring(cut + 1))) return true;
                if (sameFolder) continue;
                int wild = p.length();
                for (char ch : new char[] {'*', '?', '[', '{'}) if (p.indexOf(ch) >= 0) wild = Math.min(wild, p.indexOf(ch));
                if (wild == 0 || p.substring(0, wild).startsWith(rel)) return true;
            }
        }
        return false;
    }

    // Whether the pattern's parts from part on can take a file in the folders from folder on whose name is start and more.
    private static boolean inFolder(List<String> glob, int part, List<String> folders, int folder, String start) {
        if (part >= glob.size()) return false;
        String seg = glob.get(part);
        if (seg.equals("**")) {
            return part == glob.size() - 1 || inFolder(glob, part + 1, folders, folder, start) || folder < folders.size() && inFolder(glob, part, folders, folder + 1, start);
        }
        Pattern match = seg.indexOf('{') >= 0 ? null : FindRules.fnmatch(seg, false);
        if (folder < folders.size()) {
            return (match == null || match.matcher(folders.get(folder)).matches()) && inFolder(glob, part + 1, folders, folder + 1, start);
        }
        if (part != glob.size() - 1) return false;
        if (match == null) return true;
        java.util.regex.Matcher m = match.matcher(start);
        return m.matches() || m.hitEnd();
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
        if (landing.startsWith("..") || freeOutput(landing) && !g.files.holdsGuardrails(landing)) return null;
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

    // A folder a program changes file by file all the way down (gzip -r, zip -m, tar --remove-files): the root and a folder that holds
    // guardrail files are refused; the files below another folder count as written.
    private Decision walked(String name, String folder, List<String> targets) {
        if (!isFolder(folder)) return null;
        String rel;
        try {
            rel = g.files.relative(ShellRules.expandHome(folder).replace('\\', '/'));
        } catch (RuntimeException e) {
            return Decision.deny("`" + name + "` changes every file below `" + SafeOut.oneLine(folder) + "`, a folder the guard cannot read. Name the files.");
        }
        if (rel.equals("..") || rel.startsWith("../")) return null;
        if (g.files.holdsGuardrails(rel)) {
            return Decision.deny("`" + name + "` changes or removes every file below `" + SafeOut.oneLine(rel.isEmpty() ? "." : rel) + "`, which holds guardrail files. "
                    + "Name the files, or a folder of code.");
        }
        return tree(name, folder, folder, targets);
    }

    // Archivers that remove what they pack: zip -m, tar --remove-files, 7z -sdel. Each file or folder packed counts as written (the
    // files below a folder too); names the guard cannot see (read from the input or from a list file) need a person.
    private Decision packedAway(String name, List<String> args, List<String> targets, List<Decision> asks) {
        List<String> gone = new ArrayList<>();
        boolean unseen = false;
        switch (name) {
            case "zip" -> {
                if (args.stream().noneMatch(a -> a.equals("--move") || !a.startsWith("--") && a.matches("^-[A-Za-z@$]*m[A-Za-z@$]*$"))) return null;
                unseen = args.stream().anyMatch(a -> a.equals("--names-stdin") || !a.startsWith("--") && a.matches("^-[A-Za-z$]*@[A-Za-z$]*$"));
                // the words after -x and -i are patterns of files left out or taken in, up to the next option
                Set<String> patterns = new java.util.HashSet<>();
                for (int k = 0; k < args.size(); k++) {
                    if (!Set.of("-x", "-i", "--exclude", "--include").contains(args.get(k))) continue;
                    for (int j = k + 1; j < args.size() && !args.get(j).startsWith("-"); j++) patterns.add(args.get(j));
                }
                for (List<String> ops : List.of(operands(args, "bntOPZs", Set.of("--temp-path", "--suffixes", "--from-date", "--before-date", "--output-file", "--password",
                        "--compression-method", "--split-size")), zipOperands(args))) {
                    for (int k = 1; k < ops.size(); k++) if (!patterns.contains(ops.get(k))) gone.add(ops.get(k));
                }
            }
            case "tar", "gtar" -> {
                if (!args.contains("--remove-files")) return null;
                String base = "";
                boolean old = !args.isEmpty() && !args.get(0).startsWith("-") && args.get(0).matches("[a-zA-Z]+");
                String valued = "bCfgFHIKLNTVX";
                int next = 1;
                for (int k = 0; k < args.size(); k++) {
                    String a = args.get(k);
                    if (k == 0 && old) {
                        for (char o : a.toCharArray()) {
                            if (valued.indexOf(o) < 0) continue;
                            String v = next < args.size() ? args.get(next) : "";
                            if (o == 'C') base = under(base, v);
                            if (o == 'T') unseen = true;
                            next++;
                        }
                        k = next - 1;
                    } else if (a.startsWith("--")) {
                        String flag = a.contains("=") ? a.substring(0, a.indexOf('=')) : a;
                        boolean takes = Set.of("--directory", "--files-from", "--file", "--exclude", "--exclude-from", "--transform", "--xform", "--owner", "--group", "--mode",
                                "--mtime", "--newer", "--after-date", "--label", "--use-compress-program", "--to-command", "--format", "--blocking-factor", "--tape-length",
                                "--info-script", "--new-volume-script", "--checkpoint-action", "--index-file", "--suffix", "--rsh-command", "--record-size", "--level",
                                "--listed-incremental", "--strip-components", "--sparse-version", "--pax-option", "--exclude-tag", "--exclude-tag-all", "--exclude-tag-under",
                                "--newer-mtime", "--volno-file").contains(flag);
                        String v = a.contains("=") ? a.substring(a.indexOf('=') + 1) : takes && k + 1 < args.size() ? args.get(++k) : null;
                        if (flag.equals("--directory") && v != null) base = under(base, v);
                        if (flag.equals("--files-from")) unseen = true;
                    } else if (a.startsWith("-") && a.length() > 1) {
                        for (int p = 1; p < a.length(); p++) {
                            char o = a.charAt(p);
                            if (valued.indexOf(o) < 0) continue;
                            String v = p + 1 < a.length() ? a.substring(p + 1) : k + 1 < args.size() ? args.get(++k) : "";
                            if (o == 'C') base = under(base, v);
                            if (o == 'T') unseen = true;
                            break;
                        }
                    } else {
                        gone.add(under(base, a));
                    }
                }
            }
            case "7z", "7za", "7zr" -> {
                if (args.stream().noneMatch(a -> a.equals("-sdel"))) return null;
                List<String> ops = operands(args, "", Set.of());
                for (int k = 2; k < ops.size(); k++) {
                    if (ops.get(k).startsWith("@")) unseen = true;
                    else gone.add(ops.get(k));
                }
                unseen |= args.stream().anyMatch(a -> a.startsWith("-i@") || a.startsWith("-ir@"));
            }
            default -> {
                return null;
            }
        }
        if (unseen) {
            asks.add(Decision.ask("`" + name + "` removes the files it packs, here files named in its input or in a list file, which the guard does not read and may be "
                    + "guardrail files. Approve only if you know those names."));
        }
        for (String f : gone) {
            if (f.equals("-")) continue;
            targets.add(f);
            Decision d = walked(name, f, targets);
            if (d != null) return d;
        }
        return null;
    }

    // A name in the folder a command was told to work in (tar -C, git -C): an absolute name or one under ~ stands as it is.
    static String under(String base, String name) {
        if (base.isEmpty() || name.startsWith("/") || name.startsWith("~")) return name;
        return base.replaceAll("/+$", "") + "/" + name;
    }

    // A link's source: the file counts as written; a folder that holds guardrail files (the root among them) is refused, as every
    // file below it can be written through the link, and the files of another folder count as written.
    private Decision linkedSource(String name, String source, boolean folders, List<String> targets) {
        targets.add(source);
        if (!folders || !isFolder(source)) return null;
        String rel;
        try {
            rel = g.files.relative(source);
        } catch (RuntimeException e) {
            return Decision.deny("`" + name + "` makes a link to `" + SafeOut.oneLine(source) + "`, a folder the guard cannot read. Link the files by name.");
        }
        if (rel.startsWith("..")) return null;
        if (rel.isEmpty() || g.files.holdsGuardrails(rel)) {
            return Decision.deny("`" + name + "` makes a link to the folder `" + SafeOut.oneLine(rel.isEmpty() ? "." : rel) + "`, which holds guardrail files; a write through the link "
                    + "changes them. Link the files you mean by name.");
        }
        return tree(name, source, source, targets);
    }

    // The text of a symbolic link read from the folder the link is made in, as an absolute path. Null: it is absolute, or the guard
    // cannot read it.
    private String fromLinkFolder(String source, String dest, boolean intoDir, boolean noDir) {
        try {
            String text = ShellRules.expandHome(source).replace('\\', '/');
            if (Path.of(text).isAbsolute()) return null;
            Path base = g.folders.base();
            Path link = base.resolve(ShellRules.expandHome(dest).replace('\\', '/')).normalize();
            Path folder = intoDir || !noDir && Files.isDirectory(link) ? link : link.getParent();
            return folder == null ? null : folder.resolve(text).normalize().toString();
        } catch (RuntimeException e) {
            return null;
        }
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

    // The paths git rm, mv, checkout and restore change, read as git reads its words: its options from a table (a value attached
    // or in the next word, one-letter options in a group, a start of a long name), the pathspecs after --, and for checkout a
    // commit before them. Pathspec magic is read (:/x and :(top)x name x from the root), a pattern is matched as git matches it
    // (* takes a / too), and a folder that holds guardrail files is refused whole when a commit's files are taken out into it, or
    // needs a person when its uncommitted changes are thrown away. What the guard cannot read for sure needs a person too.
    private Decision gitPaths(List<String> args, List<String> targets, List<Decision> asks) {
        int at = GitRules.subcommand(args);
        if (at >= args.size() || !GIT_WRITES.contains(args.get(at))) return null;
        String sub = args.get(at);
        if (args.subList(0, at).stream().anyMatch(a -> a.equals("--icase-pathspecs") || a.equals("--glob-pathspecs"))) {
            asks.add(Decision.ask("`git " + sub + "` matches its pathspecs another way (--icase-pathspecs, --glob-pathspecs), which the guard does not follow. "
                    + "Approve only if no guardrail file can match."));
        }
        GitArgs words = gitArgs(sub, args.subList(at + 1, args.size()));
        if (words.flags().contains("pathspec-from-file")) {
            return Decision.deny("`git " + sub + " --pathspec-from-file` takes the names from a file the guard does not read. Name the files in the command.");
        }
        if (words.unknown() != null) {
            asks.add(Decision.ask("`git " + sub + " " + SafeOut.oneLine(words.unknown()) + "`: the guard does not know this option, so it cannot tell which words are files. "
                    + "Write the option out as git documents it, or approve only if no guardrail file is named."));
        }
        boolean worktree = !sub.equals("restore") || words.flags().contains("worktree") || !words.flags().contains("staged");
        List<String> all = new ArrayList<>(words.before());
        all.addAll(words.after());
        Decision d;
        if (!sub.equals("checkout")) {
            d = pathspecs(sub, all, words.source() != null, worktree, targets, asks);
        } else if (words.dashes()) {
            if (words.before().size() > 1) asks.add(Decision.ask("`git checkout` names more than one commit before --, which git does not take. Name one commit."));
            d = pathspecs(sub, words.after(), !words.before().isEmpty(), true, targets, asks);
        } else {
            // without --, the first word is a commit when git finds one by that name, and a pathspec when not: both are read
            d = pathspecs(sub, words.before(), false, true, targets, asks);
            if (d == null && !words.before().isEmpty()) d = pathspecs(sub, words.before().subList(1, words.before().size()), true, true, targets, asks);
        }
        if (d != null) return d;
        if (sub.equals("mv") && all.size() >= 2) {
            List<String> moved = new ArrayList<>(List.of("--"));
            moved.addAll(all);
            return landing("mv", moved, targets);
        }
        return null;
    }

    private Decision pathspecs(String sub, List<String> given, boolean source, boolean worktree, List<String> targets, List<Decision> asks) {
        // git reads a backslash in a pathspec as an escape (AGENTS\.md is AGENTS.md): both readings are checked
        List<String> specs = new ArrayList<>(given);
        for (String p : given) if (p.indexOf('\\') >= 0) specs.add(p.replaceAll("\\\\(.)", "$1"));
        specs.stream().filter(p -> !p.startsWith(":")).forEach(targets::add);
        // git takes pathspecs that only leave files out as the whole folder less those files
        if (worktree && !specs.isEmpty() && specs.stream().allMatch(p -> p.startsWith(":") && magic(p) == null)) {
            return Decision.deny("`git " + sub + " " + SafeOut.oneLine(String.join(" ", specs)) + "` only leaves files out, so git takes every other file, guardrail files too. Name the files you mean.");
        }
        for (String p : specs) {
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
            if (!isFolder(path)) continue;
            String rel = g.files.relative(path);
            boolean guarded = g.files.holdsGuardrails(rel);
            if (sub.equals("rm") || sub.equals("mv") || source) {
                if (guarded) return Decision.deny("`git " + sub + "` of the folder `" + SafeOut.oneLine(p) + "` takes the guardrail files below it too. Name the files you mean.");
                Decision d = tree("git " + sub, path, path, targets);
                if (d != null) return d;
            } else if (guarded && worktree) {
                asks.add(Decision.ask("`git " + sub + " " + SafeOut.oneLine(p) + "` throws away the uncommitted changes of every file in `" + SafeOut.oneLine(rel.isEmpty() ? "." : rel)
                        + "`, guardrail files too, which a person may have changed. Approve only if that is meant, or name the files."));
            }
        }
        return null;
    }

    private static final Set<String> CLONE_VALUED = Set.of("-o", "--origin", "-u", "--upload-pack", "--reference", "--reference-if-able", "--depth", "-c", "--config",
            "-j", "--jobs", "--filter", "--shallow-since", "--shallow-exclude", "--server-option", "--bundle-uri", "--branch", "--revision");

    // A folder as an absolute name, read from the folder the command runs in: a relative ./.git/config would also be read from the
    // other folders of the line, the root among them.
    private String here(String folder) {
        try {
            return g.folders.base().resolve(ShellRules.expandHome(folder).replace('\\', '/')).normalize().toString().replace('\\', '/');
        } catch (RuntimeException e) {
            return folder;
        }
    }

    // The folder git clone makes when none is named: the last part of the source, less /.git and .git.
    private String cloneFolder(String source) {
        String s = source.replace('\\', '/').replaceAll("/+$", "").replaceAll("/\\.git$", "").replaceAll("\\.git$", "");
        if (s.isEmpty() || s.equals(".") || s.equals("..")) {
            try {
                java.nio.file.Path p = g.folders.base().resolve(s.isEmpty() ? "." : s).normalize().getFileName();
                return p == null ? "." : p.toString();
            } catch (RuntimeException e) {
                return ".";
            }
        }
        int cut = Math.max(s.lastIndexOf('/'), s.lastIndexOf(':'));
        return s.substring(cut + 1);
    }

    // What other git commands write: the --output of diff, log and show, the folder of format-patch -o, the file of bundle create and
    // archive -o, the folder of init and the file merge-file merges into. Those that write the whole tree (reset --keep or --merge,
    // read-tree -u, checkout-index -a or -f) or the index from what the guard cannot read (update-index --cacheinfo) need a person.
    private void gitWrites(List<String> args, List<String> targets, List<Decision> asks) {
        int at = GitRules.subcommand(args);
        if (at >= args.size()) return;
        String sub = args.get(at);
        List<String> rest = args.subList(at + 1, args.size());
        boolean folder = sub.equals("format-patch");
        String base = "";
        for (int k = 0; k + 1 < at; k++) if (args.get(k).equals("-C")) base = under(base, args.get(++k));
        List<String> ops = new ArrayList<>();
        boolean ended = false;
        for (int k = 0; k < rest.size(); k++) {
            String a = rest.get(k);
            if (ended || !a.startsWith("-") || a.equals("-")) {
                ops.add(a);
                continue;
            }
            if (a.equals("--")) {
                ended = true;
                continue;
            }
            String flag = a.contains("=") ? a.substring(0, a.indexOf('=')) : a;
            String value = a.contains("=") ? a.substring(a.indexOf('=') + 1) : null;
            boolean separate = flag.length() > 4 && "--separate-git-dir".startsWith(flag) && (sub.equals("init") || sub.equals("clone"));
            boolean output = flag.length() >= 3 && ("--output".startsWith(flag) || "--output-directory".startsWith(flag)) || separate;
            // -o alone or in a group of one-letter options (format-patch -ko DIR, archive -vo FILE): the rest of the word or the next word
            boolean shortOut = (sub.equals("archive") || sub.equals("format-patch")) && a.matches("^-[a-zA-Z0-9]*o.*$") && !a.startsWith("--");
            if (shortOut) value = a.indexOf('o') + 1 < a.length() ? a.substring(a.indexOf('o') + 1) : k + 1 < rest.size() ? rest.get(++k) : "";
            else if (output && value == null) value = k + 1 < rest.size() ? rest.get(++k) : "";
            if (separate) targets.add(under(base, value) + "/config");
            else if (output || shortOut) targets.add(folder ? value + "/0001-x.patch" : value);
            else if (Set.of("--template", "-L", "-b", "--initial-branch", "--object-format", "--ref-format", "--format", "--prefix", "--remote", "--exec", "--marker-size")
                    .contains(a) && k + 1 < rest.size() && !sub.equals("format-patch")) k++;
            else if (sub.equals("clone") && CLONE_VALUED.contains(a) && k + 1 < rest.size()) k++;
            else if (sub.equals("maintenance") && a.equals("--config-file") && k + 1 < rest.size()) k++;
        }
        // read again with no option taking a value: a word read as another option's value (-b and -L take one only for some
        // commands: git diff -b --output X) is not to hide the file --output writes
        for (int k = 0; k < rest.size(); k++) {
            String a = rest.get(k);
            if (a.equals("--")) break;
            String flag = a.contains("=") ? a.substring(0, a.indexOf('=')) : a;
            boolean output = a.startsWith("--") && flag.length() >= 3 && ("--output".startsWith(flag) || "--output-directory".startsWith(flag));
            boolean shortOut = (sub.equals("archive") || sub.equals("format-patch")) && a.matches("^-[a-zA-Z0-9]*o.*$") && !a.startsWith("--");
            if (!output && !shortOut) continue;
            String value = shortOut ? (a.indexOf('o') + 1 < a.length() ? a.substring(a.indexOf('o') + 1) : k + 1 < rest.size() ? rest.get(k + 1) : "")
                    : a.contains("=") ? a.substring(a.indexOf('=') + 1) : k + 1 < rest.size() ? rest.get(k + 1) : "";
            if (!value.isEmpty()) targets.add(folder ? value + "/0001-x.patch" : value);
        }
        boolean whole = switch (sub) {
            case "reset" -> rest.stream().anyMatch(a -> a.equals("--keep") || a.equals("--merge") || a.equals("--hard"));
            case "read-tree" -> rest.stream().anyMatch(a -> a.equals("-u") || a.matches("^-[a-z]*u[a-z]*$") && !a.startsWith("--"));
            case "checkout-index" -> rest.stream().anyMatch(a -> Set.of("-a", "--all", "-f", "--force", "--stdin", "-u").contains(a) || a.startsWith("--prefix") || a.matches("^-[a-z]*[af][a-z]*$"));
            case "update-index" -> rest.stream().anyMatch(a -> a.startsWith("--cacheinfo") || a.equals("--index-info"));
            default -> false;
        };
        if (whole) {
            asks.add(Decision.ask("`git " + sub + " " + SafeOut.oneLine(String.join(" ", rest)) + "` writes files the guard cannot list (the whole tree, or the index from names it does not read), "
                    + "guardrail files among them. Approve only if that is meant."));
        }
        if (sub.equals("checkout-index")) targets.addAll(ops);
        // init and clone write the git folder of their folder (the one they run in, or -C's): the repository's own, the home folder's,
        // or one in code outside the task; maintenance register and start write the settings of the user (~/.gitconfig) or --config-file
        if (sub.equals("init")) targets.add(here(under(base, ops.isEmpty() ? "." : ops.get(0))) + "/.git/config");
        if (sub.equals("clone") && !ops.isEmpty()) targets.add(here(under(base, ops.size() >= 2 ? ops.get(1) : cloneFolder(ops.get(0)))) + "/.git/config");
        if (sub.equals("maintenance") && !ops.isEmpty() && Set.of("register", "unregister", "start", "stop").contains(ops.get(0))) {
            String file = "~/.gitconfig";
            for (int k = 0; k < rest.size(); k++) {
                if (rest.get(k).equals("--config-file") && k + 1 < rest.size()) file = rest.get(k + 1);
                else if (rest.get(k).startsWith("--config-file=")) file = rest.get(k).substring("--config-file=".length());
            }
            targets.add(under(base, file));
            targets.add(here(under(base, ".")) + "/.git/config");
        }
        if (sub.equals("bundle") && ops.size() >= 2 && ops.get(0).equals("create")) targets.add(ops.get(1));
        if (sub.equals("merge-file") && !ops.isEmpty() && rest.stream().noneMatch(a -> a.equals("-p") || a.equals("--stdout"))) targets.add(ops.get(0));
    }

    record GitArgs(List<String> before, List<String> after, boolean dashes, Set<String> flags, Map<String, String> values, String unknown) {
        String source() {
            return values.get("source");
        }
    }

    // The options of git rm, mv, restore and checkout (git 2.43): a name that ends in = takes a value, attached or as the next word;
    // one that ends in ? takes one only after =. The one-letter options, which group (-qf), are read as the long name after the colon.
    private static final Map<String, List<String>> GIT_LONG = Map.of(
            "rm", List.of("force", "dry-run", "cached", "ignore-unmatch", "sparse", "quiet", "pathspec-from-file=", "pathspec-file-nul"),
            "mv", List.of("force", "dry-run", "verbose", "sparse"),
            "restore", List.of("source=", "patch", "worktree", "staged", "quiet", "progress", "no-progress", "ours", "theirs", "merge", "conflict=", "ignore-unmerged",
                    "ignore-skip-worktree-bits", "recurse-submodules?", "no-recurse-submodules", "overlay", "no-overlay", "pathspec-from-file=", "pathspec-file-nul",
                    "unified=", "inter-hunk-context="),
            "checkout", List.of("quiet", "progress", "no-progress", "force", "ours", "theirs", "track?", "no-track", "guess", "no-guess", "detach", "orphan=",
                    "ignore-skip-worktree-bits", "merge", "conflict=", "patch", "ignore-other-worktrees", "overwrite-ignore", "no-overwrite-ignore", "recurse-submodules?",
                    "no-recurse-submodules", "overlay", "no-overlay", "pathspec-from-file=", "pathspec-file-nul", "unified=", "inter-hunk-context="));
    private static final Map<String, String> GIT_SHORT = Map.of(
            "rm", "f:force n:dry-run r:r q:quiet",
            "mv", "f:force k:k n:dry-run v:verbose",
            "restore", "s:source= p:patch W:worktree S:staged q:quiet m:merge U:unified=",
            "checkout", "q:quiet f:force 2:ours 3:theirs b:b= B:B= t:track? l:l d:detach m:merge p:patch U:unified=");

    private static GitArgs gitArgs(String sub, List<String> rest) {
        return gitArgs(GIT_LONG.get(sub), GIT_SHORT.get(sub), rest);
    }

    // A git command's words read with its table of options (as GIT_LONG and GIT_SHORT give them).
    static GitArgs gitArgs(List<String> longs, String shortTable, List<String> rest) {
        Map<Character, String> shorts = new java.util.HashMap<>();
        for (String s : shortTable.split(" ")) if (s.length() > 2) shorts.put(s.charAt(0), s.substring(2));
        List<String> before = new ArrayList<>(), after = new ArrayList<>();
        Set<String> flags = new LinkedHashSet<>();
        Map<String, String> values = new java.util.HashMap<>();
        String unknown = null;
        boolean dashes = false;
        for (int k = 0; k < rest.size(); k++) {
            String a = rest.get(k);
            if (dashes) {
                after.add(a);
            } else if (a.equals("--")) {
                dashes = true;
            } else if (!a.startsWith("-") || a.equals("-")) {
                before.add(a);
            } else if (a.startsWith("--")) {
                String flag = a.contains("=") ? a.substring(2, a.indexOf('=')) : a.substring(2);
                String value = a.contains("=") ? a.substring(a.indexOf('=') + 1) : null;
                String option = longName(longs, flag);
                boolean negated = false;
                if (option == null && flag.startsWith("no-")) {
                    option = longName(longs, flag.substring(3));
                    negated = option != null;
                }
                boolean takes = option != null && option.endsWith("=");
                if (option == null || negated && takes || value != null && !takes && !option.endsWith("?")) {
                    unknown = a;
                    continue;
                }
                String name = option.replaceAll("[=?]$", "");
                if (takes && value == null) value = k + 1 < rest.size() ? rest.get(++k) : "";
                if (negated) flags.remove(name);
                else flags.add(name);
                if (value != null) values.put(name, value);
            } else {
                for (int p = 1; p < a.length(); p++) {
                    String option = shorts.get(a.charAt(p));
                    if (option == null) {
                        unknown = a;
                        break;
                    }
                    String name = option.replaceAll("[=?]$", ""), value = null;
                    if (option.endsWith("=")) value = p + 1 < a.length() ? a.substring(p + 1) : k + 1 < rest.size() ? rest.get(++k) : "";
                    else if (option.endsWith("?") && p + 1 < a.length()) value = a.substring(p + 1);
                    flags.add(name);
                    if (value != null) values.put(name, value);
                    if (value != null) break;
                }
            }
        }
        return new GitArgs(before, after, dashes, flags, values, unknown);
    }

    // A long option as git takes it: its whole name, or a start of it that fits no other. Null: unknown, or a start of more than one.
    private static String longName(List<String> longs, String flag) {
        String hit = null;
        int hits = 0;
        for (String o : longs) {
            String name = o.replaceAll("[=?]$", "");
            if (name.equals(flag)) return o;
            if (!flag.isEmpty() && name.startsWith(flag)) {
                hit = o;
                hits++;
            }
        }
        return hits == 1 ? hit : null;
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

    // unzip -l, -p, -t, -v, -z and -Z list, print or test and write nothing. The password of -P and the folder of -d are values,
    // the rest of the word or the next word (unzip -o -Psecret extracts), and so are the names after -x.
    private static boolean unzipLists(List<String> args) {
        for (int k = 0; k < args.size(); k++) {
            String a = args.get(k);
            if (a.equals("-x")) break;
            if (!a.startsWith("-") || a.equals("-") || a.startsWith("--")) continue;
            for (int p = 1; p < a.length(); p++) {
                char o = a.charAt(p);
                if (o == 'P' || o == 'd') {
                    if (p + 1 == a.length()) k++;
                    break;
                }
                if (o == 'x') break;
                if ("lptvzZ".indexOf(o) >= 0) return true;
            }
        }
        return false;
    }

    Decision patchOrArchive(ShellCommand c) {
        String name = c.name();
        List<String> args = c.args();
        String first = c.firstArg();
        if (name.equals("git")) {
            int at = GitRules.subcommand(args);
            String sub = at < args.size() ? args.get(at) : "";
            return sub.equals("apply") || sub.equals("am") ? patch("git " + sub, args.subList(at + 1, args.size()), c.stdin()) : null;
        }
        if (name.equals("patch")) return patch(name, args, c.stdin());
        boolean extract = switch (name) {
            case "tar", "bsdtar" -> first.matches("^-?[a-zA-Z]*x[a-zA-Z]*$") || args.stream().anyMatch(a -> a.equals("--extract") || a.equals("--get") || a.matches("^-[a-zA-Z]*x[a-zA-Z]*$"));
            case "unzip" -> !unzipLists(args);
            case "7z", "7za" -> first.equals("x") || first.equals("e");
            case "jar" -> first.matches("^-?[a-zA-Z]*x[a-zA-Z]*$") || args.contains("--extract");
            case "cpio" -> args.stream().anyMatch(a -> a.equals("--extract") || a.matches("^-[a-zA-Z]*i[a-zA-Z]*$"));
            default -> false;
        };
        if (!extract) return null;
        boolean absolute = switch (name) {
            case "tar", "bsdtar" -> args.stream().anyMatch(a -> a.equals("--absolute-names") || a.matches("^-[a-zA-Z]*P[a-zA-Z]*$"))
                    || !first.startsWith("-") && first.matches("[a-zA-Z]*P[a-zA-Z]*");
            case "unzip" -> args.stream().anyMatch(a -> a.matches("^-[a-zA-Z:^]*:.*$"));
            case "cpio" -> args.stream().anyMatch(a -> a.equals("--no-absolute-filenames")) ? false : args.stream().anyMatch(a -> a.equals("--absolute-filenames"));
            default -> false;
        };
        if (absolute) {
            return Decision.ask("`" + name + "` unpacks with the names in the archive kept whole (" + (name.equals("unzip") ? "-:" : "-P") + "), so a member named /home/... or "
                    + "../.github/... lands there, wherever the folder it unpacks into is. Approve only if you know what the archive holds.");
        }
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
        if (outsideTheProject(dest)) {
            return Decision.ask("`" + name + "` unpacks files the guard cannot list into `" + SafeOut.oneLine(dest) + "`, outside the repository and the folders for "
                    + "temporary files, where programs keep their settings (~/.bashrc, ~/.gitconfig). Approve only if you know what it holds.");
        }
        String rel = g.files.relative(ShellRules.expandHome(dest));
        if (rel.startsWith("..") || freeOutput(rel) || Glob.any(g.cfg.list("paths.agentWritable"), rel + "/x")) return null;
        return Decision.ask("`" + name + "` unpacks files the guard cannot list into `" + SafeOut.oneLine(dest) + "`. Approve only if nothing lands outside the task scope or on a guardrail file.");
    }

    // GNU patch: [options] [originalfile [patchfile]], the patch on its input unless -i names it; -p strips parts of each name, and
    // without -p it takes the last part alone; -d changes folder; -o and -r write files of their own; -B, -Y and -z name backups.
    // git apply and git am: the patch files, -p, --directory. A patch the guard cannot read, or one an earlier command of the same
    // line writes, is not taken as the one that runs.
    private static final String PATCH_VALUED = "BdDFgioprVxYz";

    // stdin: the file the shell gives the command to read (< FILE), the patch when no patch file is named or it is -
    private Decision patch(String what, List<String> rest, String stdin) {
        boolean git = what.startsWith("git ");
        // git apply --check, --stat, --numstat and --summary and patch --dry-run only report, unless the word is the value of another
        // option (git apply --exclude --check, patch -B --dry-run) or git apply is told to apply after all (--apply, --no-check)
        boolean report = false, applies = false;
        Integer strip = null;
        String dir = "", backup = null, baseBackup = null, suffix = null;
        List<String> inputs = new ArrayList<>(), outputs = new ArrayList<>(), positional = new ArrayList<>();
        boolean ended = false, unknownStrip = false, backups = false, noMismatch = false;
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
            if (!git && !a.startsWith("--") && a.substring(1).matches("[^" + PATCH_VALUED + "]*b.*")) backups = true;
            if (a.startsWith("--")) {
                String flag = a.contains("=") ? a.substring(0, a.indexOf('=')) : a;
                String value = a.contains("=") ? a.substring(a.indexOf('=') + 1) : null;
                backups |= flag.equals("--backup");
                report |= git ? what.equals("git apply") && Set.of("--check", "--stat", "--numstat", "--summary").contains(flag) : flag.equals("--dry-run");
                applies |= git && (GitRules.abbrev(flag, "--apply", 4) || flag.startsWith("--no-"));
                noMismatch |= GitRules.abbrev(flag, "--no-backup-if-mismatch", 6) || GitRules.abbrev(flag, "--posix", 3);
                boolean takes = GitRules.abbrev(flag, "--directory", 3) || GitRules.abbrev(flag, "--strip", 3)
                        || !git && (GitRules.abbrev(flag, "--input", 3) || GitRules.abbrev(flag, "--output", 3) || GitRules.abbrev(flag, "--reject-file", 3)
                                || GitRules.abbrev(flag, "--prefix", 3) || GitRules.abbrev(flag, "--basename-prefix", 3) || GitRules.abbrev(flag, "--suffix", 3))
                        || git && GitRules.abbrev(flag, "--build-fake-ancestor", 3);
                if (!takes) {
                    if (value == null && (git ? List.of("--include", "--exclude", "--whitespace", "--patch-format", "--resolvemsg", "--quoted-cr")
                            : List.of("--ifdef", "--fuzz", "--get", "--version-control", "--debug", "--quoting-style", "--reject-format", "--read-only"))
                            .stream().anyMatch(v -> GitRules.abbrev(flag, v, 3))) k++;
                    continue;
                }
                if (value == null) value = k + 1 < rest.size() ? rest.get(++k) : "";
                if (GitRules.abbrev(flag, "--directory", 3)) dir = value;
                else if (GitRules.abbrev(flag, "--strip", 3)) {
                    strip = value.matches("\\d{1,4}") ? Integer.valueOf(value) : null;
                    unknownStrip |= strip == null;
                } else if (GitRules.abbrev(flag, "--input", 3)) inputs.add(value);
                else if (GitRules.abbrev(flag, "--basename-prefix", 3)) baseBackup = value;
                else if (GitRules.abbrev(flag, "--prefix", 3)) backup = value;
                else if (GitRules.abbrev(flag, "--suffix", 3)) suffix = value;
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
        if (report && !applies) return null;
        if (unknownStrip) return Decision.deny("`" + what + "` strips a number of folders from the names that the guard cannot read. Give -p a plain number.");
        List<String> files = new ArrayList<>(inputs);
        files.addAll(positional);
        if (!git) outputs.addAll(positional);
        // patch reads its patch from the -i file, else the second name, else its input; git apply and git am read theirs from
        // the files named, else from their input; - names the input
        boolean fromInput = git ? files.isEmpty() : inputs.isEmpty() && positional.size() < 2;
        if (stdin != null && (fromInput || files.contains("-"))) {
            files.replaceAll(f -> f.equals("-") ? stdin : f);
            if (fromInput) files.add(stdin);
        }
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
        // GNU patch keeps a copy of a file it changes with -b, and by default also when a hunk applies at an offset; the copy's
        // suffix is .orig, -z, or SIMPLE_BACKUP_SUFFIX, which the guard cannot see and which may hold a /.
        boolean copies = !git && (backups || !noMismatch);
        for (String n : names) {
            if (n.isEmpty()) continue;
            String t = prefix + n;
            changed.add(t);
            if (backup != null) changed.add(backup + t);
            if (baseBackup != null) changed.add(t.contains("/") ? t.substring(0, t.lastIndexOf('/') + 1) + baseBackup + baseName(t) : baseBackup + t);
            if (suffix != null) changed.add(t + suffix);
            if (!copies) continue;
            changed.addAll(List.of(t + ".orig", t + "~", t + ".~1~"));
            if (suffix == null && !ShellRules.filledIn(t) && nearGuardrail(t, false)) {
                return Decision.deny("`" + what + "` may keep a copy of `" + SafeOut.oneLine(t) + "` under a suffix the guard cannot see (SIMPLE_BACKUP_SUFFIX), and a guardrail "
                        + "path starts with that name. Give the suffix with -z, or add --no-backup-if-mismatch without -b.");
            }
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
        if (d.denied()) return d;
        String hidden = Stream.of(List.of(dir), files, outputs).flatMap(List::stream).filter(ShellRules::filledIn).findFirst().orElse(null);
        if (hidden != null) return filledIn(what, hidden);
        if (!unread) return d;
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

    // sed as GNU sed reads its words (options anywhere, a start of a long name): the scripts (-e, or the first word), the files, and
    // -i with the suffix of the copy it keeps, where each * is the file's name. A script's w, W and s///w write files; e and s///e
    // run commands, and a script from a file (-f) or one the guard cannot read through needs a person.
    private static final List<String> SED_LONG = List.of("expression=", "file=", "in-place?", "line-length=", "quiet", "silent", "regexp-extended", "separate",
            "unbuffered", "null-data", "zero-terminated", "posix", "debug", "sandbox", "follow-symlinks", "binary", "help", "version");

    private void sed(List<String> args, List<String> targets, List<Decision> asks) {
        List<String> scripts = new ArrayList<>(), files = new ArrayList<>();
        String suffix = null, unknown = null;
        boolean inPlace = false, fromFile = false, ended = false;
        for (int k = 0; k < args.size(); k++) {
            String a = args.get(k);
            if (ended || !a.startsWith("-") || a.equals("-")) {
                files.add(a);
            } else if (a.equals("--")) {
                ended = true;
            } else if (a.startsWith("--")) {
                String flag = a.contains("=") ? a.substring(2, a.indexOf('=')) : a.substring(2);
                String value = a.contains("=") ? a.substring(a.indexOf('=') + 1) : null;
                String option = longName(SED_LONG, flag);
                if (option == null) {
                    unknown = a;
                    continue;
                }
                if (option.endsWith("=") && value == null) value = k + 1 < args.size() ? args.get(++k) : "";
                if (option.equals("expression=")) scripts.add(value);
                fromFile |= option.equals("file=");
                if (option.equals("in-place?")) {
                    inPlace = true;
                    suffix = value;
                }
            } else {
                for (int p = 1; p < a.length(); p++) {
                    char o = a.charAt(p);
                    if ("nrEsuzb".indexOf(o) >= 0) continue;
                    if (o == 'i') {
                        inPlace = true;
                        suffix = p + 1 < a.length() ? a.substring(p + 1) : null;
                    } else if ("efl".indexOf(o) >= 0) {
                        String value = p + 1 < a.length() ? a.substring(p + 1) : k + 1 < args.size() ? args.get(++k) : "";
                        if (o == 'e') scripts.add(value);
                        fromFile |= o == 'f';
                    } else {
                        unknown = a;
                    }
                    break;
                }
            }
        }
        if (scripts.isEmpty() && !fromFile && !files.isEmpty()) scripts.add(files.remove(0));
        if (unknown != null) asks.add(Decision.ask("`sed " + SafeOut.oneLine(unknown) + "`: the guard does not know this option, so it cannot tell the script from the files. Approve only if you read the command."));
        if (fromFile) asks.add(Decision.ask("`sed -f` runs a script from a file the guard does not read; it may write files (w) or run commands (e). Approve only if you read the script."));
        for (String script : scripts) {
            List<String> writes = sedWrites(script);
            if (writes == null) {
                asks.add(Decision.ask("`sed` runs a script that writes files or runs commands (w, e, s///w, s///e), or one the guard cannot read through (`" + ShellRules.brief(script)
                        + "`). Approve only if you read it."));
            } else {
                targets.addAll(writes);
            }
        }
        if (!inPlace) return;
        for (String f : files) {
            if (f.equals("-")) continue;
            targets.add(f);
            if (suffix != null && !suffix.isEmpty()) targets.addAll(copies(f, suffix));
        }
    }

    // The names a backup suffix gives a file: with a *, the * is the file's name (as given, or its last part) and the copy may be
    // put in the file's folder or where the command runs; without one, the name and the suffix.
    private static List<String> copies(String file, String suffix) {
        if (!suffix.contains("*")) return List.of(file + suffix);
        String base = baseName(file), folder = file.contains("/") ? file.substring(0, file.lastIndexOf('/') + 1) : "";
        Set<String> out = new LinkedHashSet<>();
        for (String name : List.of(base, file)) {
            String copy = suffix.replace("*", name);
            out.add(copy);
            out.add(folder + copy);
        }
        return new ArrayList<>(out);
    }

    // The files a sed script writes (w, W, s///w), read command by command as GNU sed (and busybox sed) reads them: a delimiter
    // inside a bracket expression of a regex ([/], []/], [[:alpha:]/]) does not end it. Null: the script runs commands (e, s///e),
    // the guard cannot read it through, or a # after a command on its line may hide what follows from one reading but not another.
    static List<String> sedWrites(String s) {
        List<String> writes = new ArrayList<>();
        int i = 0, n = s.length();
        boolean lineStart = true;
        while (i < n) {
            char c = s.charAt(i);
            if (c == '\n') {
                lineStart = true;
                i++;
                continue;
            }
            if (Character.isWhitespace(c)) {
                i++;
                continue;
            }
            if (c == ';' || c == '}') {
                lineStart = false;
                i++;
                continue;
            }
            if (c == '#') {
                if (!lineStart) return null;
                i = lineEnd(s, i);
                continue;
            }
            lineStart = false;
            i = sedAddress(s, i);
            if (i >= 0) i = blanks(s, i);
            if (i >= 0 && i < n && s.charAt(i) == ',') {
                i = blanks(s, i + 1);
                if (i < n && (s.charAt(i) == '+' || s.charAt(i) == '~')) i++;
                i = sedAddress(s, i);
            }
            if (i < 0) return null;
            while (i < n && (s.charAt(i) == '!' || s.charAt(i) == ' ' || s.charAt(i) == '\t')) i++;
            if (i >= n) return null;
            char cmd = s.charAt(i++);
            switch (cmd) {
                case '{' -> {
                    continue;
                }
                case 's', 'y' -> {
                    if (i >= n || s.charAt(i) == '\n' || s.charAt(i) == '\\') return null;
                    char d = s.charAt(i);
                    i = delimited(s, cmd == 's' ? regexEnd(s, i + 1, d) : delimited(s, i + 1, d), d);
                    if (i < 0) return null;
                    while (cmd == 's' && i < n && "gpiImMe0123456789w".indexOf(s.charAt(i)) >= 0) {
                        if (s.charAt(i) == 'e') return null;
                        if (s.charAt(i) == 'w') {
                            int end = lineEnd(s, i);
                            writes.add(s.substring(i + 1, end).strip());
                            i = end;
                            break;
                        }
                        i++;
                    }
                }
                case 'a', 'i', 'c', 'r', 'R' -> i = lineEnd(s, i);
                case 'w', 'W' -> {
                    int end = lineEnd(s, i);
                    writes.add(s.substring(i, end).strip());
                    i = end;
                }
                case ':', 'b', 't', 'T', 'v' -> {
                    i = blanks(s, i);
                    while (i < n && s.charAt(i) != ';' && !Character.isWhitespace(s.charAt(i))) i++;
                }
                case 'q', 'Q', 'l', 'L' -> {
                    i = blanks(s, i);
                    while (i < n && Character.isDigit(s.charAt(i))) i++;
                }
                case 'e' -> {
                    return null;
                }
                default -> {
                    if ("=dDgGhHnNpPxzF".indexOf(cmd) < 0) return null;
                }
            }
            i = blanks(s, i);
            if (i < n && ";\n}#".indexOf(s.charAt(i)) < 0) return null;
        }
        return writes;
    }

    // An address: a line number (first~step), $, /regex/ or \cregexc with I or M after it. -1: the guard cannot read it.
    private static int sedAddress(String s, int i) {
        int n = s.length();
        if (i >= n) return i;
        char c = s.charAt(i);
        if (Character.isDigit(c)) {
            while (i < n && (Character.isDigit(s.charAt(i)) || s.charAt(i) == '~')) i++;
            return i;
        }
        if (c == '$') return i + 1;
        if (c != '/' && c != '\\') return i;
        if (c == '\\' && i + 1 >= n) return -1;
        int end = c == '/' ? regexEnd(s, i + 1, '/') : regexEnd(s, i + 2, s.charAt(i + 1));
        while (end >= 0 && end < n && (s.charAt(end) == 'I' || s.charAt(end) == 'M')) end++;
        return end;
    }

    // The place after the delimiter that ends the text from i on (a backslash takes the sign after it). -1: none ends it.
    private static int delimited(String s, int i, char d) {
        if (i < 0) return -1;
        for (int k = i; k < s.length(); k++) {
            char c = s.charAt(k);
            if (c == '\\') k++;
            else if (c == d) return k + 1;
            else if (c == '\n') return -1;
        }
        return -1;
    }

    // As delimited, for a regex: a bracket expression is read whole ([ then ^, then ] as a plain sign, [:class:], up to ]).
    private static int regexEnd(String s, int i, char d) {
        if (i < 0) return -1;
        for (int k = i; k < s.length(); k++) {
            char c = s.charAt(k);
            if (c == '\\') {
                k++;
            } else if (c == d) {
                return k + 1;
            } else if (c == '\n') {
                return -1;
            } else if (c == '[') {
                k = bracketEnd(s, k);
                if (k < 0) return -1;
            }
        }
        return -1;
    }

    private static int bracketEnd(String s, int open) {
        int k = open + 1;
        if (k < s.length() && s.charAt(k) == '^') k++;
        if (k < s.length() && s.charAt(k) == ']') k++;
        for (; k < s.length(); k++) {
            char c = s.charAt(k);
            if (c == '\n') return -1;
            if (c == ']') return k;
            if (c == '[' && k + 1 < s.length() && ":.=".indexOf(s.charAt(k + 1)) >= 0) {
                int close = s.indexOf(s.charAt(k + 1) + "]", k + 2);
                if (close < 0) return -1;
                k = close + 1;
            }
        }
        return -1;
    }

    private static int lineEnd(String s, int i) {
        int end = s.indexOf('\n', i);
        return end < 0 ? s.length() : end;
    }

    private static int blanks(String s, int i) {
        while (i >= 0 && i < s.length() && (s.charAt(i) == ' ' || s.charAt(i) == '\t')) i++;
        return i;
    }

    // perl -i: the files are written, and -i.bak (or -i'old/*') keeps a copy of each under that name. The word after -e is code.
    private void perlInPlace(List<String> args, List<String> targets) {
        String ext = null;
        List<String> files = new ArrayList<>();
        for (int k = 0; k < args.size(); k++) {
            String a = args.get(k);
            if (a.startsWith("--") || !a.startsWith("-")) {
                if (!a.startsWith("-")) files.add(a);
                continue;
            }
            for (int p = 1; p < a.length(); p++) {
                char o = a.charAt(p);
                if (o == 'i') {
                    ext = a.substring(p + 1);
                    break;
                }
                if ((o == 'e' || o == 'E') && p + 1 == a.length()) k++;
                if ("eEIMmxCdDV".indexOf(o) >= 0) break;
            }
        }
        if (ext == null) return;
        for (String f : files) {
            targets.add(f);
            if (!ext.isEmpty()) targets.addAll(copies(f, ext));
        }
    }

    // awk, gawk, mawk: the program (-e, or the first word that is no option) may write files (print > f, -i inplace), run commands
    // (system, |) or read them (getline); a program from a file (-f) or an option the guard does not know needs a person.
    private static final Set<String> AWKS = Set.of("awk", "gawk", "mawk", "nawk");

    private void awk(List<String> args, List<String> targets, List<Decision> asks) {
        List<String> programs = new ArrayList<>();
        String unknown = null;
        boolean fromFile = false, inPlace = false;
        int k = 0;
        for (; k < args.size(); k++) {
            String a = args.get(k);
            if (a.equals("--")) {
                k++;
                break;
            }
            if (!a.startsWith("-") || a.equals("-")) break;
            String flag = a.startsWith("--") ? (a.contains("=") ? a.substring(0, a.indexOf('=')) : a) : a.substring(0, 2);
            String value = a.startsWith("--") ? (a.contains("=") ? a.substring(a.indexOf('=') + 1) : null) : a.length() > 2 ? a.substring(2) : null;
            String option = switch (flag) {
                case "-F", "--field-separator" -> "F";
                case "-v", "--assign" -> "v";
                case "-f", "--file", "-E", "--exec" -> "f";
                case "-e", "--source" -> "e";
                case "-i", "--include" -> "i";
                default -> null;
            };
            if (option == null) {
                unknown = a;
                continue;
            }
            if (value == null) value = k + 1 < args.size() ? args.get(++k) : "";
            if (option.equals("f")) fromFile = true;
            if (option.equals("e")) programs.add(value);
            if (option.equals("i")) {
                if (value.equals("inplace") || value.equals("inplace.awk")) inPlace = true;
                else unknown = a;
            }
        }
        if (programs.isEmpty() && !fromFile && k < args.size()) programs.add(args.get(k++));
        if (unknown != null) asks.add(Decision.ask("`awk " + SafeOut.oneLine(unknown) + "`: the guard does not know this option (some write files or load code). Approve only if you read the command."));
        if (fromFile) asks.add(Decision.ask("`awk -f` runs a program from a file the guard does not read; it may write files or run commands. Approve only if you read the program."));
        for (String program : programs) {
            String does = awkEffects(program);
            if (does != null) asks.add(Decision.ask("`awk` " + does + " (`" + ShellRules.brief(program) + "`), which the guard cannot check. Approve only if you read the program."));
        }
        if (inPlace) args.subList(k, args.size()).stream().filter(a -> !a.matches("(?s)^[A-Za-z_][A-Za-z0-9_]*=.*")).forEach(targets::add);
    }

    private static final Pattern AWK_RUNS = Pattern.compile("\\b(system|getline)\\b");
    private static final Pattern AWK_PRINT = Pattern.compile("\\bprintf?\\b");

    // What an awk program does beyond reading its input and printing: running or reading a command or file (system, getline, |),
    // writing a file (a > after print), loading code (@). Strings ("...") are read alike by every awk; comments (#) and regexes
    // (/.../, which one awk may read as a division where another reads a regex) are not, and can hide where a string starts. So
    // when, with its strings taken out, a program holds no / and no #, that reading is the program's own: a | or > inside a string
    // is text, and a > counts only within the statement of a print, outside parentheses. Otherwise the text is read as it stands,
    // with no comment, string or regex left out: any | is a pipe and any > after a print a write. A " the guard cannot pair needs a
    // person too. Null when it does none of that.
    static String awkEffects(String p) {
        java.util.regex.Matcher runs = AWK_RUNS.matcher(p);
        if (runs.find()) return "runs a command or reads a file (" + runs.group(1) + ")";
        if (p.indexOf('@') >= 0) return "loads code or calls a function by name (@)";
        String code = awkCode(p);
        boolean exact = code != null && code.indexOf('/') < 0 && code.indexOf('#') < 0;
        String text = exact ? code : p;
        if (text.replace("||", "").indexOf('|') >= 0) return "pipes into or out of a command (|)";
        if (exact ? printWrites(code) : naivePrintWrites(p)) return "may write to a file (a > after print)";
        return code != null ? null : "has a \" the guard cannot pair, so it cannot tell the program's text from its code";
    }

    // The program with each string's text taken out (""), and a line that goes on after a \ joined; null when a " is not paired.
    private static String awkCode(String p) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < p.length(); i++) {
            char ch = p.charAt(i);
            if (ch == '\\') {
                if (i + 1 < p.length() && (p.charAt(i + 1) == '\n' || p.charAt(i + 1) == '\r')) {
                    out.append(' ');
                    i++;
                    continue;
                }
                if (i + 1 < p.length() && p.charAt(i + 1) == '"') return null;
                out.append(ch);
                continue;
            }
            if (ch != '"') {
                out.append(ch);
                continue;
            }
            int k = i + 1;
            while (k < p.length() && p.charAt(k) != '"') k += p.charAt(k) == '\\' ? 2 : 1;
            if (k >= p.length()) return null;
            out.append("\"\"");
            i = k;
        }
        return out.toString();
    }

    // A > after print or printf in the same statement (up to ; { or }; a line break may go on with it), outside parentheses.
    private static boolean printWrites(String code) {
        java.util.regex.Matcher print = AWK_PRINT.matcher(code);
        while (print.find()) {
            int depth = 0;
            for (int i = print.end(); i < code.length(); i++) {
                char ch = code.charAt(i);
                if (ch == '(' || ch == '[') depth++;
                else if (ch == ')' || ch == ']') depth--;
                if (depth < 0 || depth == 0 && (ch == ';' || ch == '{' || ch == '}')) break;
                if (depth == 0 && ch == '>') return true;
            }
        }
        return false;
    }

    private static boolean naivePrintWrites(String p) {
        java.util.regex.Matcher print = AWK_PRINT.matcher(p);
        return print.find() && p.indexOf('>', print.start()) >= 0;
    }

    Decision remove(ShellCommand c) {
        if (!REMOVERS.contains(c.name())) return null;
        List<String> args = c.args();
        boolean recursive = args.stream().anyMatch(a -> a.matches("^-[a-zA-Z]*[rR][a-zA-Z]*$") || a.equalsIgnoreCase("--recursive") || a.equalsIgnoreCase("-recurse") || a.equalsIgnoreCase("/s"));
        for (String a : args) {
            // the file mktemp made on this line (tmp=$(mktemp); ...; rm -f "$tmp") is new, and no one else's
            if (a.startsWith("-") || a.equalsIgnoreCase("/s") || a.equalsIgnoreCase("/q") || a.equals(ShellRules.mktempFile())) continue;
            String rel = g.files.relative(ShellRules.expandHome(a));
            if (a.equals("/") || a.equals("~") || a.equals("*") || a.equals(".") || a.equals("..") || a.startsWith("$HOME") || rel.startsWith("..") || rel.isEmpty() || rel.equals(".git") || rel.startsWith(".git/")) {
                return Decision.deny("refusing to delete `" + SafeOut.oneLine(a) + "` (outside the project, the whole project, or .git).");
            }
        }
        if (!recursive) return Decision.allow();
        boolean buildOutput = args.stream().filter(a -> !a.startsWith("-")).allMatch(a -> ShellRules.BUILD_OUTPUT.matcher(g.files.relative(a)).matches());
        return buildOutput ? Decision.allow() : Decision.ask("recursive delete of " + SafeOut.oneLine(String.join(" ", args)));
    }
}
