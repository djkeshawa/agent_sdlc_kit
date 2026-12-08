package sdlc.workflow;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;

import sdlc.core.Ctx;
import sdlc.core.Git;
import sdlc.core.Store;
import sdlc.core.UsageException;
import sdlc.core.Work;
import sdlc.guard.EnvRules;
import sdlc.util.GitQuote;
import sdlc.util.Glob;
import sdlc.util.Proc;

public final class Verify {
    private static final List<String> IGNORE = List.of(".sdlc/**", ".agent/.build/**", "**/target/**", "**/build/**", "**/.gradle/**", "**/out/**",
            "**/node_modules/**", "**/dist/**", "**/coverage/**", "**/.next/**", ".idea/**", "**/*.log", "**/*.iml");
    private static final java.nio.charset.Charset NAMES = names();
    public static volatile int gitSeconds = 120;

    private Verify() {}

    public static int run() {
        String cmd = Ctx.cfg.verifyCommand();
        if (cmd.isBlank()) throw new UsageException("build.verify is not set in .agent/sdlc.yml");
        for (Map.Entry<String, String> e : System.getenv().entrySet()) {
            String problem = EnvRules.buildEnvProblem(Ctx.cfg, e.getKey(), e.getValue());
            if (problem != null) {
                System.err.println("[sdlc] VERIFY REFUSED: " + problem + " Unset " + e.getKey() + " and run verify again.");
                return 1;
            }
        }
        List<String> broken = sdlc.core.Locks.broken(Ctx.root);
        if (!broken.isEmpty()) {
            System.err.println("[sdlc] VERIFY REFUSED: locked acceptance tests changed: " + broken + ". Restore them (git checkout -- <file>); QE changes and re-locks a wrong test.");
            return 1;
        }
        String before = fingerprint();
        System.out.println("[sdlc] running: " + cmd);
        int code = Proc.shell(Ctx.root, cmd);
        if (code == 0) {
            if (!fingerprint().equals(before)) {
                System.err.println("[sdlc] files changed while the build ran; run verify again.");
                return 1;
            }
            String mutation = Ctx.cfg.str("build.mutation");
            if (!mutation.isBlank()) {
                System.out.println("[sdlc] running mutation tests: " + mutation);
                int m = Proc.shell(Ctx.root, mutation);
                if (m != 0) {
                    System.err.println("[sdlc] VERIFY FAILED: mutation tests (exit " + m + "): changed code has mutants no test kills. Add assertions that would notice the code breaking.");
                    Store.log("verify", Store.map("exit", m, "step", "mutation", "commit", Git.shortHead(), "story", Work.currentStory()));
                    return 1;
                }
            }
            Store.write(Ctx.work("verify.json"), Store.map("fingerprint", before, "at", Instant.now().toString(), "commit", Git.head(), "command", cmd));
            System.out.println("[sdlc] VERIFY PASSED for the current files.");
        } else {
            System.err.println("[sdlc] VERIFY FAILED (exit " + code + "). Fix the failures above.");
        }
        Store.log("verify", Store.map("exit", code, "commit", Git.shortHead(), "story", Work.currentStory()));
        return code;
    }

    public static boolean current() {
        return fingerprint().equals(String.valueOf(Store.read(Ctx.work("verify.json")).get("fingerprint")));
    }

    // The files the build reads, as git would store them, read afresh each time: git puts every one of them into a new index
    // (--info-only stores no object) of a git folder of our own, and the print is the mode, hash and name that index then holds. That
    // folder's config and info/attributes are ours, and git reads no config of the user or the system, so no setting (stat trust, a
    // filter, autocrlf, ident, file mode, excludes) changes what is read; only .gitignore files leave a file out. Java keeps every name as git's bytes. git takes a link as
    // the name it points to and refuses a FIFO, a socket or a device unopened; a file it cannot read gets a fixed mark. A file that
    // git will not take (beyond a link to a folder, or a name such as .Git/x) is hashed through the link by git hash-object.
    // On any other failure no print matches: no build counts as current for files git did not see.
    public static String fingerprint() {
        Path own = null;
        try {
            own = Files.createTempDirectory("sdlc-verify-git");
            return print(own);
        } catch (IOException | RuntimeException e) {
            return unknown("the fingerprint could not be made (" + e + ")");
        } finally {
            if (own != null) remove(own);
        }
    }

