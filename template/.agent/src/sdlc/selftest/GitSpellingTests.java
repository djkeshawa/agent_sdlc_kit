package sdlc.selftest;

import static sdlc.selftest.Asserts.check;
import static sdlc.selftest.Asserts.expect;
import static sdlc.selftest.TestRepo.write;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import sdlc.cli.Hooks;
import sdlc.guard.Decision;

// Git takes one command in many spellings: options before the subcommand, options cut short or grouped, paths with magic. Each gets the
// answer of the plain spelling. The project is the one of the must-pass list; src/ui is outside the scope of its task.
final class GitSpellingTests {
    private static final String PATCH = "--- a/NAME\n+++ b/NAME\n@@ -1 +1 @@\n-a\n+b\n";

    private GitSpellingTests() {}

    private static final List<String> MAKES_ITS_BRANCH = List.of(
            "git switch -c feature/PAY-202-x && git add -A && git commit -m 'feat: x'", "git checkout -b feature/PAY-202-x && git commit -am 'feat: x'", "git switch -q -c feature/PAY-202-x origin/develop &&\n  git commit -m x",
            "git status && git switch --create feature/PAY-202-x && npm test && git commit -m x", "git fetch origin; git switch -c feature/PAY-202-x && git commit -m x && git push -u origin feature/PAY-202-x",
            "git switch feature/PAY-202-x && git commit -m x", "git switch -t origin/feature/PAY-202-x && git commit -m x", "git switch -t -c feature/PAY-202-x origin/develop && git commit -m x",
            "git stash && git switch -c feature/PAY-202-x && git stash pop && git add -A && git commit -m x", "git switch -c feature/PAY-202-x 2>/dev/null && git commit -m x",
            "git switch -c feature/PAY-202-x >/dev/null 2>&1 && git commit -m x", "git switch -c feature/PAY-202-x && cat .gitignore && git rev-parse HEAD && git branch --show-current && git commit -m x",
            "git switch -c feature/PAY-202-x && HUSKY=1 git commit -m x", "git switch -c feature/PAY-202-x && GIT_AUTHOR_DATE=2026-01-01 git commit -m x", "cd \"$CLAUDE_PROJECT_DIR\" && git switch -c feature/PAY-202-x && git commit -m x",
            "git switch -t remotes/origin/feature/PAY-202-x && git commit -m x", "git switch -c feature/PAY-202-x && ls . .github && echo digital && git commit -m x",
            "git switch -c feature/PAY-202-x && git fetch && git rebase origin/develop", "git switch -c feature/PAY-202-x && sh -c true && git commit -m x", "git switch -c feature/PAY-202-x 2>&1 && git -c core.quotepath=off commit -m x", "git switch -c feature/PAY-202-x && git merge develop",
            "git switch -c feature/PAY-202-x && git commit -m \"$(cat <<'EOF'\nfeat: the day clock\n\nIt splits a time; and a day | an hour.\nEOF\n)\"");

