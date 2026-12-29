package sdlc;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import sdlc.cli.Analyse;
import sdlc.cli.Audit;
import sdlc.cli.GitHooks;
import sdlc.cli.HookFormat;
import sdlc.cli.Hooks;
import sdlc.cli.Options;
import sdlc.cli.Repos;
import sdlc.cli.Setup;
import sdlc.cli.Status;
import sdlc.cli.Upgrade;
import sdlc.core.Config;
import sdlc.core.Console;
import sdlc.core.Ctx;
import sdlc.core.UsageException;
import sdlc.core.Work;
import sdlc.guard.Decision;
import sdlc.integrations.Confluence;
import sdlc.integrations.Jira;
import sdlc.selftest.SelfTest;
import sdlc.util.Http;
import sdlc.util.SafeOut;
import sdlc.workflow.Approvals;
import sdlc.workflow.Catalog;
import sdlc.workflow.CatalogScan;
import sdlc.workflow.Lanes;
import sdlc.workflow.Checks;
import sdlc.workflow.CoChange;
import sdlc.workflow.Ci;
import sdlc.workflow.Gates;
import sdlc.workflow.IssueTracker;
import sdlc.workflow.Loops;
import sdlc.workflow.MindMap;
import sdlc.workflow.Mistakes;
import sdlc.workflow.TestLocks;
import sdlc.workflow.Trace;
import sdlc.workflow.Verify;
import sdlc.workflow.Workflow;

