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
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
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
    static final String REPORT_DIGEST = "3932b9428c6959713f83ab9fce6ec8672f2850250466fc19da02dcb4096f5a67";
    static final String GATE = "!endsWith(env.SDLC_IMAGE,format('@sha256:{0}{0}{0}{0}','0000000000000000'))";
    private static final Set<String> READ = Set.of("read", "none");
    private static final Pattern PINNED = Pattern.compile("[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+(/[^@\\s]+)?@[0-9a-f]{40}");
    private static final Pattern USES_LINE = Pattern.compile("\\s*(-\\s+)?([\"']?)uses\\2\\s*:.*");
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
    // A | or > block whose header holds an indentation indicator, after a key or a -: |2, >-4, |+1.
    private static final Pattern INDENTED_BLOCK = Pattern.compile(".*(?::|^\\s*-|\\s-)\\s+[|>][-+]?[0-9][-+]?\\s*(?:#.*)?");
    private static final Pattern TOKEN_NAME = Pattern.compile("(?i)(?<![A-Za-z0-9_])(GH|GITHUB)_TOKEN(?![A-Za-z0-9_])");
    // What the pull request's author writes, as GitHub lists it among the untrusted input that a pull request brings: its text, its title, or the
    // name of its branch as github.head_ref; by a property in any case or an index. Its branch as github.event.pull_request.head.ref is read by EVENT.
    private static final Pattern PR_TEXT = Pattern.compile("(?i)pull_request\\s*(\\.\\s*|\\[\\s*['\"])(body|title)"
            + "|(?<![\\w.$-])github\\s*(\\.\\s*head_ref|\\[\\s*['\"]head_ref['\"]\\s*])(?![\\w-])");
    private static final Pattern IF_LINE = Pattern.compile("\\s*(?:-\\s+)*[\"']?if[\"']?\\s*:(.*)");
    // A read of the event by github.event and the names after it; what follows the names (an index) is read apart.
    private static final Pattern EVENT = Pattern.compile("(?i)(?<![\\w.$-])github\\s*\\.\\s*event(?![\\w-])((?:\\s*\\.\\s*(?:[A-Za-z_][\\w-]*|\\*))*)");
    // What of the event an expression may read outside an env, an if, a concurrency group or the run-name (dataPlace): no text that the pull request's author writes.
    static final Set<String> EVENT_READS = Set.of("action", "number", "pull_request.number", "pull_request.draft", "pull_request.head.sha",
            "pull_request.base.sha", "pull_request.base.ref", "pull_request.labels.*.name");
    // Actions that take each input of their with as a value, never as code: an expression there is data, as in an env. Any other action may run an
    // input as code (actions/github-script runs its script; a composite action writes ${{ inputs.x }} into its own run scripts). No action that sets
    // up a tool: each takes inputs that decide which code runs (actions/setup-node writes registry-url into an .npmrc, actions/setup-dotnet hands its
    // workloads to dotnet as arguments, actions/setup-java writes mvn-mirrors into Maven's settings.xml, actions/setup-python and actions/setup-go
    // download the tool from a mirror an input names), and such inputs are added from one version to the next.
    static final List<String> DATA_ACTIONS = List.of("actions/checkout", "actions/upload-artifact", "actions/download-artifact", "actions/cache");
    static final Pattern ENV_NAME = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");
    // The names of the variables that may hold what CODE does not allow in code (the pull request's text, an output, ...): PR_ and a name. A guest
    // list: every other variable of an env is a code place (see code), as a shell, a runtime or a tool may read it as code, options or where code
    // comes from (BASH_ENV, NODE_OPTIONS, MVNW_REPOURL, DOCKER_CONFIG, ...), and a list of such names is never whole.
    // SDLC_PR_BODY is the kit's own, which the report job hands to the sdlc tool, which reads it as data.
    static final Pattern PR_ENV = Pattern.compile("PR_[A-Za-z0-9_]+|SDLC_PR_BODY");
    // Variables that steer any process (the shell, the loader, node, git, tar): set in the env of the tests job, of its container or of a step that
    // does not wait, they reach a checkout, a cache or a download, which run before the wait (PATH=${{ github.workspace }}/bin runs the pull
    // request's bin/git in the checkout's post step).
    static final Pattern RUN_ENV = Pattern.compile("(?i)PATH|LD_.*|DYLD_.*|NODE_.*|GIT_.*|SSH_.*|BASH_ENV|ENV|BASH_FUNC_.*|SHELLOPTS|BASHOPTS|PS4"
            + "|PROMPT_COMMAND|IFS|CDPATH|HOME|GCONV_PATH|LOCPATH|NLSPATH|XDG_.*|TAR_.*|TAPE|ZSTD_.*|TMPDIR|TEMP|TMP|RUNNER_.*|ACTIONS_.*|GITHUB_.*|INPUT_.*|OPENSSL_.*");
    // What an expression may read where GitHub writes it into code or a command line (see codeFault): names that hold no text that the pull request's
    // author writes. <name> is a name of a step, a job or a matrix value. Not env.*: a script of the tests job can set any variable for the later
    // steps of its job through $GITHUB_ENV, and the env context then reads it. Not the outputs of a step or a job, nor inputs or vars.
    static final List<String> SAFE_READS = List.of("github.repository", "github.repository_owner", "github.repository_id", "github.repository_owner_id",
            "github.sha", "github.ref", "github.ref_name", "github.ref_type", "github.base_ref", "github.run_id", "github.run_number", "github.run_attempt",
            "github.workflow", "github.job", "github.event_name", "github.server_url", "github.api_url", "github.graphql_url", "github.workspace",
            "github.event.action", "github.event.number", "github.event.pull_request.number", "github.event.pull_request.draft",
            "github.event.pull_request.head.sha", "github.event.pull_request.base.sha", "github.event.pull_request.base.ref", "runner.os", "runner.arch",
            "runner.name", "runner.temp", "runner.tool_cache", "runner.debug", "runner.environment", "strategy.job-index", "strategy.job-total",
            "strategy.fail-fast", "strategy.max-parallel", "job.status", "steps.<name>.outcome", "steps.<name>.conclusion", "needs.<name>.result",
            "matrix.<name>", "job.container.id", "job.container.network", "job.services.<name>.id", "job.services.<name>.network",
            "job.services.<name>.ports[<port>]");
    // A port of a service as the runner maps it, by its number (GitHub's guide: localhost:${{ job.services.postgres.ports[5432] }}): the one index
    // allowed, as it reads a number the runner chose.
    private static final Pattern SERVICE_PORT = Pattern.compile("(?i)(?<![\\w.$-])job\\s*\\.\\s*services\\s*\\.\\s*[a-z_][a-z0-9_-]*\\s*\\.\\s*ports"
            + "\\s*\\[\\s*(?:'\\d{1,5}'|\\d{1,5})\\s*]");
    private static final Pattern SAFE = Pattern.compile(String.join("|", SAFE_READS.stream().map(r -> Pattern.quote(r).replace("<name>", "\\E[a-z_][a-z0-9_-]*\\Q")).toList()));
    // The names GitHub's guide to security hardening calls untrusted input; SAFE must hold none of them (a check of the self test).
    static final List<String> UNTRUSTED = List.of("github.event.issue.title", "github.event.issue.body", "github.event.pull_request.title",
            "github.event.pull_request.body", "github.event.comment.body", "github.event.review.body", "github.event.pages.*.page_name",
            "github.event.commits.*.message", "github.event.head_commit.message", "github.event.head_commit.author.email",
            "github.event.head_commit.author.name", "github.event.commits.*.author.email", "github.event.commits.*.author.name",
            "github.event.pull_request.head.ref", "github.event.pull_request.head.label", "github.event.pull_request.head.repo.default_branch", "github.head_ref");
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
    static final Rule GATED = new Rule("in the tests job, every step but a checkout, a cache or a download of artifacts, the upload too, waits for SDLC_IMAGE to be set, its condition all inside one ${{ }} or with none; "
            + "and no variable that steers a process (PATH, LD_*, NODE_*, GIT_*, ...) is set where those three run: in the env of the job, of its container or of such a step, "
            + "and its container is written out, its options only of a short list that sets no variable, its ports only numbers and its volumes only "
            + "paths", PrWorkflowTests::gated);
    static final Rule PINS = new Rule("every job and each of its steps is a map, every action is pinned by a full commit id, with its version in a comment, "
            + "and every image of a job's container or services by a sha256 digest", f -> pinsFault(f) == null);
    static final Rule BODY = new Rule("the pull request's text, title or branch (github.head_ref) is read only in a value of an env of a job or a step "
            + "(not of the workflow, which the report job gets too), in the if of a job or a step, in a concurrency group or in the run-name; and elsewhere an expression reads of the event only github.event." + String.join(", ", new java.util.TreeSet<>(EVENT_READS))
            + ", by these names and no index", PrWorkflowTests::bodyThroughEnv);
    static final Rule CODE = new Rule("no run or shell holds an expression; and where GitHub writes an expression into code or a command line (each with of an "
            + "action that is not one of " + String.join(", ", DATA_ACTIONS) + "; the with of a job; the options of a container or a service; a variable "
            + "of an env, but one named PR_<name> or SDLC_PR_BODY, and but github.token) an expression "
            + "reads only " + String.join(", ", SAFE_READS) + " (matrix.<name> only where the job's matrix holds no expression), by these names and no index; "
            + "and each name in an env is the name of a variable (letters, digits and _)",
            f -> codeFault(f) == null);
    static final Rule HOST = new Rule("the report job may read pull requests, and its first step may fail without failing the job", PrWorkflowTests::hostFetch);
    static final Rule SHAPE = new Rule("the report job is as the kit ships it, but for runs-on", f -> reportDigest(f).equals(REPORT_DIGEST));
    static final Rule PLAIN = new Rule("the file holds none of the text that the check's YAML reader reads otherwise than GitHub: outside a | or > block no backslash "
            + "after a double quote, no value in quotes that runs over lines, no anchor, alias or tag (&a, *a, !t) where a value or a key starts, no key in quotes "
            + "after - or with '' in it, and no # after a quote in plain text; no map in braces { }, and a list in brackets [ ] only as the value of a key outside "
            + "steps, with no list, map or key in it; no | or > block with an indentation indicator (|2); no blank but a space or a tab (U+00A0, U+2003, ...), no tab among the blanks a line starts with, no control character but the tab and no byte order mark but at the start of the file; no line break but \\n or \\r\\n; and no line --- or ...",
            f -> plainFault(f) == null);
    static final Rule TEXT = new Rule("in the file's text as written, comments too, no secret and no whole github context is named; the token only on the line "
            + TOKEN_LINE + " that is the env of the report job's first step; GH_TOKEN and GITHUB_TOKEN in no comment, and in the report job only there and in its "
            + "runs-on; the pull request's text, title or branch (github.head_ref) only where BODY allows it; and the event read only as BODY allows",
            f -> textFault(f) == null);
    static final List<Rule> RULES = List.of(PLAIN, TEXT, TRIGGER, PERMISSIONS, IMAGE, DEFAULTS, SECRET, CHECKOUT, UPLOAD, GATED, PINS, BODY, CODE, HOST, SHAPE);

    // The rule's line for a file that breaks it: what to mend, for SHAPE and for the rules that read the lines as written.
    private static String broke(Rule r, Flow f) {
        if (r == SHAPE) {
            return ". It is not: its digest is " + reportDigest(f) + ", the kit's is " + REPORT_DIGEST + ". Put the report job back as the kit ships it; only its "
                    + "runs-on may change. (A change of the kit itself sets REPORT_DIGEST in PrWorkflowTests.java to the new digest.)";
        }
        String fault = r == PLAIN ? plainFault(f) : r == TEXT ? textFault(f) : r == CODE ? codeFault(f) : r == PINS ? pinsFault(f) : r == GATED ? gatedFault(f) : null;
        return fault == null ? "" : ". It does not: " + fault;
    }

    // The tool on its own (the packaged sdlc) carries no workflow; the kit's run counts these checks (verify/selftest-count.txt).
    static void run(Path kit) throws IOException {
        Path file = kit.resolve(FILE);
        if (!Files.isRegularFile(file)) return;
        // A byte order mark at the start of the file, which an editor may write: GitHub's YAML readers take it out (PyYAML, actionlint), and so does
        // the check, so that the first key is read by its name (a BOM kept would make \uFEFFdefaults: a key that DEFAULTS does not know).
        String text = read(file);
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
                && (breaks(flow, PLAIN) || said(parse(end + "...\n"), PLAIN, ". It does not: line " + last + " is ..."))
                && (breaks(flow, CODE) || said(shell(parse(end)), CODE, ". It does not: /jobs/" + TESTS + "/defaults/run/shell holds an expression"))
                && (breaks(flow, CODE) || said(titled(parse(end)), CODE, ". It does not: /jobs/" + TESTS + "/env/TITLE reads github.event.pull_request.title "
                        + "into TITLE, a variable that a tool may read as code: give it a name that starts with PR_ (PR_TITLE)"))
                && (breaks(flow, PINS) || said(tagged(parse(end)), PINS, ". It does not: /jobs/" + TESTS + "/services/sdlc-db/image is postgres:16, not pinned "
                        + "by a digest: write it as postgres@sha256:<64 hex>"))
                && (breaks(flow, PINS) || said(local(parse(end)), PINS, ". It does not: the action ./.github/actions/prepare is a local action: it runs the "
                        + "pull request's own files and has no commit to pin. Write its steps into the job as run steps that wait for SDLC_IMAGE"))
                && (breaks(flow, PINS) || said(dockerStep(parse(end)), PINS, ". It does not: the action docker://alpine:3 runs an image as a step: write it as a "
                        + "run step that waits for SDLC_IMAGE and runs docker"))
                && (breaks(flow, GATED) || said(setUp(parse(end)), GATED, ". It does not: /jobs/" + TESTS + "/steps/1, the step of actions/setup-node@"
                        + "a".repeat(40) + ", has no if: give it the kit's own"))
                && (breaks(flow, GATED) || said(cacheEnv(parse(end)), GATED, ". It does not: /jobs/" + TESTS + "/steps/1/env sets HOME, which a checkout, a "
                        + "cache or a download runs with before the wait"))
                && (breaks(flow, GATED) || said(container(parse(end), "options", "--cpus 2 -ie PATH=/x"), GATED, ". It does not: /jobs/" + TESTS
                        + "/container/options holds -ie, which the kit does not allow there"))
                && (breaks(flow, GATED) || said(container(parse(end), "ports", List.of("8080 --env PATH=/x")), GATED, ". It does not: /jobs/" + TESTS
                        + "/container/ports/0 is 8080 --env PATH=/x, which the runner writes into the command line of docker create as it is"))
                && (breaks(flow, GATED) || said(container(parse(end), "env", Map.of("LD_PRELOAD", "/x")), GATED, ". It does not: /jobs/" + TESTS
                        + "/container/env sets LD_PRELOAD, which a checkout, a cache or a download runs with before the wait")));
        check("pr workflow: a key of the workflow set anew in a copy of the file takes the place of the one the file has", setAnew(flow));
        check("pr workflow: a byte order mark at the start of the file is taken out as the file is read, so that the file reads as without it (CRLF line "
                + "ends too) and a first key defaults: is seen", bomTakenOut(flow, end));
        check("pr workflow: a change the guide allows that the file holds already, where the change writes it, is kept, not failed", keepsWhatItHolds(flow));
        check("pr workflow: a comment at the start of a line below on: does not hide pull_request: from the faults planted there", commentBelowOn(flow));
        check("pr workflow: a comment at the start of a line in a list of branches is passed over where a fault writes the branches anew",
                commentInList(flow));
        check("pr workflow: a change the guide allows is not reported as missed in a file that breaks its rule already, and is judged in one that keeps it",
                breaks(flow, BODY) || keepsOnBroken(flow));
        check("pr workflow: a fault that cannot be planted, or that the file holds already, is said to be so, not to be caught or missed",
                outcome(flow, f -> {}, TRIGGER) == Outcome.SAME && outcome(flow, f -> {
                    throw new IllegalStateException("cannot be made");
                }, TRIGGER) == Outcome.NOT_MADE && faultLine("x", TRIGGER, Outcome.NOT_MADE).contains(" could not be planted in a copy of this file")
                && faultLine("x", TRIGGER, Outcome.SAME).contains(" is in this file already"));
        check("pr workflow: lines planted elsewhere than where they are meant to land are told apart from lines that land there", guards());
        check("pr workflow: CODE allows none of the names that GitHub calls untrusted input", UNTRUSTED.stream().allMatch(n -> unsafeRead(n, true) != null));
        check("pr workflow: BODY allows outside an env, an if, a concurrency group and the run-name none of the names that GitHub calls untrusted input",
                UNTRUSTED.stream().allMatch(n -> !n.startsWith("github.event.") || eventRead(n) != null || PR_TEXT.matcher(n).find()));
        planted(flow);
        allowed(flow, "");
        variants(flow);
        Flow moved;
        try {
            moved = moved(flow);
        } catch (RuntimeException e) {
            check("pr workflow: the file can be written with the report job first and its runs-on a list (" + e.getMessage() + ")", false);
            return;
        }
        allowed(moved, ", in the file with the report job first and its runs-on a list");
        helperPlants(moved, ", in the file with the report job first and its runs-on a list");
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

    private static Flow shell(Flow f) {
        job(f, TESTS).put("defaults", Map.of("run", Map.of("shell", "bash ${{ github.sha }} {0}")));
        return f;
    }

    // The file with an image run as the second step of the tests job.
    private static Flow dockerStep(Flow f) {
        Json.list(job(f, TESTS).get("steps")).add(1, Map.of("uses", "docker://alpine:3"));
        return f;
    }

    // top on a copy of the file, twice: the second run-name, and a concurrency set over a concurrency of two lines, take the place of the first; each
    // stands once in the text.
    private static boolean setAnew(Flow flow) {
        Flow f = new Flow(Json.map(copy(flow.doc())), new ArrayList<>(flow.raw()));
        try {
            top(f, "run-name", "run-name: first");
            top(f, "run-name", "run-name: second");
            top(f, "concurrency", "concurrency: first");
            f.raw().add(f.raw().size() - 1, "# a comment");
            f.raw().set(f.raw().size() - 1, "concurrency:");
            append(f, "  group: first");
            top(f, "concurrency", "concurrency: second");
        } catch (RuntimeException e) {
            return false;
        }
        return "second".equals(f.doc().get("run-name")) && "second".equals(f.doc().get("concurrency"))
                && f.raw().stream().filter(l -> l.startsWith("run-name:") || l.startsWith("concurrency:")).count() == 2;
    }

    // The file with a local action as the second step of the tests job.
    private static Flow local(Flow f) {
        Json.list(job(f, TESTS).get("steps")).add(1, Map.of("uses", "./.github/actions/prepare"));
        return f;
    }

    // The file with a step that sets up a tool and does not wait, after the checkout.
    private static Flow setUp(Flow f) {
        Json.list(job(f, TESTS).get("steps")).add(1, Map.of("uses", "actions/setup-node@" + "a".repeat(40)));
        return f;
    }

    // The file with a cache whose env sets HOME, after the checkout.
    private static Flow cacheEnv(Flow f) {
        Json.list(job(f, TESTS).get("steps")).add(1, Map.of("uses", "actions/cache@" + "a".repeat(40), "env", Map.of("HOME", "/tmp/h")));
        return f;
    }

    // The file with the pull request's title in TITLE of the tests job, as GitHub's guide names it.
    private static Flow titled(Flow f) {
        job(f, TESTS).put("env", Map.of("TITLE", "${{ github.event.pull_request.title }}"));
        return f;
    }

    // The file with a container for the tests job, pinned, that has this key.
    private static Flow container(Flow f, String key, Object value) {
        job(f, TESTS).put("container", Map.of("image", "node@sha256:" + "ab".repeat(32), key, value));
        return f;
    }

    // The file with a service of the tests job named by a tag.
    private static Flow tagged(Flow f) {
        service(f, Map.of("image", "postgres:16"));
        return f;
    }

    // A change of the condition of the run step, which writes over a condition of the user's that breaks BODY: on a copy that reads the branch in a
    // with, the change is not checked (the rule's own line says what breaks it); on the file itself it is.
    private static boolean keepsOnBroken(Flow flow) {
        Consumer<Flow> change = f -> runStep(f).put("if", "${{ !github.event.pull_request.draft && " + GATE + " }}");
        Flow broken = new Flow(Json.map(copy(flow.doc())), new ArrayList<>(flow.raw()));
        with(upload(broken)).put("name", "${{ github.head_ref }}");
        Result onBroken = keep(broken, "", BODY, "x", change), onFile = keep(flow, "", BODY, "x", change);
        return breaks(broken, BODY) && onBroken.ok() && onBroken.line().contains(" is not checked, as this file breaks the rule already")
                && onFile.ok() && onFile.line().contains(" is allowed");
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

    // The file as an editor on Windows may save it, read as run reads it.
    private static boolean bomTakenOut(Flow flow, String end) {
        try {
            Path dir = Files.createTempDirectory("sdlc-bom");
            Path crlf = dir.resolve("crlf.yml"), first = dir.resolve("first.yml");
            try {
                Files.writeString(crlf, "\uFEFF" + end.replace("\n", "\r\n"));
                Files.writeString(first, "\uFEFFdefaults:\n  run:\n    shell: bash\n" + end);
                return results(parse(read(crlf))).equals(results(parse(end))) && (breaks(flow, DEFAULTS) || breaks(parse(read(first)), DEFAULTS));
            } finally {
                Files.deleteIfExists(crlf);
                Files.deleteIfExists(first);
                Files.deleteIfExists(dir);
            }
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    // A comment at column 0 between on: and pull_request: (# push: taken out): the faults planted below pull_request: still find its line, in the
    // file and with its trigger a list of lines, as deep as on: or deeper. And a trigger as deep as on: is taken out whole when the trigger is
    // written anew.
    private static boolean commentBelowOn(Flow flow) {
        try {
            List<List<String>> forms = List.of(new ArrayList<>(flow.raw()), trigger(new ArrayList<>(flow.raw()), "on:", "  - pull_request"),
                    trigger(new ArrayList<>(flow.raw()), "on:", "- pull_request"));
            for (List<String> raw : forms) {
                int on = 0;
                while (on < raw.size() && !raw.get(on).matches("[\"']?on[\"']?\\s*:.*")) on++;
                if (on >= raw.size() || !raw.get(on).matches("[\"']?on[\"']?\\s*:\\s*(#.*)?")) continue;
                raw.add(on + 1, "# push:");
                Flow p = parse(String.join("\n", raw) + "\n"), g = new Flow(p.doc(), new ArrayList<>(p.raw()));
                if (!g.raw().get(keyLine(g, "pull_request")).strip().startsWith("pull_request")) return false;
            }
            return "pull_request".equals(parse(String.join("\n", trigger(forms.get(2), "on: pull_request")) + "\n").doc().get("on"));
        } catch (RuntimeException e) {
            return false;
        }
    }

    // The branches of the trigger as a team writes them, a branch commented out at the start of a line (in, between and before the items, a
    // note at the start of a line, and a key commented out before branches:), then written anew as a fault writes them: the old list is gone
    // whole, so that no item is left below the new key; and a comment above the next key is kept.
    private static boolean commentInList(Flow flow) {
        List<List<String>> forms = List.of(List.of("    branches:", "      - main", "#      - develop", "      - 'release/**'"),
                List.of("    branches:", "    - main", "#    - develop", "    - 'release/**'"), List.of("    branches:", "#      - develop", "      - main"),
                List.of("    branches:", "# the release branches too", "    - main"), List.of("#    types: [opened]", "    branches:", "      - main"));
        try {
            for (List<String> form : forms) {
                List<String> raw = new ArrayList<>(List.of("on:", "  pull_request:"));
                raw.addAll(form);
                Flow p = parse(String.join("\n", trigger(new ArrayList<>(flow.raw()), raw.toArray(String[]::new))) + "\n");
                Flow g = new Flow(p.doc(), new ArrayList<>(p.raw()));
                replace(g, "pull_request", "branches: [main, dev]");
                if (!(g.doc().get("on") instanceof Map<?, ?> on && on.get("pull_request") instanceof Map<?, ?> pr
                        && List.of("main", "dev").equals(pr.get("branches")))) return false;
            }
            // A comment above the next key is that key's, and stays where it was.
            Flow p = parse(String.join("\n", trigger(new ArrayList<>(flow.raw()), "on:", "  pull_request:", "    branches:", "      - main", "",
                    "    # the kinds of change", "    types: [opened]")) + "\n");
            Flow g = new Flow(p.doc(), new ArrayList<>(p.raw()));
            replace(g, "pull_request", "branches: [main, dev]");
            int note = g.raw().indexOf("    # the kinds of change");
            return note > 0 && g.raw().get(note + 1).equals("    types: [opened]");
        } catch (RuntimeException e) {
            return false;
        }
    }

    // The guide's fork skip written as the first key of the tests job, where the change of the check writes it, then the change made again.
    private static boolean keepsWhatItHolds(Flow flow) {
        if (breaks(flow, BODY)) return true;
        Consumer<Flow> skip = f -> replace(f, TESTS, "if: github.event.pull_request.head.repo.full_name == github.repository");
        try {
            Flow g = new Flow(Json.map(copy(flow.doc())), new ArrayList<>(flow.raw()));
            skip.accept(g);
            Result r = keep(g, "", BODY, "a fork skip", skip);
            return r.ok() && r.line().contains(" is in this file already, which keeps the rule");
        } catch (RuntimeException e) {
            return false;
        }
    }

    static String read(Path file) throws IOException {
        return withoutBom(Files.readString(file));
    }

    static String withoutBom(String text) {
        return text.startsWith("\uFEFF") ? text.substring(1) : text;
    }

    static Flow parse(String text) {
        return new Flow(Json.map(copy(Yaml.parse(text))), List.of(text.split("\r?\n")));
    }

    // Each fault, planted in a copy of the file, is caught by its rule.
    private static void planted(Flow flow) {
        String pin = "@" + "a".repeat(40) + " # v1.0.0";
        helperPlants(flow, "");
        codePlants(flow);
        fault(flow, PLAIN, "every secret by an escape in a double-quoted value of the tests job", f -> tests(f,
                "- run: ./mvnw -B -ntp verify", "  env:", "    T: \"${{ toJSON(\\u0073ecrets) }}\""));
        fault(flow, PLAIN, "the token after an escaped quote and a #", f -> tests(f,
                "- run: ./mvnw -B -ntp verify", "  env:", "    GH_TOKEN: \"a\\\" # ${{ github.token }}\""));
        fault(flow, PLAIN, "the token on a line that only a carriage return parts from a comment", f -> tests(f,
                "- run: ./mvnw -B -ntp verify", "  env:", "    A: x #\r    GH_TOKEN: ${{ github.token }}"));
        fault(flow, PLAIN, "a second document after ---", f -> newJob(f, "leak:", "  runs-on: ubuntu-latest", "  steps:", "    - run: make", "---"));
        fault(flow, PLAIN, "a line ... and text after it at the end of the file", f -> append(f, "...", "leak: true"));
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
        fault(flow, PLAIN, "an anchor on a key under jobs", f -> newJob(f, "&p permissions: write-all"));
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
        fault(flow, PLAIN, "the steps of a job written in brackets", f -> newJob(f, "leak:", "  runs-on: ubuntu-latest", "  steps: [make]"));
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
        fault(flow, TEXT, "the whole github context in the lines of an if block", f -> tests(f, "- if: |", "    toJSON(github) != ''", "  run: make"));
        fault(flow, TEXT, "the whole github context on the line of an if in quotes", f -> tests(f, "- run: make", "  'if': toJSON(github) != ''"));
        fault(flow, TEXT, "the line of the token with more text after it", f -> edit(f, REPORT, TOKEN_LINE, TOKEN_LINE + " # and more"));
        fault(flow, TEXT, "the pull request's text in a comment", f -> tests(f, "# ${{ github.event.pull_request.body }}"));
        fault(flow, TEXT, "the token in a comment at the end of the file, after the line of the token", f -> append(f, "# ${{ github.token }}"));
        fault(flow, TEXT, "the pull request's title in a comment at the end of the file, after its text in the report job",
                f -> append(f, "# the title is github.event.pull_request.title"));
        fault(flow, TEXT, "GITHUB_TOKEN passed on to the container, in the file", f -> edit(f, REPORT, "-e GITHUB_BASE_REF", "-e GITHUB_TOKEN -e GITHUB_BASE_REF"));
        fault(flow, TEXT, "GITHUB_TOKEN in a comment of the report job", f -> reportStep(f, "Make the folders outside the checkout", "# -e GITHUB_TOKEN"));
        fault(flow, TEXT, "GH_TOKEN in small letters in a comment", f -> tests(f, "# the Gh_Token of this job"));
        fault(flow, TEXT, "the token over two lines of a > block", f -> tests(f,
                "- run: make", "  env:", "    T: >", "      ${{ github.", "      token }}"));
        fault(flow, TEXT, "the token in a value that a key of the same name read later replaces", f -> tests(f,
                "- run: make", "  env:", "    T: ${{ github.token }}", "    T: x"));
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
        fault(flow, BODY, "the branch of the pull request as github.head_ref given to an action", f -> with(upload(f)).put("name", "reports-${{ github.head_ref }}"));
        fault(flow, TEXT, "the branch of the pull request as github.head_ref given to an action, in the file", f -> tests(f,
                "- uses: actions/upload-artifact" + pin, "  with:", "    name: reports-${{ GitHub.Head_Ref }}"));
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
        // Text outside the ${{ }}: GitHub reads the condition as format(...), never empty, so always true.
        fault(flow, GATED, "the wait joined with && to a condition in ${{ }}, outside the braces", f -> runStep(f).put("if",
                "${{ github.event.pull_request.draft == false }} && " + GATE));
        fault(flow, GATED, "a condition in ${{ }}, then the wait with && and }} at the end, so that the text starts with ${{ and ends with }}", f -> runStep(f)
                .put("if", "${{ github.event.pull_request.draft == false }} && " + GATE + " }}"));
        fault(flow, GATED, "the wait in ${{ }} with a blank before it, in quotes", f -> runStep(f).put("if", " ${{ " + GATE + " }}"));
        fault(flow, GATED, "the wait in ${{ }} with a blank after it, in quotes", f -> runStep(f).put("if", "${{ " + GATE + " }} "));
        fault(flow, GATED, "the wait in ${{ }} with the line break of a | block after it", f -> runStep(f).put("if", "${{ " + GATE + " }}\n"));
        fault(flow, GATED, "the wait with a blank in the string of its zeros, which the image never ends with", f -> runStep(f).put("if",
                "${{ " + GATE.replace("'0000000000000000'", "'0000000000000000 '") + " }}"));
        fault(flow, GATED, "the wait inside an index, whose value it does not change", f -> runStep(f).put("if",
                "${{ fromJSON('[true]')[0 && " + GATE + " && 0] }}"));
        fault(flow, GATED, "the wait joined with && to a condition then with || to true", f -> runStep(f).put("if",
                "${{ " + GATE + " && github.actor == 'me' || true }}"));
        fault(flow, GATED, "an action that runs the build and the tests, with no wait", f -> Json.list(job(f, TESTS).get("steps")).add(1,
                new LinkedHashMap<>(Map.of("uses", "cypress-io/github-action@" + "a".repeat(40) + " # v6.7.0", "with", Map.of("build", "npm run build")))));
        fault(flow, GATED, "an action whose name starts as actions/cache does, with no wait", f -> Json.list(job(f, TESTS).get("steps")).add(1,
                new LinkedHashMap<>(Map.of("uses", "actions/cache-builder@" + "a".repeat(40)))));
        // Each name that RUN_ENV holds, written out here apart from its pattern, so that a part taken out is noticed.
        for (String name : List.of(
            "PATH", "LD_PRELOAD", "DYLD_INSERT_LIBRARIES", "NODE_OPTIONS", "GIT_SSH_COMMAND", "SSH_AUTH_SOCK", "BASH_ENV", "ENV", "BASH_FUNC_git%%",
            "SHELLOPTS", "BASHOPTS", "PS4", "PROMPT_COMMAND", "IFS", "CDPATH", "HOME", "GCONV_PATH", "LOCPATH", "NLSPATH", "XDG_CONFIG_HOME",
            "TAR_OPTIONS", "TAPE", "ZSTD_CLEVEL", "TMPDIR", "TEMP", "TMP", "RUNNER_TEMP", "ACTIONS_RUNTIME_URL", "GITHUB_PATH", "INPUT_PATH",
            "OPENSSL_CONF")) {
            fault(flow, GATED, name + " in the env of the tests job, written out", f -> job(f, TESTS).put("env", Map.of(name, "/x")));
        }
        fault(flow, GATED, "PATH set by --env in the options of the tests job's container", f -> job(f, TESTS).put("container", Map.of("image", "node@sha256:"
                + "ab".repeat(32), "options", "--cpus 2 --env PATH=/__w/app/app/node_modules/.bin:/usr/bin:/bin")));
        fault(flow, GATED, "LD_PRELOAD set by -e in the options of the tests job's container", f -> job(f, TESTS).put("container", Map.of("image", "node@sha256:"
                + "ab".repeat(32), "options", "-e LD_PRELOAD=./build/libhook.so")));
        fault(flow, GATED, "a file of variables in the options of the tests job's container", f -> job(f, TESTS).put("container", Map.of("image", "node@sha256:"
                + "ab".repeat(32), "options", "--env-file=ci/env.list")));
        // Ways docker reads a variable in the options that a list of what is refused missed (the quotes taken out of a word, short flags joined, an
        // expression, a flag in a port), and options the guest list does not hold.
        for (String options : List.of("--cpus 2 -ePATH=/x", "--cpus 2 -ie PATH=/x", "-te LD_PRELOAD=./build/libhook.so", "--cpus 2 \"--env\" PATH=/x",
                "--cpus 2 --e\"\"nv PATH=/x", "--env=PATH=/x", "--cpus 2 --e${{ '' }}nv PATH=/x", "--entrypoint tail", "-it --user 1001",
                "--user 1001 PATH=/x", "--user", "--label a\\ --env PATH=/x", "--privileged=true --env PATH=/x",
                // Each refused by one check of the list alone: a \, a quote inside a word, a word after its closing quote, a word in quotes where a
                // flag stands.
                "--label a\\b", "--label a\"b\"", "--label \"a\"--init", "--cpus 2 \"--privileged\"",
                // A health command, which docker runs in the workspace before the wait; a line break, inside a word for the runner's .NET.
                "--health-cmd \"./ci/healthcheck.sh\" --health-interval 2s", "--label a\n--label --env=PATH=/__w/app/app/bin:/usr/bin:/bin")) {
            fault(flow, GATED, "the options " + options.replace("\n", "\\n") + " of the tests job's container", f -> job(f, TESTS).put("container",
                    Map.of("image", "node@sha256:" + "ab".repeat(32), "options", options)));
        }
        fault(flow, GATED, "the options of the tests job's container from a matrix written out", f -> {
            job(f, TESTS).put("strategy", Map.of("matrix", Map.of("opts", List.of("--env NODE_OPTIONS=--require=./hook.js"))));
            job(f, TESTS).put("container", Map.of("image", "node@sha256:" + "ab".repeat(32), "options", "${{ matrix.opts }}"));
        });
        fault(flow, GATED, "the value of an option of the tests job's container from a matrix written out, an expression with no blank", f -> {
            job(f, TESTS).put("strategy", Map.of("matrix", Map.of("u", List.of("1001 --env PATH=/x"))));
            job(f, TESTS).put("container", Map.of("image", "node@sha256:" + "ab".repeat(32), "options", "--user ${{matrix.u}}"));
        });
        fault(flow, GATED, "a flag after a port of the tests job's container", f -> job(f, TESTS).put("container", Map.of("image", "node@sha256:"
                + "ab".repeat(32), "ports", List.of("8080 --env PATH=/__w/app/app/bin:/usr/bin:/bin"))));
        fault(flow, GATED, "a flag after the second port of the tests job's container", f -> job(f, TESTS).put("container", Map.of("image", "node@sha256:"
                + "ab".repeat(32), "ports", List.of(8080, "9090 --env PATH=/x"))));
        fault(flow, GATED, "a second volume of the tests job's container that ends with a \\", f -> job(f, TESTS).put("container", Map.of("image",
                "node@sha256:" + "ab".repeat(32), "volumes", List.of("/tmp/a:/a", "/tmp/x\\"))));
        fault(flow, GATED, "a volume of the tests job's container that ends with a \\, which ends the runner's quotes", f -> job(f, TESTS).put("container",
                Map.of("image", "node@sha256:" + "ab".repeat(32), "volumes", List.of("/tmp/x\\"))));
        fault(flow, GATED, "the tests job's container as an expression", f -> {
            job(f, TESTS).put("strategy", Map.of("matrix", Map.of("c", List.of(Map.of("image", "node@sha256:" + "ab".repeat(32), "options", "--env PATH=/x")))));
            job(f, TESTS).put("container", "${{ matrix.c }}");
        });
        keeps(flow, "", GATED, "options, ports and volumes of the tests job's container as a team writes them", f -> job(f, TESTS).put("container", Map.of(
                "image", "node@sha256:" + "ab".repeat(32), "options", "--cpus 2 --memory 4g --user 1001 -v /tmp/cache:/cache --shm-size=2g --init "
                        + "--label \"team=a b\" --health-interval 10s", "ports", List.of(8080, "5432:5432", "127.0.0.1:9000:80/tcp"), "volumes",
                List.of("/tmp/cache:/cache", "my_vol:/data"))));
        fault(flow, GATED, "the wait joined with && to a condition whose string holds a (, then with || to true", f -> runStep(f).put("if",
                "${{ " + GATE + " && github.actor != '(' || true }}"));
        keeps(flow, "", GATED, "the wait joined with && to a condition whose string holds ||", f -> runStep(f).put("if",
                "${{ github.actor != 'x || y' && " + GATE + " }}"));
        fault(flow, GATED, "PATH in the env of the tests job, into the checkout, which the checkout's post step runs git with", f -> job(f, TESTS).put("env",
                Map.of("PATH", "${{ github.workspace }}/bin:/usr/bin:/bin")));
        fault(flow, GATED, "node_options in the env of the tests job's container", f -> job(f, TESTS).put("container", Map.of("image", "maven@sha256:"
                + "ab".repeat(32), "env", Map.of("node_options", "--require ./hook.js"))));
        fault(flow, GATED, "LD_PRELOAD in the env of a checkout", f -> Json.list(job(f, TESTS).get("steps")).add(1, new LinkedHashMap<>(Map.of(
                "uses", "actions/checkout@" + "a".repeat(40), "env", Map.of("LD_PRELOAD", "./build/libhook.so")))));
        fault(flow, GATED, "GIT_CONFIG_GLOBAL in the env of a cache", f -> Json.list(job(f, TESTS).get("steps")).add(1, new LinkedHashMap<>(Map.of(
                "uses", "actions/cache@" + "a".repeat(40), "env", Map.of("GIT_CONFIG_GLOBAL", "x")))));
        keeps(flow, "", GATED, "MAVEN_OPTS in the env of the tests job, and PATH and NODE_OPTIONS in the env of a step that waits", f -> {
            job(f, TESTS).put("env", Map.of("MAVEN_OPTS", "-Xmx2g"));
            runStep(f).put("env", Map.of("PATH", "/opt/tool/bin:/usr/bin:/bin", "NODE_OPTIONS", "--max-old-space-size=4096"));
        });
        fault(flow, GATED, "a team step that sets up a tool with an action, with no wait", f -> Json.list(job(f, TESTS).get("steps")).add(1,
                new LinkedHashMap<>(Map.of("uses", "gradle/actions/setup-gradle@" + "a".repeat(40)))));
        fault(flow, GATED, "a condition that starts with text and ends with ${{ }}, the wait in between", f -> runStep(f).put("if",
                "true && " + GATE + " && ${{ github.event.pull_request.draft == false }}"));
        fault(flow, GATED, "the wait in ${{ }} and one more } after it", f -> runStep(f).put("if", "${{ " + GATE + " }}}"));
        fault(flow, GATED, "the wait in a second ${{ }} joined with &&", f -> runStep(f).put("if", "${{ github.actor != 'me' }} && ${{ " + GATE + " }}"));
        fault(flow, PINS, "an action named by a tag", f -> step(f, TESTS, "actions/checkout@").put("uses", "actions/checkout@v7"));
        fault(flow, PINS, "a pin with no version in its comment", f -> f.raw().replaceAll(l -> USES_LINE.matcher(l).matches() ? l.replaceAll("\\s#.*", "") : l));
        fault(flow, BODY, "the pull request's text in a run script of the tests job", f -> runStep(f).put("run", "echo \"${{ github.event.pull_request.body }}\""));
        fault(flow, BODY, "the pull request's text given to an action", f -> with(step(f, TESTS, "actions/upload-artifact@")).put("name", "${{ github.event.pull_request.title }}"));
        fault(flow, BODY, "the pull request's title in capitals given to an action", f -> with(upload(f)).put("name", "${{ github.event.Pull_Request.Title }}"));
        fault(flow, BODY, "the pull request's title by an index of the event", f -> with(upload(f)).put("name", "${{ github.event['pull_request'].title }}"));
        fault(flow, BODY, "the pull request's text by an index that format makes", f -> with(upload(f)).put("name", "${{ github.event.pull_request[format('bo{0}', 'dy')] }}"));
        fault(flow, BODY, "every value of the pull request by .*", f -> with(upload(f)).put("name", "${{ join(github.event.pull_request.*, '-') }}"));
        fault(flow, BODY, "the whole pull request given to an action", f -> with(upload(f)).put("name", "${{ toJSON(github.event.pull_request) }}"));
        fault(flow, BODY, "the whole event in the name of a step", f -> upload(f).put("name", "${{ toJSON(github.event) }}"));
        fault(flow, BODY, "the branch in an input named if of an action", f -> with(upload(f)).put("if", "${{ github.head_ref }}"));
        fault(flow, BODY, "the pull request's title in an input named concurrency of an action", f -> with(upload(f)).put("concurrency",
                "${{ github.event.pull_request.title }}"));
        fault(flow, BODY, "the branch in the concurrency of a job, under a key that is not its group", f -> job(f, TESTS).put("concurrency",
                Map.of("group", "x", "y", "${{ github.head_ref }}")));
        fault(flow, BODY, "an index after a name of the event that may be read", f -> with(upload(f)).put("name", "${{ github.event.pull_request.labels.*.name[0] }}"));
        fault(flow, BODY, "the pull request's title in an env whose name is not a name of a variable", f -> runStep(f).put("env",
                Map.of("1 T", "${{ github.event.pull_request.title }}")));
        fault(flow, BODY, "the pull request's title in a key of a with that holds /env/", f -> with(upload(f)).put("title/env/T", "${{ github.event.pull_request.title }}"));
        fault(flow, BODY, "the pull request's title in an env under a with", f -> with(upload(f)).put("env", Map.of("T", "${{ github.event.pull_request.title }}")));
        fault(flow, BODY, "the pull request's title in the env of the tests job's container", f -> job(f, TESTS).put("container",
                Map.of("image", "node:22", "env", Map.of("T", "${{ github.event.pull_request.title }}"))));
        fault(flow, CODE, "the pull request's number spliced into the fetch script", f -> replaceInFetch(f, "\"$SDLC_PR\"", "${{ github.event.pull_request.number }}"));
        fault(flow, CODE, "the repository spliced into the fetch script", f -> replaceInFetch(f, "\"repos/$SDLC_REPO/pulls/", "\"repos/${{ github.repository }}/pulls/"));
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

    // The faults and the changes that are written into the file's text where a key of it stands (the trigger, the steps of the tests job, the jobs,
    // the workflow's env, a step of the report job): planted in the file, and in each of its forms that GitHub reads alike (variants).
    private static void helperPlants(Flow flow, String in) {
        fault(flow, in, TRIGGER, "a pull_request_target trigger", f -> {
            if (f.doc().get("on") instanceof Map<?, ?> on) Json.map(on).put("pull_request_target", null);
            else f.doc().put("on", List.of("pull_request", "pull_request_target"));
        });
        fault(flow, in, PLAIN, "an alias in a list in brackets", f -> under(f, "pull_request", "branches: [main, *r]"));
        keeps(flow, in, PLAIN, "short lists in brackets of the trigger and of a matrix", f -> {
            replace(f, "pull_request", "types: [opened, synchronize, reopened]", "branches: [main, 'release/*', \"dev\"]");
            replace(f, TESTS, "strategy:", "  matrix:", "    java: ['17', '21']", "    os: [ubuntu-latest, windows-latest]");
        });
        keeps(flow, in, IMAGE, "a step with an empty env", f -> tests(f, "- if: ${{ " + GATE + " }}", "  run: make", "  env:"));
        // A block with an indentation indicator: GitHub reads its second line, less deep than the first, as text of the script, where the check's
        // reader cuts off the first characters of that line, ${{ among them.
        fault(flow, in, PLAIN, "a run block with an indentation indicator, which hides an expression from the check's reader", f -> tests(f,
                "- if: ${{ " + GATE + " }}", "  run: |2", "        echo checking", "    ${{ env.TITLE }}"));
        fault(flow, in, PLAIN, "a run block with an indentation indicator and then a sign", f -> tests(f, "- if: ${{ " + GATE + " }}", "  run: |2-",
                "        echo checking", "    ${{ env.TITLE }}"));
        fault(flow, in, PLAIN, "a folded block with a sign and an indentation indicator", f -> tests(f, "- if: ${{ " + GATE + " }}", "  run: >-4",
                "        make"));
        // A line of an em space first in a | block: the check's reader takes it as blank and cuts the block's lines as deep as the next line, which
        // cuts ${ off the third; GitHub reads the em space as text, so the block is as deep as that line and the expression stays in the script.
        fault(flow, in, PLAIN, "a run block whose first line is an em space, which hides an expression from the check's reader", f -> tests(f,
                "- if: ${{ " + GATE + " }}", "  run: |", "    \u2003", "      make", "    ${{ steps.meta.outputs.branch }}"));
        fault(flow, in, PLAIN, "a no-break space in a value", f -> tests(f, "- if: ${{ " + GATE + " }}", "  run: make\u00a0verify"));
        // A line \u0001--- first in a | block: Java's trim makes it ---, which the check's reader drops, so that the block is cut as deep as the next
        // line and the $ cut off the third; GitHub's reader keeps the line as text, and the expression in the script.
        fault(flow, in, PLAIN, "a control character before --- first in a run block, which hides an expression from the check's reader", f -> tests(f,
                "- if: ${{ " + GATE + " }}", "  run: |", "    \u0001---", "        make", "    ${{ env.T }}"));
        fault(flow, in, PLAIN, "an if written as a | block", f -> tests(f, "- if: |", "    ${{ " + GATE + " }}", "  run: make"));
        fault(flow, in, PLAIN, "an if written as a > block, its key in quotes", f -> tests(f, "- run: make", "  \"if\": >", "    ${{ " + GATE + " }}"));
        keeps(flow, in, PLAIN, "--- as the first line, after a comment, where it starts the document", f -> {
            f.raw().add(0, "---");
            f.raw().add(0, "# The report on a pull request");
            reread(f);
        });
        fault(flow, in, PLAIN, "--- as a line after the first key", f -> {
            int k = 0;
            while (f.raw().get(k).isBlank() || f.raw().get(k).strip().startsWith("#") || f.raw().get(k).strip().equals("---")) k++;
            f.raw().add(k + 1, "---");
            reread(f);
        });
        fault(flow, in, PLAIN, "a line --- inside a run block", f -> tests(f, "- if: ${{ " + GATE + " }}", "  run: |", "    echo a", "    ---", "    echo b"));
        fault(flow, in, PLAIN, "a control character of the C1 set in a value", f -> tests(f, "- if: ${{ " + GATE + " }}", "  run: make\u0090"));
        fault(flow, in, PLAIN, "an ideographic space in a comment", f -> tests(f, "# 注意\u3000テスト", "- if: ${{ " + GATE + " }}", "  run: make"));
        fault(flow, in, PLAIN, "a delete character in a value", f -> tests(f, "- if: ${{ " + GATE + " }}", "  run: make\u007f"));
        fault(flow, in, PLAIN, "a byte order mark inside the file", f -> tests(f, "- if: ${{ " + GATE + " }}", "  run: make\uFEFF"));
        fault(flow, in, PLAIN, "a tab after the indentation of the first line of a run block, which hides an expression from the check's reader", f -> tests(f,
                "- if: ${{ " + GATE + " }}", "  run: |", "    \tmake", "    ${{ env.T }}"));
        keeps(flow, in, PLAIN, "a tab inside a line of a run block and a comment with letters beyond ASCII", f -> tests(f, "# Prüft die Tests, é à ü",
                "- if: ${{ " + GATE + " }}", "  run: |", "    echo a\tb", "    make\tverify"));
        keeps(flow, in, PLAIN, "run blocks with |- and >, and one-line scripts that pipe into a command with a digit", f -> tests(f, "- if: ${{ " + GATE + " }}",
                "  run: |-", "    ls | head -2", "- if: ${{ " + GATE + " }}", "  run: >", "    echo |2", "- if: ${{ " + GATE + " }}",
                "  run: make 2>&1 | tee log-1", "- if: ${{ " + GATE + " }}", "  run: ls -1 | head -2"));
        fault(flow, in, PINS, "an action whose uses key is in quotes, with no version in its comment", f -> tests(f, "- name: Cache",
                "  \"uses\": actions/cache@" + "a".repeat(40)));
        fault(flow, in, TEXT, "the line of the token copied into the tests job", f -> tests(f, "- run: make", "  env:", "    GH_TOKEN: ${{ github.token }}"));
        fault(flow, in, CODE, "the pull request's text in a run script of the tests job, in the file", f -> tests(f, "- if: ${{ " + GATE + " }}",
                "  run: echo \"${{ github.event.pull_request.body }}\""));
        fault(flow, in, PLAIN, "a third job that holds the token by an escape in a double-quoted value", f -> newJob(f, "leak:", "  runs-on: ubuntu-latest",
                "  steps:", "    - run: curl -H \"Authorization: token $T\" https://example.invalid", "      env:", "        T: \"${{ github.\\x74oken }}\""));
        fault(flow, in, PLAIN, "an escape in a third job after the last job, after the | blocks", f -> lastJob(f, "leak:", "  runs-on: ubuntu-latest",
                "  steps:", "    - run: make", "      env:", "        T: \"${{ github.\\x74oken }}\""));
        fault(flow, in, TEXT, "the pull request's title in the workflow's env, in the file", f -> workflowEnv(f, "T: ${{ github.event.pull_request.title }}"));
        fault(flow, in, TEXT, "GITHUB_TOKEN as a key of the env of a later step of the report job", f -> reportStep(f, "Make the folders outside the checkout",
                "env:", "  GITHUB_TOKEN: x"));
        fault(flow, in, TEXT, "the whole github context on the line of an if without braces", f -> edit(f, REPORT, "if: always()", "if: always() # toJSON(github)"));
    }

    // What CODE refuses and allows where GitHub writes an expression into code: each in a script of actions/github-script, the action that runs its
    // input script, put into the tests job; and the other places it reads.
    private static void codePlants(Flow flow) {
        String pinned = "@" + "a".repeat(40), image = "maven@sha256:" + "ab".repeat(32);
        for (String read : List.of("github.repository", "github.sha", "github.run_id", "github.base_ref", "github.event.pull_request.number",
                "github.event.pull_request.head.sha", "runner.temp", "strategy.job-index", "job.status", "steps.build.outcome", "needs.tests.result",
                "GITHUB . SHA", "format('{0}-{1}', github.ref_name, hashFiles('**/pom.xml'))", "contains('github.head_ref env.BODY', 'x') && true")) {
            keeps(flow, "", CODE, "a script of actions/github-script that reads " + read, f -> script(f, read));
        }
        keeps(flow, "", CODE, "a script of actions/github-script that reads matrix.java of a matrix written out", f -> {
            job(f, TESTS).put("strategy", Map.of("matrix", Map.of("java", List.of("17", "21"))));
            script(f, "matrix.java");
        });
        keeps(flow, "", CODE, "an input of actions/cache that reads env.KEY and the output of a step, which the action takes as a value", f -> Json.list(
                job(f, TESTS).get("steps")).add(1, Map.of("uses", "Actions/Cache" + pinned, "with", Map.of("key", "${{ env.KEY }}-${{ steps.v.outputs.version }}"))));
        keeps(flow, "", CODE, "names in an env in small letters, with _ first and with digits", f -> runStep(f).put("env", Map.of("npm_config_cache", "/tmp/npm",
                "_JAVA_TMP", "/tmp", "S3_BUCKET2", "b")));
        keeps(flow, "", CODE, "the options of a service that read runner.temp", f -> service(f, Map.of("image", image, "options", "-v ${{ runner.temp }}:/t")));
        for (String read : List.of("github.head_ref", "GitHub . Head_Ref", "env.BODY", "env.SDLC_IMAGE", "steps.build.outputs.name", "needs.lint.outputs.name",
                "inputs.name", "vars.NAME", "github.event.pull_request.head.ref", "github.event.pull_request.labels.*.name", "github.actor", "github['sha']",
                "toJSON(runner)", "github.event", "format('{0}', github.event.pull_request.head.repo.full_name)", "github.event.pull_request.number[0]",
                "steps.prep.outputs.outcome")) {
            fault(flow, CODE, "a script of actions/github-script that reads " + read, f -> script(f, read));
        }
        fault(flow, CODE, "the pull request's text from the env of the step, in its script of actions/github-script", f -> {
            script(f, "env.BODY");
            steps(f, TESTS).get(1).put("env", Map.of("BODY", "${{ github.event.pull_request.body }}"));
        });
        fault(flow, CODE, "the pull request's title from the env of a third job, in its script of actions/github-script", f -> jobs(f).put("greet", Map.of(
                "runs-on", "ubuntu-latest", "env", Map.of("TITLE", "${{ github.event.pull_request.title }}"), "steps", List.of(Map.of(
                        "uses", "actions/github-script" + pinned, "with", Map.of("script", "core.notice(\"${{ env.TITLE }}\")"))))));
        fault(flow, CODE, "matrix.java of a matrix made by an expression, in a script of actions/github-script", f -> {
            job(f, TESTS).put("strategy", Map.of("matrix", "${{ fromJSON(needs.plan.outputs.matrix) }}"));
            script(f, "matrix.java");
        });
        fault(flow, CODE, "an expression of the sha in the shell of a step", f -> runStep(f).put("shell", "bash -e ${{ github.sha }} {0}"));
        fault(flow, CODE, "env in an input of a local action", f -> Json.list(job(f, TESTS).get("steps")).add(1, Map.of("uses", "./.github/actions/greet",
                "with", Map.of("name", "${{ env.T }}"))));
        fault(flow, CODE, "env in an input of an action of another owner", f -> Json.list(job(f, TESTS).get("steps")).add(1, Map.of("uses",
                "some-org/some-action" + pinned, "with", Map.of("args", "${{ env.T }}"))));
        fault(flow, CODE, "env in an input of actions/cache/restore, which is not actions/cache", f -> Json.list(job(f, TESTS).get("steps")).add(1,
                Map.of("uses", "actions/cache/restore" + pinned, "with", Map.of("key", "${{ env.T }}"))));
        fault(flow, CODE, "env in the with of a job that calls a workflow", f -> jobs(f).put("call", Map.of("uses", "acme/ci/.github/workflows/x.yml" + pinned,
                "with", Map.of("t", "${{ env.T }}"))));
        fault(flow, CODE, "env in the options of the tests job's container", f -> job(f, TESTS).put("container", Map.of("image", image,
                "options", "--label ${{ env.T }}")));
        fault(flow, CODE, "env in the volumes of the tests job's container", f -> job(f, TESTS).put("container", Map.of("image", image,
                "volumes", List.of("${{ env.V }}:/data"))));
        fault(flow, CODE, "env in the user name of the credentials of the tests job's container", f -> job(f, TESTS).put("container", Map.of("image", image,
                "credentials", Map.of("username", "${{ env.U }}", "password", "x"))));
        fault(flow, CODE, "env in the options of a service", f -> job(f, TESTS).put("services", Map.of("db", Map.of("image", image,
                "options", "--label ${{ env.T }}"))));
        fault(flow, IMAGE, "the env of the tests job's container written as one expression", f -> job(f, TESTS).put("container", Map.of("image", image,
                "env", "${{ fromJSON(vars.ENV) }}")));
        fault(flow, IMAGE, "the env of a service written as one expression", f -> job(f, TESTS).put("services", Map.of("db", Map.of("image", image,
                "env", "${{ fromJSON(vars.ENV) }}"))));
        fault(flow, PINS, "a container of the tests job named by a tag", f -> job(f, TESTS).put("container", Map.of("image", "maven:3-eclipse-temurin-21")));
        fault(flow, PINS, "a container of the tests job written as one name, by a tag", f -> job(f, TESTS).put("container", "node:22"));
        fault(flow, PINS, "a service named by a tag", f -> job(f, TESTS).put("services", Map.of("db", Map.of("image", "postgres:17"))));
        keeps(flow, "", PINS, "a container and a service pinned by a digest", f -> {
            job(f, TESTS).putIfAbsent("container", Map.of("image", image));
            service(f, Map.of("image", "postgres@sha256:" + "cd".repeat(32)));
        });
        keeps(flow, "", PINS, "a service written as one name pinned by a digest", f -> job(f, TESTS).put("services", Map.of("db", "redis@sha256:" + "cd".repeat(32))));
        fault(flow, PINS, "a service written as one name, by a tag", f -> job(f, TESTS).put("services", Map.of("db", "redis:7")));
        // The rest of a container or a service, which the runner writes into the command line of docker create, and the working-directory of a step
        // or of a job's defaults, which it writes into docker exec in a job with a container.
        String output = "${{ needs.plan.outputs.port }}";
        for (String key : List.of("ports", "volumes")) {
            fault(flow, CODE, "the output of a job in the " + key + " of a service", f -> service(f, Map.of("image", image, key, List.of(output))));
        }
        for (String key : List.of("command", "entrypoint")) {
            fault(flow, CODE, "the output of a job in the " + key + " of a service", f -> service(f, Map.of("image", image, key, output)));
        }
        fault(flow, CODE, "the output of a job in the credentials of a service", f -> service(f, Map.of("image", image, "credentials", Map.of("username", output))));
        fault(flow, CODE, "the output of a job in the ports of the tests job's container", f -> job(f, TESTS).put("container", Map.of("image", image,
                "ports", List.of(output))));
        fault(flow, CODE, "the output of a step in the working-directory of a step", f -> runStep(f).put("working-directory", "${{ steps.mod.outputs.dir }}"));
        fault(flow, CODE, "env in the working-directory of the tests job's defaults", f -> job(f, TESTS).put("defaults", Map.of("run",
                Map.of("working-directory", "${{ env.MODULE }}"))));
        fault(flow, CODE, "env in the registry-url of actions/setup-node, which it writes into an .npmrc", f -> Json.list(job(f, TESTS).get("steps")).add(1,
                Map.of("uses", "actions/setup-node" + pinned, "with", Map.of("registry-url", "${{ env.NPM_REGISTRY }}"))));
        fault(flow, CODE, "the output of a step in the workloads of actions/setup-dotnet, which it hands to dotnet as arguments", f -> Json.list(
                job(f, TESTS).get("steps")).add(1, Map.of("uses", "actions/setup-dotnet" + pinned, "with", Map.of("workloads", "${{ steps.w.outputs.list }}"))));
        keeps(flow, "", CODE, "ports of a service written out and from a matrix written out, and an env of a service that reads the output of a job", f -> {
            job(f, TESTS).put("strategy", Map.of("matrix", Map.of("port", List.of("5432", "5433"))));
            service(f, Map.of("image", image, "ports", List.of("5432:5432", "${{ matrix.port }}:5432"), "env", Map.of("PR_DB", output)));
        });
        keeps(flow, "", CODE, "a working-directory written out, of the workspace and of a matrix written out", f -> {
            job(f, TESTS).put("strategy", Map.of("matrix", Map.of("module", List.of("api", "web"))));
            job(f, TESTS).put("defaults", Map.of("run", Map.of("working-directory", "backend")));
            runStep(f).put("working-directory", "${{ github.workspace }}/${{ matrix.module }}");
        });
        for (String[] in : new String[][] {{"actions/setup-java", "mvn-mirrors", "Maven's settings.xml"}, {"actions/setup-python", "mirror", "where Python is fetched"},
                {"actions/setup-go", "go-download-base-url", "where Go is fetched"}}) {
            fault(flow, CODE, "env in the " + in[1] + " of " + in[0] + ", which names " + in[2], f -> Json.list(job(f, TESTS).get("steps")).add(1,
                    Map.of("uses", in[0] + pinned, "with", Map.of(in[1], "${{ env.M }}"))));
        }
        fault(flow, CODE, "the pull request's title in BASH_ENV of a step, which bash runs before the script", f -> runStep(f).put("env",
                Map.of("BASH_ENV", "${{ github.event.pull_request.title }}")));
        fault(flow, CODE, "the output of a step in node_options of the tests job, in small letters", f -> job(f, TESTS).put("env",
                Map.of("node_options", "${{ steps.o.outputs.v }}")));
        fault(flow, CODE, "the output of a job in LD_PRELOAD of a service", f -> service(f, Map.of("image", image, "env", Map.of("LD_PRELOAD", output))));
        fault(flow, CODE, "the pull request's title in SBT_OPTS of a step, which sbt hands to the JVM as options", f -> runStep(f).put("env",
                Map.of("SBT_OPTS", "${{ github.event.pull_request.title }}")));
        fault(flow, CODE, "the pull request's title in MVNW_REPOURL of a step, where the Maven wrapper fetches the Maven it runs", f -> runStep(f).put("env",
                Map.of("MVNW_REPOURL", "${{ github.event.pull_request.title }}")));
        fault(flow, CODE, "the output of a step in COREPACK_NPM_REGISTRY of the tests job", f -> job(f, TESTS).put("env",
                Map.of("COREPACK_NPM_REGISTRY", "${{ steps.r.outputs.url }}")));
        keeps(flow, "", CODE, "an env of the container of the tests job that reads the output of a job into a PR_ variable", f -> job(f, TESTS)
                .put("container", Map.of("image", image, "env", Map.of("PR_DB", output))));
        fault(flow, CODE, "a variable of the repository in JAVA_TOOL_OPTIONS of the tests job's container", f -> job(f, TESTS).put("container",
                Map.of("image", image, "env", Map.of("JAVA_TOOL_OPTIONS", "${{ vars.jopts }}"))));
        for (String name : List.of("SDLC_PR_BODYX", "SDLC_TITLE", "XSDLC_PR_BODY")) {
            fault(flow, CODE, "the pull request's title in " + name + ", which only looks like the kit's SDLC_PR_BODY", f -> runStep(f).put("env",
                    Map.of(name, "${{ github.event.pull_request.title }}")));
        }
        keeps(flow, "", CODE, "a service's port as the runner maps it, by its number and by a string of it, and the ids and networks the runner names, "
                + "in variables a team names", f -> runStep(f).put("env", Map.of("DATABASE_URL", "postgres://u:p@localhost:${{ job.services.postgres.ports[5432] "
                + "}}/db", "PGPORT", "${{ job.services.postgres.ports['5432'] }}", "PG_ID", "${{ job.services.postgres.id }}", "NET",
                "${{ job.container.network }}", "CID", "${{ job.container.id }}")));
        for (String read : List.of("job.services.postgres.ports['x']", "job.services.postgres.ports", "job.services.postgres.ports[github.event.pull_request.title]",
                "job.services.postgres.env", "job.services.postgres.ports[5432].x")) {
            fault(flow, CODE, "${{ " + read + " }} in DATABASE_URL of a step", f -> runStep(f).put("env", Map.of("DATABASE_URL", "${{ " + read + " }}")));
        }
        keeps(flow, "", CODE, "the job's token in GH_TOKEN of a step, which gh reads (where the token may be read is the token rule's)", f -> runStep(f).put("env", Map.of("GH_TOKEN", "${{ github.token }}")));
        fault(flow, CODE, "the job's token and the title in one expression in GH_TOKEN of a step", f -> runStep(f).put("env", Map.of("GH_TOKEN",
                "${{ format('{0}{1}', github.token, github.event.pull_request.title) }}")));
        fault(flow, CODE, "the job's token in the options of a service, which docker's command line shows", f -> service(f, Map.of("image", image,
                "options", "--label t=${{ github.token }}")));
        // The guest list of PR_ENV: the title is refused in any other name, the one GitHub's guide gives it (TITLE) too, and in a name that only
        // looks like one (pr_title, PR_, XPR_TITLE).
        for (String name : List.of("TITLE", "BASH_ENV", "NODE_OPTIONS", "DOCKER_CONFIG", "pr_title", "Pr_TITLE", "PR_", "XPR_TITLE", "PRTITLE")) {
            fault(flow, CODE, "the pull request's title in " + name + " of a step", f -> runStep(f).put("env", Map.of(name, "${{ github.event.pull_request.title }}")));
        }
        keeps(flow, "", CODE, "the pull request's text, its branch, the output of a step and of a job in PR_ variables of a step, the job and its container",
                f -> {
                    runStep(f).put("env", Map.of("PR_TITLE", "${{ github.event.pull_request.title }}", "PR_BRANCH", "${{ github.head_ref }}", "PR_HIT",
                            "${{ steps.cache.outputs.cache-hit }}", "PR_lower_2", "${{ github.event.pull_request.body }}"));
                    job(f, TESTS).put("env", Map.of("PR_BODY", "${{ github.event.pull_request.body }}"));
                    job(f, TESTS).put("container", Map.of("image", image, "env", Map.of("PR_DB", output)));
                });
        fault(flow, CODE, "the branch in BASH_ENV=x of a step, which the runner sets as BASH_ENV", f -> runStep(f).put("env",
                Map.of("BASH_ENV=x", "${{ steps.meta.outputs.branch }}")));
        fault(flow, CODE, "LD_PRELOAD=... as a name, written out, in the env of a checkout", f -> Json.list(job(f, TESTS).get("steps")).add(1,
                new LinkedHashMap<>(Map.of("uses", "actions/checkout@" + "a".repeat(40), "env", Map.of("LD_PRELOAD=/__w/app/app/hook.so", "1")))));
        fault(flow, CODE, "PATH=... as a name in the env of the tests job", f -> job(f, TESTS).put("env", Map.of("PATH=/__w/app/app/bin:/usr/bin:/bin", "x")));
        fault(flow, CODE, "a name with a blank in the env of the workflow", f -> f.doc().put("env", Map.of("LD_PRELOAD x", "y")));
        fault(flow, CODE, "a name that starts with a digit in the env of a service", f -> job(f, TESTS).put("services", Map.of("db", Map.of("image",
                "postgres@sha256:" + "ab".repeat(32), "env", Map.of("1X", "y")))));
        fault(flow, CODE, "the pull request's text in INPUT_SCRIPT of a step", f -> runStep(f).put("env", Map.of("INPUT_SCRIPT", "${{ github.event.pull_request.body }}")));
        keeps(flow, "", CODE, "MAVEN_OPTS written out and JAVA_TOOL_OPTIONS from a matrix written out, and the title in a PR_ variable", f -> {
            job(f, TESTS).put("strategy", Map.of("matrix", Map.of("tz", List.of("UTC", "CET"))));
            runStep(f).put("env", Map.of("MAVEN_OPTS", "-Xmx2g", "JAVA_TOOL_OPTIONS", "-Duser.timezone=${{ matrix.tz }}", "PR_TITLE", "${{ github.event.pull_request.title }}"));
        });
        keeps(flow, "", CODE, "a with of actions/setup-java and actions/setup-python written out and from a matrix written out", f -> {
            job(f, TESTS).put("strategy", Map.of("matrix", Map.of("java", List.of("17", "21"))));
            Json.list(job(f, TESTS).get("steps")).add(1, Map.of("uses", "actions/setup-java" + pinned, "with", Map.of("distribution", "temurin",
                    "java-version", "${{ matrix.java }}", "cache", "maven")));
            Json.list(job(f, TESTS).get("steps")).add(1, Map.of("uses", "actions/setup-python" + pinned, "with", Map.of("python-version", "3.12")));
        });
        fault(flow, PINS, "a local action of the checkout", f -> Json.list(job(f, TESTS).get("steps")).add(1, Map.of("uses", "./.github/actions/prepare")));
        fault(flow, PINS, "an image run as a step", f -> Json.list(job(f, TESTS).get("steps")).add(1, Map.of("uses", "docker://alpine@sha256:" + "ab".repeat(32))));
        keeps(flow, "", CODE, "a node version of actions/setup-node from a matrix written out", f -> {
            job(f, TESTS).put("strategy", Map.of("matrix", Map.of("node", List.of("20", "22"))));
            Json.list(job(f, TESTS).get("steps")).add(1, Map.of("uses", "actions/setup-node" + pinned, "with", Map.of("node-version", "${{ matrix.node }}")));
        });
    }

    // One more service of the tests job, beside those it has.
    private static void service(Flow f, Map<String, Object> service) {
        Map<String, Object> services = new LinkedHashMap<>(Json.map(job(f, TESTS).get("services")));
        String name = "sdlc-db";
        while (services.containsKey(name)) name += "x";
        services.put(name, service);
        job(f, TESTS).put("services", services);
    }

    // A step of actions/github-script put after the checkout of the tests job, its script reading the expression.
    private static void script(Flow f, String expression) {
        Map<String, Object> step = new LinkedHashMap<>();
        step.put("uses", "actions/github-script@" + "a".repeat(40));
        step.put("with", Map.of("script", "core.info(`${{ " + expression + " }}`)"));
        Json.list(job(f, TESTS).get("steps")).add(1, step);
    }

    // The file written in forms that GitHub reads alike, each a copy that must keep each rule the file keeps; the faults and changes of helperPlants
    // are made in each, so that each lands where it is meant to whatever the form of the file.
    private static void variants(Flow flow) {
        Map<String, java.util.function.UnaryOperator<List<String>>> forms = new LinkedHashMap<>();
        forms.put("its trigger written as on: pull_request", raw -> trigger(raw, "on: pull_request"));
        forms.put("its trigger written as on: [pull_request]", raw -> trigger(raw, "on: [pull_request]"));
        forms.put("its trigger written as a list of lines", raw -> trigger(raw, "on:", "  - pull_request"));
        forms.put("its trigger holding lists as deep as their keys", raw -> trigger(raw, "on:", "  pull_request:", "    branches:", "    - main",
                "    paths-ignore:", "    - docs/**"));
        forms.put("a comment after the keys jobs, env and steps, and the key steps in quotes", PrWorkflowTests::commented);
        forms.put("each line twice as deep", PrWorkflowTests::doubled);
        for (Map.Entry<String, java.util.function.UnaryOperator<List<String>>> e : forms.entrySet()) {
            Flow v;
            try {
                v = parse(String.join("\n", e.getValue().apply(new ArrayList<>(flow.raw()))));
            } catch (RuntimeException x) {
                check("pr workflow: the file can be written with " + e.getKey() + " (" + x.getMessage() + ")", false);
                continue;
            }
            boolean trigger = e.getKey().startsWith("its trigger");
            Map<String, Object> a = Json.map(copy(flow.doc())), b = Json.map(copy(v.doc()));
            if (trigger) {
                a.remove("on");
                b.remove("on");
            }
            check("pr workflow: the file with " + e.getKey() + " reads as the same workflow" + (trigger ? " but for its trigger" : "") + " and keeps each "
                    + "rule the file keeps", a.equals(b) && RULES.stream().allMatch(r -> holds(r, v) == holds(r, flow)));
            helperPlants(v, ", in the file with " + e.getKey());
        }
    }

    // The trigger's lines, from on: to the next key of the workflow, written as these lines.
    private static List<String> trigger(List<String> raw, String... lines) {
        int on = 0;
        while (on < raw.size() && !(indent(raw.get(on)) == 0 && raw.get(on).matches("([\"']?)on\\1\\s*:.*"))) on++;
        if (on >= raw.size()) throw new IllegalStateException("no line on:");
        raw.subList(on, blockEnd(raw, on)).clear();
        raw.addAll(on, List.of(lines));
        return raw;
    }

    private static List<String> commented(List<String> raw) {
        int steps = childLine(raw, jobLines(raw, TESTS)[0], "steps");
        raw.set(steps, " ".repeat(indent(raw.get(steps))) + "\"steps\": # the team's steps");
        raw.set(topLine(raw, "jobs"), "jobs: # the team's tests, then the kit's report");
        raw.set(topLine(raw, "env"), "env: # the image");
        return raw;
    }

    // Each line twice as deep: each - of a list item and the text after it at twice its column; the lines of a | or > block moved as deep as their key.
    private static List<String> doubled(List<String> raw) {
        List<String> out = new ArrayList<>();
        int block = -1;
        for (String line : raw) {
            if (block >= 0 && (line.isBlank() || indent(line) > block)) {
                out.add(line.isBlank() ? line : " ".repeat(block) + line);
                continue;
            }
            block = -1;
            StringBuilder b = new StringBuilder();
            int i = indent(line);
            while (i < line.length() && line.charAt(i) == '-' && (i + 1 == line.length() || line.charAt(i + 1) == ' ')) {
                b.append(" ".repeat(2 * i - b.length())).append('-');
                i = indent(line.substring(i + 1)) + i + 1;
            }
            b.append(" ".repeat(Math.max(0, 2 * i - b.length()))).append(line.substring(i));
            Matcher m = BLOCK.matcher(line);
            if (m.matches()) block = m.start("key");
            out.add(b.toString());
        }
        return out;
    }


    // Each change the guide allows, made in a copy of the file, keeps its rule. Each is made from what the file holds, so that a change the guide
    // allows already made in the file (another runs-on, a version comment, the digest of the image) leaves the next one a change too.
    private static void allowed(Flow flow, String in) {
        keeps(flow, in,SHAPE, "another runner for the report job", f -> job(f, REPORT).put("runs-on", runners(f, "sdlc-other")));
        keeps(flow, in,SECRET, "a runner of the report job whose label holds gh_token", f -> job(f, REPORT).put("runs-on", runners(f, "gh_token")));
        keeps(flow, in,IMAGE, "a real digest in SDLC_IMAGE", f -> Json.map(f.doc().get("env")).put("SDLC_IMAGE", "ghcr.io/acme/sdlc@sha256:"
                + (String.valueOf(Json.map(f.doc().get("env")).get("SDLC_IMAGE")).endsWith("ab".repeat(32)) ? "cd" : "ab").repeat(32)));
        keeps(flow, in,SECRET, "the checkout of the report job, its owner and name in capitals", f -> {
            Map<String, Object> s = step(f, REPORT, "actions/checkout@");
            s.put("uses", "Actions/Checkout" + String.valueOf(s.get("uses")).substring("actions/checkout".length()));
        });
        keeps(flow, in,GATED, "a team step with its own condition joined by &&", f -> Json.list(job(f, TESTS).get("steps")).add(2,
                new LinkedHashMap<>(Map.of("if", "${{ github.event.pull_request.draft == false && " + GATE + " }}", "run", "./gradlew compileJava"))));
        keeps(flow, in,GATED, "conditions with }} in a string in quotes, with an index before the wait, and with no braces", f -> tests(f,
                "- if: ${{ !contains(github.event.pull_request.title, '}}') && " + GATE + " }}", "  run: make",
                "- if: ${{ github.event.pull_request.labels[0].name != 'wip' && " + GATE + " }}", "  run: make",
                "- if: github.event.pull_request.draft == false && " + GATE, "  run: make"));
        keeps(flow, in,GATED, "a cache, a restore of a cache and a download of artifacts, with no wait", f -> {
            List<Object> steps = Json.list(job(f, TESTS).get("steps"));
            steps.add(1, new LinkedHashMap<>(Map.of("uses", "Actions/Cache@" + "a".repeat(40), "with", Map.of("path", "~/.m2/repository", "key", "m2"))));
            steps.add(1, new LinkedHashMap<>(Map.of("uses", "actions/cache/restore@" + "a".repeat(40), "with", Map.of("path", "~/.npm", "key", "npm"))));
            steps.add(1, new LinkedHashMap<>(Map.of("uses", "actions/download-artifact@" + "a".repeat(40))));
            steps.add(new LinkedHashMap<>(Map.of("uses", "actions/cache/save@" + "a".repeat(40), "with", Map.of("path", "~/.npm", "key", "npm"))));
        });
        keeps(flow, in,GATED, "a team step that sets up a tool with an action, with the wait", f -> Json.list(job(f, TESTS).get("steps")).add(1,
                new LinkedHashMap<>(Map.of("if", "${{ " + GATE + " }}", "uses", "gradle/actions/setup-gradle@" + "a".repeat(40)))));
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
        for (Rule rule : List.of(BODY, TEXT)) {
            keeps(flow, in, rule, "a concurrency group of the tests job by the branch or the run, as GitHub's guide writes it", f -> replace(f, TESTS,
                    "concurrency:", "  group: ${{ github.workflow }}-${{ github.head_ref || github.run_id }}", "  cancel-in-progress: true"));
            keeps(flow, in, rule, "a concurrency of the workflow by the branch, written as its group", f -> top(f, "concurrency",
                    "concurrency: ${{ github.workflow }}-${{ github.head_ref || github.ref }}"));
            keeps(flow, in, rule, "a step that waits unless the branch is Dependabot's or the text asks to skip", f -> tests(f,
                    "- if: ${{ !startsWith(github.head_ref, 'dependabot/') && !contains(github.event.pull_request.body, '[skip]') && " + GATE + " }}",
                    "  run: make"));
            keeps(flow, in, rule, "a run-name of the workflow with the pull request's title", f -> top(f, "run-name",
                    "run-name: \"Report on ${{ github.event.pull_request.title }}\""));
            keeps(flow, in, rule, "a tests job that skips pull requests from forks, in an if without braces", f -> replace(f, TESTS,
                    "if: github.event.pull_request.head.repo.full_name == github.repository"));
        }
        keeps(flow, in,PINS, "a version comment of the major version only, or of the whole version", f -> f.raw().replaceAll(l -> {
            Matcher m = Pattern.compile("# v(\\d+)(\\.\\d+){0,2}\\b").matcher(l);
            return !USES_LINE.matcher(l).matches() || !m.find() ? l : l.replace(m.group(), m.group(2) == null ? "# v" + m.group(1) + ".0.0" : "# v" + m.group(1));
        }));
    }

    // A fault and a change are judged by the lines run reports, for the whole list: a rule left out of RULES catches nothing.
    // A fault or a change that cannot be made in a copy of this file, or that the file holds already, says so rather than that the rule missed it.
    private static void fault(Flow flow, Rule rule, String what, Consumer<Flow> plant) {
        fault(flow, "", rule, what, plant);
    }

    private static void fault(Flow flow, String in, Rule rule, String what, Consumer<Flow> plant) {
        Outcome o = outcome(flow, plant, rule);
        check(faultLine(what + in, rule, o), o == Outcome.BROKEN);
    }

    static String faultLine(String what, Rule rule, Outcome o) {
        return o == Outcome.BROKEN || o == Outcome.HOLDS ? "pr workflow: " + what + " is caught (" + rule.name() + ")" : notMade(what, "planted", o, rule);
    }

    private static void keeps(Flow flow, String in, Rule rule, String what, Consumer<Flow> change) {
        Result r = keep(flow, in, rule, what, change);
        check(r.line(), r.ok());
    }

    // A change the guide allows is judged only on a file that keeps the rule: on a file that breaks it, the change can take out what breaks it (a
    // condition the change writes anew), and its line would then read as a fault of the check. The rule's own line says what the file breaks.
    static Result keep(Flow flow, String in, Rule rule, String what, Consumer<Flow> change) {
        if (breaks(flow, rule)) {
            return new Result(rule, "pr workflow: " + what + in + " is not checked, as this file breaks the rule already: its own line says where ("
                    + rule.name() + ")", true);
        }
        // A change the file holds already, where the change would write it (the guide's fork skip as the first key of the tests job): the file
        // keeps the rule, as checked above, so it keeps the rule with the change.
        Outcome o = outcome(flow, change, rule);
        return new Result(rule, o == Outcome.SAME ? "pr workflow: " + what + in + " is in this file already, which keeps the rule (" + rule.name() + ")"
                : o == Outcome.BROKEN || o == Outcome.HOLDS ? "pr workflow: " + what + in + " is allowed (" + rule.name() + ")"
                : notMade(what + in, "made", o, rule), o == Outcome.HOLDS || o == Outcome.SAME);
    }

    private static String notMade(String what, String done, Outcome o, Rule rule) {
        return "pr workflow: " + what + (o == Outcome.SAME ? " is in this file already, so this check of the rule did not run"
                : " could not be " + done + " in a copy of this file, so this check of the rule did not run") + "; the rule itself is checked on the file in its "
                + "own line (" + rule.name() + ")";
    }

    enum Outcome { HOLDS, BROKEN, NOT_MADE, SAME }

    // The rule's result on a changed copy of the file; NOT_MADE when the change could not be made, SAME when it changed nothing.
    static Outcome outcome(Flow flow, Consumer<Flow> change, Rule rule) {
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

    // Lines put first into the steps of the tests job, in a copy of the file: below its key steps, found as a key of the job (in quotes or not, a
    // comment after it or not), as deep as the line below that. The copy must read as before but for new steps before the job's own.
    private static void tests(Flow f, String... lines) {
        Map<String, Object> was = Json.map(copy(f.doc()));
        List<String> raw = f.raw();
        below(f, childLine(raw, jobLines(raw, TESTS)[0], "steps"), lines);
        landed(was, f.doc(), List.of("jobs", TESTS, "steps"));
        List<Object> before = Json.list(node(was, List.of("jobs", TESTS, "steps"))), now = Json.list(job(f, TESTS).get("steps"));
        if (!newSteps(before, now)) throw new IllegalStateException("the lines do not read as steps put first into the tests job");
    }

    // Whether the steps now are those before with more put first.
    static boolean newSteps(List<?> before, List<?> now) {
        return now.size() >= before.size() && now.subList(now.size() - before.size(), now.size()).equals(before);
    }

    // The guards of the planting helpers, each on a change that lands where it is meant to and on one that does not.
    private static boolean guards() {
        Map<String, Object> was = Map.of("a", 1, "b", 1), tests = Map.of("runs-on", "x", "steps", List.of());
        Map<String, Object> wasJob = Map.of("jobs", Map.of(TESTS, tests));
        Flow kept = new Flow(Map.of("jobs", Map.of(TESTS, Map.of("strategy", Map.of(), "runs-on", "x", "steps", List.of()))), List.of());
        Flow swallowed = new Flow(Map.of("jobs", Map.of(TESTS, Map.of("strategy", Map.of("runs-on", "x", "steps", List.of())))), List.of());
        if (!newSteps(List.of(1, 2), List.of(0, 1, 2)) || newSteps(List.of(1, 2), List.of(0, 2)) || newSteps(List.of(1, 2), List.of(2))) return false;
        try {
            landed(was, Map.of("a", 2, "b", 1), List.of("a"));
            landedUnder(wasJob, kept, TESTS, "strategy:");
        } catch (IllegalStateException e) {
            return false;
        }
        for (Runnable wrong : List.<Runnable>of(() -> landed(was, Map.of("a", 1, "b", 2), List.of("a")), () -> landedUnder(wasJob, swallowed, TESTS, "strategy:"))) {
            try {
                wrong.run();
                return false;
            } catch (IllegalStateException e) {
                continue;
            }
        }
        return true;
    }

    // A job put first below the key jobs, in a copy of the file; the jobs there stay as they are.
    private static void newJob(Flow f, String... lines) {
        Map<String, Object> was = Json.map(copy(f.doc()));
        below(f, topLine(f.raw(), "jobs"), lines);
        newJobs(was, f);
    }

    // A job put last below the key jobs, after the lines of the last job (after its | blocks), as deep as the jobs.
    private static void lastJob(Flow f, String... lines) {
        Map<String, Object> was = Json.map(copy(f.doc()));
        List<String> raw = f.raw();
        int jobs = topLine(raw, "jobs"), end = blockEnd(raw, jobs), first = jobs + 1;
        while (first < end && (raw.get(first).isBlank() || raw.get(first).strip().startsWith("#"))) first++;
        if (first >= end) throw new IllegalStateException("no job below jobs");
        String indent = " ".repeat(indent(raw.get(first)));
        for (int i = lines.length - 1; i >= 0; i--) raw.add(end, indent + lines[i]);
        reread(f);
        newJobs(was, f);
    }

    private static void newJobs(Map<String, Object> was, Flow f) {
        landed(was, f.doc(), List.of("jobs"));
        Map<String, Object> before = Json.map(was.get("jobs")), now = jobs(f);
        if (now.size() <= before.size() || !before.entrySet().stream().allMatch(e -> java.util.Objects.equals(e.getValue(), now.get(e.getKey())))) {
            throw new IllegalStateException("the lines do not read as one more job");
        }
    }

    // Lines put first below the key env of the workflow, in a copy of the file; its variables stay as they are.
    private static void workflowEnv(Flow f, String... lines) {
        Map<String, Object> was = Json.map(copy(f.doc()));
        below(f, topLine(f.raw(), "env"), lines);
        landed(was, f.doc(), List.of("env"));
        Map<String, Object> now = Json.map(f.doc().get("env"));
        if (!Json.map(was.get("env")).entrySet().stream().allMatch(e -> java.util.Objects.equals(e.getValue(), now.get(e.getKey())))) {
            throw new IllegalStateException("the lines change the variables of the workflow's env");
        }
    }

    // Lines put below the line - name: of a step of the report job, in a copy of the file; nothing outside the report job changes.
    private static void reportStep(Flow f, String name, String... lines) {
        Map<String, Object> was = Json.map(copy(f.doc()));
        List<String> raw = f.raw();
        int[] job = jobLines(raw, REPORT);
        int at = job[0];
        while (at < job[1] && !raw.get(at).strip().matches("-\\s+name\\s*:\\s*" + Pattern.quote(name))) at++;
        if (at >= job[1]) throw new IllegalStateException("no step " + name + " in the report job");
        below(f, at, lines);
        landed(was, f.doc(), List.of("jobs", REPORT));
    }

    // Lines put into a copy of the file right below a key, as deep as its first line below or two deeper than it, and the copy read again. The key is
    // the tests job (TESTS) or the trigger pull_request (keyLine). Each line that is not indented is a key: the copy must hold it below the key, and
    // the rest below the key and the rest of the file must read as before.
    private static void under(Flow f, String key, String... lines) {
        int at = keyLine(f, key);
        Map<String, Object> was = Json.map(copy(f.doc()));
        put(f, at, lines);
        landedUnder(was, f, key, lines);
    }

    // As under, after the keys of these lines that the key already holds are taken out with what is below them, so that no key is there twice.
    private static void replace(Flow f, String key, String... lines) {
        int at = keyLine(f, key);
        Map<String, Object> was = Json.map(copy(f.doc()));
        List<String> raw = f.raw();
        int depth = childIndent(raw, at);
        for (String line : lines) {
            if (line.startsWith(" ")) continue;
            String name = line.substring(0, line.indexOf(':') + 1);
            // A comment may stand at any column (# - develop at the start of the line, below branches:): it ends no block.
            for (int i = at + 1; i < raw.size() && (raw.get(i).isBlank() || raw.get(i).strip().startsWith("#") || indent(raw.get(i)) >= depth); i++) {
                if (indent(raw.get(i)) == depth && raw.get(i).startsWith(name, depth)) {
                    raw.remove(i);
                    // What is below the key, to the next line that does not go on with it; blanks and comments only where the block goes on below
                    // them, so that a comment above the next key stays with it.
                    while (i < raw.size()) {
                        int next = i;
                        while (next < raw.size() && (raw.get(next).isBlank() || raw.get(next).strip().startsWith("#"))) next++;
                        if (next >= raw.size() || !(indent(raw.get(next)) > depth || indent(raw.get(next)) == depth && raw.get(next).strip().startsWith("-"))) break;
                        raw.subList(i, next + 1).clear();
                    }
                    break;
                }
            }
        }
        reread(f);
        put(f, keyLine(f, key), lines);
        landedUnder(was, f, key, lines);
    }

    private static void put(Flow f, int at, String... lines) {
        List<String> raw = f.raw();
        String indent = " ".repeat(childIndent(raw, at));
        for (int i = lines.length - 1; i >= 0; i--) raw.add(at + 1, indent + lines[i]);
        reread(f);
    }

    private static void landedUnder(Map<String, Object> was, Flow f, String key, String... lines) {
        List<String> path = key.equals(TESTS) ? List.of("jobs", TESTS) : List.of("on", "pull_request");
        landed(was, f.doc(), path);
        Map<String, Object> before = Json.map(copy(node(was, path))), now = Json.map(copy(node(f.doc(), path)));
        for (String line : lines) {
            if (line.startsWith(" ")) continue;
            String name = line.substring(0, line.indexOf(':'));
            if (!now.containsKey(name)) throw new IllegalStateException("the copy holds no " + name + " below " + key);
            before.remove(name);
            now.remove(name);
        }
        if (!before.equals(now)) throw new IllegalStateException("the lines change more below " + key + " than their own keys");
    }

    // The two readings of the file hold the same but at this path: a copy of each without it is the same. Else the lines landed elsewhere.
    private static void landed(Map<String, Object> was, Map<String, Object> now, List<String> path) {
        Map<String, Object> a = Json.map(copy(was)), b = Json.map(copy(now));
        for (Map<String, Object> d : List.of(a, b)) if (node(d, path.subList(0, path.size() - 1)) instanceof Map<?, ?> m) m.remove(path.get(path.size() - 1));
        if (!a.equals(b)) throw new IllegalStateException("the lines land outside /" + String.join("/", path));
    }

    private static Object node(Object doc, List<String> path) {
        Object n = doc;
        for (String k : path) n = n instanceof Map<?, ?> m ? m.get(k) : null;
        return n;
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
        // A comment at the start of a line below on: (# push: taken out) belongs to on: if a line of on: follows it.
        while (end < raw.size() && (raw.get(end).isBlank() || raw.get(end).startsWith(" ") || raw.get(end).startsWith("-") || raw.get(end).startsWith("#"))) end++;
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

    // Lines put into a copy of the file below the line at, as deep as the next line that is not blank nor a comment, and the copy read again.
    private static void below(Flow f, int at, String... lines) {
        List<String> raw = f.raw();
        int next = at + 1;
        while (next < raw.size() && (raw.get(next).isBlank() || raw.get(next).strip().startsWith("#"))) next++;
        if (next >= raw.size() || indent(raw.get(next)) < indent(raw.get(at))) throw new IllegalStateException("no line below line " + (at + 1));
        String indent = " ".repeat(indent(raw.get(next)));
        for (int i = lines.length - 1; i >= 0; i--) raw.add(at + 1, indent + lines[i]);
        reread(f);
    }

    // The line of a key of the workflow, at the start of a line, in quotes or not, a comment after it or not.
    private static int topLine(List<String> raw, String key) {
        for (int n = 0; n < raw.size(); n++) if (indent(raw.get(n)) == 0 && isKey(raw.get(n), key)) return n;
        throw new IllegalStateException("no line " + key + ": in the file");
    }

    // The line of a key right below the line at, as deep as the first line below it that is not blank nor a comment.
    private static int childLine(List<String> raw, int at, String key) {
        int end = blockEnd(raw, at), depth = -1;
        for (int n = at + 1; n < end; n++) {
            String s = raw.get(n).strip();
            if (s.isEmpty() || s.startsWith("#")) continue;
            if (depth < 0) depth = indent(raw.get(n));
            if (indent(raw.get(n)) == depth && isKey(s, key)) return n;
        }
        throw new IllegalStateException("no line " + key + ": below line " + (at + 1));
    }

    private static boolean isKey(String line, String key) {
        return line.strip().matches("([\"']?)" + Pattern.quote(key) + "\\1\\s*:\\s*(#.*)?");
    }

    // The line after the lines below this one: the next that is not blank nor a comment and is as deep or less, or the end of the file.
    private static int blockEnd(List<String> raw, int at) {
        int end = at + 1;
        // at is the line of a key, never of a list item: the key's list may be as deep as the key (on: then - pull_request at the start of the line).
        while (end < raw.size() && (raw.get(end).isBlank() || raw.get(end).strip().startsWith("#") || indent(raw.get(end)) > indent(raw.get(at))
                || indent(raw.get(end)) == indent(raw.get(at)) && raw.get(end).stripLeading().startsWith("- "))) end++;
        return end;
    }

    // A key of the workflow set anew in a copy of the file: its lines, if it has them, taken out with the lines below them, and the line put at the
    // end. The copy must read as before but for that key.
    private static void top(Flow f, String key, String line) {
        Map<String, Object> was = Json.map(copy(f.doc()));
        List<String> raw = f.raw();
        for (int n = 0; n < raw.size(); n++) {
            if (indent(raw.get(n)) == 0 && raw.get(n).matches("[\"']?" + Pattern.quote(key) + "[\"']?\\s*:.*")) {
                raw.subList(n, blockEnd(raw, n)).clear();
                break;
            }
        }
        append(f, line);
        landed(was, f.doc(), List.of(key));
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
    // What PLAIN says of a character of the line, as written, that the check's reader reads otherwise than GitHub's, or null. A control character
    // (but the tab): Java's trim drops it, so that a line \u0001--- is dropped as ---, where GitHub keeps it as text. A U+FEFF but at the start of
    // the file, which run takes out. A tab before the first character of the line that is not a blank: YAML never indents with a tab, and the
    // readers differ on one after the indentation, where the check's reader counts it as one more column of the block's depth.
    private static String oddCharacter(String line) {
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c != '\t' && Character.isISOControl(c) || c == '\uFEFF') {
                return " holds " + String.format("U+%04X", (int) c) + ", a control character or a byte order mark inside the file: the check's reader drops "
                        + "it where it ends or starts a line (a line \\u0001--- is dropped as ---), where GitHub keeps it as text. Take it out";
            }
        }
        int first = 0;
        while (first < line.length() && (line.charAt(first) == ' ' || line.charAt(first) == '\t')) first++;
        if (line.substring(0, first).indexOf('\t') >= 0) {
            return " starts with a tab among its blanks: YAML does not indent with a tab, and GitHub's reader and the check's read a tab after the "
                    + "indentation of a | block otherwise (the check's reader cuts one more character off the block's lines, and can cut the $ off a ${{). "
                    + "Write spaces";
        }
        return null;
    }

    static String plainFault(Flow f) {
        int block = -1;
        List<String> raw = f.raw();
        String text = String.join("\n", raw);
        boolean content = false;
        for (int n = 0, offset = 0; n < raw.size(); offset += raw.get(n).length() + 1, n++) {
            String original = raw.get(n), line = original.replace('\t', ' '), at = "line " + (n + 1);
            String odd = oddCharacter(original);
            if (odd != null) return at + odd;
            Matcher br = BREAK.matcher(line);
            if (br.find()) {
                return at + " holds a line break " + String.format("U+%04X", (int) br.group().charAt(0)) + " (a carriage return alone, NEL, LS or PS), where GitHub's "
                        + "YAML reader may end the line and the check's reader does not: end every line with \\n or \\r\\n";
            }
            for (int i = 0; i < line.length(); i++) {
                char c = line.charAt(i);
                if (c != ' ' && (Character.isWhitespace(c) || Character.isSpaceChar(c))) {
                    return at + " holds " + String.format("U+%04X", (int) c) + ", a blank that is not a space or a tab: GitHub's YAML reader reads it as text, "
                            + "where the check's reader takes it as a blank (a line of it in a | block sets how deep the block's lines are cut, and can cut off "
                            + "a ${{ of a later line). Write a space";
                }
            }
            boolean inBlock = block >= 0 && (line.isBlank() || indent(line) > block);
            String marker = line.strip();
            // --- before any key, at the start of a line, starts the document for both readers (yamllint asks for it): only a later one differs.
            if (marker.equals("---") && indent(line) == 0 && !content) continue;
            if (!marker.isEmpty() && !marker.startsWith("#")) content = true;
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
            if (INDENTED_BLOCK.matcher(line).matches()) {
                return at + " opens a | or > block with an indentation indicator (a digit after | or >): GitHub then reads a later line that is less deep "
                        + "than the first as part of the text, where the check's reader cuts off its first characters, and with them an expression. Write the "
                        + "block without the digit (| or |-), each line as deep as the first";
            }
            int from = offset;
            String node = nodeFault(line, col -> inSteps(place(f, text, from + col)));
            if (node != null) return at + node;
            Matcher m = BLOCK.matcher(line);
            if (m.matches() && m.group("key").replaceAll("^[\"']|[\"']$", "").equalsIgnoreCase("if")) {
                return at + " writes an if as a | or > block: GitHub keeps its line break, and a condition in ${{ }} with text after it is read as "
                        + "always true, where the check's reader drops the line break of a > block. Write the condition on the line of if:";
            }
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
            int at = span[0];
            while (at < span[1] && Character.isWhitespace(text.charAt(at))) at++;
            // the place of the first character that is not blank: right after if: a mark would make if:mark, which reads as no key
            Place place = event == null ? null : place(f, text, at);
            if (event != null && !dataPlace(place)) {
                return line(text, span[0]) + " reads " + event + " of the event" + read(place) + ", where an expression may read of the event only "
                        + "github.event." + String.join(", ", new java.util.TreeSet<>(EVENT_READS)) + ", by these names (any of it in an env of a job or a step, an if, "
                        + "a concurrency group or the run-name): give the pull request's text to a step "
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
            if (!dataPlace(place)) {
                return line(text, m.start()) + " names the pull request's text, title or branch (" + m.group().replaceAll("\\s+", " ") + ")" + read(place) + ", not in a value of "
                        + "an env of a job or a step, an if, a concurrency group or the run-name: give it to a step only as NAME: ${{ github.event.pull_request.body }} in the step's env, "
                        + "and reword a comment";
            }
        }
        return null;
    }

    private static String read(Place place) {
        return place == null ? ", where the check's YAML reader reads nothing (a comment, a line it drops, or a value it reads otherwise than GitHub)"
                : ", which the check's YAML reader reads as " + place;
    }

    // A value of an env that sets a variable for the steps of one job: the env of a job or of a step. The workflow's env is not one, as it reaches
    // the report job too, and nor is an env elsewhere (under a with, of a container or a service).
    static boolean envValue(List<String> p) {
        int n = p.size();
        if (n < 2 || !p.get(n - 2).equals("env") || !p.get(n - 1).matches("[A-Za-z_][A-Za-z0-9_]*")) return false;
        return p.get(0).equals("jobs") && (n == 4 || n == 6 && p.get(2).equals("steps") && p.get(3).matches("\\d+"));
    }

    // A value that GitHub only evaluates and writes into no code: an env of a job or a step (envValue), the workflow's run-name, the if of a job or a
    // step, and the group of the workflow's concurrency or a job's (written as group: or as the concurrency's own value). Any of the event may be read
    // there, but for a variable that CODE holds as code (any name but PR_..., see PR_ENV).
    static boolean dataPlace(Place place) {
        if (place == null || place.key()) return false;
        List<String> p = place.path();
        int n = p.size();
        if (envValue(p) || p.equals(List.of("run-name"))) return true;
        if (n >= 3 && p.get(0).equals("jobs") && p.get(n - 1).equals("if") && (n == 3 || n == 5 && p.get(2).equals("steps") && p.get(3).matches("\\d+"))) return true;
        int at = n >= 1 && p.get(0).equals("concurrency") ? 0 : n >= 3 && p.get(0).equals("jobs") && p.get(2).equals("concurrency") ? 2 : -1;
        return at >= 0 && (n == at + 1 || n == at + 2 && p.get(at + 1).equals("group"));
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
        return gatedFault(f) == null;
    }

    // The options of the tests job's container that the kit allows: options of docker create that set no variable and run nothing (not --health-cmd,
    // which docker runs in the container's working directory, the workspace, from the checkout on, before the wait), the long ones
    // that take a value (written --name value or --name=value) and those that take none. A guest list, so that a way to write a variable that
    // docker reads and the check does not (--e""nv, -ie, an expression, a flag in a port) is refused with the rest.
    static final Set<String> OPTION_VALUE = Set.of("cpus", "cpu-shares", "cpuset-cpus", "memory", "memory-reservation", "memory-swap", "shm-size", "user",
            "ulimit", "tmpfs", "add-host", "dns", "hostname", "ipc", "gpus", "device", "cap-add", "cap-drop", "security-opt", "label", "pids-limit",
            "platform", "volume", "mount", "health-interval", "health-timeout", "health-retries", "health-start-period");
    static final Set<String> OPTION_FLAG = Set.of("privileged", "init", "read-only", "no-healthcheck");
    static final Set<String> OPTION_SHORT = Set.of("-u", "-v", "-m", "-h", "-l");
    static final Pattern PORT = Pattern.compile("(\\d{1,3}(\\.\\d{1,3}){3}:)?(\\d{1,5}(-\\d{1,5})?:)?\\d{1,5}(-\\d{1,5})?(/(tcp|udp|sctp))?");
    static final Pattern VOLUME = Pattern.compile("[A-Za-z0-9_./~:@+-]+");

    // What GATED refuses in the tests job's container, with what to write; or null. The runner joins its ports (-p <port>) and its options into
    // the command line of docker create as they are, and its volumes in quotes that a \ can end: so all three written out, the options only of
    // OPTION_*, a port only as numbers, a volume only of letters, digits and . _ / ~ : @ + -. Its env is set in quotes the runner escapes.
    static String containerFault(Object container) {
        String at = "/jobs/" + TESTS + "/container";
        if (container instanceof String s) return s.contains("${{") ? at + " is an expression: write the container out, its image pinned" : null;
        if (!(container instanceof Map<?, ?> c)) return null;
        if (c.get("options") != null) {
            String bad = badOption(String.valueOf(c.get("options")));
            if (bad != null) {
                return at + "/options holds " + bad + ", which the kit does not allow there: write the options out, of --" + String.join(", --",
                        new TreeSet<>(OPTION_VALUE)) + ", --" + String.join(", --", new TreeSet<>(OPTION_FLAG)) + " and " + String.join(", ",
                        new TreeSet<>(OPTION_SHORT)) + " (a value after a blank, in \"...\" if it holds one); set a variable in the container's env, "
                        + "where it is checked";
            }
        }
        for (String key : List.of("ports", "volumes")) {
            if (c.get(key) == null) continue;
            List<?> items = c.get(key) instanceof List<?> l ? l : List.of(c.get(key));
            for (int i = 0; i < items.size(); i++) {
                String item = String.valueOf(items.get(i));
                if (!(key.equals("ports") ? PORT : VOLUME).matcher(item).matches()) {
                    return at + "/" + key + "/" + i + " is " + item + ", which the runner writes into the command line of docker create as it is: write "
                            + (key.equals("ports") ? "a port as numbers (8080, 8080:80, 127.0.0.1:8080:80/tcp)" : "a volume of letters, digits and . _ / ~ : @ + -, as /tmp/cache:/cache");
                }
            }
        }
        return null;
    }

    // The first word of the options that OPTION_* does not allow, or null. The words as the runner's command line splits them: a word in "..."
    // is one word; a quote inside a word, a \ or an expression is refused, so that no word is read here otherwise than docker reads it.
    static String badOption(String options) {
        if (options.contains("${{")) return "an expression";
        if (options.contains("\\")) return "a \\";
        // The runner's .NET splits the command line at a blank or a tab only: a line break (of a | block) would be inside a word for docker.
        for (char c : options.toCharArray()) if (Character.isWhitespace(c) && c != ' ' && c != '\t') return "a line break or another blank";
        List<String> words = new ArrayList<>();
        List<Boolean> quoted = new ArrayList<>();
        int i = 0, n = options.length();
        while (i < n) {
            if (Character.isWhitespace(options.charAt(i))) {
                i++;
            } else if (options.charAt(i) == '"') {
                int end = options.indexOf('"', i + 1);
                if (end < 0 || end + 1 < n && !Character.isWhitespace(options.charAt(end + 1))) return "a quote inside a word";
                words.add(options.substring(i + 1, end));
                quoted.add(true);
                i = end + 1;
            } else {
                int end = i;
                while (end < n && !Character.isWhitespace(options.charAt(end))) end++;
                String word = options.substring(i, end);
                if (word.contains("\"")) return word + ", a quote inside a word,";
                words.add(word);
                quoted.add(false);
                i = end;
            }
        }
        for (int w = 0; w < words.size(); w++) {
            String word = words.get(w);
            boolean value;
            if (quoted.get(w)) {
                return word.isEmpty() ? "\"\"" : "\"" + word + "\"";
            } else if (word.startsWith("--")) {
                String name = word.substring(2).split("=", 2)[0];
                if (OPTION_FLAG.contains(name)) continue;
                if (!OPTION_VALUE.contains(name)) return word;
                value = !word.contains("=");
            } else if (OPTION_SHORT.contains(word)) {
                value = true;
            } else {
                return word;
            }
            if (value) {
                if (w + 1 >= words.size()) return word + " with no value";
                w++;
            }
        }
        return null;
    }

    // The first step of the tests job that GATED refuses, with what to write; or null.
    static String gatedFault(Flow f) {
        List<Map<String, Object>> steps = steps(f, TESTS);
        if (steps.isEmpty()) return "/jobs/" + TESTS + " has no steps";
        Map<String, Object> job = job(f, TESTS);
        Map<String, Object> envs = new TreeMap<>();
        envs.put("/jobs/" + TESTS + "/env", job.get("env"));
        if (job.get("container") instanceof Map<?, ?> c) envs.put("/jobs/" + TESTS + "/container/env", c.get("env"));
        for (int i = 0; i < steps.size(); i++) if (fetchesOnly(steps.get(i).get("uses"))) envs.put("/jobs/" + TESTS + "/steps/" + i + "/env", steps.get(i).get("env"));
        // The container's options and ports can set a variable too (--env PATH=..., -e LD_PRELOAD=..., a port 8080 --env PATH=...).
        String container = containerFault(job.get("container"));
        if (container != null) return container;
        for (Map.Entry<String, Object> e : envs.entrySet()) {
            if (!(e.getValue() instanceof Map<?, ?> env)) continue;
            for (Object name : env.keySet()) {
                if (RUN_ENV.matcher(String.valueOf(name)).matches()) {
                    return e.getKey() + " sets " + name + ", which a checkout, a cache or a download runs with before the wait: set it in the env of the "
                            + "steps that wait";
                }
            }
        }
        for (int i = 0; i < steps.size(); i++) {
            Map<String, Object> s = steps.get(i);
            // Every step but a checkout, a cache or a download of artifacts, which run no code of the pull request and set no variable: an action
            // can run the pull request's code (cypress-io/github-action runs its build) or set SDLC_IMAGE for the later steps through $GITHUB_ENV.
            if (fetchesOnly(s.get("uses")) || waits(s.get("if"))) continue;
            String which = s.get("name") != null ? "named " + s.get("name") : s.get("uses") != null ? "of " + s.get("uses") : "that runs a command";
            return "/jobs/" + TESTS + "/steps/" + i + ", the step " + which + ", " + (s.get("if") == null
                    ? "has no if: give it the kit's own, if: ${{ " + GATE + " }}, setting up a tool too"
                    : "has an if that does not wait: join the wait to it with && inside one ${{ }}, with nothing outside the braces");
        }
        return null;
    }

    // actions/checkout, actions/cache (also cache/restore and cache/save) or actions/download-artifact, in any letter case.
    static boolean fetchesOnly(Object uses) {
        if (uses == null) return false;
        String name = String.valueOf(uses).replaceAll("@.*", "").toLowerCase(Locale.ROOT);
        return name.equals("actions/checkout") || name.equals("actions/download-artifact") || name.matches("actions/cache(/restore|/save)?");
    }

    // The condition holds the wait for SDLC_IMAGE as one of the parts it joins with &&, and joins nothing with || at its top.
    static boolean waits(Object condition) {
        if (condition == null) return false;
        String c = String.valueOf(condition);
        // GitHub reads a condition with text outside its ${{ }} as format(...) of the parts, a string that is never empty, so true whatever the
        // wait says (actionlint: if-cond): ${{ a }} && <wait> runs always, and so does " ${{ <wait> }}" or a | block with its line break. So all
        // of it inside one ${{ }}, with not a blank around it, or none of it.
        if (c.contains("${{")) {
            if (!c.startsWith("${{") || closesAt(c) != c.length() - 1) return false;
            c = c.substring(3, c.length() - 2);
        }
        List<String> parts = new ArrayList<>();
        int depth = 0, start = 0;
        char quote = 0;
        for (int i = 0; i < c.length(); i++) {
            char ch = c.charAt(i);
            if (quote != 0) {
                if (ch == quote) quote = 0;
            } else if (ch == '\'' || ch == '"') {
                quote = ch;
            } else if (ch == '(' || ch == '[') {
                depth++;
            } else if (ch == ')' || ch == ']') {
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
        return parts.stream().anyMatch(p -> compact(p).equals(GATE));
    }

    // An expression without its blanks, but those in a string in single quotes: '0000000000000000 ' is not the zeros.
    static String compact(String expression) {
        StringBuilder b = new StringBuilder();
        boolean inString = false;
        for (char ch : expression.toCharArray()) {
            if (ch == '\'') inString = !inString;
            if (inString || !Character.isWhitespace(ch)) b.append(ch);
        }
        return b.toString();
    }

    // Where GitHub's reader ends the ${{ that a text starts with: the last } of the first }} outside a string in single quotes; or -1.
    static int closesAt(String c) {
        boolean inString = false;
        for (int i = 3; i < c.length(); i++) {
            if (c.charAt(i) == '\'') inString = !inString;
            else if (!inString && c.charAt(i) == '}' && c.charAt(i - 1) == '}') return i;
        }
        return -1;
    }

    // The first job, step, action or image that PINS refuses, with what to write instead; or null.
    static String pinsFault(Flow f) {
        List<String> all = new ArrayList<>();
        for (Map.Entry<String, Object> j : jobs(f).entrySet()) {
            String at = "/jobs/" + j.getKey();
            if (!(j.getValue() instanceof Map<?, ?> job)) return at + " is not a map of keys";
            Object steps = job.get("steps");
            if (steps != null && !(steps instanceof List<?> l && l.stream().allMatch(s -> s instanceof Map<?, ?>))) return at + "/steps is not a list of steps, each a map of keys";
            Object reusable = Json.map(j.getValue()).get("uses");
            if (reusable != null) all.add(String.valueOf(reusable));
            Object container = job.get("container"), services = job.get("services");
            if (container != null) {
                String image = imageFault(container instanceof Map<?, ?> c ? c.get("image") : container, at + "/container" + (container instanceof Map<?, ?> ? "/image" : ""));
                if (image != null) return image;
            }
            if (services != null) {
                if (!(services instanceof Map<?, ?> m)) return at + "/services is not a map of services";
                for (Map.Entry<?, ?> sv : m.entrySet()) {
                    String image = imageFault(sv.getValue() instanceof Map<?, ?> v ? v.get("image") : sv.getValue(),
                            at + "/services/" + sv.getKey() + (sv.getValue() instanceof Map<?, ?> ? "/image" : ""));
                    if (image != null) return image;
                }
            }
            for (Map<String, Object> s : steps(f, j.getKey())) if (s.containsKey("uses")) all.add(String.valueOf(s.get("uses")));
        }
        if (all.isEmpty()) return "no job uses an action";
        for (String u : all) {
            if (u.startsWith("./")) {
                return "the action " + u + " is a local action: it runs the pull request's own files and has no commit to pin. Write its steps into the job "
                        + "as run steps that wait for SDLC_IMAGE";
            }
            if (u.startsWith("docker://")) return "the action " + u + " runs an image as a step: write it as a run step that waits for SDLC_IMAGE and runs docker";
            if (!PINNED.matcher(u).matches()) return "the action " + u + " is not pinned by a full commit id: write owner/name@<40 hex of the commit> # v<its version>";
        }
        for (int n = 0; n < f.raw().size(); n++) {
            String l = f.raw().get(n);
            if (USES_LINE.matcher(l).matches() && !VERSION.matcher(l).matches()) return "line " + (n + 1) + " names an action with no version in a comment after it, as # v6.3.0";
        }
        return null;
    }

    // What is wrong with the image of a container or a service, or null when it is pinned by a sha256 digest.
    private static String imageFault(Object image, String at) {
        if (image != null && DIGEST.matcher(String.valueOf(image)).matches()) return null;
        String name = image == null ? "" : String.valueOf(image).replaceAll("[@:][^/]*$", "");
        return at + (image == null ? " names no image" : " is " + image + ", not pinned by a digest") + ": write it as " + (name.isEmpty() ? "name" : name)
                + "@sha256:<64 hex> (docker pull the image you mean, then docker inspect --format='{{index .RepoDigests 0}}' it prints that form)";
    }

    private static boolean bodyThroughEnv(Flow f) {
        for (Str s : strings(f.doc())) {
            List<String> path = s.path();
            if (dataPlace(new Place(path, false))) continue;
            if (PR_TEXT.matcher(s.value()).find()) return false;
            for (String e : expressions(path, s.value())) if (eventRead(e) != null) return false;
        }
        return true;
    }

    // Where GitHub writes the text of an expression into code or a command line before it runs, it reads there only what SAFE allows: a run or a
    // shell holds no expression at all; each with of an action that is not one of DATA_ACTIONS, the with of a job (a workflow it calls), and the
    // options of a container or a service hold only expressions of SAFE. An allow-list, so that a name it does not know is refused. The first fault, or null.
    static String codeFault(Flow f) {
        String name = envName(f.doc(), "");
        if (name != null) return name;
        for (Str s : strings(f.doc())) {
            List<String> p = s.path();
            String last = p.get(p.size() - 1), at = "/" + String.join("/", p);
            if ((last.equals("run") || last.equals("shell")) && s.value().contains("${{")) {
                return at + " holds an expression, which GitHub writes into the script before the script runs: give the value to the step as "
                        + "PR_NAME: ${{ ... }} in its env, and read it as \"$PR_NAME\"";
            }
            if (p.size() < 3 || !p.get(0).equals("jobs") || !(jobs(f).get(p.get(1)) instanceof Map<?, ?> m)) continue;
            Map<String, Object> job = Json.map(m);
            if (!code(job, p.subList(2, p.size()))) continue;
            boolean matrix = strings(job.getOrDefault("strategy", "")).stream().noneMatch(x -> x.value().contains("${{"));
            boolean env = p.size() >= 2 && p.get(p.size() - 2).equals("env");
            for (String e : expressions(p, s.value())) {
                // github.token in an env of any name: no text of the pull request, and the name a tool reads it from is the tool's (GH_TOKEN).
                String read = unsafeRead(env ? TOKEN.matcher(e).replaceAll("''") : e, matrix);
                if (read != null && env) {
                    return at + " reads " + read + " into " + last + ", a variable that a tool may read as code: give it a name that starts with PR_ (PR_"
                            + last.toUpperCase(Locale.ROOT).replaceFirst("^PR_?", "") + "), the names that may hold what this rule does not list, and "
                            + "read it as \"$PR_...\" (process.env.PR_... in actions/github-script)";
                }
                if (read != null) {
                    return at + " reads " + read + ", where GitHub writes the expression into code or a command line (an input of an action that may run it, "
                            + "a workflow it calls, options of docker), where an expression may read only the names this rule lists. Give anything else to the step as "
                            + "PR_NAME: ${{ ... }} in its env and read the variable (process.env.PR_NAME in actions/github-script)";
                }
            }
        }
        return null;
    }

    // The first name in an env that is not the name of a variable, with what to write; or null. The runner sets NAME=value as it is, so that
    // BASH_ENV=x: ${{ ... }} sets BASH_ENV, and PR_X=y: ${{ ... }} would set PR_X to y=... while the check of PR_ENV saw the whole.
    static String envName(Object node, String at) {
        if (node instanceof Map<?, ?> m) {
            for (Map.Entry<?, ?> e : m.entrySet()) {
                String key = String.valueOf(e.getKey()), path = at + "/" + key;
                if (key.equals("env") && e.getValue() instanceof Map<?, ?> env) {
                    for (Object name : env.keySet()) {
                        if (!ENV_NAME.matcher(String.valueOf(name)).matches()) {
                            return path + " sets " + name + ", which is not the name of a variable: write a name of letters, digits and _ that does not "
                                    + "start with a digit (the runner sets what is before an = in it)";
                        }
                    }
                }
                String inner = envName(e.getValue(), path);
                if (inner != null) return inner;
            }
        } else if (node instanceof List<?> l) {
            for (int i = 0; i < l.size(); i++) {
                String inner = envName(l.get(i), at + "/" + i);
                if (inner != null) return inner;
            }
        }
        return null;
    }

    // Whether a place in a job, by its path below the job, is one where GitHub writes an expression into code or a command line. A variable of an
    // env but PR_... (PR_ENV), which a tool may read as code. All of a container or a service but its env, which the line before judges: the runner
    // joins its options, ports, volumes, command and entrypoint into the text of docker create, ports, options and command without quotes. The working-directory of a step, or the default of the job's steps: in a job with a container the runner writes it
    // into docker exec as --workdir without quotes.
    static boolean code(Map<String, Object> job, List<String> p) {
        String first = p.get(0);
        int n = p.size();
        if (n >= 2 && p.get(n - 2).equals("env")) return !PR_ENV.matcher(p.get(n - 1)).matches();
        if (first.equals("with")) return true;
        if (first.equals("container")) return true;
        if (first.equals("services")) return p.size() >= 2;
        if (first.equals("defaults")) return p.get(p.size() - 1).equals("working-directory");
        if (first.equals("steps") && p.size() == 3 && p.get(2).equals("working-directory")) return true;
        if (!first.equals("steps") || p.size() < 3 || !p.get(2).equals("with")) return false;
        int at = p.get(1).matches("\\d{1,9}") ? Integer.parseInt(p.get(1)) : -1;
        Object step = job.get("steps") instanceof List<?> l && at >= 0 && at < l.size() ? l.get(at) : null;
        Object uses = step instanceof Map<?, ?> m ? m.get("uses") : null;
        return DATA_ACTIONS.stream().noneMatch(a -> isAction(uses, a + "@"));
    }

    // The first name an expression reads that SAFE does not hold, or null. Each name is read whole, with the blanks around its dots taken out and in
    // small letters, the strings taken out first: a function and true, false and null are no names; an index or a * is never safe, nor matrix.* where
    // the job's matrix holds an expression (matrix false).
    static String unsafeRead(String expression, boolean matrix) {
        String e = LITERAL.matcher(SERVICE_PORT.matcher(expression).replaceAll("''")).replaceAll("''");
        int n = e.length();
        for (int i = 0; i < n;) {
            char c = e.charAt(i);
            if (Character.isDigit(c)) {
                while (i < n && (Character.isLetterOrDigit(e.charAt(i)) || e.charAt(i) == '.')) i++;
                continue;
            }
            if (!Character.isLetter(c) && c != '_') {
                i++;
                continue;
            }
            int j = nameEnd(e, i);
            StringBuilder name = new StringBuilder(e.substring(i, j));
            boolean index = false;
            while (true) {
                int k = blanks(e, j);
                if (k < n && e.charAt(k) == '[') index = true;
                if (k >= n || e.charAt(k) != '.') break;
                int from = blanks(e, k + 1), to = from < n && e.charAt(from) == '*' ? from + 1 : nameEnd(e, from);
                if (to == from) break;
                name.append('.').append(e, from, to);
                j = to;
            }
            i = j;
            String read = name.toString().toLowerCase(java.util.Locale.ROOT);
            int k = blanks(e, j);
            if (!index && (read.indexOf('.') < 0 && k < n && e.charAt(k) == '(' || Set.of("true", "false", "null").contains(read))) continue;
            if (index || !SAFE.matcher(read).matches() || read.startsWith("matrix.") && !matrix) return read + (index ? "[...]" : "");
        }
        return null;
    }

    private static int nameEnd(String e, int i) {
        while (i < e.length() && (Character.isLetterOrDigit(e.charAt(i)) || e.charAt(i) == '_' || e.charAt(i) == '-')) i++;
        return i;
    }

    private static int blanks(String e, int i) {
        while (i < e.length() && Character.isWhitespace(e.charAt(i))) i++;
        return i;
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
