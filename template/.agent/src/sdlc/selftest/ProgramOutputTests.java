package sdlc.selftest;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static sdlc.selftest.Asserts.check;

import sdlc.cli.Hooks;
import sdlc.guard.Decision;
import sdlc.guard.FileRules;

// A program that writes the file it is given is judged like > on that file: refused for a guardrail file and for code outside the
// task's scope, allowed for the scope, build output, documents and the temp folder. A command behind uv run is judged like the bare one.
final class ProgramOutputTests {
    private static final String PATCH = "--- a/NAME\n+++ b/NAME\n@@ -1 +1 @@\n-a\n+b\n";

    private ProgramOutputTests() {}

    static void run() throws IOException {
        TestRepo.run(repos -> {
            Path repo = repos.temp("sdlc-selftest-output");
            MustPassTests.project(repo);
            for (String f : List.of("AGENTS", "docs/AGENTS", "docs/test-locks/PAY-200.json", "gh/workflows/ci.yml", ".github/workflows/ci.yml", "src/ui/other.ts", "app/main.ts", "eslint.config.js", "docs/plain.md", "src/sim/clock.ts", "drafts/x.md"))
                TestRepo.write(repo, f, "a\n");
            TestRepo.write(repo, "guard.patch", PATCH.replace("NAME", "AGENTS.md"));
            TestRepo.write(repo, "code.patch", PATCH.replace("NAME", "src/ui/panel.ts"));
            TestRepo.write(repo, "scope.patch", PATCH.replace("NAME", "src/sim/clock.ts"));
            TestRepo.write(repo, "deep.patch", PATCH.replace("NAME", "x/AGENTS.md"));
            TestRepo.write(repo, "agents.patch", PATCH.replace("NAME", "AGENTS"));
            TestRepo.write(repo, "context.patch", "*** AGENTS.md\n--- AGENTS.md\n***************\n*** 1 ****\n! a\n--- 1 ----\n! b\n");
            refused(repo, "an archive", """
                    tar czf AGENTS.md src
                    tar -cf AGENTS.md src
                    tar -c -f AGENTS.md src
                    tar --create --file=AGENTS.md src
                    tar --cre --fil AGENTS.md src
                    tar cbf 20 AGENTS.md src
                    tar -rf AGENTS.md src
                    tar --delete -f AGENTS.md src
                    tar -cf /tmp/x.tar --remove-files AGENTS.md
                    tar -cf /tmp/x.tar --remove-f docs
                    tar -cf /tmp/x.tar -C docs --remove-files test-locks
                    zip AGENTS.md README.md
                    zip -q -O AGENTS.md x.zip README.md
                    zip -lf AGENTS.md /tmp/x.zip README.md
                    zip -qm /tmp/x.zip AGENTS.md
                    zip -rm /tmp/x.zip docs
                    7z a AGENTS.md src
                    7z a -sdel /tmp/x.7z AGENTS.md
                    jar cf AGENTS.md src
                    jar cmf README.md AGENTS.md src
                    jar --create --file AGENTS.md src
                    ar rcs AGENTS.md README.md
                    ls | cpio -o -F AGENTS.md
                    ls | cpio -o --file=AGENTS.md
                    python3 -m json.tool package.json AGENTS.md
                    """);
            refused(repo, "a filter's output", """
                    sort -o AGENTS.md README.md
                    sort README.md -uo AGENTS.md
                    sort --outp=AGENTS.md README.md
                    sort README.md -o src/ui/panel.ts
                    uniq README.md AGENTS.md
                    uniq -f 1 README.md AGENTS.md
                    shuf -o AGENTS.md README.md
                    split -l1 README.md .githooks/part
                    csplit -s -f .githooks/part README.md 1
                    iconv -f utf8 -t latin1 -o AGENTS.md README.md
                    openssl enc -base64 -in README.md -out AGENTS.md
                    pandoc README.md -o AGENTS.md
                    objcopy a.o AGENTS.md
                    xxd README.md AGENTS.md
                    tree -o AGENTS.md
                    cat README.md | sponge AGENTS.md
                    link README.md .githooks/x
                    fallocate -l 10 AGENTS.md
                    mkfifo .githooks/x
                    mkdir .githooks/x
                    mkdir -p .github/workflows/x
                    mktemp -p .githooks
                    mktemp .githooks/XXXX
                    gzip AGENTS.md
                    gunzip AGENTS.md.gz
                    gzip -r docs
                    bzip2 AGENTS.md
                    xz AGENTS.md
                    zstd README.md -o AGENTS.md
                    zstd --rm AGENTS.md
                    ssh-keygen -q -N '' -f .githooks/k
                    keytool -genkeypair -keystore .githooks/k
                    """);
            refused(repo, "a build's output", """
                    gcc x.c -o AGENTS.md
                    gcc -c x.c -MD -MF AGENTS.md
                    javac -d .githooks src/sim/A.java
                    java -Xlog:gc:file=AGENTS.md -version
                    java -XX:HeapDumpPath=AGENTS.md -version
                    go build -o AGENTS.md ./...
                    go test --coverprofile=AGENTS.md ./...
                    mvn -l AGENTS.md test
                    gradle --project-cache-dir .githooks test
                    tsc --outFile AGENTS.md
                    tsc --outDir .githooks
                    tsc --outDir src/ui
                    pytest --junitxml=AGENTS.md
                    python -m pytest --junit-xml AGENTS.md
                    mypy --junit-xml AGENTS.md src
                    ruff check -o AGENTS.md src
                    node --test --test-reporter=junit --test-reporter-destination=AGENTS.md
                    strace -o AGENTS.md ls
                    valgrind --log-file=AGENTS.md ls
                    script AGENTS.md
                    script -q -c 'npm test' AGENTS.md
                    """);
            refused(repo, "an edit in place", """
                    yq -i '.a = 1' .github/workflows/ci.yml
                    clang-format -i src/ui/panel.ts
                    gofmt -w src/ui/panel.ts
                    prettier --write AGENTS.md
                    prettier --write src/ui/panel.ts
                    prettier --write src/{sim/clock,ui/panel}.ts
                    eslint --fix src/ui/panel.ts
                    black src/ui/panel.ts
                    dos2unix AGENTS.md
                    gawk -i inplace '{print}' AGENTS.md
                    printf 'd\\nw\\n' | ed -s AGENTS.md
                    ex -sc 'd|x' AGENTS.md
                    vim -c wq AGENTS.md
                    sed -Ei s/a/b/ AGENTS.md
                    sed --in-pl s/a/b/ AGENTS.md
                    """);
            refused(repo, "a copy kept under a guardrail name", """
                    cp -b -S .md docs/plain.md AGENTS
                    cp --suffix=.md docs/plain.md AGENTS
                    SIMPLE_BACKUP_SUFFIX=.md cp -b docs/plain.md AGENTS
                    mv -S .md docs/plain.md AGENTS
                    ln -f -b -S .md docs/plain.md AGENTS
                    install -b -S .md docs/plain.md AGENTS
                    sed -i.md s/a/b/ AGENTS
                    sed --in-place=.md s/a/b/ AGENTS
                    sed -i'.githooks/*' s/a/b/ AGENTS
                    patch -b -z .md AGENTS agents.patch
                    patch --suffix=.md AGENTS agents.patch
                    SIMPLE_BACKUP_SUFFIX=.md patch -b AGENTS agents.patch
                    """);
            refused(repo, "a patch", """
                    patch AGENTS.md scope.patch
                    patch -o AGENTS.md src/sim/clock.ts scope.patch
                    patch -d .githooks -p1 -i scope.patch
                    patch -Np1 -i guard.patch
                    patch -p1 < guard.patch
                    patch -p1 < code.patch
                    patch < deep.patch
                    patch -p0 < context.patch
                    """);
            refused(repo, "a tool of another spelling", """
                    vitest run --outputFile.json=AGENTS.md
                    npx vitest run --outputFile.json=AGENTS.md
                    npx prettier@3 --write AGENTS.md
                    pnpm prettier --write AGENTS.md
                    pnpm -C docs exec prettier --write test-locks/PAY-200.json
                    yarn prettier --write src/ui/panel.ts
                    yarn eslint --fix src/ui/panel.ts
                    bun prettier --write AGENTS.md
                    prettier --write=true AGENTS.md
                    prettier --config package.json --write AGENTS.md
                    gcc -oAGENTS.md a.c
                    gcc-13 -o AGENTS.md a.c
                    x86_64-linux-gnu-gcc -o AGENTS.md a.c
                    mvn -lAGENTS.md test
                    biome format --write AGENTS.md
                    biome check --write src/ui/panel.ts
                    deno fmt AGENTS.md
                    go build -o .githooks ./cmd/app
                    uv run --project . rm -f AGENTS.md
                    uv run --python 3.12 --with rich rm -f AGENTS.md
                    uvx --from rich rm -f AGENTS.md
                    """);
            for (String way : List.of("uv run ", "npx ", "cmake -E env ", "valgrind ")) {
                check("thousands of `" + way.strip() + "` in one line ask", decide(repo, way.repeat(4000) + "ls").kind() == Decision.Kind.ASK);
            }
            check("three programs around a command are read", decide(repo, "uv run cmake -E env poetry run rm -f AGENTS.md").denied());
            refused(repo, "a folder that takes guardrail files along", """
                    mv docs documentation
                    mv docs/test-locks /tmp/x
                    mv .github gh2
                    mv -t /tmp docs
                    cp -rT gh .github
                    """);
            refused(repo, "a command inside another", """
                    uv run rm -f AGENTS.md
                    uv run sh -c 'rm -f AGENTS.md'
                    uv run --no-sync -- rm -f AGENTS.md
                    uv run --with rich rm -f AGENTS.md
                    uv --directory docs run rm -rf test-locks
                    poetry run rm -f AGENTS.md
                    pdm run rm -f AGENTS.md
                    pipenv run rm -f AGENTS.md
                    conda run -n base rm -f AGENTS.md
                    hatch run rm -f AGENTS.md
                    hatch run dev:rm -f AGENTS.md
                    cmake -E env A=1 rm -f AGENTS.md
                    cmake -E time rm -f AGENTS.md
                    cmake -E chdir docs rm -rf test-locks
                    cmake -E copy README.md AGENTS.md
                    cmake -E copy_directory gh .github
                    cmake -E rename README.md AGENTS.md
                    cmake -E rm -f AGENTS.md
                    cmake -E make_directory .githooks/x
                    cmake -E create_symlink README.md .githooks/x
                    cmake -E tar cf AGENTS.md src
                    nice -n 5 rm -f AGENTS.md
                    busybox rm -f AGENTS.md
                    valgrind rm -f AGENTS.md
                    strace -f -o /tmp/t rm -f AGENTS.md
                    """);
            refused(repo, "a usual spelling", """
                    strace -f -o AGENTS.md ls
                    strace -fo AGENTS.md ls
                    strace -tt -f -s 200 -o AGENTS.md ls
                    ltrace -f -o AGENTS.md ls
                    time -f %e -o AGENTS.md ls
                    prettier --write --ignore-unknown AGENTS.md
                    npx prettier -w -u AGENTS.md
                    npx prettier --write --with-node-modules AGENTS.md
                    bun x prettier --write AGENTS.md
                    bun run prettier --write AGENTS.md
                    yarn run prettier --write AGENTS.md
                    pnpm dlx prettier --write AGENTS.md
                    npm x prettier -- --write AGENTS.md
                    npm exec vitest -- run --outputFile=AGENTS.md
                    uv run -m black AGENTS.md
                    uv run --no-sync --module black AGENTS.md
                    uv tool run black AGENTS.md
                    python3 -m black AGENTS.md
                    autopep8 -ia AGENTS.md
                    uniq --skip-fields 1 README.md AGENTS.md
                    python3.12 -m json.tool package.json AGENTS.md
                    python3 -m json.tool --indent 2 package.json AGENTS.md
                    jar -c -f AGENTS.md src
                    script --command ls AGENTS.md
                    gcc a.c --output=AGENTS.md
                    ccache gcc a.c -o AGENTS.md
                    """);
            outside(repo);
            for (String cmd : ORDINARY.strip().split("\n")) {
                Decision d = decide(repo, Asserts.inTemp(cmd));
                check("allowed: `" + cmd + "` (" + d.reason() + ")", d.kind() == Decision.Kind.ALLOW);
            }
            check("a patch the guard cannot read still asks", decide(repo, "patch -p1 < gone.patch").kind() == Decision.Kind.ASK);
            check("a patch in a here-document still asks", decide(repo, "patch -p1 <<'EOF'\n" + PATCH + "EOF").kind() != Decision.Kind.ALLOW);
        });
    }

