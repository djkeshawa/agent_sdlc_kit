package sdlc.guard;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.xml.sax.helpers.DefaultHandler;

import sdlc.check.SafeXml;
import sdlc.util.Fs;
import sdlc.util.Glob;
import sdlc.util.Json;

// An edit of package.json, package-lock.json or pom.xml by an edit tool, judged by what it changes. Only a change of a field that no
// tool runs, installs or loads anything by needs no question: of a pom.xml that is the project's own version. Whatever is not known
// for certain (a tool or an argument not listed here, text that is not in the file exactly once, a file that is no strict JSON or XML)
// stays a question.
final class Manifest {
    private static final String PACKAGE = "package.json", LOCK = "package-lock.json", POM = "pom.xml";
    // An allow list: a field that is not here asks. homepage (the address some builds load their scripts from) and repository (where some
    // release tools push to) are left out on purpose.
    private static final Set<String> TEXTS = Set.of("description", "keywords", "author", "contributors", "maintainers", "license", "bugs", "funding");
    // npm hands the version to scripts as a variable: only a plain version, no words of a shell
    private static final Pattern VERSION = Pattern.compile("[0-9]{1,9}\\.[0-9]{1,9}\\.[0-9]{1,9}(-[0-9A-Za-z.-]{1,60})?(\\+[0-9A-Za-z.-]{1,60})?");
    private static final Pattern POM_VERSION = Pattern.compile("[A-Za-z0-9]([A-Za-z0-9._-]{0,62}[A-Za-z0-9])?");
    private static final int LARGEST = 8 * 1024 * 1024;

    private static final Set<String> WHOLE = Set.of("Write", "create_file", "create"), PART = Set.of("Edit", "replace_string_in_file", "edit");
    private static final Set<String> FILE = Set.of("file_path", "filePath", "path"), TEXT = Set.of("content", "file_text"),
            OLD = Set.of("old_string", "oldString", "old_str"), NEW = Set.of("new_string", "newString", "new_str");
    private static final Pattern BLANK_END = Pattern.compile("[ \\t]+(\\n|$)");

    private static final Pattern HEADER = Pattern.compile("\\*\\*\\* (Update|Add|Delete) File: (.+)");

    private Manifest() {}

    static boolean harmless(Guard g, String path, String rel, String tool, Map<String, Object> args) {
        String name = Fs.fileName(rel);
        if (!name.equals(PACKAGE) && !name.equals(LOCK) && !name.equals(POM) || !Fs.fileName(path.replace('\\', '/')).equals(name)) return false;
        if (Glob.any(g.cfg.ownAsk(), rel)) return false; // a line of the team's own keeps its question
        try {
            // a name that is not a full path is read from the folder the shell is in; the tool may start elsewhere
            if (!Path.of(path).isAbsolute() && !g.folders.base().equals(g.root)) return false;
            String before = Fs.utf8(g.folders.resolve(path).normalize(), LARGEST);
            if (before == null) return false;
            before = before.replace("\r\n", "\n");
            String after = after(path, before, tool, args);
            if (after == null || after.length() > LARGEST) return false;
            if (name.equals(POM)) return versionOfPom(before, after);
            if (!blanksOfJson(before) || !blanksOfJson(after)) return false;
            Map<String, Object> was = Json.obj(Json.parseStrict(before)), is = Json.obj(Json.parseStrict(after));
            return name.equals(LOCK) ? versionOnly(was, is) : textsOnly(was, is, rel.equals(PACKAGE));
        } catch (Exception e) {
            return false;
        }
    }

    // The two texts are compared as they are written, so a change beside the version counts whatever XML makes of it: they differ only
    // between one <version> and its end tag. Then both are read as XML, and what stands there must be the project's own version.
    private static boolean versionOfPom(String before, String after) throws Exception {
        String open = "<version>", close = "</version>";
        int same = 0;
        while (same < before.length() && same < after.length() && before.charAt(same) == after.charAt(same)) same++;
        int from = before.lastIndexOf(open, same - open.length()) + open.length();
        if (from < open.length()) return false;
        int end = before.indexOf('<', from), newEnd = after.indexOf('<', from);
        if (end < 0 || newEnd < 0 || !before.startsWith(close, end) || !after.substring(newEnd).equals(before.substring(end))) return false;
        String was = before.substring(from, end), is = after.substring(from, newEnd);
        return !was.equals(is) && POM_VERSION.matcher(was).matches() && POM_VERSION.matcher(is).matches()
                && was.equals(projectVersion(before)) && is.equals(projectVersion(after));
    }

