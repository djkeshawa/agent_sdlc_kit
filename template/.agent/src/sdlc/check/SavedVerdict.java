package sdlc.check;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import sdlc.check.MandateVerdict.Line;
import sdlc.check.MandateVerdict.State;
import sdlc.core.Ctx;
import sdlc.core.UsageException;
import sdlc.mandate.Mandate;
import sdlc.mandate.SelfApproval;
import sdlc.util.Fs;
import sdlc.util.Json;

// The verdict of check --mandate as data, for a tool that shows it later (docs/10-mandate.md, "The saved verdict"): one JSON line per check, beside the
// approvals in the git folder, so it is in no commit and no clone. The details of a line stay out: they can quote what a test printed.
// Any program of this user can write there, the change's own tests too: it says what a check found on this machine and is no proof to anybody else.
final class SavedVerdict {
    static final String FILE = "mandate-verdicts.jsonl";

    private final Map<String, Object> record = new LinkedHashMap<>();
    private final Map<String, Map<String, Object>> obligations = new LinkedHashMap<>();

    SavedVerdict(Mandate mandate, String blob, Change change, MandateVerdict.Result result) {
        record.put("verdict", "v0");
        record.put("id", mandate.id());
        record.put("blob", blob);
        record.put("base", change.base);
        record.put("tree", change.head);
        record.put("scope", result.scope());
        // judge() gives the lines in this order, the fourth only where the mandate says what must stay true
        List<String> names = new ArrayList<>(List.of("locked_tests", "build_unchanged", "scenarios", "must_stay_true", "witness"));
        if (mandate.mustStayTrue().isEmpty()) names.remove("must_stay_true");
        for (int i = 0; i < names.size(); i++) {
            Line line = result.lines().get(i);
            put(names.get(i), line.what(), line.state());
        }
        if (result.unresolved() != null) put("approval_concern", "a named test covers how the approver said this fails", State.UNKNOWN);
    }

    void acceptance(State state) {
        put("acceptance", "the reviewer's tests all ran and passed", state);
    }

    private void put(String name, String what, State state) {
        Map<String, Object> obligation = new LinkedHashMap<>();
        obligation.put("name", name);
        obligation.put("state", state.word);
        obligation.put("what", what);
        obligations.put(name, obligation);
    }

    // Adds the line and returns the exit code it was given: a record that cannot be written changes nothing about the verdict.
    int save(int exit) {
        record.put("exit", exit);
        record.put("at", Instant.now().truncatedTo(ChronoUnit.SECONDS).toString());
        record.put("obligations", new ArrayList<>(obligations.values()));
        try {
            Path file = SelfApproval.store(Ctx.root).resolveSibling(FILE);
            Fs.makeParent(file);
            // one write, so that the lines of two checks at the same time do not mix
            Files.writeString(file, (cutOff(file) ? "\n" : "") + Json.write(record) + "\n", StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException | UsageException e) {
            System.err.println("[sdlc] the verdict stands as printed, but it could not be saved (" + e.getClass().getSimpleName() + ": " + e.getMessage() + ")");
        }
        return exit;
    }

    // Whether the last line has no end, as when the disk was full: the next one would be lost with it.
    private static boolean cutOff(Path file) throws IOException {
        if (!Files.exists(file) || Files.size(file) == 0) return false;
        try (RandomAccessFile in = new RandomAccessFile(file.toFile(), "r")) {
            in.seek(in.length() - 1);
            return in.read() != '\n';
        }
    }
}
