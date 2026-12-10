package sdlc.guard;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import sdlc.util.ShellWords;

/**
 * bash reads the text of an arithmetic context ($((..)), $[..], ((..)), for ((..)), let, [[ a -eq b ]], declare -i, an array's
 * subscript, the offset of ${s:..}) as an expression, and a name in it by its value, as an expression again: a subscript in that
 * value runs the $(...) in it (v='a[$(touch AGENTS.md)]'; echo $((v)) writes AGENTS.md). A value the line reads in (read,
 * mapfile, getopts, printf -v, a for loop over names the shell fills in or a command's output, a command's output, xargs' input,
 * the arguments) is text the guard does not see, so such a name in arithmetic needs a person. [ "$v" -gt 0 ], test, expr and
 * printf %d read the value as a number only, and run nothing.
 */
final class Arithmetic {
    private Arithmetic() { }

    private static final Pattern IDENT = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");
    // $1, ${2}, $@, $*, ${#}: the arguments, which a function, set --, sh -c or xargs give from text the guard may not see
    private static final Pattern POSITIONAL = Pattern.compile("\\$\\{?#?[0-9@*]");
    private static final Pattern ASSIGN = Pattern.compile("^([A-Za-z_][A-Za-z0-9_]*)(\\[[^]]*\\])?\\+?=(.*)$", Pattern.DOTALL);
    private static final Pattern DEFAULT = Pattern.compile("\\$\\{([A-Za-z_][A-Za-z0-9_]*):?=([^}]*)\\}");
    private static final Set<String> BEFORE = Set.of("if", "then", "elif", "else", "while", "until", "do", "{", "!", "coproc", "time", "(");
    private static final Set<String> READERS = Set.of("read", "mapfile", "readarray");
    private static final String START = "(^|[\\s;&|(){}!`])";
    private static final Pattern LET = Pattern.compile(START + "let\\s");
    private static final Pattern INTEGER = Pattern.compile(START + "(declare|typeset|local|export|readonly)(\\s+[-+][A-Za-z]*)*\\s+[-+][A-Za-z]*i");
    // a name a declare -i makes an integer: each word after the options (n, n=0, n+=1, n[0]=1)
    private static final Pattern DECLARED = Pattern.compile("(?:^|\\s)([A-Za-z_][A-Za-z0-9_]*)(?=[\\[+=\\s]|$)");
    private static final Pattern ARRAY = Pattern.compile("(^|[\\s;&|(){}!`])([A-Za-z_][A-Za-z0-9_]*)\\+?=\\(([^)]*)\\)?");
    private static final Pattern NAMED = Pattern.compile("\\$\\{!([A-Za-z_][A-Za-z0-9_]*)\\}|\\$\\{([A-Za-z_][A-Za-z0-9_]*)@P\\}");
    private static final Pattern ELEMENT = Pattern.compile("^[A-Za-z_][A-Za-z0-9_]*\\[(.*)\\]$", Pattern.DOTALL);
    private static final Pattern COMPARE = Pattern.compile("-(eq|ne|lt|le|gt|ge)\\b");
    private static final Pattern SUBSTRING = Pattern.compile("\\$\\{[#!]?([A-Za-z_][A-Za-z0-9_]*|[0-9@*])(\\[[^]]*\\])?:(?![-=?+])");
    private static final Pattern INDEX_ASSIGN = Pattern.compile("[(\\s]\\[([^]]*)\\]\\+?=");
    private static final Pattern DATE_FORMAT = Pattern.compile("^['\"]?\\+[%A-Za-z0-9:._-]*['\"]?$");

