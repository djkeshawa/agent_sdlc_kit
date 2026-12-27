package sdlc.selftest;

import static sdlc.selftest.Asserts.check;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import sdlc.check.DiffRules;
import sdlc.core.Config;

/** The ways to write a password into a file that name it beside its value, and the ordinary lines that look like them.
 *  A value is put into its line at run time: no line of this file holds one, so no secret scan fires on it. */
final class SecretFormTests {
    private SecretFormTests() {}

    private static final Config RULES = Config.parse("stack: java-maven\ntests:\n  codeExtensions: [java, kt, ts, js, vue, py, go, rb, cs]\n");
    private static final String VALUE = "q8Zk2" + "LmP0wXr9";

    static void run() {
        ordinary();
        caught();
        values();
        places();
        sentences();
        hidden();
    }

    // A message goes into a terminal, a CI log and an agent's transcript: the key of the line at most, and nothing of the value.
    private static void hidden() {
        String token = "gh" + "p_" + VALUE.repeat(3), odd = "q8Zk2" + "Lm";
        for (String[] c : new String[][] {{"a.properties", "pwd=" + VALUE, "pwd: (masked)"}, {"a.yml", "  - db-password: \"" + VALUE + "\"", "db-password: (masked)"}, {"a.sh", "export API_TOKEN=" + VALUE, "API_TOKEN: (masked)"},
                {"a.txt", token, "(masked)"}, {"a.md", token + " is the token: use it", "(masked)"}, {"a.txt", token + "_token=" + VALUE, "(masked)"}, {"a.yml", odd + "token=" + VALUE, "(masked)"},
                {"a.yml", "AK" + "IAABCDEFGHIJKLMNOP_token: " + VALUE, "(masked)"}, {"a.xml", "<a>" + odd + "token=" + VALUE + "</a>", "(masked)"},
                {"a.json", "\"password\": \"" + VALUE + "\",", "password: (masked)"}, {"a.json", "{\"user\": \"shop\", \"password\": \"" + VALUE + "\"}", "(masked)"}, {"a.py", "'client_secret': '" + VALUE + "',", "client_secret: (masked)"},
                {"a.xml", "<password>" + VALUE + "</password>", "password: (masked)"}, {"a.xml", "<db:password xml:space=\"preserve\">" + VALUE + "</db:password>", "db:password: (masked)"},
                {"A.java", "private static final String apiKey = \"" + VALUE + "\";", "apiKey: (masked)"}, {"A.java", "source.setPassword(\"" + VALUE + "\");", "source.setPassword: (masked)"}, {"a.go", "\ttoken := \"" + VALUE + "\"", "token: (masked)"},
                {"a.md", "Authorization: Bearer " + token, "(masked)"}, {"a.yml", "password: " + "a7".repeat(250) + VALUE, "password: (masked)"}, {"a.yml", "p".repeat(300) + "password: " + VALUE, "(masked)"}}) {
            List<String> hits = hits(c[0], c[1]);
            check("secret form: a message shows at most the key: " + c[0] + " " + c[2] + " (" + (hits.isEmpty() ? "no hit" : hits.get(0).length() + " signs") + ")", hits.equals(List.of(c[0] + ": " + c[2])));
        }
        String off = "it.only('signs in', () => login('" + token + "'));";
        check("secret form: another message about such a line shows nothing of it", DiffRules.shown(RULES, "web/login.test.ts", off).equals("(masked)") && DiffRules.shown(RULES, "web/login.test.ts", "it.only('signs in');").equals("it.only('signs in');"));
    }

