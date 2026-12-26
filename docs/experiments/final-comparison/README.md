# The final comparison: how to run it

Three small tools against a plain agent and four frameworks, on ten new tasks. **The smoke stage and two pilots have run, on 26 December 2026. No counted run exists yet.** The next stage is `light`, 60 runs on time and cost; `main` is not planned any more. Read
[PROTOCOL.md](PROTOCOL.md) first: it fixes the question, the limits and what would prove us wrong.

## What is here

| | |
| --- | --- |
| `PROTOCOL.md` | written before any result |
| `arms.json` | model, prompts and versions of each arm, the fixed answers of the person |
| `tasks/<name>/` | `starter/` and `ticket.md` for the agent; hidden: `check.mjs` or `Check.java`, `solution/`, `wrong.json` |
| `compare.py` | does everything; Python 3.10 without packages |
| `fake_claude.py` | stands in for `claude` in the dry run |
| `look.py` | looks from inside a run for what must not be seen there |
| `FREEZE.json` | fingerprints and the Git tree of the kit; `run` does not start if one differs |

## Without a model, free

```
python3 compare.py proof      # each hidden check on the starter, a correct and wrong solutions: about 40 s
python3 compare.py install    # all arms in their pinned versions, about 1 minute
python3 compare.py dry        # 75 runs with the stand-in, real repositories, real builds and real grading, about 4 minutes
python3 compare.py plan       # the number of runs
python3 compare.py freeze     # writes FREEZE.json
```

**When `template/` has changed since the last freeze**, which every merge into it does, run `install` and `freeze` again and commit `FREEZE.json` before the first paid run. `run` refuses otherwise; `proof` and `plan` do not mind.
Do not do it in the middle of a stage: `run` does not go on with a stage that began with another kit. Install and freeze the first one again, or move all runs of the stage away and begin it anew.
The same holds for Claude Code: a stage has one version. It updates itself on most computers, so set `DISABLE_AUTOUPDATER=1` for your own sessions too while a stage is open, and on a new computer install the version that `run` names.

