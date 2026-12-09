# 5. CI: Jenkins, SonarQube and GitHub

The kit does **not** replace or change your CI. It reads it: the PR's checks from GitHub, the
failed build from Jenkins, and the quality gate from SonarQube, and turns them into a digest the
ci-fixer agent works from. This page lists what your CI must provide, then the parts that make
`./mvnw verify` and the gate strong enough to trust. One workflow of GitHub Actions comes with the
kit, the advisory report on a pull request; it does nothing until you set it up (5.7).

## 5.1 What the kit reads

| Source | Call | Used for |
| --- | --- | --- |
| GitHub | `gh pr view`, `gh pr checks <pr> --json name,state,bucket,link,description` | which checks ran on the PR, pending / pass / fail |
| Jenkins | `<build>/testReport/api/json`, `<build>/consoleText` (with `JENKINS_USER` / `JENKINS_TOKEN`) | failed tests with their error, the first failing stage, the error lines of the log |
| SonarQube | `api/qualitygates/project_status`, `api/issues/search`, `api/measures/component_tree` with `pullRequest=<n>` (`SONAR_TOKEN`; none for public SonarQube Cloud projects) | failed gate conditions, new issues with file and line, files with uncovered new lines |

A check is treated as Jenkins when its link starts with `ci.jenkins.url` or contains `/job/`. The Jenkins token is sent only when the link has the same scheme, host and port as `ci.jenkins.url` (anyone who can report a status on the PR sets these links); for other links the digest shows the link without reading the log.
Status links like `.../job/payments/job/PR-12/5/display/redirect` are understood.

## 5.2 What Jenkins must do

1. **Build every pull request into your base branch** and report the result to GitHub as a
   commit status or check, linking to the build. The usual way: a **Multibranch Pipeline** job
   with the **GitHub Branch Source** plugin and a GitHub App credential. It reports the context
   `continuous-integration/jenkins/pr-merge`.
2. Run the same build developers run (`./mvnw -B -ntp verify`) and publish JUnit results
   (`junit 'target/surefire-reports/*.xml'`), so the kit can list failed tests by name.
3. Run the SonarQube analysis **as a PR analysis** and fail the build when the gate fails.
4. Optional but recommended: run the kit's PR policy, so the branch, commit and secret rules
   hold, and the disabled-test check runs, even for someone who skipped the git hooks. That check
   reads the lines a pull request adds for the usual ways of switching a test off: it catches
   mistakes and plain attempts, not an author set on hiding one. The guard is a test run:
   `sdlc check` reports every test that ran before the change and does not run now.

A minimal `Jenkinsfile` with these stages (adapt it to yours; the kit does not ship one):

```groovy
pipeline {
    agent any
    options { timeout(time: 30, unit: 'MINUTES') }
    stages {
        stage('Policy') {
            when { changeRequest() }
            steps {
                sh 'git fetch --no-tags origin "+refs/heads/$CHANGE_TARGET:refs/remotes/origin/$CHANGE_TARGET"'
                sh 'java .agent/Sdlc.java check-pr --title "$CHANGE_TITLE"'
            }
        }
        stage('Build and test') {
            steps { sh './mvnw -B -ntp verify' }
            post { always { junit allowEmptyResults: true, testResults: 'target/surefire-reports/*.xml,target/failsafe-reports/*.xml' } }
        }
        stage('SonarQube') {
            steps {
                withSonarQubeEnv('SonarQube') {      // the server name in Manage Jenkins -> System
                    sh './mvnw -B -ntp sonar:sonar'  // PR parameters come from the branch source
                }
                timeout(time: 10, unit: 'MINUTES') { waitForQualityGate abortPipeline: true }
            }
        }
    }
}
```

Jenkins checks the PR out on a detached HEAD; the tool then takes the branch name from
`CHANGE_BRANCH` (set by Multibranch for PRs; `GITHUB_HEAD_REF` on GitHub Actions).

**What `check-pr` trusts in a pull request build.** A pull request can change every file in its
own checkout, so in CI the tool does not take its rules from there:

| Input | Where it comes from |
| --- | --- |
| The base branch | The CI event: `CHANGE_TARGET` (Jenkins), `GITHUB_BASE_REF` (GitHub Actions), or `SDLC_BASE_BRANCH` if you set it. Not `delivery.baseBranch` of the checkout |
| The rules (`.agent/sdlc.yml`, `.agent/org.yml`) | The tip of that base branch, read from git. A change to the rules takes effect after it is merged |
| Acceptance test locks | The base branch: a lock cannot be removed or re-hashed, and a test the base branch locked after your branch was made cannot be changed. The one exception: QE's own pull request, holding only lock files and their tests, may lock a test again with new content |
| The contract allowance (`docs/agent/contracts/<STORY>.json`) | The tip of the base branch. An allowance is merged first, in a pull request of its own that architects review; the copy in the pull request that changes the contract is not used |
| The story | `check-pr --story <KEY>` when you pass it; else the key in the branch name, with a warning, because the author chooses that name |
| Local state (`.sdlc/`) | Not read. A pull request that commits files under `.sdlc/` fails |
| The diff | Read as text whatever `.gitattributes` says, with file names exactly as git holds them. A checkout with no commit in common with the base branch (a shallow clone) fails; it does not pass on an empty diff |

On a developer's machine none of these variables is set and the checkout's own rules apply, as
before.

Fetch enough history for the check: it needs the commit where the branch left the base branch.

Two exceptions exist, and only the pipeline can grant them. Both are environment variables,
never files: what a pull request can write must not grant that pull request an exception. Set
them from something the author cannot edit, for example a label only maintainers may apply.

