package sdlc.cli;

import java.util.LinkedHashMap;
import java.util.Map;

import sdlc.core.UsageException;

// The options each form of a command reads. An option it does not read is refused before anything runs: a misspelt
// --require-approval would otherwise switch that rule off unseen. A form not named here keeps its own answer to a wrong word.
// hook and git-hook are not named: the hosts and git write those calls, and a refusal there would stop every tool call or commit.
public final class Options {
    private Options() {}

    // V after an option: it takes the next word as its value. Every other option is a flag.
    private static final Map<String, String> FORMS = Map.ofEntries(
            Map.entry("check", "--base V --runs V --timeout V --no-run --no-lines --since V --max V --stop-hook --mandate V --require-approval --require-evidence"
                    + " --standalone --isolate --linked --acceptance V --strict-review --review-plan V --parallel --pr-report --reports V --out V --pull V --reviews V --events V"
                    + " --commits V --landed --records V"),
            Map.entry("mandate check", ""), Map.entry("mandate show", ""), Map.entry("mandate draft", ""), Map.entry("mandate list", ""), Map.entry("mandate approve", ""),
            Map.entry("upgrade", "--from V --version V --check"),
            Map.entry("doctor", ""),
            Map.entry("selftest", "--quick --kit-texts"),
            Map.entry("config", ""),
            Map.entry("status", ""), Map.entry("analyse", ""), Map.entry("verify", ""), Map.entry("trace", ""), Map.entry("sync", ""), Map.entry("classify", ""),
            Map.entry("check-pr", "--title V --story V"),
            Map.entry("docs find", ""), Map.entry("docs pull", ""), Map.entry("docs publish", "--file V"),
            Map.entry("approval", ""),
            Map.entry("mindmap", "--file V --out V"),
            Map.entry("repos sync", ""),
            Map.entry("tasks", ""), Map.entry("tasks create", "--create-anyway"),
            Map.entry("task start", ""), Map.entry("task finish", ""), Map.entry("task help", ""),
            Map.entry("review record", "--file V"),
            Map.entry("qa record", "--file V"),
            Map.entry("ci", "--pr V"),
            Map.entry("retro", "--comment"),
            Map.entry("jira get", "--comments V"), Map.entry("jira search", "--max V"), Map.entry("jira comment", "--file V --text V"),
            Map.entry("jira transitions", ""), Map.entry("jira transition", ""), Map.entry("jira link", "--title V"),
            Map.entry("catalog check", ""), Map.entry("catalog sync", ""), Map.entry("catalog graph", ""), Map.entry("catalog scan", "--write"),
            Map.entry("catalog cochange", "--min V"), Map.entry("catalog import-traces", "--file V"),
            Map.entry("stories create", "--create-anyway"),
            Map.entry("feature status", ""),
            Map.entry("tests lock", "--paths V"), Map.entry("tests", ""),
            Map.entry("holdout", "--build V"),
            Map.entry("eval collect", ""), Map.entry("eval score", "--runs V"),
            Map.entry("confluence", "--storage"));

    private static final Map<String, String> OTHER_NAMES = Map.of("analyze", "analyse", "mistakes", "retro");

    // Refuses an option the form does not read, an option written as --name=value, a word after a flag (it is not read), and an
    // option written with one dash or with a dash a page or a chat put in place of the two. check answers a word after its flags
    // itself, in words of its own, unless that word is such an option.
    public static void check(String[] a) {
        String form = form(a);
        if (form == null) return;
        Map<String, Boolean> known = of(form);
        for (int i = 1; i < a.length; i++) {
            if (!a[i].startsWith("--")) {
                misdashed(form, known, a[i]);
                continue;
            }
            String word = a[i];
            int eq = word.indexOf('=');
            String name = eq < 0 ? word : word.substring(0, eq);
            Boolean takesValue = known.get(name);
            if (takesValue == null) {
                throw new UsageException(name + " is not an option of `" + form + "`, so nothing ran. "
                        + (known.isEmpty() ? "It takes no options." : "Its options: " + String.join(", ", known.keySet()) + "."));
            }
            if (eq >= 0) {
                throw new UsageException(takesValue ? word + " is not read. Write the value as a word of its own: " + name + " " + word.substring(eq + 1)
                        : word + " is not read: " + name + " takes no value. Write " + name + " alone.");
            }
            if (i + 1 < a.length && !a[i + 1].startsWith("--")) {
                if (!takesValue && dashes(a[i + 1]) > 0) continue;
                if (!takesValue && !form.equals("check")) {
                    throw new UsageException(name + " takes no value, so `" + a[i + 1] + "` after it is not read. Put `" + a[i + 1] + "` before " + name + ", or leave it out.");
                }
                i++;
            }
        }
    }

    // A word written like an option, but with one dash or with dashes that are not plain ones: -h, -require-approval, or an en dash before base.
    private static void misdashed(String form, Map<String, Boolean> known, String word) {
        int n = dashes(word);
        if (n == 0) return;
        String rest = word.substring(n);
        String name = "--" + (rest.indexOf('=') < 0 ? rest : rest.substring(0, rest.indexOf('=')));
        String pasted = word.substring(0, n).chars().allMatch(c -> c == '-') ? "" : ": its dash is not a plain one (a page or a chat may have changed it)";
        String shown = "`" + sdlc.util.SafeOut.oneLine(word) + "`";
        if (known.containsKey(name)) {
            throw new UsageException(shown + " is not read, so nothing ran" + pasted + ". Options are written with two plain dashes: " + name + ".");
        }
        throw new UsageException(shown + " is not an option of `" + form + "`, so nothing ran" + pasted + ". Options are written with two plain dashes. "
                + (known.isEmpty() ? "It takes no options." : "Its options: " + String.join(", ", known.keySet()) + "."));
    }

    // The length of the dashes a word written like an option starts with, a letter after them; 0 for a value such as -, -1 or --base.
    private static int dashes(String word) {
        if (word.startsWith("--")) return 0;
        int n = 0;
        while (n < word.length() && "-\u2010\u2011\u2012\u2013\u2014\u2015\u2212".indexOf(word.charAt(n)) >= 0) n++;
        return n > 0 && n < word.length() && Character.isLetter(word.codePointAt(n)) ? n : 0;
    }

    // The form the table names for these words: the command and its first word, else the command alone; null when it names neither.
    public static String form(String[] a) {
        String command = OTHER_NAMES.getOrDefault(a[0], a[0]);
        if (a.length > 1 && FORMS.containsKey(command + " " + a[1])) return command + " " + a[1];
        return FORMS.containsKey(command) ? command : null;
    }

    public static Iterable<String> forms() {
        return FORMS.keySet();
    }

    // The options of a form, in the order written, each with whether it takes a value.
    public static Map<String, Boolean> of(String form) {
        Map<String, Boolean> known = new LinkedHashMap<>();
        String[] words = FORMS.getOrDefault(form, "").split(" ");
        for (int i = 0; i < words.length; i++) {
            if (words[i].startsWith("--")) known.put(words[i], i + 1 < words.length && words[i + 1].equals("V"));
        }
        return known;
    }
}
