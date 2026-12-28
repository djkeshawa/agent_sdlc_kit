package sdlc.cli;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import sdlc.Main;
import sdlc.check.OldBugs;
import sdlc.core.AgentRun;
import sdlc.core.Ctx;
import sdlc.core.UsageException;
import sdlc.util.Proc;
import sdlc.util.SafeOut;

/** The small start: one file to download, one command, a result on the person's own project, and few files that come out again. */
public final class Start {
    private Start() {}

    private static final String HELP = """
            One command, in the root of your project:
              java -jar sdlc.jar                 put your project's own old bugs back, one at a time, in a copy.
                                                 Which ones do your tests catch? Then it offers the files below

            Keep it for your coding agents (Copilot, Claude Code)
              java -jar sdlc.jar add             add the small start: check and lessons
              java -jar sdlc.jar add NAME...     add more
              java -jar sdlc.jar features        what there is to add, with the files of each
              java -jar sdlc.jar remove [NAME]   take out what was added, all of it or by name

            Use one tool by itself
              java -jar sdlc.jar bugs [COMMIT...] [--max N] [--minutes N] [--build "npm run build"]
              java -jar sdlc.jar check           would the tests of the change in front of you notice if it were missing?

            It needs Java 17 or newer and Git. It sends nothing anywhere. The tests of your project run as you.
            """;

    public static void main(String[] args) {
        int code;
        try {
            code = run(args);
        } catch (UsageException e) {
            System.err.println(SafeOut.clean(e.getMessage()));
            code = UsageException.EXIT;
        } catch (IOException | RuntimeException e) {
            System.err.println("Stopped. " + SafeOut.oneLine(String.valueOf(e.getMessage() == null ? e : e.getMessage())));
            code = UsageException.EXIT;
        }
        System.exit(code);
    }

    static String command() {
        String jar = System.getProperty("java.class.path", ""); // the path the person gave to java -jar
        if (!jar.endsWith(".jar") || !Files.isRegularFile(Path.of(jar))) jar = "sdlc.jar";
        return System.getProperty("sdlc.command", "java -jar " + (jar.matches("[\\w./:~+@%\\\\-]+") ? jar : '"' + SafeOut.oneLine(jar) + '"'));
    }

    private static int run(String[] args) throws IOException {
        String first = args.length == 0 ? "start" : args[0];
        List<String> rest = args.length == 0 ? List.of() : Arrays.asList(args).subList(1, args.length);
        boolean asks = List.of("add", "remove", "features", "bugs", "check").contains(first) && (rest.contains("--help") || rest.contains("-h"));
        if (asks || List.of("help", "--help", "-h").contains(first)) {
            System.out.print(HELP);
            return 0;
        }
        if (first.startsWith("--")) {
            rest = Arrays.asList(args);
            first = "start";
        }
        if (System.getProperty("sdlc.command") == null) System.setProperty("sdlc.command", command());
        return switch (first) {
            case "start" -> start(rest);
            case "features" -> {
                root();
                yield Features.list(System.out);
            }
            case "add" -> add(rest);
            case "remove" -> remove(rest);
            default -> Main.run(args, List.of("hook", "git-hook").contains(first) ? stdin() : "", Path.of("").toAbsolutePath());
        };
    }

