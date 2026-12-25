package sdlc.guard;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import sdlc.core.Locks;
import sdlc.util.Fs;
import sdlc.util.Glob;

// The files that programs write besides the shell's redirects and the copiers of WriteRules: tar -cf FILE, sort -o FILE, uniq IN OUT,
// prettier --write FILE. WriteRules judges each as it judges > FILE. Only what a program surely writes is listed: a guardrail file that
// a program reads (sort AGENTS.md) and a folder given to a formatter are left alone.
record OutputRules(Guard g, Set<String> inputFiles) {
    // writes: the options whose value is a file the program writes, as typed; a word with * stands for many. values: the short options that
    // take another value, so that it is read as no operand; a long one of them stands in writes with a ~. operand: which operand it writes. head: the options stop at the first operand.
    private record Spec(String writes, String values, String operand, boolean head) {}

    // the short options come first, as one word of letters
    private static final Map<String, Spec> TABLE = new HashMap<>();

    private static void row(String names, String writes, String values, String operand) {
        for (String n : names.split(" ")) TABLE.put(n, new Spec(writes, values, operand, false));
    }

    private static void head(String names, String writes, String values) {
        for (String n : names.split(" ")) TABLE.put(n, new Spec(writes, values, "", true));
    }

    static {
        row("sort", "o --output", "kStT", "");
        row("shuf", "o --output", "in", "");
        row("iconv", "o --output", "ft", "");
        row("pandoc", "o --output", "ftrwVMHBALTDFcm", "");
        row("tree", "o", "LPIHT", "");
        row("curl", "o --output", "XHdFuAebmTwxEKCcDrPyYzQ", "");
        row("wget", "O --output-document", "aoeiBtTwQPUlADRIX", "");
        row("openssl", "- -out -keyout -writerand", "", "");
        row("objcopy", "-", "IOBFjRKNLGW", "last");
        row("uniq", "- ~--skip-fields ~--skip-chars ~--check-chars", "fsw", "2");
        row("xxd", "-", "cglosnR", "2");
        row("json.tool", "- ~--indent", "", "2");
        row("link", "-", "", "2");
        row("sponge", "-", "", "all");
        row("fallocate", "-", "lo", "all");
        row("mkfifo", "-", "mZ", "all");
        row("mknod", "-", "mZ", "1");
        row("split", "-", "abClnt", "prefix");
        row("csplit", "f --prefix", "bn", "");
        row("gcc cc g++ c++ clang clang++", "- -o --output -MF", "", "");
        row("javac", "- -d -s -h -Xstdout", "", "");
        row("javadoc", "- -d", "", "");
        row("go", "- -o -coverprofile -cpuprofile -memprofile -blockprofile -mutexprofile -trace -outputdir", "", "");
        row("mvn mvnw", "- -l --log-file", "", "");
        row("gradle gradlew", "- --project-cache-dir", "", "");
        row("tsc", "- --outFile --outDir --declarationDir --tsBuildInfoFile --generateTrace --generateCpuProfile -outFile -outDir -declarationDir -tsBuildInfoFile", "", "");
        row("pytest py.test", "- --junitxml --junit-xml --report-log --log-file --resultlog", "", "");
        row("mypy dmypy", "- --junit-xml --linecount-report --linecoverage-report --lineprecision-report --any-exprs-report --txt-report --html-report --xml-report"
                + " --cobertura-xml-report --memory-xml-report --xslt-html-report --xslt-txt-report", "", "");
        row("pylint", "- --output", "", "");
        row("flake8", "- --output-file", "", "");
        row("ruff eslint", "o --output-file", "cfl", "");
        row("golangci-lint", "- --output.*.path --cpu-profile-path --mem-profile-path --trace-path", "", "");
        row("jest vitest", "- --outputFile --outputFile.*", "", "");
        row("node", "- =--test-reporter-destination =--redirect-warnings =--heap-prof-dir =--cpu-prof-dir =--diagnostic-dir", "", "");
        row("ssh-keygen", "f", "bCNtOPIVnzmaDrs", "");
        row("keytool", "- -keystore -destkeystore", "", "");
        row("script", "OIBT ~--command ~--echo ~--logging-format --log-out --log-in --log-io --log-timing", "cEmo", "1");
        head("strace", "o --output", "aAbeEIOpPsSuUX"); // -f, the option used most, stands alone
        head("ltrace", "o --output", "aADeFlnpsuwxX");
        head("time", "o ~--format --output", "f");
        head("valgrind", "- --*-file", "");
    }

    // The options as one program reads them, with the words that are no option.
    private record Read(List<String> written, List<String> operands) {}

