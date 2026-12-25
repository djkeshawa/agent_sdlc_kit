package sdlc.guard;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

// The words of one git command as git reads them: the options before the subcommand, the folder -C names, options cut short or
// grouped, the paths with their pathspec magic, and the files the command is told to write. It only reads: the rules are in GitRules
// and WriteRules.
// sub: the subcommand, "" without one. args: the words after it. folder: where -C leads, "" without one, null where the guard cannot tell.
record GitWords(Path root, String sub, List<String> args, String folder, List<String> settings, boolean icase) {
    // the options before the subcommand that take the next word
    static final Set<String> VALUED = Set.of("-C", "-c", "--config-env", "--namespace", "--attr-source", "--shallow-file", "--git-dir", "--work-tree", "--super-prefix");
    private static final Pattern REDIRECT = Pattern.compile("^[0-9]*(>>?|>\\||&>>?|<>|>&|<&|<<<|<<-?|<)$");
    private static final Pattern HERE = Pattern.compile("^(\\$PWD|\\$\\{PWD}|\\$\\(\\s*pwd\\s*\\)|`\\s*pwd\\s*`)(?=/|$)");
    private static final Pattern TOP = Pattern.compile("^(\\$\\(\\s*git rev-parse --show-toplevel\\s*\\)|`\\s*git rev-parse --show-toplevel\\s*`)(?=/|$)");
    private static final Pattern LONG_MAGIC = Pattern.compile("^:\\(([^)]*)\\)(.*)$", Pattern.DOTALL);
    private static final Pattern SHORT_MAGIC = Pattern.compile("^:([/!^]*):?(.*)$", Pattern.DOTALL);
    private static final Set<String> DIFFS = Set.of("diff", "log", "show", "whatchanged", "shortlog", "reflog", "stash", "range-diff", "diff-tree", "diff-index", "diff-files");

    static GitWords read(Path root, List<String> words) {
        String folder = "";
        boolean icase = false;
        List<String> settings = new ArrayList<>();
        int i = 0;
        for (; i < words.size() && words.get(i).startsWith("-"); i++) {
            String a = words.get(i);
            icase |= a.equals("--icase-pathspecs");
            if (!VALUED.contains(a) || i + 1 >= words.size()) continue;
            String value = words.get(++i);
            if (a.equals("-c")) settings.add(value);
            if (a.equals("-C") && folder != null) {
                String to = place(root, value);
                folder = unknown(to) ? null : absolute(to) || folder.isEmpty() ? to : to.isEmpty() ? folder : String.join("/", folder, to);
            }
        }
        boolean named = i < words.size();
        return new GitWords(root, named ? words.get(i) : "", named ? words.subList(i + 1, words.size()) : List.of(), folder, settings, icase);
    }

    private static boolean unknown(String word) {
        return word.indexOf('$') >= 0 || word.indexOf('`') >= 0;
    }

    private static boolean absolute(String word) {
        return word.startsWith("/") || word.matches("^[A-Za-z]:[/\\\\].*");
    }

    // "$PWD" and "$(pwd)" are the folder the command runs in, "$(git rev-parse --show-toplevel)" is the top of the repository
    private static String place(Path root, String word) {
        String here = HERE.matcher(word).replaceFirst(".");
        return ShellRules.expandHome(TOP.matcher(here).replaceFirst(Matcher.quoteReplacement(root.toString().replace('\\', '/'))));
    }

    // Whether a long option is given, in full or cut short to at least `min` characters.
    boolean has(String full, int min) {
        return options().stream().anyMatch(a -> GitRules.abbrev(a, full, min));
    }

    // Whether a short option is given, alone or grouped. `valued`: the short options of the command that take a value, which ends a group.
    boolean has(char option, String valued) {
        return options().stream().anyMatch(a -> at(a, option, valued) > 0);
    }

    private List<String> options() {
        int end = args.indexOf("--");
        return end < 0 ? args : args.subList(0, end);
    }

    private static int at(String a, char option, String valued) {
        if (!a.startsWith("-") || a.startsWith("--")) return -1;
        for (int i = 1; i < a.length(); i++) {
            if (a.charAt(i) == option) return i;
            if (valued.indexOf(a.charAt(i)) >= 0) return -1;
        }
        return -1;
    }

