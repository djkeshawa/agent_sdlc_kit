# 6. Guardrails reference and limits

**deny** = refused, the agent is told why, the refusal is logged in
`.sdlc/logs/guard-decisions.jsonl`. **ask** = the IDE asks you to approve;
when nobody is there, and always in Codex, it is a refusal ([below](#a-question-when-nobody-is-there)). Layers: 1 = agent
hooks (Copilot, Claude Code, Codex: the same rules; each tool's edit and shell tools are
understood, including Codex's `apply_patch` and `bash -lc "..."`), 2 = git hooks, 3 = your CI (with the optional `check-pr` stage, [docs/05](05-ci-jenkins-sonar.md)),
4 = GitHub branch protection and CODEOWNERS. `java .agent/Sdlc.java selftest` checks the
layer-1 and layer-2 rules (part of the kit's self tests, about 4,500 checks in all).

## Files

| Rule | 1 | 2 | 3 | 4 |
| --- | --- | --- | --- | --- |
| No reading or writing secrets (`.agent/local.env`, `.env`, `~/.m2/settings.xml`, keystores, ssh keys, the login files of the agent tools such as `~/.claude.json`, a `.credentials.json` in any folder and `~/.codex/auth.json`, shell histories, `/etc/shadow`, ...) by tools or shell words. On a disk that ignores letter case (macOS, Windows) these file names count in any case (`.ENV`, `ID_RSA`); the folder `secrets/` keeps its case, since a `Secrets` folder is often a package or a page of a project. A bare word that is a file of such a name is read as the file where a program opens it (`cat id_rsa`, `cp secrets x`, `sort < secrets`, `cd /etc && cat shadow`), and is a word elsewhere (`git commit -m secrets`, `make secrets`). Not covered: not every program that opens a file it is given by a bare name | deny | credential files can't be committed | - | - |
| No password or token written into a file: a key of a known form (GitHub, AWS, Slack, ...), `password=...`, `token = "..."`, `"password": "..."`, `setPassword("...")`, `<password>...</password>`, `token := "..."` | - | a line that is added is refused, in settings files and in code | - | the same check on the whole change |
| No reading secrets through globs (`cat .agent/*`, `.agent/local.en?`) or whole-folder readers (`grep -r`, `rg -uu`, `tar`, `zip`, `cp -r`, `find -exec`) over a folder that holds one; use `git grep` or name the code folder | deny | - | - | - |
| No NUL character in a command or in the name of a file to read: a program cuts the text there or drops the character, so `.agent/local.env` with one behind it could still open the file. In the text of a file that is written it is free | deny | - | - | - |
| The tool itself refuses credential files as `--file` input, and `docs publish` attaches only image files inside the draft's folder | tool | - | - | - |
| No edits of guardrail and state files (`.agent/`, `.githooks/`, `.github/` agents, prompts, skills, hooks, instructions, workflows, the actions and scripts that workflows run, `dependabot.yml`, CODEOWNERS, `AGENTS.md`, `.vscode/`, `.git/config`, `.git/hooks/`, `.sdlc/` except drafts and inbox) by tools **or shell writes** (`>`, `tee`, `sed -i`, `cp`, `mv`, `rm`, `Set-Content`, `git checkout --`, ...). On a disk that ignores letter case (the usual one on macOS and Windows, noticed by `.AGENT` answering for `.agent`), the protected and locked paths count in any case: `agents.md`, `jenkinsfile` | deny | warn | warn (check-pr) | CODEOWNERS review |
| An edit tool whose argument `command` says what it does (`str_replace`, `create`, `insert`) and is no shell line: the file it names is judged as with every other edit, and with `view` as a read. Only a tool with `bash`, `shell`, `terminal` or `exec` in its name is judged by its command alone | as the edit | - | - | - |
| No edits of another repository's git settings in the work tree: a `.git` folder or gitfile at any depth (a submodule's `lib/.git`, `tools/mirror/.git/config`) and the submodules' git folders under `.git/modules/`, in any letter case and as Windows reads the name (`.GIT`, `.git.`), by tools or shell writes; a copy or move (`cp -R`, `mv`, `Copy-Item`, `robocopy`) into the work tree of a folder that holds one (one too big to look through: ask). `git status` of this repository can run the programs those settings name (a clean filter, `core.fsmonitor`) when it reads a submodule; the kit's own git calls that read the work tree switch those programs off. Built in: a `paths.protected` of `sdlc.yml` does not drop it. Edit the submodule's files, and use `git submodule` and `git mv` | deny | - | - | - |
| Code edits only after `task start`, only inside the task's scope, by tools **or shell writes** | deny | pre-push: changed code outside the tasks' paths | - | - |
| Relative paths are read from the folder the shell is in: the hook's `cwd`, a tool call's `workdir`, and every `cd` / `pushd` / `Set-Location` in the line (`cd src/main/java && echo x > A.java` is a code edit). For secrets and guardrail files the same words are also read from the repository root and from every folder the line names, so a subshell or a function cannot hide a `cd`; a `cd` in a subshell, in a pipe or in the background moves only the commands in it, `cd -` and `popd` go back, and `$PWD` is the folder the line is in at that point; a path that climbs with `../` is also read as if it came back inside | deny | - | - | - |
| `cd` into a guardrail folder (`.agent`, `.github`, `.githooks`, `.git`, `.vscode`, `.claude`, `.codex`, `.sdlc` except drafts and inbox) | deny | - | - | - |
| Symbolic links are followed: a link in a folder agents may write to (`.sdlc/*/drafts`) that leads to code, a guardrail file or a secret is treated as that file, for edits, shell writes and reads. So is a link that an `ln` or `cp -s` earlier on the line makes (`ln -s /etc q && echo x > q/x`), also where the line first removes what had that name. `mv`, `ln`, `install`, `sed -i` and `perl -i` put a new file in the place of a link to a file, so for them the folder the link is in counts; a target that ends in a slash, or a link to a folder, is followed. A name that the line removes or moves away and then makes again is judged by the folder it lies in, not by where the old link led; a path below that name is still read over the old link. A `..` behind a link (`LINK/../x`) has two readings: the system goes up from where the link leads, and some programs go by the words. Both are judged and the stricter answer counts. Not covered: a link that the same line moves or copies is not followed; a link that the line makes and then removes is still followed, except behind a `mkdir` of that name joined by `&&`; names are seen as removed only for `rm`, `rmdir`, `unlink` and `mv`; and not every other way a single line can make a link and then use it, or a program can change folder before it opens a file | deny | - | - | - |
| A file name with a line break or another control character (LF, CR, tab, NEL, U+2028, U+2029) is refused: agents never write, create, move or delete such a file, by tools or shell writes, whatever the task, and running such a script needs approval. The name is read as the shell and git read it: `$'a\cJb'`, `$'\x{2e}'` and the other `$'...'` escapes as bash decodes them, a backslash at a line end joins the two lines, and a name git quotes in a patch (`"b/docs/a\nb.md"`, `\163` for `s`) is decoded first. A name whose bytes are not UTF-8 (`$'\xff'`, `"\377"` in a patch, a file named so on disk) counts as one with a control character, and so does a name holding U+FFFD, the sign Java reads such bytes as; `Café.java` in UTF-8 is a plain name. A link to such a name is refused as well. `config apply` and `tests lock` refuse such a file too, and change nothing. check-pr fails only a name the change leaves behind, so a pull request may rename or delete one. A message shows the character as `?` | deny | commit refused (pre-commit, for an added, changed or renamed file) | check-pr: FAIL | - |
| Patches (`git apply`, `git am`, `patch`): every file the patch names is checked like an edit, as git reads the patch: the `diff --git` line, `---`/`+++`, `rename`/`copy` lines, names in quotes, and `-p`; a patch the guard cannot read needs approval. `--check` / `--stat` are free | deny / ask | pre-push: changed code outside the tasks' paths | - | - |
| Archives unpacked into the repository (`tar -x`, `unzip`, `7z x`, `jar x`, `cpio -i`), except into build output or the drafts folder | ask | pre-push: changed code outside the tasks' paths | - | - |
| Build, dependency and schema files (`pom.xml`, `.mvn/`, migrations, lint configs) | ask | - | - | review |
| The same files (`paths.ask`, so `package.json` too) written by the shell: a redirect, `tee`, `cp`, `mv`, `install`, `ln`, `sed -i`, `perl -i`, `sort -o`, `sponge` and the other programs that write a file they are given. The answer is the write tool's: none where the task scope names the file, else ask. The shell shows no before and after, so a change of `description` in `package.json` asks too. No question for a command that writes no text into the file (`chmod +x mvnw`, `git checkout -- pom.xml`, `rm`, `mkdir`), for a formatter (`prettier --write package.json`) or for what a build tool writes itself (`npm install`) | ask | - | - | review |
| `package.json` and `package-lock.json`, by an edit tool: the guard compares the file before and after the edit. No question where only these fields of `package.json` change: `description`, `keywords`, `author`, `contributors`, `maintainers`, `license`, `bugs`, `funding`, and in the root file `version` (a plain one, as `1.4.0-rc.1`); in the lock file only the project's own `version`. Every other field asks (`scripts`, dependencies, `main`, `exports`, a field the guard does not know), and so does an edit whose result is not certain: a new file, text that is no strict JSON, an argument or a tool the guard does not know. A line of your own in `paths.ask` that names the file keeps its question. For `pom.xml` see the next row | - / ask | - | - | review |
| `pom.xml`, by an edit tool: no question where the only difference between the file before and after is the text of the project's own `<version>` (`/project/version`), and it is a plain word of up to 64 letters, digits, `.`, `-`, `_`, before and after. Everything else asks: the parent's version, a dependency, a plugin, a property, a profile, a comment, a second `<version>`, a `${...}` value, a DOCTYPE, a file that is no XML or no UTF-8. Shell commands (`sed`) ask as before. A line of your own in `paths.ask` that names the file keeps its question. A module's own version passes as well; if a sibling names the old version, Maven looks for it in a repository | - / ask | - | - | review |
| No edits on a protected branch | deny | commit refused | - | - |
| Hidden files (`paths.hidden`: `.sdlc/hidden/**`, the scoping eval's truth and report) are read and written like secrets: never by agents | deny | - | - | - |
| Locked acceptance tests (`docs/test-locks/<STORY>.json` lists them): no agent edits them, by tools or shell writes; the lock files themselves are protected | deny | commit of a changed locked test refused | check-pr: FAIL when a locked test differs from its lock, or a lock of the base branch is removed or changed outside a lock-only PR; WARN when locks are added | CODEOWNERS (QE) on `docs/test-locks/` |
| `catalog-info.yaml` and the contract allowances (`docs/agent/contracts/`) are protected | deny | warn | warn (check-pr also checks the contract files the base branch's catalog names) | CODEOWNERS (tech leads; architects on `docs/agent/contracts/`) |
| Docs (`docs/**`, `README.md`) | allowed | | | |

## Commands

| Rule | 1 | 2 | 3 | 4 |
| --- | --- | --- | --- | --- |
| Skipping or weakening checks: `-DskipTests`, `-Dmaven.test.skip`, `-Dsonar.skip`, `-Djacoco.skip`, `-Djacoco.haltOnFailure=false`, `-D...failOnViolation=false`, `-fae`, `-fn`, `--passWithNoTests`, ... | deny | - | the build runs them | required checks |
| The same flags through a side door: a wrapper run by a shell (`sh mvnw -DskipTests`), or the environment (`MAVEN_OPTS`, `MAVEN_ARGS`, `JAVA_TOOL_OPTIONS`, `GRADLE_OPTS`, `NODE_OPTIONS`, `npm_config_*`; inline, `export`, `set`, `$env:`). `sdlc verify` also refuses to run while such a variable is set | deny | pre-push needs a verified build | the build runs them | required checks |
| Switching a Maven profile off (`-P!quality`, `-P-quality`) | ask | - | the build runs them | required checks |
| CI-only goals: `deploy`, `release:*`, `sonar:sonar`, `versions:set`, `npm publish`, `npm version` | deny | - | - | - |
| Dependency and snapshot changes: `npm install` / `pnpm add` / `yarn add`, `-u` / `--updateSnapshot` | ask | - | - | - |
| Disabled or focused tests, in their usual spellings (`@Disabled`, `@Ignore`, `assumeTrue(false)`, `it.skip`, `.only`): a text check of the added lines, a helper (see the limits below) | note after edit | commit refused (the configured patterns) | check-pr (what the lint is sure of; a skip it cannot know to be unconditional, and an assumption that never holds, is a warning) | - |
| `--no-verify` (and any abbreviation git accepts, e.g. `--no-veri`), `-n`, changing `core.hooksPath`, `SDLC_*`/`HUSKY=0`/`SKIP=` variables, and `GITHUB_BASE_REF`/`CHANGE_TARGET` (they name the base as `SDLC_BASE_BRANCH` does) | deny | - | - | - |
| Git settings and variables that make git run a program: `core.fsmonitor`, `core.pager`, `core.editor`, `core.sshCommand`, `diff.external`, `filter.*`, `merge.*.driver`, `tar.*.command`, `man.*.path`, `gpg.*.defaultKeyCommand`, `credential.helper` with a command or options, ... (`git config` and `git -c`), `GIT_SSH_COMMAND`, `GIT_EXTERNAL_DIFF`, `GIT_EDITOR`, ... Harmless values (`cat`, `less`, `true`, empty) are fine | deny | - | - | - |
| Variables and options that load other code into the tools: `LD_PRELOAD`, `DYLD_*`, `BASH_ENV`; an agent, trust store or proxy setting in `JAVA_TOOL_OPTIONS`, `MAVEN_OPTS`, `GRADLE_OPTS`, ... (`-javaagent`, `-Djavax.net.ssl.*`); `--require` / `--import` in `NODE_OPTIONS`; a shell setting that switches the git hooks off (`SHELLOPTS`, `BASHOPTS`); Java options on the guard's own tool (`java -javaagent:... .agent/Sdlc.java`, `java -cp ... sdlc.Main`) | deny | - | - | - |
| `PATH` with a folder agents can write to first (inside the repository, a temp folder, a relative folder); `HTTPS_PROXY` / `HTTP_PROXY` / `ALL_PROXY` | ask | - | - | - |
| Git pointed somewhere else: pushing to an address instead of a remote (`git push https://...`, `--repo`, `--receive-pack`), `git remote set-url`, `--git-dir` / `--work-tree` / `--exec-path`, `git daemon` | deny | - | - | - |
| A program of the agent's choosing at the other end of a transfer, which git starts on this machine for a local path or an ssh remote: `--upload-pack`, `--receive-pack`, `--exec` (and any start of their names git takes) on `fetch`, `pull`, `clone`, `ls-remote`, `archive`, `fetch-pack`, `send-pack`, `push`; `git clone -u`; `remote.<name>.uploadpack` / `receivepack` and `protocol.allow` by `-c`; `GIT_ALLOW_PROTOCOL` with `ext` (an `ext::<command>` address runs the command) | deny | - | - | - |
| `git remote add` / `rename` / `remove`, pushing to a remote other than `origin`, `git worktree add`, and git commands that run a command of the agent's choosing (`git rebase --exec`, `git bisect run`, `git submodule foreach`, `git difftool -x`, `git grep -O<program>`; refused where the guard refuses the command itself), `git submodule add`, `git lfs install` | ask | - | - | - |
| Git aliases: defining one (`git config alias.*`, `git -c alias.*`, config includes) is refused; an existing alias is expanded and checked like the command it runs; shell aliases (`!...`) are refused | deny | - | - | - |
| Shell spellings that hide a path: `{a,b}` braces, `$'..'` escapes, backslash escapes (`local.e\nv`) and variables set in the same line are expanded before checking, also inside the line's `$(...)`; a path built from a variable the guard cannot resolve needs approval. So does a file to write that such a variable names alone (`echo x > "$1"` in a function, `cp a "$F"` with no `F=` on the line, `cp "$@"`), or that a command's output names (`> "docs/$(git config user.name).md"`; `$(pwd)` and `$(git rev-parse --show-toplevel)` are read as the folder, `$(basename PATH)` as the name, also in a value the line sets: `ROOT=$(pwd); echo x > "$ROOT/AGENTS.md"`; a name that starts in the temp folder is free, as is a new temp file (`$(mktemp)`, `$(mktemp /tmp/n.XXXX)`; `mktemp -p DIR` asks), a commit id in the name (`$(git rev-parse --short HEAD)`), and a name `basename` gives in a folder where no guardrail file can lie (`docs/$(basename "$f" .txt).md`). A repository that itself lies in the temp folder is no temp folder). A value with blanks is also read cut into words, as the shell cuts it where it stands unquoted (`F="a AGENTS.md"; touch $F`, `c="rm -rf"; $c /`). A name the line sets and a command sets again (`read D`, `printf -v D`, `for D in`, `D+=`) is one the guard does not follow: a path built from it asks, and each value the line itself gives the name is read too (`for f in a; do f=.env; cat "$f"; done` is refused). An array of plain words is read as its words (`files=(a b); wc -l "${files[@]}"`), a credential file among an array's values is refused, and an array assignment runs nothing; any other array asks where it is read. A variable the line gives two values, or uses before it sets it (`D=.agent; echo x > $D/sdlc.yml; D=docs`), is read with each value and the strictest answer counts. A loop over plain words (`for f in bill cli; do cat src/$f.ts; done`) is read once for each word, as the shell runs it, also where the words stand in a variable the line set once (`FILES="a b"; for f in $FILES`) and where a word is a pattern (`for f in docs/*.md`, read as the pattern); a loop over anything else (command output, a name the guard does not know), a loop whose variable the line sets again, and more than 64 passes need approval as before A loop over a pattern (`for f in /tmp/x/*`) is read with the pattern as each name: a file written under it outside the repository is refused like the plain path (`"$HOME/.claude/$(basename "$f")"`, also `cp a ~/backup/*`), and `$(basename ...)` is read as the name it prints in every word; inside any other `$(...)` a loop's variable counts as not known. A value the shell changes on the way (`f=${f%.txt}.env`, `x=${Y:-default}`) is not followed: it is also read as typed, so a path in it asks or is refused as before. A value set from a command's output is read from the line with what stands behind its bracket (`X=$(mktemp -d)/../..` is not the new temp folder); the output of more than one command is not known. Arrays in plain words are followed, also with quotes round a word, with `+=( )` and by index (`${a[1]}`); with `declare -n` (also `typeset -n`, `local -n`) on the line no array or other variable is: a path built from one asks. A function's body and the text of a `trap '...'` are read with the values the line gives later, as the shell runs them later; a trap's text is checked as a command line of its own. A `$(...)` that stands in a word with other text is read as it is between double quotes (`echo y > $(pwd)/AGENTS.md` is refused like `"$(pwd)/AGENTS.md"`), and a quote ends a variable's name (`"$f"nv` is `$f`, then `nv`). A `cd` into `$(pwd)/...`, `$(git rev-parse --show-toplevel)/...` or `$(mktemp -d)/...` is followed to that folder. | deny / ask | - | - | - |
| A value the shell changes before it uses it (`${f%X}`, `${f/a/b}`, `${!name}`) in a path, and a program named by a variable (`$CMD args`, `c="rm -rf"; $c /`) | ask | - | - | - |
| A command behind a shell keyword or in a group (`if`, `then`, `else`, `elif`, `while`, `until`, `do`, `{`, `!`, `coproc`, a function body), or behind an assignment (`x=1 cmd`, `x+=1 cmd`), is checked like any other command | as the command | - | - | - |
| Comments and the text of a heredoc are no part of a command, so a quote in one (`# it's fine`) hides none of the lines after it. A heredoc's `$(...)` is checked, unless its end word stands in quotes, and its text is checked as commands unless it is the text of a file (`cat > FILE <<EOF`) or of a commit message | as the command | - | - | - |
| Files a command reaches without naming them: what `find` deletes (`-delete`), writes (`-fprint`, ...) or gives to a command (`-exec`, `-execdir`, `-ok`), found in the folders as `find` would (a test the guard does not know, as `-newer`, takes every file); the names that `echo`, `printf`, `ls`, `find` or `git ls-files` print for `xargs` or `parallel` (for the last three only the guardrail files among them); names from any other source are not seen | as the named file | - | - | - |
| Files and commands in the program text of `sed` (`w`, `W`, `s///w`, `e`) and `awk` (`print > "FILE"`, `print \| "cmd"`, `system("cmd")`, `-i inplace`), where they are written out; a program from a file (`-f`) and a name the program puts together from its input are not seen | as the named file or command | - | - | - |
| A line that sets `IFS` for the commands after it (`IFS=X; cat $f`): the shell then cuts a variable's value into words where the guard does not. also `IFS+=`, `read IFS`, `IFS=: eval ...`. `IFS= read -r line` and `IFS=, read -r a b` are free | ask | - | - | - |
| What a copy writes (`cp`, `mv`, `ln`, `install`, `Copy-Item`) is its last operand or the folder `-t` / `--target-directory` (also shortened: `--target=`, `--t`) / `-Destination` names, and in a folder the file with each source's name (`cp /tmp/x/AGENTS.md .` writes `AGENTS.md`; a source of an unknown name, `cp "$f" .`, asks where a guardrail file can lie in the folder (the root, `.github/`); a pattern that stands for names to come and fits a guardrail file is refused, also one that is not there yet (`cp /tmp/x/CLAUDE* .`); `ln -s /tmp/x/AGENTS.md` too; a copy of everything, `cp x/* .` or `cp -r x/. .github/`, is refused where the guard cannot see the names and the folder holds guardrail files; `cp -l`/`cp -s` of a guardrail file is refused like `ln`), whatever follows it: a redirect (`2>/dev/null`), an option, an input file, a comment. `>|`, zsh's and tcsh's `>!`/`>>!`/`&>!`/`>&!`, and `>& FILE` are writes like `>` | as the write | - | - | - |
| Shell writes outside the repository: a redirect (`>`, `>>`), `tee`, `touch`, `truncate`, and the target of `cp`, `mv`, `ln`, `install`. In and below the system's temp folder (`/tmp`, the folder `TMPDIR` names; build logs, the agent's scratch folder) and to the null device they are free. Judged by the place the write really goes to, so a link in the project that leads out counts as its target. `sed -i` and `perl -i` are refused on a file that is there in a hidden place or a system folder (`/etc/hosts`, `~/.bashrc`) and free beside the project and in the home folder. Not covered: `dd of=`, `rsync`, `tar -C`; programs that only change a file's rights, or make folders, are not judged by place | deny | - | - | - |
| A program that writes a file it is given is judged like `>` on that file: an archive (`tar -cf`, `zip`, `7z a`, `jar cf`, `ar`, `cpio -o -F`, and the files `tar --remove-files` and `zip -m` take away), a filter's output (`sort -o`, `uniq IN OUT`, `xxd IN OUT`, `split`, `openssl -out`, `pandoc -o`, `sponge`, `link`, ...), a build's or a check's output file (`gcc -o`/`-MF`, `javac -d`, `java -Xlog:...:file=`, `go build -o`, `mvn -l`, `tsc --outDir`, `pytest --junitxml`, `mypy --junit-xml`, `strace -o`, `valgrind --log-file`, `script FILE`, ...), `gzip FILE` and its like, a key file (`ssh-keygen -f`, `keytool -keystore`), an edit in place of a file named on the line (`yq -i`, `prettier --write FILE`, `gofmt -w`, `black FILE`, `eslint --fix FILE`, `dos2unix`, `ed`, `vim -c`), and the copy that `cp -S .md`, `sed -i.md` or `patch -z .md` keeps where its name is a guardrail file. Outside the repository a new file beside the project or in the home folder is free (`tar czf ../backup.tgz src`), one that is there already asks, and a hidden place (`~/.bashrc`) or a folder of the system is refused; an edit in place there by a formatter is not looked at. Free: the scope, build output, documents and the temp folder; a guardrail file that is only read (`sort AGENTS.md`); a formatter given a folder or a pattern; a name a variable gives that the guard cannot resolve; a program that is not in the list | as the write | - | - | - |
| `patch` is read by the file it is given (`patch FILE PATCH`), its `-o` file, or the names in the patch (an operand, `-i`, or `< x.patch`, also a context diff) with `-pN` and `-d`; a patch the guard cannot read asks | as the write / ask | - | - | - |
| `mv` of a folder that holds guardrail or state files (`mv docs documentation` takes `docs/test-locks/` along), also `tar --remove-files`, `zip -m` and `gzip -r` of one | deny | - | - | - |
| A command given to `uv run`, `poetry run`, `pdm run`, `pipenv run`, `conda run`, `hatch run`, `npx`, `npm exec`, `valgrind` or `cmake -E env/time/chdir` is checked like the command alone, and the small tools of `cmake -E` (`copy`, `rename`, `rm`, `tar`, ...) like the shell's own | as the command | - | - | - |
| Command output used inside a command (`$(...)`, backticks) when it could be a path the agent chose: file contents, decoded text (`cat $(echo ... \| base64 -d)`). Facts (`date`, `pwd`, `git rev-parse`, `git diff --name-only`, ...) and a commit message in a quoted here-document are free | ask | - | - | - |
| Making, moving or deleting a tag (`git tag v1`, `-a`, `-f`, `-d`): the release process does it. A command that only lists is free: `git tag`, `-n`, `-l`, `--contains`, `--no-contains`, `--merged`, `--no-merged`, `--points-at`, also with `--sort`, `--format`, `--column`, `--color`. An option the guard does not know is refused, also a shortened one (`--cont`) | - / deny | - | - | - |
| Force push, deleting remote branches, pushing tags, pushing to protected branches | deny | pre-push refused | - | rulesets |
| Rewriting refs (`filter-branch`, `filter-repo`, `update-ref`, `replace`, `send-pack`/`receive-pack`, `symbolic-ref` with a second word or `-d`), and a `fetch` or `pull` that sets the local copy of a remote branch from anything but that branch (`git fetch origin +mine:refs/remotes/origin/develop`, `git fetch . x:refs/remotes/origin/develop`), or with refspecs read from its input (`--stdin`); a push into such a copy (from a clone back into the project) or into `refs/replace/`, a fetch into `refs/replace/`, `git remote set-head` with a branch of the command's choosing (`--auto` is allowed), and `-c remote.*` or `-c url.*` on a git command (as `git config` of those keys), or another `HOME` or `XDG_CONFIG_HOME` (another git configuration): the checks measure a change against that copy and its commit. Local `rebase` and `commit --amend` are allowed; pushing rewritten history needs a force push, which is denied | deny | - | - | force-push block |
| `git reset --hard`, `git clean -f`, `git checkout -- .`, and what discards as much (`checkout -f`, `switch -f` / `--discard-changes`, `reset --merge`, `checkout-index -f -a`, `read-tree --reset -u`), `stash drop`, branch delete/rename (`git clean -n` is free) | ask | - | - | - |
| Git in its other spellings gets the answer of the plain one: options before the subcommand (`git -C .agent rm sdlc.yml`, `git --no-pager rm`), options cut short or grouped (`reset --ha`, `push --mi`), paths as git reads them (`:/x`, `:(top)x`, `:(icase)x`, `*` across folders, `:!src` for all but `src`, `./` and `src/..` for `.`), a folder that holds guardrail or out-of-scope files, and the files git itself writes (`diff --output`, `archive -o`, `format-patch -o`, `bundle create`, `merge-file`, `checkout-index`, `lfs track`). A `-C` folder the guard cannot read on a command that changes files, and `--pathspec-from-file`, need approval | deny / ask | - | - | - |
| `git clean -x`, git config outside the repo, `git maintenance register` / `start`, identity/credential/remote changes | deny | - | - | - |
| `git config` in a form the guard does not know. Options are read as git reads them: up to `--` or the first key; after the key every word is a value. Only these options, written out in full, are known: `--local`, `--global`, `--system`, `--worktree`; `--get`, `--get-all`, `--get-regexp`, `--list`/`-l`; `--add`, `--unset`, `--unset-all`, `--replace-all`; `--file`/`-f`, `--default`, `--type`, `--value`, `--url` (each with its operand); `--show-origin`, `--show-scope`, `--name-only`, `-z`, `--fixed-value`, `--no-includes`, `--all`, `--regexp`, `--show-names`, the type options; and the subcommands `get`, `list`, `set`, `unset`. A shortened, negated or other option, two actions at once, a write with `--file` or outside the repository, and `git checkout-index --prefix`/`--temp` are refused. `GIT_COMMON_DIR`, `GIT_INDEX_FILE` and `GIT_OBJECT_DIRECTORY` are refused like `GIT_DIR` | deny | - | - | - |
| `git update-index --assume-unchanged`, `--skip-worktree`, `--fsmonitor-valid` (also shortened), in this repository or a submodule: git status then skips the file, so its changes are hidden from the guard, the Stop hook and the review. The `--no-` forms are free | deny | - | - | - |
| A command that an option or a variable makes a program run gets the answer it has when typed alone: `tar` (`--checkpoint-action=exec=`, `-I` / `--use-compress-program`, `--to-command`, `-F` / `--info-script`, `--rsh-command`, `--rmt-command`, `TAR_OPTIONS`), `zip` (`-TT`, `--unzip-command`, `ZIPOPT`), `sort --compress-program`, `split --filter`, `install --strip-program`, `man -P`, `rg --pre`, `less '+!...'`, `LESSOPEN`, `LESSCLOSE`, `MANPAGER`. So `tar -I zstd` is free, `tar -I 'rm AGENTS.md'` is refused, and a script nobody reviewed asks. `rg --pre`, `LESSOPEN`, `LESSCLOSE` and `less '+!... %'` run the command with the name of each file that is read, which the line need not show: they ask as well, unless the program only reads (`cat`, `zcat`, `lesspipe`, `pdftotext`, ...) | deny / ask | - | - | - |
| A new repository that takes settings the guard cannot check: `git clone` / `git init` with `--template` (an empty `--template=` is free) or `--separate-git-dir`, and `git clone -c` / `--config` with a key that `git -c` refuses (a program, a hooks path, an alias, an include, a remote) | deny | - | - | - |
| Approval lines (`SDLC-APPROVED`) in any command | deny | - | - | - |
| `gh pr merge`, `gh pr review --approve` / `-a`, releases, repo settings, secrets, `gh auth token`, `gh auth status --show-token`, `git credential ...`, raw `gh api` writes in every spelling (`-XPUT`, `--field=`, `-fk=v`, GraphQL mutations), `gh alias` changes, `gh extension install` | deny | - | - | rulesets |
| A `gh` command the guard does not know (an alias or extension) | ask | - | - | - |
| Story and task keys on the command line must be Jira keys (`PAY-123`), so the tool never writes outside `.sdlc/` | tool | - | - | - |
| `gh pr create` (or its alias `gh pr new`) before the PR gate is met | deny | - | - | - |
| `git push` of an unreviewed or unverified fix while a PR is open, or after `loops.ci.max` failed CI rounds | deny | pre-push runs verify | - | - |
| Starting another implementer or ci-fixer after `loops.review.max` rounds, or after a round without progress until a person's decision is committed | deny | - | - | - |
| Network tools (`curl`, `wget`, `ssh`, `scp`, `Invoke-WebRequest`, ...). `curl` to this machine itself (`localhost`, `127.0.0.1`) that prints its answer or drops it (`-o /dev/null`, `> /dev/null`) is free: the project's own dev server | ask | - | - | - |
| Inline interpreter code (`node -e`, `python -c`, `perl -e`, `ruby -e`, `deno eval`, `python3 - <<'EOF'`, code piped in: `echo '...' | python3`, also with options only: `| python3 -u`, ...), which could write files the guard cannot see. `node --test` runs the project's test files and is free | ask | - | - | - |
| Running a file nobody reviewed (`sh x.sh`, `python3 x.py`, `node x.js`, `java X.java`, `./x.sh`, `source x.sh`; also behind an option and its value, as in `java -cp lib X.java` or `node --import=./x.mjs y.js`): outside the repository, in `.sdlc/`, not committed, changed outside the task scope, or written outside the scope by the same line before it runs (`echo x > tools/p.sh; sh tools/p.sh`). Committed files, in-scope changes, new test files in the scope and build output (`target/`, `dist/`, `node_modules/`) run freely. The same holds for what `java` loads beside its program: its class and module path (`-cp`, `-p`, `CLASSPATH`) and agents (`-javaagent`). A folder of the project and the libraries that build tools keep in the home folder load freely, and so do the classes the agent compiled in its scratch folder; a jar there asks unless it is build output. A build or test tool that is told to run one file asks for the same reasons when the file is outside the repository or in `.sdlc/` (`make -f`, `pytest FILE`, `cmake -P`, `go run FILE`, `gradle -I`, `JAVA_HOME=`, `CC=`, ...); a folder it works in (`make -C`, `npm --prefix`) does not. A script in the agent's scratch folder (Claude Code: `<temp>/claude-.../scratchpad`) runs when it is there before the line starts, is the first thing the line does and has nothing but plain readers (`head`, `tail`, `grep`, ...) beside it: the guard keeps a copy of its text in `.sdlc/logs/scratch/` and a line in `.sdlc/logs/scratch-runs.jsonl` (the script file only, as it was when the line was checked; not a file it loads). When the copy cannot be saved, or the line sends the script's output to the script itself, the guard asks. The hook at the start of a session and of a subagent (`SubagentStart`) tells the agent where that folder is, and a refusal names it too: the folder Claude Code names to the hook, else one made from the session's id (not on Windows) | ask | - | - | - |
| Packages downloaded and run on the spot: `npx <pkg>` when it is not in `node_modules/.bin`, `npx --yes`, `npm exec`, `pnpm dlx`, `yarn dlx`, `bun x` | ask | - | - | - |
| Downloaded code piped into an interpreter (`curl ... \| sh`, `iwr ... \| iex`) | deny | - | - | - |
| Machine changes (`sudo`, `su`, `chown`, `mkfs`, `dd`, `setx`, `reg`, `shutdown`) | deny | - | - | - |
| Printing the environment (`env`, `printenv`, `set`, `Get-ChildItem env:`, `ps e`, `/proc/<pid>/environ`), `$...TOKEN` variables | deny | - | - | - |
| Recursive deletes outside build output; deleting outside the project or `.git`. The agent's scratch folder is its own: files and folders below it are written and deleted freely | ask / deny | - | - | - |
| Encoded PowerShell (`-EncodedCommand`) | deny | - | - | - |
| Running the hooks, `setup`, `upgrade` or `config apply` by hand; `tests lock` (QE's approval); `mandate approve` (a person's decision); `eval` (its report shows the ground truth); `tasks create` or `stories create` with `--create-anyway` (a person checks Jira first) | deny | - | - | - |
| The tool's commands for a person (`setup`, `upgrade`, `config apply`, `tests lock`, `mandate approve`, `eval`, `tasks create` or `stories create` with `--create-anyway`) when a coding agent runs the tool, however the command line was spelled: the tool itself refuses them (exit 3) when it sees a variable an agent's terminal carries (`CLAUDECODE`, `CLAUDE_CODE_ENTRYPOINT`, `CODEX_THREAD_ID`, `CODEX_SANDBOX`, `CODEX_CLI`, `AI_AGENT`, `COPILOT_AGENT`, `COPILOT_CLI`, `GITHUB_COPILOT_CLI_MODE`, `GEMINI_CLI`, `CURSOR_AGENT`, `AGENT_CLI`, or the kit's own `SDLC_AGENT`, which a team sets for an agent the list does not know). A person runs them in a terminal of their own, not through the agent (Claude Code's `!` prefix runs in the agent's terminal). A command that takes one of these variables away or changes it (`unset`, `export -n`, `declare +x`, `NAME=` before a command, `env -u`, fish `set -e`, PowerShell `Env:`) is refused, read as the shell runs it, so the names in a commit message or a search are only text; `unset $v` with a name known only at run time, and a command started without any variables (`env -i`, `exec -c`, `systemd-run`, `setpriv`, `runuser`, `pkexec`, `bwrap`, `envdir`, `chpst`, `machinectl`, `flatpak-spawn`, `start-stop-daemon`) ask. Known gaps: a launcher that clears the variables and is not in this list; and a script run from the scratch folder (or inline code a person approved) can start the tool without the variables (`env -i`, `subprocess.run(..., env={})`), with the kept copy in `.sdlc/logs/scratch` as the record. The guard reads text, so the tool's own check is the main line | deny | - | - | - |
| The same commands of the tool written out behind a program that runs another (`timeout`, `nice`, `stdbuf`, `script`, `expect`, `socat`, `find -exec`, `gdb --args`, `screen`, `tmux`, `parallel`, `pnpm exec`, ...), as `java .agent/Sdlc.java`, `.agent/bin/sdlc` or the bare `sdlc` on the PATH (also `sdlc.exe`, `sdlc.bat`) where a program runs it (`find -exec`, `pnpm exec`, `fd -x`, behind `screen`, `unshare`; elsewhere the bare word is a file, folder or package: `ls sdlc setup`, `make -C sdlc setup`); in PowerShell's `Start-Process java -ArgumentList ...` and `Invoke-Expression` (also with `-Command:`, shortened or common parameters); and where `{a,b}` braces make them | deny | - | - | - |
| Words of the tool that are filled in only when the line runs, where they could make one of those commands: a variable the guard cannot resolve (`tasks create PAY-1 $F`, `"$@"` in a function or `sh -c`, cmd's `%X%` and `!X!`), a glob (`appr*`, `set[u]p`), braces too many to read, cmd's `^`, a PowerShell expression in brackets, the `{}` of `find -exec`, what `xargs` or `parallel` add from their input; also the tool's own path given that way (`java $J setup`, `xargs -I F java F setup`), `java @FILE` before the program (the program and its words come from a file), `Invoke-Expression` with text piped in or made by an expression, and `at`/`batch` (they run what is piped in, later). `task start $KEY`, a loop over written keys and other commands no such word can turn into one of those run freely, as do `grep`, `ls` and `wc` naming the tool's file | ask | - | - | - |
| A shell or pseudo terminal that reads its commands from what is typed or piped in (`... \| sh`, `script` with no command), and an `expect` script | ask | - | - | - |
| Docker, kubectl, helm, terraform; `pip install` | ask | - | - | - |

Shell commands are split and checked part by part, through `bash -c`, `sh -c` (also `ksh`, `mksh`, `yash`, `csh`, `tcsh`, `fish` and the like), `busybox`/`toybox`, `trap`, `cmd /c`,
`powershell -Command`, `eval`, `Invoke-Expression` (`iex`), `xargs`, `env` (also the text of `env -S`), `timeout`, `nice`, `stdbuf`, `script -c`, `expect -c`,
`socat EXEC:`, `watch`, `flock`, `tmux`, `$( )` and backticks. A program of that kind takes options of its
own, so each word the command behind it can start at is checked. A line with backslashes is read
both ways, as sh/bash (`\n` is `n`) and as cmd/PowerShell (a path separator), and the stricter answer wins.

## External systems (MCP)

Agents **read** Jira, Confluence, GitHub and SonarQube through MCP. Any MCP tool whose name says
create, update, delete, transition, comment, merge, push, approve, publish, run, dispatch, ... is denied
(the action is the name's first verb, so `get_pull_request` is a read and `get_or_create_branch` a write);
an MCP tool with no verb the guard knows needs your approval;
a tool that is given a credentials file (`paths.secret`) by path or `file:` address is denied whatever its name,
as a server may read files of this computer (a search or a text that only names one is free, and so is a label, a topic,
a branch or a page of the running app called `secrets`: under an argument that is not for files only a value that looks like
the path of a file counts, `.agent/local.env` or `secrets/db.txt`, or one there is a file of);
writes go through the tool, which can only: comment (never an approval line; its own comments say what
was published, opened or merged, whether CI is green, and once for each stop what waits for a person), move
issues forward to In Progress / In Review (Done only with `jira.agentMayClose`), create sub-tasks from the approved
LLD, add a remote link, and publish the test design and the team's LLD. Every write is logged
in `.sdlc/logs/atlassian.jsonl`. The generated `.vscode/mcp.json` also starts the Data Center,
GitHub Enterprise and SonarQube servers in read-only mode.

**Which issues it moves.** `task start` moves an issue only from a ready status: the one it was created
with, one of `jira.statuses.ready`, or one that Jira counts as "to do" and that has a usual name (To Do,
Backlog, Refined, Ready for Dev; [docs/04](04-daily-workflow.md#what-jira-shows) has the list). Any other
status stays, and so does a move back by a person after the work began. While the pull request is open, a
new `task start` does not return the issue to In Review.

## A question when nobody is there

In a run without a person (a build server, a job at night) nobody can say yes to an **ask**. Then the
guard refuses the call. The refusal gives the question and its reason, says that nobody is there, and
tells the agent what to do: take the way without a question if the reason names one, else go on
without the step and report it as an open point.

- `guard.unattended` decides whether a person is there. [docs/03](03-configuration.md#guard) lists its
  values and the signs that `auto` uses.
- **Codex cannot ask.** It reports a hook's "ask" as unsupported and then runs the call (seen in the
  source and in version 0.179.0). So for Codex every **ask** is a refusal, also with you there and with
  `guard.unattended: never`, and so it is for a hook whose `--for` names a program the kit does not
  know. Do such a step yourself, outside Codex. Codex also runs the call when a hook fails or takes
  too long; the generated `.codex/hooks.json` says `onFailure: block` against that (Codex 0.179 reads
  it; an older version may not).
- An **ask** can become a **deny**. An **allow** and a **deny** never change.
- The log calls such a question `UNANSWERED` (a normal refusal is `DENY`, a question to a person `ASK`).
- `sdlc retro` lists these questions apart from the refusals, grouped by reason, so you see what the
  run could not do.

## Workflow gates

| Gate | Enforced by |
| --- | --- |
| Test design approved before the LLD and the tasks | designer agent and `/design` (`approval check`); `tasks create` while `gates.testDesign` is `required` |
| LLD approved before tasks and code | `tasks create` and `task start` (also re-checks that the page did not change since) |
| Four eyes: the person who saved the page version cannot approve it (`gates.allowSelfApproval`) | `approval check`, `tasks create`, `task start` |
| Task scopes are narrow: at least `guard.minScopeDepth` folders before the first wildcard (Java 4, Node 2), nothing outside the repository. A scope line is a path or a glob with no text after it: the guard compares it as written, so `src/tariff.ts (new file)` would match no file | `docs publish` of the LLD, `tasks create` |
| A blocking review finding stops blocking only when a person decided it: one line in `docs/agent/review-decisions/<STORY>.md` that quotes them, in a commit the next round reviews. An agent writes the line and no tool checks the words: a tech lead reads it in the pull request | reviewer agent; CODEOWNERS; the pull request's checklist |
| Task dependencies (`dependsOn`) started first (approved first with `loops.review.each: task`) | `task start` |
| Verified build before finishing | Stop hook (up to `guard.maxStopBlocks` times; once where verify already ran on these files and failed, so that the agent can say honestly that it fails), pre-push hook |
| Review rounds: report for HEAD, no uncommitted changes, no contradictory or copied report, min..max. A review of the story is a round of every started or approved task | `review record`, PR gate |
| A BLOCKING finding blocks only when it was reproduced: without `repro: <command> -> <output>` the report is not recorded | `review record` |
| A BLOCKING finding cites an acceptance criterion, a scenario (`TS-..`) or a defect class. With only a rule id or a word such as "style" the report is not recorded; an unclear citation is recorded with a warning. No tool checks that the scenario or criterion exists | `review record` |
| The review loop stops without progress: a blocking finding is back (same file and same cited scenario, criterion or rule, or the reviewer's `SAME CLASS AS`), or the number of blocking findings does not fall. A line added to `docs/agent/review-decisions/<STORY>.md` in a later commit allows one more round | `review record`, `task start`; `status` shows it |
| A round on the same commit as the round before it is refused and uses up no round: a review round (except the one confirmation round after an approval while below `loops.review.min`, and a round that reads a newer LLD), a failed QA round, a failed CI round | `review record`, `qa record`, `ci wait` |
| No pull request, and no push to an open one, from an old LLD: a newer version published here is approved and taken by `tasks create` first, and the last review is newer than that (one round on the same commit is allowed for it). The gate reads what `docs publish` and `tasks create` recorded; an edit made by hand in Confluence is seen by `check-pr` outside CI and by `task start`. Not checked: a new version of the test design | PR gate, PreToolUse on `git push`, `check-pr`, `status` |
| QA recorded a PASS at HEAD for required integration, API, contract or e2e scenarios. Missing, blank, skipped or duplicate results trigger an advisory warning. | PR gate checks the verdict and commit. `qa record` and `status` report evidence gaps. |
| Every task scenario has a link. The named file must exist and contain the supplied name, if any. `manual:`, `other-repo:` and `n/a:` are explicit exceptions. | `trace`, PR gate. A reference alone cannot prove execution or assertion quality. |
| PR only when all of the above hold | PreToolUse on `gh pr create` |
| Every fix reviewed and verified before it is pushed to an open PR; max failed CI rounds | PreToolUse on `git push` |
| Solution design approved before component stories; publish refused while components are disputed, requirements uncovered, removals not marked breaking, or names unknown to the catalog | `docs publish ... solution`, `stories create` |
| The LLD's lane is at least what the facts imply; a cross-component LLD names the current slice hash of an approved solution that includes this component | `tasks create` (lanes.enabled) |
| Contract files change only as the story's lane allows: nothing in patch, additions in component, exactly the slice's operations in cross-component; breaking changes only when the solution says `compatibility: breaking` | `check-pr` and the PR gate (from the committed `docs/agent/contracts/<STORY>.json`) |
| Acceptance tests locked by QE before code (`tests.lockAcceptance`) | `task start`; `verify` refuses while a locked test is changed |
| Agents cannot lock tests or run the scoping eval | PreToolUse on `sdlc tests lock` / `sdlc eval` |

## What is weaker with the workflow off

With [`workflow.enabled: false`](03-configuration.md#workflow-on-or-off) an agent works in its own way, and a
rule that stops it often and finds little costs more than it gives. So these rules ask for less there. With the
workflow on, none of this holds. Protected branches, forced pushes, secrets and guardrail files are refused in both.

- **Nobody compares the change with its ticket unless a person asks** for
  [`/ticket-check`](04-daily-workflow.md#the-ticket-check). In 60 runs it was most of the extra time and found one fault.
- **The short rules file says less.** It no longer names `project-profile.md`, asks for a test that fails without the
  fix, or lists the ways to switch a test off. The hooks refuse a switched-off test all the same. A session that
  starts with this file in place hears the rules once, from the file.
- **A session may end after the project's own tests** in place of `verify`. The hook sees that a command that runs all
  tests ran to its end on this code (`npm test`, `node --test`, `mvn test`, `gradle check`, ...), not that they passed:
  in `npm test | tail` the failure is hidden from it, and an edit on the same line after the tests counts as tested. A line
  in the docs or the lessons afterwards asks for nothing. A pass of `verify` counts the same way, for the code as it was
  when `verify` started. The pre-push hook, `gh pr create` and `status` still ask for `verify`, so nothing leaves the
  computer without it.
- **The hook after a tool starts only where it has work** in Claude Code and Codex: after an edit that names a test file
  or in a repository with `docs/agent/proven-lessons.md`, and after a command with a word of a test run or `gh pr`. After
  the others there is no line in `.sdlc/logs/tool-use.jsonl` and no note. The guard before a tool, which refuses, starts
  before every tool as ever. A file written with `cat > FILE` gets no note about a switched-off test or a lesson, as
  before; an agent that works this way more often sees fewer notes. The commit hook refuses the switched-off test.
- **A plain word in backticks between single quotes is not read as a command**, as in
  ``git commit -m 'Say what `src/files` is'``. The shell does not run it either. This holds for one word, on a line
  whose commands only search, print, change or keep text (`grep`, `sed`, `echo`, `printf`, `git commit`, ...). With a
  shell, a pipe into another program or `eval` on the line, the guard still asks.

## The record of an agent's commit: what it proves

With `audit.commitRecord: on` ([docs/03](03-configuration.md#the-record-of-an-agents-commit)) a commit
that an agent made says what the kit saw: which agent and model, how many commands, what the guard
refused, whether `verify` passed on these files. It is a record, not a proof.

- **A person with full rights on the computer can forge all of it**: the message, the files in
  `.git` and `.sdlc` that it is made from, the transcript, the history before the push.
- **So can a program the agent is allowed to run.** The project's own tests run any code, which could
  write a passing `verify.json` or a commit message.
- **No hook, no lines.** `git commit --no-verify`, another `core.hooksPath`, `git commit-tree`, a
  commit made on a server, `git cherry-pick`, `git revert` and `git rebase` run no commit hook (the hook
  is git's, so whatever skips it skips the refusals of typed lines too: those lines then stand in the
  message as typed). The
  guard refuses the first two to an agent. A reverted commit gets no lines. A picked or rebased one,
  and one a person amends, keeps the old ones: `Audit-Tree` shows it where the files differ. So a
  commit with no lines says nothing: not that a person made it, and not that an agent did not.
- **Whether a question was answered with yes** (`allowed`) is read from the agent's transcript, which
  the agent's own programs can write. It says that the call ran, not who said yes.
- **`Audit-Checks` counts what was staged when the lines were written.** A fixup or a squash can leave
  one record on the changes of several commits: switched-off tests, waived secret checks and changed
  guardrail files of the others are then not counted, and `audit` does not count them again.
- **An agent is known by its terminal's variables.** The guard refuses a command that takes them
  away, or asks a person (`env -i`). A person who commits in an agent's terminal (Claude Code's
  `!`) gets the lines of that session. A person who commits work of an agent in their own terminal
  gets none.
- **A changed session id** (`CLAUDE_CODE_SESSION_ID`) is not refused: the counts and the model then
  read `not known`, or, where another session's id is given, show that session's.
- **`Audit-Verify` is about files, not about the run.** It does not say which tests ran or that there
  were any, and it cannot see ignored files (a `.env`, installed packages, build output), other
  programs, or the network. A test run changed by any of these reads the same.
- **A look-alike is not refused**, such as a line with a letter of another alphabet in `Audit`. A
  person may take it for the record; git's trailer reader does not.
- **`assume-unchanged` inside a submodule is not looked at**: a change to such a file can read `passed`.
- **An honest line that starts with such a name** (`Audit-Run: ...`) is refused too: reword it.
- **The lines say nothing about who reviewed or approved.** That is the host's to keep: protect the
  branch and require a review by another person.
- **What can be checked elsewhere counts more**: CI that runs the tests itself on the commit, and a
  branch that nobody can rewrite. No check of these lines runs on a server yet.

## Limits - be honest with your team

- **The guard is not a lock.** It reads the text of a command, and the shell decides afterwards
  what runs. An agent that sets out to get around it can: with a pattern the shell fills in
  (`Sdlc.jav?`), an alias or a function, a program that puts the words together (`xargs`), a small
  program piped into an interpreter, or a copy of a script under a build folder. So a command the
  table marks `deny` is refused in its plain forms and behind the usual wrappers, not in every form.
  This holds for the tool's own commands for a person too (`mandate approve`, `tests lock`,
  `setup`): an agent with a shell on your account can reach them, and can write the files they
  write. What a person approved on this machine is that person's word, and each verdict says so.
  Trust that does not rest on the agent comes from outside it: the git hooks, CI, branch protection,
  and approval by another person on the code host.
- **The hooks check text.** Running a file that is not committed needs your approval, but code the
  agent may legitimately write and run (a test, an in-scope script) can still do anything the
  developer's account can, including reading `.agent/local.env`. That is why the same rules exist
  in git hooks, CI and GitHub, why the pre-push hook and `check-pr` compare changed code with the
  tasks' paths, and why a separate bot token with narrow scopes is worth having. The hooks stop
  *mistakes and shortcuts*, which is what agents actually do.
- **A submodule's settings still run on `git status`.** The guard keeps agents from writing them,
  but settings that a person, another program or an older kit put there stay, and the kit's own
  `git status` reads them too. Look at `.git/modules/*/config` and `.git/modules/*/info/attributes`
  before you let an agent work in a repository with submodules.
- **The shell's folder is known only when the host tells.** Claude Code and Codex send it with every
  tool call. Where a terminal stays open and the host does not report its folder, a `cd` in one call
  and a relative write in the next is read from the repository root; that is why `cd` into a
  guardrail folder is refused outright and the pre-push hook and `check-pr` re-check changed code.
- **Data flow is only followed inside one command line.** A path hidden in a file, or in a variable
  exported by an earlier command in a terminal that stays open, is not seen; command output used
  as an argument asks for approval instead.
- **The check for a written password reads one line, and a miss is chosen over noise.** `"password": "Password"` is a
  label and `"token": "color-blue-500"` is a design token. So behind a quoted name, in a setter, in XML and behind `:=` a
  value counts only when it has at least 8 characters, letters and digits, and does not read as words, a version, an
  address, a date, a variable or a made-up value such as `changeme123`. `${DB_PASSWORD:-local1}` and the ARN of an AWS
  secret pass in every form when they are the whole value. A default is judged by the same rule, so
  `${DB_PASSWORD:-Kingston42}` is refused. The check does not see: a password of letters or digits only, also as a
  default (`${DB_PASSWORD:-TopSecretWord}`), or with a blank in it, one word with a number as a token
  (`"token": "Kingston42"`; as a password it is seen), a value on another line than its name,
  `setPassword(user, "...")`, `<property name="password" value="..."/>`, and these forms in test files and in texts such
  as Markdown.
- **The task-scope check needs local state.** In CI there is no `.sdlc/`, so `check-pr` there
  checks branch, commits, tests and secrets but not scopes or scenario links. Human review of
  the PR is the backstop.
- **Git hooks run on developer machines**; anyone can skip them with `--no-verify`. CI and
  branch protection cannot be skipped. The hooks, the stop hook and `analyse` read the names git
  lists with `-z`, as git holds their bytes, so a credential file, local state or a locked test
  named `Größe.key` is matched by the same rules as a plain name.
- **The rules files are read by the kit's own YAML reader.** It reads a part of YAML 1.2 and
  refuses the rest with the file and the line, so it never reads a value other than a YAML reader
  would: anchors, aliases and tags, a value in quotes or a `[list]`/`{map}` over more than one
  line, a tab in the indentation, a carriage return alone, a second document, a key twice, and
  the escapes and block forms listed in [docs/03](03-configuration.md#the-yaml-the-kit-reads).
- **The disabled-test check reads text.** The git hook and `check-pr` look for the usual ways of
  writing a skip, a to-do mark or a focus on the lines a change adds. That catches mistakes and
  plain attempts, not a switch written so that it does not read as one, and not an empty test.
  `check-pr` fails only on what a line shows for sure, read whole from the text as written and
  standing on its own: an annotation or a decorator that is the whole expression, a declaration
  with its title, an option or a condition that is a whole literal, each a statement or a
  declaration of its own (not an argument, a value or a lambda's body) and under no condition on
  its line or on the added line before. A skip from inside a test, a computed condition, a switch
  inside a larger expression or only named, or `abort(` is a warning, since a condition may hold
  it. So is an assumption that never holds (`assumeTrue(false)`, `assumeFalse(true)`), on a line
  of its own too: the lines a change adds do not show whether it runs in the test's own body (an
  exception assertion opened on the line above, `assertThrows(TestAbortedException.class, () -> {`,
  catches the abort, and the test runs). `check-pr` reads the configured patterns with the
  built-in switches taken out, so the Java default `assume(True|That)\s*\(\s*false\s*\)` does
  not fail it there; the git pre-commit hook reads them on the added line as written and refuses
  `assumeTrue(false)` with the Java defaults. `check-pr` lints the same test files as
  `sdlc check`: named or placed like test files, or under `paths.test`.
  `sdlc check` runs the tests and shows every test that ran before the change and does not run
  now; a pipeline that must be sure runs it ([docs/09](09-check.md)).
- **Approvals** prove that a listed human posted the exact line in Jira. If agents use **your**
  personal token, an agent could technically post through some other path; the hook, the tool
  and read-only MCP all refuse it, and `gates.approvers` plus a separate bot token for the tool
  close the gap.
- **Each agent tool can refuse things first.** Claude Code's own checks (for example on its
  settings file) and Codex's sandbox act before or besides the hooks; that is fine, they only
  add refusals.
- **Hooks are young in some IDEs.** Hooks for Copilot in VS Code are labelled preview in some
  versions; JetBrains support came later. Run the hook test ([docs/02 step 8](02-setup.md#step-8-the-hook-test))
  after IDE upgrades.
- **A broken guard fails closed** for tool calls. An exception, a crash, sources that do not
  compile, a missing Java or a guard that cannot be found from the shell's folder all refuse the
  call and ask for `selftest`; so does a tool call nested too deep to check, and a guard that has
  not answered after 20 s. The IDE's own **timeout** (30 s) still fails open, which is why the
  guard gives up first; it normally answers in about 0.1 s.
- **The guard reads its rules from the repository it is installed in**, never from the folder the
  agent's shell is in. A `cd` to another folder or repository changes where relative paths are
  read from, not which rules apply.
- **Tokens travel only over https** (or to this machine), and the tool does not follow a redirect
  to another address. A server that only speaks http inside your network needs
  `guard.allowPlainHttp: true`.

### Limits of the multi-component checks

- The contract check reads OpenAPI and AsyncAPI files one level deep: removed operations and
  messages, removed response codes, new required fields and parameters, removed enum values,
  changed property types, removed response properties. Not: nested schemas, `oneOf` / `allOf`,
  formats, patterns, security. Add `oasdiff` to CI for more, and keep contract tests.
- `catalog scan` is a regular-expression scan with file and line for every finding: it misses
  calls built in unusual ways, and it can be fooled by commented-out code.
- A locked test can still be passed by code that special-cases its inputs. That is what the
  hold-out scenarios are for: QE's tests the agent never sees.
- Hold-out results show ids, titles and pass/fail only, but code under test sees the inputs at
  run time: keep the hold-out environment's logs away from agents.

## Changing a rule

1. Branch `chore/PAY-n-...`. Settings: edit `.agent/sdlc.yml` ([docs/03](03-configuration.md)).
   Logic: edit the class under `.agent/src/sdlc/` and add a case to the matching test class in
   `.agent/src/sdlc/selftest/` (`JavaGuardTests`, `NodeGuardTests`, `WorkflowTests`, ...). The
   source is in layers, and a class uses only its own layer and the ones before it: `util`
   (parsers, HTTP, processes), `core` (settings, state), `guard` (the rules), `workflow` (gates,
   documents, tasks), `integrations` (Jira, Confluence), `cli` (commands, hooks). Shell rules are small
   methods that take a `ShellCommand` and return a `Decision` (or null for "not mine"), grouped by
   subject in `EnvRules`, `CdRules`, `ReadRules`, `RunRules`, `WriteRules`, `BuildRules`, `GitRules`
   and `GhRules`; `ShellRules` lists them in the order they are asked. File rules are in `FileRules`.
   Every rule gets the repository, its configuration and the shell's folder from a `Guard`, built
   once per tool call, so no rule keeps state between calls. The workflow steps (`Approvals`,
   `Docs`, `Tasks`, `Sync`) reach Jira and Confluence only through the `IssueTracker` and `Wiki`
   interfaces and write through a `Console`; `WorkflowTests` runs them against an in-memory
   tracker and wiki, so a change to a gate can be tested without a server.
2. `java .agent/Sdlc.java selftest` and `config check`.
3. PR -> CODEOWNERS review by the tech leads -> merge. Everyone gets the new rules on `git pull`
   (the compiled copy refreshes itself when the sources change).
