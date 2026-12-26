package sdlc.guard;

import java.util.ArrayList;
import java.util.List;

import sdlc.util.ShellWords;

/**
 * The commands that an option or a variable makes a program run: tar --checkpoint-action=exec=CMD, zip -TT CMD, LESSOPEN='|CMD %s'.
 * Each is judged as it is when it is typed alone, so tar -I zstd stays free. Programs whose every use asks (ssh, rsync) are not listed.
 */
final class HiddenCommands {
    private HiddenCommands() {}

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
