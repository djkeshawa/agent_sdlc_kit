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
    private static final String[] GIT = {"git", "-c", "core.fsmonitor=false", "-c", "core.untrackedCache=false", "-c", "core.splitIndex=false"};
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

    // The files the build reads, as git would store them: git updates a copy of the index with each of them (--info-only stores no
    // object), and the print is the mode, hash and name that copy then holds. Java keeps every name as git's bytes and opens no file.
    // git takes a link as the name it points to, never reading through it, and refuses a FIFO, a socket or a device unopened; a file
    // it cannot read gets a fixed mark. The copy keeps git's file times, so an unchanged file is not read again, and a file marked
    // skip-worktree (a sparse checkout) or assume-unchanged is looked at as any other. When git fails another way, no print
    // matches: no build counts as current for files git did not see.
    public static String fingerprint() {
        List<String> ignore = new ArrayList<>(IGNORE);
        ignore.addAll(Ctx.cfg.list("verify.ignore"));
        TreeSet<byte[]> names = new TreeSet<>(Arrays::compareUnsigned);
        List<byte[]> hidden = new ArrayList<>();
        List<byte[]> assumed = new ArrayList<>();
        Proc.Raw tracked = git(Map.of(), null, "ls-files", "-z", "-s", "-v");
        if (tracked.code() != 0) return unknown("git ls-files", tracked.code());
        for (byte[] entry : split(tracked.out())) {
            int tab = indexOf(entry, (byte) '\t', 0);
            if (tab < 0 || startsWith(entry, 2, "160000 ")) continue;
            byte[] name = Arrays.copyOfRange(entry, tab + 1, entry.length);
            if (Glob.any(ignore, GitQuote.name(name)) || !names.add(name)) continue;
            if (entry[0] == 'S' || entry[0] == 's') hidden.add(name);
            if (Character.isLowerCase(entry[0])) assumed.add(name);
        }
        Proc.Raw untracked = git(Map.of(), null, "ls-files", "-z", "-o", "--exclude-standard");
        if (untracked.code() != 0) return unknown("git ls-files", untracked.code());
        for (byte[] name : split(untracked.out())) {
            if (name[name.length - 1] != '/' && !Glob.any(ignore, GitQuote.name(name))) names.add(name);
        }
        Path index = null;
        try {
            Proc where = Proc.run(Ctx.root, "git", "rev-parse", "--git-path", "index");
            if (!where.ok()) return unknown("git rev-parse", where.code());
            Path real = Ctx.root.resolve(where.out().strip());
            index = Files.createTempFile("sdlc-verify-index", "");
            if (Files.isRegularFile(real)) Files.copy(real, index, java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.COPY_ATTRIBUTES);
            else Files.delete(index);
            Map<String, String> env = Map.of("GIT_INDEX_FILE", index.toString());
            for (String flag : List.of("--no-skip-worktree", "--no-assume-unchanged")) {
                List<byte[]> flagged = flag.contains("skip") ? hidden : assumed;
                int code = flagged.isEmpty() ? 0 : update(env, flagged, flag).code();
                if (code != 0) return unknown("git update-index " + flag, code);
            }
            TreeMap<byte[], String> marks = new TreeMap<>(Arrays::compareUnsigned);
            List<byte[]> pass = new ArrayList<>();
            for (byte[] name : names) {
                String mark = mark(name);
                if (mark == null) pass.add(name);
                else marks.put(name, mark);
            }
            for (Proc.Raw r; (r = update(env, pass, "--add", "--remove", "--info-only", "--verbose")).code() != 0;) {
                int done = processed(r.out(), pass);
                if (r.code() != 128 || done == pass.size()) return unknown("git update-index", r.code());
                marks.put(pass.remove(done), "unreadable");
            }
            Proc.Raw held = git(env, null, "ls-files", "-z", "-s");
            if (held.code() != 0) return unknown("git ls-files", held.code());
            TreeMap<byte[], String> lines = new TreeMap<>(marks);
            for (byte[] entry : split(held.out())) {
                int tab = indexOf(entry, (byte) '\t', 0);
                if (tab < 0) continue;
                byte[] name = Arrays.copyOfRange(entry, tab + 1, entry.length);
                if (names.contains(name) && !marks.containsKey(name)) lines.merge(name, new String(entry, 0, tab, StandardCharsets.US_ASCII), (a, b) -> a + " " + b);
            }
            ByteArrayOutputStream text = new ByteArrayOutputStream();
            lines.forEach((name, line) -> {
                text.writeBytes(line.getBytes(StandardCharsets.US_ASCII));
                text.write('\t');
                text.writeBytes(GitQuote.line(name));
                text.write('\n');
            });
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.toByteArray()));
        } catch (IOException e) {
            return unknown("a copy of the index (" + e.getMessage() + ")", 1);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        } finally {
            if (index != null) {
                try {
                    Files.deleteIfExists(index);
                    Files.deleteIfExists(Path.of(index + ".lock"));
                } catch (IOException ignored) {
                }
            }
        }
    }

    private static String unknown(String what, int code) {
        System.err.println("[sdlc] the build fingerprint cannot be made: " + what + " failed (exit " + code + "), so no build counts as current.");
        return "unknown " + java.util.UUID.randomUUID();
    }

    private static Proc.Raw git(Map<String, String> env, byte[] stdin, String... args) {
        List<String> cmd = new ArrayList<>(List.of(GIT));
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

    // git update-index --verbose says add 'name' for each name it is done with, a gone one too: the first it does not name is where it stopped.
    private static int processed(byte[] out, List<byte[]> pass) {
        int at = 0;
        for (int k = 0; k < pass.size(); k++) {
            ByteArrayOutputStream line = new ByteArrayOutputStream();
            line.writeBytes("add '".getBytes(StandardCharsets.US_ASCII));
            line.writeBytes(pass.get(k));
            line.writeBytes("'\n".getBytes(StandardCharsets.US_ASCII));
            byte[] said = line.toByteArray();
            if (at + said.length > out.length || !Arrays.equals(out, at, at + said.length, said, 0, said.length)) return k;
            at += said.length;
        }
        return pass.size();
    }

    // A file git would stop at, found before it does where this locale can spell the name: one that cannot be read, or one that is
    // no file, link or folder (a FIFO, a socket, a device). A name the locale cannot spell goes to git, which says where it stopped.
    private static String mark(byte[] name) {
        if (NAMES == null) return null;
        Path p;
        try {
            p = Ctx.root.resolve(NAMES.newDecoder().decode(java.nio.ByteBuffer.wrap(name)).toString());
        } catch (java.nio.charset.CharacterCodingException | java.nio.file.InvalidPathException e) {
            return null;
        }
        try {
            java.nio.file.attribute.BasicFileAttributes a = Files.readAttributes(p, java.nio.file.attribute.BasicFileAttributes.class, java.nio.file.LinkOption.NOFOLLOW_LINKS);
            if (a.isOther()) return "not a file";
            if (a.isRegularFile() && !Files.isReadable(p)) return "unreadable";
        } catch (java.nio.file.AccessDeniedException e) {
            return "unreadable";
        } catch (IOException e) {
            return null;
        }
        return null;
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
