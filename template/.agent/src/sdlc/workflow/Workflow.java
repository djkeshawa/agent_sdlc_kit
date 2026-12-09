package sdlc.workflow;

import sdlc.core.Console;

public final class Workflow {
    public final IssueTracker issues;
    public final Wiki wiki;
    public final Console console;
    public final Docs docs;
    public final Approvals approvals;
    public final Tasks tasks;
    public final Sync sync;
    public final Eval eval;
    public final Stories stories;
    public final Feature feature;
    public final Holdout holdout;
    public final CoChange cochange;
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
        this.docs = new Docs(this);
        this.approvals = new Approvals(this);
        this.tasks = new Tasks(this);
        this.sync = new Sync(issues, console);
        this.eval = new Eval(this);
        this.stories = new Stories(this);
        this.feature = new Feature(this);
        this.holdout = new Holdout(this);
        this.cochange = new CoChange(this);
    }
}