    // The values of an option: -o F, -oF, -ko F, --output F, --output=F, --outp F. Words after `--` count too: git takes `--` itself as
    // the value of an option before it.
    List<String> values(char option, String valued, String full, int min) {
        List<String> out = new ArrayList<>();
        for (int i = 0; i < args.size(); i++) {
            String a = args.get(i);
            String next = i + 1 < args.size() ? args.get(i + 1) : "";
            int at = option == 0 ? -1 : at(a, option, valued);
            if (at > 0) out.add(at + 1 < a.length() ? a.substring(at + 1) : next);
            else if (GitRules.abbrev(a, full, min)) out.add(a.contains("=") ? a.substring(a.indexOf('=') + 1) : next);
        }
        return out;
    }

    // The words that are no option, no value of one and no redirection. After `--` every word is one. letters, names: the options that
    // take the next word, as in -Ws HEAD and --sou HEAD.
    private List<String> operands(String letters, String... names) {
        List<String> out = new ArrayList<>();
        boolean ended = false;
        for (int i = 0; i < args.size(); i++) {
            String a = args.get(i);
            if (REDIRECT.matcher(a).matches()) i++;
            else if (!ended && a.equals("--")) ended = true;
            else if (!ended && a.startsWith("-") && a.length() > 1) i += takesNext(a, letters, names) ? 1 : 0;
            else out.add(a);
        }
        return out;
    }

    private static boolean takesNext(String a, String letters, String... names) {
        for (int k = 0; k < letters.length(); k++) if (at(a, letters.charAt(k), letters) == a.length() - 1) return true;
        for (String name : names) if (!a.contains("=") && GitRules.abbrev(a, name, 4)) return true;
        return false;
    }

    // One path of a command. top: read from the top of the repository. exclude: all but this.
    record Spec(String path, boolean top, boolean exclude, boolean magic) {}

    static Spec spec(String word) {
        Matcher m = LONG_MAGIC.matcher(word);
        if (m.matches()) {
            List<String> magic = List.of(m.group(1).split("\\s*,\\s*"));
            return new Spec(m.group(2), magic.contains("top"), magic.contains("exclude"), true);
        }
        m = SHORT_MAGIC.matcher(word);
        if (m.matches()) return new Spec(m.group(2), m.group(1).contains("/"), m.group(1).matches(".*[!^].*"), true);
        return new Spec(word, false, false, false);
    }

    // The paths rm, mv, checkout and restore name. The first word of checkout is a commit where `--` or another path follows it.
    List<String> paths() {
        List<String> out = switch (sub) {
            case "checkout" -> operands("bB", "--conflict", "--orphan");
            case "restore" -> operands("s", "--source", "--conflict");
            default -> operands("");
        };
        if (!sub.equals("checkout") || out.isEmpty()) return out;
        int end = args.indexOf("--");
        boolean commit = end < 0 ? out.size() > 1 && !out.get(0).startsWith(":") : args.subList(0, end).contains(out.get(0));
        return commit ? out.subList(1, out.size()) : out;
    }

    // The commit that checkout or restore takes the paths from, or "" for the index.
    String commit() {
        if (sub.equals("restore")) return values('s', "", "--source", 4).stream().findFirst().orElse("");
        List<String> words = sub.equals("checkout") ? operands("bB", "--conflict", "--orphan") : List.of();
        return words.size() > paths().size() ? words.get(0) : "";
    }

    // The first word of checkout without `--`: a branch or commit, or a path. "" for any other command.
    String branchOrPath() {
        List<String> words = sub.equals("checkout") && !args.contains("--") ? operands("bB", "--conflict", "--orphan") : List.of();
        return words.isEmpty() ? "" : words.get(0);
    }

    // The path as the shell would name it: with the folder of -C, or the top of the repository, in front. null: the guard cannot tell the folder.
    String path(Spec s, String path) {
        String p = place(root, path);
        if (s.top()) return root.toString().replace('\\', '/') + "/" + p;
        if (absolute(p) || p.startsWith("~")) return p;
        return folder == null ? null : folder.isEmpty() ? p : p.isEmpty() ? folder : folder + "/" + p;
    }

    // Whether the paths take in all of the folder git runs in, or more: `.`, `./`, `src/..`, `:/`, "$PWD", `*`, or only paths left out.
    boolean whole(Path base) {
        boolean only = !paths().isEmpty();
        for (String word : paths()) {
            Spec s = spec(word);
            if (s.exclude()) continue;
            only = false;
            if (s.path().isEmpty() && s.magic() || s.path().replaceFirst("^(\\./)+", "").matches("[*/]+")) return true;
            String p = path(s, s.path());
            if (p == null || p.isBlank() || unknown(p)) continue;
            try {
                Path here = base.resolve(folder == null ? "" : folder).normalize();
                Path named = base.resolve(p).normalize();
                if (here.startsWith(named) || root.startsWith(named)) return true;
            } catch (RuntimeException e) {
                continue; // no path of this system
            }
        }
        return only;
    }

