package sdlc.guard;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import sdlc.util.Glob;
import sdlc.util.SafeOut;
import sdlc.util.ShellWords;

final class WriteRules {
    private static final Set<String> WRITERS = Set.of("rm", "rmdir", "mv", "tee", "truncate", "touch", "chmod", "ln", "unlink", "shred",
            "set-content", "add-content", "out-file", "remove-item", "move-item", "new-item", "rename-item", "clear-content",
            "del", "erase", "move", "rename", "ren", "rd", "sc", "ac", "ri", "mi", "ni");
    private static final Set<String> REMOVERS = Set.of("rm", "remove-item", "ri", "rd", "rmdir", "del");

    private final Guard g;

    WriteRules(Guard g) {
        this.g = g;
    }

    Decision targets(ShellCommand c) {
        String name = c.name();
        List<String> args = c.args(), raw = c.raw();
        List<String> targets = new ArrayList<>();
        for (int i = 0; i < raw.size() - 1; i++) {
            if (raw.get(i).matches("^[0-9]?>>?$|^&>$")) targets.add(raw.get(i + 1));
        }
        if (WRITERS.contains(name)) targets.addAll(args.stream().filter(a -> !a.startsWith("-")).toList());
        if (ShellRules.COPIERS.contains(name) && !args.isEmpty()) targets.add(args.get(args.size() - 1));
        if ((name.equals("sed") || name.equals("perl")) && args.stream().anyMatch(a -> a.startsWith("-i") || a.equals("--in-place"))) {
            targets.addAll(args.stream().filter(a -> !a.startsWith("-")).toList());
        }
        if (name.equals("git") && !args.isEmpty() && Set.of("rm", "mv", "checkout", "restore").contains(args.get(0))) {
            targets.addAll(args.subList(1, args.size()).stream().filter(a -> !a.startsWith("-")).toList());
        }
        List<String> expanded = new ArrayList<>();
        for (String t : targets) {
            for (String b : ShellWords.braces(t)) {
                expanded.add(b);
                if (!FileRules.isGlob(b)) continue;
                List<Path> hits = g.files.expandGlob(b.replace("~", System.getProperty("user.home")));
                if (hits == null) return Decision.deny("`" + SafeOut.oneLine(t) + "` matches too many files to check.");
                hits.forEach(h -> expanded.add(h.toString()));
            }
        }
        for (String t : expanded) {
            Decision odd = g.files.oddName(t);
            if (odd != null) return odd;
        }
        for (String t : expanded) {
            if (t.isBlank() || t.equals("/dev/null") || t.equalsIgnoreCase("nul")) continue;
            for (String alt : g.files.otherReadings(t)) {
                if (g.files.isProtected(alt)) return Decision.deny("`" + t + "` may name `" + alt + "`, a guardrail or state file. Only a human or the sdlc tool changes it.");
            }
            for (String rel : g.files.writeTargets(t)) {
                if (g.files.isProtected(rel)) return Decision.deny("`" + rel + "` is a guardrail or state file. Only a human or the sdlc tool changes it.");
                if (rel.startsWith("..") || !Glob.any(g.cfg.list("paths.code"), rel) || Glob.any(g.cfg.list("paths.agentWritable"), rel)) continue;
                Decision scope = g.files.scope(rel);
                if (scope.denied()) return scope;
            }
        }
        return null;
    }

    Decision patchOrArchive(ShellCommand c) {
        String name = c.name();
        List<String> args = c.args();
        String first = c.firstArg();
        if (name.equals("patch") || name.equals("git") && (first.equals("apply") || first.equals("am"))) return patch(name, args);
        boolean extract = switch (name) {
            case "tar", "bsdtar" -> first.matches("^-?[a-zA-Z]*x[a-zA-Z]*$") || args.stream().anyMatch(a -> a.equals("--extract") || a.equals("--get") || a.matches("^-[a-zA-Z]*x[a-zA-Z]*$"));
            case "unzip" -> args.stream().noneMatch(a -> a.matches("^-[a-zA-Z]*[lptvzZ][a-zA-Z]*$"));
            case "7z", "7za" -> first.equals("x") || first.equals("e");
            case "jar" -> first.matches("^-?[a-zA-Z]*x[a-zA-Z]*$") || args.contains("--extract");
            case "cpio" -> args.stream().anyMatch(a -> a.equals("--extract") || a.matches("^-[a-zA-Z]*i[a-zA-Z]*$"));
            default -> false;
        };
        if (!extract) return null;
        String dest = ".";
        for (int i = 0; i < args.size(); i++) {
            String a = args.get(i);
            boolean flag = name.equals("unzip") ? a.equals("-d") : a.equals("-C") || a.equals("--directory");
            if (flag && i + 1 < args.size()) dest = args.get(i + 1);
            else if (a.startsWith("--directory=")) dest = a.substring("--directory=".length());
            else if (name.startsWith("7z") && a.startsWith("-o") && a.length() > 2) dest = a.substring(2);
        }
        Decision odd = g.files.oddName(ShellRules.expandHome(dest));
        if (odd != null) return odd;
        String rel = g.files.relative(ShellRules.expandHome(dest));
        if (rel.startsWith("..") || ShellRules.BUILD_OUTPUT.matcher(rel).matches() || Glob.any(g.cfg.list("paths.agentWritable"), rel + "/x")) return null;
        return Decision.ask("`" + name + "` unpacks files the guard cannot list into `" + SafeOut.oneLine(dest) + "`. Approve only if nothing lands outside the task scope or on a guardrail file.");
    }