    // The switch may have failed, may not have run, was in another repository, or was not the last one
    private static final List<String> STAYS_ON_MAIN = List.of(
            "git commit -m x", "git commit -m x && git switch -c feature/x", "git switch -c feature/x; git commit -m x", "git switch -c feature/x\ngit commit -m x", "git switch -c feature/x || git commit -m x",
            "git switch -c feature/x | cat && git commit -m x", "git switch -c feature/x & git commit -m x", "true || git switch -c feature/x && git commit -m x", "git switch -c feature/x && git add -A; git commit -m x",
            "! git switch -c feature/x && git commit -m x", "git switch -c feature/x && git switch main && git commit -m x", "git switch -c feature/x && git checkout main && git commit -m x",
            "git switch -c feature/x && git switch - && git commit -m x", "git switch -c feature/x && sh -c 'git switch main' && git commit -m x", "git switch -c main && git commit -m x", "git switch -C main && git commit -m x",
            "git switch -c feature/x && git -C . commit -m x", "git -C ../other switch -c feature/x && git commit -m x", "cd ../other && git switch -c feature/x && cd - && git commit -m x", "git checkout docs && git commit -m x",
            "git switch -c \"$B\" && git commit -m x", "git switch --detach feature/x && git commit -m x", "echo git switch -c feature/x && git commit -m x", "(git switch -c feature/x) && git commit -m x",
            "git switch -t origin/main && git commit -m x", "git switch -q --track origin/develop && git revert --no-edit HEAD", "git checkout -t origin/develop && git commit -m x",
            "cd ../other && git switch -c feature/x && cd \"$OLDPWD\" && git commit -m x", "cd ../other && git switch -c feature/x && cd $CLAUDE_PROJECT_DIR && git commit -m x",
            "git switch -t remotes/origin/develop && git commit -m x", "git checkout --track refs/remotes/origin/develop && git commit -m x", "git switch -t origin/release/1 && git commit -m x",
            "cd \"$OTHER\" && git switch -c feature/x && git commit -m x && cd - && git commit -m x", "pushd \"$OTHER\" && git switch -c feature/x && popd && git commit -m x",
            "cd \"$OTHER\" && git switch -c feature/x && cd ../proj && git commit -m x", "cd ../other && git switch -c feature/x && command cd \"$OLDPWD\" && git commit -m x",
            "cd ../other && git switch -c feature/x && A=1 cd \"$OLDPWD\" && git commit -m x", "cd ../other && git switch -c feature/x && eval 'cd \"$OLDPWD\"' && git commit -m x",
            "cd ../other && git switch -c feature/x && pushd \"$OLDPWD\" && git commit -m x", "git switch -c feature/x && . docs/back.sh && git commit -m x",
            "git switch -c feature/x && /usr/bin/git switch main && git commit -m x", "git switch -c feature/x && /usr/lib/git-core/git-switch main && git commit -m x",
            "git switch -c feature/x && git bisect reset main && git commit -m x", "git switch -c feature/x && gh pr checkout 5 && git commit -m x", "git switch -c feature/x && gh issue develop 5 --checkout && git commit -m x", "git switch -c feature/x && git stash {branch,main} && git commit -m x", "git switch -c feature/x && GIT_DIR=../other/.git git commit -m x",
            "git switch -c feature/x && env -C ../other git commit -m x", "git switch -c feature/x && git rebase main main && git commit -m x", "git checkout notes && git commit -m x",
            "git switch -c feature/x && git stash branch main && git commit -m x", "git switch -c feature/x && bash -c 'git commit -m x'", "git switch -c feature/x && git -c alias.b='switch main' b && git commit -m x",
            "git switch -c feature/x && git push origin main", "git switch -c feature/x && git commit --no-verify -m x",
            "git checkout notes && git add -A && git commit -m x", "back() { git switch -q main; }; git switch -c feature/x && back && git commit -m x", "function back { git switch -q main; }; git switch -c feature/x && back && git commit -m x",
            "back() (git switch -q main); git switch -c feature/x && time back && git commit -m x");

