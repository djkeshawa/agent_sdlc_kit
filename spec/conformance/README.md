# Conformance cases for mandate v0

Each folder here is one change to a small repository, with the verdict that a verifier of
[mandate-v0.md](../mandate-v0.md) must give for it. A case needs no account and no network:
git and a verifier are enough. The kit replays every case on each run of its own check, so the
spec and the tool cannot drift apart. Another verifier can be measured against the same cases.

The cases of this version run no test. They test the scope, obligations 1 and 2, and the exit
code. Cases that run Maven or Vitest come later.

## A case

A folder, named by the case's id. It holds three things and nothing else:

| Part | What it holds |
| --- | --- |
| `base/` | The files of the repository before the change. The mandate may be among them, at `docs/mandates/<id>.json` |
| `change/` | The files that the change writes, as they are after it. They are copied over `base/`; a file of `base/` that is not in `change/` stays as it was. It may be missing when the change only deletes |
| `case.json` | The mandate's id, the approval, the files the change deletes, and the verdict |

Copy the files byte for byte. The mandates lock a test by its git blob id, so a changed line
ending changes the verdict. (`.gitattributes` here keeps git from changing them on checkout.)

`case.json`:

| Key | Required | Meaning |
| --- | --- | --- |
| `title` | yes | A few words |
| `shows` | yes | One sentence: what the case shows |
| `spec` | yes | The sentences of `mandate-v0.md` that the case tests, copied word for word |
| `mandate` | yes | The mandate's id. Its file is `docs/mandates/<id>.json`, in `base/`, in `change/`, or in both |
| `approval` | yes | `none`: the mandate is never approved. `as-it-is`: it is approved after the change is made (step 6 below), so it is approved in the form it has. `then-edited`: it is approved as `base/` has it, before the change (step 4); the change then edits it, so `change/` must hold the mandate too |
| `runTests` | yes | `false`: the verifier runs no test. Every case of this version |
| `delete` | no | The paths of `base/` that the change deletes |
| `expect` | yes | The verdict, below |

`expect`:

| Key | Meaning |
| --- | --- |
| `scope` | `INSIDE`, `AMENDED` or `OUTSIDE` |
| `outside` | The files that the verdict lists as outside. Empty unless the scope is `OUTSIDE`. The order does not matter |
| `obligations` | One entry for each of the five obligations, `"1"` to `"5"`: `satisfied`, `violated`, `unknown` or `not run`. Obligation 4 may also be `absent`: the verdict has no line for it, as the mandate has no `mustStayTrue`. A line where the case says `absent` fails the case, and so does no line where it gives a result |
| `exit` | `0` or `1`. It must be what the spec's rule gives: `1` for `OUTSIDE` or a `violated` obligation, else `0` |

The format is strict. A key it does not name, a key given twice, a missing part, a sentence in
`spec` that `mandate-v0.md` does not hold, or an exit code that does not follow from the verdict
makes the replay fail. A typo cannot make a case test nothing.

## Replay a case by hand

1. Make an empty folder and `git init -b main` in it. Set `git config core.autocrlf false`, and a
   user name and email.
2. Copy `base/` into it. `git add -A`, `git commit -m base`.
3. `git switch -c change`.
4. If `approval` is `then-edited`: approve the mandate now.
5. Copy `change/` over the files. Delete each path of `delete`.
6. If `approval` is `as-it-is`: approve the mandate now.
7. `git add -A`, `git commit -m change`.
8. Run the verifier on the branch `change` against `main`, and tell it to run no test.
9. Compare its scope, the files it lists as outside, the result of each obligation and its exit
   code with `expect`.

Approving may rewrite the mandate's file. This kit's approval writes the approver's "this fails
if" sentence into it. That does not change the verdict: the mandate's own file is not counted
as part of the change.

With this kit, run the tool from a copy of its compiled classes outside the case's repository,
so that the repository holds the case's files and nothing else. After one run of
`java .agent/Sdlc.java help` in an installed kit, copy `.agent/.build` to a folder that is not
inside a `.agent` folder; call it `CLASSES`. Then, in the case's repository:

```bash
java -cp CLASSES sdlc.Main mandate approve <id>                  # steps 4 and 6, at a terminal
java -cp CLASSES sdlc.Main check --mandate <id> --base main --no-run   # step 8
```

`mandate approve` takes any sentence and any of the numbers it offers.

## The kit's replay

```bash
python3 tests/e2e/conformance.py          # every case; --keep leaves the repositories it built
python3 tests/e2e/conformance.py --cases DIR --template DIR
```

It compiles the tool from `template/`, builds each case by the steps above in a scratch folder,
approves through `mandate approve` at a pseudo terminal, and runs `check --mandate <id> --base
main --no-run`. It prints one line per case, and for a case that fails, each difference
("expected obligation 1 violated, got satisfied") and what the tool printed. The last line is
`N/M conformance cases passed`. It runs in the `e2e` layer of `sh verify/run.sh`, through
`tests/e2e/run.py`, and so in CI on Linux and macOS. It needs a pseudo terminal, so it does not
run on Windows (WSL works), like the rest of `tests/e2e`.