    private Read read(Spec spec, List<String> args) {
        String[] names = spec.writes().split(" ");
        String shorts = names[0].equals("-") ? "" : names[0];
        List<String> written = new ArrayList<>(), operands = new ArrayList<>();
        boolean words = false;
        for (int i = 0; i < args.size(); i++) {
            String a = args.get(i), next = i + 1 < args.size() ? args.get(i + 1) : null;
            if (words || !a.startsWith("-") || a.equals("-")) {
                if (spec.head()) break;
                operands.add(a);
                continue;
            }
            if (a.equals("--")) {
                words = true;
                continue;
            }
            int eq = a.indexOf('=');
            String option = eq < 0 ? a : a.substring(0, eq);
            boolean named = false;
            for (int n = 1; n < names.length && !named; n++) {
                if (names[n].length() <= 3 && a.length() > names[n].length() && a.startsWith(names[n]) && eq < 0
                        && (a.indexOf('/') > 0 || guarded(a.substring(names[n].length())))) { // cc -oDIR/x, mvn -lAGENTS.md; -lib and -ll are options of their own
                    written.add(a.substring(names[n].length()));
                    named = true;
                } else if (names[n].startsWith("~")) {
                    named = is(option, names[n].substring(1));
                    if (named && eq < 0) i++;
                } else if (is(option, names[n])) {
                    if (eq >= 0) written.add(a.substring(eq + 1));
                    else if (next != null) {
                        written.add(next);
                        i++;
                    }
                    named = true;
                }
            }
            if (named || a.startsWith("--")) continue;
            for (int k = 1; k < a.length(); k++) {
                boolean out = shorts.indexOf(a.charAt(k)) >= 0;
                if (!out && spec.values().indexOf(a.charAt(k)) < 0) continue;
                String value = k + 1 < a.length() ? a.substring(k + 1) : next;
                if (k + 1 == a.length()) i++;
                if (out && value != null) written.add(value);
                break;
            }
        }
        return new Read(written, operands);
    }

    // The option is the one named, in the short form of it that GNU's programs and Python's take (--outp), or with go's second dash.
    private static boolean is(String option, String name) {
        if (name.startsWith("=")) return option.equals(name.substring(1)); // node knows no short form
        if (name.indexOf('*') >= 0) return option.matches(name.replace(".", "\\.").replace("*", ".*"));
        if (option.equalsIgnoreCase(name) || !name.startsWith("--") && option.equals("-" + name)) return true;
        return name.startsWith("--") && starts(option, name, 3);
    }

    private static boolean starts(String option, String name, int least) {
        return option.length() >= least && name.startsWith(option);
    }

    private static final Pattern VERSIONED = Pattern.compile("^(?:[A-Za-z0-9_.]+-)*(gcc|g\\+\\+|cc|c\\+\\+|clang|clang\\+\\+|clang-format)(?:-[0-9.]+)?$");

    /** Every file the program writes, judged as the file of a redirect. before: the words in front of the program. */
    List<String> written(String name, List<String> before, List<String> all) {
        List<String> args = words(all);
        List<String> out = new ArrayList<>();
        name = VERSIONED.matcher(name).replaceFirst("$1"); // gcc-13, x86_64-linux-gnu-gcc
        if (name.matches("python[0-9.]*") && args.contains("-m") && args.indexOf("-m") + 1 < args.size()) {
            int m = args.indexOf("-m") + 1;
            name = args.get(m);
            args = args.subList(m + 1, args.size());
        }
        switch (name) {
            case "tar", "bsdtar", "gtar" -> out.addAll(tar(args).written());
            case "zip" -> out.addAll(zip(args).written());
            case "jar" -> out.addAll(jar(args));
            case "7z", "7za" -> {
                List<String> ops = operands("", args);
                if (ops.size() > 1 && Set.of("a", "u", "d", "rn").contains(ops.get(0))) out.add(extension(ops.get(1), ".7z"));
                if (args.contains("-sdel") && ops.size() > 2) out.addAll(ops.subList(2, ops.size()));
            }
            case "ar" -> {
                if (args.size() > 1 && args.get(0).matches("-?[a-zA-Z]*[rqdms][a-zA-Z]*")) out.add(args.get(1));
            }
            case "cpio" -> {
                if (args.stream().anyMatch(a -> a.equals("--create") || ShellCommand.shortFlag(a, "o"))) out.addAll(read(new Spec("FO --file", "HCMRE", "", false), args).written());
            }
            case "gzip", "gunzip", "pigz", "bzip2", "bunzip2", "xz", "unxz", "zstd", "unzstd" -> out.addAll(compressed(name, args));
            case "mkdir" -> operands("mZ", args).stream().filter(this::guardrailFolder).forEach(out::add);
            case "mktemp" -> out.addAll(mktemp(args));
            case "java" -> args.forEach(a -> javaFile(a, out));
            case "keytool" -> {
                if (args.stream().noneMatch(a -> a.equals("-list") || a.equals("-exportcert") || a.equals("-certreq"))) table(name, args, out);
            }
            case "ssh-keygen" -> {
                if (args.stream().noneMatch(a -> ShellCommand.shortFlag(a, "lyeFiB"))) table(name, args, out);
            }
            case "go" -> {
                table(name, args, out);
                List<String> packages = operands("", args);
                out.removeIf(o -> (o.endsWith("/") || folder(o)) && !holdsBinary(o, packages.isEmpty() ? "" : packages.get(packages.size() - 1)));
            }
            default -> table(name, args, out);
        }
        out.addAll(backups(name, before, args));
        // go build -o "$out": a name the guard cannot resolve stays allowed here, as it was; only a name it can read is judged
        return named(out);
    }