    // The files the command is told to write, as the shell would name them: --output of the commands that print a diff, -o of
    // archive, format-patch and the reports, the bundle, the file merge-file and checkout-index write.
    List<String> outputs() {
        List<String> out = new ArrayList<>();
        if (DIFFS.contains(sub) || sub.equals("format-patch")) out.addAll(values((char) 0, "", "--output", 8));
        switch (sub) {
            case "archive" -> out.addAll(values('o', "", "--output", 3));
            case "format-patch" -> {
                List<String> folders = new ArrayList<>(values('o', "vUMCBSGOlX", "--output-directory", 10));
                for (String s : settings) if (s.toLowerCase(Locale.ROOT).startsWith("format.outputdirectory=")) folders.add(s.substring(s.indexOf('=') + 1));
                folders.forEach(f -> out.add(f + "/0001.patch"));
            }
            case "bugreport", "diagnose" -> values('o', "s", "--output-directory", 3).forEach(f -> out.add(f + "/git-" + sub + ".txt"));
            case "bundle" -> {
                List<String> words = operands("");
                if (words.size() > 1 && words.get(0).equals("create")) out.add(words.get(1));
            }
            case "merge-file" -> {
                if (!has('p', "L") && !has("--stdout", 4)) operands("L", "--marker-size", "--diff-algorithm").stream().limit(1).forEach(out::add);
            }
            case "checkout-index" -> out.addAll(operands(""));
            case "lfs" -> {
                List<String> words = operands("");
                if (words.size() > 1 && Set.of("track", "untrack").contains(words.get(0)) && !args.contains("--dry-run") && !args.contains("-d")) out.add(".gitattributes");
            }
            default -> { }
        }
        out.removeIf(f -> f.isBlank() || f.equals("-"));
        // a folder the guard cannot tell stays in the name as a variable, so that the name is asked about like any other
        out.replaceAll(f -> {
            String p = path(spec(""), f);
            return p == null ? "$DIR/" + f : p;
        });
        return out;
    }

    // git restore --staged changes the index only, no file.
    boolean unstages() {
        return sub.equals("restore") && (has("--staged", 5) || has('S', "s")) && !has("--worktree", 3) && !has('W', "s");
    }

    // Whether the command changes files whose folder the guard must know: with an unreadable -C it cannot check them.
    boolean changesFiles() {
        return switch (sub) {
            case "rm", "mv", "apply", "am" -> true;
            case "restore" -> !unstages();
            case "checkout" -> args.contains("--") || paths().size() > 1;
            default -> false;
        };
    }

    // git clean that only prints: -n or --dry-run, also grouped (-fdn), and nothing that takes it back. -e takes a value.
    boolean dryRun() {
        List<String> read = new ArrayList<>();
        for (int i = 0; i < options().size(); i++) {
            String a = options().get(i);
            if (a.startsWith("--no")) return false;
            int e = at(a, 'e', "");
            read.add(e > 0 ? a.substring(0, e) : a);
            if (e > 0 && e == a.length() - 1 || GitRules.abbrev(a, "--exclude", 3) && !a.contains("=")) i++;
        }
        return read.stream().anyMatch(a -> GitRules.abbrev(a, "--dry-run", 3) || at(a, 'n', "") > 0);
    }

    // git apply and git am with the options that only print taken out where they do not count: --apply after --stat applies after all,
    // and the word after --exclude is a pattern, whatever it looks like.
    List<String> applied() {
        boolean applies = has("--apply", 4) || has("--no-check", 6);
        List<String> out = new ArrayList<>(List.of(sub));
        for (int i = 0; i < args.size(); i++) {
            String a = args.get(i);
            if (REDIRECT.matcher(a).matches() || (GitRules.abbrev(a, "--exclude", 4) || GitRules.abbrev(a, "--include", 4)) && !a.contains("=")) i++;
            else if (!applies || !Set.of("--check", "--stat", "--numstat", "--summary").contains(a)) out.add(a);
        }
        return out;
    }
}
