package sdlc.check;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.List;

import sdlc.core.Ctx;
import sdlc.core.Trusted;
import sdlc.core.UsageException;
import sdlc.util.Proc;
import sdlc.util.SafeOut;

/** Local pilot entry point. No setup, workflow commands, approvals or CI decisions. */
public final class Pilot {
    private Pilot() {}

    private static final String HELP = """
            SDLC pilot | Local feedback for one change
              java -jar sdlc-pilot.jar demo          Try the offline scan in a temporary repository
              java -jar sdlc-pilot.jar doctor [base]   Check local setup only (default HEAD)
              java -jar sdlc-pilot.jar scan  <base>     Inspect the diff without running tests
              java -jar sdlc-pilot.jar check <base>     Also run changed tests before and after
              java -jar sdlc-pilot.jar cases minimum|maximum N | rank FIELD:ORDER...
              java -jar sdlc-pilot.jar cases money MAX_CENTS RATE
              java -jar sdlc-pilot.jar cases arrays java|js TARGET ARGS EXPECTED ...
              java -jar sdlc-pilot.jar review help    Plan reviewer evidence offline

              Options for check: --standalone (root Java main or Node assert files, trusted local checkout only)
                                 --acceptance DIR (reviewer tests), --review-plan FILE (requires --acceptance)
                                 --strict-review (require a detected fault per requirement and cover every reviewer file)
                                 --linked (with --isolate, try up to four declaration and call pairs together)
                                 --isolate (undo individual Java or JS edits and report which changed tests notice)
                                 --parallel (independent Maven or Jest runs, also standalone with --isolate)

            From a trusted project root, run doctor, then scan, then check when ready to run tests.
            Use HEAD for uncommitted edits or the target branch (e.g. origin/main) for committed work.
            Quote the JAR path if it contains spaces. Git filters can run during scan and check.
            Check executes project code and may download build dependencies.
            Keep your full test suite and normal review. This trial cannot approve a merge.
            """;

    public static void main(String[] args) {
        int code;
        try {
            code = run(args);
        } catch (IOException | RuntimeException e) {
            System.err.println("Cannot complete the pilot. " + SafeOut.oneLine(e.getMessage() == null ? e.toString() : e.getMessage()));
            code = 3;
        } finally {
            String left = Scratch.leftLine();
            if (left != null) System.err.println(SafeOut.clean(left));
        }
        System.exit(code);
    }