    /** The files that are there and that a formatter, a fixer or an editor changes in place. As with sed -i, one outside the repository is free. */
    List<String> changed(String name, List<String> all) {
        List<String> args = words(all);
        int m = name.matches("python[0-9.]*") ? args.indexOf("-m") + 1 : 0;
        if (m > 0 && m < args.size()) return named(edited(args.get(m), args.subList(m + 1, args.size())));
        return named(edited(VERSIONED.matcher(name).replaceFirst("$1"), args));
    }

    private static List<String> named(List<String> files) {
        files.removeIf(w -> w.isBlank() || w.equals("-") || ShellRules.expandHome(w).indexOf('$') >= 0 || w.indexOf('`') >= 0);
        return files;
    }

    private void table(String name, List<String> args, List<String> out) {
        Spec spec = TABLE.get(name);
        if (spec == null) return;
        Read r = read(spec, args);
        out.addAll(r.written());
        List<String> ops = r.operands();
        switch (spec.operand()) {
            case "all" -> out.addAll(ops);
            case "last" -> {
                if (!ops.isEmpty()) out.add(ops.get(ops.size() - 1));
            }
            case "1" -> ops.stream().filter(o -> !o.matches("[0-9.]+")).findFirst().ifPresent(out::add);
            case "2" -> {
                if (ops.size() > 1) out.add(ops.get(1));
            }
            case "prefix" -> {
                if (ops.size() > 1) out.add(ops.get(1) + "aa");
            }
            default -> { }
        }
    }

    // go build -o DIR ./cmd/app writes DIR/app: no change of the folder. Only a guardrail file it would make there counts.
    private boolean holdsBinary(String dir, String from) {
        String binary = Fs.fileName(Fs.stripTrailingSlashes(from)).replaceFirst("\\.go$", "");
        return guarded(dir) || !binary.isBlank() && !binary.startsWith(".") && guarded(Fs.stripTrailingSlashes(dir) + "/" + binary);
    }

    // The words without redirects and without the file of an input redirect.
    private List<String> words(List<String> args) {
        List<String> out = new ArrayList<>();
        for (int i = 0; i < args.size(); i++) {
            if (WriteRules.redirect(args.get(i))) i++;
            else if (!inputFiles.contains(args.get(i))) out.add(args.get(i));
        }
        return out;
    }

    private List<String> operands(String values, List<String> args) {
        return read(new Spec("-", values, "", false), args).operands();
    }

    private static String extension(String file, String end) {
        return Fs.fileName(file.replace('\\', '/')).contains(".") ? file : file + end;
    }

    private Path path(String word) {
        return g.folders.standIn(ShellRules.expandHome(word)).normalize();
    }

    private boolean folder(String word) {
        try {
            return Files.isDirectory(path(word));
        } catch (RuntimeException e) {
            return false;
        }
    }

    private boolean guarded(String word) {
        Locks.Snapshot locks = Locks.current(g.root);
        return g.files.writeTargets(ShellRules.expandHome(word)).stream().anyMatch(rel -> g.files.isProtected(rel, locks));
    }

    // An empty folder below .sdlc/ or among the code is no change; one among the guardrails holds what the next command puts there.
    private boolean guardrailFolder(String word) {
        return !g.files.relative(ShellRules.expandHome(word)).startsWith(".sdlc") && guarded(word);
    }

    // what an archiver writes, and the files it takes away once they are in the archive
    private record Archive(List<String> written, List<String> removed) {}

    private static final String TAR_VALUES = "bCfFgHIKLNTVX";

