package sdlc.core;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import sdlc.util.Fs;
import sdlc.util.Proc;

public final class Git {
    private Git() {}

    public static String branch() {
        return branch(Ctx.root);
    }

    public static String branch(java.nio.file.Path root) {
        Proc p = Proc.run(root, "git", "symbolic-ref", "--short", "-q", "HEAD");
        if (p.ok()) return p.out().trim();
        for (String env : java.util.List.of("CHANGE_BRANCH", "GITHUB_HEAD_REF")) {
            String v = System.getenv(env);
            if (v != null && !v.isBlank()) return v.trim();
        }
        return "";
    }

    public static String head() {
        Proc p = Proc.run(Ctx.root, "git", "rev-parse", "HEAD");
        return p.ok() ? p.out().trim() : "";
    }

    public static String shortHead() {
        String h = head();
        return h.length() >= 7 ? h.substring(0, 7) : h;
    }

    public static String shortId(String id) {
        return id.substring(0, Math.min(12, id.length()));
    }

    // Read the original commits, trees and blobs even if the checkout has local replace refs.
    public static <T> T withoutReplacements(java.util.function.Supplier<T> read) {
        String key = "GIT_NO_REPLACE_OBJECTS";
        String previous = Proc.ENV.put(key, "1");
        try {
            return read.get();
        } finally {
            if (previous == null) Proc.ENV.remove(key);
            else Proc.ENV.put(key, previous);
        }
    }

    // Resolve only commits. A missing or ambiguous name has no commit id.
    public static String commitId(String ref) {
        Proc p = Proc.run(Ctx.root, "git", "rev-parse", "--verify", "-q", ref + "^{commit}");
        return p.ok() ? p.out().strip() : "";
    }

    /** When a commit was made; null if this copy does not have it. */
    public static java.time.Instant committed(String id) {
        if (!id.matches("[0-9a-f]{7,64}")) return null;
        Proc p = Proc.run(Ctx.root, "git", "show", "-s", "--format=%ct", id + "^{commit}");
        return p.ok() && p.out().strip().matches("\\d{1,12}") ? java.time.Instant.ofEpochSecond(Long.parseLong(p.out().strip())) : null;
    }

    public static boolean refExists(String ref) {
        return Proc.run(Ctx.root, "git", "rev-parse", "--verify", "-q", ref).ok();
    }

    // Only complete blobs are returned. Callers that expect an object can retry an omitted name individually.
    public record Blobs(int code, Map<String, String> texts) {}

    private static final Pattern OBJECT = Pattern.compile("([0-9a-f]{40}|[0-9a-f]{64}) (blob|tree|commit|tag) ([0-9]{1,9})");

    // Optional reads need room for both the process buffers and the decoded strings. Upgrade requires a
    // complete response and keeps the original process limit.
    private static final int PREFETCH = (int) Math.min(8L << 20, Runtime.getRuntime().maxMemory() / 16);

    public static int batchLimit() {
        return Math.min(PREFETCH, Proc.maxOutput);
    }

    public static Map<String, String> prefetch(Collection<String> objects) {
        return objectTexts(Ctx.root, objects, batchLimit(), "blob").texts();
    }

    public static Blobs blobs(Collection<String> objects) {
        return objectTexts(Ctx.root, objects, Proc.maxOutput, "blob");
    }

    // Consume each group before reading the next. An empty ref selects the index.
    public static void readFiles(Path root, String ref, List<String> files, BiConsumer<String, String> accept) {
        readObjects(root, files, file -> ref + ":" + file, object -> {
            Proc one = Proc.run(root, "git", "show", object);
            return one.ok() ? one.out() : null;
        }, accept);
    }