    /** ASK where a name whose value the line reads in stands in arithmetic; null where none does. */
    static Decision check(String line, List<List<String>> given) {
        List<List<String>> commands = evaluated(given, 0);
        // bash reads no '...' as arithmetic, but a shell the line starts may read it as code (bash -c '...', eval, xargs sh -c)
        List<String> texts = texts(SHELL.matcher(line).find() ? line : unquoted(line));
        texts.addAll(operands(commands));
        List<String> integers = integers(line);
        if (texts.isEmpty() && integers.isEmpty()) return null;
        Set<String> unseen = unseen(line, commands);
        // a name declare -i makes an integer takes each value it is given as arithmetic, however it comes (read, mapfile, printf -v, ${n:=v})
        for (String n : integers) if (unseen.contains(n)) return ask(n);
        for (String t : texts) {
            if (t.contains("{}")) return ask("{}");
            if (POSITIONAL.matcher(t).find()) return ask("$1");
            // ${#x} and ${#arr[@]} are lengths, numbers; a subscript in one is a text of its own
            Matcher m = IDENT.matcher(t.replaceAll("\\$\\{#[^}]*\\}", " 0 "));
            while (m.find()) if (unseen.contains(m.group())) return ask(m.group());
        }
        return null;
    }

    private static Decision ask(String name) {
        return Decision.ask("`" + sdlc.util.SafeOut.oneLine(name) + "` holds text the guard cannot see (read from a file, a pattern's names, a command's output or "
                + "the arguments), and bash reads it here as arithmetic, which runs the $(...) of an array subscript in it. Compare it with [ \"$x\" -gt 0 ] or count "
                + "with expr, which take it as a number only, or approve only if it is a number.");
    }

    // The names the line gives a value it reads in, and the names it sets from them (w=$v, w=v: bash reads w's value as a name).
    static Set<String> unseen(String line, List<List<String>> commands) {
        Set<String> out = new HashSet<>();
        List<String[]> sets = new ArrayList<>();
        // an array's elements (arr=("$v"), arr+=(...), declare -a arr=(...)): each word in the ( ), as the line writes it
        for (Matcher m = ARRAY.matcher(line); m.find(); ) sets.add(new String[] {m.group(2), m.group(3)});
        for (List<String> whole : commands) {
            int at = 0;
            while (at < whole.size() && BEFORE.contains(whole.get(at))) at++;
            List<String> c = whole.subList(at, whole.size());
            for (String w : c) {
                Matcher m = ASSIGN.matcher(w);
                if (m.matches()) sets.add(new String[] {m.group(1), m.group(3)});
                Matcher d = DEFAULT.matcher(w);
                while (d.find()) sets.add(new String[] {d.group(1), d.group(2)});
            }
            int k = start(c);
            if (k >= c.size()) continue;
            String name = ShellRules.baseName(c.get(k));
            List<String> args = c.subList(k + 1, c.size());
            if (READERS.contains(name)) {
                if (literalInput(args)) continue;
                List<String> set = ShellRules.setNames(name, args);
                if (set.isEmpty()) out.add(name.equals("read") ? "REPLY" : "MAPFILE");
                set.forEach(s -> out.add(s.replaceFirst("\\[.*$", "")));
            } else if (name.equals("getopts") || name.equals("printf")) {
                ShellRules.setNames(name, args).forEach(s -> out.add(s.replaceFirst("\\[.*$", "")));
                if (name.equals("getopts")) out.add("OPTARG");
            } else if ((name.equals("for") || name.equals("select")) && !args.isEmpty() && IDENT.matcher(args.get(0)).matches()) {
                boolean in = args.size() > 1 && args.get(1).equals("in");
                if (!in || args.subList(2, args.size()).stream().map(w -> w.replaceAll("\\$\\{[^}]*\\}", "")).anyMatch(w -> w.indexOf('*') >= 0 || w.indexOf('?') >= 0 || w.indexOf('[') >= 0)) {
                    out.add(args.get(0));
                } else {
                    sets.add(new String[] {args.get(0), String.join(" ", args.subList(2, args.size()))});
                }
            } else if (name.equals("xargs")) {
                for (int i = 0; i < args.size(); i++) {
                    String a = args.get(i);
                    if (a.equals("-I") && i + 1 < args.size()) out.add(args.get(i + 1));
                    else if (a.startsWith("-I") && a.length() > 2) out.add(a.substring(2));
                    else if (a.startsWith("--replace=")) out.add(a.substring(10));
                }
            }
        }
        for (boolean grew = true; grew; ) {
            grew = false;
            for (String[] s : sets) {
                if (!out.contains(s[0]) && unknown(s[1], out)) {
                    out.add(s[0]);
                    grew = true;
                }
            }
        }
        return out;
    }