    private static Archive tar(List<String> args) {
        List<String> files = new ArrayList<>(), members = new ArrayList<>();
        boolean makes = false, removes = false;
        String in = "";
        for (int i = 0; i < args.size(); i++) {
            String a = args.get(i);
            boolean bundle = i == 0 && a.matches("[a-zA-Z]+"); // tar cbf 20 FILE: the values follow in the order of their letters
            if (a.startsWith("--")) {
                int eq = a.indexOf('=');
                String option = eq < 0 ? a : a.substring(0, eq);
                if (List.of("--create", "--append", "--update", "--concatenate", "--catenate", "--delete").stream().anyMatch(o -> starts(option, o, 4))) makes = true;
                else if (starts(option, "--remove-files", 5)) removes = true;
                else if (starts(option, "--file", 5) && (eq >= 0 || i + 1 < args.size())) files.add(eq >= 0 ? a.substring(eq + 1) : args.get(++i));
                else if (starts(option, "--directory", 4) && (eq >= 0 || i + 1 < args.size())) in = eq >= 0 ? a.substring(eq + 1) : args.get(++i);
            } else if (bundle || a.startsWith("-") && a.length() > 1) {
                for (int k = bundle ? 0 : 1; k < a.length(); k++) {
                    char c = a.charAt(k);
                    makes |= "cruA".indexOf(c) >= 0;
                    if (TAR_VALUES.indexOf(c) < 0) continue;
                    boolean attached = !bundle && k + 1 < a.length();
                    String value = attached ? a.substring(k + 1) : i + 1 < args.size() ? args.get(++i) : "";
                    if (c == 'f') files.add(value);
                    if (c == 'C') in = value;
                    if (attached) break;
                }
            } else members.add(in.isEmpty() || a.startsWith("/") ? a : Fs.stripTrailingSlashes(in) + "/" + a);
        }
        return makes ? new Archive(files, removes ? members : List.of()) : new Archive(List.of(), List.of());
    }

    // zip's options of two letters: these take a value, the rest of the list takes none
    private static final Set<String> ZIP_VALUES = Set.of("tt", "TT", "UN", "ds"), ZIP_FLAGS = Set.of("db", "dc", "dd", "df", "dg", "du", "dv", "la", "li", "ll", "ws", "nw", "ic",
            "FF", "FS", "FI", "MM", "RE", "sb", "sc", "sd", "so", "sp", "sv");

    private static Archive zip(List<String> args) {
        List<String> files = new ArrayList<>(), names = new ArrayList<>();
        boolean moves = false;
        for (int i = 0; i < args.size(); i++) {
            String a = args.get(i), next = i + 1 < args.size() ? args.get(i + 1) : "";
            if (a.startsWith("--") && a.length() > 2) {
                int eq = a.indexOf('=');
                String option = eq < 0 ? a : a.substring(0, eq);
                moves |= starts(option, "--move", 4);
                if (!starts(option, "--output-file", 5) && !starts(option, "--logfile-path", 6)) continue;
                files.add(eq < 0 ? next : a.substring(eq + 1));
                if (eq < 0) i++;
                continue;
            }
            if (!a.startsWith("-") || a.length() == 1) {
                names.add(a);
                continue;
            }
            for (int k = 1; k < a.length(); ) {
                String two = a.substring(k, Math.min(a.length(), k + 2));
                char c = a.charAt(k);
                if (two.equals("sf")) return new Archive(List.of(), List.of()); // only shows the files
                boolean out = two.equals("lf") || c == 'O';
                boolean value = out || ZIP_VALUES.contains(two) || !ZIP_FLAGS.contains(two) && "bntPZ".indexOf(c) >= 0;
                int end = k + (two.equals("lf") || ZIP_VALUES.contains(two) || ZIP_FLAGS.contains(two) ? 2 : 1);
                moves |= c == 'm' && end == k + 1;
                if (value) {
                    if (end == a.length()) i++;
                    if (out) files.add(end == a.length() ? next : a.substring(end));
                    break;
                }
                k = end;
            }
        }
        if (!names.isEmpty()) files.add(extension(names.get(0), ".zip"));
        return new Archive(files, moves && names.size() > 1 ? names.subList(1, names.size()) : List.of());
    }

    private List<String> jar(List<String> args) {
        if (args.isEmpty()) return List.of();
        String first = args.get(0);
        if (first.startsWith("--") || first.startsWith("-") && first.indexOf('f') < 0) { // jar -c -f FILE
            boolean makes = args.stream().anyMatch(a -> a.equals("--create") || a.equals("--update") || ShellCommand.shortFlag(a, "cu"));
            return makes ? read(new Spec("f --file", "Cme", "", false), args).written() : List.of();
        }
        String letters = first.startsWith("-") ? first.substring(1) : first;
        if (!letters.matches("[a-zA-Z0]*[cu][a-zA-Z0]*") || letters.indexOf('f') < 0) return List.of();
        int at = 1 + (int) letters.substring(0, letters.indexOf('f')).chars().filter(c -> c == 'm' || c == 'e').count(); // jar cmf MANIFEST FILE
        return at < args.size() ? List.of(args.get(at)) : List.of();
    }

