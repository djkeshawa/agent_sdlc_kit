package sdlc.guard;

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

// The name rule, under the rules that read what each command does: a command that names a guardrail file or folder, or a word
// that looks like one (a stem such as AGENTS or .github, a start of one, a pattern that could match one), needs a person, unless
// it is a command that changes no file. The guard cannot know every program and every option, so a name it sees is enough.
final class NameRules {
    static final Set<String> READERS = Set.of("cat", "head", "tail", "less", "more", "grep", "egrep", "fgrep", "rg", "wc", "ls", "stat", "file", "diff", "cmp",
            "cd", "pushd", "popd", "test", "[", "[[", "basename", "dirname", "realpath", "readlink", "tr", "cut", "md5sum", "sha1sum", "sha256sum", "sha512sum", "cksum",
            "b2sum", "od", "jq", "tree", "sort", "uniq", "xxd", "nl");
    private static final Set<String> GIT_READERS = Set.of("log", "show", "diff", "blame", "status", "ls-files", "grep", "rev-parse", "ls-tree", "cat-file", "shortlog",
            "describe", "check-ignore");
    private static final Set<String> TEXT = Set.of("echo", "printf");
    private static final Set<String> FIND_TESTS = Set.of("-name", "-iname", "-path", "-ipath", "-wholename", "-iwholename", "-regex", "-iregex", "-lname", "-ilname");
    private static final Set<String> CLOSERS = Set.of("done", "fi", "esac", "}", ")");
    private static final Pattern OUTPUT = Pattern.compile("^[0-9]*(>>?|>\\||&>>?|<>|>&)$");
    private static final Pattern GIT_SEGMENT = Pattern.compile("(^|[^a-z0-9_.-])\\.git($|[^a-z0-9_-])");
    private static final Pattern VALUE = Pattern.compile("^[0-9]+(\\.[0-9]+)?[smhd]?$");
    // the kit's tool by its path (.agent\bin\sdlc.cmd read by a POSIX shell is .agentbinsdlc.cmd, which runs nothing)
    // the kit's tool run where a command starts, in a word that is a command line (sh -c '...', script -c '...'): no name of a
    // file it changes
    private static final Pattern KIT_RUN = Pattern.compile("(?i)(^|[;&|(\\n]|\\bjava)(\\s*)(\\./)?\\.agent/(Sdlc\\.java|bin/sdlc(\\.cmd)?)(?=$|[\\s;&|)])");

    private final Guard g;
    private List<String> stems, candidates;

    NameRules(Guard g) {
        this.g = g;
    }

    // c is null for a line of assignments only.
    Decision check(ShellCommand c, List<String> assigned) {
        // a lone pattern is a case branch (`*)`, `*.md)`), which bash's reading takes for a command; one that runs a file is the
        // run rules' to check
        if (c != null && assigned.isEmpty() && c.words().size() == 1 && FileRules.isGlob(c.cmd())) return null;
        // let's words are arithmetic, no names: its * multiplies (let 'n = a * b'); the $(...) in them are checked on their own
        if (c != null && c.name().equals("let")) return null;
        List<String> words = new ArrayList<>();
        for (String a : assigned) words.add(a.substring(a.indexOf('=') + 1));
        List<String> patterns = c == null ? List.of() : patterns(c);
        if (c != null && !VALUE.matcher(c.cmd()).matches()) words.addAll(named(c));
        words.removeAll(patterns);
        // a loop's words are only expanded by the shell, which the guard does too; no program matches them as patterns
        boolean loop = c != null && (c.name().equals("for") || c.name().equals("select"));
        for (String w : words) {
            if (!mentions(w, !loop)) continue;
            String what = c == null ? "the line" : "`" + c.name() + "`";
            return mentioned(what, w);
        }
        // a find that only lists matches its patterns against nothing it changes
        if (c != null && c.name().equals("find") && !FindRules.acts(c.args())) return null;
        for (String w : patterns) {
            if (readings(w).stream().anyMatch(this::literal)) return mentioned("`find`", w);
        }
        if (c != null) {
            List<String> own = VALUE.matcher(c.cmd()).matches() ? new ArrayList<>() : new ArrayList<>(named(c));
            own.removeAll(patterns);
            Decision home = home(c, own);
            if (home != null) return home;
        }
        return c == null ? null : outOfScope(c);
    }

    // The home rule, beside the name rule: a file or folder in the home folder (~/..., $HOME/..., also after = in an option) given to
    // a program that may write the words it is given needs a person. The home folder holds the settings that make programs run
    // commands (~/.bashrc, ~/.gitconfig), and the guard cannot know every program's output options. The programs that only read,
    // echo and printf, and the builtins that take assignments are left out; so is the value of a variable set for the command.
    private static final Set<String> ASSIGNERS = Set.of("export", "declare", "local", "readonly", "typeset", "unset", "alias", "let");
    private static final Pattern HOME_WORD = Pattern.compile("(^|[=:,{(\\s])(~[^/:,}\\s]*|\\$HOME|\\$\\{HOME\\})(/|$|[:,}])");
    // $_ is the last word of the command before, which the guard does not carry over (ls AGENTS.md; frob "$_")
    private static final Pattern LAST_ARG = Pattern.compile("\\$(_|\\{_\\})(?![A-Za-z0-9_])");

