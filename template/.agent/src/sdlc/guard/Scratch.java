package sdlc.guard;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import sdlc.util.Fs;

// The agent's own scratch folder. Claude Code gives each session one below the system's temp folder
// (<temp>/claude-<user>/.../scratchpad) and tells the agent to keep its throwaway files there. Below it the agent may write
// and delete files and run scripts. A script can do what the guard cannot read from the command, so a script from there runs
// only when the guard can keep the text that runs: the file is there before the line starts, and nothing in the line can
// change it first. The copies go to .sdlc/logs/scratch, where a person can read what ran. The scratch folder itself, a path
// that leaves it over a link, and a project that lies below one do not count.
final class Scratch {
    private static final int LARGEST = 512 * 1024;
    // what may stand in the line before the script's name: a cd, then the words of the script's own command
    private static final Pattern BEFORE = Pattern.compile("\\s*(cd\\s+[^\\s;|&<>()`$'\"]+\\s*(&&|;)\\s*)?[^;|&<>()`$\\n\\r]*");
    // and after it: its own words, a pipe into plain readers only (what runs beside the script could change it), then nothing,
    // a lone & at the end, or commands that run when the script is done
    private static final Pattern AFTER = Pattern.compile("(?s)[^|&;\\n\\r$`()]*(\\|(?!\\|)\\s*(head|tail|grep|wc|cat|sort|uniq|cut|tr|nl|less|more|column|jq)\\b[^|&;\\n\\r$`()<>]*)*"
            + "\\s*(&\\s*|((;|&&|\\|\\||\\n|\\r).*)?)");

    // a file the script's own words send output to: the shell opens it before the script starts
    private static final Pattern OUTPUT = Pattern.compile(">\\s*([^\\s|&;<>]+)");

    private final Guard g;
    private final Map<Path, byte[]> runs = new LinkedHashMap<>();
    String line; // the whole line the agent typed (ShellRules sets it for the outermost check)
    private String session; // the id of the agent's session, when it is a plain word
    private String given; // the session's scratch folder as the agent's program names it (Claude Code: scratchpad_dir)

    Scratch(Guard g) {
        this.g = g;
    }

    // A subagent's program does not tell it where the session's scratch folder is. The hook at its start does, and so does a refusal:
    // the folder the program names to the hook, else one made from the session's id.
    void session(Object id, Object folder) {
        if (id instanceof String s && s.matches("[A-Za-z0-9][A-Za-z0-9_-]{0,79}")) session = s;
        if (folder instanceof String s && s.matches("/[A-Za-z0-9._/-]{1,400}") && Path.of(s).normalize().toString().equals(s)) given = s;
    }

    // The folder the agent is told, or null. It is named only when this guard would let a script there run: below temp by its real
    // path, and written by the user who owns the repository. Not on Windows, where a POSIX shell names such a folder in its own way.
    private String own() {
        if (java.io.File.separatorChar == '\\') return null;
        try {
            String folder = given != null && below(given + "/x") != null ? given
                    : session == null ? null : "/tmp/claude-" + Files.getAttribute(g.root, "unix:uid") + "/" + session + "/scratchpad";
            if (folder == null) return null;
            Path self = Path.of("/proc/self"); // belongs to the user this program runs as; macOS has none
            String user = Files.exists(self) ? Files.getOwner(self).getName() : System.getProperty("user.name");
            return below(folder + "/x") != null && Files.getOwner(g.root).getName().equals(user) ? folder : null;
        } catch (IOException | RuntimeException e) {
            return null; // no user number on this file system
        }
    }

    // What an agent hears at its start, so that its first script is not refused; empty when no folder can be named.
    String told() {
        String own = own();
        return own == null ? "" : "Scratch folder: put throwaway scripts in `" + own + "`. Write each one with the file-writing tool, with full paths to the project's files in it, "
                + "then run it in a command of its own, with nothing before it on the line. The guard refuses throwaway files in other places outside the repository.";
    }

    // The same for a refused write outside the repository.
    String named() {
        String own = own();
        return own == null ? "" : " (`" + own + "`)";
    }

    // The way on without a question, for a refusal of code that nobody reviewed; empty when no folder can be named.
    String wayOn() {
        String own = own();
        return own == null ? "" : " To go on without a question: write the code with the Write tool to a file in `" + own
                + "`, with full paths to the project's files in it, then run that file in a command of its own; the guard keeps a copy of it.";
    }

    // The real path of a file or folder below a scratch folder, or null.
    Path below(String word) {
        return inTemp(word, true);
    }

    // The same, or the scratch folder itself: only there is a name in the folder below it and the folder is not.
    Path within(String word) {
        Path in = below(word);
        if (in != null || word == null) return in;
        in = below(word + "/x");
        return in == null ? null : in.getParent();
    }

    // The agent may remove its own scratch files and folders. Elsewhere in temp, only one named file.
    boolean removable(String word, boolean recursive) {
        return below(word) != null || !recursive && inTemp(word, false) != null;
    }