    private static String print(Path own) throws IOException {
        List<String> ignore = new ArrayList<>(IGNORE);
        ignore.addAll(Ctx.cfg.list("verify.ignore"));
        Files.createDirectories(own.resolve("objects"));
        Files.createDirectories(own.resolve("refs"));
        Files.createDirectories(own.resolve("info"));
        Files.writeString(own.resolve("HEAD"), "ref: refs/heads/fingerprint\n");
        Files.writeString(own.resolve("config"), OWN_CONFIG);
        Files.writeString(own.resolve("info/attributes"), "* -text -eol -crlf -filter -ident -working-tree-encoding\n");
        Map<String, String> real = env(Map.of("GIT_INDEX_FILE", ""));
        Map<String, String> mine = env(Map.of("GIT_DIR", own.toString(), "GIT_INDEX_FILE", own.resolve("index").toString(), "GIT_WORK_TREE", "",
                "GIT_COMMON_DIR", "", "GIT_OBJECT_DIRECTORY", "", "GIT_ALTERNATE_OBJECT_DIRECTORIES", "", "GIT_ATTR_SOURCE", "", "GIT_CONFIG_NOSYSTEM", "1",
                "GIT_ATTR_NOSYSTEM", "1"));
        mine.put("LC_ALL", "C");
        mine.put("LANGUAGE", "");
        mine.put("HOME", own.toString());
        mine.put("XDG_CONFIG_HOME", own.toString());
        String inside = own.startsWith(Ctx.root) ? Ctx.root.relativize(own).toString().replace('\\', '/') + "/" : null;
        TreeSet<byte[]> names = new TreeSet<>(Arrays::compareUnsigned);
        Proc.Raw tracked = git(real, null, "ls-files", "-z", "-s");
        if (tracked.code() != 0) return unknown("git ls-files failed (exit " + tracked.code() + ")");
        for (byte[] entry : split(tracked.out())) {
            int tab = indexOf(entry, (byte) '\t', 0);
            if (tab < 0 || startsWith(entry, 0, "160000 ")) continue;
            byte[] name = Arrays.copyOfRange(entry, tab + 1, entry.length);
            if (!Glob.any(ignore, GitQuote.name(name))) names.add(name);
        }
        Proc.Raw all = git(mine, null, "ls-files", "-z", "-o", "--exclude-per-directory=.gitignore");
        if (all.code() != 0) return unknown("git ls-files failed (exit " + all.code() + ")");
        for (byte[] name : split(all.out())) {
            String text = GitQuote.name(name);
            if (name[name.length - 1] != '/' && !Glob.any(ignore, text) && (inside == null || !text.startsWith(inside))) names.add(name);
        }
        TreeMap<byte[], String> lines = new TreeMap<>(Arrays::compareUnsigned);
        List<byte[]> pass = new ArrayList<>();
        List<byte[]> side = new ArrayList<>();
        Map<String, Boolean> links = new HashMap<>();
        for (byte[] name : names) {
            String kind = kind(name, links);
            if (kind == null) pass.add(name);
            else if (kind.equals("side")) side.add(name);
            else if (!kind.equals("gone")) lines.put(name, kind);
        }
        for (int stops = 0;; stops++) {
            Proc.Raw r = update(mine, pass, "--add", "--remove", "--info-only", "--verbose");
            boolean[] said = said(r.out(), pass);
            int last = -1;
            for (int k = 0; k < said.length; k++) if (said[k]) last = k;
            if (r.code() != 0 && (r.code() != 128 || stops == MAX_STOPS || last + 1 >= pass.size())) {
                return unknown("git update-index failed (exit " + r.code() + (stops == MAX_STOPS ? ", stopped " + stops + " times" : "") + ")");
            }
            int upTo = r.code() == 0 ? pass.size() : last + 1;
            if (upTo < pass.size() && new String(r.err(), StandardCharsets.ISO_8859_1).contains("beyond a symbolic link")) side.add(pass.get(upTo));
            else if (upTo < pass.size()) lines.put(pass.get(upTo), "unreadable");
            List<byte[]> next = new ArrayList<>();
            for (int k = 0; k < pass.size(); k++) {
                if (!said[k] && k < upTo) side.add(pass.get(k));
                else if (k != upTo) next.add(pass.get(k));
            }
            if (r.code() == 0) break;
            pass = next;
        }
        if (!sided(mine, side, lines)) return unknown("git hash-object failed");
        Proc.Raw held = git(mine, null, "ls-files", "-z", "-s");
        if (held.code() != 0) return unknown("git ls-files failed (exit " + held.code() + ")");
        for (byte[] entry : split(held.out())) {
            int tab = indexOf(entry, (byte) '\t', 0);
            if (tab < 0 || startsWith(entry, 0, "160000 ")) continue;
            byte[] name = Arrays.copyOfRange(entry, tab + 1, entry.length);
            if (names.contains(name) && !lines.containsKey(name)) lines.put(name, new String(entry, 0, tab, StandardCharsets.US_ASCII));
        }
        ByteArrayOutputStream text = new ByteArrayOutputStream();
        lines.forEach((name, line) -> {
            text.writeBytes(line.getBytes(StandardCharsets.US_ASCII));
            text.write('\t');
            text.writeBytes(GitQuote.line(name));
            text.write('\n');
        });
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.toByteArray()));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static final int MAX_STOPS = 16;
    private static final String OWN_CONFIG = "[core]\n\trepositoryformatversion = 0\n\tbare = false\n\tfileMode = true\n\tsymlinks = true\n\tignoreCase = false\n"
            + "\tprecomposeUnicode = false\n\tprotectNTFS = false\n\tprotectHFS = false\n\tautocrlf = false\n\tsafecrlf = false\n\tfsmonitor = false\n"
            + "\tuntrackedCache = false\n\tsplitIndex = false\n\tcheckStat = default\n\ttrustctime = true\n\tignoreStat = false\n\tsparseCheckout = false\n"
            + "[index]\n\tversion = 2\n\tsparse = false\n\tskipHash = false\n[feature]\n\tmanyFiles = false\n";

    // The environment of git: no GIT_CONFIG_* (config given on the command line or by count), no index of the caller's.
    private static Map<String, String> env(Map<String, String> set) {
        Map<String, String> env = new HashMap<>();
        List<String> keys = new ArrayList<>(System.getenv().keySet());
        keys.addAll(Proc.ENV.keySet());
        for (String key : keys) if (key.toUpperCase(java.util.Locale.ROOT).startsWith("GIT_CONFIG")) env.put(key, "");
        env.putAll(set);
        return env;
    }

    // Names git hash-object reads for us: through a link to a folder, or one git update-index will not take. A link itself is the
    // name it points to; anything but a file gets its mark, as Java can tell where it can spell the name.
    private static boolean sided(Map<String, String> env, List<byte[]> side, Map<byte[], String> lines) {
        List<byte[]> read = new ArrayList<>();
        for (byte[] name : side) {
            Path p = path(name);
            if (p == null) {
                read.add(name);
                continue;
            }
            try {
                java.nio.file.attribute.BasicFileAttributes a = Files.readAttributes(p, java.nio.file.attribute.BasicFileAttributes.class, java.nio.file.LinkOption.NOFOLLOW_LINKS);
                if (a.isSymbolicLink()) lines.put(name, "link " + sha256(Files.readSymbolicLink(p).toString()));
                else if (a.isRegularFile() && Files.isReadable(p)) read.add(name);
                else if (a.isRegularFile()) lines.put(name, "unreadable");
                else if (a.isOther()) lines.put(name, "not a file");
            } catch (java.nio.file.AccessDeniedException e) {
                lines.put(name, "unreadable");
            } catch (IOException e) {
                lines.put(name, "gone");
            }
        }
        if (read.isEmpty()) return true;
        ByteArrayOutputStream in = new ByteArrayOutputStream();
        for (byte[] name : read) {
            in.writeBytes(GitQuote.line(name));
            in.write('\n');
        }
        Proc.Raw r = git(env, in.toByteArray(), "hash-object", "--no-filters", "--stdin-paths");
        String[] hashes = new String(r.out(), StandardCharsets.US_ASCII).split("\n");
        if (r.code() != 0 || hashes.length != read.size()) return false;
        for (int k = 0; k < read.size(); k++) lines.put(read.get(k), "read " + hashes[k]);
        return true;
    }

    private static String unknown(String why) {
        System.err.println("[sdlc] the build fingerprint cannot be made: " + why + ", so no build counts as current.");
        return "unknown " + java.util.UUID.randomUUID();
    }

    private static void remove(Path dir) {
        try (java.util.stream.Stream<Path> s = Files.walk(dir)) {
            for (Path p : s.sorted(java.util.Comparator.reverseOrder()).toList()) Files.deleteIfExists(p);
        } catch (IOException | RuntimeException ignored) {
        }
    }

    private static Proc.Raw git(Map<String, String> env, byte[] stdin, String... args) {
        List<String> cmd = new ArrayList<>(List.of("git"));
        cmd.addAll(List.of(args));
        return Proc.raw(Ctx.root, env, stdin, gitSeconds, cmd.toArray(new String[0]));
    }

    private static Proc.Raw update(Map<String, String> env, List<byte[]> names, String... flags) {
        ByteArrayOutputStream in = new ByteArrayOutputStream();
        for (byte[] name : names) {
            in.writeBytes(name);
            in.write(0);
        }
        List<String> args = new ArrayList<>(List.of("update-index", "-z"));
        args.addAll(List.of(flags));
        args.add("--stdin");
        return git(env, in.toByteArray(), args.toArray(new String[0]));
    }

    // git update-index --verbose says add 'name' for each name it took, a gone one too, and nothing for one it ignored or stopped at.
    // It stops at a name it cannot read, and at one beyond a link to a folder (its messages are in English: LC_ALL=C), which
    // git hash-object then reads through the link.
    private static boolean[] said(byte[] out, List<byte[]> pass) {
        boolean[] said = new boolean[pass.size()];
        int at = 0;
        for (int k = 0; k < pass.size(); k++) {
            ByteArrayOutputStream line = new ByteArrayOutputStream();
            line.writeBytes("add '".getBytes(StandardCharsets.US_ASCII));
            line.writeBytes(pass.get(k));
            line.writeBytes("'\n".getBytes(StandardCharsets.US_ASCII));
            byte[] add = line.toByteArray();
            if (at + add.length <= out.length && Arrays.equals(out, at, at + add.length, add, 0, add.length)) {
                said[k] = true;
                at += add.length;
            }
        }
        return said;
    }

    // What Java can tell of a name before git reads it, where this locale can spell it: "side" beyond a link to a folder (git
    // refuses it), "gone", or a mark for a file that cannot be read or is no file, link or folder (a FIFO, a socket, a device).
    // null: git reads it.
    private static String kind(byte[] name, Map<String, Boolean> links) {
        for (int i = indexOf(name, (byte) '/', 0); i > 0; i = indexOf(name, (byte) '/', i + 1)) {
            Path dir = path(Arrays.copyOf(name, i));
            if (dir == null) break;
            if (links.computeIfAbsent(dir.toString(), d -> Files.isSymbolicLink(dir))) return "side";
        }
        Path p = path(name);
        if (p == null) return null;
        try {
            java.nio.file.attribute.BasicFileAttributes a = Files.readAttributes(p, java.nio.file.attribute.BasicFileAttributes.class, java.nio.file.LinkOption.NOFOLLOW_LINKS);
            if (a.isOther()) return "not a file";
            if (a.isDirectory()) return "gone";
            if (a.isRegularFile() && !Files.isReadable(p)) return "unreadable";
        } catch (java.nio.file.AccessDeniedException e) {
            return "unreadable";
        } catch (IOException e) {
            return "gone";
        }
        return null;
    }

    private static Path path(byte[] name) {
        if (NAMES == null) return null;
        try {
            return Ctx.root.resolve(NAMES.newDecoder().decode(java.nio.ByteBuffer.wrap(name)).toString());
        } catch (java.nio.charset.CharacterCodingException | java.nio.file.InvalidPathException e) {
            return null;
        }
    }

    private static java.nio.charset.Charset names() {
        try {
            return java.nio.charset.Charset.forName(System.getProperty("sun.jnu.encoding", "UTF-8"));
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static List<byte[]> split(byte[] out) {
        List<byte[]> names = new ArrayList<>();
        for (int from = 0, end; from < out.length; from = end + 1) {
            end = indexOf(out, (byte) 0, from);
            if (end < 0) end = out.length;
            if (end > from) names.add(Arrays.copyOfRange(out, from, end));
        }
        return names;
    }

    private static int indexOf(byte[] bytes, byte b, int from) {
        for (int i = from; i < bytes.length; i++) if (bytes[i] == b) return i;
        return -1;
    }

    private static boolean startsWith(byte[] bytes, int at, String prefix) {
        byte[] p = prefix.getBytes(StandardCharsets.US_ASCII);
        return bytes.length >= at + p.length && Arrays.equals(bytes, at, at + p.length, p, 0, p.length);
    }

    static String sha256(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    public static Map<String, Object> last() {
        return Store.read(Ctx.work("verify.json"));
    }
}