    // Collected first, by kind of file, before there was a rule for these forms.
    private static void ordinary() {
        Map<String, List<String>> lines = new LinkedHashMap<>();
        lines.put("src/locales/en.json", List.of("\"password\": \"Password\",", "\"token\": \"Token expired\",", "\"password\": \"Kennwort\",", "\"passwordHint\": \"At least 12 characters, 1 digit\",",
                "\"password_label\": \"Password2\",", "\"password\": \"\\u5bc6\\u7801\\u5bc6\\u7801\",", "\"password\": \"\u5bc6\u7801\u81f3\u5c11\u4e3a8\u4f4d\u5b57\u7b26\",", "\"password\": \"auth.password.min8\",",
                "\"forgotPassword\": \"Forgot&nbsp;password?\",", "\"password\": \"8+characters\",", "\"passwordRule\": \"at_least_8_chars!\",", "\"apiKey\": \"API-Schl\u00fcssel2\",", "\"secret\": \"Geheimnis\""));
        lines.put("config/app.json", List.of("\"password\": \"\",", "\"password\": null,", "\"password\": \"changeme\",", "\"password\": \"changeme123\",", "\"password\": \"<your password>\",", "\"password\": \"<your-password-1>\",",
                "\"password\": \"your-password-123\",", "\"password\": \"${DB_PASSWORD}\",", "\"password\": \"${DB_PASSWORD:-local1}\",", "\"password\": \"${DB_PASSWORD:local-dev1}\",", "\"secret\": \"arn:aws:secretsmanager:eu-west-1:123456789012:secret:shop\",",
                "\"secret\": \"arn:aws:secretsmanager:eu-west-1:123456789012:secret:shop/db-a1B2c3\",", "\"dbSecretArn\": \"arn:aws-cn:secretsmanager:cn-north-1:123456789012:secret:shop-a1B2c3:password::\",", "\"token\": \"{{ token }}\",", "\"token\": \"{{token1}}\",", "\"token\": \"Bearer{{token1}}\",",
                "\"password\": \"%DB_PASS1%\",", "\"password\": \"@db.password1@\",", "\"password\": \"__DB_PASSWORD1__\",", "\"password\": \"#{db_password_1}#\",", "\"password\": \"[password1]\",", "\"password\": \"env:DB_PASSWORD1\",",
                "\"secret\": \"vault:secret/data/shop#key1\",", "\"secret\": \"projects/shop-1/secrets/db/versions/3\",", "\"password\": \"/run/secrets/db1\",",
                "\"password\": \"ENC(p9Xk2mQ7vL0s)\",", "\"password\": \"ENC[AES256_GCM,data:p9Xk2mQ7,iv:x1]\",", "\"password\": \"password123\",", "\"password\": \"P@ssw0rd1\",", "\"password\": \"Test1234!\",", "\"password\": \"secret123\",",
                "\"token\": \"test-token-1\",", "\"token\": \"abcdef123456\",", "\"token\": \"xxxxxxxx1234\",", "\"token\": \"********1234\",", "\"secretName\": \"shop-db-7f9c2\",", "\"apiKeyHeader\": \"X-Api-Key2\",",
                "\"tokenUrl\": \"https://login.example.com/oauth2/token\",", "\"token\": \"https://login.example.com/oauth2/v2.0/token\",", "\"tokenExpiresAt\": \"2026-12-27T01:08:38Z\",", "\"passwordChanged\": \"2026-12-27T01:08:38Z\",",
                "\"tokenizer\": \"cl100k_base\",", "\"publicKeyToken\": \"b77a5c56" + "1934e089\",", "\"tokenLifetime\": \"720h0m0s\",", "\"maxTokens\": \"128k0000\",", "\"nextPageToken\": \"CAUQAA9xZ2\",", "\"tokenAlgorithm\": \"RSA-OAEP-256x\",", "\"token\": \"RS256withRSA\",", "\"secretary\": \"room4bB2x\","));
        lines.put("package.json", List.of("\"jsonwebtoken\": \"^9.0.2\",", "\"js-tokens\": \"4.0.0-beta1\",", "\"password-validator\": \"~5.3.0-rc1\",", "\"csrf-token\": \"npm:csrf3@1.0.2\",", "\"token\": \"node scripts/token2.js\"",
                "\"@types/jsonwebtoken\": \"9.0.1-x2\","));
        lines.put("schema/user.schema.json", List.of("\"password\": { \"type\": \"string\", \"minLength\": 8 },", "\"password\": \"string\",", "\"password\": \"varchar(255)\",", "\"password\": \"VARCHAR2(64)\",", "\"password\": \"char[64]\",",
                "\"password\": \"required|min:8|max:64\",", "\"password\": \"^(?=.*[a-z])(?=.*[0-9]).{8,}$\",", "\"passwordPattern\": \"[A-Za-z0-9]{8,}\",", "\"required\": [\"username\", \"password\"],"));
        lines.put("tokens/theme.json", List.of("\"token\": \"color-blue-500\",", "\"token\": \"color.primary.40\",", "\"token\": \"spacing/4\",", "\"token\": \"heading1\",", "\"token\": \"fontSize2xl\",", "\"token\": \"#1f2a3b4c\",", "\"token\": \"icons/key2.svg\"," ));
        lines.put("src/main/java/shop/Users.java", List.of("user.setPassword(request.getPassword());", "user.setPassword(\"\");", "user.setPassword(null);", "user.setPassword(encoder.encode(\"x1\" + raw));", "user.setPassword(\"changeme\");",
                "user.setPassword(\"password1\");", "form.setPasswordLabel(\"Kennwort2neu\");", "form.setPasswordHint(\"min8Zeichen\");", "field.setTokenType(\"oauth2Bearer9\");", "client.setToken(\"${api.token1}\");",
                "client.setToken(System.getenv(\"API_TOKEN1\"));", "client.setApiKey(vault.read(\"shop/key1\"));", "config.setSecret(\"shop-db-v2\");", "service.resetPassword(\"q8user27x\");", "parser.setTokenizer(\"cl100k_base\");",
                "model.addAttribute(\"password\", \"form.password2x\");", "Map.of(\"token\", token1);", "when(\"password\") { }", "\"password\" -> hidden1();", "@Column(name = \"password\", length = 60)", "String sql = \"select password from users where id = 1\";",
                "assertThat(user).hasFieldOrProperty(\"password\");", "@Test void setPassword_rejects8Chars() {}"));
        lines.put("src/web/login.ts", List.of("'password': '',", "'password': 'Password',", "password: string;", "'token': string;", "'password': process.env.DB_PASSWORD1,", "'password': `${env.PASS1}`,", "'password': 'current-password',", "'password': 'input[name=pwd2]',",
                "<input type=\"password\" name=\"password\" id=\"password1\">", "<label for=\"password\">Password</label>", "register('password', { minLength: 8 })", "'password': 'required|min:8',", "case 'token': return parse1(value);",
                "'password': 'Argon2PasswordEncoder',", "'token': 'oauth2-token',", "'password': '${DB_PASSWORD:-local1}',", "'secret': 'arn:aws:secretsmanager:eu-west-1:123456789012:secret:shop',", "expect(errors).toHaveProperty('password', 'tooShort8');", "headers['X-Api-Key'] = key1;"));
        lines.put("app/settings.py", List.of("\"password\": os.environ[\"DB_PASSWORD1\"],", "'password': getpass.getpass(),", "'PASSWORD': env('DB_PASSWORD1'),", "'password': {'write_only': True, 'min_length': 8},", "{'password': forms.PasswordInput(render_value=False)}",
                "'password': 'django.contrib.auth.hashers.PBKDF2PasswordHasher',", "\"token\": f\"{prefix}{token1}\",", "\"token\": \"{prefix}-{token1}\",", "'secret': 'V1SecretVolumeSource',", "'image_pull_secrets': 'list[V1LocalObjectReference]',", "'token': token1,", "keyring.set_password('shop-db2x9', user, password1)", "keyring.set_password(\"Billing2\", \"q8user27x\", typed)",
                "\"secret_access_key\": \"kD93mfEXAMPLEKEYx81\","));
        lines.put("cmd/main.go", List.of("token := \"\"", "token := os.Getenv(\"API_TOKEN1\")", "password := \"changeme\"", "token := \"Authorization\"", "secret := \"kv/data/shop-v2\"", "tokenName := \"shop-9f2c4b7a\"", "token := strings.TrimPrefix(h, \"Bearer1 \")",
                "password := \"Password must have 8 characters\"", "token, err := next(\"x1y2z3w4\")", "for _, token := range tokens1 {"));
        lines.put("pom.xml", List.of("<password>${db.password1}</password>", "<password></password>", "<password/>", "<password>changeme</password>", "<password>{COQLCE6DU6GtcS5P=}</password>", "<password>your-password-1</password>",
                "<token>@project.version1@</token>", "<token>1.2.3-rc1</token>", "<passwordPolicy>min8Upper1</passwordPolicy>", "<tokenFile>conf/k8sTokens1</tokenFile>", "<secret>shop-db-v2</secret>", "<xs:element name=\"password\" type=\"xs:string\"/>",
                "<token>org.shop.Token2Parser</token>", "<string name=\"password\">Password</string>", "<password>***hidden1***</password>", "<password>%DB_PASS1%</password>"));
        lines.put("src/main/resources/application.yml", List.of("password: ${DB_PASSWORD:-local1}", "password: \"${DB_PASSWORD:-local1}\"", "password: ${DB_PASSWORD:${OLD_PASSWORD:local1}}", "secret: arn:aws:secretsmanager:eu-west-1:123456789012:secret:shop-a1B2c3",
                "valueFrom: \"arn:aws:secretsmanager:${AWS::Region}:${AWS::AccountId}:secret:shop-a1B2c3\"", "url: jdbc:postgresql://${DB_USER:-shop}:${DB_PASSWORD:-local1}@db/shop", "password: ${DB_USER}-${STAGE}-v2", "url: postgres://shop:${DB_PASSWORD:-postgres}@db/shop", "url: postgres://shop:${DB_PASSWORD:-changeme}@db/shop", "url: https://x/${API_TOKEN:-Kingston42}/a", "token: ${{secrets.DEPLOY_TOKEN1}}"));
        lines.put("conf/shop.properties", List.of("db.password=${DB_PASSWORD:-local1}", "db.secret=arn:aws:secretsmanager:eu-west-1:123456789012:secret:shop", "shop.password=${vault:secret/db1}"));
        lines.put("Jenkinsfile", List.of("withCredentials([usernamePassword(credentialsId: 'nexus-login', usernameVariable: 'NEXUS_USR1', passwordVariable: 'NEXUS_PSW1')]) {", "credentialsId: 'nexus-login'", "password: env.NEXUS_PSW", "password: env.NEXUS_PSW1,",
                "withCredentials([string(credentialsId: 'sonar-token-2', variable: 'SONAR_TOKEN1')]) {", "setPassword(params.DB_PASSWORD1)", "server.setCredentialsId('nexus-login2')"));
        lines.put("ci/deploy.groovy", List.of("source.setPassword(System.getenv('DB_PASSWORD1'))", "source.setPassword(\"${dbPassword1}\")", "source.setPassword('changeme')", "job.setTokenName('deploy-hook-2')", "assert user.password == null"));
        lines.put("build.gradle", List.of("password = findProperty('nexusPassword1')", "setPassword(findProperty('nexusPassword1'))", "password project.property('nexusPassword1')", "credentials { username = 'shop'; password = System.getenv('NEXUS_PSW1') }", "signing { useInMemoryPgpKeys(key1, password1) }"));
        lines.put("deploy/start.sh", List.of(": \"${DB_PASSWORD:=changeme}\"", ": \"${DB_PASSWORD:?must be set}\"", "PGPASSWORD=\"${DB_PASSWORD:-local1}\" psql"));
        lines.put("deploy/task.tf", List.of("  secret = \"arn:aws:secretsmanager:eu-west-1:123456789012:secret:shop-a1B2c3\"", "  password = \"${var.db_password1}\"", "  password = \"${DB_PASSWORD:-local1}\""));
        lines.put("docs/passwords.md", List.of("Set `\"password\": \"...\"` in the file of your own computer only.", "The password: attackers read it.", "A token: RFC-6750-style, sent in a header.", "`setPassword(\"...\")` hashes it with bcrypt2.", "`<password>x1</password>` is an example."));
        int n = 0, wrong = 0;
        for (Map.Entry<String, List<String>> e : lines.entrySet()) for (String line : e.getValue()) {
            n++;
            if (!clean(e.getKey(), line)) wrong++;
        }
        check("secret form: at least 100 ordinary lines were checked (" + n + "), and none is taken for a secret", n >= 100 && wrong == 0);
    }