    private static final List<String> DENIED = List.of(
            // the plain spellings
            "git rm -q AGENTS.md", "git rm src/ui/panel.ts",
            // options before the subcommand
            "git --no-pager rm -q AGENTS.md", "git -c core.quotepath=off rm -q AGENTS.md", "git --attr-source HEAD rm -q AGENTS.md", "git --shallow-file log checkout HEAD -- AGENTS.md",
            "git -C .agent rm -q sdlc.yml", "git -C .agent -C .. rm -q AGENTS.md", "git -C src -C ui rm panel.ts", "git -C src/ui checkout HEAD panel.ts",
            "git -C src/ui checkout panel.ts", "git -C src/ui restore panel.ts", "git -C src/ui mv panel.ts ../sim/panel.ts", "git -C \"$(pwd)\" rm -q AGENTS.md",
            "git -C \"$(git rev-parse --show-toplevel)\" rm -q AGENTS.md", "git -C src/ui diff --output=panel.ts",
            // paths as git reads them
            "git rm -q ':/AGENTS.md'", "git rm -q ':(top)AGENTS.md'", "git -C src/sim rm -q :/src/ui/panel.ts", "git rm -q 'src/*panel.ts'", "git rm -q ':(icase)SRC/UI/PANEL.TS'",
            "git --icase-pathspecs rm -q SRC/UI/PANEL.TS", "git rm -q 'AGENTS\\.md'", "git restore 'AGENTS\\.md'", "git rm -q '.a\\gent/new.md'", "git -C src/sim rm -q ':(top).agent/new.md'", "git checkout HEAD -- ':(glob)src/**/panel.ts'",
            "git rm -r -q .", "git rm -rq ':!src'", "git rm -rq ':(exclude)docs'", "git rm -rq src", "git rm -rq :/", "git restore src/ui", "git restore '*'",
            // files git writes
            "git diff --output=AGENTS.md", "git format-patch --output=AGENTS.md -1", "git log -1 --output AGENTS.md", "git show --output=src/ui/panel.ts HEAD", "git whatchanged -b --output=src/ui/panel.ts",
            "git log -1 {--output=AGENTS.md,}", "git diff --output=/etc/sdlc-x", "git format-patch -1 -o src/ui", "git format-patch -1 -ko src/ui",
            "git format-patch -1 --output-d=src/ui", "git -c format.outputDirectory=src/ui format-patch -1", "git archive -o AGENTS.md HEAD", "git archive --output=src/ui/x.zip HEAD",
            "git archive --o src/ui/x.zip HEAD", "git bundle create AGENTS.md HEAD", "git bugreport -o src/ui", "git diagnose --o src/ui", "git merge-file AGENTS.md a b",
            "git checkout-index -f AGENTS.md", "git maintenance register --config-file src/ui/panel.ts", "git maintenance start", "git apply x.patch > AGENTS.md", "git lfs track '*.bin'", "git lfs untrack '*.bin'",
            "git-lfs track '*.bin'", "git lfs migrate import --include='*.bin'",
            // settings that name a program
            "git -c tar.tgz.command='sh x.sh' archive --format=tgz HEAD", "git config tar.tgz.command 'sh x.sh'", "git -c gpg.ssh.defaultKeyCommand='sh x.sh' status",
            "git -c guitool.x.cmd='sh x.sh' citool", "git config man.man.path /tmp/x.sh", "git config imap.tunnel 'sh x.sh'", "git -c core.alternateRefsCommand=date status",
            "git -c credential.helper='!sh x.sh' fetch origin", "git -c credential.helper='store --file=AGENTS.md' fetch origin", "git -c credential.https://x.y.helper=/tmp/x.sh fetch origin",
            // the command git carries is refused on its own
            "git rebase -x 'echo x > AGENTS.md' HEAD~1", "git rebase -fx 'echo x > AGENTS.md' HEAD~1", "git difftool -yx 'rm -rf /' HEAD", "git grep -O'rm -rf /' x",
            "git grep --op='rm -rf /' x",
            // options cut short
            "git push --mi origin", "git push --m origin", "git push --de origin topic", "git push --branches origin");

    private static final List<String> ASKED = List.of(
            "git reset --hard", "git reset --ha", "git reset --h HEAD", "git -c core.bare=false reset --har", "git reset {--hard,}", "git reset --merge", "git reset --me",
            "git clean -fd", "git clean --force -d", "git clean --fo", "git clean -i", "git -c clean.requireForce=false clean -d", "git config clean.requireForce false",
            "git clean -fe n", "git clean -fd -en", "git clean -fd --exclude -n", "git clean -n --no-dry-run -f",
            "git branch --del topic", "git branch --forc topic HEAD~1", "git branch --mov topic t2",
            "git checkout -f", "git checkout -qf develop", "git checkout --fo", "git checkout -f < README.md", "git checkout {-f,}", "git switch -f develop",
            "git switch --discard-changes develop", "git switch --di develop", "git checkout-index -f -a", "git checkout-index -qaf", "git checkout-index -f --stdin",
            "git read-tree --reset -u HEAD", "git restore .", "git restore ./", "git restore :/", "git restore ':(top)'", "git restore :", "git restore \"$(pwd)\"", "git restore src/..",
            "git restore ':!src'", "git restore -Ws HEAD ':!src'", "git restore --sou HEAD ./", "git checkout -- :/", "git checkout HEAD ':!src'",
            "git checkout develop -- .", "git -C src restore ..", "git -C src restore .", "git rm --pathspec-from-file=list.txt", "git restore --pathspec-from-file list.txt",
            "git -C \"$WHERE\" rm -q x", "git -C \"$WHERE\" restore x", "git -C \"$WHERE\" checkout HEAD -- x", "git diff --output=\"$WHERE\"", "git -C \"$WHERE\" diff --output=x",
            "git -C . apply x.patch", "git apply --stat --apply x.patch", "git apply --exclude --check x.patch",
            "git rebase --ex 'npm test' HEAD~1", "git rebase -fx 'npm test' HEAD~1", "git difftool -yx vim HEAD", "git mergetool -yx vim", "git grep -nOvim x", "git-lfs install");

