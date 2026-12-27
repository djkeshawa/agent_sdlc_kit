package sdlc.check;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

// Forms that name a secret beside its value and that ordinary files are full of too: "password": "Password" is a label. So the value
// decides: it counts only where its letters and digits make no words, no address, no version and no reference. A miss is better than noise.
final class SecretForms {
    private static final String WORD = "(?i:password|passwd|pwd|secret|api[_-]?key|token|credential)", VALUE = "([\"'`])([^\"'`\\s]{8,})\\2";
    private static final Pattern QUOTED_KEY = Pattern.compile("(?<=[\"'])(?=[\\w.-]{0,80}?" + WORD + ")([\\w.-]{1,120}+)[\"']\\]?\\s{0,20}+(?:=>|[:=])\\s{0,20}+" + VALUE);
    // One argument only: in set_password("shop2", user, password) the text is the name of a service.
    private static final Pattern SETTER = Pattern.compile("(?<![A-Za-z0-9])[sS]et(?=[A-Z_])(?=\\w{0,80}?" + WORD + ")(\\w{1,120}+)\\s{0,20}+\\(\\s{0,20}+" + VALUE + "\\s{0,20}+\\)");
    private static final Pattern SHORT_DECLARATION = Pattern.compile("(?<!\\w)(?=\\w{0,80}?" + WORD + ")(\\w{1,120}+)\\s{0,20}+:=\\s{0,20}+" + VALUE);
    private static final Pattern ELEMENT = Pattern.compile("<(?=[\\w.:-]{0,80}?" + WORD + ")([\\w.:-]{1,120}+)(?:\\s[^<>]{0,300}+)?>()\\s{0,20}+([^<\\s]{8,}+)\\s{0,20}+</");
    private static final Pattern SENTENCE = Pattern.compile("(?<![\\w.-])(?=[\\w.-]{0,80}?" + WORD + ")([\\w.-]{1,120}+)\\s{0,20}+:\\s{1,20}+([\"'`]?+)([^\"'`\\s]{8,})");

    // A name that tells of something about the secret, or of another thing.
    private static final Pattern OTHER_NAME = Pattern.compile("(?i).*(?:tokeni[sz]|secretar|passwordless|(?:page|next|continuation|cursor)_?token|tokens$).*"
            + "|.*(?:label|hint|text|title|message|error|placeholder|description|help|algorithm|encoder|encoding|strategy|format|kind|class|style|version|scope|issuer|audience|role|status|count|limit|size)$");

    private static final Pattern REFERENCE = Pattern.compile("\\$\\{[^{}]*+(?:\\$\\{[^{}]*+\\}[^{}]*+){0,9}+\\}");
    private static final Pattern PLAIN = Pattern.compile("(?=.*[A-Za-z])(?=.*[0-9])[!-~]+");
    // What stands for a value: a variable, a template, an encrypted text, an address, a type, a version, a date, a file, a pattern, a colour, a time, a selector.
    private static final Pattern STANDS_FOR = Pattern.compile("(?i).*(?:example|\\$[{(]|#\\{|\\{\\{|\\{[\\w.-]*\\}|\\\\u[0-9a-f]{4}|&#?\\w+;|\\[a-z|\\(\\?).*" + "|\\{.*\\}|\\[.*\\]|<.*|@.*@|__.*__|%.*%|\\*{3}.*|enc[(\\[].*"
            + "|[a-z][a-z0-9+-]{1,15}:.*|\\w+[(\\[]\\d+[)\\]]|[\\^~>=v]*\\d+\\.\\d+.*|\\d{4}-\\d\\d-\\d\\d.*|[\\w./-]+\\.[a-z]{2,5}|\\^.*"
            + "|#[0-9a-f]{8}|(?:\\d{1,9}(?:ms|us|ns|[dhms])){1,6}|[a-z]{1,20}\\[[\\w.,=~^$*|-]+\\]|(?-i:V\\d{1,2}(?:[a-z]+\\d{1,2})?(?:[A-Z][a-z]+){1,12})");
    // The words that made-up passwords are put together from; what is left of one has no letter.
    private static final Pattern MADE_UP = Pattern.compile("(?i)p[a@]ss(?:w[o0]rd|wd)?|pwd|s[e3]cr[e3]t|token|admin|root|user|test|demo|fake|mock|sample|example|dummy|default|local|dev|change|your?|some|the|key|api|my|me"
            + "|abcdefgh|abcdef|abcd|abc|qwerty|foo|bar|baz|letmein|welcome|invalid|wrong|valid|string|value|x{3,}");
    private static final Pattern WITH_NUMBER = Pattern.compile("(?i)oauth2|base64|sha\\d{1,3}|utf8|md5|argon2|bcrypt2|pbkdf2|ed25519|[hrep]s(?:256|384|512)|aes\\d{3}|x509|http2|k8s|i18n|(?<![a-z])v\\d{1,3}(?!\\w)|(?<![a-z])s3(?!\\w)");
    // fontSize2xl, RFC6750 and 100k, but not Zk2LmP0: every run of letters is a word, with one or two numbers between them
    private static final Pattern WORDS_WITH_NUMBER = Pattern.compile("\\d{0,3}+(?:(?:[A-Z]?[a-z]{2,}+|[A-Z]{2,}+[a-z]*+)++\\d{0,4}+){1,2}+|\\d{1,3}[a-z]"), NUMBER_FIRST = Pattern.compile("\\d{1,2}[a-z]{4,}"), LETTERS = Pattern.compile("[A-Za-z]*"), DIGITS = Pattern.compile("[0-9]*");