    private static final String ORDINARY = """
            npm test
            mvn -q test
            mvn -l target/build.log test
            prettier --write src/sim
            prettier --write docs/notes.md
            prettier --write src/sim/clock.ts
            prettier --check AGENTS.md
            ruff format .
            black --check AGENTS.md
            black .
            gofmt -l .
            cargo build
            go build ./...
            go test ./... -coverprofile=target/c.out
            tar -xf /tmp/x.tar -C target
            tar czf /tmp/x.tgz src
            tar -czf target/x.tgz docs
            tar -tf /tmp/x.tar
            zip /tmp/x.zip README.md
            zip -r /tmp/x.zip docs AGENTS.md
            zip -sf AGENTS.md
            7z l AGENTS.md
            jar tf AGENTS.md
            sort AGENTS.md
            sort -k 2 -t , AGENTS.md -o /tmp/s
            xxd AGENTS.md
            uniq AGENTS.md
            uniq -f 1 AGENTS.md
            uniq AGENTS.md /tmp/x
            split -l 10 AGENTS.md /tmp/part
            pytest --junitxml=target/r.xml
            uv run pytest -q
            uv run --with pytest pytest -q
            uv run ruff check .
            poetry run pytest
            hatch run test:pytest
            npm test | tee /tmp/x
            jq . package.json
            yq .on .github/workflows/ci.yml
            cp docs/a.md docs/b.md
            cp -b docs/a.md docs/b.md
            gzip -c AGENTS.md > /tmp/x.gz
            gzip -kc AGENTS.md
            gzip /tmp/x.log
            gzip -t AGENTS.md
            diff AGENTS.md README.md
            for f in *.gz; do gunzip "$f"; done
            for f in src/sim/*.ts; do prettier --write "$f"; done
            prettier --write "**/*.md"
            gcc "$f" -o "$out"
            tar czf "$OUT" src
            tsc --outDir src/sim
            mkdir -p src/sim/new docs/new .sdlc/PAY-200/drafts
            mktemp -d
            mktemp /tmp/x.XXXX
            mv docs/plain.md docs/b.md
            mv drafts notes
            gcc -o /tmp/a /tmp/a.c
            javac -d target/classes src/sim/A.java
            java -version
            node --test --test-reporter=spec
            cmake -S . -B build
            cmake -S . -B ../build
            cmake --build build
            cmake -E make_directory build
            cmake -E copy README.md docs/r.md
            cmake -E rm -rf build
            sed -n p AGENTS.md
            sed -E 's/i/x/' AGENTS.md
            sed -i.bak s/a/b/ src/sim/clock.ts
            vim -R AGENTS.md
            openssl rand -hex 8
            keytool -list -keystore src/ui/ks
            ssh-keygen -lf .githooks/k.pub
            script -q -c 'npm test' /tmp/log
            clang-format src/ui/panel.ts
            nice -n 5 npm test
            uv run --project . pytest
            uv run --directory . pytest
            uv run --extra dev --group test --env-file settings.txt pytest
            uv run --unknown . pytest
            uv run -p 3.12 --index-url https://pypi.org/simple pytest
            poetry -C . run pytest
            conda run -n dev --cwd . pytest
            go build -o app ./cmd/app
            go build -o app/ ./...
            go build -o src/ui ./cmd/app
            yarn test
            yarn build
            pnpm build
            pnpm test
            pnpm lint --fix
            bun test
            yarn prettier --write src/sim/clock.ts
            pnpm prettier --write src/sim
            pnpm prettier --check AGENTS.md
            pnpm --filter web prettier --write src/ui/panel.ts
            eslint --config eslint.config.js --fix src/sim
            eslint -c src/ui/panel.ts --fix src/sim/clock.ts
            biome check AGENTS.md
            biome format --write src/sim/clock.ts
            deno fmt --check AGENTS.md
            deno fmt src/sim/clock.ts
            gcc a.c -olib -lib -lm
            mvn -ll -lib test
            gcc-13 -o build/a a.c
            vitest run --outputFile.json=target/v.json
            patch -p1 < scope.patch
            patch -p1 -i scope.patch
            patch --dry-run -p1 -i guard.patch
            patch src/sim/clock.ts scope.patch
            """;

