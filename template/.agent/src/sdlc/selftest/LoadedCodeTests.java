package sdlc.selftest;

import static sdlc.selftest.Asserts.check;
import static sdlc.selftest.TestRepo.commit;
import static sdlc.selftest.TestRepo.write;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import sdlc.cli.Hooks;
import sdlc.guard.Decision;
import sdlc.guard.Guard;

// Code that a program loads by an option or a variable runs like a script the line names: java -cp DIR Main ran any class of DIR
// without a question.
final class LoadedCodeTests {
    private LoadedCodeTests() {}

    static void run() throws IOException {
        TestRepo.run(repos -> {
            Path repo = repos.temp("sdlc-loaded");
            MustPassTests.project(repo);
            write(repo, "lib/known.jar", "known\n");
            write(repo, "tools/agent.jar", "known\n");
            commit(repo, "chore(PAY-1): libraries");
            write(repo, "lib2/new.jar", "nobody saw this\n");
            write(repo, ".sdlc/PAY-200/drafts/out/Main.class", "nobody saw this\n");
            Path out = repos.temp("sdlc-classes");
            write(out, "Evil.class", "nobody saw this\n");
            write(out, "evil.jar", "nobody saw this\n");
            Path pad = repos.temp("claude-selftest").resolve("s/scratchpad");
            write(pad, "Probe.java", "class Probe {}\n");
            write(pad, "out/Probe.class", "x\n");
            classPath(repo, slashes(out), slashes(pad));
        });
    }

    private static String slashes(Path p) {
        return p.toString().replace('\\', '/');
    }

    private static Decision decide(Path repo, String line) {
        return Hooks.decide("Bash", Map.of("command", line), repo);
    }

    private static void asks(Path repo, String line, String why) {
        Decision d = decide(repo, line);
        check("loaded code: `" + line + "` asks and says why (" + d.kind() + ": " + d.reason() + ")", d.kind() == Decision.Kind.ASK && d.reason().contains(why));
    }

    private static void free(Path repo, String line) {
        Decision d = decide(repo, line);
        check("loaded code: `" + line + "` is allowed (" + d.reason() + ")", d.kind() == Decision.Kind.ALLOW);
    }

    private static void classPath(Path repo, String out, String pad) {
        String sep = File.pathSeparator, jar = out + "/evil.jar", outside = "is outside the repository, so nobody has reviewed";
        for (String line : List.of("java -cp " + out + " Evil", "java -classpath " + jar + " Evil", "java --class-path " + out + " Evil", "java --class-path=" + out + " Evil",
                "java -cp \"target/classes" + sep + out + "\" com.acme.Main", "java -cp '" + out + "/*' Evil", "java -Djava.class.path=" + out + " Evil",
                "java -p " + out + " -m evil/Evil", "java --module-path=" + out + " -m evil/Evil", "java --patch-module java.base=" + out + " -version",
                "java -javaagent:" + jar + " -version", "java -javaagent:" + jar + "=x=1 -jar tools/agent.jar", "java -agentpath:" + out + "/evil.so -version",
                "java -Xbootclasspath/a:" + jar + " -version", "java -XX:VMOptionsFile=" + out + "/o -version", "java -Xmx1g -cp " + out + " Evil",
                "java --add-modules a -cp " + out + " Evil", "java -cp " + out + " Evil > target/out.txt", "timeout 60 java -cp " + out + " Evil", "cd src && java -cp " + out + " Evil",
                "javac -processorpath " + jar + " -d target/classes src/A.java", "jshell --class-path " + out, "kotlin -cp " + out + " Evil", "groovy -cp " + jar + " src/A.groovy",
                "CLASSPATH=" + out + " java Evil", "export CLASSPATH=" + out + "; java Evil",
                "JDK_JAVA_OPTIONS='-cp " + out + "' java Evil", "java -cp ~/.m2/repository/../../x.jar Evil", "D=" + out + "; java -cp \"$D\" Evil")) {
            asks(repo, line, outside);
        }
        asks(repo, "java -cp lib2/new.jar Main", "is not a committed file");
        asks(repo, "java -cp 'lib2/*' Main", "is not a committed file");
        asks(repo, "java -cp .sdlc/PAY-200/drafts/out Main", "agent drafts");
        asks(repo, "java -cp \"$CP\" Main", "cannot see");
        asks(repo, "java -cp \"$(dirname " + jar + ")\" Evil", "cannot see");
        if (File.separatorChar == '/') asks(repo, "java -cp " + pad + "/out Probe", "run the source itself"); // no scratch folder on Windows
        for (String line : List.of("java -cp target/classes com.acme.Main", "java -cp \"target/classes" + sep + "target/test-classes\" com.acme.Main", "java -cp build/libs/app.jar com.acme.Main",
                "java -cp lib/known.jar com.acme.Main", "java -cp 'lib/*" + sep + "target/classes' com.acme.Main", "java -cp . Main", "java -cp \"$(pwd)/target/classes\" Main",
                "mkdir -p bin && javac -d bin src/A.java && java -cp bin Main", "java -cp ~/.m2/repository/junit/junit/4.13.2/junit-4.13.2.jar" + sep + "target/classes org.junit.runner.JUnitCore ATest",
                "java -javaagent:tools/agent.jar -cp target/classes com.acme.Main", "java com.acme.Main -cp " + out, "java -cp target/classes com.acme.Main -javaagent:" + jar,
                "javac -cp target/classes -d target/test-classes src/A.java", "CLASSPATH=target/classes java com.acme.Main", "JAVA_TOOL_OPTIONS=-Xmx1g mvn -q test", "kotlin -cp target/classes com.acme.MainKt", "java -version")) {
            free(repo, line);
        }
        if (File.separatorChar == '/') free(repo, "java -cp target/classes " + pad + "/Probe.java");
        check("loaded code: the fixture's class file is there", Files.exists(Path.of(out, "Evil.class")));
        check("loaded code: the entries of a class path, a drive's : apart", Guard.classPathEntries("a/b:C:\\x\\y.jar;D:/z:/tmp/e", true).equals(List.of("a/b", "C:\\x\\y.jar", "D:/z", "/tmp/e"))
                && Guard.classPathEntries("a:/tmp/e", false).equals(List.of("a", "/tmp/e")));
    }
}