    private Decision home(ShellCommand c, List<String> words) {
        // the words of a keyword that closes a block are its redirections (done < ~/.profile reads it), which the write rules check
        if (ASSIGNERS.contains(c.name()) || CLOSERS.contains(c.name()) || text(c.name(), c.args())) return null;
        if (readsOnly(c.name(), c.args())) {
            words = readerOutputs(c.name(), c.args());
            if (words.isEmpty()) return null;
        }
        for (String w : words) {
            if (!LAST_ARG.matcher(w).find()) continue;
            return Decision.ask("`" + c.name() + "` is given `" + SafeOut.oneLine(w) + "`: `$_` is the last word of the command before, which the guard "
                    + "does not carry over, so it cannot tell what `" + c.name() + "` writes. Write the name out.");
        }
        // ~ is read from the hook's environment and $HOME from the shell's: both readings count
        Set<String> homes = new LinkedHashSet<>();
        for (String h : new String[] {ShellRules.expandHome("~"), ShellRules.shellVar("HOME")}) {
            if (h != null && h.replaceAll("/+$", "").length() > 1) homes.add(h.replaceAll("/+$", ""));
        }
        for (String w : words) {
            if (!HOME_WORD.matcher(w).find() && homes.stream().noneMatch(home -> Pattern.compile(Pattern.quote(home) + "(/|$|[:,])").matcher(w).find())) continue;
            return inHome(c, w);
        }
        // a relative name read from the folder the line is in: `../.bashrc` from a checkout in the home folder, `cd ~ && frob .bashrc`
        boolean first = true;
        for (String w : words) {
            boolean command = first && w.equals(c.cmd());
            first = false;
            if (command || OUTPUT.matcher(w).matches()) continue;
            String value = w.startsWith("-") ? w.contains("=") ? w.substring(w.indexOf('=') + 1) : "" : w;
            for (String part : value.split("[:,]")) {
                if (part.isEmpty() || part.startsWith("-") || ShellRules.filledIn(part)) continue;
                try {
                    Path p = Path.of(ShellRules.expandHome(part).replace('\\', '/'));
                    Path abs = (p.isAbsolute() ? p : g.folders.base().resolve(p)).normalize();
                    if (!abs.isAbsolute() || abs.startsWith(g.root)) continue;
                    if (homes.stream().anyMatch(h -> abs.startsWith(Path.of(h)))) return inHome(c, w);
                } catch (RuntimeException e) {
                    // not a path
                }
            }
        }
        return null;
    }

    private static Decision inHome(ShellCommand c, String w) {
        return Decision.ask("`" + c.name() + "` is given `" + SafeOut.oneLine(w) + "`, in the home folder, where programs keep their settings (~/.bashrc, "
                + "~/.gitconfig), and the guard cannot tell whether `" + c.name() + "` writes it. Approve only if it only reads it.");
    }

    // The scope rule, beside the name rule: with a task started, a program whose reading of its words the guard does not know,
    // given a file or folder of code outside the task's scope, may change it in place (dos2unix, a formatter with --write or -i,
    // yq -i, sqlite3, mkfifo), so it needs a person. Programs that only read their files, the git, find, sed, awk and cp rules,
    // which read what each word is, the archivers, whose files are read, and the build tools are left to the other rules.
    private static final Set<String> SCOPE_FREE = Set.of("git", "find", "sed", "awk", "gawk", "mawk", "nawk", "cp", "tar", "bsdtar", "gtar", "zip", "jar", "7z", "7za",
            "cpio", "mvn", "mvnw", "gradle", "gradlew", "cmake", "make", "hexdump", "hd", "strings", "nm", "objdump", "readelf", "base64", "base32", "tac", "rev", "fold",
            "fmt", "pr", "expand", "unexpand", "paste", "join", "comm", "column", "javap", "sum", "shasum", "md5", "iconv", "for", "select", "case", "export", "local",
            "declare", "readonly", "typeset", "unset", "true", "false", ":");