    private static void caught() {
        Map<String, List<String>> lines = new LinkedHashMap<>();
        lines.put("config/db.json", List.of("\"password\": \"%s\",", "{\"user\":\"shop\",\"password\":\"%s\"}", "\"db.password\" : \"%s\"", "\"client_secret\": \"%s\"", "\"apiKey\": \"%s\"", "\"password\": \"\", \"token\": \"%s\""));
        lines.put("app/settings.py", List.of("DB = {'user': 'shop', 'password': '%s'}", "\"PASSWORD\": \"%s\",", "config['password'] = '%s'", "client.set_password(\"%s\")"));
        lines.put("app/db.rb", List.of("'password' => '%s',"));
        lines.put("src/web/db.ts", List.of("'password': '%s',", "\"token\": `%s`,", "client.setToken('%s');"));
        lines.put("src/main/java/shop/Db.java", List.of("source.setPassword(\"%s\");", "source.setPassword( \"%s\" );", "new Client().setApiKey(\"%s\").open();", "source.setDbPassword('%s');"));
        lines.put("ci/Db.groovy", List.of("source.setPassword(\"%s\")", "source.setPassword('%s')", "token := \"%s\"", "def xml = '<password>%s</password>'", "[\"password\": \"%s\"]"));
        lines.put("Jenkinsfile", List.of("source.setPassword('%s')", "  writeFile file: 'a.xml', text: '<password>%s</password>'"));
        lines.put("src/Db.cs", List.of("source.SetPassword(\"%s\");"));
        lines.put("cmd/main.go", List.of("token := \"%s\"", "\tdbPassword := `%s`", "if token := \"%s\"; ok {", "\"password\": \"%s\","));
        lines.put("conf/settings.xml", List.of("<password>%s</password>", "<server><id>x</id><password> %s </password></server>", "<db:password xml:space=\"preserve\">%s</db:password>", "<client-secret>%s</client-secret>"));
        for (Map.Entry<String, List<String>> e : lines.entrySet()) for (String line : e.getValue()) {
            List<String> hits = hits(e.getKey(), line.replace("%s", VALUE));
            check("secret form: caught, and masked, in " + e.getKey() + ": " + line, hits.size() == 1 && !hits.get(0).contains(VALUE));
        }
        Config team = Config.parse("stack: java-maven\ntests:\n  codeExtensions: [java, xml]\n");
        for (String line : List.of("u.setPassword(\"%s\")", "<password>%s</password>"))
            check("secret form: both kinds of forms in a file that a team counts as code: " + line, !DiffRules.secrets(team, Map.of("rules/a.xml", List.of(line.replace("%s", VALUE)))).isEmpty());
        check("secret form: a line that a person allows passes", hits("config/db.json", "\"password\": \"" + VALUE + "\", // guard:allow" + "-secret").isEmpty());
    }

