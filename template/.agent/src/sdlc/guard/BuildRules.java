package sdlc.guard;

import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import sdlc.util.SafeOut;

record BuildRules(Guard g) {
    boolean isTool(String word) {
        List<String> tools = g.cfg.list("build.tools");
        return tools.contains(word) || tools.contains(ShellRules.baseName(word));
    }

    private static final Pattern KEEPS_TESTS = Pattern.compile("(?i)-D[\\w.]*skip[\\w.]*=false");

    Decision check(List<String> args) {
        Matcher keep = KEEPS_TESTS.matcher("");
        String flag = g.cfg.firstBuildMatch("forbiddenArgs", args.stream().filter(a -> !keep.reset(a).matches()));
        if (flag != null) return Decision.deny("`" + SafeOut.oneLine(flag) + "` switches off tests or quality checks, or hides failures. Fix the failure instead.");
        var plain = args.stream().filter(a -> !a.startsWith("-") && !a.contains("="));
        String goal = g.cfg.firstBuildMatch("forbiddenGoals", plain);
        if (goal != null) return Decision.deny("`" + SafeOut.oneLine(goal) + "` belongs to CI or the release manager, not to an agent.");
        for (int i = 0; i + 1 < args.size(); i++) {
            if ((args.get(i).equals("-P") || args.get(i).equals("--activate-profiles")) && args.get(i + 1).matches("(.*,)?[!-].*")) {
                return Decision.ask("`-P " + SafeOut.oneLine(args.get(i + 1)) + "` switches a build profile off. Approve only if no test or quality check lives in it.");
            }
        }
        if (knownInstall(args)) return Decision.allow();
        String ask = g.cfg.firstBuildMatch("askArgs", args.stream());
        return ask == null ? Decision.allow() : Decision.ask("`" + SafeOut.oneLine(ask)
                + "` changes dependencies, test snapshots or the build profiles that run. Approve only if the LLD asks for it.");
    }

    // Installing what the project already names is no change of its dependencies: npm ci, npm install with no package, or with
    // packages that package.json holds or that the approved design of the story names. A new package, another registry, a global
    // install or an option not listed here asks as before.
    private static final java.util.Set<String> INSTALL_FLAGS = java.util.Set.of("-D", "--save-dev", "-E", "--save-exact", "-S", "--save", "--no-save", "--no-audit",
            "--no-fund", "--prefer-offline", "--offline", "--silent", "-s", "--quiet", "--frozen-lockfile", "--immutable", "--no-progress");

    private static final Pattern PACKAGE = Pattern.compile("@?[a-z0-9][a-z0-9._-]*(/[a-z0-9][a-z0-9._-]*)?");
    private static final Pattern MENTION = Pattern.compile("`(" + PACKAGE + ")(@[^`\\s]*)?`");

    private boolean knownInstall(List<String> args) {
        if (args.isEmpty() || !java.util.Set.of("ci", "install", "i", "add").contains(args.get(0))) return false;
        List<String> packages = new java.util.ArrayList<>();
        for (String a : args.subList(1, args.size())) {
            if (!a.startsWith("-")) packages.add(a);
            else if (!INSTALL_FLAGS.contains(a)) return false;
        }
        if (packages.isEmpty()) return !args.get(0).equals("add");
        if (args.get(0).equals("ci")) return false;
        String named = named();
        // The bare name only: zod@latest would change package.json and the lock file.
        return packages.stream().allMatch(p -> PACKAGE.matcher(p).matches() && named.contains("\n" + p + "\n"));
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
            var task = g.task();
            var sources = task == null ? null : g.root.resolve(".sdlc").resolve(task.story()).resolve("sources");
            if (sources != null && java.nio.file.Files.isDirectory(sources)) for (var file : sdlc.util.Fs.children(sources)) {
                if (!sdlc.util.Fs.name(file).startsWith("lld")) continue;
                Matcher m = MENTION.matcher(java.nio.file.Files.readString(file));
                while (m.find()) sb.append(m.group(1)).append('\n');
            }
        } catch (java.io.IOException | RuntimeException e) {
            return "\n"; // not readable: nothing is known, the install asks
        }
        return sb.toString();
    }
}
