package sdlc.cli;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import sdlc.core.Ctx;
import sdlc.core.Store;
import sdlc.core.UsageException;
import sdlc.util.Glob;
import sdlc.util.Proc;
import sdlc.util.SafeOut;

public final class Upgrade {
    private Upgrade() {}

    static final List<String> OWNED = List.of(".agent/Sdlc.java", ".agent/src/**", ".agent/bin/**", ".agent/templates/**", ".agent/README.md", ".agent/org.yml",
            ".agent/local.env.example", ".githooks/**", ".github/agents/**", ".github/prompts/**", ".github/skills/**", ".github/instructions/**",
            ".github/hooks/**", ".github/copilot-instructions.md", "AGENTS.md");

    public static int run(String from, String version, boolean check) throws IOException {
        if (from.isBlank()) throw new UsageException("usage: sdlc upgrade --from <kit checkout or git URL> [--version <tag>] [--check]");
        Path tmp = null;
        Path src;
        if (from.matches("^(https?://|git@|ssh://).*")) {
            tmp = Files.createTempDirectory("sdlc-kit");
            List<String> cmd = new ArrayList<>(List.of("git", "clone", "-q", "--depth", "1"));
            if (!version.isBlank()) cmd.addAll(List.of("--branch", version));
            cmd.addAll(List.of("--", from, tmp.toString()));
            Proc r = Proc.run(Ctx.root, cmd.toArray(new String[0]));
            if (r.code() != 0) throw new UsageException("could not clone " + from + (version.isBlank() ? "" : " at " + version) + ": " + (r.out() + r.err()).strip());
            src = tmp;
        } else {
            src = Path.of(from).toAbsolutePath().normalize();
        }
        try {
            Path root = Files.isDirectory(src.resolve("template/.agent")) ? src.resolve("template") : src;
            if (!Files.isRegularFile(root.resolve(".agent/Sdlc.java"))) throw new UsageException(from + " is not the kit (no template/.agent/Sdlc.java or .agent/Sdlc.java)");
            if (root.equals(Ctx.root)) throw new UsageException("--from is this repository");
            List<String> changed = new ArrayList<>(), added = new ArrayList<>(), local = new ArrayList<>();
            List<String> theirs = owned(root), ours = owned(Ctx.root);
            // every file is read and checked before the first one is written, and none is reached through a link of this repository
            Map<String, String> wants = new LinkedHashMap<>();
            for (String rel : theirs) {
                Links.target(Ctx.root.resolve(rel));
                wants.put(rel, expected(rel, Files.readString(root.resolve(rel))));
            }
            Links.target(Ctx.root.resolve(".agent/kit.version"));
            List<String> writes = new ArrayList<>();
            Map<String, String> here = new LinkedHashMap<>();
            for (String rel : theirs) {
                Path to = Ctx.root.resolve(rel);
                if (!Files.exists(to)) {
                    added.add(rel);
                } else {
                    String text = Files.readString(to);
                    if (lf(text).equals(lf(wants.get(rel)))) continue;
                    changed.add(rel);
                    here.put(rel, text);
                }
                writes.add(rel);
            }
            if (!check) committed(changed, here);
            for (String rel : check ? List.<String>of() : writes) {
                Path to = Ctx.root.resolve(rel);
                sdlc.util.Fs.makeParent(to);
                Files.writeString(to, wants.get(rel));
                if (rel.startsWith(".agent/bin/") || rel.startsWith(".githooks/")) to.toFile().setExecutable(true);
            }
            for (String rel : ours) if (!theirs.contains(rel)) local.add(rel);

            String label = version.isBlank() ? describe(src) : version;
            changed.forEach(f -> System.out.println("changed  " + f));
            added.forEach(f -> System.out.println("added    " + f));
            local.forEach(f -> System.out.println("local    " + f + " (not in the kit; kept)"));
            int n = changed.size() + added.size();
            if (check) {
                System.out.println(n == 0 ? "The kit is up to date with " + label + "." : n + " kit file(s) differ from " + label + ". A human runs: java .agent/Sdlc.java upgrade --from " + from
                        + (version.isBlank() ? "" : " --version " + version));
                return n == 0 ? 0 : 1;
            }
            if (Setup.lessons()) System.out.println("added    " + Setup.LESSONS + " (the team's; the kit never writes over it)");
            Store.write(Ctx.root.resolve(".agent/kit.version"), Store.map("version", label, "from", from, "at", Instant.now().toString(), "files", theirs.size()));
            System.out.println(n + " kit file(s) updated to " + label + ". Next: java .agent/Sdlc.java selftest, config apply (if you use Claude Code or Codex), "
                    + "then commit on a branch; CODEOWNERS review the guardrail changes.");
            return 0;
        } finally {
            if (tmp != null) delete(tmp);
        }
    }

