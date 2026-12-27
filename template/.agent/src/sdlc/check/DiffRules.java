package sdlc.check;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import sdlc.core.Config;
import sdlc.util.Glob;

/** Shared line checks. Callers supply the rules for the checkout or trusted base they are checking. */
public final class DiffRules {
    private DiffRules() {}

    static final int MAX_TEST_LINE = 2000;

    // Check for a keyword once at the start of each key, then consume the whole key even if the keyword repeats.
    private static final Pattern CONFIG_ASSIGNMENT = Pattern.compile("(?i)(?<![\\w.-])(?=[\\w.-]*(?:password|passwd|pwd|secret|api[_-]?key|token|credentials?))"
            + "([\\w.-]++)\\s*[:=]\\s*[\"']?([^\\s\"'#,)]{8,})");
    private static final Pattern CODE_LITERAL = Pattern.compile("(?i)((?:password|passwd|secret|api_?key|token)\\w*)\\s*[:=]\\s*[\"'`]([^\"'`\\s]{8,})[\"'`]");
    static final Pattern REFERENCE_KEY = Pattern.compile("(?i).*(id|ids|variable|var|name|names|path|paths|file|files|env|ref|url|uri|location|type|length|policy|header|param|field|prefix|suffix|expiry|expires|ttl|timeout|enabled|required|pattern|regex|publickeytoken)$");
    static final Pattern REFERENCE_VALUE = Pattern.compile("^(\\$\\{.*|\\{\\{.*|<.*|%.*|\\$[A-Za-z_].*|env\\..*|process\\.env.*|[A-Z][A-Z0-9_]+|(?i:changeme|dummy|example|placeholder|your[-_]|xxxx|\\*\\*\\*\\*).*|(?i:true|false|null|none|undefined))$");
    // The address of a secret in AWS, as a whole value
    private static final Pattern SECRET_ARN = Pattern.compile("(?<![^\\s\"'`=:>(\\[])arn:aws[\\w-]*+:secretsmanager:(?:[\\w-]*+|\\$\\{[\\w.:]{1,60}\\}):(?:\\d*+|\\$\\{[\\w.:]{1,60}\\}):secret:[\\w/+=.@:-]++(?![^\\s\"'`,;)\\]<}])");
    // Settings that are code as well, whatever tests.codeExtensions says
    private static final Pattern SCRIPT = Pattern.compile("(?i).*\\.groovy$|(^|.*/)Jenkinsfile$");
    private static final Pattern LOGIN = Pattern.compile("://[^\\s/:@]{0,100}+:(?![$<{%])[^\\s/@]{1,300}+@");
    private static final Pattern CONFIG_FILE = Pattern.compile("(?i).*\\.(properties|ya?ml|xml|json|conf|cfg|ini|env|sh|ps1|bat|cmd|tf|tfvars|groovy|toml)$|(^|.*/)Jenkinsfile$");
    private static final List<Predicate<String>> TOKENS = List.of(
            tokenRule("", "AKIA", "[0-9A-Z]{16}"),
            tokenRule("\\b", "ASIA", "[A-Z2-7]{16}\\b"),
            tokenRule("", "-----BEGIN ", "(RSA |EC |DSA |OPENSSH |ENCRYPTED |PGP )?PRIVATE KEY"),
            tokenRule("", "gh", "[pousr]_[A-Za-z0-9]{36,}"),
            tokenRule("", "github_pat_", "[A-Za-z0-9_]{40,}"),
            tokenRule("\\b", "glpat-", "[A-Za-z0-9_-]{20,}"),
            tokenRule("", "xox", "[abprs]-[A-Za-z0-9-]{10,}"),
            tokenRule("\\b", "xapp-", "[0-9]-[A-Z0-9]{6,}-[0-9]{6,}-[a-f0-9]{32,}"),
            tokenRule("", "hooks.slack.com/services/", "T[A-Z0-9]{6,}/B[A-Z0-9]{6,}/[A-Za-z0-9]{20,}"),
            tokenRule("\\b[rs]", "k_", "(?:live|test)_(?=[A-Za-z]*[0-9])[0-9A-Za-z]{24,}"),
            tokenRule("\\b", "SG.", "[A-Za-z0-9_-]{22}\\.[A-Za-z0-9_-]{43}(?![A-Za-z0-9_-])"),
            tokenRule("\\b", "SK", "[0-9a-f]{32}\\b"),
            tokenRule("\\b", "sk-", "(?:(?:proj|svcacct|admin)-(?=[a-z0-9_-]*[A-Z])[A-Za-z0-9_-]{40,}|[A-Za-z0-9]{20}T3BlbkFJ[A-Za-z0-9]{20}\\b)"),
            tokenRule("\\b", "sk-ant-", "(?:api|admin)[0-9]{2}-[A-Za-z0-9_-]{40,}"),
            tokenRule("", "ATATT3", "[A-Za-z0-9_\\-=]{20,}"),
            tokenRule("\\b", "sq", "[pua]_[a-f0-9]{40}\\b"),
            tokenRule("", "AIza", "[0-9A-Za-z_\\-]{35}"),
            tokenRule("\\b", "GOCSPX-", "[A-Za-z0-9_-]{28}(?![A-Za-z0-9_-])"),
            tokenRule("", "AccountKey=", "[A-Za-z0-9+/]{86}=="),
            tokenRule("", "npm_", "[A-Za-z0-9]{36}"),
            tokenRule("(?i)jdbc:[a-z]+", "://", "[^\\s]*password=[^&\\s;$]{4,}"));

