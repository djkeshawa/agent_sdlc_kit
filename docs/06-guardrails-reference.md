# 6. Guardrails reference and limits

**deny** = refused, the agent is told why, the refusal is logged in
`.sdlc/logs/guard-decisions.jsonl`. **ask** = the IDE asks you to approve. Layers: 1 = agent
hooks (Copilot, Claude Code, Codex: the same rules; each tool's edit and shell tools are
understood, including Codex's `apply_patch` and `bash -lc "..."`), 2 = git hooks, 3 = your CI (with the optional `check-pr` stage, [docs/05](05-ci-jenkins-sonar.md)),
4 = GitHub branch protection and CODEOWNERS. `java .agent/Sdlc.java selftest` checks the
layer-1 and layer-2 rules (532 checks, with the multi-component ones).

## Files

| Rule | 1 | 2 | 3 | 4 |
| --- | --- | --- | --- | --- |
| No reading or writing secrets (`.agent/local.env`, `.env`, `~/.m2/settings.xml`, keystores, ssh keys, ...) by tools or shell words | deny | credential files can't be committed | - | - |
| No reading secrets through globs (`cat .agent/*`, `.agent/local.en?`) or whole-folder readers (`grep -r`, `rg -uu`, `tar`, `zip`, `cp -r`, `find -exec`) over a folder that holds one; use `git grep` or name the code folder | deny | - | - | - |
| The tool itself refuses credential files as `--file` input, and `docs publish` attaches only image files inside the draft's folder | tool | - | - | - |
| No edits of guardrail and state files (`.agent/`, `.githooks/`, `.github/` agents, prompts, skills, hooks, instructions, workflows, CODEOWNERS, `AGENTS.md`, `.vscode/`, `.git/config`, `.git/hooks/`, `.sdlc/` except drafts and inbox) by tools **or shell writes** (`>`, `>|`, `>&file`, `tee`, `sed -i`, `cp`, `mv`, `install`, `rm`, `mkdir`, `Set-Content`, `git checkout --`, ...) | deny | warn | warn (check-pr) | CODEOWNERS review |
| Where a shell write lands is read as the command reads it: `cp`/`mv`/`ln`/`install` with `-t DIR`, `-tDIR` or `--target-directory=DIR`, a last word that is a folder or ends in `/`, a folder copied with `-r` or moved (each file below it, where it lands), `install -d`, and the backup a replaced file is kept as with `-b`, `--backup` (any start of it, `--b`) or `-S` (`AGENTS` with `-S .md` is `AGENTS.md`; `.~1~`; `--backup=none`/`off` keeps none; without `-S` the suffix may come from `SIMPLE_BACKUP_SUFFIX`, which cannot move the copy to another folder, so a name that a guardrail file's name in the same folder starts with is refused: `cp -b README.md A` beside `AGENTS.md`); `busybox cp` and the GNU tools named with a `g` (`gcp`, `gsed`) are the tools themselves; `mkdir` in a guardrail folder; `git rm`/`mv`/`checkout`/`restore` after git's own options (`git --no-pager rm`, `git -c k=v rm`), with their options read from git's own list (a value after `--conflict` or `-s`, short options in one word, `-Ws HEAD`, any start of a long name; an option the guard does not know needs approval), a commit before the pathspecs (`git checkout HEAD ':!src'`; without `--`, the first word is read both as a commit and as a pathspec; more than one word before `--` needs approval), pathspec magic (`:/x` and `:(top)x` from the root; an exclude, `:!x`, `:^x` or `:(exclude)x`, only narrows the other pathspecs, and excludes alone, which git takes as every other file, are refused when they change the working files, while `git restore --staged`, `git add`, `git diff`, `git log`, `git status` and `git stash` with them are free; other magic, `--icase-pathspecs`/`--glob-pathspecs` (need approval), and `--pathspec-from-file`, are refused) and patterns as git matches them (`'*sdlc.yml'` takes `.agent/sdlc.yml`); every spelling of the root (`:/`, `:`, `:(top)`, `./`, `src/..`, `"$(pwd)"`, `git -C src restore ..`) is read as `.`; a folder that holds guardrail files is refused whole when it is taken from a commit or removed (`git rm -r .`, `git checkout <ref> -- .github`), and needs approval when its uncommitted changes would be thrown away (`git restore .`) | deny / ask | - | - | - |
| The copies `sed -i` and `perl -i` keep: `sed -i.md x AGENTS` writes `AGENTS.md`, and a `*` in the suffix is the file's name (`sed -i'.agent/*'` writes into `.agent/`); each copy is checked like a write | deny | - | - | - |
| `git -C <folder>`: the command's paths are read from that folder too (and, for its redirections and everything else, from where the shell is); a folder the guard cannot read (`git -C "$X"`) is refused | deny | - | - | - |
| `find` with `-delete`, `-exec`, `-execdir`, `-ok`, `-okdir`, `-fprint`, `-fls`: the guard walks the folders as find would (`-name`, `-iname`, `-type f`/`d`, `-mindepth`, `-maxdepth`; any other test, an "or" or a "not" takes every file) and checks the action on every guardrail file and every file outside the task it could reach; more than 50,000 files is refused | deny | - | - | - |
| `xargs` with a command that writes, deletes or moves the names it reads from its input (`... \| xargs rm`, `xargs sed -i`, `xargs -I{} cp x {}`): the guard cannot see those names, so the line is refused; name the files, or use `find -delete` / `find -exec`, which the guard checks file by file | deny | - | - | - |
| A word that names or looks like a guardrail file or folder, in any case, after quotes, backslashes and what the line sets are read (`AGENTS`, `CLAUDE`, `.agent`, `.github`, `.githooks`, `.git/`, `.claude`, `.codex`, `.sdlc`, `.vscode`, `Jenkinsfile`, `docs/test-locks`, ...: the plain start of each `paths.protected` pattern; a word that names, at the root, the start of a guardrail name, `.agen`, `catal`; a pattern that could match one, `.ag*`, `A?ENTS.md`, `[.]github`; a stem counts as a word of its own, so `AgentService.java`, `ClaudeClientTest` and `s/Agents/Agent/` (a folder named `Agents`) name none, while `agents.bak` and `--name=claude` ask; a word with a blank or a shell sign is also read as the command line another program may run, quotes taken out: `'rm -f AG""ENTS.md'`), anywhere in a command, an assignment, a `for` loop's words or the text of a here-document a program may read as code (`sqlite3 x.db <<EOF`, also through a pipe: `cat <<EOF | sqlite3 x.db`), needs approval unless the command changes no file: readers (`cat`, `grep`, `ls`, `diff`, `cd`, `tr`, `cut`, `od`, `jq`, `md5sum`, `tree`, `sort`, `uniq`, `xxd`, ...; not with an option that writes or runs: `sort -o`/`-T`/`--compress-program`, `uniq`/`xxd` with a second file, `tree -o`, `less -o`, `rg --pre`), the files `sed` and `awk` only read (their program, their options and an `awk` assignment are still read: `sed -n '1,40p' AGENTS.md` and `sed -n '/AGENTS/p' README.md` are free, `sed -n 'w AGENTS.md' README.md` asks), `git log`/`show`/`diff`/`status`/`grep`/`ls-files`/`blame` without `--output`, `git config` reads, `echo`/`printf` without a redirect, the message of `git commit -m` and the text of `gh --body`/`--title`, the kit's own tool, `find` without an action, and the files `cp` copies from, and the patterns of a `find` that only lists. The rules above still refuse what they refuse. So `grep -n x AGENTS.md` and `git commit -m 'update CLAUDE notes'` are free, and `sh -c 'rm AGENTS.md'`, `python3 x.py .github/workflows/ci.yml` and `zip -r x.zip .agent` ask | ask | - | - | - |
| With a task started, a word that names code outside the task's scope (a file or folder under `paths.code` the scope does not cover; the parts of a word with blanks that hold a `/`, `sqlite3 x.db '.output src/other/X.java'`), given to a program whose reading of its words the guard does not know: it may change the file in place (`dos2unix`, `black`, `prettier --write`, `clang-format -i`, `gofmt -w`, `yq -i`, `sponge`, `sqlite3`, `fallocate`, `mkfifo`, `script`, `objcopy`). A pattern is read as the files it matches, and a name through the links on its way (`lnk/x.json`, where `lnk` links to code outside the scope). A folder holds the code below it, the root all of it (`gofmt -w .`, `black -- .`, `gofmt -w src/..`, go's `./...`), and a formatter or fixer given no file works on the folder it runs in (`ruff format`, `ruff check --fix`, `cargo fmt`, `go fmt`, `dotnet format`, `eslint --fix`, `deno fmt`). Given the root, programs that build, run or search the project and rewrite none of its sources (`docker build .`, `pip install -e .`, `pytest .`, `java -cp .`, `python`, `node`) are left to their own rules. Readers, `git`, `find`, `sed`, `awk`, `cp`, the archivers (whose files are read), `mvn`/`gradle`/`make`/`cmake`, `javac -d`, linters (`du`, `cloc`, `shellcheck`, `mypy`, ...), a formatter asked only to check or show its changes (`gofmt -l`/`-d`, `black --check`, `ruff check` without `--fix`, `prettier --check`, `clang-format` without `-i`) and go's commands that build, test or show are left to their own rules. Without a task, code edits are refused by the write rules; this rule does not read unknown programs then | ask | - | - | - |
| Git commands that write files of their own: `--output`/`--output-directory`, `format-patch -o`, `archive -o`, `git init` and `git clone` (the `.git/config` of the folder they make or run in, `-C` and `--separate-git-dir` read: the repository's own, the home folder's, or one in code outside the task), `git maintenance register`/`unregister`/`start`/`stop` (`~/.gitconfig` or `--config-file`, and `.git/config`), `bundle create FILE`, `merge-file` and `checkout-index FILE` are checked like any write; `reset --hard`/`--keep`/`--merge`, `read-tree -u`, `checkout-index -a`/`-f`/`--prefix`/`--stdin` and `update-index --cacheinfo`/`--index-info` write files the guard cannot list and need approval. A line that sets how git matches pathspecs (`GIT_ICASE_PATHSPECS`, `GIT_GLOB_PATHSPECS`, `GIT_LITERAL_PATHSPECS`, `core.ignorecase`) needs approval, and a pathspec is also read with git's backslash escapes taken out (`A\GENTS.md`). An option of git's own before the subcommand that the guard does not know needs approval, as it may take the next word (`git --shallow-file log checkout ...`) | deny / ask | - | - | - |
| Git commands that move the working tree to what another commit holds: `checkout`/`switch` to a commit or branch (`-b`/`-c` with a start point, `--detach`, `-`, a remote branch git guesses), `reset` to a commit, `merge`, `rebase`, `revert`, `cherry-pick`, `pull` (what the remote-tracking branch holds now), `stash push` (every changed file), `stash pop`/`apply`/`branch` (the files the stash holds). The files are asked of git itself (`diff-tree` between HEAD and the commit, since the merge base for `merge`/`rebase`/`pull`); a guardrail file among them, or code outside the task's scope, needs approval, as does a move git cannot answer for. A move after another git command of the same line needs approval (the earlier one may change what the names mean), except a pop of the stash the line's own `git stash` made, and a move after a `git fetch` that only updates remote-tracking branches (only `FETCH_HEAD` then needs approval). A name an earlier command of the line makes (`git branch x side && git merge x`, a tag, `update-ref`) needs approval too. The move is read past redirections (`>/dev/null`, `2>&1`) and, with a commit and more words but no `--`, also as a move (the shell may read a word as its input: `git checkout main </dev/null`). `-f`/`--force`/`--discard-changes` and `merge`/`rebase`/`cherry-pick --abort`/`--skip` throw away what the working tree changed, which is judged the same way. `switch --orphan`, `symbolic-ref HEAD`, `sparse-checkout` and `bisect` need approval. `git switch -c topic`, `git switch develop` when it holds the same files, and `git stash && git stash pop` are free | ask | - | - | - |
| Other programs that write a file they are given: `sort -o`/`-T`, `uniq IN OUT`, `xxd IN OUT`, `gzip`/`gunzip`/`bzip2`/`xz`/`zstd` (the file, the name with and without its extension; with `-r`, every file below a folder, and a folder that holds guardrail files, the root among them, is refused; unpacking with `-N`, which takes the name stored in the archive, needs approval), the files `zip -m`, `tar --remove-files` and `7z -sdel` pack and then remove (every file below a folder, `tar -C` read; names from the input or a list file, `zip -@`, `tar -T`, need approval), the folder of `python -m venv`, the files an editor opens (`vi`, `nano`, ...; `ed`, `ex` or an editor run with `-c`, `+cmd` or `-s` runs commands the guard does not read and needs approval), the pieces of `csplit`/`split` (refused next to a guardrail name; a suffix format or `--filter` needs approval), `strace -o`/`ltrace -o`, the archive of `tar`/`jar` (`-f`, `--file`, the letters of `tar cf x.tar`), `zip` (the first word that is no option, read both letter by letter and as zip reads its two-letter options, so `zip -P pw X.zip`, `zip -qP pw X.zip` and `zip -qTT cmd X.zip` are read; the name with `.zip`; the archive of `-O` and the log file of `-lf`), `ar`, `7z a` and `cpio -o -F`, the template of `mktemp` (in the `-p` folder, `tmp.XXXXXXXXXX` when none is given), the key of `ssh-keygen -f`, the folders of `javac -d`/`-s`/`-h` (a folder inside the repository that is not build output needs approval, as each package names a folder below it), the folder `tar -x`/`unzip -d` unpack into (outside the repository and the temporary folders needs approval; `tar -P`, `unzip -:`, which keep a member's absolute or `../` name, need approval wherever they unpack), and for any other program that is not a reader the value of `-o`, `-oFILE`, `--output`, `--out`, `--outfile`, `-out`, `-keyout`, `-MF` and of `--outdir`-like options (`gcc -o`, `iconv -o`, `pandoc -o`, `shuf -o`, `openssl -out`; such a name meets the same rules as a redirection: a guardrail file is refused, code outside the task is refused, the home folder needs approval), and the sources of `ln` and `cp -l`/`-s` (a link to the source, so a later write changes it; a symbolic link's text is read from the link's own folder too, and a link to a folder that holds guardrail files, the root among them, is refused). A file with more than one name (a hard link) needs approval before any write | deny / ask | - | - | - |
| Settings that change how the shell reads the rest of the line: `IFS` (where a value is split into names; `IFS= read` is free), `CDPATH` with `cd`, `HOME` with a bare `cd` (and `~` read as what `HOME` is set to), aliases (`alias`, `shopt -s expand_aliases`), `declare -n`/`typeset -n`/`local -n`, `make -f -`, `env -C`/`-S`/`-a`, `shopt -s`/`-u` (`extglob`, `nocaseglob`, ...) and a shell started with `-O`/`+O` need approval. Setting `HOME`, `XDG_CONFIG_HOME` and the other `XDG_*`, `ZDOTDIR`, `OLDPWD`, `DIRSTACK` or `GLOBIGNORE`, in any form (`HOME=x`, `export`, `read HOME`, `${HOME:=x}`), needs approval: git then reads another config (`diff.external`, `core.fsmonitor`) and a shell other startup files. A value the shell fills in unquoted is also checked split at its blanks. `busybox`, `toybox`, `setpriv` and the other wrappers are read through; `ash`, `hush`, `mksh`, `rbash`, `yash`, `fish` and the other shells count as shells | ask | - | - | - |
| Code edits only after `task start`, only inside the task's scope, by tools **or shell writes** | deny | pre-push: changed code outside the tasks' paths | - | - |
| Relative paths are read from the folder the shell is in: the hook's `cwd`, a tool call's `workdir`, and every `cd` / `pushd` / `popd` / `Set-Location` in the line (`cd src/main/java && echo x > A.java` is a code edit); `cd -` goes back to where the line's last `cd` left and `popd` to what the line's `pushd` kept, and where that is a folder from before the line (`cd -` first, `popd` with nothing kept, `pushd +1`), the line needs approval; a `cd` inside `sh -c` stays there. A `cd` that may not run or may fail (in a pipe or with `&`, inside `( )`, `$( )` or a function, in the body of an `if`, `case` or loop, after `||`, to a folder that does not exist yet, and `dirs -c` before `popd`) leaves the guard unsure of the folder: the commands after it in the same group need approval, unless they are joined to it with `&&` or it ends with `|| exit`. For secrets and guardrail files the same words are also read from the repository root and from every folder the line names, so a subshell or a function cannot hide a `cd`; a path that climbs with `../` is also read as if it came back inside | deny | - | - | - |
| `cd` into a guardrail folder (`.agent`, `.github`, `.githooks`, `.git`, `.vscode`, `.claude`, `.codex`, `.sdlc` except drafts and inbox) | deny | - | - | - |
| Symbolic links are followed: a link in a folder agents may write to (`.sdlc/*/drafts`) that leads to code, a guardrail file or a secret is treated as that file, for edits, shell writes and reads | deny | - | - | - |
| A file name with a line break or another control character (LF, CR, tab, NEL, U+2028, U+2029) is refused: agents never write, create, move or delete such a file, by tools or shell writes, whatever the task, and running such a script needs approval. The name is read as the shell and git read it: `$'a\cJb'`, `$'\x{2e}'` and the other `$'...'` escapes as bash decodes them, a backslash at a line end joins the two lines, and a name git quotes in a patch (`"b/docs/a\nb.md"`, `\163` for `s`) is decoded first. A name whose bytes are not UTF-8 (`$'\xff'`, `"\377"` in a patch, a file named so on disk) counts as one with a control character, and so does a name holding U+FFFD, the sign Java reads such bytes as; `Café.java` in UTF-8 is a plain name. A link to such a name is refused as well. `config apply` and `tests lock` refuse such a file too, and change nothing. check-pr fails only a name the change leaves behind, so a pull request may rename or delete one. A message shows the character as `?` | deny | - | check-pr: FAIL | - |
| Patches (`git apply`, `git am`, `patch`): every file the patch names is checked like an edit, as git and patch read it: the `diff --git` line, `---`/`+++` (also with a date after spaces), `***`/`---` of a context diff, `rename`/`copy` lines, names in quotes, a quoted-printable mail for `git am` (`=2E` is `.`), `-p` in every spelling (`-Np2`, `--strip=2`), `-d`/`--directory`, and for `patch` without `-p` the last part of each name. `patch FILE PATCH`, `-o`, `-r` and the backup options (`-B`, `-Y`, `-z`) write files of their own, which are checked too. `patch -b`, and `patch` by default when a hunk does not match, keep a copy (`FILE.orig`, `FILE~`); without `-z` its suffix may come from `SIMPLE_BACKUP_SUFFIX`, which may name another folder, so a file that a guardrail path starts with is refused unless `-z` gives the suffix or `--no-backup-if-mismatch` is given without `-b`. A patch the guard cannot read (missing, too big, from the input, base64 mail) needs approval; a patch file an earlier command of the same line writes, or a later command of the same loop, is refused. `--check` / `--stat` are free | deny / ask | pre-push: changed code outside the tasks' paths | - | - |
| Archives unpacked into the repository (`tar -x`, `unzip`, `7z x`, `jar x`, `cpio -i`), except into build output or the drafts folder | ask | pre-push: changed code outside the tasks' paths | - | - |
| Build, dependency and schema files (`pom.xml`, `.mvn/`, migrations, lint configs) | ask | - | - | review |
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
| `--no-verify` (and any abbreviation git accepts, e.g. `--no-veri`), `-n`, changing `core.hooksPath`, `SDLC_*`/`HUSKY=0`/`SKIP=` variables | deny | - | - | - |
| Git settings and variables that make git run a program: `core.fsmonitor`, `core.pager`, `core.editor`, `core.sshCommand`, `diff.external`, `filter.*`, `merge.*.driver`, ... (`git config` and `git -c`), `GIT_SSH_COMMAND`, `GIT_EXTERNAL_DIFF`, `GIT_EDITOR`, `LESSOPEN`, `LESSCLOSE`, `MANPAGER`, `BROWSER`, ... Harmless values (`cat`, `less`, `true`, empty) are fine. Variables that pass a program its options (`TAR_OPTIONS`, `ZIPOPT`, `MAKEFLAGS`, `LESS`, `MANOPT`, ...) need approval | deny / ask | - | - | - |
| Variables and options that load other code into the tools: `LD_PRELOAD`, `DYLD_*`, `BASH_ENV`; an agent, trust store or proxy setting in `JAVA_TOOL_OPTIONS`, `MAVEN_OPTS`, `GRADLE_OPTS`, ... (`-javaagent`, `-Djavax.net.ssl.*`); `--require` / `--import` in `NODE_OPTIONS`; Java options on the guard's own tool (`java -javaagent:... .agent/Sdlc.java`, `java -cp ... sdlc.Main`) | deny | - | - | - |
| `PATH` with a folder agents can write to first (inside the repository, a temp folder, a relative folder); `HTTPS_PROXY` / `HTTP_PROXY` / `ALL_PROXY` | ask | - | - | - |
| Git pointed somewhere else: pushing to an address instead of a remote (`git push https://...`, `--repo`, `--receive-pack`), `git remote set-url`, `--git-dir` / `--work-tree` / `--exec-path`, `git daemon` | deny | - | - | - |
| `git remote add` / `rename` / `remove`, pushing to a remote other than `origin`, `git worktree add`, and git commands that run a command of the agent's choosing (`git rebase --exec`, `git bisect run`, `git submodule foreach`, `git difftool -x`, `git grep -O`/`--open-files-in-pager`, `--upload-pack`/`--exec` of `fetch`, `pull`, `clone`, `ls-remote` and `archive`), `git submodule add`, `git lfs install` | ask | - | - | - |
| Git aliases: defining one (`git config alias.*`, `git -c alias.*`, config includes) is refused; an existing alias is expanded and checked like the command it runs; shell aliases (`!...`) are refused | deny | - | - | - |
| Shell spellings that hide a path: `{a,b}` braces, `$'..'` escapes and backslash escapes (`local.e\nv`) are expanded before checking, and so are plain assignments in the line (`n=docs/x.md; echo x > "$n"`) and the words of a `for` loop: a name set more than once, or in a function's body, and each loop word are tried in turn (loops inside loops too, up to 64 rounds); `$PWD`, `$(pwd)`, `` `pwd` `` and `$(git rev-parse --show-toplevel)` are read as the current folder and the root. Any other name the shell fills in when it runs, in a path a command writes, deletes or walks (`$(...)`, backticks, a variable the line does not set, or sets another way too (`read`, `printf -v`, `+=`, `unset`), `set --` and `"$1"`, arrays, `${X:-y}`, `~user`, a loop over `$(...)` or over the arguments), needs approval, and is refused when it is a guardrail path once what the shell fills in is empty (`$(true)AGENTS.md`, `.githooks$(true)/pre-commit`) | deny / ask | - | - | - |
| Command output used inside a command (`$(...)`, backticks) when it could be a path the agent chose: file contents, decoded text (`cat $(echo ... \| base64 -d)`). Facts (`date`, `pwd`, `git rev-parse`, `git diff --name-only`, ...) and a commit message in a quoted here-document are free | ask | - | - | - |
| Force push, deleting remote branches, pushing tags, pushing to protected branches | deny | pre-push refused | - | rulesets |
| Rewriting refs (`filter-branch`, `filter-repo`, `update-ref`, `replace`). Local `rebase` and `commit --amend` are allowed; pushing rewritten history needs a force push, which is denied | deny | - | - | force-push block |
| `git reset --hard`, `git clean -f`, `git checkout -- .`, `stash drop`, branch delete/rename | ask | - | - | - |
| `git clean -x`, git config outside the repo, identity/credential/remote changes | deny | - | - | - |
| `git config` in a form the guard does not know. Options are read as git reads them: up to `--` or the first key; after the key every word is a value. Only these options, written out in full, are known: `--local`, `--global`, `--system`, `--worktree`; `--get`, `--get-all`, `--get-regexp`, `--list`/`-l`; `--add`, `--unset`, `--unset-all`, `--replace-all`; `--file`/`-f`, `--default`, `--type`, `--value`, `--url` (each with its operand); `--show-origin`, `--show-scope`, `--name-only`, `-z`, `--fixed-value`, `--no-includes`, `--all`, `--regexp`, `--show-names`, the type options; and the subcommands `get`, `list`, `set`, `unset`. A shortened, negated or other option, two actions at once, a write with `--file` or outside the repository, and `git checkout-index --prefix`/`--temp` are refused. `GIT_COMMON_DIR`, `GIT_INDEX_FILE` and `GIT_OBJECT_DIRECTORY` are refused like `GIT_DIR` | deny | - | - | - |
| Approval lines (`SDLC-APPROVED`) in any command | deny | - | - | - |
| `gh pr merge`, `gh pr review --approve` / `-a`, releases, repo settings, secrets, `gh auth token`, `gh auth status --show-token`, `git credential ...`, raw `gh api` writes in every spelling (`-XPUT`, `--field=`, `-fk=v`, GraphQL mutations), `gh alias` changes, `gh extension install` | deny | - | - | rulesets |
| A `gh` command the guard does not know (an alias or extension) | ask | - | - | - |
| Story and task keys on the command line must be Jira keys (`PAY-123`), so the tool never writes outside `.sdlc/` | tool | - | - | - |
| `gh pr create` (or its alias `gh pr new`) before the PR gate is met | deny | - | - | - |
| `git push` of an unreviewed or unverified fix while a PR is open, or after `loops.ci.max` failed CI rounds | deny | pre-push runs verify | - | - |
| Starting another implementer or ci-fixer after `loops.review.max` rounds | deny | - | - | - |
| Network tools (`curl`, `wget`, `ssh`, `scp`, `Invoke-WebRequest`, ...) | ask | - | - | - |
| Inline interpreter code (`node -e`, `python -c`, `perl -e`, `ruby -e`, `php -r`, `deno eval`, ..., also inside a group of options: `perl -pe`, `perl -lane`, `python3 -Bc`), which could write files the guard cannot see. `sed` and `awk` programs are read the same way: a program that runs a command or reads one (`sed 'e ...'`, `s///e`, awk `system`, `getline`, `\|`, `@load`), writes a file the guard cannot name (awk `print > f`), has a `"` the guard cannot pair, comes from a file (`sed -f`, `awk -f`), uses an option the guard does not know, or cannot be read through, needs approval; the files a sed program writes (`w f`, `W f`, `s///w f`) and `gawk -i inplace` are checked like any write; an awk program is read with its strings taken out when what is left holds no `/` and no `#` (then every awk reads it alike): a `|` or `>` inside a string is text, and a `>` counts only in the statement of a `print`, outside parentheses (`awk 'NR==1 {print; next} $2 > 0'`, `awk 'BEGIN{FS="|"} {print $2}'` and `awk '{print ($1 > 3)}'` are free); otherwise it is read as plain text, with no string, regex or comment left out, as awks do not all read those alike, and a `|` or a `>` after `print` anywhere asks; a sed regex is read with its bracket expressions whole (`s/[^/]*$//`), and a `#` after a command on the same line needs approval, as sed versions differ on it; `--eval=` and `--print=` count as inline code; a program that only reads and prints (`awk '{print $1}'`, `sed -n '1,5p'`) is free | ask / deny | - | - | - |
| Files and command lines other programs run are checked like a script (one that is not committed, or changed outside the task's scope, needs approval): the makefile `make` reads (`-f`, `-sfFILE`, the one in the folder of `-C` or of the line's `cd`), `cmake -P`, `-C` and a project's `CMakeLists.txt`, `bash --rcfile`/`--init-file`, the file of `python -m cProfile`/`trace`/`pdb`/`runpy`/`coverage run`/`doctest`; the files a build tool runs as code, made or changed since the last commit outside the task's scope: `package.json`, `.npmrc` and node's test and config files for `npm`/`yarn`/`pnpm`/`bun`, a Gradle build (`*.gradle(.kts)`, `buildSrc/`, `gradle/`, `-I`) and a Maven one (`pom.xml`, `.mvn/`), `build.ninja`, a `Rakefile`, a `Gemfile` for `bundle`, the go files of `go test`/`generate`/`run`, `*.rs` and `Cargo.toml` for `cargo`, a .NET project for `dotnet`, `tox.ini`, `noxfile.py`, a `justfile`, `Taskfile.yml`, `tasks.py`, the `setup.py`/`pyproject.toml` of `pip install DIR`, and pytest's settings (`pytest.ini`, `pyproject.toml`, `setup.cfg`, `tox.ini`); the command lines of `tar --checkpoint-action=exec=`, `--to-command`, `-I`/`--use-compress-program`, `--info-script`, `--new-volume-script`, `--rsh-command`, `zip -TT`/`--unzip-command` and `man -P` are checked as command lines. Other programs that run code: `jshell` and `jrunscript`, `m4` (whose `esyscmd` runs a shell), `gdb`/`lldb` (whose `shell` does), `lua`, `tclsh`, `expect`, `Rscript`, `julia`, `groovy`, `guile`, `sbcl`, `octave`, `gnuplot`, `osascript`: code on the line (`-e`, `-ex`, `--eval`) or read from the input (no file, `-`, `/dev/stdin`, a debugger without `--batch`) needs approval, and a file of code (`jshell FILE`, `--startup`, `m4 FILE`, `gdb -x`, `lldb -s`) is checked like a script. `python -m` with a module other than the test and tool modules (`pytest`, `unittest`, `venv`, `pip`, `json.tool`, `mypy`, `black`, `ruff`, ...) needs approval (`python -m timeit` runs the text it is given) | ask | - | - | - |
| Running a file nobody reviewed (`sh x.sh`, `python3 x.py`, `node x.js`, `java X.java`, `./x.sh`, `source x.sh`): outside the repository, in `.sdlc/`, not committed, or changed outside the task scope. Committed files, in-scope changes and build output (`target/`, `dist/`, `node_modules/`) run freely | ask | - | - | - |
| Programs that run what they are given: an interpreter with no script, or `-` as its script, runs what it reads from its input (`echo ... \| python3`, `python3 <<EOF`, `sh < x.txt`, `cmake -P /dev/stdin`); `--version` and `--help` are free | ask | - | - | - |
| `cmake -E` tools are checked as the command they stand for: `rm`/`remove` as `rm`, `remove_directory` as `rm -rf`, `make_directory` as `mkdir -p`, `copy` as `cp -r`, `copy_directory` as `cp -r FOLDER/. DEST`, `rename` as `mv`, `create_symlink` as `ln -s`, `env` and `time` as the command after them. A tool the guard does not know (`chdir`, ...) asks | deny / ask | - | - | - |
| Code a program loads from the folder or the line: `python -m MODULE` when the folder holds `MODULE.py` or `MODULE/`, or the line writes it; `pytest`, `py.test` and `python -m pytest`/`unittest` with a test file (`test*.py`, `*_test.py`, `conftest.py`) that is not committed or is changed; variables that load modules (`PYTHONPATH`, `PYTHONHOME`, `PYTHONUSERBASE`, `NODE_PATH`, `PERL5LIB`, `RUBYLIB`, `GEM_HOME`, `LUA_PATH`, `CLASSPATH`, ...); `less -k`/`--lesskey-src` and `LESSKEY`, `LESSKEYIN`, `LESSKEY_CONTENT`, `LESSHISTFILE` (a lesskey file's `#env` section can set `LESSOPEN`) | ask | - | - | - |
| A tool's own settings, kept in the home folder, changed by the tool: `npm config set`/`npm set`, `pnpm`/`yarn config set`, `pip config set`/`unset`/`edit` (also `python -m pip config`), `gh config set`, `gcloud`/`az config set`, `go env -w`, `conda config --add`/`--set`, `cargo`/`poetry`/`pdm`/`uv` `config set`: a setting can make the tool run a command later (npm's `script-shell`, gh's `editor`) or fetch packages from elsewhere (`index-url`). Reading them (`config get`, `config list`) is free | ask | - | - | - |
| `TMPDIR`, `TMP` or `TEMP` set on the line to a folder inside the repository that is not build output, or outside it that is not a folder for temporary files (`TMPDIR=src/other mktemp`, `TMPDIR=~ mktemp`): the temporary files programs make land there. A value the shell fills in (`TMPDIR=$(mktemp -d)`) is not read | ask | - | - | - |
| A program the guard does not know, with a program it checks among its words (`prlimit --nofile=1 git checkout main`, `unshare`, `runuser -u x --`, `fakeroot`, `faketime`, `valgrind`, ...): the words from that program on are checked as a command. `.agent/Sdlc.java` and `.agent/bin/sdlc` are the kit only at the repository's own `.agent/`; a copy elsewhere is a script like any other | as the command | - | - | - |
| Writes outside the repository and the folders for temporary files, where programs keep settings that make them run commands (`~/.gitconfig`, `~/.config/...`, `~/.bashrc`, `~/.lesskey`). `~` is read as `$HOME`, as bash reads it, and the home folder counts as outside even where it lies in a temporary folder. `/dev/null`, `/dev/stdout`, `/dev/fd/*` are free | ask | - | - | - |
| A part of a variable's value (`${x:1}`, `${x#a}`, `${x%a}`, `${x/a/b}`, `${x^^}`) in a command other than `echo`, `printf`, `test` and `[ ]` without a redirection | ask | - | - | - |
| Packages downloaded and run on the spot: `npx <pkg>` when it is not in `node_modules/.bin`, `npx --yes`, `npm exec`, `pnpm dlx`, `yarn dlx`, `bun x` | ask | - | - | - |
| Downloaded code piped into an interpreter (`curl ... \| sh`, `iwr ... \| iex`) | deny | - | - | - |
| Machine changes (`sudo`, `su`, `chown`, `mkfs`, `dd`, `setx`, `reg`, `shutdown`) | deny | - | - | - |
| Printing the environment (`env`, `printenv`, `set`, `Get-ChildItem env:`, `ps e`, `/proc/<pid>/environ`), `$...TOKEN` variables | deny | - | - | - |
| Recursive deletes outside build output; deleting outside the project or `.git` | ask / deny | - | - | - |
| Encoded PowerShell (`-EncodedCommand`) | deny | - | - | - |
| Running the hooks, `setup`, `upgrade` or `config apply` by hand; `tests lock` (QE's approval); `mandate approve` (a person's decision); `eval` (its report shows the ground truth) | deny | - | - | - |
| The same commands of the tool written out behind a program that runs another (`timeout`, `nice`, `stdbuf`, `script`, `expect`, `socat`, `find -exec`, ...) | deny | - | - | - |
| A shell or pseudo terminal that reads its commands from what is typed or piped in (`... \| sh`, `script` with no command), and an `expect` script | ask | - | - | - |
| Docker, kubectl, helm, terraform; `pip install` | ask | - | - | - |

Shell commands are split and checked part by part, through `bash -c`, `sh -c`, `cmd /c`,
`powershell -Command`, `eval`, `xargs`, `env`, `timeout`, `nice`, `stdbuf`, `script -c`, `expect -c`,
`socat EXEC:`, `watch`, `flock`, `tmux`, `prlimit`, `unshare`, `runuser`, `nsenter`, `fakeroot`, `proot`, `systemd-run`, `chpst`, ..., `$( )` and backticks. A program of that kind takes options of its
own, so each word the command behind it can start at is checked. A line with backslashes is read
both ways, as sh/bash (`\n` is `n`) and as cmd/PowerShell (a path separator), and the stricter answer wins.
Every line is also read as bash reads it: a `#` comment ends at the line's end (a quote in it hides
nothing), the text of a here-document (`<<EOF`, `<<-EOF`, `<<'EOF'`, several on one line) is skipped
up to its end word and only its `$(...)` runs, `$(...)` inside `"..."` reads its quotes on its own,
and a command after `if`, `then`, `else`, `do`, `while`, `until`, `{` or `!` is checked as a command.
A loop's commands are read twice, as the loop runs them again. Where shells differ (a here-document
whose `$(...)` ends on the end word's line, a `case` inside `$(...)`, a here-document without an end
word) the line is refused with a plain reason. Both readings are checked, so this one only adds refusals.

## External systems (MCP)

Agents **read** Jira, Confluence, GitHub and SonarQube through MCP. Any MCP tool whose name says
create, update, delete, transition, comment, merge, push, approve, publish, run, dispatch, ... is denied
(the action is the name's first verb, so `get_pull_request` is a read and `get_or_create_branch` a write);
an MCP tool with no verb the guard knows needs your approval;
writes go through the tool, which can only: comment (never an approval line), move issues to
In Progress / In Review (Done only with `jira.agentMayClose`), create sub-tasks from the approved
LLD, add a remote link, and publish the test design and the team's LLD. Every write is logged
in `.sdlc/logs/atlassian.jsonl`. The generated `.vscode/mcp.json` also starts the Data Center,
GitHub Enterprise and SonarQube servers in read-only mode.

## Workflow gates

| Gate | Enforced by |
| --- | --- |
| Test design approved before the LLD | designer agent; `docs pull` shows the approval status |
| LLD approved before tasks and code | `tasks create` and `task start` (also re-checks that the page did not change since) |
| Four eyes: the person who saved the page version cannot approve it (`gates.allowSelfApproval`) | `approval check`, `tasks create`, `task start` |
| Task scopes are narrow: at least `guard.minScopeDepth` folders before the first wildcard (Java 4, Node 2), nothing outside the repository | `tasks create` |
| Task dependencies (`dependsOn`) approved first | `task start` |
| Verified build before finishing | Stop hook (up to `guard.maxStopBlocks` times), pre-push hook |
| Review rounds: report for HEAD, no uncommitted changes, no contradictory or copied report, min..max | `review record`, PR gate |
| QA passed at HEAD when the test design has integration / contract / e2e scenarios | PR gate |
| Every scenario linked to a real test | `trace`, PR gate |
| PR only when all of the above hold | PreToolUse on `gh pr create` |
| Every fix reviewed and verified before it is pushed to an open PR; max failed CI rounds | PreToolUse on `git push` |
| Solution design approved before component stories; publish refused while components are disputed, requirements uncovered, removals not marked breaking, or names unknown to the catalog | `docs publish ... solution`, `stories create` |
| The LLD's lane is at least what the facts imply; a cross-component LLD names the current slice hash of an approved solution that includes this component | `tasks create` (lanes.enabled) |
| Contract files change only as the story's lane allows: nothing in patch, additions in component, exactly the slice's operations in cross-component; breaking changes only when the solution says `compatibility: breaking` | `check-pr` and the PR gate (from the committed `docs/agent/contracts/<STORY>.json`) |
| Acceptance tests locked by QE before code (`tests.lockAcceptance`) | `task start`; `verify` refuses while a locked test is changed |
| Agents cannot lock tests or run the scoping eval | PreToolUse on `sdlc tests lock` / `sdlc eval` |

## Limits - be honest with your team

- **The guard is not a lock.** It reads the text of a command, and the shell decides afterwards
  what runs. An agent that sets out to get around it can: with a pattern the shell fills in
  (`Sdlc.jav?`), an alias or a function, a program that puts the words together (`xargs` with a
  command that only reads, `parallel`), a small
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
- **The shell's folder is known only when the host tells.** Claude Code and Codex send it with every
  tool call. Where a terminal stays open and the host does not report its folder, a `cd` in one call
  and a relative write in the next is read from the repository root; that is why `cd` into a
  guardrail folder is refused outright and the pre-push hook and `check-pr` re-check changed code.
- **Data flow is only followed inside one command line.** A path hidden in a file, or in a variable
  exported by an earlier command in a terminal that stays open, is not seen; command output used
  as an argument asks for approval instead.
- **The task-scope check needs local state.** In CI there is no `.sdlc/`, so `check-pr` there
  checks branch, commits, tests and secrets but not scopes or scenario links. Human review of
  the PR is the backstop.
- **Git hooks run on developer machines**; anyone can skip them with `--no-verify`. CI and
  branch protection cannot be skipped.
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
