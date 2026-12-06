package sdlc.cli;

import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;

import sdlc.core.Ctx;
import sdlc.core.UsageException;

// config apply, setup and upgrade read their sources and write their copies only as files of the repository itself. A link in
// .github could bring .agent/local.env or a file from outside into a copy that is committed; a link in .claude, .codex or .agents
// could carry the copies out of the repository, or write over the file it leads to.
final class Links {
    private Links() {}

    // The path, and each folder between the repository's root and it, is not a link. Checked without following one.
    static Path none(Path p) {
        Path at = Ctx.root;
        for (Path part : Ctx.root.relativize(p)) {
            at = at.resolve(part);
            if (Files.isSymbolicLink(at)) throw new UsageException(AgentTools.shown(rel(at)) + " is a link: the kit reads its sources and writes its copies only as"
                    + " files of the repository itself, not through a link. Nothing was written.");
        }
        return p;
    }

    // A file the kit writes: no link on the way to it, each folder on the way a folder, and the file a file where it exists already.
    static Path target(Path p) {
        none(p);
        Path rel = Ctx.root.relativize(p);
        Path at = Ctx.root;
        for (int i = 0; i < rel.getNameCount(); i++) {
            at = at.resolve(rel.getName(i));
            if (!Files.exists(at, LinkOption.NOFOLLOW_LINKS)) break;
            boolean last = i == rel.getNameCount() - 1;
            if (last ? !Files.isRegularFile(at, LinkOption.NOFOLLOW_LINKS) : !Files.isDirectory(at, LinkOption.NOFOLLOW_LINKS))
                throw new UsageException(AgentTools.shown(rel(at)) + (last ? " is not a file (a folder?), where the kit writes one" : " is not a folder, where the kit writes into one")
                        + ": move it away. Nothing was written.");
        }
        return p;
    }

    static String rel(Path p) {
        return Ctx.root.relativize(p).toString().replace('\\', '/');
    }
}
