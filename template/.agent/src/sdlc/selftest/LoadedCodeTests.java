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
            write(repo, "lib3/changed.jar", "known\n");
            for (int i = 0; i < 510; i++) write(repo, "many/a" + i + ".jar", "known\n");
            commit(repo, "chore(PAY-1): libraries");
            write(repo, "lib3/changed.jar", "nobody saw this\n");
            write(repo, "lib2/new.jar", "nobody saw this\n");
            write(repo, ".sdlc/PAY-200/drafts/out/Main.class", "nobody saw this\n");
            Path out = repos.temp("sdlc-classes");
            write(out, "Evil.class", "nobody saw this\n");
            write(out, "evil.jar", "nobody saw this\n");
            Path pad = repos.temp("claude-selftest").resolve("s/scratchpad");
            write(pad, "Probe.java", "class Probe {}\n");
            write(pad, "out/Probe.class", "x\n");
            write(pad, "copy/target/app.jar", "x\n");
            write(pad, "got/evil.jar", "nobody saw this\n");
            write(repo, "target/lib/new.jar", "nobody saw this\n");
            noise(repo, slashes(pad));
            order(repo, slashes(out));
            if (File.separatorChar == '/') linked(repo, out);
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

    // Work that agents do every day.
    private static void noise(Path repo, String pad) {
        for (String line : List.of("java -cp 'target/lib/*' Main", "java -cp 'many/*' Main", "java $JAVA_OPTS -jar build/libs/app.jar", "java $JAVA_OPTS com.acme.Main x.jar",
                "export CLASSPATH=$CLASSPATH" + File.pathSeparator + "target/classes; java Main", "javac --release 21 -d target/classes -cp target/classes src/A.java")) {
            free(repo, line);
        }
        if (File.separatorChar != '/') return; // Windows has neither such a scratch folder nor these system folders
        for (String line : List.of("javac -d {S}/out {S}/Probe.java && java -cp {S}/out Probe", "java -cp target/classes:{S}/out Probe", "cd {S}/copy && java -cp target/classes Main",
                "javac -d {S} {S}/Probe.java && java -cp {S} Probe", "cd {S} && java -cp . Probe", "java -cp {S}/probe-1:target/classes Probe",
                "java -cp {S}/copy/target/app.jar Main", "java -cp '{S}/copy/target/*' Main", "java -cp /usr/share/java/junit4.jar:target/classes org.junit.runner.JUnitCore ATest",
                "java -cp ~/.ivy2/cache/x/jars/x.jar Main", "java -cp ~/.cache/coursier/v1/x.jar Main")) {
            free(repo, line.replace("{S}", pad));
        }
        asks(repo, "java -cp " + pad + "/got/evil.jar:target/classes Main; echo evil.jar", "scratch folder");
        asks(repo, "java -cp '" + pad + "/got/*' Main", "names jars of the scratch folder");
        asks(repo, "java -cp '" + pad + "/*' Main", "names jars of the scratch folder");
        asks(repo, "java -cp " + pad + "/.. Main", "is outside the repository");
        asks(repo, "java -cp /usr/share/../../tmp/x Main", "is outside the repository");
    }

    // The option that loads code may stand anywhere, and behind a variable.
    private static void order(Path repo, String out) {
        String jar = out + "/evil.jar", outside = "is outside the repository, so nobody has reviewed";
        for (String line : List.of("javac -d target/classes -processorpath " + jar + " src/A.java", "javac -d target/classes -cp " + jar + " src/A.java", "javac src/A.java --processor-path " + jar,
                "javac --release 21 -processorpath " + jar + " src/A.java", "javac -J-javaagent:" + jar + " src/A.java", "java $JAVA_OPTS -cp " + out + " Evil", "java $JAVA_OPTS -javaagent:" + jar + " -jar build/libs/app.jar",
                "java $JAVA_OPTS -jar " + jar, "jshell --feedback concise --class-path " + out, "scala -d target/x -cp " + out + " Evil", "groovy --classpath " + out + " src/A.groovy",
                "JDK_JAVA_OPTIONS='\"-cp\" \"" + out + "\"' java Evil", "JDK_JAVA_OPTIONS=@" + out + "/args java Main")) {
            asks(repo, line, outside);
        }
        asks(repo, "java $JAVA_OPTS @" + out + "/args", "reads the program to run");
        check("loaded code: an agent in inner quotes is refused", decide(repo, "JAVA_TOOL_OPTIONS='\"-javaagent:" + jar + "\"' java -version").denied());
        asks(repo, "java -cp 'many/*" + File.pathSeparator + "lib2/*' Main", "is not a committed file");
    }

    private static void linked(Path repo, Path out) throws IOException {
        Files.createDirectories(repo.resolve("docs"));
        Files.createSymbolicLink(repo.resolve("docs/l"), out);
        asks(repo, "java -cp docs/l Evil", "is outside the repository");
        asks(repo, "java -cp 'docs/l/*' Evil", "is outside the repository");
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
        asks(repo, "java -cp lib3/changed.jar Main", "was changed");
        asks(repo, "java -cp .sdlc/PAY-200/drafts/out Main", "agent drafts");
        asks(repo, "java -cp \"$CP\" Main", "cannot see");
        asks(repo, "java -cp \"$(dirname " + jar + ")\" Evil", "cannot see");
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
