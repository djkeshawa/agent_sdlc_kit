# Conformance cases for mandate v0

Each folder here is one change to a small repository, with the verdict that a verifier of
[mandate-v0.md](../mandate-v0.md) must give for it. A case needs no account and no network:
git and a verifier are enough. The kit replays every case on each run of its own check, so the
spec and the tool cannot drift apart. Another verifier can be measured against the same cases.

The cases of this version run no test. They test the scope, obligations 1 and 2, and the exit
code. Cases that run Maven or Vitest come later.

## A case

A folder, named by the case's id: lower-case letters, digits and `-`. It holds these parts and
nothing else:

| Part | Required | What it holds |
| --- | --- | --- |
| `base/` | yes | The files of the repository before the change. The mandate may be among them, at `docs/mandates/<id>.json` |
| `change/` | when nothing is deleted | The files that the change writes, as they are after it. They are copied over `base/`; a file of `base/` that is not in `change/` stays as it was. Each file must differ from the file of `base/` at its path, if there is one |
| `later/` | no | Files that the base branch gets after the change left it, in a commit of its own |
| `uncommitted/` | no | Files written into the working tree after the change is committed, and not committed |
| `case.json` | yes | The mandate's id, the approvals, the files the change deletes, and the verdict |

A case holds plain files only: no link and no `.git`, anywhere. Copy them byte for byte. The
mandates lock a test by its git blob id, so a changed line ending changes the verdict.
(`.gitattributes` here keeps git from changing them on checkout.)

`case.json`:

| Key | Required | Meaning |
| --- | --- | --- |
| `title` | yes | A few words |
| `shows` | yes | One sentence: what the case shows |
| `spec` | yes | The sentences of `mandate-v0.md` that the case tests, each a whole sentence or a whole table cell, copied word for word |
| `mandate` | yes | The mandate's id. Its file is `docs/mandates/<id>.json`, in `base/`, in `change/`, or in both |
| `approval` | yes | `none`: the mandate is never approved. `as-it-is`: it is approved after the change is made (step 6 below), so it is approved in the form it has. `then-edited`: it is approved as `base/` has it, before the change (step 4); the change then edits it, so `change/` must hold the mandate too |
| `runTests` | yes | `false`: the verifier runs no test. Every case of this version |
| `delete` | no | The paths of `base/` that the change deletes |
| `alsoApproved` | no | The ids of other mandates of `base/` that are approved as `base/` has them, before the base is committed (step 2) |
| `expect` | yes | The verdict, below |

`expect`:

| Key | Meaning |
| --- | --- |
| `scope` | `INSIDE`, `AMENDED` or `OUTSIDE` |
| `outside` | The files that the verdict lists as outside, exactly as they are named. Empty unless the scope is `OUTSIDE`. The order does not matter |
| `obligations` | One entry for each of the five obligations, `"1"` to `"5"`: `satisfied`, `violated`, `unknown` or `not run`. Obligation 4 may also be `absent`: the verdict has no line for it, as the mandate has no `mustStayTrue`. A line where the case says `absent` fails the case, and so does no line where it gives a result |
| `exit` | The whole number `0` or `1`. It must be what the spec's rule gives: `1` for `OUTSIDE` or a `violated` obligation, else `0` |

The format is strict. A key it does not name, a key given twice, a value of another type (`0.0`
is not `0`, `"0"` is not `0`), a missing part, a file of `change/` that changes nothing, a quote
that is not a whole sentence or a whole table cell of `mandate-v0.md`, or an exit code that does
not follow from the verdict makes the replay fail. A typo cannot make a case test nothing.

A sentence of the spec ends with `.`, `!` or `?` followed by a space, or with its paragraph or
table cell. A table cell is the text between two `|` of a table row. Whitespace is read as one
space.

Every case relies on these sentences, so no case needs to cite them; the replay checks that the
spec still has each:

- "The mandate's own file is not counted as part of the change."
- "An obligation is `not run` when the verifier was asked to run no test."
- "Each line is `satisfied`, `violated`, `unknown` or `not run`, and says where the fact comes
  from: *independent* (read from git alone) or *candidate-influenced* (the result of running the
  change's own build)." The replay checks the source of each line against the table of the spec:
  obligations 1 and 2 are independent, 3 to 5 candidate-influenced.
- "Exit code, for a mandate that was judged: 1 when scope is `OUTSIDE` or any obligation is
  `violated`; 0 otherwise."

## Replay a case by hand

Your own git settings can change the result: a global excludes file can hide a file of the case
from git, and `core.autocrlf` can change its bytes. Replay with no global or system git
configuration (`GIT_CONFIG_GLOBAL=/dev/null GIT_CONFIG_NOSYSTEM=1`), as the kit's replay does.

1. Make an empty folder and `git init -b main` in it. Set `git config core.autocrlf false`, and a
   user name and email.
2. Copy `base/` into it. Approve each mandate of `alsoApproved`. `git add -A`, `git commit -m base`.
3. `git switch -c change`.
4. If `approval` is `then-edited`: approve the mandate now.
5. Copy `change/` over the files. Delete each path of `delete`.
6. If `approval` is `as-it-is`: approve the mandate now.
7. `git add -A`, `git commit -m change`.
8. If there is `later/`: `git switch main`, copy `later/` over the files, `git add -A`,
   `git commit -m later`, `git switch change`.
9. If there is `uncommitted/`: copy it over the files. Do not commit.
10. Run the verifier in that working tree, on the branch `change` against `main`, and tell it to
    run no test.
11. Compare its scope, the files it lists as outside, the result and the source of each
    obligation, and its exit code with `expect`.

Approving may rewrite the mandate's file. This kit's approval writes the approver's "this fails
if" sentence into it. That does not change the verdict: the mandate's own file is not counted
as part of the change, and a mandate of `alsoApproved` is approved before the base is committed.

With this kit, run the tool from a copy of its compiled classes outside the case's repository,
so that the repository holds the case's files and nothing else. After one run of
`java .agent/Sdlc.java help` in an installed kit, copy `.agent/.build` to a folder that is not
inside a `.agent` folder; call it `CLASSES`. Then, in the case's repository:

```bash
java -cp CLASSES sdlc.Main mandate approve <id>                  # steps 2, 4 and 6, at a terminal
java -cp CLASSES sdlc.Main check --mandate <id> --base main --no-run   # step 10
```

`mandate approve` takes any sentence and any of the numbers it offers.

## The kit's replay

```bash
python3 tests/e2e/conformance.py          # every case; --keep leaves the repositories it built
python3 tests/e2e/conformance.py --cases DIR --template DIR
```

It compiles the tool from `template/`, builds each case by the steps above in a scratch folder,
approves through `mandate approve` at a pseudo terminal, and runs `check --mandate <id> --base
main --no-run`. Git and the tool run with no global or system git configuration of yours. It
prints one line per case, and for a case that fails, each difference ("expected obligation 1
violated, got satisfied") and what the tool printed. It runs in the `e2e` layer of
`sh verify/run.sh`, through `tests/e2e/run.py`, and so in CI on Linux and macOS. It needs a
pseudo terminal, so it does not run on Windows (WSL works), like the rest of `tests/e2e`.

It also runs `mandate check` on each file of [../examples](../examples/README.md), put in
`docs/mandates/` of a repository of its own, as that README says each one passes it.

Its last lines are `N/M examples pass sdlc mandate check` and `N/M conformance cases passed`.
The `e2e` layer needs both, with every example and every case passed. A link or a folder that
is not a complete case fails the replay. `verify/conformance-count.txt` holds the least number of
cases in this folder: with fewer, the replay fails, so a case cannot be lost unseen. Raise it
when you add cases.

The replay reads the verdict from what the tool prints. Which printed line is which obligation
is decided in one function of `conformance.py` (`obligations`); a line it cannot place makes the
case fail, it never guesses.

## The cases

Every mandate here locks one test, `test/KeepTest.java`, and lists it in `mustStayTrue`, except
in `no-must-stay-true` (it locks the test and lists nothing), `no-locked-test` (it locks nothing,
and so lists nothing), `locked-blob-wrong` (it names a blob the test does not have) and
`locked-second-edited` (it locks a second test too). Obligations 3 to 5 are `not run` in every
case, as no test runs.

| Case | Approval | What it shows | Spec sentence it tests |
| --- | --- | --- | --- |
| `scope-inside` | as it is | Only a file inside the paths changes: `INSIDE`, obligations 1 and 2 `satisfied`, exit 0 | the row of `INSIDE`; "Locked tests have the blob ids the mandate names" |
| `scope-amended-not-approved` | none | Inside the paths, never approved: `AMENDED`, exit 0 | the row of `AMENDED`; "`unknown` and `AMENDED` do not fail the command; ..." |
| `scope-amended-edited` | then edited | Approved, then the change edits the mandate: `AMENDED`, exit 0 | "Editing the mandate afterwards makes it **amended**: ..." |
| `scope-outside` | as it is | A new file matches no path: `OUTSIDE`, the file listed, exit 1 | the row of `OUTSIDE` |
| `scope-outside-not-approved` | none | The same, never approved: still `OUTSIDE`, not `AMENDED` | the rows of `OUTSIDE` and `AMENDED` |
| `scope-two-outside` | as it is | Two new files match no path: both listed | the row of `OUTSIDE` |
| `scope-mandate-not-counted` | as it is | The change adds its own mandate in a folder outside the paths: still `INSIDE` | "The mandate's own file is not counted as part of the change." |
| `other-mandate-changed` | as it is | The change edits another mandate's file: `OUTSIDE`, that file listed | the same, and "A changed file is ..." |
| `other-mandate-approved` | none | Another mandate is approved, this one is not: `AMENDED` | the row of `AMENDED`; "An approval is of one blob." |
| `scope-deleted-outside` | as it is | The change deletes a file outside the paths: `OUTSIDE`, the deleted file listed | "A changed file is a file added, edited or deleted between the base and the change." |
| `scope-renamed-into-paths` | as it is | `old/move.txt` renamed to `src/move.txt`: `OUTSIDE`, the old path listed | "A renamed or moved file is a deleted file and an added file: ..." |
| `scope-renamed-out-of-paths` | as it is | `src/move.txt` renamed to `old/move.txt`: `OUTSIDE`, the new path listed | the same |
| `base-later-commits` | as it is | `main` gets a file outside the paths after the branch point: still `INSIDE` | "The base is the commit where the change left the base branch (their merge base): ..." |
| `uncommitted-untracked-outside` | as it is | A file outside the paths, in the working tree and not committed: `OUTSIDE`, listed | "Files of the working tree that are not committed are part of the change; ..." |
| `uncommitted-ignored` | as it is | A file git ignores, in the working tree: still `INSIDE` | the same |
| `glob-double-star-crosses` | as it is | `src/**` matches `src/a/b/deep.txt`: `INSIDE` | "`**` crosses folders, `*` stays in one." |
| `glob-double-star-no-folder` | as it is | `src/**/x.txt` matches `src/x.txt`: `INSIDE` | "`**` matches any number of folders, none included: ..." |
| `glob-double-star-folders-between` | as it is | `src/**/x.txt` matches `src/a/b/x.txt`: `INSIDE` | the same |
| `glob-star-stays` | as it is | `src/*` matches `src/app.txt`, not `src/a/deep.txt`: `OUTSIDE`, only the second listed | "`**` crosses folders, `*` stays in one." |
| `glob-no-slash-is-rooted` | as it is | `x.txt` matches `x.txt`, not `src/x.txt`: `OUTSIDE`, only the second listed | "One or more globs, relative to the repository root." |
| `glob-case-sensitive` | as it is | `src/**` does not match `SRC/a.txt`: `OUTSIDE`, listed | "Patterns are compared with the case of the letters as written: ..." |
| `locked-test-edited` | as it is | The change edits the locked test: obligation 1 `violated`, exit 1 | "`violated` when one differs or is missing" |
| `locked-test-deleted` | as it is | The change deletes the locked test: obligation 1 `violated`, exit 1 | the same |
| `locked-blob-wrong` | as it is | The mandate names a blob the untouched test does not have: obligation 1 `violated` | the same |
| `locked-second-edited` | as it is | Of two locked tests, the second is edited: obligation 1 `violated` | the same |
| `no-locked-test` | as it is | Nothing locked, so no `mustStayTrue` either: obligation 1 `satisfied`, no obligation 4 | "When the mandate locks no test, obligation 1 is `satisfied`." |
| `no-must-stay-true` | as it is | No `mustStayTrue`: no line for obligation 4 | "Without `mustStayTrue`, obligation 4 does not apply and is not part of the verdict." |
| `build-file-pom` | as it is | The change edits `pom.xml`: obligation 2 `violated`, 3 to 5 `not run`, exit 1 | the row of obligation 2; "That holds for obligations 3 to 5 also when a build file changed; ..." |
| `build-file-package-json-deep` | as it is | The change edits `web/package.json`: obligation 2 `violated` | the same, and the list of build files ("at any depth") |
| `build-file-added` | as it is | The change adds `pom.xml`: obligation 2 `violated` | the row of obligation 2; "A changed file is ..." |
| `build-file-deleted` | as it is | The change deletes `pom.xml`: obligation 2 `violated` | the same |
| `build-file-outside-paths` | as it is | The change edits `pom.xml`, which no path matches: `OUTSIDE`, `pom.xml` listed, and obligation 2 `violated` | the row of obligation 2; the row of `OUTSIDE` |
| `build-file-mvnw` | as it is | The change adds `mvnw`: obligation 2 `violated` | the list of build files |
| `build-file-mvn-folder` | as it is | The change adds `.mvn/wrapper/maven-wrapper.properties`: obligation 2 `violated` | the same |
| `build-file-gradle-folder` | as it is | The change adds `gradle/wrapper/gradle-wrapper.properties`: obligation 2 `violated` | the same |
| `build-file-tsconfig` | as it is | The change adds `tsconfig.json`: obligation 2 `violated` | the same |
| `build-file-vitest-config` | as it is | The change adds `vitest.config.ts`: obligation 2 `violated` | the same |
| `build-file-pnpm-lock` | as it is | The change adds `pnpm-lock.yaml`: obligation 2 `violated` | the same |
| `build-file-lookalike` | as it is | The change adds `notes/pom.xml.md`: obligation 2 `satisfied` | the same |

Each build-file case changes one name only, so a verifier that misses one name fails its case.

## Sentences taken from the verifier

On 2026-11-27 these sentences were added to [mandate-v0.md](../mandate-v0.md). Each says what
the verifier did already. A case above pins each one, except where said:

- `**` matches any number of folders, none included: `src/**/x.txt` matches `src/x.txt`.
- Patterns are compared with the case of the letters as written: `SRC/a.txt` is not in `src/**`.
- Only `*` and `**` are signs in a pattern; a mandate whose pattern holds `?`, `[`, `]`, `{` or
  `}` is not valid. (No case: a mandate that is not valid gets no verdict.)
- A changed file is a file added, edited or deleted between the base and the change.
- A renamed or moved file is a deleted file and an added file: both paths are changed files.
- A change of a file's mode only, and a file turned into a link, are changed files. (No case: a
  case holds plain files only, and a mode is not kept on every system.)
- The base is the commit where the change left the base branch (their merge base): commits that
  the base branch gets later are not part of the change.
- Files of the working tree that are not committed are part of the change; files that git
  ignores are not.
- An obligation is `not run` when the verifier was asked to run no test. That holds for
  obligations 3 to 5 also when a build file changed; obligation 2 is then still `violated`.
  (The row of obligation 2 says the same: `unknown`, or `not run` when no test was asked to run.)
- When the mandate locks no test, obligation 1 is `satisfied`.
- Without `mustStayTrue`, obligation 4 does not apply and is not part of the verdict.
- Exit code, for a mandate that was judged: 1 when scope is `OUTSIDE` or any obligation is
  `violated`; 0 otherwise. A mandate that cannot be read or is not valid is not judged: the
  verifier stops with exit code 3 and no verdict. (No case: the format describes verdicts.)