    private Decision outOfScope(ShellCommand c) {
        if (SCOPE_FREE.contains(c.name()) || READERS.contains(c.name()) && !readerWrites(c.name(), c.args()) || text(c.name(), c.args()) || kit(c)) return null;
        boolean task = g.task() != null;
        if (c.name().equals("javac") && c.args().stream().anyMatch(a -> Set.of("-d", "--directory").contains(a))) return null;
        String program = c.name();
        List<String> args = plain(c.args()); // ruff 2>/dev/null format: a redirection is no word of the program's
        // python -m black is black
        if ((program.equals("python") || program.equals("python3")) && args.size() >= 2 && args.get(0).equals("-m")) {
            program = args.get(1);
            args = args.subList(2, args.size());
        }
        List<String> words;
        if (readsOnly(program, args)) {
            // a linter's output options name what it writes (mypy --linecoverage-report DIR): only those are read
            words = new ArrayList<>(readerOutputs(program, args));
            if (words.isEmpty()) return null;
        } else {
            words = new ArrayList<>(named(c));
            words.remove(c.cmd());
        }
        // a formatter run without a file changes those below the folder it runs in (ruff format, cargo fmt, go fmt)
        if (walksHere(program, args) && plain(args).stream().noneMatch(this::exists)) words.add(".");
        // a word with blanks may be a program's own command (sqlite3 x.db '.output FILE'): its parts that hold a / are read instead
        for (String w : List.copyOf(words)) {
            if (!w.matches("(?s).*\\s.*")) continue;
            words.remove(w);
            Stream.of(w.trim().split("\\s+")).filter(p -> p.contains("/")).forEach(words::add);
        }
        for (String w : words) {
            String word = w.startsWith("-") ? w.contains("=") ? w.substring(w.indexOf('=') + 1) : "" : w;
            if (word.isBlank() || ShellRules.filledIn(word) || REDIRECT.matcher(word).matches()) continue;
            // the names as the program meets them: a pattern's matches, and each through the links on its way (lnk/x.json)
            List<String> names = new ArrayList<>();
            for (String b : ShellWords.braces(word)) {
                // go's ./... is the folder and all below it
                String home = ShellRules.expandHome(b).replace('\\', '/').replaceAll("(^|/)\\.\\.\\.$", "$1.");
                names.add(home);
                if (!FileRules.isGlob(b)) continue;
                List<Path> hits = g.files.expandGlob(home);
                if (hits == null) return Decision.ask("`" + c.name() + "` is given `" + SafeOut.oneLine(word) + "`, which matches too many files to check. Approve only if you know what it changes.");
                hits.forEach(h -> names.add(h.toString()));
            }
            for (String n : names) {
                List<String> rels;
                try {
                    rels = g.files.writeTargets(n);
                } catch (RuntimeException e) {
                    continue;
                }
                for (String rel : rels) {
                    if (rel.equals("..") || rel.startsWith("../") || rel.isEmpty() && ROOT_CONSUMERS.contains(program) && !walksHere(program, args)) continue;
                    // a folder that holds guardrail files below it (docs, which holds docs/agent/contracts; the root), task or none
                    if (!WriteRules.PRECISE.contains(c.name()) && !g.files.isProtected(rel) && g.files.holdsGuardrails(rel) && isFolder(rel)) {
                        return Decision.ask("`" + c.name() + "` is given `" + SafeOut.oneLine(word) + "`, a folder that holds guardrail files ("
                                + SafeOut.oneLine(guardrailsBelow(rel)) + "), and the guard does not know whether " + c.name() + " changes the files below it "
                                + "(a formatter with --write does). Name the files or folders it should change, or approve only if it only reads them.");
                    }
                    if (!task) continue;
                    // a folder holds the code below it: the root holds all of it
                    List<String> under = new ArrayList<>(List.of(rel, rel.isEmpty() ? "x" : rel.replaceAll("/+$", "") + "/x"));
                    for (String code : g.cfg.list("paths.code")) {
                        String top = Glob.normalize(code).replaceAll("[*?\\[{].*$", "").replaceAll("/+$", "");
                        if (!top.isEmpty() && (rel.isEmpty() || top.startsWith(rel.replaceAll("/+$", "") + "/"))) under.add(top + "/x");
                    }
                    for (String r : under) {
                        if (!Glob.any(g.cfg.list("paths.code"), r) || Glob.any(g.cfg.list("paths.agentWritable"), r) || !g.files.scope(r).denied()) continue;
                        return Decision.ask("`" + c.name() + "` is given `" + SafeOut.oneLine(word) + "`, code outside the scope of the task, and the guard does not know "
                                + "whether " + c.name() + " changes it (dos2unix, a formatter, sqlite3 do). Approve only if it only reads it.");
                    }
                }
            }
        }
        return null;
    }

    private boolean isFolder(String rel) {
        try {
            return rel.isEmpty() || Files.isDirectory(g.root.resolve(rel));
        } catch (RuntimeException e) {
            return false;
        }
    }

    private String guardrailsBelow(String rel) {
        String folder = rel.replaceAll("/+$", "");
        return g.cfg.list("paths.protected").stream().map(Glob::normalize).filter(p -> folder.isEmpty() || p.startsWith(folder + "/")).limit(3)
                .reduce((a, b) -> a + ", " + b).orElse(folder);
    }

    private boolean exists(String word) {
        if (word.startsWith("-") || ShellRules.filledIn(word)) return false;
        try {
            return Files.exists(g.folders.base().resolve(ShellRules.expandHome(word).replace('\\', '/').replaceAll("(^|/)\\.\\.\\.$", "$1.")));
        } catch (RuntimeException e) {
            return false;
        }
    }

    // Programs that only read the files they are given, or do in the form given: a formatter asked only to check or show its changes,
    // a linter not asked to fix, go's commands that build, test or show (what go test runs is the run rules' to check).
    private static final Set<String> FOLDER_READERS = Set.of("du", "cloc", "tokei", "scc", "shellcheck", "hadolint", "markdownlint", "yamllint", "flake8", "pylint",
            "mypy", "pyright", "golint", "staticcheck", "golangci-lint", "checkstyle", "pmd", "spotbugs");
    // Programs given the whole project (docker build ., pip install -e ., pytest ., java -cp .) that build, run or search it and
    // rewrite none of its sources; what they run is the run rules' to check. Any other program given the root is given all its code.
    private static final Set<String> ROOT_CONSUMERS = Set.of("docker", "podman", "buildah", "nerdctl", "pip", "pip3", "uv", "pipx", "poetry", "pdm", "pytest", "py.test",
            "python", "python3", "node", "deno", "bun", "java", "kotlin", "scala", "code", "idea", "open", "xdg-open", "ag", "ack", "fd", "fdfind", "entr", "watchexec", "ctags");

