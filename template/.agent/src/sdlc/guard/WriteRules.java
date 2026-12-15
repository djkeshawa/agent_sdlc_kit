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
    // (below) A variable still standing in a word after the line's own values went in: $F, ${F}, $1, $@, $*.
    private static final java.util.regex.Pattern BASENAME = java.util.regex.Pattern.compile("\\$\\(basename ([A-Za-z0-9_./@%+,:=*?~-]+)\\)");
    private static final java.util.regex.Pattern NO_PATH = java.util.regex.Pattern.compile("\\$\\(((date|hostname|whoami|uuidgen)( [^()$`]*)?|git rev-parse( --short(=[0-9]+)?)? HEAD)\\)");
    static final java.util.regex.Pattern ANY_BASENAME = java.util.regex.Pattern.compile("\\$\\(basename [^()`]*\\)");
    private static final java.util.regex.Pattern MKTEMP = java.util.regex.Pattern.compile("\\$\\(mktemp((?: [A-Za-z0-9_./~=>-]+)*)\\)(/[^$`]*)?");
    private static final java.util.regex.Pattern ALL_WORDS = java.util.regex.Pattern.compile("\\$\\{?[@*]");
    private static final java.util.regex.Pattern UNKNOWN_VALUE = java.util.regex.Pattern.compile("\\$\\{?([A-Za-z_]|[0-9@*])");
    Set<String> inputFiles = Set.of();

    WriteRules(Guard g) {
        this.g = g;
    }

    // What a command writes, as its words say it. made: what the shell or the command itself makes (asked whether it lies outside
    // the repository). inFolder: the file a copy into a folder makes there, as {folder, file}. edited: the files sed -i or perl -i changes.
    // blind: the folders a copy puts files into whose names the guard cannot see.
    private record Written(List<String> targets, List<String> made, List<String[]> inFolder, List<String> edited, List<String> blind) {}

    private Written written(ShellCommand c) {
        String name = c.name();
        // "$(pwd)/AGENTS.md" is the folder the command runs in
        String here = g.folders.base().toString();
        // "./$(basename /tmp/x/AGENTS.md)" is ./AGENTS.md, and "./$(basename /tmp/x/*.md)" is a file of that pattern here
        java.util.function.UnaryOperator<String> fixed = a -> BASENAME.matcher(a.replace("$(pwd)", here).replace("`pwd`", here).replace("$(git rev-parse --show-toplevel)", g.root.toString()))
                .replaceAll(m -> java.util.regex.Matcher.quoteReplacement(m.group(1).replaceAll("/+$", "").replaceAll(".*/", "")));
        List<String> args = c.args().stream().map(fixed).toList();
        List<String> raw = c.raw().stream().map(fixed).toList();
        List<String> targets = new ArrayList<>();
        for (int i = 0; i < raw.size() - 1; i++) {
            if (raw.get(i).matches("^[0-9]?>>?$|^&>$")) targets.add(raw.get(i + 1));
        }
        List<String> made = new ArrayList<>(targets);
        List<String[]> inFolder = new ArrayList<>();
        List<String> blind = new ArrayList<>();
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
                    // cp -r x/. folder copies what x holds: read as x/*
                    String source = from.replace('\\', '/').endsWith("/.") ? from.substring(0, from.length() - 1) + "*" : from;
                    List<Path> hits = FileRules.isGlob(source) ? g.files.expandGlob(ShellRules.expandHome(source)) : null;
                    // a pattern that matches nothing now may match when the command runs: its last part is then read as a pattern in the folder
                    List<String> names = hits == null || hits.isEmpty() ? List.of(source) : hits.stream().map(Path::toString).toList();
                    // x/* and x/. bring any name; x/*.html brings names the pattern shows, checked below like any target
                    if ((hits == null || hits.isEmpty()) && source.replace('\\', '/').matches("(.*/)?\\.?\\*+")) blind.add(folder);
                    for (String n : names) {
                        String last = n.replace('\\', '/').replaceAll("/+$", "");
                        last = last.substring(last.lastIndexOf('/') + 1);
                        if (!last.isEmpty() && !last.equals(".") && !last.equals("..")) inFolder.add(new String[] {folder, folder.replaceAll("[/\\\\]+$", "") + "/" + last});
                    }
                }
            }
            // ln -s /tmp/x/AGENTS.md makes ./AGENTS.md
            if (name.equals("ln") && operands.size() == 1 && to.isEmpty()) {
                String last = operands.get(0).replace('\\', '/').replaceAll("/+$", "");
                inFolder.add(new String[] {".", "./" + last.substring(last.lastIndexOf('/') + 1)});
            }
            // cp -l a b, cp -s a b make b a link to a, so a write to b changes a: a is checked like the file ln names
            if (ShellRules.COPIERS.contains(name) && args.stream().anyMatch(a -> a.matches("-[A-Za-z]*[ls][A-Za-z]*|--link|--symbolic-link"))) targets.addAll(operands);
        }
        if (MAKERS.contains(name)) {
            made.addAll(operands);
            // tee ~/x < ~/x: the word stands twice, so one of the two is a file the command makes
            for (String in : inputFiles) if (java.util.Collections.frequency(args, in) > 1) made.add(in);
        }
        List<String> edited = new ArrayList<>();
        if ((name.equals("sed") || name.equals("perl")) && args.stream().anyMatch(a -> a.startsWith("-i") || a.equals("--in-place"))) {
            // the script is no file: the word after -e or -f, or else the first word that is no option
            boolean given = false;
            for (int i = 0; i < args.size(); i++) {
                String a = args.get(i);
                if (a.matches("-[A-Za-z0-9]*[ef]|--expression|--file")) {
                    given = true;
                    i++;
                } else if (!a.startsWith("-")) {
                    edited.add(a);
                }
            }
            if (!given && !edited.isEmpty()) edited.remove(0);
        }
        return new Written(targets, made, inFolder, edited, blind);
    }

    // echo x > "$1", cp a "$F": a file named by a variable the guard does not know ($1 of a function, a name the line does not
    // set) can be any file. A word with a path in it was asked before; this asks for the bare variable too. It is asked beside
    // every other rule, so it never stands in place of a refusal.
    Decision unknownTarget(ShellCommand c) {
        Written w = written(c);
        List<String> named = new ArrayList<>(w.targets());
        named.addAll(w.made());
        named.addAll(w.edited());
        // cp "$f" docs/ makes a file in that folder whatever $f names: asked only where a guardrail file lies in the folder
        for (String[] in : w.inFolder()) if (guardrailFileIn(in[0])) named.add(in[1]);
        if (ShellRules.COPIERS.contains(c.name()) || TO_THE_LAST.contains(c.name())) {
            // cp "$@", cp "$1": all the words of the copy come from outside the line, also the one it writes to
            List<String> operands = operands(c.args());
            // with -t DIR the folder is fixed: a second -t among "$@" makes cp fail
            boolean fixed = c.args().stream().anyMatch(a -> a.equals("-t") || a.equalsIgnoreCase("-destination")
                    || a.length() >= 3 && "--target-directory".startsWith(a.contains("=") ? a.substring(0, a.indexOf('=')) : a));
            if (!fixed && (operands.stream().anyMatch(o -> ALL_WORDS.matcher(o).find()) || destinations(c.args()).isEmpty())) named.addAll(operands);
        }
        for (String t : named) {
            // "docs/$(basename "$f" .txt).md": basename gives one name, never a path, so the file lies in the folder the word
            // names. Free where no guardrail file can lie in that folder.
            String plain = ANY_BASENAME.matcher(t).replaceAll("x");
            if (!plain.equals(t) && plain.indexOf('$') < 0 && plain.indexOf('`') < 0 && !t.contains("..")) {
                int slash = Math.max(plain.lastIndexOf('/'), plain.lastIndexOf('\\'));
                String folder = slash < 0 ? "." : slash == 0 ? "/" : plain.substring(0, slash);
                if (t.startsWith(folder.equals(".") ? "" : folder) && (belowTemp(ShellRules.expandHome(folder)) || !guardrailFileIn(folder))) continue;
            }
            // the output of a command in the name: free where the fixed start of the name lies in the temp folder (/tmp/out-$(date +%s).log)
            // also free: a new temp file or folder ($(mktemp), "$(mktemp -d)/x"), and output that names no path ($(date +%s), $(whoami))
            int sub = Math.min(t.indexOf("$(") < 0 ? t.length() : t.indexOf("$("), t.indexOf('`') < 0 ? t.length() : t.indexOf('`'));
            boolean output = sub < t.length() && !newTemp(t) && !(sub > 0 && belowTemp(ShellRules.expandHome(t.substring(0, sub))))
                    && !NO_PATH.matcher(t).replaceAll("").matches("[^$`]*");
            if (t.contains("..")) output |= sub < t.length();
            if (UNKNOWN_VALUE.matcher(t).find() || output) {
                return Decision.ask("`" + SafeOut.oneLine(t) + "` names the file to write through a variable the guard cannot resolve. Approve only if it cannot name a guardrail file. "
                        + "To go on without a question, write the path out in the command.");
            }
        }
        return Decision.allow();
    }

    Decision targets(ShellCommand c) {
        String name = c.name();
        List<String> args = c.args();
        Written w = written(c);
        List<String> targets = new ArrayList<>(w.targets()), made = w.made();
        for (String[] in : w.inFolder()) targets.add(in[1]);
        // AGENTS$(date +).md is AGENTS.md when the command prints nothing: the name is read without the output as well
        for (String t : List.copyOf(targets)) if (NO_PATH.matcher(t).find()) targets.add(NO_PATH.matcher(t).replaceAll(""));
        for (String folder : w.blind()) {
            if (holdsGuardrails(folder)) {
                return Decision.deny("`" + SafeOut.oneLine(folder) + "` holds guardrail or state files, and the guard cannot see the names of the files this copy puts there. Name each file.");
            }
        }
        if (!w.edited().isEmpty() || (name.equals("sed") || name.equals("perl")) && args.stream().anyMatch(a -> a.startsWith("-i") || a.equals("--in-place"))) {
            targets.addAll(args.stream().filter(a -> !a.startsWith("-")).toList());
        }
        targets.replaceAll(ShellRules::expandHome);
        for (String t : made) {
            String to = ShellRules.expandHome(t);
            if (to.isBlank() || to.contains("$") || to.contains("`") || NO_FILE.contains(to.toLowerCase(java.util.Locale.ROOT)) || to.startsWith("/dev/fd/")) continue;
            // "$HOME/.ssh/*", the names a loop over a pattern brings: a pattern stands for names in its folder, read as one of them
            if (FileRules.isGlob(to)) to = to.replaceAll("\\[[^\\]/]*\\]|[*?]+", "x");
            if (FileRules.isGlob(to)) continue;
            if (g.files.writeTargets(to).stream().allMatch(rel -> rel.startsWith("..")) && !belowTemp(to)) {
                return Decision.deny("`" + SafeOut.oneLine(t) + "` is outside the repository. Write files in the project or in the session's scratch folder.");
            }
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
            // a new temp folder: cp -r src "$(mktemp -d)/" writes nothing in the repository
            if (t.isBlank() || t.equals("/dev/null") || t.equalsIgnoreCase("nul") || newTemp(t)) continue;
            // a pattern that stands for names to come (the name of each file a loop or a copy brings) may name a guardrail file
            if (FileRules.isGlob(t)) {
                for (String rel : g.files.writeTargets(t)) {
                    if (!rel.matches("[A-Za-z0-9_./@%+,=~*?-]+")) continue; // a plain pattern only: any other word is no name to come
                    for (String guarded : g.cfg.list("paths.protected")) {
                        if (!FileRules.isGlob(guarded) && Glob.any(List.of(rel), Glob.normalize(guarded)) && g.files.isProtected(Glob.normalize(guarded))) {
                            return Decision.deny("`" + SafeOut.oneLine(t) + "` may name `" + guarded + "`, a guardrail or state file. Only a human or the sdlc tool changes it.");
                        }
                    }
                }
            }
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

    // The repository's root, a guardrail folder, or a folder with one below it (.github holds .github/workflows).
    private boolean holdsGuardrails(String folder) {
        for (String rel : g.files.writeTargets(ShellRules.expandHome(folder))) {
            if (rel.startsWith("..")) continue;
            String r = rel.equals(".") ? "" : rel.replaceAll("/+$", "");
            if (r.isEmpty() || g.files.isProtected(r) || g.cfg.list("paths.protected").stream().anyMatch(glob -> Glob.normalize(glob).startsWith(r + "/"))) return true;
        }
        return false;
    }

    // A file made right in the folder can be a guardrail file: the root, a guardrail folder, or a folder a protected path names a file in.
    private boolean guardrailFileIn(String folder) {
        for (String rel : g.files.writeTargets(ShellRules.expandHome(folder))) {
            if (rel.startsWith("..")) continue;
            String r = rel.equals(".") ? "" : rel.replaceAll("/+$", "");
            if (r.isEmpty() || g.files.isProtected(r) || g.files.isProtected(r + "/x")) return true;
            for (String glob : g.cfg.list("paths.protected")) {
                String n = Glob.normalize(glob);
                if (n.startsWith("*") || n.startsWith(r + "/") && n.indexOf('/', r.length() + 1) < 0) return true;
            }
        }
        return false;
    }

    // "$(mktemp)", "$(mktemp -d)/x", "$(mktemp /tmp/notes.XXXXXX)": a new file or folder in the temp folder. mktemp -p DIR and a
    // pattern outside the temp folder make it elsewhere.
    boolean newTemp(String word) {
        java.util.regex.Matcher m = MKTEMP.matcher(word);
        // "$(mktemp -d)/../../home" leaves the new folder again
        if (!m.matches() || m.group(2) != null && m.group(2).contains("..")) return false;
        boolean inTemp = false;
        String[] args = m.group(1).strip().split("\\s+");
        for (int i = 0; i < args.length; i++) {
            String a = args[i];
            if (a.isEmpty() || Set.of("-d", "-q", "-u", "-t", "-dq", "-qd", "--directory", "--quiet", "--dry-run", "--tmpdir").contains(a)) {
                inTemp |= a.equals("-t") || a.equals("--tmpdir");
            } else if (a.startsWith("--suffix=") && !a.contains("/")) {
                continue; // mktemp --suffix=.json: the end of the name
            } else if (a.equals("2>") && i + 1 < args.length && args[i + 1].equals("/dev/null")) {
                i++; // mktemp -d 2>/dev/null
            } else if ((a.equals("-p") && i + 1 < args.length || a.startsWith("--tmpdir=")) && belowTemp(ShellRules.expandHome(a.equals("-p") ? args[++i] : a.substring(9)))) {
                inTemp = true; // mktemp -p /tmp x.XXXX: the folder is named, and the pattern is a name in it
            } else if (a.startsWith("-") || a.contains(">") || !(inTemp && !a.contains("/")) && !belowTemp(ShellRules.expandHome(a))) {
                return false;
            }
        }
        return true;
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

    // ~/.claude, ~/.bashrc, ~/.gitconfig: an entry of the home folder whose name starts with a dot holds the settings of the user's tools.
    // It is no temp file, also where the home folder lies in the temp folder (a container with HOME=/tmp).
    private static boolean homeSettings(Path real) {
        // $HOME as the shell expands it, and Java's own home folder
        for (String h : new String[] {System.getenv("HOME"), System.getProperty("user.home")}) {
            if (h == null || h.isBlank() || !Path.of(h).isAbsolute()) continue;
            Path home = Path.of(h).normalize();
            try {
                home = home.toRealPath();
            } catch (java.io.IOException | RuntimeException e) {
                // a home folder that is not there is compared as named
            }
            if (real.startsWith(home) && !real.equals(home) && home.relativize(real).getName(0).toString().startsWith(".")) return true;
        }
        return false;
    }

    // Below the system's temp folder, by the real path: build logs and the agent's scratch folder lie there.
    boolean belowTemp(String word) {
        try {
            Path p = Path.of(word.replace('\\', '/'));
            Path abs = (p.isAbsolute() ? p : g.folders.base().resolve(p)).normalize();
            Path existing = abs;
            while (existing != null && !Files.exists(existing, java.nio.file.LinkOption.NOFOLLOW_LINKS)) existing = existing.getParent();
            if (existing == null) return false;
            Path real = existing.toRealPath().resolve(existing.relativize(abs)).normalize();
            if (real.startsWith(g.root.toRealPath())) return false; // a repository that lies in the temp folder is no temp folder
            if (homeSettings(real)) return false;
            List<String> temps = new ArrayList<>(List.of("/tmp", "/var/tmp", "/dev/shm", System.getProperty("java.io.tmpdir")));
            // the temp folder the user's own session names, unless it is a folder that holds the home folder or the repository
            String named = System.getenv("TMPDIR");
            if (named != null && Path.of(named).isAbsolute()) {
                Path n = Path.of(named).normalize();
                if (!Path.of(System.getProperty("user.home")).startsWith(n) && !g.root.startsWith(n)) temps.add(named);
            }
            for (String t : temps) {
                Path temp = Path.of(t);
                if (!Files.isDirectory(temp)) continue;
                if (real.startsWith(temp.toRealPath())) return true; // the folder itself too: cp a /tmp/ makes /tmp/a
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
            if (inTemp(a, recursive) || newTemp(a)) continue;
            if (a.equals("/") || a.equals("~") || a.equals("*") || a.equals(".") || a.equals("..") || a.startsWith("$HOME") || rel.startsWith("..") || rel.isEmpty() || rel.equals(".git") || rel.startsWith(".git/")) {
                String why = rel.startsWith("..") || a.startsWith("$HOME") || a.equals("/") || a.equals("~") || a.equals("..") ? "it is outside the project"
                        : rel.equals(".git") || rel.startsWith(".git/") ? "it is git's own folder" : "it is the whole project";
                return Decision.deny("refusing to delete `" + SafeOut.oneLine(a) + "`: " + why + ".");
            }
        }
        if (!recursive) return Decision.allow();
        boolean buildOutput = args.stream().filter(a -> !a.startsWith("-")).allMatch(a -> inTemp(a, true) || newTemp(a) || ShellRules.BUILD_OUTPUT.matcher(g.files.relative(a)).matches());
        return buildOutput ? Decision.allow() : Decision.ask("recursive delete of " + SafeOut.oneLine(String.join(" ", args)));
    }
}
