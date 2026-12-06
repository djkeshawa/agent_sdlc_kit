package sdlc.cli;

import java.nio.file.Files;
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

    static String rel(Path p) {
        return Ctx.root.relativize(p).toString().replace('\\', '/');
    }
}
