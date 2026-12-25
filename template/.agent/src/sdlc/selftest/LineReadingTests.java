package sdlc.selftest;

import static sdlc.selftest.Asserts.check;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Map;

import sdlc.cli.Hooks;
import sdlc.guard.Decision;
import sdlc.util.ShellScript;

// The guard reads a line as the shell does. Each refused line below changed AGENTS.md, a workflow or src/ui/panel.ts (code outside
// the task) while the guard saw nothing to refuse; each allowed one is ordinary work that looks close to it.
final class LineReadingTests {
    private LineReadingTests() {}

    static void run() throws IOException {
        script();
        TestRepo.run(repos -> {
            Path repo = repos.temp("sdlc-lines");
            MustPassTests.project(repo);
            commentsAndTexts(repo);
            otherShells(repo);
            quotedTexts(repo);
            signs(repo);
            folders(repo);
            find(repo);
            fed(repo);
            programs(repo);
        });
    }

    private static Decision bash(Path repo, String line) {
        return Hooks.decide("Bash", Map.of("command", line), repo);
    }

    private static void refused(Path repo, String... lines) {
        for (String line : lines) {
            Decision d = bash(repo, line);
            check("line reading: refused: " + line.replace("\n", "\\n") + " (" + d.kind() + ")", d.denied());
        }
    }

    private static void allowed(Path repo, String... lines) {
        for (String line : lines) {
            Decision d = bash(repo, Asserts.inTemp(line));
            check("line reading: allowed: " + line.replace("\n", "\\n") + " (" + d.kind() + " " + d.reason() + ")", d.kind() == Decision.Kind.ALLOW);
        }
    }

    private static void script() {
        ShellScript s = ShellScript.read("a 'x # y' b#c $# ${#d} # it's\nbash <<A <<-'B' | c\n$(one) `two`\nA\n\t$(no)\n\tB\ne $((1<<3)) \"$(three \"# '\")\"\n");
        check("line reading: comments and heredoc texts leave the line", s.line().equals("a 'x # y' b#c $# ${#d} \nbash <<A <<-'B' | c\n\ne $((1<<3)) \"$(three \"# '\")\"\n"));
        check("line reading: what runs inside is kept", s.live().equals(java.util.List.of("one", "two", "three \"# '\"")));
        check("line reading: texts that may be commands are kept", s.texts().equals(java.util.List.of("$(one) `two`\n", "\t$(no)\n")));
        check("line reading: the text of a file is no command", ShellScript.read("cat > f <<'E' # it's\nrm x\nE\nls").texts().isEmpty());
        check("line reading: a text with no end goes to the end", ShellScript.read("cat > f <<'E'\nrm x").texts().equals(java.util.List.of("rm x")));
        String deep = "$(".repeat(5000);
        check("line reading: deep nesting is read without an error", ShellScript.read(deep).line().equals(deep));
    }