    // Whether one of the words stands as an option of its own, not as the value of the option before it (black --exclude --check
    // excludes the files named --check and formats the rest): the word before it is no option, has its value after =, or is one
    // of the options that take none.
    private static final Set<String> FLAGS = Set.of("--check", "--diff", "--check-only", "-c", "-q", "--quiet", "-v", "--verbose", "--color", "--no-color", "--fast", "--safe",
            "--preview", "--unstable", "--pyi", "--ipynb", "-S", "--skip-string-normalization", "-C", "--skip-magic-trailing-comma", "--skip-source-first-line");

    private static boolean standsAlone(List<String> args, Set<String> words) {
        for (int k = 0; k < args.size(); k++) {
            if (args.get(k).equals("--")) return false;
            if (!words.contains(args.get(k))) continue;
            String before = k == 0 ? "" : args.get(k - 1);
            if (!before.startsWith("-") || before.contains("=") || FLAGS.contains(before)) return true;
        }
        return false;
    }

    static boolean readsOnly(String program, List<String> args) {
        if (FOLDER_READERS.contains(program)) {
            return !program.equals("golangci-lint") || args.stream().noneMatch(a -> a.equals("--fix") || a.equals("fmt"));
        }
        String sub = args.stream().filter(a -> !a.startsWith("-")).findFirst().orElse("");
        java.util.function.Predicate<String> has = o -> args.stream().anyMatch(a -> a.equals(o) || a.startsWith(o + "="));
        return switch (program) {
            // go's flags and LLVM's take one dash or two and a value after = (gofmt --w=true, clang-format --i)
            case "gofmt" -> args.stream().noneMatch(a -> a.matches("^--?w(=.*)?$") || a.matches("^-[a-z]*w$"));
            case "black", "isort" -> standsAlone(args, Set.of("--check", "--diff", "--check-only")) || program.equals("isort") && standsAlone(args, Set.of("-c"));
            // ruff --config takes settings inline (--config 'fix = true') or another settings file
            case "ruff" -> !has.test("--config") && (sub.equals("check") || sub.isEmpty() ? !has.test("--fix") && !has.test("--fix-only") && !has.test("--unsafe-fixes")
                    || has.test("--diff") : sub.equals("format") ? has.test("--check") || has.test("--diff") : !sub.equals("clean"));
            // prettier reads -lw as -l -w
            case "prettier" -> !has.test("--write") && args.stream().noneMatch(a -> a.matches("^-[a-zA-Z]*w[a-zA-Z]*$"));
            case "clang-format" -> args.stream().noneMatch(a -> a.matches("^--?i(=.*)?$") || a.matches("^-[a-z]*i[a-z]*$") && !a.startsWith("--"));
            case "eslint" -> !has.test("--fix");
            case "rustfmt" -> has.test("--check");
            case "go" -> Set.of("build", "test", "vet", "list", "doc", "version", "env", "run", "help", "tool").contains(sub);
            default -> false;
        };
    }

    // The values of a folder reader's options that name what it writes: mypy's reports (--linecoverage-report DIR, --junit-xml FILE),
    // a cache folder, flake8 --output-file, cloc --report-file, golangci-lint --output.text.path and --trace-path. Its other words are
    // read only.
    private static final Pattern OUTPUT_OPTION = Pattern.compile("(?i)^--?[a-z0-9.-]*(report|output|out|junit|xml|html|json|cache|log|dump|prof|save|export|dest|path|trace|file|dir)[a-z0-9.-]*$");

    static List<String> readerOutputs(String program, List<String> args) {
        List<String> out = new ArrayList<>();
        if (!FOLDER_READERS.contains(program)) return out;
        for (int k = 0; k < args.size(); k++) {
            String a = args.get(k);
            if (!a.startsWith("-") || a.equals("-") || a.equals("--")) continue;
            String option = a.contains("=") ? a.substring(0, a.indexOf('=')) : a;
            if (!OUTPUT_OPTION.matcher(option).matches()) continue;
            if (a.contains("=")) out.add(a.substring(a.indexOf('=') + 1));
            else if (k + 1 < args.size() && !args.get(k + 1).startsWith("-")) out.add(args.get(++k));
        }
        return out;
    }

    // Formatters and fixers that, given no file, change those below the folder they run in.
    // args: without redirections (ruff 2>/dev/null format)
    static boolean walksHere(String program, List<String> args) {
        String sub = args.stream().filter(a -> !a.startsWith("-")).findFirst().orElse("");
        java.util.function.Predicate<String> has = o -> args.stream().anyMatch(a -> a.equals(o) || a.startsWith(o + "="));
        return switch (program) {
            case "ruff" -> sub.equals("format") || sub.equals("check") && (has.test("--fix") || has.test("--fix-only") || has.test("--unsafe-fixes"));
            case "cargo" -> Set.of("fmt", "fix").contains(sub) || sub.equals("clippy") && has.test("--fix");
            case "go" -> Set.of("fmt", "fix", "generate").contains(sub);
            case "dotnet" -> sub.equals("format");
            case "eslint" -> has.test("--fix");
            case "ktlint" -> has.test("-F") || has.test("--format");
            case "biome" -> Set.of("format", "check", "lint").contains(sub) && (has.test("--write") || has.test("--apply") || has.test("--fix"));
            case "deno" -> Set.of("fmt", "lint").contains(sub) && !has.test("--check");
            case "dprint" -> sub.equals("fmt");
            case "terraform", "tofu" -> sub.equals("fmt") && !has.test("-check");
            default -> false;
        };
    }

