# 10. Mandates: approve the plan, not the diff

A mandate is a small file that says what one change is allowed to do. A person approves it
without reading the diff. `sdlc check --mandate` then compares the finished change with it.

This page is the how-to. The format and the rules are in
[spec/mandate-v0.md](../spec/mandate-v0.md); the reasons are in
[proposal 02](proposals/02-mandate-direction.md). Small changes with the verdict each must get
are in [spec/conformance](../spec/conformance/README.md).

Version 0 is for local use: the approval is your own, on your own machine, and every verdict
says so. Nothing is enforced. A mandate is no step of the ticket flow (AGENTS.md): it opens no code
edit, and an agent drafts one only when a person asks for it.

## The steps

```bash
sdlc mandate draft fix-search      # finish the draft in docs/mandates/fix-search.json, and check it
sdlc mandate check fix-search      # is docs/mandates/fix-search.json a valid mandate?
sdlc mandate show fix-search       # the mandate as a card you can read
sdlc mandate approve fix-search    # you approve it, in a terminal
# ... you or your agent make the change ...
sdlc check --mandate fix-search    # the change against the mandate
```

1. **Write the mandate, then run `sdlc mandate draft <id>`.** `docs/mandates/<id>.json`: one
   sentence of intent, the paths the change may touch, and the tests that must pass. Your agent
   can draft it from the issue or its plan (`/mandate <id>`, below). The smallest draft:

   ```json
   {
     "intent": "Searching with an empty query returns an empty list, not an error",
     "scope": { "paths": ["src/main/java/com/acme/search/**", "src/test/java/com/acme/search/**"] },
     "oracle": { "scenarios": ["src/test/java/com/acme/search/SearchServiceTest.java#emptyQueryReturnsEmptyList"] }
   }
   ```

   `sdlc mandate draft` finishes the file in place and checks it:
   - it adds `"mandate": "v0"` and the `id` (the file name) when they are missing. An `id` that
     is not the file name is an error;
   - it locks each test of `mustStayTrue`, and each test already in `oracle.locked`, at the
     blob id of the file as it is now (what `git hash-object` prints). A blob id there that is
     not the file's is replaced, and the command says so. A test that does not exist, is a link,
     or lies behind a linked folder is an error, and so is one that git ignores and does not
     track: `sdlc check --mandate` would not find it;
   - it refuses a draft that holds `failsIf`: that sentence is the approver's (step 2);
   - it checks the result as `sdlc mandate check` does, and writes nothing when it is not valid.
     When it is, it writes the file in the layout `approve` writes, prints the card, and says
     that the mandate is not approved. Where the kit is installed, it adds that code edits of a
     ticket open with `task start`, not with this approval. Run again, it changes nothing.

   It never approves. A mandate that is approved as it is, it leaves alone. It exits 0 when the
   draft is ready for approval, 1 when it is not.

### Let your agent draft it: `/mandate <id>`

In Copilot Chat, Claude Code or Codex, type `/mandate fix-search` and say in the chat what the
change is for. The agent:

- takes what the change is for from the chat, an issue, its own plan, an `intent.md`, a Spec Kit
  or Kiro spec, or the approved LLD, and says which one it used. It does not read the diff;
- writes `docs/mandates/fix-search.json` and runs `java .agent/Sdlc.java mandate draft fix-search`
  until it passes;
- ends with the card, the one or two parts of the draft it was least sure of, and the line you
  run yourself: `java .agent/Sdlc.java mandate approve fix-search`. Then it stops.