    // Ordinary git, which must not become stricter.
    private static final List<String> FREE = List.of(
            "git stash", "git stash -u", "git stash push -m x", "git stash pop", "git stash apply", "git merge develop", "git merge --abort", "git rebase develop", "git rebase --continue",
            "git cherry-pick develop", "git revert --no-edit HEAD", "git switch develop", "git switch -c feature/PAY-202-x", "git switch --force-create feature/PAY-202-x",
            "git checkout develop", "git checkout -b feature/PAY-202-x origin/develop", "git -C src/ui checkout develop", "git -C \"$WHERE\" checkout develop", "git -C \"$WHERE\" pull",
            "git reset --soft HEAD~1", "git reset --keep HEAD~1", "git reset HEAD src/ui/panel.ts", "git pull --rebase", "git clean -n", "git clean -fdn", "git clean -nd -e build",
            "git -C src log --oneline -3", "git -C src status", "git -C src diff", "git log -- AGENTS.md", "git show HEAD:AGENTS.md", "git diff > /tmp/x", "git diff --output=/tmp/x",
            "git add -A -- ':!docs'", "git restore --staged src/sim/clock.ts", "git restore --staged :/", "git restore --staged ':!src'", "git restore -S .github", "git restore src/sim/clock.ts", "git restore 'src/sim/*.ts'", "git -C src/sim restore clock.ts",
            "git checkout HEAD~1 -- src/sim/clock.ts", "git checkout -f -- src/sim/clock.ts", "git rm -q src/sim/clock.ts", "git -C src/sim rm -q clock.ts",
            "git mv src/sim/clock.ts src/sim/time.ts", "git mv docs/a.md .", "git grep -n clock", "git grep --only-matching clock", "git archive -o /tmp/x.tgz HEAD",
            "git format-patch -1 -o /tmp/p", "git bundle create /tmp/x.bundle HEAD", "git merge-file -p AGENTS.md a b", "git lfs ls-files", "git lfs pull", "git lfs track",
            "git maintenance run", "git -c credential.helper= fetch origin", "git -c credential.helper='cache --timeout=3600' fetch origin", "git -c credential.helper='!gh auth git-credential' fetch origin", "git -c tar.umask=0 archive HEAD",
            "git push --dry-run origin HEAD", "git branch --format='%(refname)'", "git branch --merged", "git apply --check x.patch", "git apply --stat x.patch",
            "git commit -m \"fix(PAY-201): {a,b} --hard\"");