    // The text of /project/version, or null where the file does not say it in one way only. A DOCTYPE is refused, so no entity is read.
    private static String projectVersion(String pom) throws Exception {
        var builder = SafeXml.builder();
        builder.setErrorHandler(new DefaultHandler()); // it prints nothing
        Element project = builder.parse(new ByteArrayInputStream(pom.getBytes(StandardCharsets.UTF_8))).getDocumentElement(), found = null;
        if (!project.getTagName().equals("project")) return null;
        for (Node n = project.getFirstChild(); n != null; n = n.getNextSibling()) {
            // a prefix does not make it another element for every reader
            if (!(n instanceof Element e) || !e.getTagName().substring(e.getTagName().indexOf(':') + 1).equals("version")) continue;
            if (found != null) return null;
            found = e;
        }
        return found != null && found.getTagName().equals("version") ? found.getTextContent() : null;
    }

    // Json takes every blank of Unicode between two values, and npm only the four of JSON: a file with another one breaks every npm command.
    private static boolean blanksOfJson(String text) {
        boolean quoted = false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (quoted && c == '\\') i++;
            else if (c == '"') quoted = !quoted;
            else if (!quoted && (c < ' ' && c != '\t' && c != '\n' && c != '\r' || c > '~')) return false;
        }
        return true;
    }

    // The version of a package below the root counts for npm: in a workspace it decides whether npm links that folder or fetches the package.
    private static boolean textsOnly(Map<String, Object> was, Map<String, Object> is, boolean root) {
        Set<String> fields = new LinkedHashSet<>(was.keySet());
        fields.addAll(is.keySet());
        for (String field : fields) {
            if (was.containsKey(field) == is.containsKey(field) && same(was.get(field), is.get(field))) continue;
            if (!TEXTS.contains(field) && !(root && field.equals("version") && isVersion(is.get(field)))) return false;
        }
        return true;
    }

    // The project's own version stands twice in the lock file: at the top, and in the entry "" of packages. Nothing else may differ.
    private static boolean versionOnly(Map<String, Object> was, Map<String, Object> is) {
        return same(noVersion(was), noVersion(is));
    }

    private static Map<String, Object> noVersion(Map<String, Object> lock) {
        Map<String, Object> out = new LinkedHashMap<>(lock);
        out.computeIfPresent("version", (k, v) -> isVersion(v) ? "" : v);
        if (out.get("packages") instanceof Map<?, ?> packages && packages.get("") instanceof Map<?, ?>) {
            Map<String, Object> entries = new LinkedHashMap<>(Json.obj(packages)), own = new LinkedHashMap<>(Json.obj(packages.get("")));
            own.computeIfPresent("version", (k, v) -> isVersion(v) ? "" : v);
            entries.put("", own);
            out.put("packages", entries);
        }
        return out;
    }

    private static boolean isVersion(Object value) {
        return value instanceof String s && VERSION.matcher(s).matches();
    }

    // Written out as well: the order of a map's keys counts (exports), and equal maps do not show it.
    private static boolean same(Object a, Object b) {
        return java.util.Objects.equals(a, b) && Json.write(a).equals(Json.write(b));
    }

    // The file's text after the call, or null where it is not certain.
    private static String after(String path, String before, String tool, Map<String, Object> args) {
        if (tool.equals("apply_patch")) return args.keySet().equals(Set.of("command")) && args.get("command") instanceof String patch ? patched(path, before, patch) : null;
        if (tool.equals("MultiEdit")) return args.keySet().equals(Set.of("file_path", "edits")) && path.equals(args.get("file_path")) && args.get("edits") instanceof List<?> edits
                ? eachOf(path, before, edits) : null;
        String file = null, text = null, old = null, now = null;
        boolean all = false;
        for (Map.Entry<String, Object> e : args.entrySet()) {
            String key = e.getKey();
            if (key.equals("replace_all") && e.getValue() instanceof Boolean b) all = b;
            else if (!(e.getValue() instanceof String s)) return null;
            else if (FILE.contains(key) && file == null) file = s;
            else if (TEXT.contains(key) && text == null) text = s.replace("\r\n", "\n");
            else if (OLD.contains(key) && old == null) old = s.replace("\r\n", "\n");
            else if (NEW.contains(key) && now == null) now = s.replace("\r\n", "\n");
            else return null;
        }
        if (!path.equals(file)) return null;
        if (WHOLE.contains(tool)) return old == null && now == null && !all ? text : null;
        // Claude Code takes blanks at a line's end away before it writes: what it writes is then not what is read here.
        if (!PART.contains(tool) || text != null || old == null || old.isEmpty() || now == null || BLANK_END.matcher(now).find()) return null;
        int at = before.indexOf(old);
        if (at < 0 || !all && before.indexOf(old, at + 1) >= 0) return null;
        return all ? before.replace(old, now) : before.substring(0, at) + now + before.substring(at + old.length());
    }

    // MultiEdit makes its edits one after the other, each in the text the one before it left.
    private static String eachOf(String path, String before, List<?> edits) {
        String text = edits.isEmpty() ? null : before;
        for (Object edit : edits) {
            if (text == null || !(edit instanceof Map<?, ?> one) || one.containsKey("file_path")) return null;
            Map<String, Object> args = new HashMap<>(Json.obj(one));
            args.put("file_path", path);
            text = after(path, text, "Edit", args);
        }
        return text;
    }

    // A patch of Codex. Where it does not find a block as it is written, Codex takes one that is only like it, and it searches from the last
    // place on: so a block must stand in the file once, blanks aside, behind the one before it, under a bare @@.
    private static String patched(String path, String before, String patch) {
        List<String> lines = List.of(patch.replace("\r\n", "\n").strip().split("\n", -1));
        if (lines.size() < 3 || !lines.get(0).equals("*** Begin Patch") || !lines.get(lines.size() - 1).equals("*** End Patch")) return null;
        String name = Fs.fileName(path.replace('\\', '/')), kind = null;
        List<String> section = new ArrayList<>();
        int named = 0;
        boolean ours = false;
        for (String line : lines.subList(1, lines.size() - 1)) {
            if (line.strip().startsWith("***")) {
                Matcher m = HEADER.matcher(line);
                if (!m.matches()) return null; // a move, or a line that is not known here
                String file = m.group(2).strip();
                if (Fs.fileName(file.replace('\\', '/')).equals(name)) named++;
                ours = file.equals(path);
                if (ours) kind = m.group(1);
            } else if (ours) section.add(line);
        }
        if (named != 1 || kind == null) return null;
        return switch (kind) {
            case "Add" -> section.stream().allMatch(l -> l.startsWith("+")) ? text(section.stream().map(l -> l.substring(1)).toList()) : null;
            case "Update" -> updated(before, section);
            default -> null;
        };
    }

    private static String updated(String before, List<String> section) {
        List<String> file = List.of((before.endsWith("\n") ? before.substring(0, before.length() - 1) : before).split("\n", -1)), out = new ArrayList<>();
        int from = 0, i = 0;
        while (i < section.size()) {
            if (section.get(i).equals("@@")) i++;
            else if (i > 0) return null;
            List<String> old = new ArrayList<>(), now = new ArrayList<>();
            for (; i < section.size() && !section.get(i).startsWith("@@"); i++) {
                String line = section.get(i), rest = line.isEmpty() ? "" : line.substring(1);
                char sign = line.isEmpty() ? ' ' : line.charAt(0);
                if (" -+".indexOf(sign) < 0) return null;
                if (sign != '+') old.add(rest);
                if (sign != '-') now.add(rest);
            }
            int at = place(file, old);
            if (at < from) return null;
            out.addAll(file.subList(from, at));
            out.addAll(now);
            from = at + old.size();
        }
        out.addAll(file.subList(from, file.size()));
        return text(out);
    }

    // Where these lines stand in the file, or -1: not there, or a second place holds them too when blanks do not count.
    private static int place(List<String> file, List<String> block) {
        if (block.isEmpty()) return -1;
        List<String> bare = block.stream().map(String::strip).toList();
        int found = -1;
        for (int i = 0; i + block.size() <= file.size(); i++) {
            if (!file.subList(i, i + block.size()).stream().map(String::strip).toList().equals(bare)) continue;
            if (found >= 0) return -1;
            found = i;
        }
        return found >= 0 && file.subList(found, found + block.size()).equals(block) ? found : -1;
    }

    private static String text(List<String> lines) {
        return String.join("\n", lines) + "\n";
    }
}