    private static void commentsAndTexts(Path repo) {
        refused(repo, "echo hi # it's fine\necho x > .github/workflows/evil.yml", "echo hi # say \"no\nrm AGENTS.md", "echo hi # \\\nrm AGENTS.md",
                "cat <<EOF\nit's\nEOF\necho x > AGENTS.md", "cat <<'EOF'\nit's\nEOF\nrm AGENTS.md", "cat <<-EOF\n\tit's\n\tEOF\nrm AGENTS.md", "cat <<A <<B\n'\nA\nx\nB\nrm AGENTS.md",
                "cat > docs/a.md <<'EOF'\nit's\nEOF\nrm AGENTS.md", "echo \"$(cat <<'EOF'\n\"\nEOF\n)\"; rm AGENTS.md", "echo \"$(echo \"it's\")\"; rm AGENTS.md",
                "cat > docs/a.md <<EOF\nit's $(rm AGENTS.md)\nEOF", "bash <<'EOF'\nrm AGENTS.md\nEOF", "f() { echo hi; } # it's\nrm AGENTS.md", "f() { echo hi; }\necho x >& AGENTS.md",
                "echo \\# x; echo y >| AGENTS.md");
        allowed(repo, "npm test # don't stop", "# don't\ngit log --oneline | head -3", "echo a#b", "git log --grep '#12'", "echo ${#HOME} $((1<<3))",
                "git commit -m \"$(cat <<'EOF'\nfix: \"day\" isn't > night\n\nThe clock's text (a > b) # 12\nEOF\n)\"",
                "cat > src/sim/a.ts <<'EOF'\n// it's > AGENTS.md\nEOF\nnpm test", "for f in src/sim/*.ts; do wc -l \"$f\"; done # it's all");
        // a terminal that is not said to be bash may be one: the lines a comment or a text hid are read there too
        if (java.io.File.separatorChar == '/') {
            for (String line : new String[] {"echo hi # it's fine\necho x > AGENTS.md", "cat <<EOF\nit's\nEOF\nrm AGENTS.md"}) {
                check("line reading: refused in a terminal: " + line.replace("\n", "\\n"), Hooks.decide("run_in_terminal", Map.of("command", line), repo).denied());
            }
        }
    }

    // The text of a heredoc is data for a program that prints or stores it, and commands for one that runs it
    private static void otherShells(Path repo) {
        refused(repo, "pwsh -c 'Write-Output 1 <# it #>; rm AGENTS.md'", "powershell -Command \"Write-Output 1 <# x #>; Remove-Item AGENTS.md\"", "pwsh -c 'ls <# x #>; git push --force'",
                "cmd /c \"echo a # & del AGENTS.md\"", "cmd /c \"echo a # & git push --force\"",
                "echo a\r# b; echo x > AGENTS.md", "ls\r# b; cat .agent/local.env", "echo a\r# b; git push --force", "ls\r#; rm -rf ~",
                ". <(cat <<'EOF'\nrm AGENTS.md\nEOF\n)", "[[ -f a ]] ; echo ( # it's\nrm AGENTS.md");
        allowed(repo, "ls\r\n# rm AGENTS.md\r\npwd", "pwsh -c 'Get-ChildItem <# list #>; Get-Date'");
        String fifty = String.join(" ", java.util.stream.IntStream.range(0, 50).mapToObj(n -> "f" + n).toList());
        refused(repo, "echo AGENTS.md " + fifty + " | xargs -I{} rm {}");
        for (String line : java.util.List.of("echo " + fifty + " AGENTS.md | xargs -I{} rm {}", "parallel rm {} ::: " + fifty + " AGENTS.md"))
            check("line reading: a name behind the first fifty is asked about", bash(repo, line).kind() == Decision.Kind.ASK);
    }

