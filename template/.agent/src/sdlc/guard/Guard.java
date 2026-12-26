package sdlc.guard;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Supplier;

import sdlc.core.Config;
import sdlc.core.Work;

public final class Guard {
    final Path root;
    final Config cfg;
    public final Folders folders;
    final Repo repo;
    final Gate gate;
    public final FileRules files;
    final GitRules git;
    final GhRules gh;
    public final McpRules mcp;
    public final ShellRules shell;
    final Scratch scratch;

    private final Supplier<Work.Task> currentTask;
    private Work.Task task;
    private boolean taskRead;
    private String branch;

    public Guard(Path root, Config cfg, Path start, Repo repo, Supplier<Work.Task> currentTask, Gate gate) {
        this.root = root;
        this.cfg = cfg;
        this.folders = new Folders(root, start);
        this.repo = repo;
        this.currentTask = currentTask;
        this.gate = gate;
        this.scratch = new Scratch(this);
        this.files = new FileRules(this);
        this.line = new LineBranch(root);
        this.git = new GitRules(this);
        this.gh = new GhRules(this);
        this.mcp = new McpRules(this);
        this.shell = new ShellRules(this);
    }

    Work.Task task() {
        if (!taskRead) {
            task = currentTask.get();
            taskRead = true;
        }
        return task;
    }

    // The id of the agent's session, as the hook got it: refusals then name the scratch folder of that session.
    public void session(Object id) {
        scratch.session(id);
    }

    // The scripts of the agent's scratch folder that the last check let run: their text is saved below `folder`.
    public java.util.List<java.util.Map<String, String>> keepScratchRuns(Path folder) {
        return scratch.keep(folder);
    }

    LineBranch line;

    String branch() {
        if (branch == null) branch = repo.branch();
        return branch;
    }

    // On Windows ; parts the entries, and in Git's bash : does as well, but not the : of a drive (a:C:/x.jar is a and C:/x.jar).
    public static List<String> classPathEntries(String value, boolean windows) {
        return List.of(value.split(windows ? ";|(?<!(?:^|[;:])[A-Za-z]):" : ":"));
    }

    public static Path folder(Path root, Path base, Object dir) {
        if (!(dir instanceof String s) || s.isBlank()) return null;
        try {
            Path p = Path.of(s);
            p = (p.isAbsolute() ? p : base.resolve(p)).normalize();
            if (p.startsWith(root)) return p;
            try {
                return p.toRealPath();
            } catch (IOException e) {
                return p;
            }
        } catch (RuntimeException e) {
            return null;
        }
    }
}