    // gzip FILE puts FILE.gz in its place, gunzip FILE.gz makes FILE; -c, -t and -l write no file, -k keeps the first.
    private List<String> compressed(String name, List<String> args) {
        if (args.stream().anyMatch(a -> ShellCommand.shortFlag(a, "ctl") || Set.of("--stdout", "--to-stdout", "--test", "--list").contains(a))) return List.of();
        boolean zstd = name.endsWith("zstd");
        List<String> out = new ArrayList<>(zstd ? read(new Spec("o", "DTM", "", false), args).written() : List.of());
        boolean keeps = zstd ? !args.contains("--rm") : args.stream().anyMatch(a -> ShellCommand.shortFlag(a, "k") || a.equals("--keep"));
        boolean opens = name.startsWith("un") || name.contains("un") || args.stream().anyMatch(a -> ShellCommand.shortFlag(a, "d") || starts(a, "--decompress", 4) || starts(a, "--uncompress", 4));
        for (String f : operands(zstd ? "oDTM" : "S", args)) {
            if (!keeps) out.add(f);
            if (opens && FileRules.isGlob(f)) continue; // *.gz makes files of any name, none of them known to be a guardrail file
            out.add(opens ? f.replaceFirst("\\.(gz|bz2|xz|zst|Z)$", "") : f + (name.contains("bz") ? ".bz2" : name.contains("xz") ? ".xz" : zstd ? ".zst" : ".gz"));
        }
        return out;
    }

    private List<String> mktemp(List<String> args) {
        List<String> dirs = read(new Spec("p --tmpdir", "", "", false), args.stream().filter(a -> !a.equals("--tmpdir")).toList()).written();
        List<String> out = new ArrayList<>(dirs);
        if (dirs.isEmpty() && args.stream().noneMatch(a -> a.equals("--tmpdir") || ShellCommand.shortFlag(a, "t"))) out.addAll(operands("p", args));
        return out;
    }

    private static final Pattern JAVA_FILE = Pattern.compile("-XX:(?:ErrorFile|HeapDumpPath|LogFile|SharedArchiveFile|ArchiveClassesAtExit)=(.+)"
            + "|-XX:StartFlightRecording[=:](?:.*,)?filename=([^,]+).*|-Xloggc:(.+)|-Xlog:[^:]*:(?:file=)?([^:]+).*");

    private static void javaFile(String word, List<String> out) {
        var m = JAVA_FILE.matcher(word);
        if (!m.matches()) return;
        for (int k = 1; k <= m.groupCount(); k++) if (m.group(k) != null && !m.group(k).matches("stdout|stderr")) out.add(m.group(k));
    }

    // The options of these programs that stand alone.
    private static final Pattern NO_VALUE = Pattern.compile("--|-[a-zA-Z]*[wiqSsEekPyvluar]|--(?:no-.*|ignore-unknown|with-node-modules|insert-pragma|require-pragma|check-ignore-pragma|error-on-unmatched-pattern|recursive|aggressive|write|fix|fix-only|unsafe|unsafe-fixes|apply|apply-unsafe|in-?place|quiet|verbose|cache|preview|fast|safe|force|simplify"
            + "|single-quote|jsx-single-quote|use-tabs|semi|bracket-same-line|check|diff|debug|atomic|overwrite-in-place)");

    // The files a formatter, a fixer or an editor changes in place: only a file that is there and is named. A folder it is given stays
    // its own choice, and so does a pattern ("**/*.md").
    private List<String> edited(String name, List<String> args) {
        String sub = args.stream().filter(a -> !a.startsWith("-")).findFirst().orElse("");
        java.util.function.Predicate<String> has = p -> args.stream().anyMatch(a -> a.matches(p));
        boolean edits = switch (name) {
            case "prettier" -> has.test("--write(=true)?|-[a-zA-Z]*w[a-zA-Z]*");
            case "clang-format" -> has.test("--?i(=true)?");
            case "autopep8" -> has.test("-[a-z]*i[a-z]*|--in-place");
            case "gofmt", "goimports", "gofumpt", "shfmt" -> has.test("--?w(=true)?|-[a-z]*w|--write");
            case "eslint", "stylelint" -> has.test("--fix(=true)?");
            case "biome" -> Set.of("format", "check", "lint").contains(sub) && has.test("--(write|fix|apply|apply-unsafe)(=true)?");
            case "deno" -> sub.equals("fmt") && !has.test("--check");
            case "ruff" -> sub.equals("format") ? !has.test("--check|--diff") : has.test("--fix|--fix-only|--unsafe-fixes");
            case "black", "isort", "rustfmt" -> !has.test("--check|--diff|--check-only|-c");
            case "yq" -> has.test("--inplace|--in-place|-[a-zA-Z]*i[a-zA-Z]*");
            case "gawk" -> args.contains("inplace");
            case "dos2unix", "unix2dos", "mac2unix", "unix2mac", "ed" -> true;
            case "ex", "vi", "vim", "nvim" -> !has.test("-[a-zA-Z]*[RM]") && has.test("-[a-zA-Z]*[esc]|\\+.*|--headless");
            default -> false;
        };
        List<String> out = new ArrayList<>();
        if (!edits) return out;
        boolean verb = Set.of("ruff", "biome", "deno").contains(name);
        for (int i = 0; i < args.size(); i++) {
            // the word behind an option that may take a value (--config eslint.config.js) is no file to change
            if (i > 0 && args.get(i - 1).startsWith("-") && args.get(i - 1).indexOf('=') < 0 && !NO_VALUE.matcher(args.get(i - 1)).matches() || verb && args.get(i).equals(sub)) continue;
            for (String a : sdlc.util.ShellWords.braces(args.get(i))) {
                if (!a.startsWith("-") && !a.startsWith("+") && !FileRules.isGlob(a) && (guarded(a) || regular(a))) out.add(a);
            }
        }
        return out;
    }