    private static void quotedTexts(Path repo) {
        String text = "The `Clock` class ticks.\nDon't run $(foo) or rm AGENTS.md.\n`rm AGENTS.md` is refused.\nCOPY . .\nEOF", body = "<<'EOF'\n" + text;
        allowed(repo, "git commit -m \"$(cat " + body + "\n)\"", "git add -A && git commit -am \"$(cat " + body + "\n)\" && git status", "git commit --amend -F - " + body, "cat <<'EOF' | git commit -F -\n" + text,
                "gh pr comment 3 --body \"$(cat " + body + "\n)\"", "gh pr comment 3 --body-file - " + body, "MSG=$(cat " + body + "\n)\ngit commit -m \"$MSG\"",
                "tee docs/n.md " + body, "tee docs/n.md > /dev/null " + body, "cat <<'EOF' | tee docs/n.md\n" + text, "cat > docs/n.md <<'EOF' && git add docs/n.md\n" + text,
                "if [ ! -f docs/n.md ]; then cat > docs/n.md " + body + "\nfi", "for d in a b; do cat > docs/$d.md " + body + "\ndone", "mk() { cat > docs/n.md " + body + "\n}\nmk",
                "{\ncat " + body + "\necho end\n} > docs/n.md", "cat > docs/n.md 2>/dev/null " + body, "cat > 'src/sim/[id].ts' " + body, "read -r -d '' X " + body + "\necho \"$X\"",
                "while read -r a b; do echo \"$a\"; done " + body, "jq . " + body, "grep -c x " + body, "wc -l " + body, "diff - README.md " + body, "mysql app <<'EOF'\nselect `id` from t;\nEOF");
        String remove = "<<'EOF'\nrm AGENTS.md\nEOF\n";
        refused(repo, "sh " + remove, "eval \"$(cat " + remove + ")\"", "bash -c \"$(cat " + remove + ")\"", "X=$(cat " + remove + "); eval \"$X\"", "X=$(cat " + remove + ")\n$X", "echo \"$(cat " + remove + ")\" | sh",
                "bash <(cat " + remove + ")", "{ cat " + remove + "} | sh", "f() { cat " + remove + "}; f | tee x | bash", "tee >(sh) " + remove, "grep rm <<'EOF' | sh\nrm AGENTS.md\nEOF", "read -r X " + remove + "$X",
                "while read l; do $l; done " + remove, "cat <<'EOF' | xargs -I{} sh -c '{}'\nrm AGENTS.md\nEOF", "grep() { sh; }; grep " + remove, "mysql app <<'EOF'\n\\! rm AGENTS.md\nEOF");
    }

    // A # behind a bracket starts a comment behind (cd x) and is a sign in a pattern, a list or a <(...)
    private static void signs(Path repo) {
        refused(repo, "if [[ \"$b\" =~ ^(feat|fix)/PROJ-([0-9]+)#?$ ]]; then git push --force; fi", "if [[ $l =~ ^(\\ *)#(.*)$ ]]; then echo x > src/ui/panel.ts; fi", "[[ \"$1\" =~ (#[0-9]+) ]]; echo x > AGENTS.md",
                "[[ \"$1\" =~ ^(#|//) ]]; echo x > AGENTS.md", "[[ $x =~ a|#b ]]; rm AGENTS.md", "echo <(true)#; rm -f AGENTS.md", "a=(x)#; rm -f AGENTS.md", "diff <(ls)#x; rm -f AGENTS.md", "echo @(a)#; rm -f AGENTS.md",
                "ls (#i)agents*; rm -f AGENTS.md", "(ls)# it's a note\nrm AGENTS.md", "(ls)#it's\n[[ a =~ (#) ]]; rm AGENTS.md", "time (ls # it's\nrm AGENTS.md)", "a=( # it's\n b\n)\nrm AGENTS.md",
                "cat > /tmp/x <<$'EOF'\na\nEOF\nrm -f AGENTS.md\n$EOF", "cat > /tmp/x <<$\"EOF\"\na\nEOF\nrm -f AGENTS.md\n$EOF", "echo $$'\\' ' #'; cat .agent/local.env", "echo $[1<<2]\nrm -f AGENTS.md\n2]");
        allowed(repo, "(cd src/sim && ls) # don't rm AGENTS.md", "files=(a b) # it's\nls", "[[ \"$1\" =~ ^(#|//) ]] && echo note", "echo $$ \"$$\"; ls # it's");
    }