    // Each item gets its turn in input order. A null name needs no I/O. Only the caller knows how to retry a missing blob.
    public static <T> void readObjects(Path root, List<T> items, Function<T, String> name, Function<String, String> retry, BiConsumer<T, String> accept) {
        int limit = batchLimit();
        // Leave room for each size reply even under a low cap (64 hex, two spaces, commit, nine digits, LF).
        int group = Math.min(1024, Math.max(2, limit / 82));
        for (int start = 0; start < items.size(); start += group) {
            List<String> objects = items.subList(start, Math.min(start + group, items.size())).stream().map(name).toList();
            Blobs all = objectTexts(root, objects, limit, "blob");
            boolean split = all.code() == Proc.TOO_MUCH_OUTPUT && objects.size() > 1;
            int[] sizes = split ? responseSizes(root, objects, limit) : null;
            for (int i = 0; i < objects.size();) {
                Blobs part = all;
                int end = objects.size();
                if (sizes != null) {
                    end = i + 1;
                    int room = limit - sizes[i];
                    while (end < sizes.length && sizes[end] <= room) room -= sizes[end++];
                    if (sizes[i] <= limit) part = objectTexts(root, objects.subList(i, end), limit, "blob");
                }
                for (; i < end; i++) {
                    String object = objects.get(i);
                    String text = object == null ? null : part.texts().get(object);
                    accept.accept(items.get(start + i), text == null && object != null ? retry.apply(object) : text);
                }
            }
        }
    }

    // After an overflow, size the next groups from Git's headers. A large file can then be read on its own
    // without splitting up later small files. A pair always splits in two, so skip its size query.
    private static int[] responseSizes(Path root, List<String> objects, int limit) {
        int[] sizes = new int[objects.size()];
        Arrays.fill(sizes, sizes.length == 2 ? limit : limit + 1);
        if (sizes.length == 2) return sizes;
        String[] lines = batchCheck(root, objects);
        for (int i = 0; i < lines.length; i++) {
            Matcher m = OBJECT.matcher(lines[i]);
            if (objects.get(i) == null) sizes[i] = 0;
            else if (m.matches()) sizes[i] = lines[i].length() + 2 + Integer.parseInt(m.group(3));
        }
        return sizes;
    }

    // Preserve the order in which the caller would try rev-parse. Only skip a name on an explicit
    // "missing" response. An incomplete batch, unusual name or unexpected reply needs the original query.
    public static String firstCommit(List<String> refs) {
        List<String> names = refs.stream().map(ref -> ref + "^{commit}").toList();
        String[] lines = batchCheck(Ctx.root, names);
        for (int i = 0; i < names.size(); i++) {
            if (lines.length > 0) {
                if (lines[i].equals(names.get(i) + " missing")) continue;
                Matcher m = OBJECT.matcher(lines[i]);
                if (m.matches() && m.group(2).equals("commit")) return refs.get(i);
            }
            if (refExists(names.get(i))) return refs.get(i);
        }
        return null;
    }

    private static String[] batchCheck(Path root, List<String> objects) {
        StringBuilder input = new StringBuilder();
        for (String name : objects) input.append(batchName(name) ? name : "").append('\n');
        Proc info = Proc.runWithInput(root, input.toString(), 120, "git", "cat-file", "--batch-check");
        String[] lines = info.out().split("\n");
        return info.ok() && lines.length == objects.size() ? lines : new String[0];
    }

    // cat-file reads lines, strips a trailing CR and treats NUL as the end of a name.
    private static boolean batchName(String name) {
        return name != null && !name.endsWith("\r") && name.indexOf('\n') < 0 && name.indexOf('\0') < 0;
    }

    public static Map<String, String> commitTexts(Collection<String> commits) {
        return objectTexts(Ctx.root, commits, batchLimit(), "commit").texts();
    }

    private static Blobs objectTexts(Path root, Collection<String> objects, int limit, String type) {
        Set<String> names = new LinkedHashSet<>();
        for (String name : objects) if (batchName(name)) names.add(name);
        if (names.isEmpty()) return new Blobs(0, Map.of());
        byte[] input = (String.join("\n", names) + "\n").getBytes(StandardCharsets.UTF_8);
        Proc.Raw batch = Proc.raw(root, input, 120, limit, "git", "cat-file", "--batch");
        if (batch.code() != 0) return new Blobs(batch.code(), Map.of());
        byte[] bytes = batch.out();
        Map<String, String> texts = new HashMap<>();
        int at = 0;
        for (String name : names) {
            int end = at;
            while (end < bytes.length && bytes[end] != '\n') end++;
            if (end == bytes.length) break;
            String header = new String(bytes, at, end - at, StandardCharsets.UTF_8);
            at = end + 1;
            if (header.equals(name + " missing")) continue;
            Matcher m = OBJECT.matcher(header);
            if (!m.matches() || !name.contains(":") && !name.equals(m.group(1))) break;
            // Git counts bytes. Decode each payload separately, including when it is not valid UTF-8.
            int size = Integer.parseInt(m.group(3));
            if (size >= bytes.length - at || bytes[at + size] != '\n') break;
            if (m.group(2).equals(type)) texts.put(name, new String(bytes, at, size, StandardCharsets.UTF_8));
            at += size + 1;
        }
        return new Blobs(0, texts);
    }

