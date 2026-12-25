package sdlc.selftest;

import static sdlc.selftest.Asserts.check;
import static sdlc.selftest.TestRepo.write;

import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import sdlc.cli.Hooks;
import sdlc.guard.Decision;

// A build or test tool that is told to run a file nobody reviewed asks as `python3 FILE` does. Files of the project and folders to
// work in need no question.
final class CodeFilesTests {
    private CodeFilesTests() {}

    static void run() throws IOException {
        TestRepo.run(repos -> {
            Path repo = repos.temp("sdlc-codefiles");
            MustPassTests.project(repo);
            write(repo, ".sdlc/PAY-200/drafts/Makefile", "all:\n");
            write(repo, "tools/new.mk", "all:\n");
            String out = repos.temp("sdlc-outside").toString().replace('\\', '/');
            Path pad = repos.temp("claude-selftest").resolve("s/scratchpad");
            write(pad, "probe_test.py", "def test_x(): pass\n");
            write(pad, "copy/Makefile", "all:\n");
            lines(repo, out, pad);
        });
    }

    private static Decision decide(Path repo, String line) {
        return Hooks.decide("Bash", Map.of("command", line), repo);
    }

    private static void lines(Path repo, String out, Path pad) {
        for (String line : List.of("make -f OUT/m", "make --file=OUT/m", "make -sfOUT/m", "make -s -f OUT/m all", "make CC=OUT/cc", "make MAKEFILES=OUT/m", "cmake -P OUT/x.cmake", "gdb -batch -x OUT/x.gdb app",
                "jshell OUT/x.jsh", "jshell --startup OUT/x.jsh", "go run OUT/main.go", "cargo --config OUT/c.toml build", "mvn -q -f OUT/pom.xml test", "gradle -I OUT/i.gradle build",
                "./gradlew --init-script=OUT/i.gradle build", "gradle -b OUT/b.gradle", "ant -f OUT/build.xml", "just --justfile OUT/j x", "rake -f OUT/r", "pytest OUT/t.py", "pytest -q OUT/t.py::test_x",
                "python3 -m pytest OUT/t.py", "python3 -m cProfile -s time OUT/x.py", "npx vitest run --config OUT/v.ts", "npx eslint -c OUT/e.js src", "cd src && make -f OUT/m",
                "mvn -fOUT/pom.xml test", "gradle -IOUT/i.gradle build", "python3 -W error -m pytest OUT/t.py", "python3 -m unittest OUT/t.py", "coverage run OUT/x.py", "coverage run -m pytest OUT/t.py",
                "go run -tags x OUT/main.go", "CC=OUT/cc make", "RUSTC_WRAPPER=OUT/w cargo build", "npm_config_script_shell=OUT/s npm test",
                "make --makef OUT/m", "make --makef=OUT/m", "make CC:=OUT/cc", "make CXX=OUT/cc", "RUSTC=OUT/r cargo build", "RUSTC_WORKSPACE_WRAPPER=OUT/r cargo build",
                "CC='ccache OUT/cc' make", "python3 -Im pytest OUT/t.py", "python3 -m cProfile -m pytest OUT/t.py", "npx vitest@3 run --config OUT/v.ts", "CC=${CC:-OUT/cc} make")) {
            Decision d = decide(repo, line.replace("OUT", out));
            check("code files: `" + line + "` asks (" + d.kind() + ": " + d.reason() + ")", d.kind() == Decision.Kind.ASK && d.reason().contains("is outside the repository, so nobody has reviewed"));
        }
        Decision draft = decide(repo, "make -f .sdlc/PAY-200/drafts/Makefile");
        check("code files: an agent draft asks (" + draft.reason() + ")", draft.kind() == Decision.Kind.ASK && draft.reason().contains("is an agent draft"));
        if (File.separatorChar == '/') { // the shell of Windows has no temp folder under such a name
            for (String line : List.of("JAVA_HOME=" + out + "/jdk mvn -q test", "export JAVA_HOME=" + out + "/jdk; mvn -q test", "JAVACMD=" + out + "/jdk/bin/java ./mvnw test", "JAVA_HOME=./jdk mvn test", "JAVA_HOME=../jdk mvn test",
                    "JAVA_HOME=/usr/.." + out + "/jdk mvn test", "JAVA_HOME=${JAVA_HOME:-" + out + "/jdk} mvn test", "make -f tools/../../other/Makefile")) {
                check("code files: `" + line + "` asks", decide(repo, line).kind() == Decision.Kind.ASK);
            }
            check("code files: a trace of git onto a guardrail file is refused", decide(repo, "GIT_TRACE=" + repo + "/AGENTS.md git status").denied());
            check("code files: a trace of git into the temp folder is allowed", decide(repo, "GIT_TRACE=" + out + "/trace git status").kind() == Decision.Kind.ALLOW);
            Decision scratch = decide(repo, "pytest -q " + pad + "/probe_test.py");
            check("code files: a test file of the scratch folder runs without a question (" + scratch.reason() + ")", scratch.kind() == Decision.Kind.ALLOW);
            for (String line : List.of("cp -r src pom.xml {S}/copy/ && mvn -q -f {S}/copy/pom.xml test", "mkdir -p {S}/copy && make -f {S}/copy/Makefile", "D={S}/copy; mvn -q -f $D/pom.xml test",
                    "mvn -f {S}/copy/pom.xml clean && mvn -f {S}/copy/pom.xml test", "mkdir -p build && pytest -q {S}/probe_test.py", "cp vitest.config.ts {S}/ && npx vitest run --config {S}/vitest.config.ts",
                    "JAVA_HOME=${JAVA_HOME:-/usr/lib/jvm/java-21} mvn -q test", "export JAVA_HOME=\"${JAVA_HOME:-/usr/lib/jvm/java-21}\" && ./mvnw -q test", "JAVA_HOME=${JAVA_HOME%/} mvn test",
                    "CC=${CC:-/usr/bin/gcc} make", "python3 -m cProfile -m pytest tests/test_new.py")) {
                Decision d = decide(repo, line.replace("{S}", pad.toString()));
                check("code files: everyday work: `" + line + "` is allowed (" + d.reason() + ")", d.kind() == Decision.Kind.ALLOW);
            }
            check("code files: a build in a copy of the project is allowed", decide(repo, "cd " + pad + "/copy && make").kind() == Decision.Kind.ALLOW);
            check("code files: one test file in a copy of the project is allowed", decide(repo, "cd " + out + " && pytest tests/test_app.py").kind() == Decision.Kind.ALLOW);
        }
        if (sdlc.util.Proc.WINDOWS) check("code files: a JDK on another drive than the project is allowed", decide(repo, "JAVA_HOME=\"Q:/Program Files/Java/jdk-21\" mvn test").kind() == Decision.Kind.ALLOW);
        check("code files: the keys of the connections onto a guardrail file are refused", decide(repo, "SSLKEYLOGFILE=AGENTS.md git fetch").denied());
        for (String line : List.of("make", "make -j4 test", "make -f tools/new.mk", "make -C tools all", "make CC=clang", "CC='ccache gcc' make", "CC=/usr/bin/clang make", "cmake -S . -B build",
                "cmake --build build", "jshell", "go run ./cmd/x OUT/data.go", "go test ./...", "cargo build", "mvn -fae test", "mvn -f pom.xml test", "mvn -fpom.xml test", "coverage run -m pytest", "go run -tags x ./cmd/x", "gradle build", "gradle -p sub build", "pytest -q",
                "pytest tests/test_new.py::test_x", "python3 -m pytest -q", "npx vitest run", "npx eslint -c .eslintrc.js src", "JAVA_HOME=/usr/lib/jvm/java-21 mvn -q test",
                "JAVA_HOME=$(dirname x) mvn -q test", "GIT_TRACE=1 git status", "RUSTC_WRAPPER=sccache cargo build", "make -pn -f /dev/null", "npx eslint --config /dev/null src")) {
            Decision d = decide(repo, line.replace("OUT", out));
            check("code files: `" + line + "` is allowed (" + d.reason() + ")", d.kind() == Decision.Kind.ALLOW);
        }
    }
}