public final class Main {
    private static final String USAGE = """
            usage: java .agent/Sdlc.java <command>      (fast: sh .agent/bin/sdlc | .agent\\bin\\sdlc.cmd)

            Check one change locally
            check [--base REF] [--runs N] [--timeout S] [--no-run] [--no-lines]   the change in front of you, nothing to configure: its tests before and after it
              --linked                          with --isolate, try up to four declaration and call pairs together
              --isolate                         locally undo individual Java or JS edits and report which changed tests notice
            check --since 30d [--max N]          replay the check over recent commits
            check --stop-hook                    report blocking findings once to an agent at Stop
            bugs [COMMIT...] [--max N] [--minutes N] [--build CMD]   put past bugs of this project back, one at a time in a copy: do today's tests notice?

            See what agents did in the commits
            audit [RANGE]                        the records of agent commits, as facts: what needs a look, each commit, an auditor's questions
              (default: this branch against the main branch; a release: v1.0..v1.1)
              --html FILE                       also write one page of it, which needs nothing from the internet
              --json                            the same for programs
              --no-host                         do not ask the git host (gh) who approved and which checks passed

            Turn a corrected mistake into a check
            lesson learn [<fix commit>] --find CODE  prove that a check finds a mistake before its fix and not after; without a commit: your open edits, else the last commit
              --without CODE                    the code that makes it right where it is there too
              --files GLOBS --except GLOBS      where it counts | files where that code is right, such as the one helper that does it well
              --say TEXT --many                 keep it, with what to do instead | keep it though many places match
            lesson list                          the proven lessons, and where each mistake still is

            Look for sisters of a mistake
            where-else [<fix commit>]            after a fix: the other functions that do a similar job; without a commit: your open edits, else the last commit

            Verify an agreed plan
            mandate draft <ID>                   finish a drafted mandate (version, id, locked tests' blob ids) and check it; never approves
            mandate check|show <ID>              what one change may do (docs/mandates/<ID>.json): is it valid | print it as a card
            mandate list                         every mandate in docs/mandates, valid or not
            check --mandate <ID> [--require-approval] [--require-evidence]   check scope and obligations
              --standalone                      trusted local check only, root Java main and Node assert files
              --acceptance DIR                  run separate reviewer tests on the candidate (also with --mandate)
              --strict-review                   require a detected fault per requirement and cover every reviewer file
              --review-plan FILE                map requirements to reviewer tests (requires --acceptance)
              --parallel                        overlap independent Maven or Jest runs, also standalone with --isolate

            Set up the team workflow
            setup                                one-time per clone: git hooks, ignores, MCP config, self test
            doctor | config check                check tools and connections | validate sdlc.yml
            selftest [--quick] [--kit-texts]     built-in tests (--quick: the fast ones; --kit-texts: only for the kit's own runs)
            config apply                         write agent models into .github/agents, regenerate .vscode/mcp.json
            upgrade --from <kit> [--version V] [--check]   pin this repo's kit to a version (a human runs it)
            analyse                              collect repository facts for /analyse

            Deliver and review a story
            status                               branch, story, task, scope, loops, PR gate
            docs find|pull <KEY>                 one pager, HLD, test design, LLDs (this and other teams) in Confluence
            docs publish <KEY> test-design|lld|solution --file <draft.md>
            approval line|check <KEY> test-design|lld|solution
            mindmap --file <test-design.md> [--out mindmap.png]
            tasks create|list <STORY>            Jira sub-tasks from the approved LLD's work breakdown
              --create-anyway                   create again after a create that got no answer, once a person checked Jira
            task start <TASK> | task finish      scope edits to the task, move Jira
            verify | trace [<STORY>] | check-pr [--title "..."] [--story KEY]
            review record <TASK|STORY> --file <report> | qa record [<STORY>] --file <report>
            ci status|failures|wait [--pr N]     read the PR's Jenkins and SonarQube results
            sync [<STORY>]                       move Jira tickets to match the work
            retro [<STORY>] [--comment]          mistakes found and fixed, loops, hook refusals, questions nobody could answer

            Report on pull requests and merges in CI
            check --pr-report [--mandate <ID>] [--reports DIR] [--out FILE]   in CI: an advisory report on a pull request; runs nothing of it
                  [--pull FILE --reviews FILE [--events FILE] [--commits FILE]]   the host's files: whether a review approved the mandate
            check --landed [--records DIR] [--since COMMIT] [--max N] [--out FILE]   in CI: each commit that landed on the base branch, against the records of verdicts

            Work with Jira and Confluence
            jira get <KEY> [--comments N] | jira search "<JQL>" [--max N] | jira comment <KEY> --file F | --text T
            jira transitions <KEY> | jira transition <KEY> "<Status>" | jira link <KEY> <URL> [--title T]
            confluence get <PAGE_ID> [--storage]  (--storage: raw page markup)

            Plan local reviewer evidence
            cases money MAX_CENTS RATE            half-up examples with an exact decimal rate
            cases arrays java|js TARGET ARGS EXPECTED ...   print input-preserving array tests for your examples
            cases rank FIELD:ORDER...             produce competing priorities and boundaries
            review help                          inspect local planning commands

            Coordinate repositories and acceptance tests
            repos sync                           local read-only copies of related repositories
            catalog check|sync|graph            this repo's catalog-info.yaml | copy related repos' catalogs | page for agents
            catalog scan [--write]               dependencies found in this repo's code (HTTP calls, topics, queues, config)
            catalog cochange <EPIC>... [--min 2] components that changed together per epic (gh); hidden coupling
            catalog import-traces --file <json>  service calls seen by tracing (Jaeger dependencies or [{from,to,calls}])
            stories create <EPIC>                one Jira story per component of the approved solution design
              --create-anyway                   create again after a create that got no answer, once a person checked Jira
            feature status <EPIC>                solution approval, stories, LLDs and slices of a cross-component feature
            classify <KEY>                       lowest delivery lane the facts allow (lanes.enabled)
            tests lock <STORY> [--paths g1,g2]   QE: lock acceptance tests (drafts/acceptance and/or paths) | tests status [<STORY>]
            holdout status [<STORY>] [--build N] results of QE's hold-out scenarios (ids, titles, pass/fail only)
            eval collect <EPIC>...               scoping eval: case input + ground truth from commits per Jira key (gh)
            eval score [--runs r1,r2]            score agent answers in .sdlc/eval/inbox/<run>/ against the truth
            """;

    private Main() {}

