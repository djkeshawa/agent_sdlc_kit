# 3. Configuration (`.agent/sdlc.yml`)

An organisation can add a layer: `.agent/org.yml` (same keys, shipped by `sdlc upgrade` from the
organisation's kit). The merge is built-in defaults < stack preset < `.agent/org.yml` < `.agent/sdlc.yml`.

`sdlc.yml` is the only file you configure. Anything you leave out comes from built-in defaults:
first the common ones, then the preset for your `stack`. After editing:

```bash
java .agent/Sdlc.java config check     # validates and prints the effective key settings
java .agent/Sdlc.java config apply     # only after changing agents.*, mcp.*, workflow.enabled or rules.askFirst
```

**Replace or extend a list.** Setting a list replaces the default. To add to it, end the key
with `+`:

```yaml
paths:
  protected+: [docs/legal/**]      # the defaults plus docs/legal/**
  ask+: ["**/openapi/*.yaml"]
```

Globs: `*` matches inside one folder, `**` across folders; `{a,b}` alternatives.

Agents cannot edit this file (the hook refuses it) and CODEOWNERS makes a tech lead review
human changes. Secrets never go here: they go in `.agent/local.env` ([docs/02 step 4](02-setup.md#step-4-tokens-in-agentlocalenv)).

### The YAML the kit reads

The kit reads `sdlc.yml`, `org.yml` and the other YAML it is given (the LLD's task block,
contracts, the catalog) with a reader of its own. For every file it either reads the same values
a YAML 1.2 reader reads, or it refuses the file with its line: `.agent/sdlc.yml is not valid: YAML
line N: ...`. It never reads a different value. Every value is text; `~`, `null` and an empty
value are null.

It reads:

- `key: value` maps and `- item` lists by indentation, a list or a map right after `- `
  (`- name: x`), and keys in quotes (`"on": x`);
- plain values, `'single'` (`''` is a quote) and `"double"` quotes with every YAML escape
  (`\n`, `\t`, `\"`, `\\`, `\x41`, `\u00e9`, `\U0001F600`, `\ `, `\/`, `\N`, `\_`, `\L`, `\P`, ...);
- `[a, b]` and `{k: v}` on one line, nested; a key alone in a map (`{name, uses: x}`) has no value;
- blocks `|`, `|-`, `|+`, `>`, `>-`, `>+` (folded the YAML way);
- `# comments` after a blank, a leading `---`, and `...` at the end (a blank and a comment may
  follow either). A file that is empty or only `---` reads as an empty map, where YAML reads null.
- lines that end with LF or with CR LF.

Its blanks are the space and the tab, as in YAML: a sign such as U+3000 or U+00A0 is text, so a line
that starts with one and a `#` is no comment.

It refuses, naming the line: anchors (`&a`), aliases (`*a`) and tags (`!t`, `!!str`); a value in
quotes, a `[list]` or a `{map}` that goes on over more than one line; a plain value continued on the
next line; a tab anywhere but in a value in quotes, in a `|` or `>` block, at the end of a line or
before its comment, also one that YAML reads inside a plain value or after its colon (`k: a<tab>b`,
`k:<tab>v`: write `k: "a\tb"`); a carriage return alone, NEL, LS, PS, other control characters,
U+FFFE and U+FFFF (a sign past U+FFFF, such as an emoji or a rare CJK sign, is text: most CJK is
below U+FFFF); a directive (`%YAML`, `%TAG`), a second document or text after `...`; a key twice in
one map (`1`, `0x1`, `0o1` and `1.0`, `.inf` and `+.INF`, `true` and `True` count as the same key,
and numbers are compared as a reader of doubles compares them, so `9007199254740993` and
`9007199254740992` are one key); an empty key, also in quotes (`"": x`), a key that reads as null, a
key over 1024 signs (in a block map counted as written, quotes too), `<<`, `? ` keys and keys that
are a list or a map; in a `{map}`, a `[list]` or a `{map}` right after the colon of a key not in
quotes (`{a:[b]}`, which YAML does not read: write `{a: [b]}`); in a `[list]` or `{map}`, a key not
in quotes with its colon right before `,` or `}` (`{a:}`: write `{a: }`) and a value or key not in
quotes that starts with `?` (`[?x]`: write `["?x"]`), as YAML readers read these differently; lists
and maps nested deeper than 1000; an unknown escape (`\q`) or one that is
no character; a block with an indent number (`|2`); a `|` or `>` block whose last line, the file's
last, holds only blanks and has no line break after it (in `|+` and `>+`, or in `|` and `>` where
those blanks are the block's last text), as YAML readers keep a line break there or do not: end the
file with a line break; and a value that starts with a sign YAML keeps for itself (`@`, `` ` ``,
`%`). A block whose last line holds text and has no line break after it reads as YAML reads it, with
no line break at its end.

## Stack and project

| Key | Default | Meaning |
| --- | --- | --- |
| `stack` | `java-maven` | `java-maven`, `java-gradle` or `node`; picks the build, path and test presets below |
| `project.name` | | `{project}` in page titles |
| `project.team` | | `{team}` in the LLD title; tells agents which LLD is "ours" |

## Workflow on or off

`workflow.enabled` (default `true`). With `false` the kit is a set of small tools around an agent that
works in its own way: the guard, the checks before a commit and a pull request, `/ticket-check` and
`docs/agent/lessons.md`. A value that is neither yes nor no keeps the workflow on, and `config check`
names it. `config check` also says whether the workflow is on. `lanes.enabled` needs the workflow.

| | `true` | `false` |
| --- | --- | --- |
| Editing code | needs `task start`, inside the task's scope | on any branch that is not protected; `paths.ask` still asks |
| `gh pr create` | needs the story's reviews, QA and pages | needs what every change needs: all committed, `verify` passed for these files, and the rules of `check-pr` (no secret, no test switched off, tests with main code, locks and contracts) |
| Running a changed code file or a new test file by its name | when the task's scope covers it | when it is under `paths.code`; a new file must also be a test (`paths.test`, `tests.codeExtensions`) |
| The end of a session | needs `verify` passed for these files | needs that, or that all the project's own tests ran on this code; a push still runs `verify` |
| Branch names, commit subjects, PR titles | must name an issue | free, unless you set `git.branchPattern` or `git.commitPattern` yourself |
| `jira.*`, `confluence.*`, the project profile | needed | not needed, `doctor` does not look at them |
| A story or task left open in `.sdlc/` | in force | ignored |

Protected branches, credentials, guardrail files, dangerous commands and skipped tests are refused in both.

**With `false` the hooks do some steps for the agent**, so that it spends no calls on them:

- **Its commit runs `verify`** where the commit holds more than documents (`paths.doc`) and no pass for these files is on record. The build gets
  `build.commitVerifySeconds` (60); one that takes longer is stopped and counts as not run, and the push runs it. Later commits in this clone
  then do not wait for it again, until the command or the time changes, or a `verify` is seen to end in time. A red result does not refuse
  the commit: the agent reads the first failing lines, `Audit-Verify` says `failed`, and the push refuses. `verify` builds the files on disk:
  where the commit leaves one out that the build reads, the line says so. A person's commit runs nothing more than before.
- **After the commit it reads which files went in and which were left out**, in one line.
- **A commit that deletes a test file or switches a test off names it**, and asks the agent to tell you.
- **A Claude Code session gets a branch of its own** (below).
- **The start of a session shows `docs/agent/lessons.md`** (subagents too): the lines added to the file, the newest 4,000 characters of them.
  An agent whose program runs no hooks does not see them.

**After you change the switch, run `java .agent/Sdlc.java config apply`** and commit what it changed.
Your coding agent then reads and finds only what holds:

| | `true` | `false` |
| --- | --- | --- |
| `AGENTS.md`, `.github/copilot-instructions.md` | the full text | a short one (`.agent/templates/alone/`): how to note a team lesson, how to leave the kit's files out of a search, and what the guard stops |
| Agents for Claude Code and Codex | all | `checker` and `ci-fixer` |
| Commands for Claude Code and Codex | all | `/ticket-check`, for you only (Claude Code does not offer it to the model), and `/fix-ci`. The CI fixer has its own words here, with no task and no story |
| Skills | all | without `jira-confluence`, `code-review` and those of another language than your `stack` |
| `.github` agents, prompts, skills, instructions, hooks, `.vscode` | there | only what a tool in `tools` uses (below) |
| `.agent/src` | a folder | one file, `.agent/src.zip` (below) |

Agents, prompts and skills that your team added in `.github` stay, except a prompt that starts an
agent of the workflow. Switching back to `true` and running `config apply` gives every file as it was.

- **Your own lines in `AGENTS.md` stay.** Only the kit's text in it is exchanged, as one piece. Where
  that text does not stand word for word, the file stays as it is, and `config apply` says so.
- **`upgrade` keeps them too**, with `false`: it brings the new short text and leaves your lines around it.
  One exception: the first upgrade into a kit with these short texts still runs the older kit's code,
  which puts the kit's `AGENTS.md` in place of yours. Take your lines back from git that once
  (`git restore -p --source=HEAD -- AGENTS.md`), before `config apply`.
- **Your edits in `.github` to `ci-fixer` or `fix-ci` do not show** with `false`, as both are then made
  from `.agent/templates/alone/`. `config apply` names an edited one once an `upgrade` has recorded
  what the kit shipped; before that it cannot tell.
- **A prompt of yours with no `agent:` line is left out** and named, as it goes to the orchestrator.
- **The hooks start faster** with `false`: the first session puts the tool's classes into one file with an
  archive for Java, and keeps a copy of the tool's sources to see at each start whether one changed: about
  16 MB in `.agent/.build`, which git ignores. That takes 2 to 3 seconds once.
  Each later start took 0.12 in place of 0.26 seconds here (Linux, Java 21). Not on Windows. Where Java
  cannot use the archive, or the file is gone or cannot be opened, the hooks start as before. So do they in a copied or moved project folder,
  until its next session has made them for that folder. A file that opens but is damaged inside does not mend by itself: the calls and
  commits that need the damaged part, often all, are refused until a person runs `java .agent/Sdlc.java setup`, which makes it again.
- **Copilot reads its agents and prompts from `.github` itself.** With `copilot` in `tools` those of
  `ci-fixer`, `checker`, `/ticket-check` and `/fix-ci` stay, so it no longer lists the commands of the workflow.

`config apply` removes a generated file only if it is as it would make it now. It lists the others, which
a person may have edited, or an older kit made. To clear that list:

- A file with somebody's edits: move them where they belong, then delete the file.
- Nobody's edits in any of them: set `workflow.enabled: true`, run `config apply`, set it to `false`,
  run `config apply`. This writes over the files, then removes them.

### What the project holds with `false`

`setup`, `config apply` and `upgrade` keep the project small, and say in one line what they did. (The first
upgrade from a kit that did not do this yet, such as v0.2.0, still runs the older kit's code: run
`config apply` after it, whatever tools you use.)

- **`.agent/src` becomes `.agent/src.zip`.** The tool is compiled from it, into `.agent/.build`, as before.
- **Files of the kit that this project does not use go into the same file**, under `files/`: those of a
  tool that is not in `tools`, of another language than `stack`, or of the workflow. Only a file that
  holds what the kit shipped is moved. One that somebody changed stays where it is.

Commit `.agent/src.zip` like the rest. Where your `.gitignore` ignores `*.zip`, the kit adds the line
`!.agent/src.zip` and says so. Where git ignores it all the same, `.agent/src` stays a folder.

Nothing is lost. When you add a tool, change `stack` or turn the workflow on, run `config apply`, and
the files come back. To look inside:

```bash
unzip -l .agent/src.zip                  # the list
unzip -q .agent/src.zip -d /tmp/packed   # all of it, to read
```

(On Windows without `unzip`: `tar -tf .agent/src.zip`, and `tar -xf .agent/src.zip -C <folder>`.)

**Reviewing an upgrade.** `upgrade` shows up in a pull request as one changed binary file beside the
text files. To check that it holds only what the release ships, unpack it and compare, where `<release>`
is a checkout of that release of the kit:

```bash
unzip -q .agent/src.zip -d /tmp/packed
diff -r -x files /tmp/packed <release>/template/.agent/src        # the tool's sources: no difference
diff -r /tmp/packed/files <release>/template | grep -v '^Only in <release>'   # the kit's other files
```

The second may show two things that are not the release's own text: the model line of an agent, which comes
from your `sdlc.yml`, and, where `copilot` is not in `tools`, `.github/copilot-instructions.md` in its short
form, which is `<release>/template/.agent/templates/alone/copilot.md`. `upgrade` stops when
`.agent/src.zip` is not in the last commit as it is, so commit it first.

### The branch of a session

When a Claude Code session starts on a protected branch with nothing changed, the kit makes a branch
`work/<date>-<4 letters>` and switches to it, before the agent reads a word. A session that ends with no
commit and nothing changed goes back to where it came from and deletes that branch, so a session in
which you only ask something leaves nothing behind. Where a session ended without that step (it
crashed), a later start deletes the empty branch. The kit deletes only branches it made itself, never
one with a commit of its own, never one you renamed and never one that a worktree has checked out. Once the commits of such a
branch are in the branch it came from (you merged it), it counts as empty and goes too.

No branch is made when files are changed or untracked, on a detached HEAD, in a linked worktree, for
other agent programs, or where your `git.branchPattern` refuses the name. To switch it off:

```yaml
git:
  sessionBranch: false
```

## Ask first

`rules.askFirst` (`true` or `false`; off unless you set it). With `true`, the short rules in `AGENTS.md` get one
paragraph more, which Claude Code (through `CLAUDE.md`), Codex and Copilot read:

> Before you change code, compare the ticket with itself, the team's docs and the code that it touches. If no change to
> the code can satisfy all of them, change nothing yet: show the two statements that clash, one example where they give
> different results, and one question with A or B, then end your turn and wait for the answer. Otherwise build, and do
> not mention this check.

After you change it, run `java .agent/Sdlc.java config apply` and commit what it changed. `false` takes the paragraph
out again, and your own lines stay. `config apply` does not add the paragraph, and says so, where `AGENTS.md` is
missing, where it does not hold the kit's short text word for word, or where words stand behind the last line of that
text (blanks are fine).

A paragraph that somebody edited is theirs: `false` leaves it, and `true` adds the kit's own again. Take the old one
out by hand.

**It is for a project without the workflow** (`workflow.enabled: false`). With the workflow on, no file gets the
paragraph, and `config check` and `config apply` say so: the full rules have their own way to ask, and these sentences
were not tried with them.

What was measured, with Claude Haiku on 12 practice tickets that contradicted themselves, a rule or the code, 2 runs
each. The paragraph stood alone in the rules file, without the rest of the kit:

| In 24 runs | With the paragraph | Without it |
| --- | --- | --- |
| Asked before it built | 24 | 0 |
| Named the contradiction after it had built | - | 22 |

The price is about 10 seconds more on a small clear ticket, and sometimes a question you did not need: in the second
round, 2 of 12 runs on clear tickets asked one, both on tickets that were unclear themselves. This shows when the agent
speaks up. It does not show that its work gets better.

## The record of an agent's commit

`audit.commitRecord` (`on` or `off`; a new installation has it on, and without the key it is off).
An upgrade adds no key. Where it is missing or off, `audit` says so. `upgrade` names a missing key too,
except on the upgrade that first brings this message: the old kit runs that one.
With `on`, the kit's commit hook adds these lines to the message of each commit that a coding agent
makes. A program writes them, not the model, and they travel with the commit to every clone:

```
Audit-Version: 1
Audit-Tree: 0c38c4aaabe6b9b364d4478df86f4413a69e2672
Audit-Agent: claude-code 2.1.353; model claude-sonnet-5-5; session d3252c01
Audit-Run: 5 commands; guard refused 1, asked a person 0
Audit-Verify: passed on the files of this commit
Audit-Checks: tests switched off 0; secret checks waived 0; guardrail files changed 0
Audit-Rules: sdlc.yml f732d9be16; org.yml none; kit code b25655e53e15; kit version not known
```

| Line | Meaning |
| --- | --- |
| `Audit-Tree` | the files the lines were written for (`git rev-parse <commit>^{tree}`). Where it differs from the commit's own tree, git carried the lines to other files: a cherry-pick, a rebase, or an amend by a person |
| `Audit-Agent` | the agent's program and version, the models that answered in the session so far (its subagents too), and a short hash of the session's id |
| `Audit-Run` | shell commands the agent called in the session so far, this commit's one included, and calls the guard refused or asked about. Commits of one session count up. Where a call needed a person's yes it reads, for example, `asked 2 (build file, branch change), allowed 0`: how many, what each was about as one of a fixed list of kinds (`build file`, `branch change`, `recursive delete`, `discard work`, `network`, `inline code`, `unreviewed code`, `install`, `outside file`, `remote`, `MCP action`, `infrastructure`, `other`), and how many of them then ran. That is read from Claude Code's transcript: 0 where a person said no or nobody was there, `not known` where it does not say. An older kit wrote `asked a person 2`, with no outcome; it does not read the longer form and calls such a record not valid |
| `Audit-Verify` | `passed` or `failed`, each `on the files of this commit` or `on other files`; `passed; only documents changed since` (after the passing run only files of `paths.doc` that are no guardrail files differ; for the record only, a push wants what it wanted before); `not run`; or `not known`. "On the files of this commit" means that when `verify` started, the work tree as git would commit it (modes, links and submodules too, untracked files too) was exactly this commit's tree. **Ignored files are not looked at**, nor anything outside the repository: a build that reads them may pass here and fail elsewhere |
| `Audit-Checks` | what the commit adds against its first parent: tests switched off, lines marked `guard:allow-secret`, guardrail files (`paths.protected`) changed. `not known` where an amend cannot be told from a new commit (Windows, a commit within seconds of the one before) |
| `Audit-Rules` | git's ids of `.agent/sdlc.yml` and `org.yml` (compare `git rev-parse <commit>:.agent/sdlc.yml`), and the version of the kit's code that ran |

With the workflow off an agent's commit runs `verify` itself (above), so it reads `passed` or `failed on the files of
this commit`, as long as the commit takes in every change `verify` saw. A commit of docs or lessons alone needs no
run: it reads `not run`, or `passed; only documents changed since` where an earlier `verify` passed.

`verify` reads `not known` where a file is marked `assume-unchanged` or `skip-worktree` (a sparse
checkout), a submodule has changes of its own or is not checked out, or the last run was by an older
kit. It reads so too where the files git does not track yet come to more than 50 MB together, and
where `verify` ran after a merge conflict but before the resolved files were added. A value the kit
cannot read is written as `not known`. No prompt, no command, no file content, no name of a person,
no path and no session id goes in.

Only the kit writes these lines. **An agent's commit is refused** where its message holds any line
that reads as one of them (typed, pasted or given with `--trailer`); only a whole older record, as
an amend or a squash carries it, is taken out and written anew. It is also refused where the message
is empty, only comments or the commit template as it was, and where `i18n.commitEncoding` is set to
anything but UTF-8, US-ASCII, ISO-8859-x or windows-125x. A person's own commit is never touched and
gets no lines.

The program is told by the variables of the agent's terminal. **Claude Code** gives every line: the
version, the models and the commands are read from its session transcript, whose format it does not
promise, so after an update of Claude Code they may read `not known`. A transcript over 32 MB is not
read. Only a plain version number and the public name of a Claude model (`claude-sonnet-4-5`, with a
date or `[1m]`) are written; any other name, such as a company's own or a cloud account's id, reads
`other model`. **Codex, Copilot and other agents** get the program's name, `not known` for version, model and
commands, and the refusals only where the session can be told (Codex). Read the lines with
`git log --format='%h %(trailers:key=Audit-Verify,valueonly)'`.

### Read the records: `audit`

```bash
java .agent/Sdlc.java audit                       # this branch against the main branch
java .agent/Sdlc.java audit v1.4.0..v1.5.0        # a release
java .agent/Sdlc.java audit --html audit.html     # one page to send, print or read on a phone
```

It reads the commits of the range and changes nothing. It gives one sentence of facts, what needs a
look (worst first), each commit, and twelve questions an auditor asks, each with where the answer
comes from, or `not known`. It says nothing about the quality of the code. The start of a report:

```
Audit of feature/payouts since develop (payments-service 088dd7fb0..85d81208b, 2026-12-28)

13 commits (2 merges): 8 by an AI agent, 2 of them tested on exactly their files, 1 with failed
tests, 5 with no test result for their files; 4 with no sign of an agent. 1 commit has a record that
is not valid. No approval found on GitHub.

Needs a look, worst first
  1. !! Tests failed on these files
        The last verify of exactly these files failed.
         744abf0e2  feat(PAY-302): retry a failed payout
  2. !! Record lines that are not a valid record
        Typed, doubled, cut or changed lines. Nothing they say is used here.
         ed4b133a8  feat: fees <script>alert('x')</script> <U+202E> gnp.exe
```

A comfort needs proof: what the report cannot see reads `not known`.

- **A record counts** only when it is all seven lines, once each, among the message's trailers, in the
  forms above. Where its tree is not the commit's, it is shown as written for other files, and what it
  says about tests and checks is not used.
- **A commit with neither a record nor an agent's mark** reads `no sign of an agent`, which is no
  fault. It does not show that a person wrote it.
- **A merge that holds lines of its own** (`git show --cc` shows them) is listed under what needs a
  look and is something to approve. A merge that keeps one side of a change and drops the other holds
  no line of its own, and is not flagged.
- **The counts** of switched-off tests, waived secret checks and guardrail files are the record's own,
  of what was staged when it was written. A fixup or a squash can leave one record on the changes of
  several commits, so they can be short; `audit` does not count them again from the commit.
- **A squash** that puts whole records into one message is told from a typed record by its shape, and
  reads `joined from N commits`. None of those records says anything about the files of the squash.
- **Documents alone** (`paths.doc`, and no guardrail file) after a passing verify read `passed; only
  documents changed since` and ask for no look. The record says so, `audit` does not guess it from the
  files of the commit: code under them may have changed since the run.
- **A red run** shows as `!!`: tests failed on these files, or the last run before the commit failed on
  other files and none passed on these.
- **Questions of the guard** are told by kind and outcome, never as if a person was asked: `2 allowed, 0
  not allowed`, or `outcome not recorded` for lines of an older kit.
- **Deleted test files** are counted from git, for every commit of the range, and are no fault by
  themselves. A moved test file is not a deleted one.
- **Rules said by a person**: the report lists the lines the range adds to `docs/agent/lessons.md`, with
  commit and date. It cannot tell that a person said them.
- **The git host** is read only through your own `gh`: one list and at most two GraphQL queries, and
  nothing is written. A pull request counts when it holds a commit of the range (never by the name of
  a branch). An approval counts where the latest review of a reviewer approves the pull request's
  latest commit, and the reviewer is an owner, member or collaborator, is not a bot (GitHub's account
  type, `[bot]` or `gates.botAccounts`), did not open it and wrote none of its commits. A second
  account of the same person cannot be told. The branch the pull request goes into is named with the
  approver. An author for whom GitHub names no account, commits that are not on the host, or an answer
  that cannot be read leave approval `not known`, as do `--no-host` and a missing `gh`; everything
  else works offline.
- **What an approval covers** is the pull request's own commits, and its merge commit only where that
  merge holds no line of its own. Else the verdict reads `Approval not known: the merge of #12 changes
  files itself`.
- **Changes asked for** by an owner, member or collaborator who is not a bot cancel the approvals of
  their pull request, open or merged; while it is open they also cancel any other approval of the same
  commits. Those asked for by a bot or somebody without a role are named beside the approval and stop
  nothing. A pull request closed without a merge approves nothing.
- **Checks** of a pull request's latest commit, open or merged, are told in GitHub's own word, every
  run of them: a failed run is named even where a later one passed (`build: failed, passed`), as the
  report does not ask which run stands for which. Anything but passed, neutral and skipped is listed
  under what needs a look.
- **What may be missing is said first:** a shallow checkout, grafts, more than 100 commits (only the
  newest 100 are looked up on GitHub) or more than 20 pull requests (the newest 20 are read).
- **A squash or rebase merge** makes new commits. Their pull request is found through GitHub, but
  their records are joined or written for other files. For the records, audit the branch before it is
  merged, or merge with a merge commit.
- `--html FILE` writes one page with no scripts and nothing from elsewhere. It writes only a new
  `.html` file, or a page it wrote before, and puts it in place whole, so a full disk leaves the old
  page. When a coding agent runs it, the page must also lie inside the project (links followed), off
  the guardrail paths (`paths.protected`) and out of `.git`; a person writes it where they like.
  `--json` gives the whole report to a tool.

The report cannot prove what happened: see [what the record proves](06-guardrails-reference.md#the-record-of-an-agents-commit-what-it-proves).

## Jira

| Key | Default | Meaning |
| --- | --- | --- |
| `jira.deployment` | `cloud` | `cloud` (basic auth with e-mail + token) or `datacenter` (bearer PAT) |
| `jira.url` | | site URL; `JIRA_BASE_URL` in local.env overrides it for API calls (scoped tokens) |
| `jira.projectKeys` | `[]` | keys accepted in branches, commits and PR titles |
| `jira.issueTypes.task` | `Sub-task` | issue type created for each LLD task |
| `jira.issueTypes.story` | `Story` | issue type `stories create <EPIC>` creates per component of a solution design |
| `jira.epicLinkField` | `""` | Data Center only: the epic link custom field, to find a story's epic |
| `jira.statuses.inProgress` / `inReview` / `done` | `In Progress` / `In Review` / `Done` | exact status names of your workflow |
| `jira.statuses.ready` | `[]` | more statuses from which `task start` may move an issue, beside the one it was created with and the usual ones ([docs/04](04-daily-workflow.md#what-jira-shows)) |
| `jira.agentMayClose` | `false` | `true` lets `sync` move tickets to Done after the merge |

## Confluence

| Key | Default | Meaning |
| --- | --- | --- |
| `confluence.url` | | e.g. `https://yourcompany.atlassian.net/wiki` (may be another site than Jira); `CONFLUENCE_BASE_URL` overrides it for API calls |
| `confluence.searchSpaces` | `[]` | spaces searched for one pagers, HLDs, test designs, LLDs (all teams) |
| `confluence.titlePatterns.onePager` / `hld` / `lld` / `testDesign` / `solution` | see `sdlc.yml` | regexes that classify a page by its title |
| `confluence.publish.testDesign.space` / `.parentId` / `.title` | `""` / `""` / `{key} - Test scenarios` | where `/test-design` publishes |
| `confluence.publish.lld.space` / `.parentId` / `.title` | `""` / `""` / `{key} - LLD - {team}` | where `/design` publishes |
| `confluence.publish.solution.space` / `.parentId` / `.title` | `""` / `""` / `{key} - Solution design` | where `/solution` publishes an epic's solution design ([docs/08](08-multi-component.md)) |
| `confluence.mermaidMacro` | `""` | name of your Mermaid macro, if you have the app; else diagrams stay as code blocks |
| `confluence.mindmapImage` | `true` | attach the test design's mind map as a PNG |

## GitHub and related repositories

| Key | Default | Meaning |
| --- | --- | --- |
| `github.host` | `github.com` | or your Enterprise host (changes the generated MCP config) |
| `github.relatedRepos` | `[]` | other teams' repos the designer may read: `{name, repo, team, purpose}`; `sdlc repos sync` makes local read-only copies |
| `github.commitPages` | `3` | pages of 100 commits read per branch when looking for a Jira key in the known repositories |
| `github.org` | `""` | your GitHub organisation; limits the commit search of `eval collect` (and `catalog cochange`) to it |
| `eval.dir` | `docs/agent/eval` | the scoping eval's cases (`scoping/cases/`); the ground truth lives in `.sdlc/hidden/eval/truth/`, [docs/08](08-multi-component.md#phase-0-the-scoping-eval) |

## CI (read only)

| Key | Default | Meaning |
| --- | --- | --- |
| `ci.jenkins.url` | `""` | your Jenkins; with `JENKINS_USER`/`JENKINS_TOKEN` the tool reads failed builds' test reports and logs. The example address of older kits (`https://jenkins.yourcompany.com`) counts as `""` |
| `ci.sonar.url` / `ci.sonar.projectKey` | `""` | SonarQube (or `https://sonarcloud.io`); the tool reads the PR's gate, new issues and coverage gaps, and says GREEN only when the gate passed. `""` where there is no SonarQube, or an edition without pull request analysis. The example address of older kits (`https://sonar.yourcompany.com`) counts as `""` |
| `ci.waitMinutes` / `ci.pollSeconds` | `60` / `30` | how long `ci wait` waits for the PR checks, and how often it asks (min 10 s) |

## Human gates and loops

| Key | Default | Meaning |
| --- | --- | --- |
| `gates.testDesign` / `gates.lld` / `gates.solution` | `required` | `required` blocks: `tasks create` refuses without the approved test design and LLD, `stories create` without the approved solution. `optional`: for the LLD and the solution the tool prints that the page is not approved and goes on; `tasks create` does not check the test design at all, and the agents go on without it. `off` skips the approval |
| `gates.approvers.testDesign` / `.lld` / `.solution` | `[]` | who may approve (Cloud account ids, DC usernames); empty = any human. For another team's LLD (`feature status`) the list is not applied: that team's own config holds it |
| `gates.botAccounts` | `[]` | accounts whose comments never count as approval (put the tool's bot here). Also how the kit knows its own moves in a Jira that keeps no marks of them ([docs/04](04-daily-workflow.md#what-jira-shows)) |
| `gates.onePage` | `[]`; the template sets `[Bug]` | issue types that take the one-page route, named as `jira get KEY` prints them under Type. The tool reads the type from Jira, so an agent cannot choose the route. Such a ticket needs no test design: one page from `.agent/templates/bugfix.md` (the cause, the scenario that fails today, what must stay true, one task), published as its own LLD and approved by a tech lead, is its only approval. The page must be the ticket's own (a parent's LLD does not count) and hold exactly one task; with more tasks the test design is needed as for a story. The team gives up the QE approval of these tickets and the QA round from test design scenarios (`delivery.qa: auto` then asks for no QA; `always` still asks for a QA round, which has no scenarios from a test design); it gets one page to read. For such a ticket `verify` also runs the change's tests once before and once after it (the engine of `sdlc check`, with the Maven, Gradle and Vitest runners), against `delivery.baseBranch` (or `SDLC_BASE_BRANCH`; `GITHUB_BASE_REF` and `CHANGE_TARGET` do not count here). The base is that branch as fetched from origin (`refs/remotes/origin/<branch>`); a local branch, also one named `origin/<branch>`, never counts, and with none fetched the gate refuses until `git fetch origin`. The pull request gate opens when a test of the change fails before it and passes after it, the file of that test is still there, unchanged since `verify` ran it, and the base it was measured against is the one the gate would measure against now; else it refuses until `verify` runs again. The measure reads git with replace refs off (`GIT_NO_REPLACE_OBJECTS`). Where a test could not be judged, no runner here runs a test file, or the engine failed, `status` and `check-pr` print a WARN line instead and nothing is refused. In every other case the gate refuses: new tests or tests that were there before pass on both sides, the tests are skipped, or the change has no test. It also refuses when the measure stopped for a reason a person can repair, such as a base branch to fetch; run `verify` again after it. Needs `gates.lld: required` (`config check` refuses it otherwise). `[]` switches it off |
| `gates.onePageSmall` | `[]`; the template sets `[Story]` | issue types that take the one-page route only while the job is small. The tool decides, never the agent. A story is small while all of this holds: its own LLD has exactly one task; no path of that task can touch a file of `paths.fullRoute` or `paths.ask`, or a contract file of `catalog-info.yaml`; no solution design governs it; and the team has not chosen the full route already (a test design of the story or of a parent, a parent's LLD the story uses, or tasks made on the full route). When Jira or Confluence does not answer one of these questions, the route is not known: `approval check KEY test-design` says `NOT CHECKED:` and to try again, and `tasks create` makes nothing. The story takes the full route when a question cannot be answered for a reason a new try does not mend. That includes a space of `confluence.publish` or `confluence.searchSpaces` that is not found or that the account may not see: the sentence names the space. For a small story `approval check KEY test-design` answers `NOT NEEDED:` and names `.agent/templates/small-story.md`; for any other the tool prints one sentence with the reason and the file. A scope counts as touching such a file when it names one, there or not yet, and when it takes one that is in the repository: `services/**` is too broad where `services/a/pom.xml` exists. A wildcard that could only take such a file later, as `src/main/java/com/acme/sec*/**`, is judged by the files that exist, and again by the real change. A scope whose braces spell out more than 2000 names is not known to be small. The tool decides again at `docs publish` and at `tasks create`. At the end `check-pr`, `status` and the pull request gate, and each push of an agent once the pull request is open, hold the real change against the base branch to the same limits: added, edited and deleted files, and both names of a moved one. A hit refuses and names the file. The way out is an approved test design (`/test-design KEY`), then `tasks create KEY`: the story is then on the full route and the refusal is gone. Where `gates.testDesign` is not `required`, the way out is a page that names the file in its task's scope, published and approved again, then `tasks create KEY`. A small story also gives the proof described under `gates.onePage`: a test that fails before the change and passes after it. A new test that does not compile or load on the old code could not be judged: it gives a WARN line for a person, never a proof. `check-pr` in CI has no story state, so it does not know that a story was small; the gate on the developer's machine does. Needs `gates.lld: required`, and `config check` refuses a type that stands in both lists. `[]` switches it off |
| `gates.allowSelfApproval` | `false` | `false` = the account that saved the page version cannot approve it (four eyes). With a shared bot token the page author is the bot, so this only bites when people publish with their own token |
| `loops.review.min` / `.max` | `1` / `3` | review rounds per task; the PR gate needs `min` with the last one APPROVE; past `max` the tool refuses and hands over. A value in your own `sdlc.yml` stays as it is; with a `min` above 3, set `max` too. The loop also stops before `max` when it makes no progress: a blocking finding comes back, or their number does not fall ([docs/04](04-daily-workflow.md), "When the review loop stops"). That stop has no setting. With `min: 2` an approval needs one more round, which may review the same commit |
| `loops.review.each` | `story` | `story` = one blind review of the whole story after its last task, recorded with `review record <STORY>` as a round of every started or approved task; a task may start once the tasks it depends on are started. `task` = a review after each task, recorded with `review record <TASK>`; a task starts once the tasks it depends on are approved |
| `loops.qa.max` | `3` | failed QA rounds before handing over |
| `loops.ci.max` | `3` | failed CI rounds before pushes are refused and a human takes over; a comment on the story says so |
| `loops.time.maxMinutes` | `0` | time budget per story, in minutes of wall-clock time; `0` = none. The clock starts at the story's first `task start` (recorded in `.sdlc/<STORY>/state.json`, which agents cannot edit; time a machine spends asleep counts). `status`, `task start`, `task finish`, `tasks list` and, at most every 10 minutes, the hook after a tool use print `time used: X min, left: Y min`. At or past the budget `task start` refuses a task that never started and hands over; a task already started may finish. A start time that cannot be read, lies in the future or is missing after a task started also refuses new tasks, until a person fixes it. Must be a whole number |
| `delivery.baseBranch` | `develop` | PR base; `origin/<base>` is compared for policy checks |
| `delivery.createSubtasks` | `true` | `false` = tasks tracked locally only (small stories) |
| `delivery.qa` | `auto` | `auto` (when the test design has integration / contract / e2e / api scenarios), `always`, `never` |

## Several components ([docs/08](08-multi-component.md))

| Key | Default | Meaning |
| --- | --- | --- |
| `catalog.file` | `catalog-info.yaml` | this repository in the component catalog (Backstage format); protected, CODEOWNERS |
| `catalog.repos` | `[]` | more repositories (`owner/name`) for `catalog sync`, besides `github.relatedRepos` |
| `tests.lockAcceptance` | `false` | `true`: `task start` refuses until QE has locked the story's acceptance tests (`tests lock`) |
| `holdout.jenkinsJob` | `""` | QE's Jenkins job that runs the hold-out scenarios against the PR build (on `ci.jenkins.url`); read by `holdout status` |
| `build.commitVerifySeconds` | `60` | with `workflow.enabled: false`: how long the `verify` that an agent's commit starts may run, all its steps together. `0` starts none |
| `build.mutation` | `""` | optional mutation test command run by `verify` after the build (e.g. PIT on changed code); non-zero fails verify, and so does a command that leaves changed files behind: name a report it writes in `.gitignore` or `verify.ignore` |
| `lanes.enabled` | `false` | `true`: `tasks create` checks the LLD's `lane:` and `solutionSlice:`, the PR policy refuses contract file changes in a patch-lane story |

## Coding agents, models and MCP

| Key | Default | Meaning |
| --- | --- | --- |
| `tools` | `[copilot]` | the coding agents used here: `copilot`, `claude`, `codex`. `config apply` generates the Claude Code (`.claude/`, `CLAUDE.md`) and Codex (`.codex/`, `.agents/skills/`) setups from `.github` |
| `agents.<name>.model` | `""` | Copilot only: model name as the Copilot picker shows it, e.g. `Claude Sonnet 4.5 (copilot)`; comma-separated = fallbacks; empty = the picker's choice. Run `config apply` |
| `agents.<name>.effort` | `low` for `checker`, else `""` | how long the agent thinks: `low`, `medium`, `high`, `xhigh` or `max` (not every model has every level); empty = the program's own setting. `config apply` writes it as `effort` for Claude Code and as `model_reasoning_effort` for Codex, and refuses any other value, with every value of `tools`, before it writes anything, as `config check` does. `<name>` is the name of the agent's file, as for the model. It writes nothing for Copilot: there, add VS Code's own line `reasoning-effort: low` to `.github/agents/<name>.agent.md` by hand if you want it |
| `mcp.servers.atlassian` / `github` / `sonarqube` | `true` | which read-only MCP servers `config apply` writes to `.vscode/mcp.json` |
| `mcp.allowWrites` | `false` | `true` stops refusing MCP write tools (not recommended) |
| `mcp.serverHints` | `[mcp, atlassian, jira, ...]` | words that identify external MCP tools by name |

## Git

| Key | Default | Meaning |
| --- | --- | --- |
| `git.protectedBranches` | `[main, master, develop, "release/*"]` | no commits, pushes or edits here |
| `git.sessionBranch` | `true` | with `workflow.enabled: false`: [a Claude Code session gets a branch of its own](#the-branch-of-a-session) |
| `git.branchPattern` | `^(feature\|bugfix\|hotfix\|chore)/[A-Z][A-Z0-9]+-[0-9]+(-[a-z0-9._-]+)?$` | branch names |
| `git.commitPattern` | `^(feat\|fix\|test\|refactor\|docs\|chore\|perf\|build\|ci\|style\|revert)\([A-Z][A-Z0-9]+-[0-9]+\)!?: .{5,}` | commit subjects, e.g. `feat(PAY-101): add refund window policy` |

## Paths

| Key | Default | Meaning |
| --- | --- | --- |
| `paths.protected` | `.agent/**`, `.githooks/**`, `.github/{hooks,agents,prompts,skills,instructions,workflows,actions,scripts}/**`, `.github/copilot-instructions.md`, `.github/CODEOWNERS`, `.github/dependabot.yml` (and `.yaml`), `AGENTS.md`, `CLAUDE.md`, `.claude/**`, `.codex/**`, `.agents/**`, `.mcp.json`, `Jenkinsfile`, `.vscode/**`, `sonar-project.properties`, `.gitattributes`, `.sdlc/**` | agents never edit these (tool or shell); CODEOWNERS reviews human changes |
| `paths.agentWritable` | `.sdlc/*/drafts/**`, `.sdlc/*/inbox/**` | the exceptions inside `.sdlc/` |
| `paths.secret` | `.agent/local.env`, `**/*.env`, `**/.env.*`, `**/.netrc`, `**/.m2/settings.xml`, keystores, ssh and private keys (`**/*.key`, `**/*key.pem`), the token files of `gh`, cloud CLIs, Docker and Kubernetes (`**/.config/gh/**`, `**/.aws/**`, `**/.kube/config`, ...), `/proc/*/environ`, `**/secrets/**`, ... | agents never read or write these; commits of them are blocked |
| `paths.hidden` | `.sdlc/hidden/**` | agents never read or write these (eval ground truth and report, any local copy of hold-out tests); unlike `paths.secret`, a commit of them is not blocked, but keep them out of git: git commands would show them |
| `paths.code` | Java: `src/**`, `**/src/**` | code: edits need a started task and must be in its scope |
| `paths.main` / `paths.test` | Java: `**/src/main/**` / `**/src/test/**`, `**/src/it/**`, `**/src/integrationTest/**` | main vs test code (tests-with-changes, disabled-test checks) |
| `paths.ask` | Java: `pom.xml`, `.mvn/**`, `mvnw*`, DB migrations, checkstyle/spotbugs configs, `lombok.config` | edits need a human click (build, dependencies, schema). An edit of only the project's own version in a `pom.xml` needs none ([docs/06](06-guardrails-reference.md)) |
| `paths.doc` | `docs/**`, `README.md`, `CHANGELOG.md` | always editable (outside protected paths) |
| `paths.fullRoute` | security: folders such as `security`, `auth`, `authn`, `iam`, `identity`, `oidc`, and names with `authenticat`, `authoriz`, `jwt`, `oauth`, `saml`, `password`, `permission`, `credential`, `Login`, `csrf`, `crypto`, `encrypt`, `passport`, `keycloak`, `ApiKey`, or with `Auth`, `SSO`, `OIDC`, `ACL`, `RBAC`, `CORS`, `SignIn`, `RoleGuard` as a word of its own (`BasicAuthFilter`, `useAuth.ts`, `role.guard.ts`), and `middleware.ts`. Database: `*.sql`, `*.prisma`, `migrations`, `drizzle`, `db/changelog`, `knexfile.*`. Build files that `paths.ask` does not name: `gradle.properties`, Gradle scripts, `buildSrc`, lock files, `pnpm-workspace.yaml`, `Dockerfile`, `docker-compose*`, `Jenkinsfile`, `Makefile`, `next.config.*`. API contracts: names with `openapi`, `asyncapi`, `swagger`, and `*.proto`, `*.graphql`, `*.avsc`, `*.wsdl`, `*.xsd` | a story that touches one of these is never small (`gates.onePageSmall`). **Files are recognised by their names, nothing else**: a security rule in `Pricing.java` is not seen, so the approver of the page looks for it. `Author.java`, `authors.ts`, `AssignInvoice.java` and `ParoleGuardian.java` are left alone. `config check` names a line whose braces do not match. `Token` and `Session` as bare words are not in the list, as ordinary code uses them too often: add them if they mean security in your code. The lines are read in order. A line that starts with `!` takes files out again, and a line below it can take them back: `!docs/**` stands above the contracts, so a text about security under `docs/` does not count and `docs/openapi.yaml` does. A line in small letters takes any letter case. `paths.ask` and the contract files of `catalog-info.yaml` count as well, and `!` takes none of them out. Add yours with `fullRoute+:`, for example `["**/*Token*", "!**/legacy/**"]` |
| `trace.dir` | `docs/test-links` | where `<STORY>.md` links scenarios to tests |
| `verify.ignore` | `[]` | extra globs left out of the "verified for these files" fingerprint. Always left out, tracked by git or not: `.sdlc/`, `.agent/.build/` and `.idea/`, every folder named `.gradle`, `node_modules` or `.next`, and `*.log` and `*.iml` files. Every other file git tracks counts, also in a folder named `build`, `out`, `dist`, `target` or `coverage`; files it does not track are left out there, except inside `src/`. An untracked file that `.gitignore` names is not seen anywhere, inside `src/` too: the usual line `build/` hides a new package `src/main/java/x/build/` until you add it with `git add -f`. If your build rewrites a tracked file at each run, name it here |
| `analyse.output` | `docs/agent/project-profile.md` | the analyst's output |

## Build and tests

| Key | Java Maven default | Meaning |
| --- | --- | --- |
| `build.verify` / `build.verifyWindows` | `./mvnw -B -ntp verify` / `mvnw.cmd -B -ntp verify` | the full local build `sdlc verify` runs and the pre-push hook requires |
| `build.preCommit` / `build.preCommitWindows` | `""` | quick command for the pre-commit hook, e.g. `./mvnw -B -ntp -q spotless:check` |
| `build.testOne` | `./mvnw -B -ntp test -Dtest=<Class>#<method> ...` | how agents run one test |
| `build.tools` | `mvn`, `mvnw`, `./mvnw`, `mvnw.cmd` | commands the build rules apply to |
| `build.forbiddenArgs` | `-DskipTests`, `-Dmaven.test.skip`, `-Dsonar.skip`, `-Djacoco.skip`, `-fae`, `-fn`, ... | refused: they hide failures |
| `build.forbiddenGoals` | `deploy`, `release:*`, `sonar:sonar`, `versions:set`, ... | refused: CI's or the release manager's job |
| `build.askArgs` | `[]` | args that need a human click |
| `tests.codeExtensions` | `java`, `kt`, `groovy`, `scala` | code files for secret and test checks |
| `tests.disabledPatterns` | `@Disabled`, `@Ignore`, `assumeTrue(false)`, ... | refused in commits |
| `tests.requireTestsForMainChanges` | `true` | main code changes need test changes (PR policy; warning at commit) |

The **Node preset** (`stack: node`) replaces the Java values:

| Key | Node default |
| --- | --- |
| `build.verify` | `npm run lint --if-present && npm test && npm run build --if-present`. Left at this default, a `pnpm-lock.yaml` or `yarn.lock` in the repository switches the same steps to pnpm or yarn (yarn: lint and build only when `package.json` has the script) |
| `build.testOne` | `npm test -- <path/to/file.test.ts> -t '<test name>'` |
| `build.tools` | `npm`, `npx`, `yarn`, `pnpm`, `jest`, `vitest`, `mocha`, `ng`, `nx` |
| `build.forbiddenArgs` | `--passWithNoTests`, `--no-verify`, `--ignore-scripts`, `--forceExit`, `--bail=0` |
| `build.askArgs` | `-u`, `--updateSnapshot`, `install`, `i`, `add`, `ci`, `dlx`, `exec` (dependencies, snapshots) |
| `build.forbiddenGoals` | `publish`, `version`, `release` |
| `paths.code` | every `*.js`, `*.jsx`, `*.ts`, `*.tsx`, `*.mjs`, `*.cjs`, `*.vue`, `*.svelte` file anywhere, plus `src/**`, `lib/**`, `app/**`, `apps/**`, `packages/**`, `libs/**`, `components/**`, `pages/**`, `server/**`, `client/**` and the test folders |
| `paths.main` | `src/**`, `lib/**`, `app/**`, `apps/**`, `packages/**`, `libs/**`, `components/**`, `pages/**`, `server/**`, `client/**`, `routes/**`, `controllers/**`, `models/**`, `middleware/**`, `services/**`, `api/**`, `utils/**`, `helpers/**`, `hooks/**`, `store/**`, `features/**`, `modules/**`, and `index`/`server`/`app`/`main` files in the root (main code needs a test change) |
| `paths.test` | `**/*.{test,spec}.{js,jsx,ts,tsx,mjs,cjs}`, `**/__tests__/**`, `test/**`, `tests/**`, `e2e/**`, `cypress/**`, `playwright/**` |
| `paths.ask` | `package.json`, lockfiles, `tsconfig*.json`, `jest/vitest/vite/playwright/cypress` configs, ESLint/Prettier/Babel/webpack configs, `.nvmrc`. An edit of only the version or a text such as the description in `package.json` needs no click ([docs/06](06-guardrails-reference.md)) |
| `tests.codeExtensions` | `js`, `jsx`, `ts`, `tsx`, `mjs`, `cjs`, `vue`, `svelte` |
| `tests.disabledPatterns` | `it/test/describe.skip/.only/.todo`, `xit`, `xdescribe`, `fit`, `fdescribe`, `@ts-nocheck`, file-wide `eslint-disable` (in test files) |

Gradle differs from Maven only in the build keys (`./gradlew build`, `-x` refused). `sdlc check`
does not use these keys: it runs the task `test` of a test's Gradle project itself, for any
`stack` ([docs/09](09-check.md#which-tests-it-can-run)). See
`.agent/src/sdlc/core/Defaults.java` for the exact lists. Test links for JS name the test by its
string: `| TS-01 | src/refund/policy.test.ts#refuses a refund after day 30 |`.

**What an agent reads of `verify`.** Under an agent, all the build prints goes to a file of the run's own,
`.sdlc/logs/verify-<time>-<pid>.log`, which the agent may read and not change; the files of the newest five runs stay,
and that of a run still going. Of a log over 20 MB only the last 20 MB stay once the run is over. On a pass the agent
reads two or three lines: the command and the file, the count of the tests where the test tool prints one, and the
result. After a failure it reads a log of up to 200 lines as it is; of a longer one the first 20 lines, then up to 20
lines from between that mention an error, then the last 150 lines, and is told that older lines are not shown. The first
lines and the error lines carry their line numbers in the file as `grep -n` counts them, and show at most 200 characters
each. Colours are removed and a line of more than 500 characters keeps its start and its end. The whole screen stays
under about 10,000 characters, which is what Claude Code shows of a failing command: where it would not, the start of
the last lines gives way, and a shorter log is cut in the same way. Nothing tries to tell which test failed. In a
person's terminal, in a person's push and wherever `CI` is set to anything but `false` or nothing, the build prints as
it always did.

A failed `verify` also takes back an earlier pass of the same files, so a push does not go through on that pass.

## Guard

| Key | Default | Meaning |
| --- | --- | --- |
| `guard.requireTaskForCodeEdits` | `true` | code edits need `task start`. To do without tasks altogether, set [`workflow.enabled: false`](#workflow-on-or-off) |
| `guard.minScopeDepth` | Java `4`, Node `2` | folders a task scope must name before its first wildcard: `src/main/java/com/**` passes, `src/main/java/**` and `**/src/**` are refused by `tasks create` |
| `guard.maxFileKb` | `1024` | larger files are refused at commit |
| `guard.maxStopBlocks` | `3` | how often the Stop hook sends an agent back to run `verify` before giving the turn to you; only once where `verify` failed on the files as they are |
| `guard.unattended` | `auto` | what happens to a question of the guard ("ask"). `always` = nobody is there: every question is a refusal with its reason. `never` = a person is always there: every question stays a question (not in Codex, which cannot ask: [docs/06](06-guardrails-reference.md#a-question-when-nobody-is-there)). `auto` = the tool looks for a sign that nobody is there, see below |
| `guard.allowPlainHttp` | `false` | `true` lets the tool send tokens to an `http://` server (Jira, Confluence, Jenkins, SonarQube) that is not this machine; leave it off unless a server inside your network has no https |

**When is nobody there?** With `auto` the guard takes one of these two signs:

- `CI=true` in the environment the agent was started in. GitHub Actions
  always sets it; on another build server, look whether it is set.
- `permission_mode` is `dontAsk` in what Claude Code sends to the hook. In that mode Claude Code
  shows no question to anyone.

With no sign, a question stays a question. **A plain `claude -p`, `codex exec` or `copilot -p` gives
no documented sign.** Start it with `CI=true`, or set `guard.unattended: always`. The setting can only
make an answer stricter: it never allows anything. A wrong word
counts as `always`. Agents cannot edit it: `.agent/sdlc.yml` is a guardrail file (commit your change,
as git can put back the committed file), and a variable the agent sets in its own command does not reach the hook.

## Environment variables (`.agent/local.env` or the environment)

| Name | Used for |
| --- | --- |
| `JIRA_USER`, `JIRA_TOKEN` | Jira (Cloud: e-mail + API token; DC: empty + PAT) |
| `JIRA_BASE_URL` | API base instead of `jira.url` (scoped tokens: `https://api.atlassian.com/ex/jira/<cloudId>`) |
| `CONFLUENCE_USER`, `CONFLUENCE_TOKEN` | Confluence; Cloud falls back to the Jira user and token |
| `CONFLUENCE_BASE_URL` | API base instead of `confluence.url` (scoped tokens: `.../ex/confluence/<cloudId>/wiki`) |
| `JENKINS_USER`, `JENKINS_TOKEN` | read failed builds |
| `SONAR_TOKEN` | read the quality gate (not needed for public SonarQube Cloud projects) |
| `HTTPS_PROXY` | company proxy |
