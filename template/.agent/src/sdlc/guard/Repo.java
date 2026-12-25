package sdlc.guard;

import java.util.Set;

public interface Repo {
    String branch();

    boolean inHead(String rel);

    boolean changedSinceHead(String rel);

    String alias(String name);

    /** The files directly in a folder that are committed and the same on disk; a file left out may still be one of them. */
    default Set<String> committed(String folder) {
        return Set.of();
    }
}