    // Search for a required literal first. Each rule includes that same text in its full expression.
    private static Predicate<String> tokenRule(String before, String literal, String after) {
        Pattern rule = Pattern.compile(before + Pattern.quote(literal) + after);
        return line -> line.contains(literal) && rule.matcher(line).find();
    }

    static void forEachHit(List<String> hits, BiConsumer<String, String> accept) {
        for (String hit : hits) {
            int at = hit.indexOf(": ");
            accept.accept(hit.substring(0, at), hit.substring(at + 2));
        }
    }

    public static List<String> secrets(Config config, Map<String, List<String>> added) {
        List<String> hits = new ArrayList<>();
        Set<String> exts = new LinkedHashSet<>(config.list("tests.codeExtensions"));
        Predicate<String> tests = Glob.matching(config.list("paths.test"));
        Matcher assignment = CONFIG_ASSIGNMENT.matcher(""), literal = CODE_LITERAL.matcher("");
        for (Map.Entry<String, List<String>> e : added.entrySet()) {
            String file = e.getKey();
            boolean configFile = CONFIG_FILE.matcher(file).matches();
            boolean test = tests.test(file), code = exts.contains(ext(file)) && !test, script = code || SCRIPT.matcher(file).matches();
            for (String line : e.getValue()) {
                if (line.contains("guard:allow-secret")) continue;
                boolean assignmentMark = line.indexOf('=') >= 0 || line.indexOf(':') >= 0;
                String read = line.contains("arn:aws") ? SECRET_ARN.matcher(line).replaceAll("arn") : line;
                if (token(line) || assignmentMark && (configFile && assigns(assignment.reset(read), read) || code && assigns(literal.reset(read), read)) || !test && (configFile || code) && SecretForms.found(line, configFile, script)) {
                    hits.add(file + ": " + SecretForms.masked(line));
                }
            }
        }
        return hits;
    }

    /** Whether a sentence holds a password or a token: "It was password: ...". */
    public static boolean said(String sentence) {
        return SecretForms.said(sentence);
    }

    static boolean token(String line) {
        for (Predicate<String> rule : TOKENS) if (rule.test(line)) return true;
        return false;
    }

    private static boolean assigns(Matcher m, String line) {
        while (m.find()) if (!REFERENCE_KEY.matcher(m.group(1)).matches() && written(m, line)) return true;
        return false;
    }

    // ${DB_PASSWORD:-local1} is a reference with a default, ${A} with a password behind it is not.
    private static boolean written(Matcher m, String line) {
        String value = m.group(2);
        if (line.startsWith("${", m.start(1) - 2)) return SecretForms.real(byDefault(value), m.group(1));
        return value.startsWith("${") ? SecretForms.real(value, m.group(1)) : !REFERENCE_VALUE.matcher(value).matches();
    }

    // The text behind :- := or : in ${NAME:-text}
    private static String byDefault(String value) {
        int end = value.indexOf('}'), start = "-=?+".indexOf(value.charAt(0)) >= 0 ? 1 : 0;
        return value.substring(start, end < 0 ? value.length() : Math.max(start, end));
    }

    /** The line for a message on something else, such as a switched-off test: nothing of the value when it looks like it holds a secret. */
    public static String shown(Config config, String file, String line) {
        boolean allowed = line.contains("guard:allow-secret");
        return allowed || secrets(config, Map.of(file, List.of(line))).isEmpty() && !anyForm(line) ? line : SecretForms.masked(line);
    }

    // A message hides more than the commit check finds: every form in every file, also in a test, and a login in an address.
    private static boolean anyForm(String line) {
        return SecretForms.found(line, true, true) || login(line) || assigns(CODE_LITERAL.matcher(line), line);
    }

    /** A token of a known form or `user:password@` in an address. */
    static boolean login(String text) {
        return token(text) || LOGIN.matcher(text).find();
    }

    public static String ext(String file) {
        String name = file.substring(file.replace('\\', '/').lastIndexOf('/') + 1);
        int dot = name.lastIndexOf('.');
        return dot <= 0 ? "" : name.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    public static boolean containsDisabled(Config config, String text) {
        return disabled(config).test(text);
    }

    // Compile once per scan, on first use. A rule after a match need not be valid or even reached.
    static Predicate<String> disabled(Config config) {
        List<String> rules = config.list("tests.disabledPatterns");
        Map<String, Matcher> matchers = new HashMap<>();
        return text -> {
            try {
                for (String re : rules) if (matchers.computeIfAbsent(re, r -> Pattern.compile(r).matcher("")).reset(text).find()) return true;
            } catch (StackOverflowError e) {
                return true;
            }
            return false;
        };
    }

    public static List<String> disabledTests(Config config, Map<String, List<String>> added) {
        List<String> hits = new ArrayList<>();
        Predicate<String> tests = Glob.matching(config.list("paths.test"));
        Predicate<String> disabled = disabled(config);
        for (Map.Entry<String, List<String>> e : added.entrySet()) {
            if (!tests.test(e.getKey())) continue;
            for (String line : e.getValue()) if (line.length() <= MAX_TEST_LINE && disabled.test(line)) hits.add(e.getKey() + ": " + line.trim());
        }
        return hits;
    }
}