    private static int run(String[] args) throws IOException {
        if (args.length == 0 || args.length == 1 && List.of("help", "--help").contains(args[0])) {
            System.out.print(HELP);
            return 0;
        }
        if (args.length == 1 && args[0].equals("demo")) return PilotDemo.run();
        if (List.of("cases", "review").contains(args[0])) return ReviewPlanning.run(args, Path.of(""), System.out);
        boolean doctor = args[0].equals("doctor");
        String base = args.length == 1 ? "HEAD" : args[1];
        boolean valid = doctor ? args.length <= 2 : args.length >= 2 && List.of("scan", "check").contains(args[0]);
        if (!valid || base.isBlank() || base.startsWith("-")) {
            System.err.print(HELP);
            return 3;
        }
        boolean runTests = args[0].equals("check"), parallel = false, standalone = false, strict = false, isolate = false, linked = false;
        String directory = null, plan = null;
        for (int i = 2; i < args.length; i++) {
            if (runTests && args[i].equals("--parallel") && !parallel) parallel = true;
            else if (runTests && args[i].equals("--isolate") && !isolate) isolate = true;
            else if (runTests && args[i].equals("--linked") && !linked) linked = true;
            else if (runTests && args[i].equals("--strict-review") && !strict) strict = true;
            else if (runTests && args[i].equals("--standalone") && !standalone) standalone = true;
            else if (runTests && args[i].equals("--acceptance") && directory == null && i + 1 < args.length && !args[i + 1].startsWith("-")) directory = args[++i];
            else if (runTests && args[i].equals("--review-plan") && plan == null && i + 1 < args.length && !args[i + 1].startsWith("-")) plan = args[++i];
            else throw new UsageException("Unexpected or incomplete option: " + args[i]);
        }
        if (linked && !isolate) throw new UsageException("--linked requires --isolate.");
        if (Trusted.inCi()) throw new UsageException("Use the pilot locally outside a pull request job.");
        if (System.getenv("GIT_DIR") != null || System.getenv("GIT_WORK_TREE") != null || System.getenv("GIT_INDEX_FILE") != null) {
            throw new UsageException("Run from a checkout in a terminal without Git directory or index overrides.");
        }
        if (doctor) return PilotDoctor.run(base);
        Ctx.init(Path.of("").toAbsolutePath());
        if (!Proc.run(Ctx.root, "git", "merge-base", args[1], "HEAD").ok()) {
            throw new UsageException("Check that Git is installed and that HEAD and " + args[1] + " exist locally and share history.");
        }
        Acceptance suite = strict ? Acceptance.load(directory, plan, true) : null;
        Change change = Change.of(args[1]);
        System.out.println("Base " + SafeOut.oneLine(args[1]) + " | Merge base " + change.base.substring(0, 10)
                + " | " + change.files.size() + (change.files.size() == 1 ? " changed file" : " changed files"));
        boolean precheck = plan != null || standalone || strict;
        if (!strict && precheck) suite = Acceptance.load(directory, plan, false);
        List<Runner> runners = standalone ? Standalone.appendTo(Runners.withJest()) : Runners.withJest();
        if (suite != null) suite.preflight(change, runners);
        if (change.isEmpty()) {
            if (suite != null && !suite.check(change, runners, 900, System.out)) return 1;
            System.out.println("NO CHANGE | Check the base or make a local change first.");
            return 2;
        }
        List<Finding> findings = Integrity.scan(change);
        if (!precheck) suite = Acceptance.load(directory, null, false);
        if (runTests) System.err.println("Preparing temporary copies and checking test setup.");
        Witness.Result result;
        Isolation isolation;
        try (Sides sides = new Sides(change, runners, parallel, isolate)) {
            if (runTests) {
                preflight(change, runners, sides.head().dir);
                System.err.println("Checking changed tests before and after the patch. This may take several minutes.");
            }
            isolation = isolate ? Isolation.prepare(change, runners, sides, linked) : null;
            result = runTests ? Witness.run(change, runners, 3, 900, sides, Witness.Limits.NONE) : null;
        }
        if (suite != null) System.err.println("Running reviewer tests on a fresh copy of the patch.");
        Acceptance.Result review = suite == null ? null : suite.run(change, runners, 900, System.out);
        if (isolation != null) isolation.report(change, result, review, 900, System.out);
        return PilotReport.print(System.out, findings, result, review == null || review.passed());
    }

    // Advisory only. Inspect the same candidate copy as Witness, before it links installed dependencies.
    private static void preflight(Change change, List<Runner> runners, Path copy) {
        var names = new LinkedHashSet<String>();
        var notes = new LinkedHashSet<String>();
        var selected = Runners.owner(runners, copy);
        var checked = new java.util.HashSet<String>();
        for (String path : change.paths("AM")) {
            Runner owner = selected.apply(path);
            if (owner == null) {
                if (Integrity.testNamed(path)) notes.add("Check the test path and runner declaration for unrecognized tests.");
                continue;
            }
            names.add(owner.name());
            if (owner instanceof Jest || owner instanceof Runners.Vitest) {
                String folder = BuildTrees.folder(path);
                if (!checked.add(folder)) continue;
                boolean installed = false;
                for (String dir : NodePackages.folders(folder)) {
                    if (Files.exists(copy.resolve(dir).resolve("node_modules"), LinkOption.NOFOLLOW_LINKS)) {
                        notes.add("The snapshot includes node_modules. Check tracked dependencies and ignore local installs.");
                    }
                    installed |= Files.isDirectory(Ctx.root.resolve(dir).resolve("node_modules"));
                }
                if (!installed) notes.add("No node_modules found above a test. Install project dependencies before replay.");
            }
        }
        if (names.isEmpty() && notes.isEmpty()) {
            System.err.println("No added or modified test recognized. Add a regression test that fails on the original code.");
        } else if (!names.isEmpty()) {
            System.err.println("Detected for changed tests: " + String.join(", ", names));
        }
        if (names.contains("Maven Surefire") && !Files.isDirectory(Path.of(System.getProperty("user.home"), ".m2",
                "repository", "org", "apache", "maven", "plugins", "maven-surefire-plugin"))) {
            notes.add("Surefire is absent from the default Maven cache. Check any custom cache or run the normal suite first.");
        }
        for (String note : notes) System.err.println("Setup | " + note);
    }
}
