package sdlc.cli;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import sdlc.util.Json;

// What Claude Code's transcript of a session holds: the program's version, the models and the shell commands called. The format is no
// promised interface, so whatever is not as expected is left out as not known, and a commit never waits long for it.
public final class Transcript {
    private Transcript() {}

    static final long MOST = 32L << 20;
    private static final long MILLIS = 500;
    // the entry of a model's own answer, as Claude Code writes JSON: without blanks
    private static final String ASSISTANT = "\"type\":\"assistant\"";
    // Only a plain version number and the public name of a Claude model reach a commit message: a name a company gives its own
    // model, or the id of its cloud account, does not have this form, and reads "other model".
    private static final Pattern VERSION = Pattern.compile("[0-9]{1,4}(\\.[0-9]{1,6}){1,3}"),
            MODEL = Pattern.compile("claude-(3(-[57])?-(opus|sonnet|haiku)|(opus|sonnet|haiku|fable)-[0-9]{1,2}(-[0-9]{1,2})?)(-[0-9]{8})?(\\[1m\\])?");

    /**
     * version: null where not known; models: empty where not known; commands: -1 where not known; ran: of the calls asked for, which ran
     * and which were turned down, without those it does not say.
     */
    public record Facts(String version, List<String> models, int commands, Map<String, Boolean> ran) {}

    static final Facts UNKNOWN = new Facts(null, List.of(), -1, Map.of());

    static Facts read(String main, List<String> calls) {
        return read(main, calls, MILLIS);
    }

    public static Facts read(String main, long millis) {
        return read(main, List.of(), millis);
    }

    private static Facts read(String main, List<String> calls, long millis) {
        try {
            return scan(files(Path.of(main)), calls, System.nanoTime() + millis * 1_000_000);
        } catch (IOException | RuntimeException | StackOverflowError | OutOfMemoryError e) {
            return UNKNOWN;
        }
    }

    // The session's own file, and one for each subagent beside it.
    private static List<Path> files(Path main) throws IOException {
        List<Path> out = new ArrayList<>(List.of(main));
        Path name = main.getFileName();
        if (name == null) return out;
        Path agents = main.resolveSibling(name.toString().replaceFirst("\\.jsonl$", "")).resolve("subagents");
        if (Files.isDirectory(agents)) {
            try (Stream<Path> s = Files.list(agents)) {
                s.filter(p -> p.toString().endsWith(".jsonl")).sorted().forEach(out::add);
            } catch (UncheckedIOException e) {
                throw e.getCause();
            }
        }
        return out;
    }

    private static Facts scan(List<Path> files, List<String> asked, long deadline) throws IOException {
        long size = 0;
        for (Path f : files) {
            if (!Files.isRegularFile(f)) return UNKNOWN; // a pipe or a device would never end
            size += Files.size(f);
        }
        if (size > MOST) return UNKNOWN;
        Found found = new Found();
        for (Path f : files) {
            try (InputStream in = Files.newInputStream(f)) {
                // in pieces that end with a line: the whole of a long session at once costs much more to read
                byte[] piece = new byte[1 << 20];
                for (int have = 0, read = 0; read >= 0;) {
                    if (have == piece.length) piece = Arrays.copyOf(piece, 2 * have);
                    read = in.read(piece, have, piece.length - have);
                    int total = have + Math.max(read, 0), lines = total;
                    while (read >= 0 && lines > 0 && piece[lines - 1] != '\n') lines--;
                    if (!found.take(piece, lines, asked, deadline)) return UNKNOWN;
                    have = total - lines;
                    System.arraycopy(piece, lines, piece, 0, have);
                }
            }
        }
        // The commit itself is a command, so none found means that they are not understood: 0 would be a guess.
        return new Facts(found.version, List.copyOf(found.models), found.calls.isEmpty() || found.broken ? -1 : found.calls.size(), found.ran);
    }