| Variable | What it allows |
| --- | --- |
| `SDLC_FIRST_INSTALLATION=true` | The base branch has no `.agent/sdlc.yml` yet (the pull request that installs the kit). Without the variable the check fails: the only rules at hand would be the pull request's own. With it, those rules are used and a warning says so |
| `SDLC_LOCKS_REMOVABLE=PAY-101,PAY-102` | The test locks of these stories may be removed (a retired feature). Without it, removing a lock fails, also in a pull request that holds only lock files and their tests: with the lock gone, the test could be deleted in the same pull request |

This is half of the boundary. Two more things are the pull request's own and cannot be fixed
inside the tool: the pipeline definition (this `Jenkinsfile`) and the tool's code (`.agent/`).
A pull request that edits either is judged by its own edit, so CODEOWNERS review of `.agent/`
and the `Jenkinsfile` stays necessary until the check runs from a pinned image in a pipeline
defined outside the repository ([proposal 02](proposals/02-mandate-direction.md), section 6.3).

`waitForQualityGate` needs a SonarQube webhook to `https://<jenkins>/sonarqube-webhook/` (with
the slash). For **SonarQube Cloud** with the scanner CLI, `-Dsonar.qualitygate.wait=true`
replaces the webhook, and the PR parameters are `sonar.pullrequest.key`, `.branch` and `.base`.

**A Jenkins that GitHub cannot reach** (on a laptop, behind a firewall): something else must
start the builds and report the status. The kit's real-services test did it with a small host
script: send the commit snapshot to Jenkins, trigger a parameterised job through its API, wait,
then `gh api repos/<owner>/<repo>/statuses/<sha> -f state=success|failure -f
context=continuous-integration/jenkins/pr-merge -f target_url=<build>/display/redirect`.

Developers need a Jenkins **API token** (read access to the job) in `.agent/local.env` so the
kit can read failed builds; without it the digest says "open the build" and links it.

## 5.3 SonarQube

- **Edition.** PR analysis needs SonarQube **Developer Edition or higher, or SonarQube Cloud**.
  Community Build analyses one branch only; then the gate judges `develop` after the merge, which
  is weaker, and the CI loop sees only Jenkins.
- **New code.** Project Settings -> New Code -> **Reference branch: develop**, so "new code"
  means what the PR changes.
- **Quality gate** on new code: coverage < 80% fails, duplicated lines > 3% fails,
  maintainability / reliability / security rating worse than A fails, security hotspots reviewed
  < 100% fails ("Sonar way" is close). Do not turn rules off to make agents pass; the
  `sonar-fixes` skill tells them how to fix the common ones.
- **Coverage** comes from JaCoCo's `target/site/jacoco/jacoco.xml` (5.4), or for Node from
  `coverage/lcov.info` (`sonar.javascript.lcov.reportPaths`, 5.5). Without it, coverage
  on new code is 0% and every PR fails the gate.
- **SonarQube Cloud:** turn **automatic analysis off** for a project analysed by CI. If the
  SonarQube Cloud GitHub app is installed for all repositories, it may import a new repository
  into a second project with automatic analysis; delete or disable that one.
- Developers: install **SonarQube for IDE** (recommended by `.vscode/extensions.json`), so
  issues show up before the PR.

## 5.4 Maven quality plugins

`./mvnw verify` decides "done" on your machine (`sdlc verify`, the Stop hook, the pre-push hook)
and in Jenkins. Merge `snippets/pom-quality-plugins.xml` into your `pom.xml`, **one plugin at a
time**, running `./mvnw -B -ntp verify` after each (fix a red build first: agents cannot be held
to a gate that is already broken):

1. **Enforcer**: right Java and Maven versions.
2. **Surefire + Failsafe**: unit tests `*Test`, integration tests `*IT`.
3. **JaCoCo**: the coverage report for SonarQube. Keep `@{argLine}` in front of any `argLine`.
4. **Spotless** with `ratchetFrom origin/develop`: formatting of changed files only, no
   big-bang reformat. Put `./mvnw -B -ntp -q spotless:check` in `build.preCommit`.
5. **SpotBugs** at threshold High: real bugs only (exclude existing ones on legacy code).
6. **ArchUnit**: copy `snippets/ArchitectureRulesTest.java` into your test sources and adapt
   the packages.

Multi-module: put them in the parent `pom.xml`. A company parent POM that already manages a
plugin wins; add only what is missing. Coverage is enforced by the SonarQube gate on new code
(recommended) or, for new projects, by the commented `jacoco:check` execution in the snippet.

## 5.5 Node / TypeScript quality setup

`snippets/node-quality.md` is the Node counterpart of the Maven plugins, tested together on a
TypeScript project: `lint` / `test` / `build` scripts for `sdlc verify`, a Vitest config that
writes `reports/junit.xml` (so Jenkins and the CI digest list failed tests by name) and
`coverage/lcov.info` (for SonarQube), an ESLint flat config whose rules back the
`js-coding-standards` skill (no `any`, no floating promises, `===`, no `console`), the
`sonar-project.properties` lines, and the Jenkins stage. Agents follow the `js-coding-standards`
and `js-testing` skills (rule ids `JS-..`, `JST-..`).

## 5.6 GitHub: branch protection and CODEOWNERS

This is the layer nobody can switch off on a laptop. Needs repository admin.

1. A team for guardrail reviews (e.g. `payments-leads`) with Write access; put it in
   `.github/CODEOWNERS` instead of `@your-org/tech-leads`.
2. Settings -> Rules -> Rulesets -> **New branch ruleset** (older GHES: Branches -> Add rule),
   active, empty bypass list, targets `develop` and `main` (and `release/*`):
   - Restrict deletions; block force pushes.
   - Require a pull request: 1 approval (2 for critical services), dismiss stale approvals,
     **require review from Code Owners**, require approval of the most recent push, require
     conversation resolution.
   - Require status checks: `continuous-integration/jenkins/pr-merge` (it appears after the
     first PR build), branches up to date.
