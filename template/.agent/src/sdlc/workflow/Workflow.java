package sdlc.workflow;

import sdlc.core.Console;

public final class Workflow {
    public final IssueTracker issues;
    public final Wiki wiki;
    public final Console console;
    public final Docs docs = new Docs(this);
    public final Approvals approvals = new Approvals(this);
    public final Tasks tasks = new Tasks(this);
    public final Sync sync;
    public final Eval eval = new Eval(this);
    public final Stories stories = new Stories(this);
    public final Feature feature = new Feature(this);
    public final Holdout holdout = new Holdout(this);
    public final CoChange cochange = new CoChange(this);
    // The wall clock of the time budget; the self tests pass their own.
    public final java.time.Clock clock;

    public Workflow(IssueTracker issues, Wiki wiki, Console console) {
        this(issues, wiki, console, java.time.Clock.systemUTC());
    }

    public Workflow(IssueTracker issues, Wiki wiki, Console console, java.time.Clock clock) {
        this.clock = clock;
        this.issues = issues;
        this.wiki = wiki;
        this.console = console;
        this.sync = new Sync(issues, console, clock);
    }
}
