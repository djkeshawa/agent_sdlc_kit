package sdlc.guard;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

import sdlc.util.ShellWords;

/**
 * The commands that an option or a variable makes a program run: tar --checkpoint-action=exec=CMD, zip -TT CMD, LESSOPEN='|CMD %s'.
 * Each is judged as it is when it is typed alone, so tar -I zstd stays free. Programs whose every use asks (ssh, rsync) are not listed.
 */
final class HiddenCommands {
    private HiddenCommands() {}

    // The kit's own tool as a word, whatever runs it: the script, the command on the PATH, the jar of the small start at any path, a class of it.
    private static final Pattern KIT = Pattern.compile("(?i)(.*/)?(sdlc(\\.java|\\.exe|\\.bat|\\.cmd)?|sdlc[^/]*\\.jar)|sdlc[./](main|cli[./]start)");

    // bugs --build TEXT: the kit hands TEXT to sh -c, or cmd /c on Windows. The small start may leave the word bugs out. holdout --build is a
    // number, and echo only prints its words. Braces are read both ways, and what the shell may turn into --build or its text is judged too.
    // The file of a redirect stands among the words and is neither: sdlc <holdout bugs runs bugs.
    static Set<String> builds(ShellCommand c, Set<String> inputFiles) {
        String program = c.name();
        Set<String> out = new LinkedHashSet<>();
        if ((program.equals("echo") || program.equals("printf")) && !inputFiles.contains(c.words().get(0))) return out;
        boolean runs = ShellRules.INTERPRETERS.contains(program) || KIT.matcher(program).matches(); // ls sdlc "$@" runs no tool
        for (List<String> words : List.of(c.args(), c.args().stream().flatMap(a -> ShellWords.braces(a).stream()).toList())) {
            boolean kit = false;
            for (int i = -1; i < words.size(); i++) {
                String a = i < 0 ? program : words.get(i), next = i + 1 < words.size() ? words.get(i + 1) : null;
                if (kit && a.equals("--build") && next != null) out.add(next);
                if (kit && runs && (every(a) || a.startsWith("$") && a.contains("--build"))) out.add(a); // "$@", ${O:---build}
                if (kit && runs && next != null && next.indexOf(' ') >= 0 && (a.indexOf('$') >= 0 || a.indexOf('`') >= 0)) out.add(next); // $F 'a b'
                kit |= KIT.matcher(a.replace('\\', '/')).matches() && !("holdout".equals(next) && !inputFiles.contains(next));
            }
        }
        return out;
    }

    // "$@", ${O:---build}: one word that may stand for the option and its command, and names no program
    static boolean holdsMore(String word) {
        return word.startsWith("$") && word.indexOf(' ') < 0 && (every(word) || word.contains("--build"));
    }

    // $@, $*, ${a[@]}. Part by part: one pattern over the whole word takes half a minute on a word full of ${.
    private static boolean every(String word) {
        for (String part : word.split("}")) {
            int open = part.indexOf("${");
            if (part.contains("$@") || part.contains("$*") || open >= 0 && (part.indexOf('@', open) >= 0 || part.indexOf('*', open) >= 0)) return true;
        }
        return false;
    }

    static List<String> of(String program, List<String> args) {
        List<String> out = new ArrayList<>();
        switch (program) {
            case "tar", "gtar", "bsdtar" -> tar(args, out);
            case "zip" -> {
                values(args, "", "", out, "--unzip-command", "--unz");
                for (int i = 0; i < args.size(); i++) {
                    if (!args.get(i).matches("(?s)-[a-zA-Z0-9]*TT.*")) continue;
                    String glued = args.get(i).substring(args.get(i).indexOf("TT") + 2);
                    if (!glued.isEmpty()) out.add(glued);
                    else if (i + 1 < args.size()) out.add(args.get(i + 1));
                }
            }
            case "less", "more" -> args.stream().filter(a -> a.matches("(?s)\\+.*!.*")).forEach(a -> out.add(a.substring(a.indexOf('!') + 1))); // less '+!CMD'
            case "man" -> values(args, "P", "CRLmMSserEp", out, "--pager", "--pa");
            case "sort", "gsort" -> values(args, "", "", out, "--compress-program", "--co");
            case "split", "gsplit" -> {
                List<String> filters = new ArrayList<>();
                values(args, "", "", filters, "--filter", "--f");
                for (String f : filters) out.add(f.replaceAll("\\$(FILE\\b|\\{FILE\\})", "xaa")); // each piece's name; what it starts with is judged as split's output
            }
            case "install", "ginstall" -> values(args, "", "", out, "--strip-program", "--strip-");
            case "rg" -> values(args, "", "", out, "--pre", "--pre", "--hostname-bin", "--hostname-bin");
            default -> { }
        }
        return out;
    }

