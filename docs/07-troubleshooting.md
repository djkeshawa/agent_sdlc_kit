# 7. Troubleshooting

First run these two; they explain most problems:

```bash
java .agent/Sdlc.java doctor      # tools, tokens, connections
java .agent/Sdlc.java status      # branch, story, task, scope, loops, what the PR gate misses
```

Refusals are logged in `.sdlc/logs/guard-decisions.jsonl`; Jira/Confluence writes in
`atlassian.jsonl`; verify runs in `verify.jsonl`.

## Setup and Java

| Symptom | Cause and fix |
| --- | --- |
| `This Java has no compiler` | A JRE, not a JDK. Install a JDK 17+ and put it first on the PATH. |
| Maven: `release version 17 not supported` although Java is 21 | The JDK package lacks `lib/ct.sym` (some Linux `-headless` packages). Install the full JDK (e.g. Temurin), or use `maven.compiler.source/target` instead of `release`. |
| `Compiling .agent/src failed` | A local edit of the tool's sources broke it. `git checkout .agent/src` or fix the error shown. Where your last commit holds `.agent/src.zip` and no folder `.agent/src`, a `config apply` or `upgrade` that was stopped left a part of that folder behind: run `git checkout .agent/src.zip`, delete the folder `.agent/src`, and run the command again. |
| `SELFTEST FAILED` after editing `sdlc.yml` | Your change broke a built-in expectation (for example a protected path removed). Read the failing line; revert or adjust. |
| `error: .agent/sdlc.yml is not valid: YAML line N: ...` from a command, and `the guard failed (...). Ask a human to fix .agent/sdlc.yml at line N` with the same words on every tool call | The rules file has a mistake on the line named: a `[list]` or `{map}` that does not close on the line it opens on (write `projectKeys: [PAY, OPS]` on one line), wrong indentation, a line that is not `key: value`, a key twice, a tab in the indentation, an anchor or alias (`&a`, `*a`), a line that ends in a carriage return alone. The YAML the kit reads is in [docs/03](03-configuration.md#the-yaml-the-kit-reads). Fix that line. `.agent/org.yml` is named in the same way. Until the file is valid, commands that read the rules stop with exit 3, the guard refuses every tool call, and the git hooks stop commits and pushes. `help` still prints its usage, and `check --pr-report` still runs: it reads the rules of the base branch, not the checkout's. |
| `run this from inside the repository` | Run `java .agent/Sdlc.java` from the repository root (or below it). |
| ``--require-aproval is not an option of `check`, so nothing ran. Its options: ...``, ``--base=main is not read``, ``--comment takes no value, so `PAY-1` after it is not read`` | The command does not read that option, so it did nothing and ended with exit 3. Fix the spelling to one the line names, write a value as a word of its own (`--base main`), and put a word such as a story key before a flag (`retro PAY-1 --comment`). An option written with one dash (`-require-approval`), or with a long dash that a page or a chat put in place of the two (`–require-approval`, copied from Confluence, Jira or Slack), is refused the same way: type the two plain dashes again. Older kits dropped such an option without a word, so a script with a typo in an option fails after an upgrade where it passed before. |
| `the guard (.agent/bin/sdlc) was not found` | The agent was started outside the repository, or its shell is in another git repository. Start it from the repository root. After a kit update, run `java .agent/Sdlc.java config apply` so Claude Code and Codex get the current hook commands (`doctor` says when they are old). |
| `the guard itself failed (exit N)` | The guard could not run: no Java on the PATH, or the sources under `.agent/src` do not compile (after a bad merge). Run the command that the message names and read the error: `java .agent/Sdlc.java selftest`, or `setup` where the hooks start from the one file with all classes, which `setup` makes again. Tool calls are refused until it works. |
| `the guard could not decide within 20 s` | A git command the guard asked hung (a credential prompt, a network drive). Run `git status` in a terminal to see what git waits for. |
| `refusing to send a token to ... without encryption` | `jira.url`, `confluence.url`, `ci.jenkins.url` or `ci.sonar.url` starts with `http://`. Use the `https://` address; only for a server without https set `guard.allowPlainHttp: true`. |
| `the server redirects to ...` | The address in `.agent/sdlc.yml` is not the one the server answers on (an old host name, `http` instead of `https`, a missing `/wiki`). Put the address from the message there. The tool does not follow a redirect with your token. |

## Jira and Confluence

| Symptom | Cause and fix |
| --- | --- |
| `401 ... a scoped token lacks this scope (server says: Unauthorized; scope does not match)` | A scoped token used against the wrong site, or without a needed scope. Scoped tokens are tied to one site and must go through `https://api.atlassian.com/ex/jira/<cloudId>` (`JIRA_BASE_URL`) and `.../ex/confluence/<cloudId>/wiki` (`CONFLUENCE_BASE_URL`). Get the cloud id from `https://<site>.atlassian.net/_edge/tenant_info`. Scopes: [docs/02 step 4](02-setup.md#step-4-tokens-in-agentlocalenv). |
| `doctor`: Jira login works only through the project | The token has no `read:me` scope. Fine: the tool does not need it. |
| `403 ... (server says: Tenant is restricted: suspended-inactivity)` | The Atlassian product was suspended for inactivity. An org admin reactivates it at admin.atlassian.com; until then nothing works through the API. |
| `403 Forbidden` otherwise | The token's user lacks permission (project, space, or create pages). |
| `404 Not Found` | Wrong key or id, or the base URL: Confluence Cloud ends in `/wiki`. |
| Confluence on another site than Jira | Set `confluence.url` to that site and `CONFLUENCE_USER` / `CONFLUENCE_TOKEN` (a Jira token does not cover another site). |
| `PKIX path building failed` / TLS not trusted | Your company inspects TLS. Import the company root CA into the JDK's trust store (`keytool -importcert -cacerts -alias company-root -file root.crt`), or ask IT for the JDK they provide. |
| `cannot reach ...` | Proxy or VPN. Set `HTTPS_PROXY` in `.agent/local.env`. |
| `docs find` does not list a page you just created | Confluence search indexes new pages after a short delay (we measured 30-60 s). The tool finds its **own** test design and LLD by exact title, without search; other pages appear after indexing. |
| `approval check`: `no approval comment yet` right after posting | Jira can take a few seconds to return a new comment. Run it again. |
| `approves another version of the page (now v2)` | The page was edited after the line was printed. Get a new line: `approval line KEY lld`, approve again. |
| `comment ... was edited; post a fresh one` | Edited comments never count. Post a new comment. |
| `not in gates.approvers.lld` | The author is not in the approvers list. Add their account id, or have a listed person approve. |
| Approval comment ignored | Bot comments (`gates.botAccounts`, or containing `[sdlc-bot]`) never count. Pasting the line inside a code block is fine. |
| `the LLD has no work breakdown` | The LLD needs a ```` ```yaml ```` block starting with `# sdlc-tasks` (see `.agent/templates/lld.md`). |
| `scope 'src/**' is too broad` | Narrow the task's scope in the LLD: name at least `guard.minScopeDepth` folders before the first wildcard (Java 4: `src/main/java/com/acme/refund/**`; Node 2: `src/refund/**`). |
| `T1: scope 'src/tariff.ts (new file)' ends with a note in brackets` | A scope line is a path or a glob and nothing more. Remove the note from the LLD's `# sdlc-tasks` block and publish again. A real folder whose name ends that way is written with `/**` behind it (`docs/old (v1)/**`). |
| `scenario id(s) the trace and the gates cannot read: TS-08b` | A scenario id is `TS-` and digits only. Give the scenario the next free number (e.g. `TS-09`) in the test design and publish again. |
| `the person who saved this version of the page cannot approve it` | Four eyes: someone other than the page's last author approves. A team of one sets `gates.allowSelfApproval: true`. |
| `VERIFY REFUSED: MAVEN_OPTS passes -DskipTests to the build` | A variable in your terminal switches checks off. `unset MAVEN_OPTS` (or the variable named) and run `verify` again. |
| An agent is asked to approve `python3 x.py` / `sh x.sh` / `npx <pkg>` | The file is not committed (or the package is not installed), so nobody has reviewed what it runs. Read it, then approve, or commit the script first. In Codex, which cannot ask, this is a refusal: run it yourself or commit it first. |
| `Nothing created under PAY-9: [T1] has 2 children of PAY-9: ...` | Two Jira children start with `[T1]`, for example an old closed one. Take `[T1]` out of the summary of the one that is not the task, then run `tasks create` again. |
| `Pull request #7 could not be read with gh` | `sync` finds the story's pull request by its number, also after its branch is gone. Check `gh auth status` and that `gh pr view 7` works here. |
| `Jira is busy (429) ... The tool waited ... and stops here` | Jira limits how many calls it takes. The tool waits as long as Jira asks, at most 60 s in one command (5 s in a hook), or tries three times when Jira names no time. Run the same command again later: what is done is not done twice. |
| `Jira gave no answer to the comment on PAY-9, and it cannot be read whether it is there` | Jira or the way to it broke down while the tool was writing. Look at the issue. What `sync` writes itself, the next `sync` looks for and writes if it is missing. |
| `An earlier run began to create [T1] and got no answer from Jira` | The create timed out or got a 408 or 5xx, so it may have worked while Jira's search lags behind it. Look at the story's children in Jira. If `[T1]` is there, run again a little later; if not, run `tasks create PAY-9 --create-anyway`. |
| `[T1] was created before as PAY-12, which Jira does not have` | The key this workspace recorded is gone, or now under another parent or summary. Check Jira; to create the task again, run with `--create-anyway`. |
| `CONFLICT: [T1] has 2 children of PAY-9: ...` | Another workspace created the same task, in the same moment or while Jira's search lagged. Keep the lower number: a person closes the other issue and takes `[T1]` out of its summary. A workspace that recorded the other key keeps using it for its own progress until then, and says so. |
| `PAY-9 is 'Blocked' in Jira, set by ... The kit did not set that and leaves it` | A person chose this status, so the kit does not move the issue. Move it in Jira to the status that the message names when the work can go on. If work may start from this status, add it to `jira.statuses.ready`. |
| `PAY-9 was moved back from 'In Review' to 'In Progress' in Jira by ...` | A person sent the work back, so the kit does not move the issue forward again. Move it to In Review in Jira when it is ready: after a new commit with a green CI, one comment in Jira and `status` say so. |
| `PAY-9 was not moved: Jira offers no move from 'To Do' to 'In Progress'. It offers: ...` | The status has another name (set `jira.statuses.*`), a step lies between (a person makes that move), or the bot account may not make this move. |
| `Still not moved in Jira: ...` | The same, seen again by a later `sync`. |
| `NOT CHECKED: ... could not be checked (...)` from `approval check`, `docs publish` or `tasks create` | Jira or Confluence did not answer, so the tool does not know whether the ticket takes one page. It does not mean the full route. Try again when the server answers; the brackets hold its error. |
| `The LLD changed since the tasks were created` | Re-approve the new version, then `tasks create STORY` again. |
| `the LLD of PAY-9 is at v2, but its tasks were made from v1` | The same, seen by the pull request gate or `check-pr`. After `tasks create`, bring the change in line with v2 and review it. |
| `the page changed to v2 after the last review` | The code was reviewed against the old page. Fix what the new page changes, then review; if nothing changes in the code, review the same commit again. |
| `REFUSED: PAY-9 used its time budget` | The story's `loops.time.maxMinutes` is spent. A person decides: review what is done, then raise the budget in `.agent/sdlc.yml`, or take over. |
| `REFUSED: the time budget of PAY-9 cannot be read: ...` | The start time in `.sdlc/PAY-9/state.json` (`timeBudget.startedAt`) is not a time, lies in the future (the clock was set back), is missing after a task started (the budget was set mid-story), or the file is not valid JSON. A person writes the real start, as `"startedAt": "2026-12-09T09:00:00Z"`, or sets `loops.time.maxMinutes: 0`. |

## Hooks and agents

| Symptom | Cause and fix |
| --- | --- |
| Nothing is refused in the hook test | [docs/02 step 8](02-setup.md#step-8-the-hook-test): Copilot policy, trusted folder, hooks setting, then run the hook by hand. |
| `Refused: no active task` | Code edits need `java .agent/Sdlc.java task start <TASK>` (after the LLD is approved, the test design too while `gates.testDesign` is `required`, and `tasks create` ran). |
| `outside the scope of task ...` | The task's scope does not include the file. If the work really needs it, the agent publishes a new LLD version whose task scope names the file and asks for its approval once (also after a person's review that asks for a change in another file). Files of `paths.doc` (default `docs/**`, `README.md`, `CHANGELOG.md`) need no scope. |
| `the guard failed (unknown stack 'x' in .agent/sdlc.yml ...). Ask a human to fix .agent/sdlc.yml` | `stack:` names a stack the kit does not know. Write `java-maven`, `java-gradle` or `node` in the file named (`.agent/org.yml` when only that file names the stack). |
| `the guard failed (stack in .agent/sdlc.yml must be one name ...). Ask a human to fix .agent/sdlc.yml` | `stack:` is a list or a map, or the file has `stack+:`. Write `stack:` and one of `java-maven`, `java-gradle` or `node`. The same holds in `.agent/org.yml`, even where `sdlc.yml` names the stack; the message names the file to fix. |
| `.agent/sdlc.yml at the tip of the base branch origin/main is not valid: it is not UTF-8 text` | The rules on the base branch were saved in another encoding, such as Latin-1. Save the file as UTF-8 and merge that to the base branch first. |
| `the guard failed (...). Ask a human to run: java .agent/Sdlc.java selftest` on every tool call | The tool crashed and fails closed. A human runs `java .agent/Sdlc.java selftest` and fixes the cause. Where it asks for `setup`, a class could not be loaded, as from a damaged file in `.agent/.build`: `java .agent/Sdlc.java setup` makes that file again. |
| The agent keeps being sent back to run verify | The Stop hook: code, or a file of `paths.ask` such as `pom.xml`, changed since the last passing build. Run `verify`; after `guard.maxStopBlocks` attempts the turn goes back to you, and after one where `verify` failed on the files as they are. With `workflow.enabled: false` a run of all the project's own tests (`npm test`) is enough here |
| Claude Code / Codex ignore the guardrails | `tools` in `sdlc.yml` lacks the tool, or `config apply` was not run. Codex: trust the project and hooks when it asks (again after `hooks.json` changes). Debug: `touch .sdlc/hook-debug`, then read `.sdlc/logs/hook-payloads.jsonl`. |
| Codex: `failed to load skill ...: invalid YAML` | Codex parses skill front matter strictly. Quote descriptions that contain `: ` and double an apostrophe inside single quotes (`'the team''s LLD'`) in the `.github` source, then `config apply`. |
| `config apply`: `.github/agents/x.agent.md: name '...' is not a name: ...` or `... holds a line break or a control character` | With `claude` or `codex` in `tools`, the `name:` (or `agent:`) of an agent or a prompt becomes a file name and a line of front matter. Write it as the kit's own: lower-case letters, digits and single hyphens, starting with a letter, at most 64 characters. Keep a description, an argument hint and `agents.<name>.model` on one line. Fix the file the message names, then `config apply` again; it wrote nothing. |
| `config apply`, `setup` or `upgrade`: `... is a link: the kit reads its sources and writes its copies only as files of the repository itself ...`, or `... is not a file (a folder?)`, or `... is not a folder` | A link (for example a skill's `SKILL.md` that leads to `.agent/local.env`, or a `.claude` that leads out of the repository) would put a file from elsewhere into a copy you commit, or write the copies elsewhere. Replace the link the message names by the file or folder itself, or remove it; for a folder named `x.agent.md` or `x.prompt.md`, or a folder or file where the kit writes (a folder `.vscode/mcp.json`, a file `.codex`), rename or move it. Nothing was written. A `CLAUDE.md` that is a link is not refused: it is left as it is. |
| `upgrade`: `Upgrade would replace N file(s) whose text here is not in the last commit, so it would be lost: ...` (exit 3) | The files it names hold an edit that is not committed, or git does not track them. `upgrade` would put the kit's text in their place, and nothing would keep yours. Commit them, then run `upgrade` again: `git diff` then shows what it replaced. With `... but git cannot read this folder as a repository (...)`, the project is not in git: run `git init`, commit, then `upgrade`. Nothing was written. |
| `upgrade` ends with `Your own edits were in N of the replaced texts ...` or `Upgrade has no record yet of the texts the kit shipped before ...` | Not an error: the kit's text is in place, and the last commit still holds yours. For each file named, `git diff HEAD -- FILE` shows the lines that went; `git restore -p --source=HEAD -- FILE` asks per part whether to take it back. Then review and commit. The second message comes at the first upgrade that records the kit's texts in `.agent/kit.version`, or when that file is not as `upgrade` wrote it. |
| `.agent/src`, or some agents, prompts or skills under `.github`, are gone and there is a `.agent/src.zip` | With `workflow.enabled: false` the kit packs what the project does not use: [what the project holds](03-configuration.md#what-the-project-holds-with-false). `config apply` brings files back after a change of `tools`, `stack` or `workflow.enabled` |
| A branch `work/<date>-....` appeared, or one is gone again | A Claude Code session without the workflow [gets a branch of its own](03-configuration.md#the-branch-of-a-session); an unused one is deleted. `git.sessionBranch: false` switches it off |
| `[sdlc] verify not run: it did not finish within N s before` | The build is slower than `build.commitVerifySeconds`, so an agent's commits do not wait for it; the push runs it. Raise the time, or make the build quicker and run `java .agent/Sdlc.java verify` once |
| `upgrade`: `Upgrade would replace what .agent/src.zip holds, and the file is not in the last commit as it is` | Commit `.agent/src.zip` (or restore it: `git restore -- .agent/src.zip`), then run `upgrade` again |
| Codex: `hook: Stop Failed` / `SessionStart Failed` | Hooks generated by an older kit print the Copilot output shape. Update `.agent/src` and run `config apply` (hooks then run with `--for codex`). |
| `NOT RECORDED: REVIEWED_COMMIT ... is not the current HEAD` | The reviewer reviewed an older commit. Review HEAD. |
| `NOT RECORDED: the report is identical to round N of TASK` | A copied report. Each round is a fresh review. |
| `NOT RECORDED: a finding blocks only when it was reproduced ...` | A BLOCKING finding has no `repro:`. Run the command that shows the problem and add `repro: <command> -> <what it printed>`, or mark the finding ADVISORY. |
| `NOT RECORDED: a finding blocks only when it cites ...` | A BLOCKING finding names no acceptance criterion, scenario or defect class, or only a rule (`cites P-03`). If something is broken, say what, on the same line as the finding: `cites TS-02` or `cites correctness, P-03`. If it is only design or style, mark the finding ADVISORY. The refused report used up no round. |
| `STOP: TASK cannot go on: ...` / `REFUSED: TASK cannot go on: ...`, with a finding that is back or a number that does not fall | The review loop makes no progress: a blocking finding came back, or a round found no fewer than the one before. Decide what to do with the findings and tell the agent. It commits your words as one line in `docs/agent/review-decisions/<STORY>.md`; then one more round may run. The line must be new and must not start with `#`: a heading, a comment, a moved line or other white space does not count. |
| `TASK cannot go on: N review round(s) recorded, loops.review.max is M` | Look at the last report in `.sdlc/<STORY>/rounds/`. Then raise `loops.review.max`, or finish the work and open the pull request yourself. |
| `NOT RECORDED: no task of STORY is started or approved` | A review of the story covers its started and approved tasks. Start a task first. |
| `NOT RECORDED: REVIEWED_COMMIT ... is the same commit as review round N` | Round N already reviewed this commit. Commit the fix for its findings, then review again. If a person accepted a finding or said it is no defect, nothing changes in the code: the agent writes their decision as one line in `docs/agent/review-decisions/<STORY>.md` and commits it, and the next round reviews that commit. That round counts against `loops.review.max`: after the last round the line is still committed and the agent hands over (a person opens the pull request or raises the max). The refused report used up no round. |
| `NOT RECORDED: QA round N was already recorded for this commit` / `Not recorded: CI round N was already recorded for this commit` | A failed round for a commit that already had one. Commit (QA) or review and push (CI) the fix, then run it again. It used up no round. |
| `the pull request gate is not met yet` | The list says what is missing (reviews, QA at HEAD, uncommitted files, verify, policy). After a rebase, every commit is new: review and QA again. |
| `this branch has an open pull request: every fix is reviewed before it is pushed` | Run the reviewer on the fix commit, `verify`, then push. |
| `Changed code is outside the allowed paths of PAY-9's tasks: [...]` | Code outside every task's scope is in the branch. Move it to its own story, or change the LLD and re-approve. Guardrail files are exempt here (CODEOWNERS reviews them). |

## Git hooks

| Symptom | Cause and fix |
| --- | --- |
| Hooks do not run at all | `git config core.hooksPath` must be `.githooks`: run `java .agent/Sdlc.java setup` once per clone. |
| `Commit subject ... must look like: feat(PAY-123): ...` | `type(KEY-123): summary` with a key from `jira.projectKeys`. With a team's own `git.commitPattern` that the example does not fit, the hook prints `must match git.commitPattern <rule>`: write the subject as that rule asks. |
| `Possible secret` false positive | The message names the file and the key of the line, and never a part of the value: `git diff --cached` shows the line. Add the comment `guard:allow-secret` on that line, and tell a reviewer why. JSON has no comments: put a second entry on the line, `"password": "...", "note": "guard:allow-secret"`. |
| `Pre-commit command failed` | Your `build.preCommit` (e.g. Spotless) failed: `./mvnw spotless:apply`. |
| `The build read files that are not in commit ... as they are on disk` | `verify` builds the files on your disk, and the push sends a commit. A new class you did not `git add`, or an edit you did not commit, makes the build pass here and fail in CI. Commit the named files, or put them aside with `git stash -u` and run `verify`. A file git does not track that a build, an editor or the system writes (`.DS_Store`, `A.java~`) does not belong in git: name it in `.gitignore`, or in `verify.ignore`. |
| `The build ran on the files that are checked out, not on commit ...` | You push another branch or an older commit (`git push origin other-branch`, `git push --all`), and `verify` builds only what is checked out. Switch to that branch, run `verify` there and push it from there. |
| `It is not known whether the build read the files of commit ...` | `git diff` or `git ls-files` failed, so the hook cannot compare the commit with your disk. The message names git's own reason, for example a filter of `.gitattributes` (Git LFS) that is not installed here. Repair that and push again. |
| `VERIFY REFUSED: git could not list or read all files of the project` | Without the list of files nobody knows what the build reads. `git ls-files -s` shows what is wrong, such as a damaged index. If it works, `git hash-object` hangs on a file: a link to a pipe or a device, or a slow disk. |
| `files changed while the build ran` at every run | The build writes a file that counts as source. Name it in `.gitignore` if git does not track it, else in `verify.ignore`. |
| pre-push runs the whole build | The files are not verified yet; `verify` first, or let the hook run it. |
| `Base origin/develop is missing locally` | `git fetch origin`. |

## CI

| Symptom | Cause and fix |
| --- | --- |
| `No checks reported on PR` | Jenkins does not build PRs or does not report status to GitHub ([docs/05](05-ci-jenkins-sonar.md)). |
| `gh pr checks failed` / `gh pr view failed` | `gh` older than 2.40 or not logged in: `gh auth status`. |
| `RESULT: NOT KNOWN` | The checks are not known to be green: some have not ended, none is reported, they are of another commit than your local HEAD, or SonarQube's quality gate could not be read. The line names the next step. For SonarQube the line `(SonarQube: ...)` above it names the cause; without SonarQube, or with a Community Build, set `ci.sonar.url` to `""`. |
| Digest says "Set JENKINS_USER and JENKINS_TOKEN" | Add a Jenkins API token to `local.env` to see failed tests and log lines. |
| `(SonarQube: 401 ...)` | `SONAR_TOKEN` missing or expired, or the project is private. |
| Every PR fails the Sonar gate on coverage | No coverage report: JaCoCo for Maven ([docs/05](05-ci-jenkins-sonar.md#54-maven-quality-plugins)); for Node run tests with coverage to `coverage/lcov.info` and set `sonar.javascript.lcov.reportPaths` ([docs/05](05-ci-jenkins-sonar.md#55-node--typescript-quality-setup)). |
| CI digest shows the failed Sonar gate but no "Files with uncovered new lines" | Kit versions before November 2026 sorted SonarQube's new-code metrics without `metricPeriodSort` and read only `period.value`; SonarQube Cloud returned nothing. Update `.agent/src`. |
| Node: CI digest shows no failed test names | The runner writes no JUnit XML. Vitest: `reporters: ["default", "junit"]`; Jest: `jest-junit` (`snippets/node-quality.md`). |
| `trace`: test 'refuses ...' not found in a `.ts` file | JS test links use the exact string in `it(...)` / `test(...)`, after the `#`. |
| `node -e` / `python -c` asks for approval | Inline code cannot be checked by the guard. Approve only after reading it, or put the code in a script file. |
| `check-pr` in Jenkins: `Branch '' matches the naming rule` fails | Old kit version: the tool now reads `CHANGE_BRANCH` (Jenkins) or `GITHUB_HEAD_REF` when HEAD is detached. Update `.agent/src`. |
| SonarQube Cloud shows two projects for the repo | The GitHub app imported it with automatic analysis. Delete that one or turn automatic analysis off. |

## Resetting local state

`.sdlc/` holds the local workflow state (current story and task, rounds, pulled sources, drafts,
logs). It is git-ignored and protected from agents. To start a story over locally:

```bash
rm -rf .sdlc/PAY-100 .sdlc/current.json .sdlc/verify.json
```

Jira tickets and Confluence pages stay; `tasks create` finds the existing sub-tasks again.