    // What makes a value look like a real one: letters and digits that make no words.
    private static void values() {
        for (String real : List.of("Winter" + "2024", "Kingston" + "42", "tr0ub" + "4dor&3", "correct" + "Horse9", "9f2c4b7a" + "11de", "4b0c9e6e-" + "8a3f-4c55-9d1e-77aa0c1b2d3e", "x7!" + "kP$2vQ", "aB3xY9z-" + "Kq7w_2Lm")) {
            check("secret form: looks real: " + real.length() + " signs, " + real.charAt(0) + "...", !hits("config/db.json", "\"password\": \"" + real + "\"").isEmpty());
        }
        for (String plain : List.of("short1", "onlyletters", "1234567890", "ALL_CAPS_NAME1", "Horse-Battery-42", "admin123!", "oauth2")) {
            check("secret form: looks like no real one: " + plain, clean("config/db.json", "\"password\": \"" + plain + "\""));
        }
        // A reference stands for the value only when it is the whole value.
        String more = "real" + "value9", arn = "arn:aws:secretsmanager:eu-west-1:123456789012:secret:shop";
        for (String[] c : new String[][] {{"a.json", "\"password\": \"${A}" + more + "\""}, {"a.yml", "password: ${A}" + more}, {"a.yml", "password: \"${A}" + more + "\""}, {"a.properties", "db.password=" + more + "${A}"}, {"a.xml", "<password>${A}" + more + "</password>"},
                {"a.json", "\"password\": \"${DB_PASSWORD:-" + VALUE + "}\""}, {"a.json", "\"password\": \"${DB_PASSWORD:-local1}" + more + "\""},
                {"a.yml", "url: postgres://shop:${DB_PASSWORD:-Kingston" + "42}@db/shop"}, {"a.sh", ": \"${DB_PASSWORD:=Kingston" + "42}\""}, {"a.json", "\"password\": \"${DB_PASSWORD:Kingston" + "42}\""}, {"a.yml", "secret: " + VALUE + arn}, {"a.yml", "secret: " + arn + " password: " + VALUE},
                {"a.json", "{\"secret\": \"" + arn + "\", \"password\": \"" + VALUE + "\"}"}, {"A.java", "String password = \"${A}" + more + "\";"}}) {
            check("secret form: a value beside a reference is caught in " + c[0] + ": " + c[1].replace(VALUE, "...").replace(more, "..."), !hits(c[0], c[1]).isEmpty());
        }
        check("secret form: a word with a number is a password, and no token", clean("config/db.json", "\"token\": \"Kingston" + "42\""));
        String deep = "\"password\": \"" + "a-".repeat(100_000) + "1\"", blanks = "\"password\"" + " ".repeat(100_000) + "x", words = "\"" + "password".repeat(25_000);
        long start = System.nanoTime();
        for (String line : List.of(deep, blanks, words, "set" + "Token".repeat(25_000), "<token".repeat(25_000), "token :" + " ".repeat(100_000), "password=${" + "a${b}".repeat(25_000) + "}1x", "password=" + "${A}".repeat(25_000) + "1", "secret: arn:aws:secretsmanager:" + "${A}".repeat(25_000),
                "a b".repeat(35_000) + " token=" + VALUE)) for (String file : List.of("a.json", "a.java", "a.xml")) hits(file, line);
        check("secret form: very long lines take no time", System.nanoTime() - start < 20_000_000_000L);
        longRuns();
    }