    // The first name of a line, behind marks and words such as `export` or `private String`; or the name of its first element.
    private static final Pattern KEY = Pattern.compile("^[^\\w$]{0,40}+(?:[\\w<>\\[\\]]{1,40}+\\s{1,9}+){0,6}((?=[\\w.-]{0,80}?" + WORD + ")[\\w.-]{1,80}+)[\"']?\\]?\\s{0,20}+(?:=>|[:=(])");
    private static final Pattern FIRST_ELEMENT = Pattern.compile("^\\s{0,200}+<((?=[\\w.:-]{0,80}?" + WORD + ")[\\w.:-]{1,80}+)[\\s>]");

    private SecretForms() {}

    /** What a message shows of a line that holds a secret: the key, when the line starts with one that reads as a name, and no part of the value. */
    static String masked(String line) {
        for (Pattern p : new Pattern[] {FIRST_ELEMENT, KEY}) {
            Matcher m = p.matcher(line);
            if (m.find() && words(m.group(1), "") && !DiffRules.token(m.group(1))) return m.group(1) + ": (masked)";
        }
        return "(masked)";
    }

    // A file can be both: a Jenkinsfile, or an extension that a team counts as code.
    static boolean found(String line, boolean settings, boolean code) {
        return holds(QUOTED_KEY, line) || settings && line.contains("</") && holds(ELEMENT, line) || code && (holds(SETTER, line) || holds(SHORT_DECLARATION, line));
    }

    static boolean said(String sentence) {
        return holds(SENTENCE, sentence);
    }

    private static boolean holds(Pattern form, String line) {
        Matcher m = form.matcher(line);
        while (m.find()) if (secretName(m.group(1)) && real(form == SENTENCE ? withoutEnd(m.group(3), ".,;)") : m.group(3), m.group(1))) return true;
        return false;
    }

    private static boolean secretName(String name) {
        return !DiffRules.REFERENCE_KEY.matcher(name).matches() && !OTHER_NAME.matcher(name).matches();
    }

    static boolean real(String written, String name) {
        String value = REFERENCE.matcher(written).replaceAll("");
        if (value.length() < 8 || !PLAIN.matcher(value).matches()) return false;
        return !DiffRules.REFERENCE_VALUE.matcher(value).matches() && !STANDS_FOR.matcher(value).matches() && !madeUp(value) && !words(value, name);
    }

    // From the back: a pattern that ends in $ would start again at every sign.
    private static String withoutEnd(String text, String signs) {
        int end = text.length();
        while (end > 0 && signs.indexOf(text.charAt(end - 1)) >= 0) end--;
        return text.substring(0, end);
    }

    private static boolean madeUp(String value) {
        return MADE_UP.matcher(value).replaceAll("").chars().noneMatch(Character::isLetter);
    }

    // color-blue-500, auth.password.min8, oauth2Token. One word with a number (Winter + 2024) is how people write passwords, but no token.
    private static boolean words(String value, String name) {
        String[] parts = withoutEnd(WITH_NUMBER.matcher(value).replaceAll("x"), "!?*").split("[-+_./:|,;]+");
        boolean number = parts.length > 1 || !name.toLowerCase(java.util.Locale.ROOT).matches(".*(?:pass|pwd).*");
        for (String part : parts) {
            boolean plain = LETTERS.matcher(part).matches() || DIGITS.matcher(part).matches() || NUMBER_FIRST.matcher(part).matches();
            if (!plain && !(number && WORDS_WITH_NUMBER.matcher(part).matches())) return false;
        }
        return true;
    }
}
