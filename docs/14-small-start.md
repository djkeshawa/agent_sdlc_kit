# 14. The small start

One file, one command, one answer about your own project. Nothing is installed until you ask for it.

```sh
java -jar sdlc.jar
```

Run it in the root of your project. It needs Java 17 or newer and Git, and the packages your tests need
must be installed, as for your normal test run. `sdlc.jar` is not in a release yet: `python3 -I packaging/start.py`
builds it from a checkout of the kit.

## What it does

Think of a fire drill. You do not wait for a fire to learn whether the alarm works.

1. It reads your Git history and picks small commits that look like bug fixes.
2. It copies your last commit to a temporary folder and takes one fix back out, as `git revert` would.
   The old bug is now back in today's code.
3. It runs your tests: those that came with the fix, then those near it, then all the others. A test that did not
   come with the fix must fail with the bug, pass without it, and fail with it again before it counts.
4. It says whether one of them failed, and does the same with the next fix.

By default it takes the five newest fixes that still come out cleanly, and stops after five minutes.
Your project stays as it is, also changes you have not committed. Ctrl-C stops it and removes the copy.

## How to read an answer

| Answer | What it means | What to do |
| --- | --- | --- |
| `CAUGHT` | A test that passes today fails, hangs or no longer starts with the old bug back | Nothing. This bug cannot return unseen |
| `UNNOTICED` | Every test that could run still passes | Read the commit. If it was a real bug, a test is missing. If not, nothing is |
| `NO BUILD` | The project does not compile with the bug back | Nothing. The compiler notices |
| `UNCLEAR` | It cannot be judged here, with the reason: a test near the fix does not run on this computer, only a part of the fix comes out, or the time is up | Read the reason. Often `--build` or `--minutes` helps |

`UNNOTICED` is a question, not a verdict. Some commits are called a fix and change nothing a test could see:
a refactoring, a faster way to the same result, a message. So look before you act. In Express, for example,
`fix: enhance req.acceptsCharsets method` only writes the same thing in newer syntax. Commits with words such as "enhance"
or "tidy up" are left out, but no list of words finds all of them. Where a small commit came with a test and does not
call itself a fix, the answer says so.

Under the answers stands a short task for your coding agent. It reads the commit first. Where that fixed a real bug, it
writes one test and proves it with the same command:

```sh
java -jar sdlc.jar bugs 31ea74cdd893
```

With commits named, it ends with exit code 0 when all are noticed, 1 when one is not, and 2 when there is no answer.

| Option | What it does |
| --- | --- |
| `--max N` | How many fixes to put back. 5 without it |
| `--minutes N` | When to stop. 5 without it |
| `--build "npm run build"` | A command to run in the copy before the tests, where they test built files. No install: the copy uses the packages you have |

### What it cannot see

- A bug nobody has fixed yet. It asks about the past, because there the right answer is known.
- A fix whose code has changed too much since. It is left out, and the count says so.
- Tests of other tools (AVA, tap, Jasmine, Karma, pytest). It says which tools it can run.
- Integration tests that a normal local run leaves out.

Your tests run as you, with your permissions. Use it on code you trust.

The idea is not ours alone. Tools such as [Bite](https://pypi.org/project/bite-check/) replay past fixes too, and
mutation testing asks the same question with invented bugs. Here it is the first step, and the same question is
then asked of each new fix your agent makes.

## Keep it for your coding agents

```sh
java -jar sdlc.jar add                 # check and lessons, five files
java -jar sdlc.jar add ticket-check    # one more
java -jar sdlc.jar features            # what there is, with the files of each
java -jar sdlc.jar remove              # all of it out again
```

| Feature | Files | What your agent does |
| --- | --- | --- |
| `check` | `.agent/bin/sdlc`, `.agent/bin/sdlc.cmd`, `.agent/.gitattributes`, a part of `AGENTS.md`, `CLAUDE.md` | After a bug fix it runs `sdlc check`: the new test must fail without the fix |
| `lessons` | a part of `AGENTS.md` | It writes a rule you tell it into `docs/agent/lessons.md`, and reads that file before it codes |
| `ticket-check` | `.claude/skills/ticket-check/` | `/ticket-check` sends a fresh agent to compare the change with its ticket |
| `guard` | `.agent/sdlc.yml`, `.claude/settings.json`, `.github/hooks/guardrails.json`, a part of `.gitignore` | A hook refuses force pushes, pushes to protected branches, reading credentials and switching tests off |
| `workflow` | the whole kit | The [delivery workflow](04-daily-workflow.md), with the [guided setup](02-setup.md) |

- **Your own text stays.** A part goes into `AGENTS.md` between two marks. `remove` takes out what is between them and
  leaves every other byte as it was. `.claude/settings.json` is written in standard form while the guard is in it, and
  gets the form it had in Git back.
- **What you changed stays.** A file that somebody edited since is kept and named, so you can decide.
- **Nothing is overwritten.** Where a file is in the way, nothing at all is written.
- **Your team needs the program too.** The launcher `.agent/bin/sdlc` looks for it in your own cache folder, under its
  checksum. A colleague gets the same `sdlc.jar` and runs `java -jar sdlc.jar add` once. A program built for a release is
  fetched by the launcher itself, and used only if its checksum is right.
- `remove`, `add guard` and `add workflow` are for a person. Under a coding agent they are refused.

`sdlc.jar` is plain Java and has been tried on Linux. Nobody has tried it on a real Windows machine yet, its launcher
`.agent/bin/sdlc.cmd` in particular, nor the files in a live Copilot session. Try both once before you tell your team.

## Add a feature

For people who change the kit. A feature is a folder in `packaging/start/features/`, and no code:

```text
packaging/start/features/<name>/
├── about.txt     what a person gets, in one line. A second line can say what it costs
├── files/        files that go into the project as they are, at the same path
├── blocks/       text that goes into a file the project may have already, between two marks
└── merge/        JSON whose lists are added to those of a file the project may have already
```

1. Make the folder. Keep it to a few small files: every file is one more that each agent session lists and reads.
2. Call the tool as `.agent/bin/sdlc` in your text. A feature that names it brings `check` with it.
3. A new command goes into `template/.agent/src/sdlc`, with self tests, as for the rest of the kit.
4. Build and test: `python3 -I packaging/start.py && python3 -I tests/e2e/start.py dist/sdlc.jar`.
   The test adds and removes every feature, and compares the project before and after, byte by byte.
5. Only what a new project needs on its first day belongs in the small start (`SMALL` in `Features.java`).

To build a program that the launcher can fetch by itself, name the address of the release it will have:
`python3 -I packaging/start.py --url https://…/sdlc.jar`.