    private static final class Found {
        String version;
        boolean broken;
        final Set<String> models = new LinkedHashSet<>(), calls = new LinkedHashSet<>();
        final Map<String, Boolean> ran = new HashMap<>();

        // The entries in the first length bytes, which are whole lines except where the file ends; false once the deadline has passed.
        boolean take(byte[] bytes, int length, List<String> asked, long deadline) {
            if (System.nanoTime() - deadline >= 0) return false;
            // one byte, one char: the search for the entries then takes few milliseconds, and only the lines found are decoded
            String text = new String(bytes, 0, length, StandardCharsets.ISO_8859_1);
            for (int at = text.indexOf(ASSISTANT), end; at >= 0; at = text.indexOf(ASSISTANT, end)) {
                int start = text.lastIndexOf('\n', at) + 1;
                end = text.indexOf('\n', at) < 0 ? text.length() : text.indexOf('\n', at);
                if (System.nanoTime() - deadline >= 0) return false;
                Object entry;
                try {
                    entry = Json.parse(new String(bytes, start, end - start, StandardCharsets.UTF_8).strip());
                } catch (RuntimeException e) {
                    if (end < text.length()) broken = true; // the last line may be half written
                    continue;
                }
                if (!(entry instanceof Map<?, ?> m) || !"assistant".equals(m.get("type")) || !(m.get("message") instanceof Map<?, ?> said)
                        || !(said.get("content") instanceof List<?> content)) continue;
                String model = said.get("model") instanceof String s ? s : "";
                if (model.startsWith("<")) continue; // <synthetic>: a line of the program, not of a model
                if (!model.isEmpty()) models.add(MODEL.matcher(model).matches() ? model : "other model");
                if (m.get("version") instanceof String v && VERSION.matcher(v).matches()) version = v;
                for (Object part : content) {
                    if (part instanceof Map<?, ?> p && "tool_use".equals(p.get("type")) && ("Bash".equals(p.get("name")) || "PowerShell".equals(p.get("name")))) {
                        calls.add(p.get("id") instanceof String id ? id : "without an id " + calls.size());
                    }
                }
            }
            for (String call : asked) results(bytes, text, call);
            return true;
        }

        private void results(byte[] bytes, String text, String call) {
            String mark = "\"tool_use_id\":\"" + call + "\"";
            for (int at = text.indexOf(mark), end; at >= 0; at = text.indexOf(mark, end)) {
                int start = text.lastIndexOf('\n', at) + 1;
                end = text.indexOf('\n', at) < 0 ? text.length() : text.indexOf('\n', at);
                Object entry;
                try {
                    entry = Json.parse(new String(bytes, start, end - start, StandardCharsets.UTF_8).strip());
                } catch (RuntimeException e) {
                    continue;
                }
                if (!(entry instanceof Map<?, ?> m) || !"user".equals(m.get("type")) || !(m.get("message") instanceof Map<?, ?> said)
                        || !(said.get("content") instanceof List<?> content)) continue;
                for (Object part : content) {
                    if (part instanceof Map<?, ?> p && "tool_result".equals(p.get("type")) && call.equals(p.get("tool_use_id"))) {
                        Boolean one = ran(m, p);
                        if (one != null) ran.put(call, one);
                    }
                }
            }
        }

        // Whether the call of this result ran; null where it does not say. A command that ran and failed is one that ran.
        private static Boolean ran(Map<?, ?> entry, Map<?, ?> result) {
            Object denial = entry.get("toolDenialKind");
            if (denial != null) return "interrupted".equals(denial) ? null : false;
            if (!Boolean.TRUE.equals(result.get("is_error"))) return true;
            String said = String.valueOf(result.get("content")), kept = String.valueOf(entry.get("toolUseResult"));
            if (said.startsWith("The user doesn't want to proceed") || said.startsWith("Needs human approval") || kept.equals("User rejected tool use")) return false;
            return said.startsWith("Exit code ") || kept.startsWith("Error: Exit code") ? true : null;
        }
    }
}
