package sdlc.selftest;

import static sdlc.selftest.Asserts.check;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import sdlc.check.DiffRules;
import sdlc.core.Config;

/** The token shapes of well-known providers, caught in any file, and ordinary lines that must stay clean.
 *  Every key is built from parts at run time: no line of this file holds one, so no secret scan fires on it. */
final class SecretShapeTests {
    private SecretShapeTests() {}

    private static final Config RULES = Config.parse("stack: java-maven\ntests:\n  codeExtensions: [java, kt, ts, js, py]\n");

    static void run() {
        caught();
        clean();
    }

    private static void caught() {
        String stripe = "51DUMMY0NOT0REAL0KEY0x7Kp2";
        Map<String, String> lines = new LinkedHashMap<>();
        lines.put("config/payments.properties", "STRIPE_KEY=" + "sk_" + "live_" + stripe);
        lines.put("config/payments.json", "{\"stripeKey\": \"" + "sk_" + "test_" + stripe + "\"}");
        lines.put("src/main/resources/application.yml", "  key: " + "rk_" + "live_" + stripe);
        lines.put("src/main/java/demo/Keys.java", "static final String STRIPE_KEY = \"" + "rk_" + "test_" + stripe + "\";");
        lines.put("docs/payments.md", "Key: " + "sk_" + "live_" + stripe);
        lines.put("src/mail.ts", "const mail = \"" + "SG" + "." + fill(22) + "." + fill(43) + "\";");
        lines.put("src/mail2.ts", "const mail = \"" + "SG" + "." + fill(22) + "." + fill(42) + "-\";");
        lines.put("config/sms.yml", "twilio: " + "S" + "K" + hex(32));
        lines.put("notes.txt", "https://hooks." + "slack.com/services/" + "T0DUMMY00/" + "B0DUMMY00/" + fill(24));
        lines.put("config/chat.conf", "app = " + "xapp" + "-1-A0DUMMY0-1234567890-" + hex(64));
        lines.put("src/ci.py", "gitlab = \"" + "glpat" + "-" + fill(20) + "\"");
        lines.put("src/ai.js", "const k = \"" + "sk" + "-proj-" + fill(48) + "\";");
        lines.put("src/ai2.js", "const k = \"" + "sk" + "-" + fill(20) + "T3Blbk" + "FJ" + fill(20) + "\";");
        lines.put("src/claude.ts", "const k = \"" + "sk" + "-ant-api03-" + fill(90) + "\";");
        lines.put("config/oauth.properties", "google.client=" + "GOCSPX" + "-" + fill(28));
        lines.put("config/oauth2.properties", "google.client=" + "GOCSPX" + "-" + fill(27) + "-");
        lines.put("config/aws.ini", "aws = " + "AS" + "IA" + "DUMMYNOTREALKEY2");
        lines.put("config/azure.conf", "conn=DefaultEndpointsProtocol=https;AccountName=demo;" + "Account" + "Key=" + fill(86) + "==");
        lines.put("README.md", "-----BEGIN " + "PRIVATE KEY-----");
        lines.put("config/old.properties", "github=" + "gh" + "p_" + fill(36));
        lines.put("docs/github.md", "  github" + "_pat_" + fill(40));
        lines.put("docs/aws.md", "AK" + "IA" + "0".repeat(16));
        lines.put("docs/chat.md", "xox" + "b-" + fill(10));
        lines.put("docs/atlassian.md", "ATAT" + "T3" + fill(20));
        lines.put("docs/quality.md", "sq" + "u_" + hex(40));
        lines.put("docs/api.md", "AI" + "za" + fill(35));
        lines.put("docs/packages.md", "npm" + "_" + fill(36));
        lines.put("docs/database.md", "JdBc:Test://local?Pass" + "Word=demo");
        for (Map.Entry<String, String> e : lines.entrySet()) {
            check("secret shape: " + e.getKey() + " is caught", !DiffRules.secrets(RULES, Map.of(e.getKey(), List.of(e.getValue()))).isEmpty());
        }
        check("secret shape: the caught line is masked", DiffRules.secrets(RULES, Map.of("docs/payments.md", List.of(lines.get("docs/payments.md")))).stream()
                .noneMatch(h -> h.contains(stripe)));
        String key = "customer." + "a".repeat(900) + "-Api_Key.backup";
        String value = "FakeValueForFixture";
        List<String> assignments = List.of(key + "=" + value, "tokenName=reference, " + key + ": '" + value + "'",
                "token=" + value, key + ".path=" + value, "notAKey=" + value, key + "=${ENV_VAR}");
        List<String> hits = DiffRules.secrets(RULES, Map.of("demo.properties", assignments));
        check("secret shape: long dotted and hyphenated keys, references and a second assignment on the same line",
                hits.size() == 3 && hits.stream().noneMatch(line -> line.contains(value)));
    }

