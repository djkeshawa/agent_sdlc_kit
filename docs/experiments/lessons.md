# Can a corrected mistake become a check?

A trial of [`lesson learn`](../13-lessons.md) on this repository's own history, 26 December 2026.

## How it was done

From the 1,151 commits of `main`, a script took every small fix: its message speaks of a bug, a fix or
something wrong, and it changes at most 3 files of code and 40 lines. That gave 52 commits. 35 of them were read
one by one, chosen by their place in the list and not by their content: 20 by the author of the feature,
15 by three coding agents that saw only what the tool prints and had at most five tries per fix.

## What came out

| | Author, 20 fixes | Agents, 15 fixes | Together |
| --- | --- | --- | --- |
| A useful check: it would find the mistake in another file, with other names | 6 | 1 | 7 |
| A narrow check: proven, but it finds little more than its one old line | 3 | 7 | 10 |
| Only a test can show it | 9 | 5 | 14 |
| Neither: wording, or no mistake at all | 2 | 2 | 4 |

So about one fix in five gave a check worth keeping. Most mistakes here were in logic, where the proof is the test of the
fix. The tests of this repository are no Maven, Gradle, Jest or Vitest tests, so `--test` could not run on
these 14, and the trial says nothing on how well it would do. It was tried on a made-up shop only.

Without `--find` the tool reads checks off the fix by itself. It had one to offer for 17 of the 52 fixes. The agents
saw one for 4 of their fixes, and none of those was the mistake. They are a start, no more.

## The best case

On 16 November a fix replaced `path.getFileName().toString()`, which fails for a path without a name, by a
helper. The same code was written again in **8 commits** in the five weeks after, and taken out again by later fixes:

```text
$ java .agent/Sdlc.java lesson learn e9a12a41 --find '.getFileName().toString()'
Proven: the check finds the mistake before e9a12a418397 and not after it.
...
The code today has no other place like it.
In the last 1000 commits: written in 3 commits before the fix and again in 8 commits after it:
  7b93024a3  2026-12-23  Name the scratch folder only where a script there would run
  7e2a98420  2026-12-21  Share closed directory listings and reuse file attributes during tree scans
  5e35800d7  2026-12-21  Share path expansion across guard checks and bound wildcard walks
  ...
```

Some of the eight checked for null first, so they would not have failed, but they broke the static analysis of the
kit, and later fixes took them out. A lesson would have said so at the edit.

Two more fixes had later repeats: `git diff` without `--ignore-submodules=none` (99ce9b17, 2 commits
after it) and a pattern matched on a whole file with its comments (f1e33d7e, 3 commits after it). Whether each of those was a
mistake again was not judged.

## What the trial changed

The agents' reports led to these changes: `...` beside a comma also stands for no argument, a `*.md` without a folder is for
every folder, the answer lists the places that a failed check found, says where `--without` is looked for, and asks whether a
check that has only ever found one place is too narrow.

## What it does not show

- Nobody measured whether a team makes fewer mistakes with lessons. The counts say what could be watched for.
- "Useful" and "narrow" are judgements of whoever wrote the check.
- One Java tool is not a Spring Boot service. A service calls more library code, where such checks fit better, but that is a guess.
