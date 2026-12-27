package sdlc.cli;

import java.io.EOFException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import javax.tools.ToolProvider;

import sdlc.Main;
import sdlc.core.Config;
import sdlc.core.Ctx;
import sdlc.core.Trusted;
import sdlc.core.UsageException;
import sdlc.util.Fs;
import sdlc.util.Proc;
import sdlc.util.SafeOut;

/** Human-run entry point for the standalone installer. No command is added to the agent's CLI. */
public final class GuidedInit {
    private GuidedInit() {}

    private static final String HELP = """
            From the root of a trusted Git checkout with a JDK 17+ and Git 2.30+
              /path/to/sdlc init [--plan]
              java -jar /path/to/sdlc-init.jar [--plan]
            Choose a local check, first team installation or join an existing team.
            --plan previews installation only. No credentials or network checks are needed.
            Type :quit before applying to cancel. Rerun after interruption to continue.
            """;

    public static void main(String[] args) {
        System.exit(start(args));
    }

    static int start(String[] args) {
        int code;
        try {
            code = run(args.length > 0 && args[0].equals("init") ? java.util.Arrays.copyOfRange(args, 1, args.length) : args);
        } catch (EOFException e) {
            System.out.println("Cancelled. No installation changes.");
            code = 2;
        } catch (IOException | RuntimeException e) {
            System.err.println("Stopped. " + SafeOut.oneLine(String.valueOf(e.getMessage())));
            code = 3;
        }
        return code;
    }

    private static String branch(Path root) {
        Proc head = Proc.run(root, "git", "branch", "--show-current");
        if (!head.ok() || head.out().isBlank()) throw new UsageException("Switch to a named branch first.");
        return head.out().strip();
    }

    private static void preflight(Path root, boolean join, boolean resume) throws IOException {
        InstallPlan.target(InstallPlan.LOCAL);
        InstallPlan.target(InstallPlan.PENDING);
        InstallPlan.target(".agent/.build/.stamp");
        InstallPlan.target(".agent/org.yml");
        Proc tracked = Proc.run(root, "git", "ls-files", "--", InstallPlan.LOCAL, ".sdlc/", ".agent/.build/");
        if (!tracked.ok() || !tracked.out().isBlank()) throw new UsageException("Local state, credentials and build output must be untracked.");
        if (!join && !resume && Files.exists(InstallPlan.target(InstallPlan.LOCAL)))
            throw new UsageException("Existing local credentials detected. Review the target before configuring new service URLs.");
        if (!join) {
            if (Files.exists(InstallPlan.target(".agent/org.yml")))
                throw new UsageException("An organization configuration exists. Use the manual setup guide to preserve its policy.");
            for (String path : List.of("CODEOWNERS", "docs/CODEOWNERS")) {
                if (Files.exists(root.resolve(path))) throw new UsageException("Review existing " + path + " before adding .github/CODEOWNERS.");
            }
        }
        Proc hooks = Proc.run(root, "git", "config", "--get", "core.hooksPath");
        if (hooks.ok() && !hooks.out().strip().equals(".githooks"))
            throw new UsageException("Custom core.hooksPath detected. Keep the existing hooks and agree how to combine them first.");
        if (!hooks.ok()) {
            if (hooks.code() != 1) throw new UsageException("Cannot check the Git hook path.");
            Proc location = Proc.run(root, "git", "rev-parse", "--git-path", "hooks");
            if (!location.ok()) throw new UsageException("Cannot locate Git hooks.");
            Path current = root.resolve(location.out().strip());
            if (Files.isDirectory(current)) try (var files = Files.list(current)) {
                if (files.anyMatch(p -> !Fs.name(p).endsWith(".sample") && Files.isExecutable(p)))
                    throw new UsageException("Existing Git hooks detected. Agree how to retain them before enabling .githooks.");
            }
        }
        if (!join && Files.isDirectory(Links.none(root.resolve(".githooks")))) {
            try (var files = Files.list(root.resolve(".githooks"))) {
                if (files.anyMatch(p -> !InstallPlan.EXECUTABLE.contains(Ctx.rel(p))))
                    throw new UsageException("Review additional files in .githooks before enabling them.");
            }
        }
    }