3. Settings -> General -> Pull Requests: your merge method (squash keeps the PR title, which
   names the Jira key, as the commit subject); automatically delete head branches.

Check: a direct push to `develop` is refused (locally by the pre-push hook, on GitHub even with
`--no-verify`); a PR that changes `.agent/sdlc.yml` requests the tech leads; a red build
disables the merge button.

GitHub Enterprise Server: everything exists on 3.10+ (rulesets) or as classic branch
protection; `gh auth login --hostname github.yourcompany.com`; set `github.host` in `sdlc.yml`.

## 5.7 GitHub Actions: the advisory report on a pull request

The kit installs one workflow, `.github/workflows/sdlc-pr-report.yml`. On every pull request it
runs `sdlc check --pr-report` ([docs/09](09-check.md#report-on-a-pull-request)) and puts the
report in the summary of the workflow run. The report is advisory: its job does not fail when
the report finds a problem or cannot be made, and it blocks no merge. (The `tests` job fails when your
tests fail, as any test run does.) Until you set its image (below), the workflow runs nothing of yours:
the tests are not run, and the summary says that the image is not set. If you do not want the
report, delete the file.

### The two jobs

| Job | What it does | What it may not do |
| --- | --- | --- |
| `tests` | Checks out the pull request, runs your test command, and keeps the JUnit XML reports as an artifact of the run, also when tests fail | It gets no secret, a token that can only read, and no credential is left in the checkout |
| `report` | Runs after `tests`, also when that failed. First fetches the host's record of the pull request: the pull request, its reviews, its events and who wrote each commit (below). Then checks out the whole history, fetches the reports into a folder outside the checkout, and runs the tool from the image named in `SDLC_IMAGE`, pinned by digest. The checkout is mounted read-only, the container has no network, and the tool gets only the base branch (`GITHUB_BASE_REF`), the pull request's text (`SDLC_PR_BODY`) and the host's files, mounted read-only. The report goes to a file outside the checkout and then into the summary | It runs nothing of the repository: no build, no test, no script, no action of the checkout, and no image built from it. Its token can read the code and the pull requests, and only its first step holds it |

Why two jobs: the first job runs the pull request's own code. That code can write any test
result and read anything the job holds, so the job holds nothing worth taking. The second job
makes the report only from what the pull request cannot change while it runs: git objects, the
rules and the mandate as they are at the tip of the base branch, and a tool from an image that
was built elsewhere. It reads the first job's reports only as data. The test results in the
report still come from the candidate's own build, and the report says so on each line that uses
them.

When the tool fails (for example the base branch is not in the checkout), the summary says
`no report`, with the tool's exit code, and the log of the step "Write the report" says why.

### What the report job fetches from the host

The report says whether a review on GitHub approved the mandate
([docs/09](09-check.md#reviews-from-the-code-host) has the rule). For that it needs GitHub's own
record of the pull request. The first step of `report`, "Fetch the reviews from the host", asks
for four files with `gh api` and writes them to `$RUNNER_TEMP/sdlc-host`:

| File | The call | Passed as |
| --- | --- | --- |
| `pull.json` | `gh api repos/{repo}/pulls/{n}` | `--pull` |
| `reviews.json` | `gh api --paginate --slurp "repos/{repo}/pulls/{n}/reviews?per_page=100"` | `--reviews` |
| `events.json` | `gh api --paginate --slurp "repos/{repo}/issues/{n}/events?per_page=100"` | `--events` |
| `commits.json` | one GraphQL query, `gh api graphql --paginate --slurp`, of the pull request's commits, 100 a page, each with its `oid`, its `authors(first: 100)` (author and co-authors) and its `committer`; `jq` makes one list of the pages | `--commits` |

`{repo}` and `{n}` are the repository and the number of the pull request from the event. They
reach the step through `env:`, never as text in the script. The step "Write the report" mounts the
folder read-only in the container and passes the files it finds.

**The permission.** The job asks for `contents: read` and `pull-requests: read`. A job's own
`permissions:` replaces the workflow's, so the job names both. Nothing can be written with it.

**Why the token is in one step only.** The fetch step is the first step of the job. It runs before
`actions/checkout`, in `$RUNNER_TEMP`, so nothing of the pull request is on disk while the token
is in its environment. The token is in that step's `env:` as `GH_TOKEN`, and a step's `env:` is
its own: no later step has it, and the container never gets it. `sdlc selftest` checks this order:
the token may be named there and nowhere else, not even in a comment, and only while no other part of the job names a
token. The job's `runs-on` is not counted as such a part: it holds names of runners, which are
yours to choose (an expression in it is still read like any other).

**When a call fails.** The step writes each file whole or not at all: a call writes to a `.part`
file, which is moved to its name only when the call ends well and wrote something. A call that
fails, also one that wrote some pages first, and one that ends well with an empty answer, leave no
file. The step empties the folder first, so a file left there by an earlier job is never read. It
says which file is missing as a warning and ends well, and the report is still made. Without
`pull.json` or `reviews.json`, none of the four is passed (the two go together) and the approval
reads "not checked in this report". Without `events.json` or `commits.json` the rule judges
without that file, and gives unknown where it needs it. A repository or a number from the event
that is not `owner/name` or 1 to 10 digits, each value read whole, fetches nothing, with a
warning.

**Take the new report job by hand.** `sdlc upgrade` does not overwrite this file (see above). An
installed copy keeps its old report job, and `sdlc selftest` prints FAIL lines for it: the rule
"the report job is as the kit ships it", the rule "the report job may read pull requests, and its
first step may fail without failing the job", and a dozen checks of faults planted in the report
job, such as "the fetch step after the checkout": the old job has no fetch step, so these faults
cannot be planted in it, and their lines say so ("could not be planted in a copy of this file",
or "is in this file already"). These lines do not mean that the checks
are broken: they mean "take the new report job", and they pass once that job is replaced by the
kit's. Until then the old job gives no host files, so its report says the approval is not
checked.

Not confirmed on a real host yet:

- The shapes of the four files. They come from GitHub's documentation; no file has been fetched
  from GitHub yet. The fake `gh` of the end-to-end test answers in these shapes.
- That a self-hosted runner has a `gh` new enough for `--slurp`, and `jq`. Without them those
  calls fail, and the report is made without their files, as above.
- That `issues/{n}/events` answers with `pull-requests: read` and no `issues: read`.
- How many commits the GraphQL list gives for a pull request. GitHub's REST list stops at 250. If
  this list stops too, a commit of the work is missing from the file, and the approval is unknown.
- A pull request from a fork. Its token is read-only in any case; whether it can read the reviews
  and the events of a private repository is not known.
- GitHub Enterprise Server, where `gh` needs `GH_HOST` to reach the server. The step does not set it.

### Set it up

1. Build the image from a checkout of the kit, at the version you use:

   ```bash
   docker build -f packaging/Dockerfile --build-arg SDLC_VERSION=<version> \
     -t ghcr.io/your-org/sdlc:<version> .
   docker push ghcr.io/your-org/sdlc:<version>
   ```

   The kit publishes no image; where you keep it is your choice. See
   [packaging/README.md](../packaging/README.md) for what is in it.
2. Get its name with the digest the registry gave it (`docker push` prints the digest too):

   ```bash
   docker inspect --format '{{index .RepoDigests 0}}' ghcr.io/your-org/sdlc:<version>
   ```

3. Put that value in `SDLC_IMAGE` at the top of the workflow:
   `ghcr.io/your-org/sdlc@sha256:<64 hex>`. A name with a tag only (`:1.4`) is refused: a tag
   can be moved to another image, a digest cannot. With the zeros left in, nothing runs.
4. The runners must be able to pull the image without a secret: a public image is the simplest.
   A pull request from a fork gets no secret at all, so a private image needs a registry the
   runners reach without logging in.
5. Edit the lines marked `EDIT` in the `tests` job: the set-up step, the test command, and where
   its reports are. Every step of `tests` after the checkout, the upload too, keeps the
   condition that waits for `SDLC_IMAGE` (`!endsWith(env.SDLC_IMAGE, format(...))`); a step you
   add copies it, also one that only sets up a tool with an action (an action can run your
   build, or set `SDLC_IMAGE` for the later steps through `$GITHUB_ENV`). Only a checkout,
   `actions/cache` (and its `restore` and `save`) and `actions/download-artifact` may go without
   it; as these run before the wait, the env of the `tests` job, of its container and of such a
   step sets no variable that steers a process (`PATH`, `LD_*`, `NODE_*`, `GIT_*`, `HOME`, the
   shell's, ...): set such a variable in the env of the steps that wait. `MAVEN_OPTS` in the
   job's env is allowed. A condition of your own is joined to it with `&&` inside the same `${{ }}`, on the line of
   `if:` (not as a `|` or `>` block, whose line break is text outside the braces):
   `${{ github.event.pull_request.draft == false && !endsWith(...) }}`. Text outside the braces,
   as `${{ github.event.pull_request.draft == false }} && !endsWith(...)`, makes GitHub read the
   whole condition as a text that is never empty, so true whatever the wait says: the check
   refuses it.

   | Build | Test command | Reports |
   | --- | --- | --- |
   | Maven (the default) | `./mvnw -B -ntp verify` | `**/target/surefire-reports/*.xml` |
   | Gradle | `./gradlew test` | `**/build/test-results/test/*.xml` |
   | Vitest | `npx vitest run --reporter=default --reporter=junit --outputFile=reports/junit.xml` | `reports/*.xml` |

6. In the pull request's text, name the mandate on a line of its own: `Mandate: <ID>`. The
   kit's `.github/pull_request_template.md` says so in a comment and declares nothing itself.
   With no such line, the report says that no mandate is declared and stops there. The branch's
   name is never read for it.

**The `report` job stays as the kit ships it.** Only its `runs-on` may change. `sdlc selftest`
reads this file where it is installed and fails when any other part of that job differs from
the kit's (it compares a digest of the job, with line ends made the same, so a Windows checkout
gives the same result). For the rest of the file it checks:

- the file holds none of the text that the check's YAML reader reads otherwise than GitHub.
  Outside a `|` or `>` block, no line holds a backslash after a double quote, as in
  `"${{ github.\x74oken }}"`: GitHub decodes the escapes of a double-quoted value, while the
  check's reader turns `\n` and `\t` into characters and drops the backslash of any other, so it
  reads `x74oken` there. The check refuses such a backslash anywhere on the line, also in a value
  in single quotes or in a comment after the value. And no key or value in quotes opens without
  closing on its own line: GitHub reads such a value on over the next lines, also a line that
  starts with `#`, which the check's reader takes as a comment. Write such a value as a `|`
  block. No anchor, alias or tag (`&name`, `*name`, `!tag`, `!!str`) where a value or a key
  starts, also in `[ ]`: GitHub resolves them, so that `run: *r` runs a value anchored
  elsewhere and `&c uses:` is the key `uses`, while the check's reader takes them as text. Write
  the value out where it is used; put a value that starts with `&`, `*` or `!` in quotes, and a
  condition such as `!cancelled()` in `${{ }}`. A `*` or `&` inside a value, as in
  `labels.*.name` or `'**/target/*.xml'`, is not one. No key in quotes right after `-`, as in
  `- 'uses': x` (the check's reader reads the item as one text), and no key in single quotes with
  `''` in it. No `#` after a quote in plain text, as in `- name: Run the team's tests # a note`:
  GitHub starts a comment at the `#`, while the check's reader takes the `'` as opening a quote
  and reads the note as part of the name; put the note on a line of its own. No map in braces
  `{ }` at all: in `- {name, uses: x}` GitHub reads a key `name` with no value and the step
  `uses: x`, while the check's reader reads one key `name, uses` and checks no step there. Write
  a map as lines of `key: value`. A list in brackets `[ ]` only as the value of a key outside the
  `steps:` of a job, with no list, map or key in it, as in `branches: [main]`,
  `types: [opened, synchronize]`, `runs-on: [self-hosted, linux]` or a matrix
  `java: ['17', '21']`; write steps, and anything inside them, as lines of `-` and
  `key: value`. No `if:` written as a `|` or `>` block (GitHub keeps its line break, which makes
  a condition in `${{ }}` always true). No `|` or `>` block with an indentation indicator (`run: |2`, `>-4`): GitHub
  then reads a later line that is less deep than the first as part of the text, while the
  check's reader cuts off that line's first characters, and with them a `${{ }}`; write `|` or
  `|-` with each line as deep as the first. No blank but a space or a tab, anywhere, also in a
  block or a comment (no no-break space U+00A0, em space U+2003, ...): GitHub's reader reads it
  as text, the check's reader as a blank, so that a line of it at the top of a `|` block sets
  how deep the block is cut and can cut the `$` off a later `${{ }}`; write a space. No tab
  among the blanks a line starts with: YAML does not indent with tabs, and GitHub's reader and
  the check's differ on a tab after the indentation of a block; write spaces (a tab later in a
  line is fine). No control character but the tab (U+0001, U+007F, ...): the check's reader
  drops it where a line starts or ends, so that a line `\u0001---` is dropped as `---`, where
  GitHub keeps it as text. A byte order mark only at the start of the file, which the check
  takes out as GitHub's readers do. No line break but
  `\n` or `\r\n` (no carriage return alone, and no NEL, LS or PS). And no line `---` or `...`,
  also not inside a block: the check's reader drops such a line, where GitHub ends the document
  (at the start of a line) or keeps it as a line of the block's text. A `---` at the start of a
  line before any key (after comments or blank lines only), as yamllint asks for, starts the
  document for both readers and is allowed;
- the file's text as written, comments too, is searched, and each name found is looked up where
  the check's reader puts it: no secret (`secrets`, in any case) anywhere, and no whole `github`
  context in a `${{ }}` (read to its end as GitHub reads it, over lines) or on an `if:` line; the
  token (`github.token`, `github['token']`) only on the line `GH_TOKEN: ${{ github.token }}` that
  the reader reads as the `env:` of the report job's first step; `GH_TOKEN` and `GITHUB_TOKEN`
  in no comment, and in the report job only on that line, as its key, and in its `runs-on`; the
  pull request's text, title or branch (`pull_request.body`, `pull_request.title`,
  `github.head_ref`, in any case), which its author writes, only where the rule below on the pull request's text allows it: as the value of a variable of
  the `env:` of a job or of a step (not the workflow's `env:`, which the report job gets too, and not an `env:` under a `with:`, a container or a service), in
  the `if:` of a job or a step, in a `concurrency` group, or in the `run-name`; and the event read only as that rule allows. A name in a comment, on a line the reader drops, or in a value it reads otherwise than
  GitHub is refused, with its line: reword the comment. The word GitHub in a comment is not such
  a name;
- it runs on `pull_request` only, never on `pull_request_target`;
- the token is `contents: read` and nothing more, and no job asks for more than read;
- the workflow's `env:` holds `SDLC_IMAGE` only, written out (no `${{ }}`: the report job puts
  the name into its summary) and pinned by a `sha256` digest, the name starting with a letter or
  a digit (a name that starts with `-` docker reads as an option; the report job refuses it too,
  and any character outside letters, digits and `. _ / : @ -`, so that a value of two lines, one
  of them pinned, is refused whole);
  no job or step sets `SDLC_IMAGE` again (in any case), and no `env:` of a job, a step, a
  container or a service is written as one expression (`env: ${{ fromJSON(...) }}`), which could
  set it unseen; and no `defaults:`. A script of the tests job can still set a variable for the
  later steps of its own job through `$GITHUB_ENV`: the check does not run scripts. The report
  job, as the kit ships it, does not;
- no expression names a secret (`secrets.X`, `secrets['X']`, `toJSON(secrets)`, in any case),
  `github.token`, or the whole `github` context, which holds the token (`toJSON(github)`,
  `github.*`, `github[...]`); an expression is read to its end as GitHub reads it, also past a
  `}}` inside a 'string'. No key holds a `${{ }}` expression. No job has `secrets: inherit`. One exception: `GH_TOKEN: ${{ github.token }}`
  in the `env:` of the report job's first step, only while that step is a script, the job's
  checkout comes after it, and no other part of the report job but its `runs-on` names a token
  (`GH_TOKEN`, `GITHUB_TOKEN`, `github.token`);
- the report job asks for `pull-requests: read`, and its first step has `continue-on-error: true`,
  so that a host that does not answer leaves the report without the host's files and does not
  fail the job;
- the checkout of `tests` keeps no credential, its upload runs also when tests fail, and every
  step of `tests` but a checkout, a cache or a download of artifacts waits for `SDLC_IMAGE`, its
  condition all inside one `${{ }}` with no blank around it, or with none (GitHub reads
  `${{ a }} && b`, ` ${{ a }}` or `${{ a }}` and a line break as always true). The wait is found
  as a part joined with `&&` at the top of the condition, not inside `( )` or `[ ]`, and with its
  string of zeros as the kit writes it. The env of `tests`, of its container and of a step that
  goes without the wait sets none of `PATH`, `LD_*`, `DYLD_*`, `NODE_*`, `GIT_*`, `SSH_*`,
  `BASH_ENV`, `ENV`, `BASH_FUNC_*`, `SHELLOPTS`, `BASHOPTS`, `PS4`, `PROMPT_COMMAND`, `IFS`,
  `CDPATH`, `HOME`, `GCONV_PATH`, `LOCPATH`, `NLSPATH`, `XDG_*`, `TAR_*`, `TAPE`, `ZSTD_*`,
  `TMPDIR`, `TEMP`, `TMP`, `RUNNER_*`, `ACTIONS_*`, `GITHUB_*`, `INPUT_*` or `OPENSSL_*` (node
  loads a module that `OPENSSL_CONF` names), in any letter case (`PATH: ${{ github.workspace }}/bin`
  would run the pull request's `bin/git` in the checkout's post step). Its `container:` is written
  out (not an expression, nor one in its `options`, `ports` or `volumes`), as the runner writes
  those three into the command line of `docker create` as they are: its `options` hold only
  `--cpus`, `--cpu-shares`, `--cpuset-cpus`, `--memory`, `--memory-reservation`, `--memory-swap`,
  `--shm-size`, `--user`, `--ulimit`, `--tmpfs`, `--add-host`, `--dns`, `--hostname`, `--ipc`,
  `--gpus`, `--device`, `--cap-add`, `--cap-drop`, `--security-opt`, `--label`, `--pids-limit`,
  `--platform`, `--volume`, `--mount` and the `--health-*` options, each with its value after a
  blank or an `=` (in `"..."` if it holds a blank), `--privileged`, `--init`, `--read-only`,
  `--no-healthcheck`, and `-u`, `-v`, `-m`, `-h`, `-l` with their value after a blank; its
  `ports` are numbers (`8080`, `5432:5432`, `127.0.0.1:9000:80/tcp`); and its `volumes` are of
  letters, digits and `. _ / ~ : @ + -`. A guest list, not a list of what is refused, because
  docker reads a variable in more ways than a list can name (`--e""nv`, `-ie PATH=...`, a flag
  after a port): set a variable in the container's `env`, where it is checked. An action is known by its owner and
  name in any letter case, as GitHub finds it: `Actions/Checkout@...` is a checkout too;
- every job and each of its steps is a map, every action is pinned by a full commit id, with
  its version in a comment (`# v6`, `# v6.3` or `# v6.3.0`), and every image of a job's
  `container:` or `services:` by a `sha256` digest (`postgres@sha256:<64 hex>`), as an action
  is pinned by its commit: the steps of a job with a container run inside that image, with the
  job's token. A local action (`uses: ./.github/actions/x`) runs the pull request's own files and
  has no commit to pin, and an image run as a step (`uses: docker://...`) is not an action: both
  are refused, each with what to write instead (run steps that wait for `SDLC_IMAGE`). A service `postgres:16` is refused with the place and the form to write; `docker
  pull postgres:16`, then `docker inspect --format='{{index .RepoDigests 0}}' postgres:16`,
  prints the name with its digest. A service written as that one name (`db: postgres@sha256:...`)
  is pinned too;
- the pull request's text, title or branch (`github.head_ref`) is read only as the value
  of a variable of the `env:` of a job or a step, in the `if:` of a job or a step, in the
  group of a `concurrency` (of the workflow or a job, as `group:` or as its own value), or in
  the workflow's `run-name`, which GitHub only evaluates and writes into no code: `${{ github.head_ref || github.run_id }}`
  as GitHub's guide writes a group, `!startsWith(github.head_ref, 'dependabot/')`, or
  `github.event.pull_request.head.repo.full_name == github.repository` to skip forks. Anywhere
  else (a `with:`, a name, a key named `if` or `concurrency` under a `with:`) an expression reads of the event only
  `github.event.action`, `github.event.number`, and of `github.event.pull_request` only
  `number`, `draft`, `head.sha`, `base.sha`, `base.ref` and `labels.*.name`, by these names:
  no index (`github.event['pull_request'].title`), no `*` but in `labels.*.name`, and not the
  event or the pull request whole (`toJSON(github.event.pull_request)`). Within the value of
  such an `env:` variable any of it may be read: a script that reads the variable (`"$TITLE"`
  in a shell, `process.env.TITLE` in `actions/github-script`) gets it as data. `${{ env.TITLE }}`
  does not: GitHub writes the value into the text before the step runs, and the next rule
  refuses it where that text is code;
- where GitHub writes an expression into code or a command line, an expression may read only
  names from a short list, and anything else is refused, also a name the check does not know.
  No `run:` or `shell:` holds a `${{ }}` expression at all. The `with:` of an action holds
  only such expressions, unless the action is one of `actions/checkout`,
  `actions/upload-artifact`, `actions/download-artifact` or `actions/cache`
  (by owner and name, any letter case; `actions/cache/restore` is not `actions/cache`), which
  take their inputs as values: `actions/github-script` runs its `script` as JavaScript, and a
  composite action writes `${{ inputs.x }}` into its own scripts. No action that sets up a tool
  is one: each takes inputs that decide which code runs, and new ones come with new versions
  (`actions/setup-node` writes `registry-url` into the `.npmrc` it hands to npm,
  `actions/setup-dotnet` hands its `workloads` to `dotnet` as arguments, `actions/setup-java`
  writes `mvn-mirrors` into Maven's `settings.xml`, `actions/setup-python` and `actions/setup-go`
  fetch the tool from the `mirror` or `go-download-base-url` an input names). Write their inputs
  out or from a matrix written out: `java-version: ${{ matrix.java }}` is allowed. So do the
  `with:` of a job that calls a workflow; a variable of an `env:` (of a job, a step, a container
  or a service) whose name a shell, a runtime or a tool reads as code, options or where code
  comes from: `BASH_ENV` (bash runs the file it names, after expanding `$( )` in it, before the
  script), `ENV`, `BASH_FUNC_*`, `SHELLOPTS`, `BASHOPTS`, `PS4`, `PROMPT_COMMAND`, `IFS`,
  `CDPATH`, `PATH`, `HOME`, `LD_*`, `DYLD_*`, `NODE_OPTIONS`, `NODE_PATH`, `NPM_CONFIG_*`,
  `YARN_*`, `PYTHON*`, `PIP_*`, `PERL5*`, `PERLLIB`, `RUBYOPT`, `RUBYLIB`, `GEM_*`,
  `JAVA_TOOL_OPTIONS`, `_JAVA_OPTIONS`, `JDK_JAVA_OPTIONS`, `JAVA_OPTS`, `JAVA_HOME`, `MAVEN_*`,
  `M2_HOME`, `GRADLE_*`, `GIT_*`, `SSH_*`, `INPUT_*`, `GITHUB_*`, `RUNNER_*`, `ACTIONS_*`,
  `DOTNET_*`, `GOFLAGS`, `GOPROXY`, `SBT_OPTS`, `JVM_OPTS`, `RUSTC_WRAPPER`, `RUSTFLAGS`,
  `MVNW_*` (`MVNW_REPOURL` names where the Maven wrapper fetches the Maven it runs), `ANT_OPTS`,
  `ANT_ARGS`, `CLASSPATH`, `COREPACK_*`, `PLAYWRIGHT_*`, `PYTEST_*`, `CARGO_*`, `RUSTUP_*`,
  `RUSTDOCFLAGS`, `CC`, `CXX`, `CPP`, `CFLAGS`, `CXXFLAGS`, `CPPFLAGS`, `LDFLAGS`, `MAKEFLAGS`,
  `MFLAGS`, `GCONV_PATH`, `LOCPATH`, `NLSPATH`, `XDG_*`, `EDITOR`, `VISUAL`, `PAGER`, `SHELL`,
  `PS1`, `PS2`, `TERMINFO*`, `RUSTC`, `RUSTC_*`, `RUSTDOC`, `UV_*`, `CGO_*`, `GOTOOLCHAIN`,
  `GOROOT`, `GOPATH`, `GOBIN`, `GOENV`, `GOSUMDB`, `GONOSUMDB`, `GOPRIVATE`, `GONOPROXY`,
  `GOINSECURE`, `CMAKE_*`, `BUNDLE_*`, `BUNDLER_*`, `COMPOSER*`, `PHPRC`, `PHP_INI_SCAN_DIR`,
  `CONDA_*`, `POETRY_*`, `PDM_*`, `PIPENV_*`, `HATCH_*`, `DENO_*`, `BUN_*`, `PNPM_*`, `MAKEFILES` (make reads
  the makefiles it names first), `MAKE`, `TAR_*` (`TAR_OPTIONS` can run a command at a
  checkpoint), `TAPE`, `OPENSSL_*` and `DOCKER_*` (`DOCKER_CONFIG` names the directory docker
  runs its plugins from, `docker compose` among them), in any letter case (a list, so not every such name: give
  the pull request's text a name of your own, as `TITLE`; `MAVEN_OPTS: -Xmx2g` written out is
  allowed); all of a `container:` or a
  service but its `env:` (`options`, `ports`, `volumes`, `command`, `entrypoint`, `credentials`),
  which the runner joins into the command line of `docker create`, `options`, `ports` and
  `command` without quotes; and the `working-directory` of a step or of a job's
  `defaults: run:`, which in a job with a container the runner writes into `docker exec` as
  `--workdir` without quotes. The names allowed there: `github.repository`, `repository_owner`, `repository_id`,
  `repository_owner_id`, `sha`, `ref`, `ref_name`, `ref_type`, `base_ref`, `run_id`,
  `run_number`, `run_attempt`, `workflow`, `job`, `event_name`, `server_url`, `api_url`,
  `graphql_url` and `workspace`; `github.event.action` and `number`; of
  `github.event.pull_request` only `number`, `draft`, `head.sha`, `base.sha` and `base.ref`;
  `runner.os`, `arch`, `name`, `temp`, `tool_cache`, `debug` and `environment`;
  `strategy.job-index`, `job-total`, `fail-fast` and `max-parallel`; `job.status`;
  `steps.<id>.outcome` and `conclusion`; `needs.<id>.result`; and `matrix.<name>` where the
  job's `strategy:` holds no expression. Each name is read whole, in any letter case, with no
  index (`github['sha']`) and no `*`; functions (`format`, `hashFiles`, ...) and the text in
  their 'strings' are not names. Not allowed there: `env.*`, as a script of the tests job can
  set any variable for its later steps through `$GITHUB_ENV` and `env` then reads it; the
  outputs of a step or a job, `inputs`, `vars`, `github.head_ref` and the rest of the event.
  None of the names GitHub's guide to security hardening calls untrusted input is on the list
  (the self test checks that). Give anything else to the step through its `env:` and read the
  variable. Each name in an `env:`, wherever it is, is the name of a variable: letters, digits
  and `_`, not first a digit (the runner sets what is before an `=` in it, so
  `BASH_ENV=x: ${{ ... }}` would set `BASH_ENV`).

What it cannot check: it reads the file, it does not run GitHub. It reads the file with the
kit's own YAML reader, which knows less of YAML than GitHub's: the text that reader is known to
read otherwise is refused by the first two rules above, not read as GitHub reads it. Whether the pinned commits
exist, whether the runner and the image are what the file names, what your own test command
does, and anything set outside the file (repository settings, rulesets) are not seen by it.
An action of the tests job can get the token without the file naming it: `actions/github-script`,
for example, takes `github.token` as the default of its input `github-token`. What bounds that
token is the job's read-only permissions, the rule above on `contents: read`. The rules that
name `tests` (its checkout without a credential, its upload, the wait for `SDLC_IMAGE`) are not
applied to a third job, and what a reusable workflow of another repository does is not seen:
keep the file to the two jobs.
Beyond these rules, `sdlc selftest` plants faults into copies of your file and checks that each
rule catches its own, and makes allowed changes and checks that they pass. It writes them where
the kit's file has them (below the trigger `pull_request`, in the job `tests`), finding each key
as a key, in quotes or not and with a comment after it or not, as deep as your file has it; a
trigger written as `on: pull_request` or as a list is first written as `on:` with
`pull_request:` below it. It also writes your file in forms GitHub reads alike (the trigger as
`on: pull_request`, as a list, or with its lists as deep as their keys; comments after the keys;
each line twice as deep), checks that each form keeps the rules your file keeps, and plants the
faults written into the text in each form too. A fault that cannot be written into your file,
that lands elsewhere than where it is meant to (the copy then differs in more than that place),
or that your file holds already, gets a FAIL line that says so: "could not be planted in a copy
of this file" or "is in this file already". Such a line does not mean the rule missed the fault;
the rule's own line says whether your file keeps it. A change the guide allows that your file
holds already, where the check would write it (the fork skip above as the first key of `tests`),
passes: "is in this file already, which keeps the rule".
`sdlc upgrade` does not overwrite the file, as it holds your edits: take a newer version from
the kit by hand, and build a new image for a new version of the tool.

**When a report is made.** On `pull_request` with no `types:`, GitHub runs the workflow when a
pull request is opened, gets a new push, or is reopened. Editing only the pull request's text,
for example adding the `Mandate:` line later, gives a new report with the next push. Adding the
type `edited` would make one on every edit of the text, and would run the tests each time too;
that is your choice to make.

### How to read the report

- **ADVISORY** is its first line, always. It does not block a merge, and no saving in review
  effort is claimed from it.
- **NOT TRUSTWORTHY FOR THIS PULL REQUEST** follows when the pull request changes a file that
  decides how the report is made or what it is checked against: anything under
  `.github/workflows/` (this workflow too) or `.github/actions/`, a `Jenkinsfile`,
  `.agent/sdlc.yml`, `.agent/org.yml`, or anything under `docs/mandates/`. It also shows when the
  declared mandate is not the one at the tip of the base branch. The reason for the first: on
  `pull_request`, GitHub runs the workflow as the pull request has it. A pull request that edits
  this file decides what both jobs do, down to which image runs and whether the label is written
  at all, so for such a pull request not even the label is certain. Have the reviewers of
  `.github/` (CODEOWNERS, 5.6) look at every change of this file. Protection that does not rest
  on that lives outside the repository: a workflow that an organisation ruleset requires from a
  central repository. This file is not that.
- **The same label, with another reason,** follows when the pull request changes what a team
  member's machine runs after a merge without asking them: the tool in the checkout, its hooks,
  the settings of both, and the skills, commands and MCP servers of the agents. That is anything
  under `.agent/` (but not its templates, its README and `kit.version`; `local.env.example`
  counts, as `sdlc setup` makes a new member's `local.env` of it), `.githooks/`,
  `.github/hooks/`, `.vscode/settings.json`, `.github/skills/`, `.github/prompts/` and
  `.github/agents/` at the root, and `.claude/settings.json`, `.claude/settings.local.json`,
  `.claude/skills/`, `.claude/commands/`, `.agents/skills/`, anything under `.codex/` and
  `.mcp.json` in any folder (Claude Code and Codex find them in the folder they start in, as
  `services/a/.claude/skills/`, and inside `.agent/templates/` too). A submodule entry at such a
  path counts as one changed entry, though the pull request's `.gitmodules` says to ignore it.
  The report does not look into a submodule: it cannot read the files of the other repository.
  So any submodule entry the pull request adds, moves to another commit or removes, wherever it
  is, gets the label with a third reason: after a submodule update the team's machines hold
  files that nobody saw here, and those can be settings, skills and MCP servers of the agents.
  Here the report itself is not in doubt: the tool in the image made it, and nothing of the
  checkout ran.
  The label is there for what comes after the merge. From then on each team member's `sdlc`, git
  hooks, agent hooks, skills and commands are the changed ones, on their own machines, with their
  own tokens. Read such a change as closely as a change of this workflow. What counts, what does
  not and why is listed in [docs/09](09-check.md#report-on-a-pull-request); some files of the
  agents are left out there only because it is not known that they start a program.

The rest of the report is described in [docs/09](09-check.md#report-on-a-pull-request).

### What it does not do

- It does not comment on the pull request or set a required status: its token can only read.
- It does not run on `merge_group`.
- It reads the reviews, and this version acts on none of them: where a review counts by the rule,
  the approval stays unknown and the report says which review it is. A review given after the
  last push shows in the report of the next push, or of a run started again by hand.
- On a shared, long-lived self-hosted runner, the two jobs are not separated: the first job's
  code can leave something behind for the second. Use runners that start clean for each job.
- On GitHub Enterprise Server, check that the server has these actions at these versions, and
  the artifact service they need.

### With Jenkins

The repository's `Jenkinsfile` is the candidate's: a pull request can change it. So the report
is a separate Jenkins job, defined outside the repository, that takes the JUnit reports the pull
request's build archived and runs the same image with `CHANGE_TARGET` (the base branch, which
the multibranch pull request build sets) and the pull request's text in `SDLC_PR_BODY`, on a
clone fetched with the base branch as `origin/<base>`. The kit ships no such job.

For the approval, that job (or one of another CI) fetches the same four files from GitHub, with
the calls of the table [above](#what-the-report-job-fetches-from-the-host): the pull request, its
reviews and its events, every page of 100, and the commits with their authors, co-authors and
committer. It does so before it checks out anything, into a folder outside the workspace, with a
token that can only read, held by that step alone. It writes each file whole or not at all, and
passes those it has: `--pull` and `--reviews` together, `--events` and `--commits` only with them.
The clone must hold the whole history. This has not been tried with Jenkins.