    // the commands with those eval runs from its words added (eval 'read -r v < f' sets v in this shell)
    static List<List<String>> evaluated(List<List<String>> commands, int depth) {
        List<List<String>> out = new ArrayList<>(commands);
        if (depth >= 4) return out;
        for (List<String> c : commands) {
            int at = 0;
            while (at < c.size() && (BEFORE.contains(c.get(at)) || ASSIGN.matcher(c.get(at)).matches() || WRAPPERS.contains(c.get(at)) && !c.get(at).equals("eval")
                    || at > 0 && WRAPPERS.contains(c.get(at - 1)) && c.get(at).matches("^-[pvV]+$"))) at++;
            if (at >= c.size() || !c.get(at).equals("eval") || at + 1 >= c.size()) continue;
            out.addAll(evaluated(ShellWords.commands(String.join(" ", c.subList(at + 1, c.size()))), depth + 1));
        }
        return out;
    }

    // where a command's own name stands: after NAME=value words and the builtin, command, exec and eval it is run through
    private static int start(List<String> c) {
        int k = 0;
        while (k < c.size() && (ASSIGN.matcher(c.get(k)).matches() || WRAPPERS.contains(c.get(k)) || k > 0 && WRAPPERS.contains(c.get(k - 1)) && c.get(k).matches("^-[pvV]+$"))) k++;
        return k;
    }

    private static final Set<String> WRAPPERS = Set.of("builtin", "command", "exec", "eval");
    private static final Set<String> DECLARERS = Set.of("declare", "typeset", "local", "export", "readonly");

    // The names builtins take as operands, which bash reads with their subscripts as arithmetic (read "a[$v]", unset 'a[k]',
    // [ -v "$v" ], printf -v "$v"), and let's words and the values a declare -i gives, which it reads as arithmetic: as the
    // shell gives them, quotes taken out (let 'x = v', declare -i n='v').
    static List<String> operands(List<List<String>> commands) {
        List<String> out = new ArrayList<>();
        for (List<String> whole : commands) {
            int at = 0;
            while (at < whole.size() && BEFORE.contains(whole.get(at))) at++;
            List<String> c = whole.subList(at, whole.size());
            int k = start(c);
            if (k >= c.size()) continue;
            String name = ShellRules.baseName(c.get(k));
            List<String> args = new ArrayList<>();
            for (int i = k + 1; i < c.size(); i++) {
                if (c.get(i).matches("^[0-9]*(<|<<<|<&|<>|>|>>|>&|>\\|)$")) i++; // a redirection and its file or text
                else args.add(c.get(i));
            }
            switch (name) {
                case "let" -> out.addAll(args);
                case "read", "mapfile", "readarray", "unset" -> args.stream().filter(a -> !a.startsWith("-")).forEach(a -> computed(out, a));
                case "printf", "getopts" -> ShellRules.setNames(name, args).forEach(a -> computed(out, a));
                case "test", "[", "[[" -> {
                    for (int i = 0; i + 1 < args.size(); i++) if (args.get(i).equals("-v") || args.get(i).equals("-R")) computed(out, args.get(i + 1));
                }
                default -> {
                    if (!DECLARERS.contains(name)) break;
                    boolean integer = args.stream().anyMatch(a -> a.matches("^[-+][A-Za-z]*i[A-Za-z]*$"));
                    for (String a : args) {
                        if (a.startsWith("-") || a.startsWith("+")) continue;
                        int eq = a.indexOf('=');
                        computed(out, eq < 0 ? a : a.substring(0, eq));
                        if (integer && eq >= 0) out.add(a.substring(eq + 1));
                    }
                }
            }
        }
        return out;
    }

