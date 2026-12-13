package sdlc.check;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import sdlc.core.Config;
import sdlc.util.Glob;

/** Shared line checks. Callers supply the rules for the checkout or trusted base they are checking. */
public final class DiffRules {
    private DiffRules() {}

    static final int MAX_TEST_LINE = 2000;

    private static final Pattern CONFIG_ASSIGNMENT = Pattern.compile("(?i)([\\w.-]*(?:password|passwd|pwd|secret|api[_-]?key|token|credentials?)[\\w.-]*)\\s*[:=]\\s*[\"']?([^\\s\"'#,)]{8,})");
    private static final Pattern CODE_LITERAL = Pattern.compile("(?i)((?:password|passwd|secret|api_?key|token)\\w*)\\s*[:=]\\s*[\"'`]([^\"'`\\s]{8,})[\"'`]");
    private static final Pattern REFERENCE_KEY = Pattern.compile("(?i).*(id|ids|variable|var|name|names|path|paths|file|files|env|ref|url|uri|location|type|length|policy|header|param|field|prefix|suffix|expiry|expires|ttl|timeout|enabled|required|pattern|regex)$");
    private static final Pattern REFERENCE_VALUE = Pattern.compile("^(\\$\\{.*|\\{\\{.*|<.*|%.*|\\$[A-Za-z_].*|env\\..*|process\\.env.*|[A-Z][A-Z0-9_]+|(?i:changeme|dummy|example|placeholder|your[-_]|xxxx|\\*\\*\\*\\*).*|(?i:true|false|null|none|undefined))$");
    private static final Pattern CONFIG_FILE = Pattern.compile("(?i).*\\.(properties|ya?ml|xml|json|conf|cfg|ini|env|sh|ps1|bat|cmd|tf|tfvars|groovy|toml)$|(^|.*/)Jenkinsfile$");
    private static final List<Pattern> TOKENS = List.of(
            Pattern.compile("AKIA[0-9A-Z]{16}"),
            Pattern.compile("\\bASIA[A-Z2-7]{16}\\b"),
            Pattern.compile("-----BEGIN (RSA |EC |DSA |OPENSSH |ENCRYPTED |PGP )?PRIVATE KEY"),
            Pattern.compile("gh[pousr]_[A-Za-z0-9]{36,}"),
            Pattern.compile("github_pat_[A-Za-z0-9_]{40,}"),
            Pattern.compile("\\bglpat-[A-Za-z0-9_-]{20,}"),
            Pattern.compile("xox[abprs]-[A-Za-z0-9-]{10,}"),
            Pattern.compile("\\bxapp-[0-9]-[A-Z0-9]{6,}-[0-9]{6,}-[a-f0-9]{32,}"),
            Pattern.compile("hooks\\.slack\\.com/services/T[A-Z0-9]{6,}/B[A-Z0-9]{6,}/[A-Za-z0-9]{20,}"),
            Pattern.compile("\\b[rs]k_(?:live|test)_(?=[A-Za-z]*[0-9])[0-9A-Za-z]{24,}"),
            Pattern.compile("\\bSG\\.[A-Za-z0-9_-]{22}\\.[A-Za-z0-9_-]{43}(?![A-Za-z0-9_-])"),
            Pattern.compile("\\bSK[0-9a-f]{32}\\b"),
            Pattern.compile("\\bsk-(?:proj|svcacct|admin)-(?=[a-z0-9_-]*[A-Z])[A-Za-z0-9_-]{40,}|\\bsk-[A-Za-z0-9]{20}T3BlbkFJ[A-Za-z0-9]{20}\\b"),
            Pattern.compile("\\bsk-ant-(?:api|admin)[0-9]{2}-[A-Za-z0-9_-]{40,}"),
            Pattern.compile("ATATT3[A-Za-z0-9_\\-=]{20,}"),
            Pattern.compile("\\bsq[pua]_[a-f0-9]{40}\\b"),
            Pattern.compile("AIza[0-9A-Za-z_\\-]{35}"),
            Pattern.compile("\\bGOCSPX-[A-Za-z0-9_-]{28}(?![A-Za-z0-9_-])"),
            Pattern.compile("AccountKey=[A-Za-z0-9+/]{86}=="),
            Pattern.compile("npm_[A-Za-z0-9]{36}"),
            Pattern.compile("(?i)jdbc:[a-z]+://[^\\s]*password=[^&\\s;$]{4,}"));

    public static List<String> secrets(Config config, Map<String, List<String>> added) {
        List<String> hits = new ArrayList<>();
        Set<String> exts = new LinkedHashSet<>(config.list("tests.codeExtensions"));
        for (Map.Entry<String, List<String>> e : added.entrySet()) {
            String file = e.getKey();
            boolean configFile = CONFIG_FILE.matcher(file).matches();
            boolean code = exts.contains(ext(file)) && !Glob.any(config.list("paths.test"), file);
            for (String line : e.getValue()) {
                if (line.contains("guard:allow-secret")) continue;
                boolean hit = TOKENS.stream().anyMatch(p -> p.matcher(line).find())
                        || configFile && assigns(CONFIG_ASSIGNMENT.matcher(line))
                        || code && assigns(CODE_LITERAL.matcher(line));
                if (hit) hits.add(file + ": " + mask(line.trim()));
            }
        }
        return hits;
    }

    private static boolean assigns(Matcher m) {
        while (m.find()) if (!REFERENCE_KEY.matcher(m.group(1)).matches() && !REFERENCE_VALUE.matcher(m.group(2)).matches()) return true;
        return false;
    }

    private static String mask(String line) {
        return line.length() > 24 ? line.substring(0, 12) + "...(masked)" : "(masked)";
    }

    public static String ext(String file) {
        String name = file.substring(file.replace('\\', '/').lastIndexOf('/') + 1);
        int dot = name.lastIndexOf('.');
        return dot <= 0 ? "" : name.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    public static boolean containsDisabled(Config config, String text) {
        for (String re : config.list("tests.disabledPatterns")) {
            try {
                if (Pattern.compile(re).matcher(text).find()) return true;
            } catch (StackOverflowError e) {
                return true;
            }
        }
        return false;
    }

    public static List<String> disabledTests(Config config, Map<String, List<String>> added) {
        List<String> hits = new ArrayList<>();
        for (Map.Entry<String, List<String>> e : added.entrySet()) {
            if (!Glob.any(config.list("paths.test"), e.getKey())) continue;
            for (String line : e.getValue()) if (line.length() <= MAX_TEST_LINE && containsDisabled(config, line)) hits.add(e.getKey() + ": " + line.trim());
        }
        return hits;
    }
}