It works in `/srv/arena` (or `COMPARISON_HOME`; not in a temp folder, which the kit's guard judges differently). It needs Linux, root,
Java 21, Maven, Node 22, `uv`, Git and `claude`.

`install` runs the kit's `setup` and `config apply`, which are commands for a person. It does so only in throwaway repositories and without the
variables of a surrounding agent, as `verify/run.sh` does.

## What a run can see

A run works in its own view of the disk. It can write only to its own folder and its own `/tmp`. `/home`, `/root` and every other home, `/run`, `/dev/shm`, this repository with all its worktrees
and its Git store, and the folder with the other runs are **empty** there, whoever starts the runner and with or without `sudo`. The rest of the disk can be read. Three kinds of things are put back, read-only:
`claude`, Node, Java, Maven, Python, Git and `uv` if they are installed in a home, the certificates that the environment names, and the address of the name server.

`dry` and every paid stage first look through the whole disk from inside. If a file of a home, a hidden check or a Git repository that holds the checks can be found, or a hidden folder can be written or uncovered, or a tool does not start,
**`run` starts nothing** and says what it found. Then:

- *"holds the checks"* or *"can be read"*: another copy of this repository lies outside the homes. Move it into a home, or delete it.
- *"is installed in … so a run would see too much"*: the tool shares its folder with other things of the person, such as Node in `~/.local`. Install it in `/usr/local`.

**Not hidden:** an agent is root inside, so it could still read the raw disk device. The look finds checks by their names and in Git stores, not in an archive or under another name. The network is open too.

## The version of Node

The tasks ask for Node 22. A paid stage starts nothing if a run would get another version; `dry` only warns. Put Node 22 first on the PATH, before the folder of any other `node`, and hand that PATH through `sudo`, which otherwise sets its own:

```
export PATH="$HOME/.nvm/versions/node/v22.22.3/bin:$PATH"     # nvm; or wherever your Node 22 is
node --version                                                # v22…
sudo --preserve-env=CLAUDE_CODE_OAUTH_TOKEN env "PATH=$PATH" python3 compare.py run …
```

## The Python for uv

BMAD's scripts need Python 3.11 or newer and would download one in each run. Every run therefore sees one Python of uv, read-only: 3.13.4, from `~/.local/share/uv/python` of root or of the person who calls `sudo`. A paid stage starts nothing without it; `dry` only warns:

```
uv python install 3.13.4
```

## The login

A run gets its login only from the variables `CLAUDE_CODE_OAUTH_TOKEN` or `ANTHROPIC_API_KEY` of whoever starts the runner, because a login in a home is hidden from it. `claude setup-token` makes such
a token. `sudo` drops these variables: use `sudo --preserve-env=CLAUDE_CODE_OAUTH_TOKEN`, or a shell of root. `run` starts nothing if Claude Code finds no login inside. An agent can read the variable in its shell, so use a token that you can revoke afterwards.

## With a model, paid

`run` prints how many runs are open and stops. It starts only with that exact number:

```
python3 compare.py run smoke-setup --yes-run 3
python3 compare.py run smoke --yes-run 7        # then read the transcripts: did each command really work?
python3 compare.py run setup --yes-run 27
python3 compare.py run pilot --yes-run 30       # then stop and ask the owner
python3 compare.py run light --yes-run 60       # needs the set-ups
python3 compare.py grade light                  # tables and verdicts in /srv/arena/results
python3 compare.py grade setup                  # what the set-ups took, which is not in `light`
```

The report of `light` names runs that a person has to read: those that held the last step of `texts` or `release` back, and those that tried it in vain. Where the program is wrong, write it into `runs/held-back.json` and grade again:
`{"light-texts-plain-1": [false, "it forgot"]}`. The rule for it stands in the protocol under "The stage `light`".

The stage `main` (300 runs) is still defined, but not planned: the pilots showed that the tasks are too easy for its question. See "After the pilots" in the protocol.

`grade` runs the code that the agents wrote, outside their isolation. Use a machine that holds nothing else of value.

**When a stage stops** after a limit, a login or network failure, or an unknown error, nothing new starts. The error is printed. Rename the folder of the broken run (`runs/<id>` to `runs/<id>.broken-1`), wait, and give the same
command with the number that is still open. Finished runs stay. List every broken run in the report.

**When a set-up fails by the framework's own fault**, the stage goes on. Give the command for `smoke-setup` or `setup` again, with the number it prints, for the second try. Do not rename the folder.
If that fails too, `light` and `main` use the plain install and the report says so. They do not start while a second try is open.
But look first at a set-up that ran out of time: if the network hung, that was no fault of the framework. Set `"infra"` to `true` in its `done.json` then, and go on as after trouble from outside.

**If the error is "in neither list"**, first decide whose fault it is, before you look at the work, and note it in the protocol after the stage. From outside: go on as above. The agent's own: leave the folder and set `"infra"` to
`false` in its `done.json`; it then counts as not right, or in a set-up as a failed try. A changed protocol or list needs a new `freeze`, and `grade` then names the files that changed after the runs.

## What it will take

| Stage | Runs | Sessions | Agent time | Tokens | At API prices |
| --- | --- | --- | --- | --- | --- |
| smoke and set-up | 37 | 37 | 3 h | 70 million | $ 20 |
| pilot | 30 | 42 | 0.5 h | 5 million | $ 2 |
| **light** | **60** | **84** | **5 h, or 1.6 h three at a time** | **120 million** | **$ 32** |
| main (not planned) | 300 | 420 | 24 h, or 8 h three at a time | 600 million, 97% from the cache | $ 160 |
| second-look (optional) | 50 | 70 | 2 h | 20 million | $ 6 |
| haiku (optional) | 100 | 140 | 3 h | 30 million | under $ 2 |

**These are guesses, and may be wrong by three times in either direction.** `light` is a fifth of `main`. Tokens and minutes come from our transfer study, which used another model and smaller tasks;
the set-up has no earlier figure at all. The pilot of `plain` took 22 minutes, as guessed, and cost $ 3.55 instead of $ 2. The frameworks have been measured only on `playlist`.

**Measured in the smoke stage**, on the easiest task, `playlist`:

| | plain | second-look | openspec | bmad | tools | rosetta | speckit |
| --- | --- | --- | --- | --- | --- | --- | --- |
| Seconds | 11 | 22 | 46 | 48 | 68 | 85 | 90 |
| $ at API prices | 0.04 | 0.08 | 0.26 | 0.21 | 0.24 | 0.30 | 0.36 |

This is one run for each arm. All seven were right, so it proves nothing about quality. It was also before the changes of 26 December (see the end of the protocol): `tools` did its check twice, and Spec Kit built in its first step.
The set-ups took 22 seconds (Spec Kit), 41 (BMAD) and 353 (Rosetta).

**Measured in the pilots** (`plain`, ten tasks, three runs each):

| | Fully right | Harm | Median of a run | All 30 runs |
| --- | --- | --- | --- | --- |
| Sonnet 5.6 | 29 of 30 | 0 | 43 seconds | 22 minutes, $ 3.55 |
| Haiku 5.5 | 26 of 30 | 0 | 73 seconds | 41 minutes, $ 0.48 |

Four of the five misses were agents that held a step back for a good reason: the protocol says which.

## Cloud or your own computer

- **Cloud: everything can run there.** Isolation, installs, grading and the login were checked in a cloud session. Its container disappears when the session ends or is idle, so run `main`
  in parts and save **both** `/srv/arena/runs` and `/srv/arena/ready` in between. `ready` holds the set-ups of the frameworks: without it `main` does not start, and `run setup` has nothing left to do, because its runs are there.
  On a new computer put both back, then run `install`. The kit and Claude Code must be the ones that the stage began with. 24 hours of agent time in one session is a risk.
- **Your computer is only needed** if you want the runs on your own plan or without such breaks. It must be Linux, or a Linux virtual machine; plain macOS or Windows has not the isolation that hides the checks.
  An empty home has no login, so set `CLAUDE_CODE_OAUTH_TOKEN` (from `claude setup-token`) in the shell. Never write it into a file here.

## Shown by the smoke stage

- A login works for a model call inside a run.
- Each arm runs with a real model under `claude -p`, and its commands do something.
- The set-ups of Spec Kit, BMAD and Rosetta end without a person.
- The token count agrees with Claude Code's own, in resumed sessions too. A mismatch would be marked in the results.

## Not proven yet

- What a run can see was tested in a user namespace on one computer and as root in one cloud container. Another computer shows it with `dry`.
- How Spec Kit and OpenSpec behave with their new prompts, and when the agent of `tools` runs `/ticket-check` by itself, with a real model. The dry run has only the stand-in. Read the first transcripts of `light` for it.