    private static Decision mentioned(String what, String w) {
        return Decision.ask(what + " names `" + SafeOut.oneLine(ShellRules.brief(w)) + "`, which is or looks like a guardrail file or folder (AGENTS.md, CLAUDE.md, .agent, .github, "
                + ".git, ...), and the guard cannot tell what " + what + " does with it. Approve only if it changes no guardrail file.");
    }

    // find matches the patterns of -name, -path and the like against the files it walks, which the find rules check file by file:
    // they are read as names, not as patterns.
    private static List<String> patterns(ShellCommand c) {
        if (!c.name().equals("find")) return List.of();
        List<String> out = new ArrayList<>();
        List<String> args = c.args();
        for (int k = 0; k + 1 < args.size(); k++) if (FIND_TESTS.contains(args.get(k))) out.add(args.get(++k));
        return out;
    }

    // The words of a command that may name a file it changes: all of them, but for a command that changes no file only where its
    // output goes, and for a commit or a pull request the words of its message left out.
    private List<String> named(ShellCommand c) {
        String name = c.name();
        List<String> args = c.args();
        List<String> all = c.words();
        boolean redirects = all.stream().anyMatch(w -> OUTPUT.matcher(w).matches());
        boolean reader = reads(name, args) || text(name, args) && !redirects || kit(c)
                || name.equals("find") && !FindRules.acts(args);
        if (name.equals("git")) {
            int at = GitRules.subcommand(args);
            String sub = at < args.size() ? args.get(at) : "";
            List<String> rest = args.subList(Math.min(at + 1, args.size()), args.size());
            if (GIT_READERS.contains(sub) && rest.stream().noneMatch(a -> a.startsWith("--ou") || a.equals("-o") || a.startsWith("-O") || a.startsWith("--op"))) {
                List<String> out = outputs(all);
                for (int k = 0; k < at; k++) if ((args.get(k).equals("-c") || args.get(k).equals("--config-env")) && k + 1 < at) out.add(args.get(k + 1));
                return out;
            }
            if (sub.equals("commit")) return without(all, Set.of("-m", "--message"), "^-[a-zA-Z]*m.+$|^--message=.*$");
            if (sub.equals("config") && configRead(rest)) return outputs(all);
        }
        if (name.equals("gh")) return without(all, Set.of("--body", "-b", "--title", "-t", "--notes", "-n", "--message", "-m"), "^--(body|title|notes|message)=.*$");
        if (name.equals("cp") && !reader) return copied(all, args);
        if ((name.equals("sed") || name.equals("awk") || name.equals("mawk") || name.equals("gawk") || name.equals("nawk")) && !reader) return program(name, all, args);
        return reader ? outputs(all) : all;
    }

    // cp only reads the files it copies, unless it links them (-l, -s), which the write rules then count as written.
    private static List<String> copied(List<String> all, List<String> args) {
        boolean links = args.stream().anyMatch(a -> a.matches("^-[a-zA-Z]*[ls][a-zA-Z]*$") || a.startsWith("--l") || a.startsWith("--sy"));
        // a long option may be cut short while it stays unique: --t is --target-directory, --su --suffix
        args = args.stream().map(a -> a.length() >= 3 && !a.contains("=") && "--target-directory".startsWith(a) ? "--target-directory"
                : a.length() >= 4 && !a.contains("=") && "--suffix".startsWith(a) ? "--suffix" : a).toList();
        boolean into = args.stream().anyMatch(a -> a.matches("^-[a-zA-Z]*t.*$") || a.startsWith("--t"));
        List<String> ops = WriteRules.operands(args, "St", Set.of("--suffix", "--target-directory"));
        if (links || ops.isEmpty() || args.stream().anyMatch(ShellRules::filledIn)) return all;
        List<String> out = new ArrayList<>(all);
        for (String source : into ? ops : ops.subList(0, ops.size() - 1)) out.remove(source);
        return out;
    }

    // git config that only reads: --list, --get and the like, get or list, or one key and no option that writes
    private static boolean configRead(List<String> rest) {
        List<String> keys = new ArrayList<>();
        for (int k = 0; k < rest.size(); k++) {
            String a = rest.get(k);
            if (Set.of("--file", "-f", "--blob", "--type", "--default").contains(a)) k++;
            else if (a.matches("^--(add|unset.*|replace-all|rename-section|remove-section|edit|set|comment.*)$|^-e$")) return false;
            else if (!a.startsWith("-")) keys.add(a);
        }
        if (rest.stream().anyMatch(a -> a.equals("--list") || a.equals("-l") || a.startsWith("--get") || a.startsWith("--show"))) return keys.size() <= 2;
        return keys.size() == 1 || !keys.isEmpty() && (keys.get(0).equals("get") || keys.get(0).equals("list")) && keys.size() <= 2;
    }