    private static String stdin() throws IOException {
        return new String(System.in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
    }

    private static Path root() throws IOException {
        Path here = Path.of("").toRealPath();
        Proc top = Proc.run(here, "git", "rev-parse", "--show-toplevel");
        if (top.code() == 127) throw new UsageException("Install Git and put it on the PATH.");
        if (!top.ok()) throw new UsageException("This folder is not a Git repository. Run it in the root of your project.");
        Path root = Path.of(top.out().strip()).toRealPath();
        if (!root.equals(here)) throw new UsageException("Run it in the root of your project: " + root);
        Ctx.initWithoutSettings(root);
        return root;
    }

    private static int start(List<String> args) throws IOException {
        root();
        boolean yes = args.contains("--yes");
        Map<String, String> opt = new LinkedHashMap<>();
        List<String> known = List.of("--max", "--minutes", "--build");
        for (int i = 0; i < args.size(); i++) {
            String a = args.get(i);
            if (a.equals("--yes")) continue;
            if (!known.contains(a) || i + 1 == args.size()) throw new UsageException(SafeOut.oneLine(a) + " is not read here. See " + command() + " help");
            opt.put(a.substring(2), args.get(++i));
        }
        int code = OldBugs.run(List.of(), opt, command());
        List<Features.Feature> small = Features.byName(Features.SMALL);
        if (code == 2 || Features.installed(small)) return code; // without an answer there is nothing to keep
        List<String> files = Features.files(small);
        System.out.println();
        System.out.println("Want your coding agent to prove each new fix this way? That takes " + files.size() + " small files: " + String.join(", ", files));
        if (!yes && !ask("Add them now? You can take them out again with one command. (yes/no)")) {
            System.out.println("Nothing was added. Later: " + command() + " add");
            return code;
        }
        add(List.of());
        return code;
    }

    private static boolean ask(String question) throws IOException {
        if (System.console() == null || AgentRun.marker() != null) return false;
        System.out.print(question + " [no] > ");
        System.out.flush();
        String answer = new BufferedReader(new InputStreamReader(System.in, Charset.defaultCharset())).readLine();
        return answer != null && answer.strip().matches("(?i)y|yes");
    }

    private static void person(String what) {
        if (AgentRun.marker() != null) {
            throw new UsageException("`" + what + "` is for a person, and this runs under a coding agent. Agent: stop and tell the person. Person: run it in a terminal of your own.");
        }
    }

    private static int add(List<String> names) throws IOException {
        Path root = root();
        if (names.equals(List.of("workflow"))) return workflow(root);
        List<Features.Feature> wanted = Features.byName(names.isEmpty() ? Features.SMALL : names);
        if (wanted.stream().anyMatch(f -> f.name().equals("guard"))) person("add guard");
        List<String> fresh = new ArrayList<>();
        for (Features.Feature f : wanted) if (!Features.installed(List.of(f))) fresh.add(f.name());
        List<String> written = Features.add(root, wanted);
        System.out.println();
        System.out.println(written.isEmpty() ? "All of it is here already." : "Added " + String.join(", ", fresh) + ":");
        for (String f : written) System.out.println("  " + SafeOut.oneLine(f));
        List<String> hidden = written.stream().filter(f -> Proc.run(root, "git", "check-ignore", "--quiet", "--", f).ok()).toList();
        if (!hidden.isEmpty()) {
            System.out.println("Your .gitignore hides " + String.join(" and ", hidden) + ". Your team gets " + (hidden.size() == 1 ? "it" : "them") + " only with: git add -f " + String.join(" ", hidden));
        }
        if (!written.isEmpty()) System.out.println("Commit them to share them. Take them out again: " + (written.contains(Features.LAUNCHER) || Files.exists(root.resolve(Features.LAUNCHER)) ? "sh .agent/bin/sdlc" : command()) + " remove");
        return 0;
    }

    private static int remove(List<String> names) throws IOException {
        Path root = root();
        person("remove");
        List<Features.Feature> gone = names.isEmpty() ? Features.all() : Features.byName(names);
        Features.Removed r = Features.remove(root, gone, names.isEmpty());
        if (r.gone().isEmpty() && r.kept().isEmpty()) System.out.println("Nothing of it is in this repository.");
        for (String f : r.gone()) System.out.println("  taken out  " + SafeOut.oneLine(f));
        for (String f : r.kept()) System.out.println("  kept       " + SafeOut.oneLine(f));
        if (names.isEmpty() && Files.isDirectory(root.resolve(".sdlc"))) System.out.println("The guard's log stays in .sdlc/. Delete that folder if nobody needs it.");
        return r.kept().isEmpty() ? 0 : 1;
    }

    // The full delivery workflow asks for Jira and Confluence and brings files of its own at some of the same places. It gets a clean
    // place first. Where it is not finished, the small start comes back as it was.
    private static int workflow(Path root) throws IOException {
        person("add workflow");
        List<Features.Feature> before = new ArrayList<>();
        for (Features.Feature f : Features.all()) if (Features.installed(List.of(f))) before.add(f);
        Features.Removed r = Features.remove(root, before, true);
        int code = 3;
        try {
            if (!r.kept().isEmpty()) throw new UsageException("Changed since it was added: " + String.join(", ", r.kept()) + ". Take that out by hand first. The workflow brings files of its own there.");
            code = GuidedInit.start(new String[0]);
        } finally {
            if (code != 0 && !Files.exists(root.resolve(".agent/Sdlc.java"))) Features.add(root, before);
        }
        return code;
    }
}