    public static void main(String[] args) {
        if (args.length == 0 || args[0].equals("help") || args[0].equals("--help")) {
            System.out.println(USAGE);
            System.exit(args.length == 0 ? 3 : 0);
        }
        Integer fresh = rerunIfStale(args);
        if (fresh != null) System.exit(fresh);
        if (guard(args)) refuseWhenSlow(args);
        boolean input = args[0].equals("hook") || args[0].equals("git-hook") && args.length > 1 && args[1].equals("pre-push");
        System.exit(run(args, input ? readStdin() : "", home()));
    }

    private static boolean guard(String[] args) {
        return args[0].equals("hook") && args.length > 1 && args[1].equals("pre-tool-use");
    }

    // What main does before it exits: the settings of the repository at home, the command, and one line for what went wrong.
    public static int run(String[] args, String stdin, Path home) {
        try {
            if (sdlc.check.ReviewPlanning.handles(args)) {
                return sdlc.check.ReviewPlanning.run(args, home, System.out);
            }
            if (prReport(args)) Ctx.initWithoutSettings(home);
            else Ctx.init(home);
            return dispatch(args, stdin);
        } catch (UsageException e) {
            if (guard(args)) return Hooks.emit(Decision.deny(SafeOut.clean("the guard could not decide (" + e.getMessage() + ").")), hookFormat(args));
            System.err.println(SafeOut.clean(e.getMessage()));
            return UsageException.EXIT;
        } catch (Http.ApiException e) {
            System.err.println(SafeOut.clean("Remote call failed: " + e.getMessage()));
            return 4;
        } catch (Throwable e) { // also StackOverflowError and OutOfMemoryError: the guard fails closed
            String what = e instanceof Config.Invalid ? e.getMessage() : e.toString();
            if (guard(args)) return Hooks.emit(Decision.deny(SafeOut.clean("the guard failed (" + what + "). " + advice(e))), hookFormat(args));
            if (args[0].equals("hook") || args[0].equals("git-hook")) {
                System.err.println(SafeOut.clean("[sdlc] hook error (ignored): " + what + (e instanceof LinkageError ? ". " + advice(e) : "")));
                return args[0].equals("git-hook") ? 1 : 0;
            }
            System.err.println(SafeOut.clean("error: " + what));
            return UsageException.EXIT;
        }
    }

    // What a human does when the guard fails: a rules file that is not valid is fixed, at the line named; a class
    // that cannot be loaded is made again by setup; anything else is a fault of the kit.
    public static String advice(Throwable e) {
        if (!(e instanceof Config.Invalid i)) return "Ask a human to run: java .agent/Sdlc.java " + (e instanceof LinkageError ? "setup" : "selftest");
        return "Ask a human to fix " + i.file + (i.line > 0 ? " at line " + i.line : "");
    }

    // sdlc check --pr-report and --landed read their settings at the tip of the base branch only, never the checkout's.
    private static boolean prReport(String[] args) {
        List<String> words = Arrays.asList(args);
        return args[0].equals("check") && (words.contains("--pr-report") || words.contains("--landed"));
    }

    private static HookFormat hookFormat(String[] args) {
        return HookFormat.of(Checks.options(args, 1).get("for"));
    }

    // The hosts give a hook 30 s and let the call through when it runs out.
    private static final int GUARD_SECONDS = 20;

    private static void refuseWhenSlow(String[] args) {
        Thread t = new Thread(() -> {
            try {
                Thread.sleep(GUARD_SECONDS * 1000L);
            } catch (InterruptedException e) {
                return;
            }
            Hooks.emit(Decision.deny("the guard could not decide within " + GUARD_SECONDS + " s. Run the command in smaller, plainer steps."), hookFormat(args));
            Runtime.getRuntime().halt(2);
        });
        t.setDaemon(true);
        t.start();
    }