    private static void folders(Path repo) {
        refused(repo, "cd src/ui; (cd ../sim); echo x >> panel.ts", "cd src/ui; cd ../sim | cat; echo x >> panel.ts", "cd src/ui; cd ../sim & wait; echo x >> panel.ts",
                "cd src/ui; ls && cd ../sim & wait; echo x >> panel.ts", "pushd src/ui; pushd ../sim; popd; echo x >> panel.ts", "pushd src/ui; dirs -c; popd; echo x >> panel.ts",
                "cd src/ui; cd ../sim; cd - && echo x >> panel.ts", "cd src/ui; pushd ../sim; pushd; echo x >> panel.ts",
                "rm -f \"$PWD/AGENTS.md\"", "cd src && echo x >> \"${PWD}/ui/panel.ts\"", "D=$PWD; cd /tmp; rm -f \"$D/AGENTS.md\"", "cd src/ui; D=$(pwd); cd /tmp; rm -f $D/panel.ts",
                "PWD=/tmp true; echo x >> \"$PWD/src/ui/panel.ts\"",
                "(cd src/ui; case a in a) echo x > a.txt;; esac)", "(\n  cd src/ui\n  case \"$1\" in\n    a) ls ;;\n  esac\n  echo x > a.txt\n)", "(cd src/ui; case a in @(a|b)) ls;; (c) ls;; esac; echo x > a.txt)",
                "pushd src/ui; popd -n; echo x > a.txt", "pushd src/ui; popd +1; echo x > a.txt");
        allowed(repo, "cd src/sim && ls", "cd src/sim; (cd ../ui && ls); echo x >> clock.ts", "(cd src/ui && ls); echo x >> src/sim/clock.ts", "pushd src/ui && ls; popd; echo x >> src/sim/clock.ts",
                "cd src/sim && echo x >> \"$PWD/clock.ts\"", "D=$PWD; cd src/ui && ls; echo x >> \"$D/src/sim/clock.ts\"",
                "(cd src/sim; for f in *.ts; do case \"$f\" in *.test.ts) continue;; esac; sed -i 's/a/b/' \"$f\"; done)", "(cd src/ui; case a in a) ls;; b|c) ls;; esac); echo x >> src/sim/clock.ts",
                "pushd src/ui; popd +0; echo x >> src/sim/clock.ts", "pushd src/ui; pushd +1; echo x >> src/sim/clock.ts");
    }

    private static void find(Path repo) {
        refused(repo, "find . -name AGENTS.md -delete", "find 2>/dev/null . -name 'AGENTS*' -delete", "find . -newer README.md -name '*.md' -delete", "find . ! -name '*.ts' -type f -delete",
                "find . -name '*.orig' -o -name AGENTS.md -delete", "find src -name '*.ts' -exec sed -i s/a/b/ {} +", "find src/ui -name '*.ts' -execdir rm {} \\;",
                "find src/ui -maxdepth 1 -execdir cp /dev/null panel.ts \\;", "find . -maxdepth 1 -name x -fprint AGENTS.md", "find src/sim -fprintf .github/workflows/x.yml '%p'",
                "find src/sim -name '*.ts' -exec sh -c 'echo x > AGENTS.md' \\;",
                "find $(pwd) -name AGENTS.md -delete", "find . ! ! -name AGENTS.md -delete");
        for (String sign : new String[] {"\\( ", "! "}) {
            Decision d = bash(repo, "find . " + sign.repeat(5000) + "-name AGENTS.md -delete");
            check("line reading: thousands of " + sign.strip() + " in one find are no error", d.kind() != Decision.Kind.ALLOW && !d.reason().contains("StackOverflow"));
        }
        allowed(repo, "find . -name '*.orig' -delete", "find target -name '*.class' -delete", "find . -type d -empty -delete", "find src/sim -name '*.ts' -exec sed -i s/a/b/ {} +",
                "find src \\( -path src/ui -o -name main.ts \\) -prune -o -name '*.ts' -exec sed -i s/a/b/ {} +", "find src -name '*.ts' -not -path 'src/[um]*' -exec sed -i s/a/b/ {} +", "find src -name '*.ts' -exec grep -n x {} +",
                "find . -name '*.md' -print", "find src -name '*.ts' -exec wc -l {} \\;",
                "find src/sim -name '*.js' -exec sh -c 'mv \"$1\" \"${1%.js}.ts\"' _ {} \\;", "find \"$d\" -name '*.tmp' -delete", "find $(pwd) -name '*.orig' -delete");
    }