    private Decision patch(String name, List<String> args) {
        List<String> rest = name.equals("git") ? args.subList(1, args.size()) : args;
        if (rest.stream().anyMatch(a -> Set.of("--check", "--stat", "--numstat", "--summary", "--dry-run").contains(a))) return null;
        int strip = name.equals("git") ? 1 : -1;
        String dir = "";
        List<String> files = new ArrayList<>();
        for (int i = 0; i < rest.size(); i++) {
            String a = rest.get(i);
            boolean next = i + 1 < rest.size();
            if (a.matches("^-p\\d+$")) strip = Integer.parseInt(a.substring(2));
            else if (a.matches("^--strip=\\d+$")) strip = Integer.parseInt(a.substring("--strip=".length()));
            else if ((a.equals("-p") || a.equals("--strip")) && next && rest.get(i + 1).matches("\\d+")) strip = Integer.parseInt(rest.get(++i));
            else if ((a.equals("-d") || a.equals("--directory")) && next) dir = rest.get(++i);
            else if (a.startsWith("--directory=")) dir = a.substring("--directory=".length());
            else if (!a.startsWith("-")) files.add(a);
        }
        Set<String> targets = new LinkedHashSet<>();
        for (String f : files) {
            try {
                Path p = g.folders.base().resolve(ShellRules.expandHome(f));
                if (Files.isRegularFile(p) && Files.size(p) < 5_000_000) targets.addAll(FileRules.diffTargets(Files.readString(p), strip));
            } catch (IOException | RuntimeException e) {
            }
        }
        String what = name.equals("git") ? "git " + args.get(0) : name;
        if (targets.isEmpty()) return Decision.ask("`" + what + "` applies a patch the guard cannot read. Approve only if every file it changes is inside the task scope.");
        String prefix = dir.isEmpty() ? "" : dir.replaceAll("/+$", "") + "/";
        return g.files.checkEdit(targets.stream().map(t -> prefix + t).toList());
    }

    // One scratch file below the system's temp folder may be deleted by name. A whole folder is refused as before: the guard
    // cannot tell whose it is, unless it lies in the agent's scratch folder (Scratch). A link out of the temp folder does not count.
    private boolean inTemp(String arg, boolean recursive) {
        if (g.scratch.below(arg) != null) return true; // the agent's own scratch folder: its files and folders
        if (arg.contains("$") || arg.contains("`") || FileRules.isGlob(arg)) return false;
        try {
            java.nio.file.Path p = java.nio.file.Path.of(arg.replace('\\', '/'));
            java.nio.file.Path abs = (p.isAbsolute() ? p : g.folders.base().resolve(p)).normalize();
            java.nio.file.Path existing = abs;
            while (existing != null && !java.nio.file.Files.exists(existing, java.nio.file.LinkOption.NOFOLLOW_LINKS)) existing = existing.getParent();
            if (existing == null || java.nio.file.Files.isSymbolicLink(abs)) return false;
            java.nio.file.Path real = existing.toRealPath().resolve(existing.relativize(abs)).normalize();
            for (String t : java.util.List.of("/tmp", "/var/tmp", System.getProperty("java.io.tmpdir"))) {
                java.nio.file.Path temp = java.nio.file.Path.of(t);
                if (!java.nio.file.Files.isDirectory(temp)) continue;
                temp = temp.toRealPath();
                if (real.startsWith(temp) && !real.equals(temp) && !real.startsWith(g.root) && !g.root.startsWith(real)
                        && !recursive && !java.nio.file.Files.isDirectory(real)) return true;
            }
        } catch (java.io.IOException | RuntimeException e) {
            return false;
        }
        return false;
    }

    Decision remove(ShellCommand c) {
        if (!REMOVERS.contains(c.name())) return null;
        List<String> args = c.args();
        boolean recursive = args.stream().anyMatch(a -> a.matches("^-[a-zA-Z]*[rR][a-zA-Z]*$") || a.equalsIgnoreCase("--recursive") || a.equalsIgnoreCase("-recurse") || a.equalsIgnoreCase("/s"));
        for (String a : args) {
            if (a.startsWith("-") || a.equalsIgnoreCase("/s") || a.equalsIgnoreCase("/q")) continue;
            String rel = g.files.relative(a.replace("~", System.getProperty("user.home")));
            if (inTemp(a, recursive)) continue;
            if (a.equals("/") || a.equals("~") || a.equals("*") || a.equals(".") || a.equals("..") || a.startsWith("$HOME") || rel.startsWith("..") || rel.isEmpty() || rel.equals(".git") || rel.startsWith(".git/")) {
                String why = rel.startsWith("..") || a.startsWith("$HOME") || a.equals("/") || a.equals("~") || a.equals("..") ? "it is outside the project"
                        : rel.equals(".git") || rel.startsWith(".git/") ? "it is git's own folder" : "it is the whole project";
                return Decision.deny("refusing to delete `" + SafeOut.oneLine(a) + "`: " + why + ".");
            }
        }
        if (!recursive) return Decision.allow();
        boolean buildOutput = args.stream().filter(a -> !a.startsWith("-")).allMatch(a -> inTemp(a, true) || ShellRules.BUILD_OUTPUT.matcher(g.files.relative(a)).matches());
        return buildOutput ? Decision.allow() : Decision.ask("recursive delete of " + SafeOut.oneLine(String.join(" ", args)));
    }
}
