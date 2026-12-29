package sdlc.guard;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

public final class Folders {
    private static final char PRIVATE = 0xE000;
    private final Path root;
    private final Path start;
    private Path cd;
    private final Set<Path> visited = new LinkedHashSet<>();
    // What the commands of the line write, and the links they make (name to where it leads): none of it is there yet when the guard
    // looks. The command that is being read waits in the second set of each until it has been judged.
    private final Set<String> written = new LinkedHashSet<>(), writing = new LinkedHashSet<>();
    private final Map<Path, Path> links = new LinkedHashMap<>(), linking = new LinkedHashMap<>();
    // names the line has removed or moved away, and those of them that nothing has made again since
    private final Set<Path> taken = new LinkedHashSet<>(), gone = new LinkedHashSet<>(), taking = new LinkedHashSet<>(), making = new LinkedHashSet<>();
    private final Set<Path> folded = new LinkedHashSet<>(); // names a plain mkdir of the command makes a folder
    private final Map<Path, Path> freed = new LinkedHashMap<>(); // the links that were at such names
    private boolean unseen; // a program of the command may make what its words do not show
    private boolean byWords, leftWords;

    Folders(Path root, Path start) {
        this.root = root;
        this.start = start;
    }

    Path base() {
        return cd != null ? cd : start != null ? start : root;
    }

    Path resolve(String word) {
        return physical(asWritten(word));
    }

    // As the words read, before any link is followed: bash's cd goes this way, and a tool may.
    Path asWritten(String word) {
        return base().resolve(word.replace('\\', '/'));
    }

    // The system follows a link before it goes up by a ".." behind it, so LINK/../x lies beside the place the link leads to, not
    // beside LINK. Where that is another place than the words name, it is the one judged.
    Path physical(Path path) {
        if (byWords || path.getRoot() == null || !path.toString().contains("..")) return path;
        try {
            Path led = walk(path.getRoot(), path, new int[] {40});
            if (led.equals(walk(path.getRoot(), path.normalize(), new int[] {40}))) return path;
            leftWords = true;
            return led;
        } catch (IOException e) {
            return path;
        }
    }

    // True where a path was judged by a place that its words do not name.
    public boolean leftTheWords() {
        return leftWords;
    }

    // For the other judgement: every path goes by its words, as for a program that joins them as text.
    public void goByWords() {
        byWords = true;
    }

    void willTake(Path name) {
        taking.add(name);
    }

    void willMake(Path name) {
        making.add(name);
    }

    void willMakeUnseen() {
        unseen = true;
    }

    void willMakeFolder(Path name) {
        folded.add(name);
    }

    // Nothing has made the name again since the line removed it, so ln may make the name itself, not an entry of a folder.
    boolean gone(Path name) {
        return gone.contains(name);
    }

    // The line removed the name, and no link of the line's own is there: what makes it, makes it in the folder it lies in.
    boolean tookAway(Path name) {
        return taken.contains(name) && !links.containsKey(name);
    }

    // What follows may run although a mkdir before it failed: the link that had the name may then still be there.
    void chainEnds() {
        freed.forEach(links::putIfAbsent);
        freed.clear();
    }

    // Name by name, as the system does it: a link, one the line makes too, is followed where it is met, and only then ".." goes up.
    // A path into the project starts at the project's folder: a link above that one is the system's own, /var on macOS. Links that
    // go round are followed 40 times, as far as the system goes.
    private Path walk(Path at, Path path, int[] left) throws IOException {
        boolean inside = path.getRoot() != null && path.startsWith(root);
        if (path.getRoot() != null) at = inside ? root : at.resolve(path.getRoot());
        for (int i = inside ? root.getNameCount() : 0; i < path.getNameCount(); i++) {
            String name = path.getName(i).toString();
            Path next = at.resolve(path.getName(i));
            if (name.equals("..")) at = at.getParent() == null ? at : at.getParent();
            else if (!name.equals(".")) {
                Path to = links.get(next);
                if (to == null && Files.isSymbolicLink(next)) to = Files.readSymbolicLink(next);
                at = to == null || left[0]-- <= 0 ? next : walk(at, to, left);
            }
        }
        return at;
    }

    // The path of a word that this system may have no path for: Windows takes no * < > | ? " in a name and no space at its end. No file
    // has such a name, so a name that no file has either stands for it, and the check goes on.
    Path standIn(String word) {
        try {
            return resolve(word);
        } catch (java.nio.file.InvalidPathException e) {
            return resolve(valid(word));
        }
    }

    private static final Pattern NO_NAME = Pattern.compile("[\\x00-\\x1f<>\"|?*]|(?<!^[A-Za-z]):| (?= *(?:[/\\\\]|$))");

    // Each sign Windows refuses becomes a letter of Unicode's private area, and `typed` gives it back.
    public static String valid(String word) {
        return NO_NAME.matcher(word).replaceAll(m -> String.valueOf((char) (PRIVATE + m.group().charAt(0))));
    }

    public static String typed(String valid) {
        StringBuilder out = new StringBuilder();
        for (char c : valid.toCharArray()) out.append(c >= PRIVATE && c < PRIVATE + 128 ? (char) (c - PRIVATE) : c);
        return out.toString();
    }

    static Path existing(Path path) {
        while (path != null && !Files.exists(path, java.nio.file.LinkOption.NOFOLLOW_LINKS)) path = path.getParent();
        return path;
    }

    // Resolve only the existing prefix. A broken link in it must fail the temp-folder check.
    static Path real(Path absolute) throws IOException {
        for (int left = 20; ; left--) {
            Path prefix = existing(absolute);
            try {
                return prefix == null ? null : prefix.toRealPath().resolve(prefix.relativize(absolute)).normalize();
            } catch (java.nio.file.NoSuchFileException e) { // another program removed it since it was found: look again from the folder above
                if (left == 0) throw e;
            }
        }
    }

    public List<Path> bases() {
        if (cd == null && start == null && visited.isEmpty()) return new ArrayList<>(List.of(root));
        Set<Path> out = new LinkedHashSet<>();
        out.add(base());
        out.add(root);
        if (start != null) out.add(start);
        out.addAll(visited);
        return new ArrayList<>(out);
    }

    public Path cd() {
        return cd;
    }

    void enter(Path to) {
        cd = to;
        visited.add(to);
    }

    void returnTo(Path earlier) {
        cd = earlier;
    }

    void willWrite(List<String> files) {
        writing.addAll(files);
    }

    void willLink(Path name, Path to) {
        linking.put(name, to);
    }

    // The next command sees what this one made.
    void ran() {
        written.addAll(writing);
        links.putAll(linking);
        if (unseen) gone.clear();
        else gone.removeIf(name -> making.stream().anyMatch(made -> made.startsWith(name)));
        gone.addAll(taking);
        taken.addAll(taking);
        for (Path name : folded) {
            Path to = links.remove(name);
            if (to != null) freed.put(name, to);
        }
        writing.clear();
        linking.clear();
        clearCommand();
    }

    private void clearCommand() {
        taking.clear();
        making.clear();
        folded.clear();
        unseen = false;
    }

    boolean writes(List<String> files) {
        return files.stream().anyMatch(written::contains);
    }

    Map<Path, Path> links() {
        return links;
    }

    void forgetWrites() {
        written.clear();
        writing.clear();
        links.clear();
        linking.clear();
        taken.clear();
        gone.clear();
        freed.clear();
        clearCommand();
    }

    void forgetLine() {
        cd = null;
        visited.clear();
        forgetWrites();
    }
}