    private static void clean() {
        List<String> code = List.of(
                "@Id private Long primaryKey;",
                "String sortKey = \"createdAt\";",
                "String cacheKey = \"user:\" + userId;",
                "val sortKey: String = \"name\"",
                "map.put(\"stripeKey\", config.get(\"stripe.key\"));",
                "UUID id = UUID.fromString(\"123e4567-e89b-12d3-a456-426614174000\");",
                "String prefix = \"" + "sk_" + "live_\";",
                "if (key.startsWith(\"" + "sk_" + "test_\")) mode = Mode.TEST;",
                "@Test void sk_live_prefix_is_masked() {}",
                "@Test void sk_live_rejectsWhenTheCardIsExpired() {}",
                "const testName = 'sk_test_retry3Times';",
                "const testName = 'rk_test_retriesOnTimeout2Times';",
                "void rejectsSkLiveKeyWithoutBody() {}",
                "String name = \"task-proj-0123456789abcdefghijklmnopqrstuvwxyz0123456789\";",
                "int disk_live_Usage2024AbcdefGhijKlmn = 1;",
                "String publishable = \"" + "pk_" + "live_" + "51DUMMY0NOT0REAL0KEY0x7Kp2\";",
                "String sku = \"SK-2024-0001\";",
                "String skuCode = \"SKU0001\";",
                "static final String ACCOUNT_KEY_HEADER = \"X-Account-Key\";",
                "private static final String SECRET_HEADER = \"X-Secret-Header\";",
                "String aiZone = \"AIza\";",
                "String greeting = \"hugs and kisses: xoxo\";",
                "SG.setVisible(true);",
                "String region = \"ASIA_PACIFIC_SOUTHEAST_1\";",
                "String zone = \"EUR" + "AS" + "IA" + "ABCDEFGHIJKLMNOP\";",
                "String code = \"" + "AS" + "IA" + "ABCDEFGHIJKLMNOPQ\";",
                "const apiKey = process.env.STRIPE_KEY;");
        List<String> config = List.of(
                "\"checkout.button.label\": \"Pay now\",",
                "\"i18nKey\": \"checkout.button.label\",",
                "messages.checkout.key=checkoutButtonLabel",
                "\"integrity\": \"sha512-" + fill(86) + "==\",",
                "resolved \"https://registry.yarnpkg.com/lodash/-/lodash-4.17.21.tgz#679591c564c3bffaae8454cf0b3df370c3d6911c\"",
                "com.google.guava:guava:31.1-jre=compileClasspath",
                "spring.datasource.url=jdbc:postgresql://localhost:5432/app",
                "logo: data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNkYPhfDwAChwGA60e6kgAAAABJRU5ErkJggg==",
                "storage=DefaultEndpointsProtocol=https;AccountName=demo;AccountKey=<your-key>",
                "stripe.key=${STRIPE_KEY}");
        List<String> prose = List.of(
                "Stripe secret keys start with " + "sk_" + "live_ or " + "sk_" + "test_; never commit one.",
                "GitLab tokens start with " + "glpat" + "-, OpenAI keys with " + "sk" + "-proj-.",
                "See https://api.slack.com/messaging/webhooks for hooks.slack.com/services addresses.",
                "-----BEGIN PUBLIC KEY-----",
                "-----BEGIN CERTIFICATE-----",
                "ssh-rsa AAAAB3NzaC1yc2EAAAADAQABAAABAQC7dummyPublicKeyOnly user@host",
                "commit 9fceb02d0ae598e95dc970b74767f19372d61af8",
                "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855  app.jar");
        int n = 0;
        for (String line : code) n += clean("src/main/java/demo/Ordinary.java", line) + clean("src/web/ordinary.ts", line);
        for (String line : config) n += clean("config/ordinary.json", line) + clean("config/ordinary.properties", line) + clean("package-lock.json", line);
        for (String line : prose) n += clean("docs/ordinary.md", line) + clean("notes.txt", line);
        n += clean("src/web/theme.css", ".sk-admin-dashboard-container-wrapper-large-blue-theme-header { }");
        check("secret shape: at least 25 ordinary lines were checked", code.size() + config.size() + prose.size() >= 25 && n == 0);
    }

    private static int clean(String file, String line) {
        List<String> hits = DiffRules.secrets(RULES, Map.of(file, List.of(line)));
        check("secret shape: stays clean in " + file + ": " + line, hits.isEmpty());
        return hits.size();
    }

    private static String fill(int n) {
        StringBuilder b = new StringBuilder();
        while (b.length() < n) b.append("DUMMYnotREAL0");
        return b.substring(0, n);
    }

    private static String hex(int n) {
        return "0dead00beef".repeat(n / 11 + 1).substring(0, n);
    }
}