    // a reader given none of its options that write (less -o, tree -o, file -C, sort -o)
    private static boolean reads(String name, List<String> args) {
        return READERS.contains(name) && args.stream().noneMatch(a -> unsafeOption(name, a)) && !writesSecond(name, args);
    }

    // a reader given an option that writes a file (less -o, tree -o, file -C, sort -o, xxd -r, uniq IN OUT); rg --pre and less -k run
    // or read code, which their own rules check
    private static boolean readerWrites(String name, List<String> args) {
        return writesSecond(name, args) || args.stream().anyMatch(a -> switch (name) {
            case "less", "more" -> a.matches("^-[^-]*[oO].*$") || a.startsWith("--log") || a.startsWith("--LOG");
            case "rg" -> false;
            default -> unsafeOption(name, a);
        });
    }

    // echo and printf, which only print their words; printf -v sets a variable to them, which a later word may name
    private static boolean text(String name, List<String> args) {
        return TEXT.contains(name) && ShellRules.setNames(name, args).isEmpty();
    }

    private static boolean unsafeOption(String name, String a) {
        return switch (name) {
            // -o and -O write a log; -k and --lesskey-* read key bindings, whose #env section sets LESSOPEN; + runs a command of less's
            case "less", "more" -> a.matches("^-[^-]*[oOk].*$") || a.startsWith("--log") || a.startsWith("--LOG") || a.startsWith("--lesskey") || a.startsWith("+");
            case "rg" -> a.equals("--pre") || a.startsWith("--pre=");
            // file -C compiles the magic file into the folder file runs in, alone or in a group (-bC)
            case "file" -> a.matches("^-[a-zA-Z0-9]*C.*$") || a.startsWith("--comp");
            // sort -o and -T write, --compress-program runs a program; uniq and xxd write their second file; tree -o writes
            case "sort" -> a.matches("^-[^-]*[oT].*$") || a.startsWith("--o") || a.startsWith("--t") || a.startsWith("--c");
            case "tree" -> a.startsWith("-o") || a.startsWith("--o");
            case "xxd" -> a.startsWith("-r");
            default -> false;
        };
    }

    // uniq IN OUT and xxd IN OUT write OUT
    private static boolean writesSecond(String name, List<String> args) {
        return switch (name) {
            // --group and --all-repeated take their method only after =
            case "uniq" -> WriteRules.operands(plain(args), "fsw", Set.of("--skip-fields", "--skip-chars", "--check-chars")).size() > 1;
            case "xxd" -> WriteRules.operands(plain(args), "cglosCn", Set.of("-cols", "-groupsize", "-len", "-seek", "-name")).size() > 1;
            default -> false;
        };
    }

    // The kit's own tool, which checks what it is asked to do itself: this repository's .agent/Sdlc.java or .agent/bin/sdlc as the
    // shell finds it from the folder it is in, or sdlc on the PATH. A file by that name elsewhere is any other program.
    private boolean kit(ShellCommand c) {
        if (kitPath(c.cmd())) return true;
        if (!Set.of("java", "sh", "bash").contains(c.name())) return false;
        for (String a : c.args()) {
            if (a.startsWith("-")) continue;
            return kitPath(a);
        }
        return false;
    }

    private boolean kitPath(String word) {
        String n = word.replace('\\', '/');
        if (n.equals("sdlc")) return true;
        if (!(n.endsWith(".agent/Sdlc.java") || n.endsWith(".agent/bin/sdlc") || n.endsWith(".agent/bin/sdlc.cmd"))) return false;
        return Set.of(".agent/Sdlc.java", ".agent/bin/sdlc", ".agent/bin/sdlc.cmd").contains(g.files.relative(n));
    }

    private static final Pattern REDIRECT = Pattern.compile("^[0-9]*(>>?|>\\||&>>?|<>|>&|<&|<<<|<<-?|<)$");
    private static final Set<String> SED_FLAGS = Set.of("-n", "--quiet", "--silent", "-E", "-r", "--regexp-extended", "-s", "--separate", "-z", "--null-data", "-u",
            "--unbuffered", "--posix", "--debug", "--sandbox", "--follow-symlinks", "-b", "--binary");

    // The words of a command less its redirections.
    private static List<String> plain(List<String> args) {
        List<String> out = new ArrayList<>();
        for (int k = 0; k < args.size(); k++) {
            if (REDIRECT.matcher(args.get(k)).matches()) k++;
            else out.add(args.get(k));
        }
        return out;
    }