    private boolean regular(String word) {
        try {
            return Files.isRegularFile(path(word));
        } catch (RuntimeException e) {
            return false;
        }
    }

    // cp -S .md x AGENTS keeps the AGENTS it replaces as AGENTS.md, and so do mv, ln, install, sed -i.md and perl -i.md.
    private List<String> backups(String name, List<String> before, List<String> args) {
        List<String> out = new ArrayList<>();
        if (name.equals("sed") || name.equals("perl")) {
            for (String a : args) {
                String end = a.startsWith("--") ? a.indexOf('=') > 0 && starts(a.substring(0, a.indexOf('=')), "--in-place", 4) ? a.substring(a.indexOf('=') + 1) : ""
                        : a.matches("-[nErsuzplaw0-9]*i.+") ? a.substring(a.indexOf('i') + 1) : "";
                if (end.isEmpty()) continue;
                for (String f : args) {
                    if (f.startsWith("-") || f.isBlank() || !regular(f)) continue;
                    String last = Fs.fileName(f.replace('\\', '/')), dir = f.substring(0, f.length() - last.length());
                    String kept = end.contains("*") ? end.replace("*", last) : last + end;
                    out.add(kept.contains("/") ? kept : dir + kept);
                }
            }
            return out;
        }
        if (!Set.of("cp", "mv", "ln", "install").contains(name)) return out;
        List<String> ends = new ArrayList<>(read(new Spec("S --suffix", "tmgo", "", false), args).written());
        if (ends.isEmpty() && args.stream().anyMatch(a -> ShellCommand.shortFlag(a, "b") || a.startsWith("--b"))) ends.addAll(suffixes(before));
        if (ends.isEmpty()) return out;
        List<String> ops = operands("Stmgo", args);
        for (String o : ops) for (String end : ends) out.add(o + end); // which operand is replaced hardly matters: only a guardrail name counts
        if (!ops.isEmpty() && folder(ops.get(ops.size() - 1))) {
            for (String o : ops) for (String end : ends) out.add(Fs.stripTrailingSlashes(ops.get(ops.size() - 1)) + "/" + Fs.fileName(Fs.stripTrailingSlashes(o)) + end);
        }
        out.removeIf(f -> f.indexOf('$') >= 0 || !guarded(f));
        return out;
    }

    static List<String> suffixes(List<String> before) {
        String name = "SIMPLE_BACKUP_SUFFIX=";
        return before.stream().filter(w -> w.startsWith(name)).map(w -> w.substring(name.length())).toList();
    }

    // mv docs old, tar --remove-files, zip -m, gzip -r: a folder that goes takes the guardrail files below it along.
    Decision taken(String name, List<String> all) {
        List<String> args = words(all), gone;
        switch (name) {
            case "mv", "move", "move-item", "mi" -> {
                gone = new ArrayList<>(operands("tS", args));
                boolean named = args.stream().anyMatch(a -> a.startsWith("-t") || starts(a.split("=", 2)[0], "--target-directory", 3) || a.equalsIgnoreCase("-destination"));
                if (!named && !gone.isEmpty()) gone.remove(gone.size() - 1);
            }
            case "tar", "bsdtar", "gtar" -> gone = tar(args).removed();
            case "zip" -> gone = zip(args).removed();
            case "gzip", "gunzip", "pigz", "bzip2", "xz", "unxz", "zstd" -> gone = args.stream().anyMatch(a -> ShellCommand.shortFlag(a, "r") || a.equals("--recursive")) ? compressed(name, args) : List.of();
            default -> gone = List.of();
        }
        for (String w : gone) {
            String held = below(w);
            if (held != null) return Decision.deny("`" + sdlc.util.SafeOut.oneLine(name) + "` takes `" + sdlc.util.SafeOut.oneLine(w) + "` away with the guardrail files below it (`" + held + "`). Name the other files.");
        }
        return null;
    }