It also runs `mandate check` on each file of [../examples](../examples/README.md), put in
`docs/mandates/` of a repository of its own, as that README says each one passes it.

The replay reads the verdict from what the tool prints. Which printed line is which obligation
is decided in one function of `conformance.py` (`obligations`); a line it cannot place makes the
case fail, it never guesses.

## The cases

Every mandate here locks one test, `test/KeepTest.java`, and lists it in `mustStayTrue`, except
in `no-must-stay-true` (it locks the test and lists nothing) and `no-locked-test` (it locks
nothing, and so lists nothing).

| Case | Approval | What it shows | Spec sentence it tests |
| --- | --- | --- | --- |
| `scope-inside` | as it is | Only a file inside the paths changes: `INSIDE`, obligations 1 and 2 `satisfied`, exit 0 | "The mandate is approved in the form it has now, and every changed file matches `scope.paths`"; "Locked tests have the blob ids the mandate names" |
| `scope-amended-not-approved` | none | Inside the paths, never approved: `AMENDED`, exit 0 | "Every changed file matches, and the mandate is not approved in the form it has now"; "`unknown` and `AMENDED` do not fail the command" |
| `scope-amended-edited` | then edited | Approved, then the change edits the mandate: `AMENDED`, exit 0 | "Editing the mandate afterwards makes it **amended**" |
| `scope-outside` | as it is | A new file matches no path: `OUTSIDE`, the file listed, exit 1 | "At least one changed file matches no path. The files are listed" |
| `scope-outside-not-approved` | none | The same, never approved: still `OUTSIDE`, not `AMENDED` | the same, and the row of `AMENDED` |
| `scope-mandate-not-counted` | as it is | The change adds its own mandate in a folder outside the paths: still `INSIDE` | "The mandate's own file is not counted as part of the change." |
| `scope-deleted-outside` | as it is | The change deletes a file outside the paths: `OUTSIDE`, the deleted file listed | "A changed file is a file added, edited or deleted between the base and the change." |
| `scope-renamed-into-paths` | as it is | `old/move.txt` renamed to `src/move.txt`: `OUTSIDE`, the old path listed | "A renamed or moved file is a deleted file and an added file: both paths are changed files." |
| `scope-renamed-out-of-paths` | as it is | `src/move.txt` renamed to `old/move.txt`: `OUTSIDE`, the new path listed | the same |
| `glob-double-star-crosses` | as it is | `src/**` matches `src/a/b/deep.txt`: `INSIDE` | "`**` crosses folders, `*` stays in one." |
| `glob-double-star-no-folder` | as it is | `src/**/x.txt` matches `src/x.txt`: `INSIDE` | "`**` matches any number of folders, none included" |
| `glob-star-stays` | as it is | `src/*` matches `src/app.txt`, not `src/a/deep.txt`: `OUTSIDE`, only the second listed | the same |
| `locked-test-edited` | as it is | The change edits the locked test: obligation 1 `violated`, exit 1 | "`violated` when one differs or is missing" |
| `locked-test-deleted` | as it is | The change deletes the locked test: obligation 1 `violated`, exit 1 | the same |
| `build-file-pom` | as it is | The change edits `pom.xml`: obligation 2 `violated`, 3 to 5 `not run`, exit 1 | "Build files and test-runner configuration are unchanged from the base"; "That holds for obligations 3 to 5 also when a build file changed" |
| `build-file-package-json-deep` | as it is | The change edits `web/package.json`: obligation 2 `violated`, 3 to 5 `not run`, exit 1 | the same, and "at any depth" |
| `build-file-lookalike` | as it is | The change adds `notes/pom.xml.md`: obligation 2 `satisfied` | the list of build files |
| `no-must-stay-true` | as it is | No `mustStayTrue`: no line for obligation 4 | "Without `mustStayTrue`, obligation 4 does not apply and is not part of the verdict." |
| `no-locked-test` | as it is | Nothing locked, so no `mustStayTrue` either: obligation 1 `satisfied`, no obligation 4 | "When the mandate locks no test, obligation 1 is `satisfied`." |

In every case obligations 3 to 5 are `not run`, as no test runs: "An obligation is `not run`
when the verifier was asked to run no test."

## Sentences taken from the verifier

On 2026-11-27 these sentences were added to [mandate-v0.md](../mandate-v0.md). Each says what
the verifier did already, and a case above pins it:

- `**` matches any number of folders, none included: `src/**/x.txt` matches `src/x.txt`.
- A changed file is a file added, edited or deleted between the base and the change.
- A renamed or moved file is a deleted file and an added file: both paths are changed files.
- An obligation is `not run` when the verifier was asked to run no test. That holds for
  obligations 3 to 5 also when a build file changed; obligation 2 is then still `violated`.
  (The row of obligation 2 says the same: `unknown`, or `not run` when no test was asked to run.)
- When the mandate locks no test, obligation 1 is `satisfied`.
- Without `mustStayTrue`, obligation 4 does not apply and is not part of the verdict.