    private Path inTemp(String word, boolean scratch) {
        if (word == null || scratch && word.isBlank() || word.contains("$") || word.contains("`") || FileRules.isGlob(word)) return null;
        try {
            Path abs = g.folders.resolve(scratch ? ShellRules.expandHome(word) : word).normalize();
            if (!scratch && Files.isSymbolicLink(abs)) return null;
            Path real = Folders.real(abs);
            if (real == null || real.startsWith(g.root) || g.root.startsWith(real)) return null;
            for (String t : List.of("/tmp", "/var/tmp", System.getProperty("java.io.tmpdir"))) {
                Path temp = Path.of(t);
                if (!Files.isDirectory(temp)) continue;
                temp = temp.toRealPath();
                if (!real.startsWith(temp) || real.equals(temp)) continue;
                if (!scratch) return Files.isDirectory(real) ? null : real;
                Path rel = temp.relativize(real);
                if (rel.getNameCount() < 3 || !rel.getName(0).toString().startsWith("claude")) continue;
                for (int i = 1; i < rel.getNameCount() - 1; i++) if (rel.getName(i).toString().equals("scratchpad")) return real;
            }
        } catch (IOException | RuntimeException e) {
            return null;
        }
        return null;
    }

    // null: not a file of the scratch folder, the other rules decide. Else the script may run and its text is kept, or the
    // guard asks and says how to run it so that a copy can be kept.
    Decision run(String word) {
        Path file = below(word);
        if (file == null) return null;
        String why;
        try {
            if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
                why = "the file is not there yet";
            } else if (Files.size(file) > LARGEST) {
                why = "the file is larger than " + LARGEST / 1024 + " KB";
            } else if (!Files.getOwner(file).equals(Files.getOwner(g.root))) {
                why = "the file belongs to another user";
            } else if (!runsFirst(Fs.name(file))) {
                why = "the line does something else before it or beside it, or names the file twice, so the file could change before it runs";
            } else if (writesTo(file)) {
                why = "the line sends its output to the script itself (under another name), which empties the file before it runs";
            } else {
                runs.put(file, Files.readAllBytes(file));
                return Decision.allow();
            }
        } catch (IOException | RuntimeException e) {
            why = "the file cannot be read";
        }
        return Decision.ask("`" + sdlc.util.SafeOut.oneLine(word) + "` is in the scratch folder, and a script from there runs only when the guard can keep a copy of what runs: "
                + why + ". Write the file in one command (or with the Write tool). Then run it in a command of its own, with nothing before it on the line: no cd, no mkdir, no other command.");
    }

    // Code typed into a command is kept like a script of the scratch folder.
    boolean typed(String name, String text) {
        byte[] code = text.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        if (code.length > LARGEST) return false;
        runs.put(Path.of(name), code);
        return true;
    }

    // An output file among the script's words that is the script under another name (a link to it): the shell would open
    // and empty it before the script runs. A file that is not there yet cannot be one.
    private boolean writesTo(Path script) throws IOException {
        String name = Fs.name(script);
        String after = line.substring(line.indexOf(name) + name.length());
        java.util.regex.Matcher m = OUTPUT.matcher(after);
        while (m.find()) {
            String word = m.group(1).replace("\"", "").replace("'", "");
            if (word.startsWith("&")) continue; // 2>&1
            try {
                Path target = g.folders.resolve(ShellRules.expandHome(word));
                if (Files.exists(target) && Files.isSameFile(target, script)) return true;
            } catch (RuntimeException e) {
                return true; // a name the guard cannot read as a path
            }
        }
        return false;
    }

    private boolean runsFirst(String name) {
        if (name.isEmpty()) return false;
        if (line == null) return false;
        int at = line.indexOf(name);
        if (at < 0 || line.indexOf(name, at + 1) >= 0 || !BEFORE.matcher(line.substring(0, at)).matches()) return false;
        String after = line.substring(at + name.length()).replaceAll("[0-9]*>&[0-9-]+", " ").replace("&>", ">"); // 2>&1 is no second command
        return AFTER.matcher(after).matches();
    }

    // Saves the text of every script this check let run (once per text) and says what was kept: file, sha256, copy; or, when
    // the copy could not be saved, file and problem: then the script must not run unasked.
    List<Map<String, String>> keep(Path folder) {
        List<Map<String, String>> out = new ArrayList<>();
        for (Map.Entry<Path, byte[]> e : runs.entrySet()) {
            Map<String, String> kept = new LinkedHashMap<>();
            kept.put("file", e.getKey().toString());
            try {
                String sha = HexFormat.of().formatHex(sdlc.util.Digests.sha256().digest(e.getValue()));
                kept.put("sha256", sha);
                Path copy = folder.resolve(sha.substring(0, 16) + "-" + Fs.name(e.getKey()).replaceAll("[^A-Za-z0-9._-]", "_"));
                Files.createDirectories(folder);
                if (!Files.exists(copy)) Files.write(copy, e.getValue());
                kept.put("copy", Fs.relative(g.root, copy));
            } catch (IOException | RuntimeException x) {
                kept.put("problem", String.valueOf(x));
            }
            out.add(kept);
        }
        runs.clear();
        return out;
    }
}