    /** What the archivers take away: judged like the files rm names. */
    List<String> removed(String name, List<String> all) {
        return switch (name) {
            case "tar", "bsdtar", "gtar" -> tar(words(all)).removed();
            case "zip" -> zip(words(all)).removed();
            default -> List.of();
        };
    }

    // The first guardrail file or folder that is there below this folder, or null.
    private String below(String word) {
        if (word.indexOf('$') >= 0) return null;
        List<String> names = new ArrayList<>(List.of(word));
        if (FileRules.isGlob(word)) {
            List<Path> hits = g.files.expandGlob(ShellRules.expandHome(word));
            names = hits == null ? List.of() : hits.stream().map(Path::toString).toList();
        }
        for (String n : names) {
            for (String rel : new LinkedHashSet<>(g.files.writeTargets(ShellRules.expandHome(n)))) {
                if (rel.startsWith("..") || !folder(n)) continue;
                String prefix = rel.isEmpty() || rel.equals(".") ? "" : Fs.stripTrailingSlashes(rel) + "/";
                for (String glob : g.cfg.list("paths.protected")) {
                    String p = Glob.normalize(glob);
                    int star = FileRules.firstGlob(p);
                    String fixed = star < 0 ? p : p.substring(0, p.lastIndexOf('/', star) + 1);
                    if (!fixed.isEmpty() && p.startsWith(prefix) && Files.exists(g.root.resolve(fixed))) return fixed;
                }
            }
        }
        return null;
    }

    /** The command a program runs with the words it is given, and the folder it runs it in (null: the same). */
    record Inner(List<String> words, String folder) {}

    // The options in front of the command: those that take the next word, and those that stand alone.
    private record Runner(Set<String> values, Set<String> alone) {}

    private static final Map<String, Runner> RUNNERS = new HashMap<>();

    private static void runner(String names, String values, String alone) {
        for (String n : names.split(" ")) RUNNERS.put(n, new Runner(Set.of(values.split(" ")), Set.of(alone.split(" "))));
    }

    static {
        runner("uv uvx", "--project --directory --with --with-editable --with-requirements --python -p --extra --no-extra --group --no-group --only-group --env-file --package --from"
                + " --index --default-index --index-url -i --extra-index-url --find-links -f --index-strategy --keyring-provider --resolution --prerelease --exclude-newer --link-mode"
                + " --config-setting -C --config-file --cache-dir --color --upgrade-package -P --reinstall-package --refresh-package --no-build-package --no-binary-package"
                + " --allow-insecure-host --python-preference --python-platform",
                "-q --quiet -v --verbose --no-sync --frozen --locked --isolated --active --exact --no-project --all-extras --dev --no-dev --only-dev --all-groups --no-default-groups"
                + " --no-editable --all-packages --no-env-file --offline -n --no-cache --refresh -U --upgrade --reinstall --no-index --managed-python --no-managed-python"
                + " --no-python-downloads --no-progress --no-config --native-tls --compile-bytecode --no-build --no-binary --no-sources");
        runner("poetry", "-C --directory -P --project", "-q --quiet -v -vv -vvv --verbose -n --no-interaction --ansi --no-ansi --no-plugins --no-cache");
        runner("pdm", "-p --project --venv -c --config", "-q --quiet -v --verbose -s --site-packages -g --global -n --non-interactive --recreate");
        runner("pipenv", "--python --pypi-mirror", "-q --quiet -v --verbose --site-packages --clear");
        runner("conda mamba micromamba", "-n --name -p --prefix --cwd -r --root-prefix -e --env", "-q --quiet -v --verbose --no-capture-output --live-stream --clean-env --debug-wrapper-scripts --dev");
        runner("hatch", "-e --env -p --project --config --data-dir --cache-dir", "-q --quiet -v --verbose --color --no-color --interactive --no-interactive");
        runner("rye", "--pyproject", "-q --quiet -v --verbose");
        runner("pixi", "--manifest-path -e --environment --color", "-q --quiet -v --verbose --frozen --locked --clean-env --no-progress");
        runner("npx pnpx bunx npm", "-p --package --registry --cache --userconfig --loglevel", "-y --yes --no --no-install -q --quiet --silent --offline --prefer-offline --prefer-online --bun --ignore-existing");
        runner("pnpm", "-C --dir --reporter --loglevel", "-s --silent --color --no-color --offline");
        runner("yarn", "--cwd", "-s --silent -q --quiet --offline --verbose");
        runner("bun", "--cwd", "--bun -b --silent");
    }

    // pnpm, yarn and bun run an installed tool by its name. Any other word is a script of package.json or a command of their own.
    private static final Set<String> NODE_TOOLS = Set.of("prettier", "eslint", "stylelint", "tsc", "jest", "vitest", "biome");
    private static final Set<String> CACHES = Set.of("ccache", "sccache", "distcc");
    private static final Set<String> NODE = Set.of("npx", "pnpx", "bunx", "npm", "pnpm", "yarn", "bun");

