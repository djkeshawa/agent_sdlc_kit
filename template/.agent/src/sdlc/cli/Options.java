package sdlc.cli;

import java.util.LinkedHashMap;
import java.util.Map;

import sdlc.core.UsageException;
import sdlc.workflow.Checks;

// The options each form of a command reads. An option it does not read is refused before anything runs: a misspelt
// --require-approval would otherwise switch that rule off unseen. A form not named here keeps its own answer to a wrong word.
// hook and git-hook are not named: the hosts and git write those calls, and a refusal there would stop every tool call or commit.
public final class Options {
    private Options() {}

    private record Flag(String key, boolean takesValue, boolean once) {}

    // V takes a value. A flag marked ! may appear only once and never takes a value.
    private static final Map<String, Map<String, Flag>> FORMS = Map.ofEntries(
            options("check", "--base V --runs V --timeout V --no-run --no-lines --since V --max V --stop-hook --mandate V --require-approval --require-evidence"
                    + " --standalone --isolate ! --linked ! --acceptance V --strict-review ! --review-plan V --parallel --pr-report --reports V --out V --pull V --reviews V --events V"
                    + " --commits V --landed --records V"),
            options("bugs", "--max V --minutes V --build V"),
            options("lesson learn", "--find V --without V --except V --files V --say V --many"), options("lesson list", ""),
            options("mandate check", ""), options("mandate show", ""), options("mandate draft", ""), options("mandate list", ""), options("mandate approve", ""),
            options("upgrade", "--from V --version V --check"),
            options("audit", "--html V --json --no-host"),
            options("doctor", ""),
            options("selftest", "--quick --kit-texts"),
            options("config", ""),
            options("status", ""), options("where-else", ""), options("analyse", ""), options("verify", ""), options("trace", ""), options("sync", ""), options("classify", ""),
            options("check-pr", "--title V --story V"),
            options("docs find", ""), options("docs pull", ""), options("docs publish", "--file V"),
            options("approval", ""),
            options("mindmap", "--file V --out V"),
            options("repos sync", ""),
            options("tasks", ""), options("tasks create", "--create-anyway"),
            options("task start", ""), options("task finish", ""), options("task help", ""),
            options("review record", "--file V"),
            options("qa record", "--file V"),
            options("ci", "--pr V"),
            options("retro", "--comment"),
            options("jira get", "--comments V"), options("jira search", "--max V"), options("jira comment", "--file V --text V"),
            options("jira transitions", ""), options("jira transition", ""), options("jira link", "--title V"),
            options("catalog check", ""), options("catalog sync", ""), options("catalog graph", ""), options("catalog scan", "--write"),
            options("catalog cochange", "--min V"), options("catalog import-traces", "--file V"),
            options("stories create", "--create-anyway"),
            options("feature status", ""),
            options("tests lock", "--paths V"), options("tests", ""),
            options("holdout", "--build V"),
            options("eval collect", ""), options("eval score", "--runs V"),
            options("confluence", "--storage"));

    private static final Map<String, String> OTHER_NAMES = Map.of("analyze", "analyse", "mistakes", "retro");

    // Refuses an option the form does not read, an option written as --name=value, a word after a flag (it is not read), and an
    // option written with one dash or with a dash a page or a chat put in place of the two. check answers a word after its flags
    // itself, in words of its own, unless that word is such an option.
    public static void check(String[] a) {
        parse(a, false);
    }

    public static Map<String, String> parse(String[] a) {
        return parse(a, true);
    }

    private static Map<String, String> parse(String[] a, boolean dispatch) {
        String form = form(a);
        if (form == null) return dispatch ? Checks.options(a, 1) : Map.of();
        Map<String, Flag> known = FORMS.get(form);
        Map<String, String> values = dispatch ? new LinkedHashMap<>() : Map.of();
        String invalid = null;
        for (int i = 1; i < a.length; i++) {
            if (!a[i].startsWith("--")) {
                misdashed(form, known, a[i]);
                continue;
            }
            String word = a[i];
            int eq = word.indexOf('=');
            String name = eq < 0 ? word : word.substring(0, eq);
            Flag flag = known.get(name);
            if (flag == null) {
                throw new UsageException(name + " is not an option of `" + form + "`, so nothing ran. "
                        + (known.isEmpty() ? "It takes no options." : "Its options: " + String.join(", ", known.keySet()) + "."));
            }
            if (eq >= 0) {
                throw new UsageException(flag.takesValue ? word + " is not read. Write the value as a word of its own: " + name + " " + word.substring(eq + 1)
                        : word + " is not read: " + name + " takes no value. Write " + name + " alone.");
            }
            boolean value = i + 1 < a.length && !a[i + 1].startsWith("--");
            if (value && !flag.takesValue) {
                if (dashes(a[i + 1]) > 0) continue;
                if (!form.equals("check")) {
                    throw new UsageException(name + " takes no value, so `" + a[i + 1] + "` after it is not read. Put `" + a[i + 1] + "` before " + name + ", or leave it out.");
                }
            }
            String argument = value ? a[++i] : "true";
            if (!dispatch) continue;
            String previous = values.put(flag.key, argument);
            // Report unknown or mistyped options first, even if a repeated check flag came earlier.
            if (flag.once && invalid == null && (value || previous != null)) invalid = name;
        }
        if (invalid != null) throw new UsageException(invalid + " takes no value and may be given once.");
        return values;
    }

    // A word written like an option, but with one dash or with dashes that are not plain ones: -h, -require-approval, or an en dash before base.
    private static void misdashed(String form, Map<String, Flag> known, String word) {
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
        Map<String, Boolean> values = new LinkedHashMap<>();
        FORMS.getOrDefault(form, Map.of()).forEach((name, flag) -> values.put(name, flag.takesValue));
        return values;
    }

    private static Map.Entry<String, Map<String, Flag>> options(String form, String spec) {
        if (spec.isEmpty()) return Map.entry(form, Map.of());
        Map<String, Flag> flags = new LinkedHashMap<>();
        String[] words = spec.split(" ");
        for (int i = 0; i < words.length; i++) {
            String name = words[i], next = i + 1 < words.length ? words[i + 1] : "";
            if (name.startsWith("--")) flags.put(name, new Flag(name.substring(2), next.equals("V"), next.equals("!")));
        }
        return Map.entry(form, flags);
    }
}