    private static int run(String[] args) throws IOException {
        if (args.length == 1 && args[0].equals("--help")) {
            System.out.print(HELP);
            return 0;
        }
        if (args.length > 1 || args.length == 1 && !args[0].equals("--plan")) throw new UsageException(HELP);
        if (Trusted.inCi() || System.getenv().keySet().stream().anyMatch(k -> List.of("GIT_DIR", "GIT_WORK_TREE", "GIT_INDEX_FILE", "GIT_COMMON_DIR")
                .contains(k.toUpperCase(Locale.ROOT)))) throw new UsageException("Use a local checkout without Git directory or index overrides.");
        Path root = Path.of("").toRealPath();
        Proc top = Proc.run(root, "git", "rev-parse", "--show-toplevel");
        if (!top.ok() || !root.equals(Path.of(top.out().strip()).toRealPath())) throw new UsageException("Run from the root of a Git checkout.");
        Proc git = Proc.run(root, "git", "--version");
        var version = java.util.regex.Pattern.compile("git version ([0-9]+)\\.([0-9]+)").matcher(git.out());
        if (!git.ok() || !version.find() || Integer.parseInt(version.group(1)) < 2
                || Integer.parseInt(version.group(1)) == 2 && Integer.parseInt(version.group(2)) < 30)
            throw new UsageException("Install Git 2.30 or newer.");
        Ctx.initWithoutSettings(root);
        System.out.println("Java " + Runtime.version().feature() + " | " + SafeOut.oneLine(git.out().strip()));
        System.out.println("SDLC guided setup | " + SafeOut.oneLine(root.toString()));
        Questions q = new Questions(root);
        String detected = q.detected();
        boolean resume = Files.exists(InstallPlan.target(InstallPlan.PENDING));
        boolean installed = Files.exists(InstallPlan.target(InstallPlan.CONFIG));
        String team = resume ? "resume" : installed ? "join" : "install";
        System.out.println("1. Local check (no setup)    2. " + team + " the team workflow");
        String mode = q.ask("Choose 1 or 2", "2", s -> s.matches("[12]"));
        if (mode.equals("1")) {
            String base = q.ask("Scan against Git reference", "HEAD", s -> !s.isBlank() && !s.startsWith("-"));
            if (args.length > 0) {
                System.out.println("Would scan the diff against " + base + " without running tests.");
                return 0;
            }
            System.out.println("Running tests executes project code and may download build dependencies.");
            String tests = q.ask("Also run changed tests on both versions? (yes/no)", "no", s -> s.matches("yes|no"));
            String[] check = tests.equals("yes") ? new String[]{"check", "--base", base} : new String[]{"check", "--base", base, "--no-run"};
            return Main.run(check, "", root);
        }
        if (ToolProvider.getSystemJavaCompiler() == null) throw new UsageException("Install a full JDK 17 or newer.");
        boolean join = team.equals("join");
        String branch = branch(root);
        preflight(root, join, resume);
        Questions.Settings settings = null;
        InstallPlan plan = new InstallPlan(root);
        if (join) {
            Ctx.init(root);
        } else {
            if (args.length == 0 && Ctx.cfg.isProtectedBranch(branch)) throw new UsageException("Create an installation branch first, e.g. git switch -c chore/PAY-1-agent-kit");
            if (resume) {
                String[] saved = Files.readString(InstallPlan.target(InstallPlan.PENDING)).split("\n", 2);
                if (saved.length != 2 || !saved[0].matches("@[A-Za-z0-9-]+(?:/[A-Za-z0-9_.-]+)?")) throw new UsageException("Review the incomplete installation marker.");
                settings = new Questions.Settings(saved[0], saved[1]);
            } else settings = q.owner(detected);
            Ctx.cfg = Config.parse(settings.yaml());
            if (args.length == 0 && (branch.equals(Ctx.cfg.baseBranch()) || Ctx.cfg.isProtectedBranch(branch)))
                throw new UsageException("Use a separate installation branch from " + Ctx.cfg.baseBranch());
        }
        Config cfg = Ctx.cfg;
        if (!cfg.problems().isEmpty()) throw new UsageException(String.join(", ", cfg.problems()));
        System.out.println("\nReview " + team + " on " + SafeOut.oneLine(branch) + " | " + cfg.stack() + " | agents " + cfg.list("tools"));
        if (join) {
            System.out.println("Keep team settings and existing local credentials. Base " + SafeOut.oneLine(cfg.baseBranch()));
            plan.join();
        } else {
            System.out.println("CODEOWNERS " + settings.owner() + "\n" + settings.yaml());
            plan.owner(settings);
        }
        plan.inspect();
        if (args.length > 0) {
            plan.details();
            System.out.println("Preview only. Nothing was written to the checkout.");
            return 0;
        }
        String decision;
        do {
            decision = q.ask("Type APPLY, files to list paths, or cancel", "cancel", s -> List.of("APPLY", "files", "cancel").contains(s));
            if (decision.equals("files")) plan.details();
        } while (decision.equals("files"));
        if (!decision.equals("APPLY")) throw new EOFException();
        if (!branch.equals(branch(root))) throw new UsageException("Branch changed. Run again.");
        preflight(root, join, resume);
        plan.apply(settings, resume);
        System.out.println("Checking settings and running the kit's quick self-test...");
        if (Main.run(new String[]{"config", "check"}, "", root) != 0 || Main.run(new String[]{"selftest", "--quick"}, "", root) != 0)
            throw new UsageException("Local validation failed. Review the output and rerun setup.");
        System.out.println("\nLocal checks passed. No commits or pushes made.");
        System.out.println("Set credentials privately in .agent/local.env or the environment. Never commit tokens.");
        System.out.println(cfg.cloud() ? "Cloud uses JIRA_USER and JIRA_TOKEN. Set separate Confluence credentials for a different site."
                : "Data Center uses JIRA_TOKEN and CONFLUENCE_TOKEN.");
        if (!cfg.str("ci.jenkins.url").isBlank()) System.out.println("Jenkins uses JENKINS_USER and JENKINS_TOKEN.");
        if (!cfg.str("ci.sonar.url").isBlank()) System.out.println("Private SonarQube projects use SONAR_TOKEN.");
        System.out.println("Verify gh auth status and test each selected agent's hooks (docs/02-setup.md, step 8).");
        if (!join || !Files.exists(root.resolve(cfg.str("analyse.output")))) {
            System.out.println("Review git status --short. Confirm git check-ignore .agent/local.env before staging any files.");
            System.out.println("The profile is pending. Merge the kit first. From the updated " + SafeOut.oneLine(cfg.baseBranch())
                    + " create a separate branch for /analyse. Merge the profile before /feature.");
        }
        System.out.println("Doctor checks GitHub CLI, Jira, Confluence and configured CI. Check any environment URL overrides too.");
        System.out.println("Run java .agent/Sdlc.java doctor after configuring access. Review the service URLs before sending credentials.");
        try {
            if (q.ask("Run doctor now and contact configured services? (yes/no)", "no", s -> s.matches("yes|no")).equals("yes"))
                return Main.run(new String[]{"doctor"}, "", root);
        } catch (EOFException ignored) {
            // Input ended after application. Connections remain unchecked.
        }
        System.out.println("Service access remains unchecked.");
        return 0;
    }
}
