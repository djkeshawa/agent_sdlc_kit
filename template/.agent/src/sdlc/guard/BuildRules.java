package sdlc.guard;

import java.util.List;

final class BuildRules {
    private final Guard g;

    BuildRules(Guard g) {
        this.g = g;
    }

    boolean isTool(String word) {
        List<String> tools = g.cfg.list("build.tools");
        return tools.contains(word) || tools.contains(ShellRules.baseName(word));
    }

    // cargo takes one sub-command. After one of these, every later word that is no option is a test filter or a name,
    // never a second sub-command: `cargo test add` runs the tests named add, it does not add a package.
    private static final java.util.Set<String> CARGO_WITH_NAMES = java.util.Set.of("test", "build", "check", "clippy", "fmt", "run", "bench", "doc");
    // What may stand before cargo's sub-command and takes no value. Behind anything else the sub-command is not looked for.
    private static final java.util.Set<String> CARGO_FLAGS = java.util.Set.of("-q", "--quiet", "-v", "-vv", "--verbose", "--locked", "--offline", "--frozen");

    Decision check(String tool, List<String> args) {
        return check(args, ShellRules.baseName(tool).equals("cargo") && cargoTakesNames(args));
    }

    Decision check(List<String> args) {
        return check(args, false);
    }

    static boolean cargoTakesNames(List<String> args) {
        for (int i = 0; i < args.size(); i++) {
            String a = args.get(i);
            if (i == 0 && a.matches("\\+[A-Za-z0-9._-]+")) continue; // +nightly
            if (CARGO_FLAGS.contains(a)) continue;
            return CARGO_WITH_NAMES.contains(a);
        }
        return false;
    }

    // names: the words that are no options name tests or packages of the project (cargo, above), so none of them is a goal or an install.
    private Decision check(List<String> args, boolean names) {
        for (String a : args) {
            if (a.matches("(?i)-D[\\w.]*skip[\\w.]*=false")) continue; // a skip switch set to false keeps the check on
            for (String re : g.cfg.list("build.forbiddenArgs")) {
                if (a.matches(re)) return Decision.deny("`" + sdlc.util.SafeOut.oneLine(a) + "` switches off tests or quality checks, or hides failures. Fix the failure instead.");
            }
        }
        List<String> plain = names ? List.of() : args.stream().filter(a -> !a.startsWith("-") && !a.contains("=")).toList();
        for (String a : plain) {
            for (String re : g.cfg.list("build.forbiddenGoals")) {
                if (a.matches(re)) return Decision.deny("`" + sdlc.util.SafeOut.oneLine(a) + "` belongs to CI or the release manager, not to an agent.");
            }
        }
        for (int i = 0; i + 1 < args.size(); i++) {
            if ((args.get(i).equals("-P") || args.get(i).equals("--activate-profiles")) && args.get(i + 1).matches("(.*,)?[!-].*")) {
                return Decision.ask("`-P " + sdlc.util.SafeOut.oneLine(args.get(i + 1)) + "` switches a build profile off. Approve only if no test or quality check lives in it.");
            }
        }
        if (knownInstall(args)) return Decision.allow();
        for (String a : args) {
            if (names && !a.startsWith("-")) continue;
            for (String re : g.cfg.list("build.askArgs")) {
                if (a.equals(re) || a.matches(re)) {
                    return Decision.ask("`" + sdlc.util.SafeOut.oneLine(a) + "` changes dependencies, test snapshots or the build profiles that run. Approve only if the LLD asks for it.");
                }
            }
        }
        return Decision.allow();
    }

    // Installing what the project already names is no change of its dependencies: npm ci, npm install with no package, or with
    // packages that package.json holds or that the approved design of the story names. A new package, another registry, a global
    // install or an option not listed here asks as before.
    private static final java.util.Set<String> INSTALL_FLAGS = java.util.Set.of("-D", "--save-dev", "-E", "--save-exact", "-S", "--save", "--no-save", "--no-audit",
            "--no-fund", "--prefer-offline", "--offline", "--silent", "-s", "--quiet", "--frozen-lockfile", "--immutable", "--no-progress");

    private boolean knownInstall(List<String> args) {
        if (args.isEmpty() || !java.util.Set.of("ci", "install", "i", "add").contains(args.get(0))) return false;
        List<String> packages = new java.util.ArrayList<>();
        for (String a : args.subList(1, args.size())) {
            if (a.startsWith("-")) {
                if (!INSTALL_FLAGS.contains(a)) return false;
            } else {
                packages.add(a);
            }
        }
        if (packages.isEmpty()) return !args.get(0).equals("add");
        if (args.get(0).equals("ci")) return false;
        String named = named();
        for (String p : packages) {
            // the bare name only: a version beside it (zod@latest) would change what package.json and the lock file hold
            if (!p.matches("@?[a-z0-9][a-z0-9._-]*(/[a-z0-9][a-z0-9._-]*)?") || !named.contains("\n" + p + "\n")) return false;
        }
        return true;
    }

    // One name a line: the packages of the committed package.json, and each package the story's approved design names between backticks.
    private String named() {
        StringBuilder sb = new StringBuilder("\n");
        try {
            // package.json as committed: an edit of it that nobody has reviewed yet names nothing
            sdlc.util.Proc pkg = sdlc.util.Proc.run(g.root, "git", "show", "HEAD:package.json");
            if (pkg.ok()) {
                Object json = sdlc.util.Json.parse(pkg.out());
                for (String part : List.of("dependencies", "devDependencies", "optionalDependencies", "peerDependencies")) {
                    if (sdlc.util.Json.at(json, part) instanceof java.util.Map<?, ?> m) m.keySet().forEach(k -> sb.append(k).append('\n'));
                }
            }
            sdlc.core.Work.Task task = g.task();
            java.nio.file.Path sources = task == null ? null : g.root.resolve(".sdlc").resolve(task.story()).resolve("sources");
            if (sources != null && java.nio.file.Files.isDirectory(sources)) {
                try (java.util.stream.Stream<java.nio.file.Path> files = java.nio.file.Files.list(sources)) {
                    for (java.nio.file.Path f : files.filter(f -> String.valueOf(f.getFileName()).startsWith("lld")).toList()) {
                        java.util.regex.Matcher m = java.util.regex.Pattern.compile("`(@?[a-z0-9][a-z0-9._-]*(/[a-z0-9][a-z0-9._-]*)?)(@[^`\\s]*)?`").matcher(java.nio.file.Files.readString(f));
                        while (m.find()) sb.append(m.group(1)).append('\n');
                    }
                }
            }
        } catch (java.io.IOException | RuntimeException e) {
            return "\n"; // not readable: nothing is known, the install asks
        }
        return sb.toString();
    }
}
