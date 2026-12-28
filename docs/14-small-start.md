# 14. The small start

One file, one command, one answer about your own project. It installs nothing and asks nothing.

```sh
java -jar sdlc.jar
```

Run it in the root of your project. It needs Java 17 or newer and Git, and the packages your tests need
must be installed, as for your normal test run. `sdlc.jar` comes with the kit's
[releases](https://github.com/djkeshawa/agent_sdlc_kit/releases) from the next release on. Until then
`python3 -I packaging/start.py` builds it from a checkout of the kit (Python 3.10+, JDK 21+), as `dist/sdlc.jar`.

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
mutation testing asks the same question with invented bugs.

`sdlc.jar` is plain Java and has been tried on Linux. Nobody has tried it on Windows yet.

## Ask it of new changes

This command looks at the past. [The kit](../README.md#install-and-try-it) asks the same question of the change in front of you:
`java .agent/Sdlc.java check` runs the new test on the code before and after the fix ([docs/09](09-check.md)). In a project with
the kit, the command of this page is `java .agent/Sdlc.java bugs`.