    public static String base() {
        return Trusted.baseRef();
    }

    // With -z each entry is "XY name", and a rename or a copy is followed by the name it came from.
    // --ignore-submodules=none: work in a submodule counts whatever .gitmodules, which an agent can write, says of it.
    public static List<String> dirtyFiles() {
        List<String> out = new ArrayList<>();
        List<String> entries = Submodules.quiet(Ctx.root, () -> names("status", "--porcelain", "-z", "--untracked-files=all", "--ignore-submodules=none"));
        for (int i = 0; i < entries.size(); i++) {
            String e = entries.get(i);
            if (e.length() < 4) continue;
            out.add(e.substring(3));
            if ("RC".indexOf(e.charAt(0)) >= 0 || "RC".indexOf(e.charAt(1)) >= 0) i++;
        }
        return out;
    }

    public static Set<String> branchFiles() {
        Set<String> files = new LinkedHashSet<>(dirtyFiles());
        if (refExists(base())) files.addAll(names("diff", "--name-only", "-z", base() + "...HEAD"));
        return files;
    }

    // The names a git command lists with -z, as git holds their bytes: no quoting to undo, and bytes that are no UTF-8 read as GitQuote.name reads them.
    public static List<String> names(String... args) {
        return sdlc.util.GitQuote.names(raw(args).out());
    }

    // The same for a caller to whom no name is good news: where git gives no answer it throws, with the last line git said.
    public static List<String> namesOrFail(String... args) {
        Proc.Raw r = raw(args);
        if (r.code() != 0) throw new UsageException("git " + args[0] + " failed (exit " + r.code() + ": " + r.err().strip().replaceAll("(?s).*[\\r\\n]", "") + ")");
        return sdlc.util.GitQuote.names(r.out());
    }

    private static Proc.Raw raw(String... args) {
        String[] cmd = new String[args.length + 1];
        cmd[0] = "git";
        System.arraycopy(args, 0, cmd, 1, args.length);
        return Proc.raw(Ctx.root, null, 120, cmd);
    }

    // Keep the order of each diff. A type change is neither a normal edit nor a deletion.
    public record Changes(List<String> edited, List<String> all, List<String> remaining, List<String> deleted) {}

    public static Changes changes(String range) {
        Changes changes = byStatus(range, false);
        // The names alone may fit under the output limit even where the statuses did not.
        return changes != null ? changes : new Changes(changed("--diff-filter=ACMR", range), changed(range),
                changed("--diff-filter=d", range), changed("--diff-filter=D", range));
    }

    public static Changes stagedChanges() {
        return byStatus("--cached", true);
    }

    // Null on failure so the caller can ask for each list separately. The pre-commit hook marks invalid filename bytes.
    private static Changes byStatus(String range, boolean staged) {
        byte[] data = Proc.capture(Ctx.root, "git", "diff", "--name-status", "-z", "--no-renames", range);
        if (data == null) return null;
        List<String> all = new ArrayList<>(), edited = new ArrayList<>(), remaining = new ArrayList<>(), deleted = new ArrayList<>();
        for (int i = 0; i < data.length; i++) {
            byte status = data[i];
            while (i < data.length && data[i] != 0) i++;
            int start = ++i;
            while (i < data.length && data[i] != 0) i++;
            if (i >= data.length) return null;
            String path = staged ? sdlc.util.GitQuote.name(data, start, i - start) : new String(data, start, i - start, StandardCharsets.UTF_8);
            all.add(path);
            (status == 'D' ? deleted : remaining).add(path);
            if ("ACMR".indexOf(status) >= 0) edited.add(path);
        }
        return new Changes(edited, all, remaining, deleted);
    }

