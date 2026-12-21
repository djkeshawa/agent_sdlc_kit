package sdlc.guard;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

public final class Folders {
    private final Path root;
    private final Path start;
    private Path cd;
    private final Set<Path> visited = new LinkedHashSet<>();

    Folders(Path root, Path start) {
        this.root = root;
        this.start = start;
    }

    Path base() {
        return cd != null ? cd : start != null ? start : root;
    }

    Path resolve(String word) {
        return base().resolve(word.replace('\\', '/'));
    }

    static Path existing(Path path) {
        while (path != null && !Files.exists(path, java.nio.file.LinkOption.NOFOLLOW_LINKS)) path = path.getParent();
        return path;
    }

    // Resolve only the existing prefix. A broken link in it must fail the temp-folder check.
    static Path real(Path absolute) throws IOException {
        Path prefix = existing(absolute);
        return prefix == null ? null : prefix.toRealPath().resolve(prefix.relativize(absolute)).normalize();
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

    void forgetLine() {
        cd = null;
        visited.clear();
    }
}