    // a name operand the shell computes ($v, `...`) or that has a subscript (a[k]), which bash reads as arithmetic; a plain name is none
    private static void computed(List<String> out, String operand) {
        Matcher element = ELEMENT.matcher(operand);
        if (element.matches()) out.add(element.group(1)); // a[k]: the subscript; the name is the one set
        else if (operand.indexOf('$') >= 0 || operand.indexOf('`') >= 0 || operand.indexOf('[') >= 0) out.add(operand);
    }

    // the names a declare -i (typeset -i, local -li, ...) of the line makes integers
    static List<String> integers(String s) {
        List<String> out = new ArrayList<>();
        for (Matcher m = INTEGER.matcher(s); m.find(); ) {
            int end = m.end();
            while (end < s.length() && ";&|\n".indexOf(s.charAt(end)) < 0) end++;
            for (Matcher n = DECLARED.matcher(s.substring(m.end(), end)); n.find(); ) out.add(n.group(1));
        }
        return out;
    }

    // read and mapfile given a here-string of plain text read text the line shows
    private static boolean literalInput(List<String> args) {
        for (int i = 0; i + 1 < args.size(); i++) {
            if (args.get(i).matches("^[0-9]*<<<$")) {
                String w = args.get(i + 1);
                return w.indexOf('$') < 0 && w.indexOf('`') < 0;
            }
        }
        return false;
    }

    // a value holds text the guard does not see: a command's output (other than a count), the arguments, a name set so
    private static boolean unknown(String value, Set<String> unseen) {
        if (value.indexOf('`') >= 0 || value.contains("<(") || POSITIONAL.matcher(value).find()) return true;
        // ${!x} and ${!pre*} name what another name holds; ${!arr[@]} is the keys of arr, which the line sets (arr=(a b), arr[k]=v)
        if (value.replaceAll("\\$\\{![A-Za-z_][A-Za-z0-9_]*\\[[@*]\\]\\}", "").contains("${!")) return true;
        for (int i = value.indexOf("$("); i >= 0; i = value.indexOf("$(", i + 2)) {
            if (value.startsWith("$((", i)) continue;
            int end = close(value, i + 2, '(', ')');
            if (!count(value.substring(i + 2, end))) return true;
        }
        Matcher m = IDENT.matcher(value);
        while (m.find()) if (unseen.contains(m.group())) return true;
        return false;
    }

    // a command whose output is a number: wc of its input, nproc, git rev-list --count, id -u, date +%s, seq of numbers
    static boolean count(String text) {
        String t = text.strip();
        if (t.isEmpty() || t.contains(";") || t.contains("&") || t.contains("\n") || t.contains("$(") || t.contains("`") || t.contains("||")) return false;
        String last = t.substring(t.lastIndexOf('|') + 1).strip();
        List<String> w = List.of(last.split("\\s+"));
        String name = ShellRules.baseName(w.get(0));
        List<String> args = w.subList(1, w.size());
        return switch (name) {
            case "wc" -> {
                boolean redirect = false;
                for (String a : args) {
                    if (redirect) redirect = false;
                    else if (a.equals("<")) redirect = true;
                    else if (!a.startsWith("-") || a.startsWith("--files0")) yield false;
                }
                yield true;
            }
            case "nproc" -> args.stream().allMatch(a -> a.startsWith("-"));
            case "git" -> args.size() >= 2 && args.get(0).equals("rev-list") && args.contains("--count");
            case "id" -> !args.isEmpty() && args.stream().allMatch(a -> a.matches("^-[ugr]+$"));
            case "date" -> args.stream().allMatch(a -> a.equals("-u") || DATE_FORMAT.matcher(a).matches());
            case "seq" -> args.stream().allMatch(a -> a.equals("-w") || a.matches("^-?[0-9]+(\\.[0-9]+)?$"));
            default -> false;
        };
    }