    public static List<String> changed(String... diffArgs) {
        String names = diff(List.of("git", "diff", "--name-only", "-z", "--no-renames"), diffArgs);
        List<String> out = new ArrayList<>();
        for (String s : names.split("\0")) if (!s.isEmpty()) out.add(s);
        return out;
    }

    // --text, --no-ext-diff, --no-textconv: a pull request's .gitattributes must not hide its lines.
    public static String patch(String... diffArgs) {
        return diff(List.of("git", "-c", "core.quotePath=false", "diff", "--unified=0", "--no-color", "--no-ext-diff", "--no-textconv", "--text", "--no-renames"), diffArgs);
    }

    private static String diff(List<String> prefix, String[] args) {
        List<String> cmd = new ArrayList<>(prefix);
        cmd.addAll(List.of(args));
        Proc p = Proc.run(Ctx.root, cmd.toArray(new String[0]));
        if (!p.ok()) throw new UsageException("git diff failed (" + p.err().strip() + ")");
        return p.out();
    }

    public static List<String> lines(String text) {
        List<String> out = new ArrayList<>();
        for (String s : text.split("\n")) if (!s.isBlank()) out.add(s.trim());
        return out;
    }

    public record Patch(Map<String, List<String>> added, Map<String, List<String>> removed) {}

    public static Patch changedLines(String diff) {
        return changedLines(diff, new LinkedHashMap<>(), new LinkedHashMap<>());
    }

    // Hooks that need only additions should not retain deleted file contents.
    public static Map<String, List<String>> addedLines(String diff) {
        return changedLines(diff, new LinkedHashMap<>(), null).added();
    }

    public static Map<String, List<String>> removedLines(String diff) {
        return changedLines(diff, null, new LinkedHashMap<>()).removed();
    }

    // Inside a hunk, "+++ " and "--- " are content. Read headers only before the first hunk.
    private static Patch changedLines(String diff, Map<String, List<String>> added, Map<String, List<String>> removed) {
        List<String> plus = null, minus = null;
        boolean inHunk = false;
        for (int at = 0, end; at < diff.length(); at = end + 1) {
            end = Fs.lineEnd(diff, at);
            if (diff.startsWith("diff --git ", at)) {
                inHunk = false;
                plus = minus = null;
            } else if (diff.startsWith("@@ ", at)) {
                inHunk = true;
            } else if (!inHunk) {
                if (added != null && diff.startsWith("+++ ", at)) plus = fileLines(added, diff.substring(at + 4, end));
                if (removed != null && diff.startsWith("--- ", at)) minus = fileLines(removed, diff.substring(at + 4, end));
            } else if (plus != null && diff.startsWith("+", at)) plus.add(diff.substring(at + 1, end));
            else if (minus != null && diff.startsWith("-", at)) minus.add(diff.substring(at + 1, end));
        }
        return new Patch(added, removed);
    }

    private static List<String> fileLines(Map<String, List<String>> lines, String header) {
        String name = unquote(header.trim());
        if (name.equals("/dev/null")) return null;
        if (name.startsWith("a/") || name.startsWith("b/")) name = name.substring(2);
        return lines.computeIfAbsent(name, k -> new ArrayList<>());
    }

    // core.quotePath=false: this line reader only unescapes tab, newline, return and literal characters.
    private static String unquote(String name) {
        int end = name.length() - 1;
        if (end < 1 || !name.startsWith("\"") || !name.endsWith("\"")) return name;
        StringBuilder out = new StringBuilder(end);
        for (int i = 1; i < end; i++) {
            char c = name.charAt(i);
            if (c == '\\' && i + 1 < end) c = switch (name.charAt(++i)) {
                case 't' -> '\t';
                case 'n' -> '\n';
                case 'r' -> '\r';
                default -> name.charAt(i);
            };
            out.append(c);
        }
        return out.toString();
    }
}