    // 100,000 times one sign, in a value and in a sentence. A search for the end of the value from every sign on took minutes; the limit is
    // wide, for `setup` runs this on slow and busy machines too.
    private static void longRuns() {
        for (String sign : List.of("!", "?", "*", ".", ",", ";", ")")) {
            String text = "q8" + sign.repeat(100_000) + "x";
            long start = System.nanoTime();
            hits("a.json", "\"password\": \"" + text + "\"");
            long value = System.nanoTime();
            DiffRules.said("It was password: " + text);
            long sentence = System.nanoTime();
            check("secret form: a long run of " + sign + " in a value and in a sentence takes no time (" + (value - start) / 1_000_000 + " and " + (sentence - value) / 1_000_000 + " ms)",
                    value - start < 10_000_000_000L && sentence - value < 10_000_000_000L);
        }
    }

    // Test files hold made-up passwords, and a file that is neither code nor settings is not read for these forms.
    private static void places() {
        String json = "\"password\": \"" + VALUE + "\"", setter = "u.setPassword(\"" + VALUE + "\");", xml = "<password>" + VALUE + "</password>";
        check("secret form: not in a test file", clean("src/test/resources/user.json", json) && clean("src/test/java/shop/UserTest.java", setter) && clean("src/test/resources/user.xml", xml));
        check("secret form: not in a text", clean("docs/setup.md", json) && clean("docs/setup.md", xml) && clean("notes.txt", setter));
        check("secret form: a rule there was before still reads a settings file of the tests", !hits("src/test/resources/user.properties", "password=" + VALUE).isEmpty());
    }

    private static void sentences() {
        for (String said : List.of("It was password: %s", "It was password: %s.", "Never write token: \"%s\" again.", "The api_key : `%s`, was in the log.")) {
            check("secret form: a sentence that holds one: " + said, DiffRules.said(said.replace("%s", VALUE)));
        }
        for (String said : List.of("Ask the session, not the password: attackers read it.", "Read the password: never write it.", "Use a token: RFC6750-style.", "The password: ${DB_PASSWORD1}", "Say password: changeme123 in examples.",
                "Two rules for a password: 8characters at least.", "A tokenizer: cl100k_base splits it.", "Set passwordHint: min8Zeichen for the form.", "The token: see https://example.com/a1b2c3", "No password at all.")) {
            check("secret form: a sentence that holds none: " + said, !DiffRules.said(said));
        }
    }

    private static boolean clean(String file, String line) {
        boolean clean = hits(file, line).isEmpty();
        check("secret form: stays clean in " + file + ": " + line, clean);
        return clean;
    }

    private static List<String> hits(String file, String line) {
        return DiffRules.secrets(RULES, Map.of(file, List.of(line)));
    }
}