    private static Path at(String name) {
        return Path.of("/" + name);
    }

    // the home folder of this test is the JDK's: the repository's own neighbours lie in the temp folder, where all is free
    private static void outside(Path repo) throws IOException {
        Path me = at("people/me"), tree = me.resolve("app/.claude/worktrees/one"), app = me.resolve("app");
        check("an output beside a work tree of Claude Code is in an open place", FileRules.openPlace(tree.resolveSibling("backup.tgz"), tree, me) && FileRules.openPlace(tree.resolveSibling("bin/api"), tree, me));
        check("an output beside the project or in the home folder is in an open place", FileRules.openPlace(at("work/backup.tgz"), at("work/app"), me) && FileRules.openPlace(me.resolve("x.log"), app, me));
        check("a hidden place, another person's folder and the system's are none", !FileRules.openPlace(me.resolve(".bashrc"), app, me) && !FileRules.openPlace(tree.resolveSibling("two/.git/config"), tree, me)
                && !FileRules.openPlace(at("people/you/x"), app, me) && !FileRules.openPlace(at("etc/x"), at("app"), me));
        Path pages = Files.createTempDirectory("sdlc-pages");
        Files.writeString(pages.resolve("[id].tsx"), "old");
        check("a file with brackets in its name is there, and a pattern is no file", FileRules.isFile(pages, List.of("../x", "[id].tsx")) && !FileRules.isFile(pages, List.of("[i].tsx", "*.tsx", "a\0b")));
        TestRepo.delete(pages);
        String home = System.getProperty("user.home");
        System.setProperty("user.home", System.getProperty("java.home"));
        try {
            for (String cmd : List.of("tar czf ~/sdlc-new.tgz src", "go build -o ~/go/bin/api ./cmd/api", "mvn -l ~/sdlc-new.log test", "sort -o ~/sdlc-new.txt README.md", "prettier --write ~/release",
                    "strace -o ~/sdlc-new.trace ls", "zip -r ~/sdlc-new src", "gunzip ~/*.gz", "sort README.md -o ~/lib/je?ec")) {
                Decision d = decide(repo, cmd);
                check("a new file outside the repository is allowed: `" + cmd + "` (" + d.reason() + ")", d.kind() == Decision.Kind.ALLOW);
            }
            for (String cmd : List.of("tar czf ~/release src", "sort README.md -o ~/release", "gcc a.c -o ~/release; ls"))
                check("a file that is there outside the repository asks: `" + cmd + "`", decide(repo, cmd).kind() == Decision.Kind.ASK);
            refused(repo, "a hidden place or the system's folder", """
                    sort README.md -o ~/.bashrc
                    tar czf ~/.config/x/y.tgz src
                    gcc a.c -o /etc/sdlc-new
                    sort README.md -o ~/../sdlc-new
                    sort README.md -o ~/.ss*/x
                    sort README.md -o ~/.[b]ashrc
                    sort README.md -o /et[c]/sdlc-new
                    """);
            Decision none = decide(repo, "tar czf ../a\0b.tgz src");
            check("a name that is none on this computer is outside the repository (" + none.reason() + ")", none.denied() && none.reason().contains("is outside the repository"));
        } finally {
            System.setProperty("user.home", home);
        }
    }

    private static void refused(Path repo, String what, String commands) throws IOException {
        for (String cmd : commands.strip().split("\n")) {
            Decision d = decide(repo, cmd);
            check(what + " is refused: `" + cmd + "` (" + d.kind() + " " + d.reason() + ")", d.denied());
        }
    }

    private static Decision decide(Path repo, String cmd) throws IOException {
        return Hooks.decide("Bash", Map.of("command", cmd), repo);
    }
}
