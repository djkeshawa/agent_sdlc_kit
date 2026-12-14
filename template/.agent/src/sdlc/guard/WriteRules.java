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
    private static final Set<String> WRITERS = Set.of("rm", "rmdir", "mv", "tee", "truncate", "touch", "chmod", "ln", "unlink", "shred", "install",
            "set-content", "add-content", "out-file", "remove-item", "move-item", "new-item", "rename-item", "clear-content",
            "del", "erase", "move", "rename", "ren", "rd", "sc", "ac", "ri", "mi", "ni");
    private static final Set<String> REMOVERS = Set.of("rm", "remove-item", "ri", "rd", "rmdir", "del");
    // Programs that make or fill each file they name, and programs whose last operand is the file or folder they write to.
    private static final Set<String> MAKERS = Set.of("tee", "touch", "truncate", "set-content", "add-content", "out-file", "new-item", "sc", "ac", "ni");
    private static final Set<String> TO_THE_LAST = Set.of("mv", "ln", "install", "move", "move-item", "mi");
    private static final java.util.regex.Pattern REDIRECT = java.util.regex.Pattern.compile("^[0-9]?>>?$|^&>$");
    private static final Set<String> NO_FILE = Set.of("/dev/null", "/dev/stdout", "/dev/stderr", "/dev/tty", "nul");

    private final Guard g;
    // Set by ShellRules for the command it checks: the files its input redirects name (cp a b < c: c). Such a word is no
    // operand of the command, so it is not what a copy writes to.
    Set<String> inputFiles = Set.of();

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
        List<String> made = new ArrayList<>(targets); // what the shell itself writes: asked below whether it lies outside the repository
        List<String> operands = operands(args);
        if (WRITERS.contains(name)) targets.addAll(args.stream().filter(a -> !a.startsWith("-")).toList());
        if (ShellRules.COPIERS.contains(name) || TO_THE_LAST.contains(name)) {
            // cp a b 2>/dev/null, cp a b -v, cp a b < c all write b: the redirect, the option and the input file are no operand.
            // cp a b # note writes b too where # starts a comment, and writes "note" where it does not: both are checked.
            List<String> to = new ArrayList<>(destinations(args));
            int comment = 0;
            while (comment < args.size() && !args.get(comment).startsWith("#")) comment++;
            if (comment < args.size()) to.addAll(destinations(args.subList(0, comment)));
            targets.addAll(to);
            made.addAll(to);
            // cp /tmp/x/AGENTS.md . writes ./AGENTS.md: a copy into a folder makes a file there with the name of each source
            for (String folder : to) {
                if (!isFolder(folder)) continue;
                for (String from : operands) {
                    if (from.equals(folder)) continue;
                    List<Path> hits = FileRules.isGlob(from) ? g.files.expandGlob(ShellRules.expandHome(from)) : null;
                    List<String> names = hits == null ? List.of(from) : hits.stream().map(Path::toString).toList();
                    for (String n : names) {
                        String last = n.replace('\\', '/').replaceAll("/+$", "");
                        last = last.substring(last.lastIndexOf('/') + 1);
                        if (!last.isEmpty() && !last.equals(".") && !last.equals("..")) targets.add(folder.replaceAll("[/\\\\]+$", "") + "/" + last);
                    }
                }
            }
        }
        if (MAKERS.contains(name)) {
            made.addAll(operands);
            // tee ~/x < ~/x: the word stands twice, so one of the two is a file the command makes
            for (String in : inputFiles) if (java.util.Collections.frequency(args, in) > 1) made.add(in);
        }
        targets.replaceAll(ShellRules::expandHome);
        for (String t : made) {
            String to = ShellRules.expandHome(t);
            if (to.isBlank() || to.contains("$") || to.contains("`") || FileRules.isGlob(to) || NO_FILE.contains(to.toLowerCase(java.util.Locale.ROOT)) || to.startsWith("/dev/fd/")) continue;
            if (g.files.writeTargets(to).stream().allMatch(rel -> rel.startsWith("..")) && !belowTemp(to)) {
                return Decision.deny("`" + SafeOut.oneLine(t) + "` is outside the repository. Write files in the project or in the session's scratch folder.");
            }
        }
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

    private boolean isFolder(String word) {
        if (word.endsWith("/") || word.endsWith("\\") || word.equals(".") || word.equals("..")) return true;
        try {
            Path p = Path.of(ShellRules.expandHome(word).replace('\\', '/'));
            return Files.isDirectory(p.isAbsolute() ? p : g.folders.base().resolve(p));
        } catch (RuntimeException e) {
            return false;
        }
    }

    // The words of a command that are no option, no redirect sign and no file a redirect names.
    private List<String> operands(List<String> args) {
        List<String> out = new ArrayList<>();
        for (int i = 0; i < args.size(); i++) {
            String a = args.get(i);
            if (REDIRECT.matcher(a).matches()) i++;
            else if (!a.startsWith("-") && !inputFiles.contains(a)) out.add(a);
        }
        return out;
    }

    // What a copy writes to. The folder an option names (cp -t DIR a b, cp --target-directory=DIR a, Copy-Item a -Destination
    // DIR; --target-directory in every short form the tools take), or else the last operand. Where a group of short options holds a t (cp -vt DIR a, install -ostaff a b) the guard
    // cannot tell which of the two it is, so both are returned.
    private List<String> destinations(List<String> args) {
        List<String> perhaps = new ArrayList<>();
        for (int i = 0; i < args.size(); i++) {
            String a = args.get(i);
            // the tools take every short form of the long option that no other option shares: --target=DIR, --tar DIR, --t=DIR
            int eq = a.indexOf('=');
            String option = eq < 0 ? a : a.substring(0, eq);
            boolean target = option.length() >= 3 && "--target-directory".startsWith(option);
            if (target && eq >= 0) return List.of(a.substring(eq + 1));
            if ((a.equals("-t") || target || a.equalsIgnoreCase("-destination")) && i + 1 < args.size()) return List.of(args.get(i + 1));
            if (a.startsWith("--") || !a.matches("^-[a-zA-Z]*t.*$")) continue;
            String rest = a.substring(a.indexOf('t') + 1);
            if (!rest.isEmpty()) perhaps.add(rest);
            else if (i + 1 < args.size()) perhaps.add(args.get(i + 1));
        }
        List<String> operands = operands(args);
        if (operands.size() > 1 || !perhaps.isEmpty() && !operands.isEmpty()) perhaps.add(operands.get(operands.size() - 1));
        // cp a b < b: a word that is also the file of an input redirect may still be the operand, so it is checked as well
        for (String a : args) if (inputFiles.contains(a)) perhaps.add(a);
        return perhaps;
    }

    // Below the system's temp folder, by the real path: build logs and the agent's scratch folder lie there.
    private boolean belowTemp(String word) {
        try {
            Path p = Path.of(word.replace('\\', '/'));
            Path abs = (p.isAbsolute() ? p : g.folders.base().resolve(p)).normalize();
            Path existing = abs;
            while (existing != null && !Files.exists(existing, java.nio.file.LinkOption.NOFOLLOW_LINKS)) existing = existing.getParent();
            if (existing == null) return false;
            Path real = existing.toRealPath().resolve(existing.relativize(abs)).normalize();
            for (String t : List.of("/tmp", "/var/tmp", "/dev/shm", System.getProperty("java.io.tmpdir"))) {
                Path temp = Path.of(t);
                if (!Files.isDirectory(temp)) continue;
                temp = temp.toRealPath();
                if (real.startsWith(temp) && !real.equals(temp)) return true;
            }
        } catch (IOException | RuntimeException e) {
            return false;
        }
        return false;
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