    static Inner inner(String name, List<String> args) {
        if (name.equals("valgrind")) {
            int at = 0;
            while (at < args.size() && args.get(at).startsWith("-")) at++; // its options hold their value: --tool=memcheck
            return new Inner(args.subList(at, args.size()), null);
        }
        if (CACHES.contains(name)) return args.isEmpty() || args.get(0).startsWith("-") ? null : new Inner(args, null);
        if (name.equals("cmake")) return args.size() > 2 && args.get(0).equals("-E") ? cmake(args.get(1), args.subList(2, args.size())) : null;
        Runner runner = RUNNERS.get(name);
        if (runner == null) return null;
        boolean node = NODE.contains(name), verb = !Set.of("npx", "pnpx", "bunx", "uvx").contains(name);
        String folder = null;
        for (int i = 0; i < args.size(); i++) {
            String a = args.get(i), option = a.split("=", 2)[0];
            boolean end = a.equals("--");
            if (end && (verb || ++i == args.size())) return null;
            if (!verb && name.equals("uv") && (a.equals("-m") || a.equals("--module")) && i + 1 < args.size()) { // uv run -m black FILE
                List<String> words = new ArrayList<>(List.of("python3", "-m"));
                words.addAll(args.subList(i + 1, args.size()));
                return new Inner(words, folder);
            }
            if (!end && a.startsWith("-") && a.length() > 1) {
                boolean glued = a.indexOf('=') > 0, value = runner.values().contains(option);
                // an option not known here: which word is the command is not sure, and nothing is judged. A workspace is another folder.
                if (!value && !runner.alone().contains(option) && !(glued && a.startsWith("--")) || node && option.matches("--(filter|workspaces?|prefix)")) return null;
                if (value && !glued && ++i == args.size()) return null;
                if (value && Set.of("--directory", "--cwd", "--dir").contains(option) || a.equals("-C") && !name.equals("uv") && !name.equals("uvx")) folder = glued ? a.substring(a.indexOf('=') + 1) : args.get(i);
                continue;
            }
            if (verb && (a.equals(node ? "exec" : "run") || node && Set.of("x", "dlx").contains(a))) {
                verb = false;
                continue;
            }
            if (verb && name.equals("uv") && a.equals("tool") && i + 1 < args.size() && args.get(i + 1).equals("run")) continue; // uv tool run is uvx
            if (verb && a.equals("run") && i + 1 < args.size() && NODE_TOOLS.contains(args.get(i + 1)) && !name.equals("npm")) continue; // bun run prettier, yarn run prettier
            if (verb && (!node || name.equals("npm") || !NODE_TOOLS.contains(a))) return null;
            List<String> words = new ArrayList<>(args.subList(i, args.size()));
            if (name.equals("hatch")) words.set(0, words.get(0).substring(words.get(0).indexOf(':') + 1)); // hatch run ENV:COMMAND
            if (name.equals("npm") || name.equals("npx")) words.remove("--"); // npm exec prettier -- --write FILE
            if (node || name.equals("uvx")) words.set(0, words.get(0).replaceFirst("(?<=.)@[^/]*$", "")); // npx prettier@3
            return words.get(0).isEmpty() ? null : new Inner(words, folder);
        }
        return null;
    }

    // cmake -E runs small tools of its own: each is read as the tool of the shell that does the same
    private static Inner cmake(String tool, List<String> args) {
        List<String> words = new ArrayList<>();
        switch (tool) {
            case "env", "time" -> words.add(tool);
            case "chdir" -> {
                return new Inner(args.subList(args.get(1).equals("--") ? 2 : 1, args.size()), args.get(0));
            }
            case "copy", "copy_if_different", "copy_if_newer" -> words.add("cp");
            case "copy_directory", "copy_directory_if_different", "copy_directory_if_newer" -> {
                words.addAll(List.of("cp", "-r"));
                for (String a : args.subList(0, args.size() - 1)) words.add(Fs.stripTrailingSlashes(a) + "/.");
                words.add(args.get(args.size() - 1));
                return new Inner(words, null);
            }
            case "rename" -> words.add("mv");
            case "rm", "remove" -> words.add("rm");
            case "remove_directory" -> words.addAll(List.of("rm", "-r"));
            case "make_directory" -> words.addAll(List.of("mkdir", "-p"));
            case "touch" -> words.add("touch");
            case "create_symlink" -> words.addAll(List.of("ln", "-s"));
            case "create_hardlink" -> words.add("ln");
            case "tar" -> words.add("tar");
            default -> {
                return null;
            }
        }
        words.addAll(args);
        return new Inner(words, null);
    }
}
