package sdlc.core;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/** git.branchPattern in words: what is wrong with a branch name, and a name the rule takes. */
public final class BranchRule {
    private BranchRule() {}

    private static final List<String> PREFIXES = List.of("feature", "bugfix", "hotfix", "chore");
    private static final Pattern GROUP = Pattern.compile("^\\^?\\((?:\\?:)?([A-Za-z0-9_-]+(?:\\|[A-Za-z0-9_-]+)*)\\)/");
    private static final Pattern ANY_KEY = Pattern.compile("\\b[A-Z][A-Z0-9_]*-[0-9]+\\b");

    public static String pattern() {
        return Ctx.cfg.str("git.branchPattern", ".*");
    }

    /** A rule that is no regular expression takes no branch: every place that judges one fails closed. */
    public static boolean ok(String branch) {
        Pattern rule = rule();
        return rule != null && rule.matcher(branch).matches();
    }

    /** The refusal: the name, the rule, and a valid name made from the refused one with the command that makes it, when one can be made. */
    public static String problem(String branch) {
        Pattern rule = rule();
        if (rule == null) return broken();
        String said = "Branch '" + branch + "' does not match git.branchPattern " + pattern() + ".";
        String fix = valid(rule, branch);
        if (fix != null) return said + " Make a branch with a valid name: git switch -c " + fix;
        String forms = formsFor("");
        return forms.isEmpty() ? said : said + " Name it like " + forms + ".";
    }

    /** The names the rule takes for a key, as words: "feature/KEY-short-name, or the same with bugfix/, hotfix/ or chore/"; empty when none fits. */
    public static String forms(String key) {
        List<String> fit = names(key);
        if (fit.isEmpty()) return "";
        if (fit.size() == 1) return fit.get(0);
        List<String> others = fit.subList(1, fit.size()).stream().map(n -> n.substring(0, n.indexOf('/') + 1)).toList();
        String last = others.get(others.size() - 1);
        String rest = others.size() == 1 ? last : String.join(", ", others.subList(0, others.size() - 1)) + " or " + last;
        return fit.get(0) + ", or the same with " + rest;
    }

    /** The names the rule takes for a story's branch; with no story, for any ticket as feature/<KEY>-short-name, never a key that looks real. */
    public static String formsFor(String story) {
        if (!story.isEmpty()) return forms(story);
        String plain = Ctx.cfg.branchExample();
        if (!plain.contains("<KEY>")) return plain;
        String key = sampleKey();
        return forms(key).replace(key, "<KEY>");
    }

    /** A name the rule takes for a key, one per prefix: feature/KEY-short-name, bugfix/KEY-short-name, ... */
    public static List<String> names(String key) {
        List<String> fit = new ArrayList<>();
        Pattern rule = rule();
        if (rule == null) return fit;
        for (String p : prefixes("")) {
            String bare = p + "/" + key;
            if (rule.matcher(bare + "-short-name").matches()) fit.add(bare + "-short-name");
            else if (rule.matcher(bare).matches()) fit.add(bare);
        }
        return fit;
    }

    /** The refusal of every branch while the rule is no regular expression. */
    public static String broken() {
        return "git.branchPattern in .agent/sdlc.yml is not a valid regular expression: `" + pattern() + "`. A person must fix it: agents do not edit .agent/.";
    }

    // A rule that is no regular expression takes no name; config check names it, and the hooks refuse every commit until it is fixed.
    public static boolean compiles() {
        return rule() != null;
    }

    private static Pattern rule() {
        try {
            return Pattern.compile(pattern());
        } catch (PatternSyntaxException e) {
            return null;
        }
    }

    // The ticket key of the name, a prefix the rule takes (one like the refused prefix first) and the rest of the name as the rule allows it.
    private static String valid(Pattern rule, String branch) {
        Matcher m = Ctx.cfg.keyPattern().matcher(branch);
        if (!m.find()) {
            m = ANY_KEY.matcher(branch);
            if (!m.find()) return null;
        }
        String key = m.group(), rest = branch.substring(m.end());
        String before = branch.substring(0, m.start());
        String old = before.contains("/") ? before.substring(0, before.indexOf('/')).toLowerCase(Locale.ROOT) : "";
        String clean = rest.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9._-]+", "-").replaceAll("-{2,}", "-").replaceAll("[-.]+$", "");
        if (!clean.isEmpty() && !clean.startsWith("-")) clean = "-" + clean;
        for (String p : prefixes(old)) {
            for (String r : List.of(rest, clean, "")) {
                String name = p + "/" + key + r;
                if (!name.equals(branch) && rule.matcher(name).matches()) return name;
            }
        }
        return null;
    }

    // The prefixes of the rule's first group, such as (feature|bugfix|hotfix|chore)/, and the usual ones; one like the refused prefix first.
    private static Set<String> prefixes(String old) {
        Set<String> all = new LinkedHashSet<>();
        Matcher g = GROUP.matcher(pattern());
        if (g.find()) all.addAll(List.of(g.group(1).split("\\|")));
        all.addAll(PREFIXES);
        if (old.isEmpty()) return all;
        Set<String> out = new LinkedHashSet<>();
        for (String p : all) if (p.contains(old) || old.contains(p)) out.add(p);
        out.addAll(all);
        return out;
    }

    public static String sampleKey() {
        List<String> keys = Ctx.cfg.projectKeys();
        return (keys.isEmpty() ? "PROJ" : keys.get(0)) + "-123";
    }
}