    // Programs that write nothing, whatever file they are given.
    private static final Set<String> READERS = Set.of("cat", "tac", "nl", "head", "tail", "wc", "ls", "stat", "file", "strings", "hexdump", "od", "bat", "batcat",
            "zcat", "bzcat", "xzcat", "zstdcat", "lz4cat", "lesspipe", "lesspipe.sh");
    private static final Pattern PDF = Pattern.compile("pdftotext(?: -[a-z]+)*(?: %s -)?"); // pdftotext a.pdf %s writes the second name

    /** rg --pre CMD, LESSOPEN='|CMD %s' and less '+!CMD %' run the command with the name of a file that is read, which the command alone
     *  does not show: rm is rm AGENTS.md there. The line need not name the files (rg x docs), so only a command that just reads is free. */
    static Decision onFiles(String program, List<String> args) {
        List<String> given = new ArrayList<>();
        if (program.equals("rg")) values(args, "", "", given, "--pre", "--pre");
        else if (program.equals("less") || program.equals("more")) of(program, args).stream().filter(c -> c.matches("(?s).*[%#].*")).forEach(given::add);
        return onFiles(given);
    }

    static Decision onFiles(List<String> commands) {
        for (String c : commands) {
            if (!reads(c)) return Decision.ask("`" + ShellRules.brief(c) + "` runs with the name of each file that is read, and the guard cannot see what it does to them. "
                    + "To go on without a question, use a program that only reads (cat, zcat, lesspipe, pdftotext).");
        }
        return Decision.allow();
    }

    private static boolean reads(String text) {
        String command = text.replaceAll("(?:[12&]?>>?\\s*/dev/null|2>&1)(?=\\s|$)", "").strip();
        if (command.matches("(?s).*(?:[>`]|\\$\\(|<\\().*")) return false;
        return ShellWords.commands(command, false, true).stream().filter(words -> !words.isEmpty())
                .allMatch(words -> READERS.contains(ShellRules.baseName(words.get(0))) || PDF.matcher(String.join(" ", words)).matches());
    }

    static List<String> variable(String name, String value) {
        return switch (name) {
            case "LESSOPEN", "LESSCLOSE" -> List.of(value.replaceFirst("^\\|{0,2}\\s*-?\\s*", "")); // |CMD, ||CMD and |-CMD read its output
            case "MANPAGER" -> List.of(value);
            case "TAR_OPTIONS" -> of("tar", words(value));
            case "ZIPOPT", "ZIP" -> of("zip", words(value));
            default -> List.of();
        };
    }

    private static List<String> words(String value) {
        List<String> out = new ArrayList<>();
        ShellWords.commands(value, false, true).forEach(out::addAll);
        return out;
    }

    private static final String TAR_VALUES = "bCfgHKLNTVX";

    private static void tar(List<String> args, List<String> out) {
        List<String> all = args;
        if (!args.isEmpty() && !args.get(0).startsWith("-")) { // tar cIf zstd x.tar src: the values follow in the order of the letters
            all = new ArrayList<>();
            int next = 1;
            for (char c : args.get(0).toCharArray()) {
                boolean value = (TAR_VALUES + "IF").indexOf(c) >= 0 && next < args.size();
                all.add("-" + c);
                if (value) all.add(args.get(next++));
            }
            all.addAll(args.subList(Math.min(next, args.size()), args.size()));
        }
        values(all, "IF", TAR_VALUES, out, "--use-compress-program", "--us", "--to-command", "--to-c", "--info-script", "--inf", "--new-volume-script", "--new-v",
                "--rsh-command", "--rs", "--rmt-command", "--rm");
        List<String> actions = new ArrayList<>();
        values(all, "", TAR_VALUES + "IF", actions, "--checkpoint-action", "--checkpoint-");
        for (String a : actions) if (a.startsWith("exec=")) out.add(a.substring("exec=".length()));
    }

    // The values of the short options `takes` and of the long ones, each given with the shortest start that is read as it.
    private static void values(List<String> args, String takes, String others, List<String> out, String... names) {
        for (int i = 0; i < args.size(); i++) {
            String a = args.get(i), next = i + 1 < args.size() ? args.get(i + 1) : null;
            if (a.equals("--")) return;
            if (a.startsWith("--")) {
                int eq = a.indexOf('=');
                String option = eq < 0 ? a : a.substring(0, eq);
                for (int n = 0; n < names.length; n += 2) {
                    if (!names[n].startsWith(option) || !option.startsWith(names[n + 1])) continue;
                    if (eq >= 0) out.add(a.substring(eq + 1));
                    else if (next != null) out.add(next);
                    if (eq < 0) i++;
                    break;
                }
            } else if (a.startsWith("-")) {
                for (int k = 1; k < a.length(); k++) {
                    boolean taken = takes.indexOf(a.charAt(k)) >= 0;
                    if (!taken && others.indexOf(a.charAt(k)) < 0) continue;
                    String value = k + 1 < a.length() ? a.substring(k + 1) : next;
                    if (k + 1 == a.length()) i++;
                    if (taken && value != null) out.add(value);
                    break;
                }
            }
        }
    }
}