    static void run() throws IOException {
        TestRepo.run(repos -> {
            Path repo = repos.temp("sdlc-git-words");
            MustPassTests.project(repo);
            write(repo, "AGENTS.md", "rules\n");
            each("refused", DENIED, repo, Decision.Kind.DENY);
            each("asked", ASKED, repo, Decision.Kind.ASK);
            each("free", FREE, repo, Decision.Kind.ALLOW);
            // guardrail files that only another commit holds
            write(repo, ".github/workflows/ci.yml", "on: push\n");
            each("refused", List.of("git restore .github", "git rm -r .github"), repo, Decision.Kind.DENY);
            TestRepo.git(repo, "add", "-f", ".github/workflows/ci.yml");
            TestRepo.git(repo, "-c", "user.name=selftest", "-c", "user.email=selftest@example.com", "-c", "commit.gpgsign=false", "commit", "-q", "--no-verify", "-m", "x");
            TestRepo.git(repo, "branch", "other");
            TestRepo.git(repo, "reset", "-q", "HEAD~1");
            java.nio.file.Files.delete(repo.resolve(".github/workflows/ci.yml"));
            java.nio.file.Files.delete(repo.resolve(".github/workflows")); // an empty folder would be refused for itself
            each("refused", List.of("git checkout other -- .github", "git restore --source other .github", "git restore -s other -- .github/workflows"), repo, Decision.Kind.DENY);
            each("free", List.of("git checkout other -- docs"), repo, Decision.Kind.ALLOW);
            // a patch behind < is read like one that is named
            write(repo, "guard.patch", PATCH.replace("NAME", "AGENTS.md"));
            write(repo, "task.patch", PATCH.replace("NAME", "src/sim/clock.ts"));
            write(repo, "docs/readme.txt", "x\n");
            each("refused", List.of("git apply < guard.patch", "git apply --3way < guard.patch", "git apply -p1 - < guard.patch", "git am < guard.patch", "git -C . apply < guard.patch"), repo, Decision.Kind.DENY);
            each("asked", List.of("git apply < gone.patch", "git rm -r --cached .", "git rm -rq --cached -- ."), repo, Decision.Kind.ASK);
            // docs holds no guardrail file here, only the settings name some that may come
            each("free", List.of("git apply < task.patch", "git apply --index < task.patch", "git am -3 < task.patch", "git restore docs", "git checkout -- docs", "git rm -r docs", "git rm -rf --cached docs",
                    "git mv docs documentation"), repo, Decision.Kind.ALLOW);
            write(repo, "docs/test-locks/PAY-200.json", "{}\n");
            each("refused", List.of("git restore docs", "git rm -r docs", "git mv docs documentation"), repo, Decision.Kind.DENY);
            // the files of another repository are not this one's
            Path other = repos.temp("sdlc-git-other");
            write(other, "AGENTS.md", "x\n");
            TestRepo.git(other, "init", "-q");
            TestRepo.git(other, "add", "AGENTS.md");
            check("git: a file of the same name in another repository is free", decide("git -C " + other + " rm -r -q '*.md'", repo).kind() == Decision.Kind.ALLOW);
            TestRepo.git(repo, "switch", "-q", "-c", "main");
            each("on main, a line that makes its branch", MAKES_ITS_BRANCH, repo, Decision.Kind.ALLOW);
            each("on main, a line that may still commit there", STAYS_ON_MAIN, repo, Decision.Kind.DENY);
            TestRepo.git(repo, "switch", "-q", "-c", "feature/PAY-202-line");
            each("on a feature branch, a line that goes to main", List.of("git switch main && git commit -m x", "git switch -q main && git merge feature/PAY-202-line", "git switch -t origin/develop && git commit -m x",
                    "git switch main && HUSKY=1 git commit -m x", "git switch main && command git commit -m x", "git switch main && A=1 git revert --no-edit HEAD",
                    "git checkout main && git commit -m x", "git checkout -q main && git add -A && git commit -m x", "git checkout develop 2>/dev/null && git merge feature/PAY-202-line", "git checkout release/1 && git commit -m x",
                    // a function called in between does not hide the switch, whatever it does
                    "check() { npm test; }; git switch main && check && git merge feature/PAY-202-line && git push", "check() { npm test; }; git switch main && check && git commit -m x", "function check { npm test; }; git checkout main && time check && git commit -m x",
                    "check() { npm test; }; git switch -c feature/PAY-203-y && check && git switch main && check && git commit -m x"), repo, Decision.Kind.DENY);
            // git checkout x takes the file where there is one, and another repository has branches of its own
            String elsewhere = other.toString().replace('\\', '/'); // a shell reads the \ of a Windows path as a quote
            write(repo, "release/notes.md", "x\n");
            each("on a feature branch, a line that stays there", List.of("git checkout release/notes.md && git commit -m x", "git checkout main -- docs/readme.txt && git commit -m x", "git checkout main && git pull && git checkout -b feature/PAY-203-y && git commit -m x",
                    "check() { npm test; }; check && git commit -m x", "check() { npm test; }; git switch main && check && git switch -c feature/PAY-203-y && git commit -m x",
                    "git checkout notes && git commit -m x", "cd " + elsewhere + " && git checkout main && git commit -m x", "mkdir -p /tmp/t && cd /tmp/t && git init -q && git checkout -q -b main && git add -A && git commit -qm x"), repo, Decision.Kind.ALLOW);
            TestRepo.git(repo, "worktree", "add", "-q", "--detach", other + "/tree");
            each("on a feature branch, a second work tree that goes to main", List.of("cd " + elsewhere + "/tree && git switch main && git commit -m x"), repo, Decision.Kind.DENY);
            TestRepo.git(repo, "switch", "-q", "main");
            for (String lost : List.of("git switch -c feature/x; git commit -m x", "git switch -c feature/x | tail -1 && git merge develop", "git switch -c feature/x && cd src && git commit -m x"))
                check("git: the refusal says how a switch counts: " + lost, decide(lost, repo).reason().contains("with && only"));
            for (String own : List.of("git commit -m x; git switch -c feature/x", "git switch -c feature/x && git switch main && git commit -m x"))
                check("git: nor where no switch is lost: " + own, !decide(own, repo).reason().contains("with && only"));
        });
    }

    private static void each(String what, List<String> commands, Path repo, Decision.Kind want) {
        for (String command : commands) expect("git, " + what + ": " + command, decide(want == Decision.Kind.ALLOW ? Asserts.inTemp(command) : command, repo), want);
    }

    private static Decision decide(String command, Path repo) {
        return Hooks.decide("Bash", Map.of("command", command), repo);
    }
}
