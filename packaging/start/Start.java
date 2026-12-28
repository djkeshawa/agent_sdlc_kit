package sdlc.cli;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import sdlc.check.OldBugs;
import sdlc.core.Ctx;
import sdlc.core.UsageException;
import sdlc.util.Proc;
import sdlc.util.SafeOut;

/** The small start: one file, one command, an answer about the person's own project. It installs nothing. */
public final class Start {
    private Start() {}

    private static final String KIT = "https://github.com/djkeshawa/agent_sdlc_kit#install-and-try-it";
    private static final String HELP = """
            One command, in the root of your project:
              java -jar sdlc.jar                 take past bug fixes out again, one at a time, in a copy: do your tests notice?
              java -jar sdlc.jar bugs COMMIT...  ask it of these commits. Exit code 0 when all are noticed, 1 when one is not, 2 without an answer

              --max N                            how many fixes, 5 without it
              --minutes N                        when to stop, 5 without it
              --build "npm run build"            a command to run in the copy first, where your tests run on built files

            It needs Java 17 or newer and Git. It installs nothing, changes nothing in your project and sends nothing anywhere.
            The tests of your project run as you.
            """;

    public static void main(String[] args) {
        int code;
        try {
            code = run(List.of(args));
        } catch (UsageException e) {
            System.err.println(SafeOut.clean(e.getMessage()));
            code = UsageException.EXIT;
        } catch (IOException | RuntimeException e) {
            System.err.println("Stopped. " + SafeOut.oneLine(String.valueOf(e.getMessage() == null ? e : e.getMessage())));
            code = UsageException.EXIT;
        }
        System.exit(code);
    }

    private static String command() {
        String jar = System.getProperty("java.class.path", ""); // the path the person gave to java -jar
        return "java -jar " + (jar.matches("[\\w./:~+@%\\\\-]+") ? jar : '"' + SafeOut.oneLine(jar) + '"');
    }

    private static int run(List<String> args) throws IOException {
        if (args.contains("--help") || args.contains("-h") || args.equals(List.of("help"))) {
            System.out.print(HELP);
            return 0;
        }
        boolean named = !args.isEmpty() && args.get(0).equals("bugs");
        List<String> commits = new ArrayList<>();
        Map<String, String> opt = new LinkedHashMap<>();
        for (int i = named ? 1 : 0; i < args.size(); i++) {
            String a = args.get(i);
            if (List.of("--max", "--minutes", "--build").contains(a) && i + 1 < args.size()) opt.put(a.substring(2), args.get(++i));
            else if (named && !a.startsWith("-")) commits.add(a);
            else throw new UsageException(SafeOut.oneLine(a) + " is not read here. See " + command() + " help");
        }
        root();
        int code = OldBugs.run(commits, opt, command());
        if (code != 2 && commits.isEmpty()) {
            System.out.println();
            System.out.println("With the kit in your project, `java .agent/Sdlc.java check` asks the same of a new change. How to install it: " + KIT);
        }
        return code;
    }

    private static void root() throws IOException {
        Path here = Path.of("").toAbsolutePath();
        Proc top = Proc.run(here, "git", "rev-parse", "--show-toplevel");
        if (top.code() == 127) throw new UsageException("Install Git and put it on the PATH.");
        if (top.err().contains("dubious ownership")) throw new UsageException("Git does not open this folder, because it belongs to another user. If you trust it, run: git config --global --add safe.directory \"" + here + '"');
        if (!top.ok()) throw new UsageException("This folder is not a Git repository. Run it in the root of your project.");
        Path root = Path.of(top.out().strip());
        if (!Files.isSameFile(root, here)) throw new UsageException("Run it in the root of your project: " + root);
        Ctx.initWithoutSettings(root);
    }
}
