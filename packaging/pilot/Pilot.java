package sdlc.check;

import java.io.IOException;
import java.nio.file.Path;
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
              java -jar sdlc-pilot.jar demo
              java -jar sdlc-pilot.jar scan  <base>     Inspect the diff without running tests
              java -jar sdlc-pilot.jar check <base>     Also run changed tests before and after

            Use HEAD for uncommitted work or a branch such as origin/main for a feature.
            Use a trusted local repository. Git filters can run in both modes.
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

    private static List<Runner> runners() {
        List<Runner> runners = new java.util.ArrayList<>(Runners.all());
        runners.add(0, new Jest());
        return runners;
    }

    private static int run(String[] args) throws IOException {
        if (args.length == 0 || args.length == 1 && List.of("help", "--help").contains(args[0])) {
            System.out.print(HELP);
            return 0;
        }
        if (args.length == 1 && args[0].equals("demo")) return PilotDemo.run();
        if (args.length != 2 || !List.of("scan", "check").contains(args[0]) || args[1].isBlank() || args[1].startsWith("-")) {
            System.err.print(HELP);
            return 3;
        }
        if (Trusted.inCi()) throw new UsageException("Use the pilot locally outside a pull request job.");
        if (System.getenv("GIT_DIR") != null || System.getenv("GIT_WORK_TREE") != null || System.getenv("GIT_INDEX_FILE") != null) {
            throw new UsageException("Run from a checkout in a terminal without Git directory or index overrides.");
        }
        Ctx.init(Path.of("").toAbsolutePath());
        if (!Proc.run(Ctx.root, "git", "merge-base", args[1], "HEAD").ok()) {
            throw new UsageException("Check that Git is installed and that HEAD and " + args[1] + " exist locally and share history.");
        }
        Change change = Change.of(args[1]);
        System.out.println("Base " + SafeOut.oneLine(args[1]) + " | Merge base " + change.base.substring(0, 10)
                + " | " + change.files.size() + (change.files.size() == 1 ? " changed file" : " changed files"));
        if (change.isEmpty()) {
            System.out.println("NO CHANGE | Check the base or make a local change first.");
            return 2;
        }
        List<Finding> findings = Integrity.scan(change);
        boolean runTests = args[0].equals("check");
        if (runTests) System.out.println("Running changed tests in temporary copies. This may take several minutes.");
        Witness.Result result = runTests ? Witness.run(change, runners(), 3, 900) : null;
        return PilotReport.print(System.out, findings, result);
    }
}