    private static final Pattern SHELL = Pattern.compile("(^|[\\s;&|(){}!`/])(sh|bash|dash|ksh|mksh|zsh|busybox|eval|source|trap|\\.)(\\s|$)");

    // the line with the text of each '...' and $'...' left out, as bash reads it outside double quotes
    static String unquoted(String s) {
        StringBuilder out = new StringBuilder();
        boolean dq = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\' && i + 1 < s.length()) {
                out.append(c).append(s.charAt(++i));
            } else if (c == '"') {
                dq = !dq;
                out.append(c);
            } else if (c == '\'' && !dq) {
                int end = s.indexOf('\'', i + 1);
                if (end < 0) return s; // an open quote: read all of it
                out.append("''");
                i = end;
            } else {
                out.append(c);
            }
        }
        return out.toString();
    }

    // The texts bash reads as arithmetic, as the line writes them (with the quotes and the $ of names).
    static List<String> texts(String s) {
        List<String> out = new ArrayList<>();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (s.startsWith("((", i)) {
                out.add(s.substring(i + 2, close(s, i + 2, '(', ')')));
            } else if (s.startsWith("$[", i)) {
                out.add(s.substring(i + 2, close(s, i + 2, '[', ']')));
            } else if (s.startsWith("[[", i)) {
                int end = s.indexOf("]]", i + 2);
                String t = s.substring(i + 2, end < 0 ? s.length() : end);
                if (COMPARE.matcher(t).find()) out.add(t);
                i++;
            } else if (c == '[' && i > 0 && (Character.isLetterOrDigit(s.charAt(i - 1)) || s.charAt(i - 1) == '_')) {
                out.add(s.substring(i + 1, close(s, i + 1, '[', ']')));
            }
        }
        for (Matcher m = LET.matcher(s); m.find(); ) {
            int end = m.end();
            while (end < s.length() && ";&|\n".indexOf(s.charAt(end)) < 0) end++;
            out.add(s.substring(m.end(), end));
        }
        for (Matcher m = INTEGER.matcher(s); m.find(); ) {
            int end = m.end();
            while (end < s.length() && ";&|\n".indexOf(s.charAt(end)) < 0) end++;
            for (Matcher n = DECLARED.matcher(s.substring(m.end(), end)); n.find(); ) out.addAll(values(s, n.group(1)));
        }
        for (Matcher m = SUBSTRING.matcher(s); m.find(); ) out.add(s.substring(m.end(), close(s, m.end(), '{', '}')));
        for (Matcher m = INDEX_ASSIGN.matcher(s); m.find(); ) out.add(m.group(1));
        // ${!v} reads the name v holds, subscript and all; ${v@P} expands v's value as a prompt, $(...) in it run
        for (Matcher m = NAMED.matcher(s); m.find(); ) out.add(m.group(1) != null ? m.group(1) : m.group(2));
        return out;
    }

    // what the line gives NAME (NAME=v, NAME+=v, NAME[i]=v, NAME=(v w)): bash reads each as arithmetic once NAME is an integer
    private static List<String> values(String s, String name) {
        List<String> out = new ArrayList<>();
        Pattern set = Pattern.compile("(^|[\\s;&|(){}!`])" + Pattern.quote(name) + "(\\[[^]]*\\])?\\+?=(\\([^)]*\\)|\"[^\"]*\"|'[^']*'|[^\\s;&|)]*)");
        for (Matcher m = set.matcher(s); m.find(); ) out.add(m.group(3));
        return out;
    }

    // the index of the close that ends what opened just before from, or the end of the text where none does
    private static int close(String s, int from, char open, char close) {
        int depth = 0;
        for (int j = from; j < s.length(); j++) {
            char c = s.charAt(j);
            if (c == open) depth++;
            else if (c == close && depth-- == 0) return j;
        }
        return s.length();
    }
}