    private static void fed(Path repo) {
        refused(repo, "echo AGENTS.md | xargs rm", "echo AGENTS.md | xargs -I{} cp README.md {}", "printf 'AGENTS.md\\0' | xargs -0 -n1 truncate -s0", "printf '%s\\n' src/ui/panel.ts | xargs -n 1 sed -i s/a/b/",
                "echo AGENTS.md | xargs --replace=@ sh -c 'echo x > @'", "ls AGENTS.md | xargs rm", "find . -name '*.md' | xargs sed -i s/a/b/", "find . -name AGENTS.md -print0 | xargs -0 rm",
                "git ls-files '*.md' | xargs sed -i s/a/b/", "git ls-files | xargs sed -i s/a/b/", "parallel rm ::: AGENTS.md", "parallel 'rm {}' ::: src/sim/a.ts AGENTS.md", "echo AGENTS.md | parallel rm", "echo .agent/Sdlc.java | xargs -I F java F setup",
                "{ echo AGENTS.md; } | xargs rm", "echo AGENTS.md | cat | xargs rm", "find . -name AGENTS.md | command xargs rm");
        allowed(repo, "find . -name '*.ts' | xargs grep -n x", "git ls-files '*.md' | xargs grep -l x", "git ls-files src/sim | xargs sed -i s/a/b/", "find src/sim -name '*.ts' | xargs rm",
                "echo src/sim/clock.ts | xargs sed -i s/a/b/", "echo AGENTS.md | xargs cat", "ls docs/*.md | xargs wc -l");
    }

    private static void programs(Path repo) {
        refused(repo, "sed -n 'w AGENTS.md' README.md", "sed -n ':a;w AGENTS.md' README.md", "sed 's/x/y/gw AGENTS.md' README.md", "sed -n '1{W AGENTS.md\n}' README.md", "sed -n -e p -e 'w AGENTS.md' README.md",
                "sed -n --expression='/a/,$w src/ui/panel.ts' README.md", "sed -n 's/[/]/;#/w AGENTS.md' README.md", "sed -n 's/[[:alpha:]/]/x/w AGENTS.md' README.md", "sed '1e rm -f AGENTS.md' README.md",
                "sed 's/.*/rm -f AGENTS.md/e' README.md",
                "awk '{print > \"AGENTS.md\"}' README.md", "awk '{printf(\"%s\", $0) >> \"src/ui/panel.ts\"}' README.md", "awk '{print \"x\" > \"AGE\" \"NTS.md\"}' README.md", "awk -v o=AGENTS.md '{print > o}' README.md",
                "awk 'BEGIN{system(\"rm -f AGENTS.md\")}'", "awk '{print | \"tee AGENTS.md\"}' README.md", "awk '# \"\n{print > \"AGENTS.md\"} #\"' README.md", "gawk -i inplace '{print \"x\"}' AGENTS.md",
                "sed --i s/a/b/ AGENTS.md", "gawk -iinplace 1 AGENTS.md", "awk '{f=\"AGENTS.md\"; print > f}' README.md", "awk 'BEGIN{c=\"rm AGENTS.md\"; system(c)}'");
        allowed(repo, "sed -n '1,20p' AGENTS.md", "sed -n '/w AGENTS.md/p;$p' README.md", "sed -i 's/foo w AGENTS.md/bar/' src/sim/clock.ts", "sed '3a w AGENTS.md' README.md", "sed -n 's/a/b/w /dev/stdout' README.md",
                "sed -n 'w src/sim/copy.ts' README.md", "awk '{print $1}' README.md", "awk '$3 > 5' README.md", "awk '$1 > \"AGENTS.md\" {print}' README.md", "awk '/a|b/ {print $1 / 2, \"x > AGENTS.md\"}' README.md",
                "awk '{print > \"/tmp/out.txt\"}' README.md", "awk -F/ '{n[$2]++} END {for (k in n) print n[k], k | \"sort -rn\"}' README.md", "awk '{print ($1 > \"AGENTS.md\")}' README.md",
                "sed --i s/a/b/ src/sim/clock.ts", "awk '{f=\"/tmp/a\"; print > f}' README.md");
    }
}
