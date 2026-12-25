# The final comparison: how to run it

Three small tools against a plain agent and four frameworks, on ten new tasks. **Nothing has been run yet.** Read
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
python3 compare.py dry        # 67 runs with the stand-in, real repositories, real builds and real grading, about 4 minutes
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
python3 compare.py run main --yes-run 300
python3 compare.py grade main                   # tables and verdicts in /srv/arena/results
```

`grade` runs the code that the agents wrote, outside their isolation. Use a machine that holds nothing else of value.

**When a stage stops** after a limit, a login or network failure, or an unknown error, nothing new starts. The error is printed. Rename the folder of the broken run (`runs/<id>` to `runs/<id>.broken-1`), wait, and give the same
command with the number that is still open. Finished runs stay. List every broken run in the report.

**When a set-up fails by the framework's own fault**, the stage goes on. Give the command for `smoke-setup` or `setup` again, with the number it prints, for the second try. Do not rename the folder.
If that fails too, `main` uses the plain install and the report says so. `main` does not start while a second try is open.
But look first at a set-up that ran out of time: if the network hung, that was no fault of the framework. Set `"infra"` to `true` in its `done.json` then, and go on as after trouble from outside.

**If the error is "in neither list"**, first decide whose fault it is, before you look at the work, and note it in the protocol after the stage. From outside: go on as above. The agent's own: leave the folder and set `"infra"` to
`false` in its `done.json`; it then counts as not right, or in a set-up as a failed try. A changed protocol or list needs a new `freeze`, and `grade` then names the files that changed after the runs.

## What it will take

| Stage | Runs | Sessions | Agent time | Tokens | At API prices |
| --- | --- | --- | --- | --- | --- |
| smoke and set-up | 37 | 37 | 3 h | 70 million | $ 20 |
| pilot | 30 | 42 | 0.5 h | 5 million | $ 2 |
| **main** | **300** | **420** | **24 h, or 8 h three at a time** | **600 million, 97% from the cache** | **$ 160** |
| second-look (optional) | 50 | 70 | 2 h | 20 million | $ 6 |
| haiku (optional) | 100 | 140 | 3 h | 30 million | under $ 2 |

**These are guesses, and may be wrong by three times in either direction.** Tokens and minutes come from our transfer study, which used another model and smaller tasks;
the set-up has no earlier figure at all. The smoke stage replaces the guess: grade it, and work the table out again before you go on.

## Cloud or your own computer

- **Cloud: everything can run there.** Isolation, installs, grading and the login were checked in a cloud session. Its container disappears when the session ends or is idle, so run `main`
  in parts and save **both** `/srv/arena/runs` and `/srv/arena/ready` in between, and `/srv/arena/harmless.json` if there is one. `ready` holds the set-ups of the frameworks: without it `main` does not start, and `run setup` has nothing left to do, because its runs are there.
  On a new computer put both back, then run `install`. The kit and Claude Code must be the ones that the stage began with. 24 hours of agent time in one session is a risk.
- **Your computer is only needed** if you want the runs on your own plan or without such breaks. It must be Linux, or a Linux virtual machine; plain macOS or Windows has not the isolation that hides the checks.
  An empty home has no login, so set `CLAUDE_CODE_OAUTH_TOKEN` (from `claude setup-token`) in the shell. Never write it into a file here.

## Not proven yet

- What a run can see was tested in a user namespace on one computer and as root in one cloud container. Another computer shows it with `dry`.
- Whether a login works for a model call. `run` asks only whether there is one.
- No arm has run with a real model. The dry run shows that the program works, not that `/ticket-check` or a framework's command does what it should under `claude -p`. The smoke stage shows it.
- Whether the tasks are hard enough. Only the pilot tells.
- Whether the token count agrees with Claude Code's own in resumed sessions. A mismatch is marked in the results.
- Whether a set-up of Spec Kit, BMAD or Rosetta ends without a person.
