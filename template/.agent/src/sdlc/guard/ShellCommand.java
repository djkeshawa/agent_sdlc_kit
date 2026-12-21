package sdlc.guard;

import java.util.List;

// One fully expanded command. Both the unknown-target and write checks use the same reading of its operands.
record ShellCommand(List<String> raw, List<String> words, String name, List<String> args, WriteRules.Written written) {
    static ShellCommand read(List<String> raw, int at, WriteRules write) {
        List<String> words = raw.subList(at, raw.size());
        String name = ShellRules.baseName(words.get(0));
        List<String> args = words.subList(1, words.size());
        return new ShellCommand(raw, words, name, args, write.written(name, raw, at + 1));
    }

    // Only bundles made entirely of ASCII letters, never long flags or a flag with a value attached.
    static boolean shortFlag(String word, String any) {
        if (!word.startsWith("-")) return false;
        boolean found = false;
        for (int i = 1; i < word.length(); i++) {
            char c = word.charAt(i);
            if (!(c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z')) return false;
            if (any.indexOf(c) >= 0) found = true;
        }
        return found;
    }

    String cmd() {
        return words.get(0);
    }

    String firstArg() {
        return words.size() > 1 ? words.get(1) : "";
    }
}