    // sed and awk: the rules for programs read the program, and the write rules the files sed -i changes; the files they only read
    // are left out. The program, the options and where the output goes are read here. An option the guard does not know keeps
    // every word.
    private static List<String> program(String name, List<String> all, List<String> args) {
        boolean sed = name.equals("sed");
        List<String> words = plain(args);
        List<String> operands = new ArrayList<>();
        boolean script = false, ended = false;
        for (int k = 0; k < words.size(); k++) {
            String a = words.get(k);
            if (ended || !a.startsWith("-") || a.equals("-")) {
                operands.add(a);
                continue;
            }
            if (a.equals("--")) {
                ended = true;
                continue;
            }
            if (a.startsWith("--")) {
                String flag = a.contains("=") ? a.substring(0, a.indexOf('=')) : a;
                boolean takes = sed ? Set.of("--expression", "--file", "--line-length").contains(flag) : Set.of("--file", "--assign", "--field-separator", "--source").contains(flag);
                if (takes) {
                    script |= flag.equals("--expression") || flag.equals("--file") || flag.equals("--source");
                    if (!a.contains("=")) k++;
                } else if (!(sed && (SED_FLAGS.contains(a) || flag.equals("--in-place")))) {
                    return all;
                }
                continue;
            }
            for (int p = 1; p < a.length(); p++) {
                char o = a.charAt(p);
                if (sed && o == 'i') break;
                if (sed ? "efl".indexOf(o) >= 0 : "fvFe".indexOf(o) >= 0) {
                    script |= o == 'e' || o == 'f';
                    if (p + 1 == a.length()) k++;
                    break;
                }
                if (!(sed && SED_FLAGS.contains("-" + o))) return all;
            }
        }
        List<String> out = new ArrayList<>(all);
        for (int k = script ? 0 : 1; k < operands.size(); k++) {
            String file = operands.get(k);
            if (!sed && ShellRules.ASSIGNMENT.matcher(file).matches()) continue;
            out.remove(file);
        }
        return out;
    }

    private static List<String> outputs(List<String> words) {
        List<String> out = new ArrayList<>();
        for (int k = 0; k + 1 < words.size(); k++) if (OUTPUT.matcher(words.get(k)).matches()) out.add(words.get(k + 1));
        return out;
    }

    private static List<String> without(List<String> words, Set<String> text, String attached) {
        List<String> out = new ArrayList<>();
        for (int k = 0; k < words.size(); k++) {
            String w = words.get(k);
            if (text.contains(w) || w.matches("^-[a-zA-Z]*m$") && words.get(0).endsWith("git")) {
                k++;
                continue;
            }
            if (!w.matches(attached)) out.add(w);
        }
        return out;
    }

    // Whether a word names or looks like a guardrail path: read as it stands, with / for \, with git's and the shell's backslash
    // escapes taken out, with its braces expanded, and in any case.
    boolean mentions(String word, boolean patterns) {
        if (word.isBlank()) return false;
        Set<String> readings = readings(word);
        if (readings.stream().allMatch(this::agentWritable)) return false;
        for (String r : readings) {
            if (literal(r)) return true;
            if (FileRules.isGlob(r) && glob(r, patterns)) return true;
        }
        return false;
    }

    private static Set<String> readings(String word) {
        String w = word.chars().anyMatch(Character::isWhitespace) ? KIT_RUN.matcher(word).replaceAll("$1$2sdlc") : word;
        Set<String> readings = new LinkedHashSet<>(List.of(w, w.replace('\\', '/'), w.replace("\\", "")));
        // a word another program may run as a command line (tar --to-command, zip -TT, a pager's setting): its words as a shell
        // reads them, quotes taken out (rm -f AG""ENTS.md names AGENTS.md)
        if (SHELL_SIGNS.matcher(w).find()) {
            try {
                for (List<String> command : ShellWords.commands(ShellWords.withoutArithmetic(w))) readings.addAll(command);
            } catch (RuntimeException e) {
                readings.add(w.replaceAll("[\"'\\\\]", ""));
            }
            readings.add(w.replaceAll("[\"'\\\\]", ""));
        }
        for (String r : List.copyOf(readings)) readings.addAll(ShellWords.braces(r));
        return readings;
    }

    private static final Pattern SHELL_SIGNS = Pattern.compile("[\\s;&|`$()<>\"']");

    private boolean agentWritable(String r) {
        if (r.contains("..")) return false;
        try {
            return Glob.any(g.cfg.list("paths.agentWritable"), g.files.relative(r));
        } catch (RuntimeException e) {
            return false;
        }
    }

    private boolean literal(String r) {
        String low = r.toLowerCase(Locale.ROOT);
        for (String s : stems()) {
            if (s.equals(".git") ? low.contains(".git/") || GIT_SEGMENT.matcher(low).find() : stemIn(low, s, s.contains("/") || isFolderPattern(s))) return true;
        }
        if (startOfGuardrail(r)) return true;
        try {
            // the root holds every guardrail file, which makes no word for it a name of one
            String rel = g.files.relative(r);
            if (!rel.isEmpty() && g.files.isProtected(rel)) return true;
            for (String alt : g.files.otherReadings(r)) if (!alt.isEmpty() && g.files.isProtected(alt)) return true;
        } catch (RuntimeException e) {
            return true;
        }
        return false;
    }

    // A stem as a word of its own: not inside a longer name (AgentService, ClaudeClient name no guardrail file). Letters, digits,
    // _ and - join a name; a dot, a quote or a blank end it, and a slash too, but after the stem of a file (AGENTS of AGENTS.md)
    // a slash makes it a folder of that name (s/Agents/Agent/, src/agents/x), which is no guardrail.
    static boolean stemIn(String low, String stem, boolean folder) {
        for (int at = low.indexOf(stem); at >= 0; at = low.indexOf(stem, at + 1)) {
            int end = at + stem.length();
            boolean left = at == 0 || !nameChar(low.charAt(at - 1)) && !(stem.startsWith(".") && low.charAt(at - 1) == '.');
            boolean right = end == low.length() || !nameChar(low.charAt(end)) && (folder || low.charAt(end) != '/');
            if (left && right) return true;
        }
        return false;
    }

