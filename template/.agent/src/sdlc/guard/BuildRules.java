package sdlc.guard;

import java.util.List;
import java.util.regex.Pattern;

final class BuildRules {
    private final Guard g;

    BuildRules(Guard g) {
        this.g = g;
    }

    boolean isTool(String word) {
        List<String> tools = g.cfg.list("build.tools");
        return tools.contains(word) || tools.contains(ShellRules.baseName(word));
    }

    Decision check(List<String> args) {
        for (String a : args) {
            for (String re : g.cfg.list("build.forbiddenArgs")) {
                if (matches(a, re)) return Decision.deny("`" + sdlc.util.SafeOut.oneLine(a) + "` switches off tests or quality checks, or hides failures. Fix the failure instead.");
            }
        }
        List<String> plain = args.stream().filter(a -> !a.startsWith("-") && !a.contains("=")).toList();
        for (String a : plain) {
            for (String re : g.cfg.list("build.forbiddenGoals")) {
                if (a.matches(re)) return Decision.deny("`" + sdlc.util.SafeOut.oneLine(a) + "` belongs to CI or the release manager, not to an agent.");
            }
        }
        for (int i = 0; i + 1 < args.size(); i++) {
            if ((args.get(i).equals("-P") || args.get(i).equals("--activate-profiles")) && matches(args.get(i + 1), "(.*,)?[!-].*")) {
                return Decision.ask("`-P " + sdlc.util.SafeOut.oneLine(args.get(i + 1)) + "` switches a build profile off. Approve only if no test or quality check lives in it.");
            }
        }
        for (String a : args) {
            for (String re : g.cfg.list("build.askArgs")) {
                if (a.equals(re) || matches(a, re)) {
                    return Decision.ask("`" + sdlc.util.SafeOut.oneLine(a) + "` changes dependencies, test snapshots or the build profiles that run. Approve only if the LLD asks for it.");
                }
            }
        }
        return Decision.allow();
    }

    // Maven trims the blanks and line breaks around each profile and property name, so a pattern is matched across lines and
    // also with the blanks taken out: -P 'x,<line feed>!tests' switches tests off as -P 'x,!tests' does.
    private static boolean matches(String arg, String re) {
        Pattern p = Pattern.compile(re, Pattern.DOTALL);
        return p.matcher(arg).matches() || p.matcher(arg.replaceAll("\\s+", "")).matches();
    }
}
