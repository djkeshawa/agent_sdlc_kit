package sdlc.lesson;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;

import sdlc.core.Ctx;
import sdlc.core.UsageException;
import sdlc.lesson.CodePattern.Hit;
import sdlc.lesson.Fix.Place;
import sdlc.lesson.Lesson.Finder;
import sdlc.util.Proc;

// The code as it is on disk.
final class Places {
    private Places() {}

    // Where each check finds something today, one list per finder: in the files git tracks or would add.
    static List<List<Place>> today(List<Finder> finders) {
        Proc p = Proc.run(Ctx.root, "git", "ls-files", "-z", "--cached", "--others", "--exclude-standard", "--deduplicate");
        if (!p.ok()) throw new UsageException("git ls-files failed: " + p.err().strip());
        List<List<Place>> found = new ArrayList<>();
        for (int i = 0; i < finders.size(); i++) found.add(new ArrayList<>());
        for (String path : new TreeSet<>(List.of(p.out().split("\0")))) {
            if (path.isEmpty() || finders.stream().noneMatch(f -> f.watches(path))) continue;
            String text = read(path);
            for (int i = 0; text != null && i < finders.size(); i++) {
                if (finders.get(i).watches(path)) for (Hit h : finders.get(i).hits(path, text)) found.get(i).add(new Place(path, h));
            }
        }
        return found;
    }

    // "" where there is no file; null for what is no plain file of text, or a very large one.
    static String read(String path) {
        try {
            Path file = Ctx.root.resolve(path);
            if (Files.notExists(file, LinkOption.NOFOLLOW_LINKS)) return "";
            if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || Files.size(file) > Fix.MAX_CHARS) return null;
            return Fix.usable(new String(Files.readAllBytes(file), StandardCharsets.UTF_8));
        } catch (IOException | java.nio.file.InvalidPathException e) {
            return null;
        }
    }
}