    // The folder .build: its classes, or the jar of them that the hooks start from (QuickStart). As bin/sdlc starts them, the class path names it,
    // links and all; a Java agent adds itself after that. Not where a class says it is from: one out of the archive beside the jar names the jar
    // that stood there when the archive was made, in a copy of a repository the original. Sdlc.java has a loader of its own, without an archive.
    private static Path build() throws java.net.URISyntaxException {
        Path from = Main.class.getClassLoader() == ClassLoader.getSystemClassLoader()
                ? Path.of(System.getProperty("java.class.path").split(java.io.File.pathSeparator)[0]).toAbsolutePath().normalize()
                : Path.of(Main.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        return from.endsWith(".build/kit.jar") ? from.getParent() : from;
    }

    private static Path home() {
        try {
            Path agent = build().getParent();
            if (agent != null && agent.getParent() != null && String.valueOf(agent.getFileName()).equals(".agent")) return agent.getParent();
        } catch (Exception e) {
        }
        return Path.of("").toAbsolutePath();
    }

    private static String readStdin() {
        try {
            return new String(System.in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            return "";
        }
    }

    static int dispatch(String[] a, String stdin) throws Exception {
        String c0 = a[0];
        String c1 = a.length > 1 ? a[1] : "";
        Map<String, String> opt = Options.parse(a);
        sdlc.core.AgentRun.check(a);
        return switch (c0) {
            case "check" -> {
                int result = sdlc.check.Check.run(opt);
                sdlc.lesson.Reminder.check(opt);
                yield result;
            }
            case "lesson" -> sdlc.lesson.LessonCli.run(a, opt);
            case "bugs" -> sdlc.check.OldBugs.run(positional(a, 1), opt, "java .agent/Sdlc.java");
            case "mandate" -> sdlc.mandate.MandateCli.run(a, opt);
            case "git-hook" -> GitHooks.run(c1, Arrays.copyOfRange(a, 2, a.length), stdin);
            case "audit" -> Audit.run(a, opt);
            case "setup" -> a.length == 1 ? Setup.setup(Main::selfTest) : refuse("setup");
            case "upgrade" -> Upgrade.run(opt.getOrDefault("from", ""), opt.getOrDefault("version", ""), opt.containsKey("check"));
            case "selftest" -> SelfTest.run(opt.containsKey("quick"), opt.containsKey("kit-texts"));
            case "config" -> c1.equals("apply") ? Setup.configApply() : Setup.configCheck();
            case "status" -> Status.run();
            case "where-else" -> sdlc.sister.WhereElse.run(a);
            case "analyse", "analyze" -> Analyse.facts();
            case "verify" -> Verify.run();
            case "trace" -> Trace.run(pos(a, 1));
            case "mindmap" -> MindMap.cli(file(opt), Path.of(opt.getOrDefault("out", file(opt).resolveSibling("mindmap.png").toString())));
            case "repos" -> c1.equals("sync") ? Repos.sync() : refuse("repos sync");
            case "review" -> c1.equals("record") ? told(Loops.recordReview(need(a, 2, "TASK or STORY"), file(opt)), "") : refuse("review record <TASK|STORY> --file <report> | review help");
            case "qa" -> c1.equals("record") ? told(Loops.recordQa(pos(a, 2), file(opt)), pos(a, 2)) : refuse("qa record [<STORY>] --file <report>");
            case "tests" -> c1.equals("lock") ? TestLocks.lock(need(a, 2, "STORY"), opt.getOrDefault("paths", "")) : TestLocks.status(pos(a, 2));
            default -> workflow(a, c1, stdin, opt);
        };
    }

    // After a recorded round: Jira says when the work now waits for a person, or goes on.
    private static int told(int code, String story) {
        if (code == 0) sdlc.workflow.Stops.afterRound(new Jira(Ctx.cfg), story.isBlank() ? sdlc.core.Work.currentStory() : story);
        return code;
    }

    private static int workflow(String[] a, String c1, String stdin, Map<String, String> opt) throws IOException, InterruptedException {
        Jira issues = new Jira(Ctx.cfg);
        Workflow w = new Workflow(a[0].equals("hook") ? issues.inHook() : issues, new Confluence(Ctx.cfg), Console.TERMINAL);
        return switch (a[0]) {
            case "hook" -> Hooks.run(c1, stdin, HookFormat.of(opt.get("for")), w.sync);
            case "doctor" -> Setup.doctor(w.issues, w.wiki);
            case "check-pr" -> Checks.printPolicy(Checks.prPolicy(w, opt.get("title"), opt.getOrDefault("story", "")));
            case "docs" -> switch (c1) {
                case "find" -> w.docs.printFind(need(a, 2, "KEY"));
                case "pull" -> w.docs.pull(need(a, 2, "KEY"));
                case "publish" -> w.docs.publish(need(a, 2, "KEY"), Approvals.fromCli(need(a, 3, "test-design|lld|solution")), file(opt));
                default -> usage();
            };
            case "approval" -> w.approvals.cli(c1, need(a, 2, "KEY"), Approvals.fromCli(need(a, 3, "test-design|lld|solution")));
            case "tasks" -> c1.equals("create") ? w.tasks.create(need(a, 2, "STORY"), opt.containsKey("create-anyway")) : w.tasks.list(pos(a, 2));
            case "task" -> switch (c1) {
                case "start" -> w.tasks.start(need(a, 2, "TASK"));
                case "finish" -> w.tasks.finish();
                case "help" -> help("task", "tasks");
                default -> refuse("task start <TASK> | task finish | task help");
            };
            case "ci" -> switch (c1) {
                case "wait" -> Ci.waitFor(w.issues, opt);
                case "failures" -> Ci.failures(w.issues, opt);
                default -> Ci.status(w.issues, opt);
            };
            case "sync" -> w.sync.run(pos(a, 1));
            case "retro", "mistakes" -> Mistakes.retro(w.issues, a.length > 1 && !a[1].startsWith("--") ? a[1] : Work.currentStory(), opt.containsKey("comment"));
            case "jira" -> jira(w.issues, c1, a, opt);
            case "catalog" -> switch (c1) {
                case "check" -> Catalog.check();
                case "sync" -> Catalog.sync();
                case "graph" -> Catalog.graph();
                case "scan" -> CatalogScan.run(opt.containsKey("write"));
                case "cochange" -> w.cochange.run(positional(a, 2), Integer.parseInt(opt.getOrDefault("min", "2")));
                case "import-traces" -> CoChange.importTraces(file(opt));
                default -> usage();
            };
            case "stories" -> c1.equals("create") ? w.stories.create(need(a, 2, "EPIC"), opt.containsKey("create-anyway")) : usage();
            case "feature" -> c1.equals("status") ? w.feature.status(need(a, 2, "EPIC")) : usage();
            case "classify" -> Lanes.classify(w, need(a, 1, "KEY"));
            case "holdout" -> w.holdout.status(pos(a, 2), opt.getOrDefault("build", ""));
            case "eval" -> switch (c1) {
                case "collect" -> w.eval.collect(positional(a, 2));
                case "score" -> w.eval.score(opt.containsKey("runs") ? List.of(opt.get("runs").split(",")) : List.of());
                default -> usage();
            };
            case "confluence" -> {
                System.out.println(sdlc.workflow.Docs.shown(w.wiki.page(need(a, 2, "PAGE_ID")), opt.containsKey("storage")));
                yield 0;
            }
            default -> usage();
        };
    }

    private static int jira(IssueTracker issues, String c1, String[] a, Map<String, String> opt) throws IOException {
        switch (c1) {
            case "get" -> System.out.println(issues.text(need(a, 2, "KEY"), Integer.parseInt(opt.getOrDefault("comments", "10"))));
            case "search" -> {
                for (IssueTracker.Issue i : issues.search(need(a, 2, "JQL"), Integer.parseInt(opt.getOrDefault("max", "20")))) {
                    System.out.printf("%-12s %-14s %-10s %s%n", i.key(), i.status(), i.type(), i.summary());
                }
            }
            case "comment" -> {
                String body = opt.containsKey("file") ? Files.readString(Gates.guard(null).files.safeInput(opt.get("file"))) : opt.getOrDefault("text", "");
                if (body.isBlank()) throw new UsageException("give --file <path> or --text \"...\"");
                issues.comment(need(a, 2, "KEY"), body, true);
                System.out.println("Comment added to " + a[2]);
            }
            case "transitions" -> {
                for (IssueTracker.Transition t : issues.transitions(need(a, 2, "KEY"))) System.out.println(t.id() + "  " + t.name() + "  ->  " + t.to());
            }
            case "transition" -> {
                issues.transition(need(a, 2, "KEY"), need(a, 3, "STATUS"), true);
                System.out.println(a[2] + " moved to " + a[3]);
            }
            case "link" -> {
                String url = need(a, 3, "URL");
                if (!url.startsWith("http")) throw new UsageException("URL must start with http(s)://");
                issues.link(need(a, 2, "KEY"), url, opt.getOrDefault("title", "Link"));
                System.out.println("Linked " + url);
            }
            default -> {
                return usage();
            }
        }
        return 0;
    }

    private static int selfTest() {
        try {
            return SelfTest.run(true, false);
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    private static int usage() {
        System.err.println(USAGE);
        return 3;
    }

    // A word the command does not know changes nothing: one line of usage, exit 3.
    private static int refuse(String forms) {
        throw new UsageException("usage: java .agent/Sdlc.java " + forms);
    }

    private static int help(String... commands) {
        List<String> words = List.of(commands);
        USAGE.lines().filter(l -> words.contains(l.strip().split(" ")[0])).forEach(System.out::println);
        return 0;
    }

    private static String need(String[] a, int i, String what) {
        if (pos(a, i).isBlank()) throw new UsageException("missing " + what + "\n" + USAGE);
        return a[i];
    }

    private static List<String> positional(String[] a, int i) {
        List<String> out = new ArrayList<>();
        for (int j = i; j < a.length; j++) {
            if (a[j].startsWith("--")) j++;
            else out.add(a[j]);
        }
        return out;
    }

    private static String pos(String[] a, int i) {
        return i < a.length && !a[i].startsWith("--") ? a[i] : "";
    }

    private static Path file(Map<String, String> opt) {
        String f = opt.get("file");
        if (f == null || f.equals("true")) throw new UsageException("missing --file <path>");
        return Gates.guard(null).files.safeInput(f);
    }

    public static String fingerprint(Path src) throws IOException {
        var md = sdlc.util.Digests.sha256();
        if (Files.isRegularFile(src)) md.update(Files.readAllBytes(src)); // .agent/src.zip
        else try (Stream<Path> files = Files.walk(src)) {
            for (Path p : files.filter(f -> f.toString().endsWith(".java")).sorted().toList()) {
                md.update(sdlc.util.Fs.relative(src, p).getBytes(StandardCharsets.UTF_8));
                md.update((byte) 0);
                md.update(Files.readAllBytes(p));
                md.update((byte) 0);
            }
        }
        return java.util.HexFormat.of().formatHex(md.digest());
    }

    private static Integer rerunIfStale(String[] args) {
        if (Boolean.getBoolean("sdlc.bootstrapped")) return null;
        try {
            Path build = build();
            if (!Files.isDirectory(build) || !sdlc.util.Fs.name(build).equals(".build")) return null;
            Path stamp = build.resolve(".stamp");
            Path src = sdlc.util.Fs.parent(build).resolve("src");
            if (!Files.isDirectory(src)) src = src.resolveSibling("src.zip");
            if (!Files.exists(stamp) || !Files.exists(src)) return null;
            boolean fresh;
            try {
                fresh = Files.readString(stamp).trim().equals(fingerprint(src));
            } catch (IOException | RuntimeException e) {
                fresh = false;
            }
            if (fresh) return null;
            List<String> cmd = new ArrayList<>(List.of(Ctx.javaBinary(), sdlc.util.Fs.parent(build).resolve("Sdlc.java").toString()));
            cmd.addAll(List.of(args));
            return new ProcessBuilder(cmd).inheritIO().start().waitFor();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        } catch (java.net.URISyntaxException | java.io.IOException | RuntimeException e) {
            return null;
        }
    }
}