    // A file upgrade replaces must hold here what the last commit holds (line ends aside): its text would be lost for good otherwise.
    private static void committed(List<String> files, Map<String, String> here) {
        if (files.isEmpty()) return;
        String names = String.join(", ", files.stream().map(SafeOut::oneLine).toList());
        Proc repo = Proc.run(Ctx.root, "git", "rev-parse", "--is-inside-work-tree");
        if (!repo.ok() || !repo.out().strip().equals("true")) {
            String why = repo.err().isBlank() ? "git did not run" : repo.err().strip().lines().findFirst().orElse("");
            throw new UsageException("Upgrade would replace " + files.size() + " file(s) here, but git cannot read this folder as a repository (" + SafeOut.oneLine(why)
                    + "), so their present text would be lost: " + names + ". Nothing was written. Make it a git repository (git init), commit the files, then run upgrade again.");
        }
        List<String> asked = files.stream().filter(f -> !SafeOut.breaksLine(f)).toList();
        StringBuilder in = new StringBuilder();
        asked.forEach(f -> in.append("HEAD:./").append(f).append('\n'));
        Proc.Raw r = Proc.raw(Ctx.root, in.toString().getBytes(StandardCharsets.UTF_8), 120, "git", "cat-file", "--batch");
        if (r.code() != 0) throw new UsageException("Upgrade could not read the last commit with git (exit " + r.code() + "). Nothing was written.");
        byte[] out = r.out();
        List<String> lost = new ArrayList<>(files);
        int at = 0;
        for (String rel : asked) {
            int end = at;
            while (end < out.length && out[end] != '\n') end++;
            String[] head = new String(out, at, end - at, StandardCharsets.UTF_8).split(" ");
            at = end + 1;
            if (head.length != 3 || !head[2].matches("\\d{1,9}") || !head[0].matches("[0-9a-f]{40,64}")) continue;
            int size = Integer.parseInt(head[2]);
            if (at + size > out.length) break;
            if (head[1].equals("blob") && lf(new String(out, at, size, StandardCharsets.UTF_8)).equals(lf(here.get(rel)))) lost.remove(rel);
            at += size + 1;
        }
        if (lost.isEmpty()) return;
        throw new UsageException("Upgrade would replace " + lost.size() + " file(s) whose text here is not in the last commit, so it would be lost: "
                + String.join(", ", lost.stream().map(SafeOut::oneLine).toList()) + ". Nothing was written. Commit them, then run upgrade again.");
    }

    private static String expected(String rel, String text) {
        if (!rel.startsWith(".github/agents/") || !rel.endsWith(".agent.md")) return text;
        String name = rel.substring(".github/agents/".length(), rel.length() - ".agent.md".length());
        return Setup.setModel(text, Setup.model(name));
    }

    private static String lf(String s) {
        return s.replace("\r\n", "\n");
    }

    static List<String> owned(Path root) throws IOException {
        List<String> out = new ArrayList<>();
        if (!Files.isDirectory(root)) return out;
        try (Stream<Path> s = Files.walk(root)) {
            for (Path p : s.filter(Files::isRegularFile).sorted().toList()) {
                String rel = root.relativize(p).toString().replace('\\', '/');
                if (rel.startsWith(".agent/.build/") || rel.startsWith(".git/")) continue;
                if (Glob.any(OWNED, rel)) out.add(rel);
            }
        }
        return out;
    }

    private static String describe(Path src) {
        Proc r = Proc.run(src, "git", "describe", "--tags", "--always", "--dirty");
        return r.code() == 0 && !r.out().isBlank() ? r.out().strip() : src.toString();
    }

    private static void delete(Path dir) throws IOException {
        try (Stream<Path> s = Files.walk(dir)) {
            for (Path p : s.sorted(java.util.Comparator.reverseOrder()).toList()) Files.deleteIfExists(p);
        }
    }
}