The agent is told never to write `failsIf` and never to approve. It needs a branch that is not
protected: on `main` or `develop` the guard refuses the edit of the file. For Claude Code and Codex,
list `claude` and `codex` under `tools` in `.agent/sdlc.yml` and run
`java .agent/Sdlc.java config apply` once to get the command
([setup, step 8](02-setup.md#step-8-the-hook-test)).

2. **Approve it.** `sdlc mandate approve` asks you three things, in this order:
   - before it shows anything: in your own words, how could this change fail?
   - after it shows the card: which of the tests covers what you just said (or none)?
   - the mandate's id, to confirm.

   Your sentence is written into the mandate as `failsIf`. The order is deliberate: a draft
   written by the agent whose work it limits should not be the first thing you read.
   The kit's guard refuses this command to an agent, in its plain forms and behind the usual
   wrappers. That is not a lock: an agent that sets out to get around the guard can
   ([limits](06-guardrails-reference.md#limits---be-honest-with-your-team)). So this approval is
   your own word on your machine, and every verdict says so.

3. **Make the change**, then run `sdlc check --mandate <id>`.

## Handing a change to another developer

Give the next developer the mandate id and base commit, the test that protects an
unchanged behavior, the command and result, and any question still open. Keep this
in the existing review note. For a resumed change, use `sdlc mandate check <id>`
and `sdlc mandate show <id>` to validate and read the current file, then run
the named test. Check approval on this machine with
`sdlc check --mandate <id> --require-approval --no-run`. A stale result or someone else's local approval cannot establish the
state of this checkout.

When a later ticket adds a rule, keep the original approval intact. If the owner
wants a mandate, draft the added rule under a new id and have the person approve
that version. Carry forward only the constraints that still apply and use the
current test files for any locks. Collect open decisions in one request with a
worked input and competing outcomes. For a charge, show how the choice of base,
rounding point or sign changes the total. Keep the existing ticket approvals.

## Reading the verdict

```text
sdlc check --mandate fix-search: 3 files changed against origin/main (86ae793)

Mandate   Searching with an empty query returns an empty list, not an error
          approved by Ada <ada@example.com> on 2026-11-14 (their own approval, recorded on this machine)

Scope     INSIDE   every changed file is inside the mandate, and the mandate is approved as it is

Evidence
  satisfied locked tests are the files the mandate names (1)   [read from git]
  satisfied build files and test configuration are unchanged   [read from git]
  satisfied scenarios found, ran and passed: 1 of 1   [from the change's own test run]
  satisfied the change's own tests: 1 fails before it and passes after it (0 approved with the mandate, 1 written with the change)   [from the change's own test run]
```

Two results, never merged into one.

| Scope | Meaning |
| --- | --- |
| `INSIDE` | Every changed file matches the mandate's paths, and the mandate is approved in the form it has now |
| `AMENDED` | The files match, but the mandate was never approved, or was edited after approval. Approve it again |
| `OUTSIDE` | A changed file matches no path. The files are listed. Widen the mandate and approve it again, or take the file out of the change |

| Evidence | Meaning |
| --- | --- |
| `satisfied` | Checked, and it holds. For the locked tests: each is a plain file (executable or not) with the blob id the mandate names. A link or a submodule entry at that path does not count, even with the same id: the line says what it found |
| `violated` | Checked, and it does not hold. The command exits with 1 |
| `unknown` | Could not be checked: a test that was not found, a build tool that is missing. It is not a pass |
| `not run` | You asked for `--no-run` |

Each line also says where the fact comes from. **Read from git** needs no trust in the change.
**From the change's own test run** is only as good as the change's own build: when a build file
or the test configuration changed, those lines are `unknown`, because a changed build can make
any test pass. One case is softer: where the only doubt is a value of a Vitest configuration the
check cannot read (below), the tests still run, and each of those lines gives its result with the
note that it rests on that configuration. Where the check runs tests with Vitest, the line of build
files says `[read from git and from Vitest, started on the code before the change]`: before it
runs anything of the change, it asks Vitest itself which files it reads (below). That needs no
trust in the change either, as no code of the change runs in it.

The build files are listed in [the spec](../spec/mandate-v0.md) (the paragraph "Build files and
runner configuration, for obligation 2"). They include files that change how the tests run with
no other build file changed: `junit-platform.properties`, a JUnit service file in a
`META-INF/services` folder (a file there whose name starts with `org.junit.`, such as an extension
JUnit detects by itself), the file `META-INF/services/javax.annotation.processing.Processor` in
any folder (the Java compiler runs the annotation processors it names while it compiles the tests,
and a processor can rewrite what the tests run), and the `.env` files Vite reads into the code under test (`.env`,
`.env.local`, `.env.test`, `.env.test.local`, any name that starts with `.env.`). The match is by
name, so a `.env` file that Vite never reads (say, one for Docker Compose in a Java project) is
reported too. So is a file in a `__mocks__` folder: Vitest and Jest take `src/__mocks__/db.js`,
found by its place, for `src/db.js` when a test mocks that module, so a new mock can make a locked
test pass on broken code with no other file of the list changed. A mock that does not exist yet
cannot be locked, so a change that adds or edits one there is reported, also where no test mocks
that module. So is a file in the package folder of a test library right below a source root, such
as `src/main/java/org/junit/jupiter/api/Assertions.java` (also `junit/framework/`,
`org/opentest4j/`, `org/hamcrest/`, `org/assertj/`, `org/mockito/`, `org/testng/`): the project's
own class of that name stands before the library's class in the test run, so it can make every
assertion pass. Only the path is read. So are PostCSS's configuration (`postcss.config.*`, `.postcssrc*`), which Vite reads
and which can run code, browserslist's (`.browserslistrc`, `browserslist`), which a PostCSS plugin such
as autoprefixer reads, and anything committed in a `node_modules` folder, or a link named
`node_modules`: the test run loads its packages from there. So is a folder named `tsconfig.json`,
`vitest.workspace.*` or `vitest.projects.*` that the change adds or removes, or puts where a file of
that name was (or the other way round): Vite takes a folder `src/tsconfig.json` for the
`tsconfig.json` of `src` and fails on every TypeScript file there, and Vitest takes a folder
`vitest.workspace.ts` for its workspace file and cannot load it. The line names the folder:
`src/tsconfig.json (the change adds a folder of this name, ...)`. A folder of another name of the
list (`src/package.json/`, `vitest.config.ts/`) is not reported: runs showed no effect of one.
A name of the list in another letter case, such as `Package.json`, `POM.XML` or
`Node_Modules/pkg/index.js`, gives `unknown`, not `violated`: macOS and Windows ignore letter case
by default and read it as the build file, Linux does not, and the check cannot tell which machine
runs your tests. (Gradle's names count in any letter case, as before.) Builds follow links, and so does the
check: when `src/test/resources/META-INF` is a link to `src/test/fixtures`, a change that adds
`src/test/fixtures/services/org.junit...` is reported under the name the build reads,
`META-INF/services/org.junit...`, with the link. A link that the change adds, edits or deletes
counts for the files it puts at a name of the list, and a changed link in the place of `.mvn`,
`META-INF`, `META-INF/services`, `__mocks__` or `node_modules` counts wherever it leads. Links are
read the way the system reads them: in `a/b/../c`, where `a/b` is a link, the `..` goes up from
where `a/b` leads. A link counts as changed when where it leads changes, even if the link itself
does not: say `src/test/resources/META-INF` leads to `../hop/fx`, and the change only points the
link `src/test/hop` from `fixtures` to `alt`; then `META-INF` now leads to `src/test/alt/fx`, and
the line names `META-INF` and `src/test/hop`. Any other changed link makes the line `unknown`, not
`satisfied`, and names it: a test run follows a link to its real path (Vitest looks for
`__mocks__` beside the real file) and through folders the run puts in place itself, such as
`node_modules`, which the check does not read. And a link anywhere in the repository whose target
the commit does not hold for sure makes the line `unknown` for every change: an absolute target,
however it is written (`/home/me/repo/lib`, `//home/me/repo/lib`, `/proc/self/cwd/lib`), as the
tests run in a copy and such a link leads out of it, into your working folder or elsewhere; a
target written as a path of Windows, with a drive letter or a `\` (`C:/repo/lib`, `..\lib`), which
Windows reads in another way than git does; a relative target that climbs above the repository's
root (`../../lib`); one with a `..` after a part the commit does not hold (`../node_modules/../src/lib`), as the run may put something there; and a
name or target that is not UTF-8. So a repository that holds such a link always gets `unknown`:
make the link relative and keep it inside the repository to have a verdict. A link that stays
inside through parts the commit holds is read, and so is one that only names nothing. Where links
give a file more names than the check follows (a link to a folder above itself), the line is
`unknown`. For Gradle they are more than `build.gradle` and
`settings.gradle`: everything in `buildSrc/`, every file named `*.gradle`, `*.gradle.kts` or
`*.gradle.dcl` wherever it is (a script plugin such as `ci/tests.gradle`, a precompiled script
plugin), every `*.versions.toml`, everything under `gradle/`, `gradlew`, and everything in a build
that a settings file includes with `includeBuild` (`build-logic/` and the like), read from the
settings files as they are before the change and after it. Where a settings file computes the
folder (`includeBuild(logic)`, a loop), the check cannot know it: a change to a file in a folder
that holds a build of its own (a `build.gradle*` or `settings.gradle*`), other than the build that
does the including, makes the line `unknown`, and the lines of the test run `unknown` too. In a
multi-project build with such an `includeBuild`, that is every change to a subproject's folder;
write the folder as plain text to have a verdict.

The check reads comments and strings of a settings file well enough for common files (Groovy's
`$/ ... /$` strings, Kotlin's nested comments), but it is no Groovy parser. So an `includeBuild` it
takes for part of a comment or a string, and that looks like a call (`// includeBuild 'old'`),
still counts: a change to a file in the folder it names makes the line `unknown`, not `violated`.
Delete such a comment, or write it without the quotes, to have a verdict. Links are followed as
git holds them: an included folder that is a link includes the folder it leads to, and links in
`buildSrc/` or in an included build, or with a build file's name, count where they lead. Where they
lead from build logic to more than 1,000 folders, the check stops there and the line is `unknown`. Folder
names and Gradle's file names are compared without regard to case, as macOS and Windows do.

Some files change how the tests run although their names say nothing, because a file of the list
names them. The check reads two kinds, in the files as they are before the change and after it:

- **Vitest setup files.** Vitest runs the files that its configuration names with `setupFiles` or
  `globalSetup` before the tests. Say `vitest.config.js` holds
  `test: { setupFiles: ['./src/setup.js'] }`. A change that breaks `src/price.js` and adds
  `vi.mock('./db.js', ...)` to `src/setup.js` can make a locked test of the price pass on broken
  code. So a change to `src/setup.js` makes the line `violated`, and says which configuration
  names it: `src/setup.js (a setup file that vitest.config.js names with setupFiles)`. The check
  reads the configuration as text, not by running it. It reads one string or a list of strings,
  and the strings in a call such as `resolve(__dirname, 'test/setup.js')`, from the
  configuration's folder (or the folder its `root` names); `/src/setup.js` is read from that
  folder too, and `./src/setup` also names `src/setup.ts` and the other endings Vite tries. Where
  it cannot read the value (`setupFiles: setups`, a spread, a call with no string in it, a
  template with `${...}`), it cannot know which file is a setup file, and that file may be
  anywhere: a change to any file makes the line `unknown`, and the line says once which
  configuration and which key: `vitest.config.js (this check cannot read its setupFiles, which may
  name any file of the change)`. The words `setupFiles` and `globalSetup` work as a net: where one
  of them stands and the check does not read it as a key with a value it can read (in a comment,
  in a string, as a computed key `['setupFiles']`), the line is `unknown` too. So a key left in a
  comment, such as `// setupFiles: ['./old.js']`, makes every change `unknown`: delete it to get a
  verdict. Where this is the only doubt, the tests still run: the lines of the test run give their
  results, each with the note `this result rests on a Vitest configuration that this check cannot
  read`, and a failing scenario still fails the command. Other strings of the configuration (`include`,
  `alias`, `coverage`) name no setup file, and a project with `setupFiles` stays `satisfied` for a
  change that leaves its setup files alone. What a setup file imports is not followed, as what a
  locked test imports is not locked with it.
- **The files a Vitest configuration reads.** A configuration is more than its file of the list.
  Say `vitest.config.js` holds `import shared from './vitest.shared.js'`, or
  `test: { projects: ['./vitest.unit.config.js'] }`, or a project `{ extends: './shared.js' }`.
  Vitest reads that file too, and the setup files it names. So a change to `vitest.unit.config.js`
  makes the line `violated` (`vitest.unit.config.js (a configuration that vitest.config.js names
  with projects)`), and so does a change to a setup file it names. The check follows relative
  imports (not packages), `extends`, and the entries of `projects` and `workspace` (a file of any
  name, or a glob with `*`, `**` and `{a,b}`), in turn, up to 16 files deep. Where it is not
  certain which folder a path is read from, the line is `unknown`, with the folder it may be read
  from. Two examples: a configuration with a key `root`, which may not be Vitest's
  (`const paths = { root: './dist' }`), and a `vitest.shared.js` at the top that the
  configurations of two packages import, whose `./setup.js` may mean the file of either package.
  A JSON file it imports is read too, and `vitest.projects.*` is a file of the list like
  `vitest.workspace.*`.

  This is text reading, not Vitest's own answer. With `--no-run` it is all the check reads, and it
  does not see some layouts, so the line can say `satisfied` while a file Vitest reads changed: a
  configuration Vitest finds in a folder above the one it runs in, a `root` given in another file,
  `workspace` given as a path, a setup file or an import named by a package's name (or by a folder
  whose `package.json` names a `main`), `createRequire`, and imports that start with `#`.
- **What Vitest says it reads (the start).** When the check runs tests, and the text reading found
  the line `satisfied` (or `unknown` only for values it cannot read), it first asks Vitest. For
  each Vitest project it would run a test in, it starts Vitest once on a copy of the base commit
  that holds nothing of the change, from a script of its own: the script reads the configuration as
  Vitest's command line does (`createVitest`), writes what Vitest read and ends Vitest without
  starting a run, so no test file is looked for and no test and no global setup runs. Vitest
  reports its configuration file, the files that file imported, the workspace file, and the paths
  it resolved for `setupFiles`, `globalSetup`, `snapshotSerializers`, `runner`,
  `snapshotEnvironment`, `diff`, `workspace`, a custom `pool` or coverage provider,
  the files the configuration loaded with `require`, and the modules its own loader holds. Say the
  root `vitest.config.js` names `./src/setup.js` and your tests live in `web/`: Vitest, run in
  `web/`, finds that configuration above it and loads `web/src/setup.js`, which the text reading
  does not see. A change to `web/src/setup.js` now makes the line `violated`: `web/src/setup.js
  (Vitest loads it with setupFiles, by Vitest's own account of the code before the change)`.

  Some names Vitest resolves only when it runs a test, so no loader sees them while it starts: the
  environment (`environment`, `environmentMatchGlobs`, and a comment `// @vitest-environment repo`
  or `@jest-environment` in a test file), the pools of `poolMatchGlobs`, and what its workers load
  first (`--import`, `--require`, `-r`, `--loader`, `--experimental-loader` in
  `poolOptions.<pool>.execArgv`, in the configuration's `env.NODE_OPTIONS`, or in
  `process.env.NODE_OPTIONS` as the configuration's own code leaves it, which Vitest's workers
  inherit). The script resolves each without loading it; the check reads the comments from git,
  from each test file it runs. Say `src/price.test.js` starts with `// @vitest-environment repo`,
  and `vitest-environment-repo` is a package of the repository: a change to `packages/env/index.js`
  makes the line `violated`: `packages/env/index.js (Vitest loads it with @vitest-environment in
  src/price.test.js, ...)`. Vitest gives its workers conditions of its own (`--conditions
  development`), so which file a package name gives is not the check's to guess. A file that the
  workers load first by another package's name (`--import @repo/pre`) counts as the package's whole
  folder, and as each file outside it that its `main` or `exports` name: a change to any file in
  `packages/pre` makes the line `violated`. One loaded by your project's own package name, or by an
  entry of its `imports` (`--import #pre`), counts as each file that the matching entry of
  `exports` or `imports` names under any condition: with `"imports": { "#pre": "./tools/pre.mjs" }`,
  a change to `tools/pre.mjs` makes the line `violated`, and a change elsewhere in your project
  does not. A name that resolves to no file or package, an entry that names no file the check
  finds, and a worker option that is not one of the harmless ones below, make the line `unknown`.
  What such a file imports is not followed.

  Vite, too, reads two configurations of its own only when it transforms a file in the test runs:
  its PostCSS configuration, with what `postcss.config.js` imports and what its plugins load (a
  Tailwind configuration and what that requires), when it transforms CSS; and the `tsconfig.json`
  nearest to a TypeScript file, with each file it names in `extends`, when it transforms
  TypeScript. The script has Vite read both while Vitest starts, under the gates, with Vite's own
  functions and nothing written: `preprocessCSS` on an empty stand-in CSS file under each project's
  root, and `transformWithEsbuild` on an empty stand-in TypeScript file in each folder of the base
  commit that holds a `tsconfig.json` git tracks (inside a project's root or not), and in the
  folder of each configuration file.
  Say `postcss.config.js` imports `./tools/postcss-price.js` and the change edits that plugin: the
  line is `violated`: `tools/postcss-price.js (Vite loads it with the PostCSS configuration, when it
  transforms CSS in the test runs, ...)`. Say `tsconfig.json` extends `@repo/tsconfig/base.json`
  and the change turns off `useDefineForClassFields` there: `packages/tsconfig/base.json (Vite
  reads it as the tsconfig.json of a folder or what that extends, ...)`. For the CSS stand-in only
  what Node loads counts, not what a plugin reads with `fs`: Tailwind and the like scan your
  sources that way, and a change to a source is no change of the build. Where Vite fails on a
  stand-in, the line is `unknown` with the first line of why, save where the chain of a
  `tsconfig.json` is broken in the code before the change (tsconfck, which Vite bundles, says so by
  its code; the check keeps only that code and the file, never the message, which can echo what a
  file holds).

  Which files a chain reads is decided only when Vite transforms TypeScript in your test runs, by
  what each tree holds then, and the start's names cannot say it. Say `tsconfig.json` extends
  `./config/tsbase` and the code before the change has `config/tsbase.json`: Node takes
  `config/tsbase.js` before it, so where the change adds that file, every test run after the change
  reads it, and the start, which read `config/tsbase.json`, saw no change. So the check measures
  every chain the start read, broken or not: after the start and before any test runs, a probe of
  its own (Node with a hook of the check's, Vite from where the start found it, nothing else loaded
  once it reads) has Vite read the chain of each folder in your working folder and in each tree the
  check will run a test in, as those test runs have it. For each it notes the result (read, or
  tsconfck's code) and which files of that tree Vite resolved and read, with their hashes; a file
  outside the tree or in `node_modules` is left out, as it is the same for every tree. Each tree
  must read each chain as the code before the change does. Here the code after the change resolves
  the extends to another file, and the line is `unknown`: `the top folder (...; the tsconfig.json
  chain of this folder is not read the same in the code after the change as in the code before the
  change: Vite resolves or reads other files there, or files that hold other things)`. A change of
  the code alone leaves every chain as it was. A broken chain is measured the same way. Say
  `test/fixtures/missing/tsconfig.json` extends `./does-not-exist.json`: where every tree fails on
  it alike, the line stays as it was; where the change adds
  `test/fixtures/missing/does-not-exist.json`, the line is `unknown`: `test/fixtures/missing (...: there Vite reads it without failing, before
  the change Vite fails on it (EXTENDS_RESOLVE))`. Where your working folder reads a chain otherwise
  than the code before the change (an install of its own in `apps/web`, the
  `.svelte-kit/tsconfig.json` a framework generated there, or a link of `node_modules` to a package
  of your repository, which every tree reads through the same link into your working folder), the
  check reads it once more on the code before the change, with your working folder's `node_modules`
  on the way of the chain (a link to a package of your repository then leads to that package as it
  was before the change) and the generated files copied in, and compares. The same: the line stays
  as it was. Different (the change edits a file of that chain, or adds `base.js` beside the
  `base.json` that an `extends: "@repo/cfg/base"` named): `unknown`. The check does not ask whether
  a test run reaches your working folder there: where the change edits
  `packages/typescript-config/nextjs.json`, which only `apps/web/node_modules` links, the line is
  `unknown` even when no test imports `apps/web`. A broken chain under your Vitest configuration
  file, or under a file it imports, is always `unknown`: Vite bundles those with esbuild, which
  reads that chain by itself and only warns, so the check cannot measure it. The measure is made
  before the tests run (a test that writes into its tree could still change a chain), models Vite's
  own transform only, does not compare files outside a tree or in `node_modules`, reads your working
  folder as it stands then, and holds only the `node_modules` on the way of the chain. It runs on
  every check of a Vitest project with a `tsconfig.json`: one short process (about an eighth of a
  second for one folder, a second for 200, four for 1000), and a second one where your working
  folder reads a chain otherwise, as in a workspace whose `node_modules` link a package of your
  repository.

  An `extends` that is a list has one more trap. tsconfck turns the list round in what it keeps of
  the file each time a chain reaches it through `extends`, so it reads the list in one order and
  then in the other.
  Say `tsconfig.base.json` extends `["./config/recommended.json", "./config/node20.json"]`, which
  set `target` to ES2016 and ES2022, and `src/tsconfig.json` and `lib/tsconfig.json` both extend
  it: the folder Vite compiles first gets ES2022, the other ES2016, and which comes first depends
  on the tests and how they are scheduled, which a change can alter. A file read without an
  `extends` (as a folder's own `tsconfig.json`, or named in `references`) is read through a copy and
  turns nothing, but it reads the list as the reaches before it left it: a `tsconfig.json` whose
  `references` name `tsconfig.base.json`, which `src/tsconfig.json` extends, gets one order or the
  other too. A list file that no `extends` reaches keeps its order however often it is read. The
  check rests on this, as runs on Vite 7.3.8 show; a tsconfck that turned the list on a read would
  not be seen. So where the probe's record of the code before the change shows a file that extends a
  list, the check runs one more short process (about a tenth of a second for a few folders, a
  second and a half for 1000). It first counts: it has Vite read the chain of each folder again,
  each with a cache of its own, and counts each list file once where it is a folder's nearest
  `tsconfig.json`, once for each `extends` that leads to it, and once where a folder's chain reads
  it otherwise (`references`). Where a folder does not read its own `tsconfig.json`, its cache is
  not its own, the check cannot count, and the line is `unknown`, saying so. A list file that at
  least one `extends` leads to, and used at least twice, is then extended by two roots of the check's own, one after the other, and the check
  compares, by hashes, the options Vite hands esbuild the first and the second time. The same:
  nothing is said. Different: the line is `unknown` and names the file and the options that
  differ, by name only: `tsconfig.base.json (tsconfck, which Vite bundles, turns round the list of
  files this file extends each time it reaches the file, ...: the two orders give Vite other
  compile options (target), so which options a folder gets depends on how often Vite reached the
  file before it, ...)`. The way out: set that option in the list file itself (its own
  `compilerOptions` win over what it extends, in either order); then both reaches agree and the
  check is silent. The measure covers the options Vite hands esbuild, not `include`, `exclude` or
  `files`; a plugin with a tsconfck of its own, and Vite's dependency optimiser (off in Vitest by
  default), are outside it. The check does not know in which folders your tests compile
  TypeScript, so such a list is `unknown` even where no TypeScript is compiled; and it counts the
  reaches, not whether their order can change, so a chain that reaches the file twice by itself,
  or a `tsconfig.json` whose `references` each extend it, is `unknown` too, though there each
  folder gets the same options in every run.

  Two gates keep the change's code out of the start, one in each loader: a hook of the check's own
  in Node, and a plugin of the check's own in Vite, which reads files that Node does not see (a
  configuration or a package written in TypeScript). Each writes down every file it is asked for.
  When it is asked for a file of your working folder outside `node_modules`, it gives the file at
  the same path in the copy, or refuses it when the copy has none; it never loads your working
  folder's file, not even one equal to the copy's. Say an installed package `bridge`, written in
  TypeScript, imports `@repo/b`, and the change edits `packages/b/index.js`: the install's link
  leads into your working folder, the plugin gives Vitest the copy's `packages/b/index.js`, and the
  line is `violated`: `packages/b/index.js (Vitest asked for it in the working folder while it
  started, and the check gave it the copy's file, ...)`. The gates give the guarantee. The copy
  also gets `node_modules` folders of its own: they link the packages you installed (`.pnpm` is
  linked whole), but a package of the repository that `node_modules` links into your working
  folder (`@repo/test-config` leading to `packages/test-config`) is linked to the same folder of
  the copy. It gets them where the check's test runs get them, in your project's folder and the
  folders above it, and nowhere else, so what the start reads of a `tsconfig.json` chain is what the
  test runs read: an install of its own in `apps/web`, which the test runs of a project at the top
  do not link, the start does not use either. Where that would take more than 1000 such folders,
  the line is `unknown`. Say
  `vitest.config.js` imports `@repo/test-config` and the change edits
  `packages/test-config/index.js`: Vitest, started on the copy, loads that package as it was before
  the change, and the line is `violated`: `packages/test-config/index.js (Node loaded it while
  Vitest started, by Vitest's own account of the code before the change)`. The same goes for a
  dynamic `import()` with a computed path, `workspace` given as a path, a `root` in another file,
  an import through `#` or a folder's `main`, and `createRequire`. The check removes these folders
  when Vitest ends; your test runs still use your own `node_modules`.

  The rule behind the gates: every way the start can reach a file of your working folder outside
  `node_modules` (Node's loader, Vite's loader, a read through `fs`) gets the copy's file or is
  refused, and every way to leave the start's thread is refused, save what Vitest starts itself;
  what those let-through processes read, they read by themselves, and no gate sees it.
  So the hook also answers `fs` reads (`readFile`, `open`, `openAsBlob`, their sync and promise
  forms, a read stream, the file read by `copyFile`, `cp`, `link` and `rename`, and the file that
  `process.loadEnvFile` reads in Node's own code) with the copy's file, or refuses them; `stat`,
  `readdir`, `realpath` and `exists` are left alone. Say `vitest.config.js` calls
  `process.loadEnvFile('tools/test.env')` and the change adds `NODE_OPTIONS=--import
  ./tools/setup.mjs` to that file: the line is `violated`: `tools/test.env (the configuration read it
  while Vitest started, ...)`. Say an installed
  package loads `@repo/b` with its own lookup and `readFileSync`: it reads the copy's
  `packages/b/index.js`, and a change to it makes the line `violated`. Each file of the copy so read
  counts: say `vitest.config.js` reads `tools/vitest.json` with `readFileSync` and spreads it into
  `test`; a change to that file makes the line `violated`: `tools/vitest.json (the configuration
  read it while Vitest started, ...)`. And the hook refuses a child process, a
  `worker_threads.Worker`, `module.register`, `process.binding` (for every name: Node's internal
  bindings go round the gates, and Vitest's own start uses none) and an inspector session or
  `inspector.open` (a session reaches the same internals; Vitest opens the inspector, and coverage
  its session, only in its workers), and lets through only esbuild's
  service (with which Vite bundles the configuration) and the commands with which tinypool counts
  the CPUs. A configuration that starts anything else while Vitest starts makes the line
  `unknown`: `the top folder (its configuration starts a process (node tools/gen.mjs) while Vitest
  starts, ...)`. Another version of tinypool or esbuild (or esbuild on Windows, which has no `bin`
  folder) can do the same. The start passes Node, in the environment, the flag
  `SDLC_VITEST_START=1`, `CI=1` and `ESBUILD_WORKER_THREADS=0`, and a temporary folder of its own
  (`TMPDIR`, `TMP` and `TEMP`), empty, which it removes when Vitest ends; no other path. The last
  flag makes esbuild's sync API (`transformSync`, `buildSync`) start its service as a process, which
  is let through, and not on a thread of its own, which would be refused. The temporary folder keeps
  out a cache that an earlier run left in the machine's: jiti, with which Tailwind 3 loads its
  configuration, keeps compiled files in `node-jiti` there and runs one again where its name and
  the hash it ends with match, and no gate sees it.

  The line is `unknown`, and no test runs, where Vitest gives no account (not installed, it fails;
  the line then gives the first line of Vitest's error), where a project has a loader of its own
  that holds modules (the plugin stands on the configuration's own Vite server only),
  where the configuration it took lies outside the copy (a `vitest.config.js` in the temporary
  folder above the copy is not believed), where it names a folder and the change touches a file in
  it, a file of your working folder that git does not track, or one the change does not touch (the
  check cannot tell what else Vitest read there). Node reads `NODE_OPTIONS` before the hook, so the
  check lets through only options that cannot name code: the sizes `--max-old-space-size=N`,
  `--max-semi-space-size=N` and `--stack-trace-limit=N`, `--dns-result-order=ipv4first` (or
  `ipv6first`, `verbatim`), `--enable-source-maps`, `--no-warnings`, `--no-deprecation`,
  `--trace-warnings`, `--trace-deprecation`, `--openssl-legacy-provider` and
  `--experimental-vm-modules`. Anything else in it (another option, a quote, a backslash, a tab)
  makes the line `unknown` without a start. VS Code's debug terminal, for one, sets a quoted
  `--require`: run the check in a plain terminal, or with `NODE_OPTIONS` unset. The line is also
  `unknown`, without a start, when your temporary folder lies inside the repository. Under
  `LANG=C` (a container with no locale set, say), Java names files in ASCII: a file the start
  reports with another sign in its name, such as `packages/café/tsconfig.json`, makes the line
  `unknown`, naming it as `packages/caf?/tsconfig.json`; run the check under a UTF-8 locale
  (`LANG=C.UTF-8`) to have it read. The start only raises
  the line: it never turns `violated` or `unknown` into `satisfied`.

  What it promises: in the start, neither Node nor Vitest's own loader loads a file that git tracks
  and that the change touches. What it does not see: a file that the change adds and that the
  configuration would take up (a new project matched by a glob, a new file in the place of an
  import), what a setup file imports, what a global setup file does when it runs (it may set
  `NODE_OPTIONS` for the workers, say: the start never runs it), installed packages, a file in `node_modules` that git does
  not track even where it holds the change's code (an install copied from your working folder, a
  package of the repository hard-linked or copied in), files in the folders above the copy, where
  Node and Vite also look, what a file that Vitest resolves late imports, and what a native addon
  of an installed package reads or starts (it does not go through Node's `fs` or loader; Tailwind
  4's scanner, say). Nor does it see what esbuild's service, which the start lets through, reads by
  itself: a configuration that asks it for a file of your working folder (`esbuild.build` on a path
  that leads there through a link under `node_modules`, say) gets the change's file, and no gate
  sees it. Nor configuration that a CSS file names in its own text (Tailwind 4's `@config` and
  `@plugin`), which Vite loads only when it transforms that file; nor configuration that a plugin
  of the project loads only when it resolves or transforms a file (a Babel configuration, say);
  nor a file of a name not on the list that a PostCSS plugin reads only with `fs`; nor a
  `tsconfig.json` that git does not track or that lies above the copy, nor what a file that git does
  not track sets or extends where a `tsconfig.json` extends it. A Node without
  `module.registerHooks` and Yarn
  Plug'n'Play (no `node_modules`) make the line `unknown`. It was proven with Vitest 3.2.4 and
  Node 26.7 only.
- **Parent and module POMs under another name.** Maven builds a project with its parent. Say
  `pom.xml` holds `<parent>...<relativePath>build/parent.xml</relativePath></parent>`. A change to
  `build/parent.xml` (one that adds a `testResource` that maps a folder of fixtures into
  `META-INF/services`, say) changes the build as much as a change to `pom.xml` would. So it makes
  the line `violated`: `build/parent.xml (the parent POM that pom.xml names with relativePath)`.
  The same holds for a file that a `<module>` names, also in a profile, and for the parent of a
  parent, read from that parent's own folder, up to 16 files deep; past that the line is
  `unknown`. A `relativePath` that leaves the repository or names no file in it names nothing
  (Maven then takes the parent from a repository), and a `relativePath` or `module` in an XML
  comment is not read.
- **The POM that `.mvn/maven.config` names.** Maven takes the lines of `.mvn/maven.config` as
  its arguments. Say it holds the two lines `-f` and `project.xml`: then `project.xml` is the
  POM, and a change to it changes the build as much as a change to `pom.xml` would. So it makes
  the line `violated`: `project.xml (the POM that .mvn/maven.config names with -f)`, and the
  parent and modules `project.xml` names count as a `pom.xml`'s do. Any other file the config
  names (a settings file after `-s`, a file a `-D` property names) counts too. Where the check
  cannot be sure what the config names (an `-f` file the commit does not hold, a folder, a line
  with a quote, `$` or `\`), the line is `unknown` for every change, and the tests do not run.

Both are read through links the way the names of the list are: when `lnk` is a link to `real`
and the configuration names `./lnk/setup.js`, a change to `real/setup.js` counts, and so does a
change that leaves `lnk` alone but points a link on its way elsewhere, so that `lnk/setup.js` is
another file after the change.

The line of the scenarios and the line of what must stay true read every run the check made of
the test's file after the change: their own run, and the runs the last line made of a file the
change adds or edits. A test that fails in any of them fails, and the detail says in how many runs;
it passes only where it passes in all of them. A scenario in a Vitest file that does not load after
the change (Vitest reports one failed case named after the file) is `violated`, the whole file or
`path#name`; so is a scenario whose JVM class stops in its set-up after the change (`@BeforeAll`,
`@BeforeClass`), as the class then runs none of its tests. What must stay true is run before the change on the commit the branch started from
with only its own test files put over it, as they are now: the change's other tests are not there,
so a new test that calls a method the base does not have cannot stop it from compiling. One that
fails there, or does not compile or load there, does not describe what was true and is `violated`,
also where the change edited it; the detail then says it ran as the change has it. Where several
of them do not compile or load together there, each is run alone there. One the change deletes is
`unknown`, and the detail says the change deleted it.

The last line, the change's own tests, is `violated` when a new test passes before and after the
change, a changed test fails after it or its file does not compile or load (in any run after
it), tests that ran before the change do
not run now (an edited test file runs fewer tests after the change than passed in it as it was,
in every run, whatever became of them: deleted, skipped or hidden), or a test that passed before
the change fails as it was on the change, in every run, and was taken out of the way in every run
after it that the check made. The line says how many tests stand behind each of these, "at least
N" where the counts of a file prove only a least number. Which tests are new, ran before or are
gone is read from a run of each edited test file as it was, on the commit the branch started
from; whether the change broke a test it took away, and whether the change of the code alone may
account for tests that do not run now, from a run of that file as it was on the code after the
change (see [sdlc check](09-check.md#which-tests-are-new-gone-or-switched-off)). A test is known
by its exact name, and what names cannot tell is decided by counting the tests of each file; a
count says how many, never which, so these verdicts name the file, and the count of tests that do
not run now never says which change, of the tests or of the code, took them. Tests that ran and
do not run now need no list of the tests after the change: each test that passed as it was, at
the first try, ran, and a test hidden in a skipped case or an empty report does not run. They are
not said where the file as it was reported a test that failed or threw (a choice: that file did
not pass), nor where the file as it was runs no more tests on the code after the change than the
file does now, in any run of it there that gave a usable report (the change of the code may have
taken them). Other counts are taken only from
reports that list every test they rest on: a test that failed or threw may stand for a fault
outside the tests, a skipped case for any number of tests (an ignored class, a disabled factory),
a report with no test at all for a class stopped in its set-up, and a case the build ran again
(Surefire's `rerunFailingTestsCount`; Vitest's `retry`, as Vitest itself counts it) for a set-up
that failed and was run again. So new tests are
counted only where the report as it was holds no failure and no case the build ran again,
reports a test and skips each case as often under its name as the other, and old tests taken out
of the way only where no report after the change holds a failure. A case that failed every time
the build ran it failed; one that passed only when run again is not counted as a test that ran,
and is not one result. What only such a report would prove is `unknown`, and so is an old test the
run of its file as it was, on the code after the change, could not judge (it did not compile,
load or report it), or that fails there only beside the other edited test files as they were
(its file alone, on the code after the change, does not fail). A test of a file that had to be run
alone before the change, that passes after it only beside the other changed test files, is
`unknown` too, and so is every pass of a file whose runs do not say which tests passed at the first
try (a version of Vitest that does not count retries): that file is judged by its failures alone.
Every verdict is made from every run the check made, each run as it was with
each run before and after the change, and a verdict of a test stands only where they all agree.
Every difference among a file's reports, between the file as it was and after the change and
from run to run, is answered by some line of the check; one no rule answered for is printed as
`unknown` or as different results from run to run, never passed. Where the counts cannot tell two
stories apart, one of them fine (a test renamed, or one deleted and another written; an old test
the change breaks, renamed and rewritten for the new behaviour, or taken out and a new test
written; a row the change of the code took away), or runs disagree, the line is `unknown`, not
`violated`, and a review decides. A test replaced by
another under its own name, in a file whose list of tests stayed the same, is not seen (see the
limits of
[sdlc check](09-check.md#limits)).

A test file the change only moved (deleted, and added elsewhere with the same lines, or for a
JVM class the same but for its `package` and `import` lines: see
[Moved test files](09-check.md#moved-test-files)) has the lines it had. Its detail line says it
moved and from where; it counts toward none of the numbers of the line. Its run as it was, at its
old path, is compared with it by counts, as its names changed with the move: where it reports as
many tests as it had, none of them is new and none is removed; a move after which fewer tests run,
or a test fails, or after which it reports more tests than it had so that new tests pass on both
sides by count (a source of rows, in the code or in what it imports, gave it more), is `violated`
as for any file; a pure move is not. A test file moved and edited on the way is a deleted file and an added one,
whose tests are new.

A test counts as approved with the mandate where the file it is said of is a locked file, and as
written with the change otherwise. The tests of an abstract test class of the change run in the
classes that extend it and are said of their files (see
[Abstract test classes](09-check.md#abstract-test-classes)). Such a test was written in the abstract
file, with the change: it counts as written with the change, also where the mandate locks the file
it is said of, which the change did not touch
(`src/test/java/demo/ACalcTest.java  halves: fails before, passes after (a test written with the change)`).
Where the check did not judge them all (the files of the change fail it already, a class file was not
read, or looking for them failed), each line it gives for that under Not checked is a detail line of
the change's own tests. A scenario in an abstract
test file is not followed into those classes: it is not found among the tests that ran, and the
line of the scenarios is `unknown`.

A test that throws before the change, the same exception in every run, and passes after it
counts as one that fails before and passes after. The line says how many of them failed by an
exception, and each detail line names the exception, as an exception from another cause (a
broken set-up) counts too. An exception that says the code the test calls did not exist or did
not link, or one from outside the test, leaves the test `unknown` (see
[sdlc check](09-check.md#how-to-read-the-test-results)). For Vitest that is a `TypeError` that
says a thing is not a function or not a constructor, or cannot read a property of `undefined` or
`null`, or a `ReferenceError` that says a thing is not defined, unless Vitest says it was thrown in
a file of the code under test: there it is a fault of that code and counts. Thrown in the test
itself, it cannot be told from a test that reads what the code returned, so it is `unknown`.

By default, `OUTSIDE` and `violated` give exit 1. `AMENDED` and `unknown` are advisory.

## Requiring approval and evidence

```sh
sdlc check --mandate fix-search --require-approval --require-evidence
```

- `--require-approval` needs a current local approval and an in-scope change. A missing or stale
  approval or unrelated edit gives exit 1 before project tests start. A person must review and
  approve the mandate. This flag never creates an approval.
- `--require-evidence` requires every reported obligation to be satisfied and any approval concern
  to have a named test. Missing or inconclusive evidence gives exit 1. Use it with test execution.
- Add `--acceptance ../review-tests` for [reviewer tests](09-check.md#independent-acceptance-tests)
  in a separate copy. A failure or incomplete run gives exit 1 even with good regression evidence.

The flags work independently. Local approval is recorded on this machine and does not establish
an independent reviewer identity. The advisory PR report remains separate and runs no project tests.

## The saved verdict

`sdlc check --mandate` also adds its verdict to `sdlc/mandate-verdicts.jsonl` in the repository's git
folder, beside the approvals: one JSON line per check, the newest last. It is in no commit and no
clone, and each linked worktree has its own (`git rev-parse --git-path sdlc/mandate-verdicts.jsonl`
names it). A tool such as Visp Book reads it to show whether a mandate was checked. The kit itself
never reads it: a saved verdict approves nothing and unblocks nothing.

| Key | Holds |
| --- | --- |
| `verdict` | The format: `v0` |
| `id`, `blob` | The mandate, and the blob id of its file's bytes as they are on disk. Where git changes line ends (`core.autocrlf`), git's own id of the file is another |
| `base`, `tree` | The commit the change is measured from (git's empty tree in a repository without a commit), and the tree of the working tree that was judged |
| `scope` | `INSIDE`, `AMENDED` or `OUTSIDE` |
| `exit` | The exit code of the command |
| `at` | When the check ended, in UTC |
| `obligations` | One entry per line of the evidence: `name`, `state` (the words of the table above; `not run` also for a check that was blocked) and `what`, the line as printed |

The names are `locked_tests`, `build_unchanged`, `scenarios`, `must_stay_true` (only where the
mandate has it) and `witness`, the change's own tests. `approval_concern` is there, as `unknown`, when
the approver named no test for their own sentence. `acceptance` is there with `--acceptance`: `violated`
when a reviewer's test failed, `unknown` when one was incomplete or they could not be run (exit 3). The
`what` of these two is a fixed text, not a printed line. What a test printed is not saved.

- **It is a note of this machine, not a proof for someone else.** Any program you run can write that
  file, the change's own tests too. The guard refuses an agent's plain writes to it, which is not a
  lock ([limits](06-guardrails-reference.md#limits---be-honest-with-your-team)).
- **It speaks of one text and one tree.** After an edit of the mandate its `blob` is another; after an
  edit of the code the tree is another. A reader has to compare both before it calls the mandate
  checked.
- A verdict that cannot be saved is printed all the same, with the same exit code and a line on
  standard error. A full disk can leave a line that was cut off: skip a line that is not JSON.
- A check stopped from outside (a signal) after it printed its verdict may leave no line.

## What a verdict does not say

- That the change is correct. The tests and the code come from the same author.
- That the mandate was approved before the work was done. It says this text was approved.
- Anything about an obligation marked `unknown`.

## Limits of version 0

- Approval is yours alone and lives in the repository's git folder on your machine. A clone
  does not carry it, and nobody else can check it. Approval by another person, read from the
  code host, is the next step.
- Local tests can run under Maven (Surefire), Gradle (its task `test`), Jest and Vitest. A Gradle test
  is named by its method, as Surefire names it, also where Gradle's report gives only its display
  name ([docs/09](09-check.md#which-tests-it-can-run)).
- `scope.apis` is accepted and not checked.
- A locked test is locked as one file. What it imports (a helper, a fixture, a resource) is not
  locked, and the run before the change of what must stay true takes those from the base, so a
  change can weaken a `mustStayTrue` test through its helper while that line stays `satisfied`.
  If the helper matters, lock it too: name it in `oracle.locked`, and the first line is then
  `violated` when the change edits it.
- The line of the change's own tests reads its own runs, not the run of the scenarios: a test
  that fails only in that run makes the line of the scenarios `violated` while the last line can
  say it passes after the change. The command fails all the same.