    private static boolean nameChar(char ch) {
        return Character.isLetterOrDigit(ch) || ch == '_' || ch == '-';
    }

    // A word that names, at the repository's root, the start of a guardrail file or folder there (agent, CLAUDE, catal, .gith): a
    // program may add the rest (csplit -f AGENTS, mktemp AGENTS.XXX). Four letters at least, as a shorter start is in too many words;
    // a start deeper down (docs/test) is the write rules' to check where a program adds to a name.
    private boolean startOfGuardrail(String r) {
        String plain = r.replace('\\', '/').replaceAll("/+$", "");
        String last = plain.substring(plain.lastIndexOf('/') + 1);
        if (last.length() < 4) return false;
        List<String> names = new ArrayList<>();
        try {
            names.add(g.files.relative(plain));
            names.addAll(g.files.otherReadings(r));
        } catch (RuntimeException e) {
            return true;
        }
        for (String n : names) {
            String low = n.toLowerCase(Locale.ROOT);
            if (low.length() < 4) continue;
            for (String s : stems()) if (!s.contains("/") && s.startsWith(low)) return true;
        }
        return false;
    }

    // A pattern: what the shell expands it to, and what it could match as git and find read it (from the folder of its first
    // plain part, * takes a / too, in any case). One the guard cannot read counts.
    private boolean glob(String r, boolean patterns) {
        List<Path> hits = g.files.expandGlob(r);
        if (hits == null) return true;
        for (Path h : hits) if (literal(g.files.relative(h.toString()))) return true;
        if (!patterns) return false;
        String p = r.replace('\\', '/');
        int cut = p.lastIndexOf('/', firstWild(p));
        String rooted;
        try {
            String dir = cut < 0 ? "" : g.files.relative(p.substring(0, cut + 1));
            rooted = (dir.isEmpty() ? "" : dir + "/") + p.substring(cut + 1);
        } catch (RuntimeException e) {
            return true;
        }
        if (rooted.startsWith("..")) return false;
        Pattern match = pattern(rooted);
        for (String c : candidates()) {
            java.util.regex.Matcher m = match.matcher(c + "/");
            if (match.matcher(c).matches() || m.matches() || m.hitEnd()) return true;
        }
        return false;
    }

    // A shell pattern as a regex that matches at least what it matches: * and ? take a / too, and a bracket expression any one sign.
    private static Pattern pattern(String glob) {
        StringBuilder re = new StringBuilder();
        for (int i = 0; i < glob.length(); i++) {
            char ch = glob.charAt(i);
            if (ch == '*') {
                re.append(".*");
            } else if (ch == '?') {
                re.append('.');
            } else if (ch == '[' && glob.indexOf(']', i + 2) > 0) {
                re.append('.');
                i = glob.indexOf(']', i + 2);
            } else if (ch == '\\' && i + 1 < glob.length()) {
                re.append(Pattern.quote(String.valueOf(glob.charAt(++i))));
            } else {
                re.append(Pattern.quote(String.valueOf(ch)));
            }
        }
        return Pattern.compile(re.toString(), Pattern.DOTALL | Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    }

    private static int firstWild(String p) {
        int wild = p.length();
        for (char ch : new char[] {'*', '?', '['}) if (p.indexOf(ch) >= 0) wild = Math.min(wild, p.indexOf(ch));
        return wild;
    }

    // From paths.protected: the plain start of each pattern; a folder whose name starts with a dot by that name (.agent, .github,
    // .git), another folder by its path (docs/test-locks), and a file at the root by its name less the extension (AGENTS, CLAUDE).
    private List<String> stems() {
        if (stems != null) return stems;
        Set<String> out = new LinkedHashSet<>();
        for (String c : candidates()) {
            String first = c.contains("/") ? c.substring(0, c.indexOf('/')) : c;
            if (c.contains("/") || isFolderPattern(c)) {
                out.add(first.startsWith(".") ? first : c);
            } else if (!c.startsWith(".") && c.lastIndexOf('.') > 0) {
                out.add(c.substring(0, c.lastIndexOf('.')));
            } else {
                out.add(c);
            }
        }
        out.remove("");
        stems = new ArrayList<>(out);
        return stems;
    }

    private boolean isFolderPattern(String c) {
        return g.cfg.list("paths.protected").stream().map(Glob::normalize).anyMatch(p -> p.toLowerCase(Locale.ROOT).startsWith(c + "/"));
    }

    // The plain start of each protected pattern, up to its first wildcard, in lower case.
    private List<String> candidates() {
        if (candidates != null) return candidates;
        Set<String> out = new LinkedHashSet<>();
        for (String glob : g.cfg.list("paths.protected")) {
            String p = Glob.normalize(glob).toLowerCase(Locale.ROOT);
            int wild = p.length();
            for (char ch : new char[] {'*', '?', '[', '{'}) if (p.indexOf(ch) >= 0) wild = Math.min(wild, p.indexOf(ch));
            String plain = p.substring(0, wild).replaceAll("/+$", "");
            if (!plain.isEmpty()) out.add(plain);
        }
        candidates = new ArrayList<>(out);
        return candidates;
    }
}
