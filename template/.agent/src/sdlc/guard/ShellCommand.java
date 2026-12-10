package sdlc.guard;

import java.util.List;

// stdin: the file of the command's `< FILE` (or `0< FILE`), which ShellRules takes out of its words; null when it has none.
record ShellCommand(List<String> raw, List<String> words, String stdin) {
    ShellCommand(List<String> raw, List<String> words) {
        this(raw, words, null);
    }

    String cmd() {
        return words.get(0);
    }

    String name() {
        return ShellRules.baseName(cmd());
    }

    List<String> args() {
        return words.subList(1, words.size());
    }

    private static final java.util.regex.Pattern REDIRECT = java.util.regex.Pattern.compile("^[0-9]*(>>?|>\\||&>>?|<>|>&|<&|<<<|<<-?|<)$");

    // The words after the name less the shell's redirections and their targets (2> /dev/null, > out.txt). `< FILE` and `<<< TEXT`
    // never reach a command: ShellRules takes them out first.
    List<String> plainArgs() {
        List<String> args = args(), out = new java.util.ArrayList<>();
        for (int k = 0; k < args.size(); k++) {
            if (REDIRECT.matcher(args.get(k)).matches()) k++;
            else out.add(args.get(k));
        }
        return out;
    }

    String firstArg() {
        return words.size() > 1 ? words.get(1) : "";
    }
}
