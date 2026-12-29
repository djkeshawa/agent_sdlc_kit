package sdlc.cli;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import sdlc.core.Ctx;
import sdlc.core.Git;
import sdlc.core.Store;
import sdlc.core.UsageException;
import sdlc.util.Digests;
import sdlc.util.Fs;
import sdlc.util.Glob;
import sdlc.util.Proc;
import sdlc.util.SafeOut;

public final class Upgrade {
    private Upgrade() {}

    static final List<String> OWNED = List.of(".agent/Sdlc.java", ".agent/src/**", ".agent/bin/**", ".agent/templates/**", ".agent/README.md", ".agent/org.yml",
            ".agent/local.env.example", ".githooks/**", ".github/agents/**", ".github/prompts/**", ".github/skills/**", ".github/instructions/**",
            ".github/hooks/**", ".github/copilot-instructions.md", "AGENTS.md");
    // The kit's files a team may edit: what the kit shipped of them is recorded, so that the next upgrade can name the team's edits.
    static final List<String> TEXTS = List.of("AGENTS.md", ".agent/templates/**", ".github/agents/**", ".github/prompts/**");
    private static final String TAKE_BACK = "`git diff HEAD -- FILE` shows the lines that went, and `git restore -p --source=HEAD -- FILE` takes lines back before you commit.";

    public static int run(String from, String version, boolean check) throws IOException {
        if (from.isBlank()) throw new UsageException("usage: sdlc upgrade --from <kit checkout or git URL> [--version <tag>] [--check]");
        Path tmp = null;
        try {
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
            Path root = Files.isDirectory(src.resolve("template/.agent")) ? src.resolve("template") : src;
            if (!Files.isRegularFile(root.resolve(".agent/Sdlc.java"))) throw new UsageException(from + " is not the kit (no template/.agent/Sdlc.java or .agent/Sdlc.java)");
            if (root.equals(Ctx.root)) throw new UsageException("--from is this repository");
            List<String> changed = new ArrayList<>(), added = new ArrayList<>(), local = new ArrayList<>();
            List<String> theirs = owned(root), ours = owned(Ctx.root);
            // every file is read and checked before the first one is written, and none is reached through a link of this repository
            Map<String, String> wants = new LinkedHashMap<>(), ships = new LinkedHashMap<>();
            Map<String, RulesText> rules = new LinkedHashMap<>();
            for (String rel : theirs) {
                Links.target(Ctx.root.resolve(rel));
                ships.put(rel, expected(rel, Files.readString(root.resolve(rel))));
                wants.put(rel, ships.get(rel));
            }
            for (String rel : RulesText.FILES) if (wants.containsKey(rel)) rules.put(rel, RulesText.of(Ctx.root, rel));
            List<String> kept = Ctx.cfg.workflow() ? List.of() : shortRules(root, rules, wants);
            Path pin = Links.target(Ctx.root.resolve(".agent/kit.version"));
            Map<String, Object> shipped = Store.read(pin);
            List<String> writes = new ArrayList<>();
            Map<String, String> here = new LinkedHashMap<>();
            // a packed project holds its sources and some of its files in the archive: they count as here
            Map<String, byte[]> packed = Thin.archived();
            boolean loose = Files.isRegularFile(Ctx.root.resolve(".agent/src/sdlc/Main.java"));
            Set<String> unpacked = new HashSet<>();
            for (String rel : theirs) {
                Path to = Ctx.root.resolve(rel);
                byte[] held = Files.exists(to) || loose && rel.startsWith(".agent/src/") ? null : packed.get(rel);
                if (!Files.exists(to) && held == null) {
                    added.add(rel);
                } else {
                    if (held != null) unpacked.add(rel);
                    String text = held != null ? new String(held, StandardCharsets.UTF_8) : Files.readString(to);
                    if (lf(text).equals(lf(wants.get(rel)))) continue;
                    changed.add(rel);
                    here.put(rel, text);
                }
                writes.add(rel);
            }
            Set<String> had = Set.of();
            if (!check) {
                committed(changed.stream().filter(f -> !unpacked.contains(f)).toList(), here);
                if (!writes.isEmpty() && !packed.isEmpty()) {
                    archiveCommitted();
                    had = Thin.restore(true); // then all is here as in a project that was never packed
                }
            }
            for (String rel : check ? List.<String>of() : writes) {
                Path to = Ctx.root.resolve(rel);
                Fs.makeParent(to);
                Files.writeString(to, wants.get(rel));
                if (rel.startsWith(".agent/bin/") || rel.startsWith(".githooks/")) to.toFile().setExecutable(true);
            }
            for (String rel : ours) if (!theirs.contains(rel)) local.add(rel);

            String label = version.isBlank() ? describe(src) : version;
            changed.forEach(f -> System.out.println("changed  " + f));
            added.forEach(f -> System.out.println("added    " + f));
            local.forEach(f -> System.out.println("local    " + f + " (not in the kit; kept)"));
            kept.forEach(f -> System.out.println("kept     " + f + " (" + RulesText.notFound(f, false) + ")"));
            int n = changed.size() + added.size();
            if (check) {
                System.out.println(n == 0 ? "The kit is up to date with " + label + "." : n + " kit file(s) differ from " + label + ". A human runs: java .agent/Sdlc.java upgrade --from " + from
                        + (version.isBlank() ? "" : " --version " + version));
                return n == 0 ? 0 : 1;
            }
            if (Setup.lessons()) System.out.println("added    " + Setup.LESSONS + " (the team's; the kit never writes over it)");
            Map<String, String> texts = new TreeMap<>();
            for (String rel : theirs) if (Glob.any(TEXTS, rel)) texts.put(rel, hash(rel, ships.get(rel)));
            Store.write(pin, Store.map("version", label, "from", from, "at", Instant.now().toString(), "files", theirs.size(), "texts", texts));
            Thin.apply(had); // without the workflow: packed again, with what the new kit ships
            System.out.println(n + " kit file(s) updated to " + label + ". Next: java .agent/Sdlc.java selftest, config apply (if you use Claude Code or Codex), "
                    + "then commit on a branch; CODEOWNERS review the guardrail changes.");
            // sdlc.yml is the project's own, so a setting that is new to it is named here and not added
            if (Ctx.cfg.str("audit.commitRecord").isEmpty()) System.out.println("An upgrade turns on no new setting: without commitRecord: on under audit: in .agent/sdlc.yml, "
                    + "a coding agent's commits get no record for `audit`.");
            // the short rules, where the workflow was off until now, are no edit of the team's; nor is anything lost where the text written is not the one shipped
            rules.forEach((rel, kit) -> here.computeIfPresent(rel, (f, text) -> java.util.Objects.requireNonNullElse(kit.in(text, true), text)));
            String edits = edits(changed.stream().filter(f -> Glob.any(TEXTS, f) && wants.get(f).equals(ships.get(f))).toList(), here, shipped);
            if (!edits.isEmpty()) System.out.println(edits);
            return 0;
        } finally {
            if (tmp != null && !Fs.removeTree(tmp)) throw new IOException("cannot remove temporary kit checkout " + tmp);
        }
    }

    // Without the workflow AGENTS.md and Copilot's instructions get the new kit's short text in place of the kit text they hold; the team's
    // lines stay. A file without a kit text in it is not written: its name is returned. A kit without short texts ships its files as they are.
    private static List<String> shortRules(Path root, Map<String, RulesText> rules, Map<String, String> wants) throws IOException {
        List<String> kept = new ArrayList<>();
        for (Map.Entry<String, RulesText> e : rules.entrySet()) {
            String rel = e.getKey();
            RulesText next = RulesText.of(root, rel);
            if (next.alone().isEmpty()) continue;
            Path to = Ctx.root.resolve(rel);
            String text = Files.exists(to) ? Files.readString(to) : wants.get(rel);
            String now = RulesText.exchange(text, List.of(e.getValue().alone(), e.getValue().flow(), next.alone(), next.flow()), next.alone());
            if (now == null) kept.add(rel);
            wants.put(rel, now == null ? text : now);
        }
        return kept;
    }

    // What the archive holds is replaced or unpacked: its text must be in the last commit.
    private static void archiveCommitted() {
        Proc there = Proc.run(Ctx.root, "git", "ls-files", "--error-unmatch", "--", Thin.ARCHIVE);
        Proc same = Proc.run(Ctx.root, "git", "status", "--porcelain", "--", Thin.ARCHIVE);
        if (!there.ok() || !same.ok() || !same.out().isBlank())
            throw new UsageException("Upgrade would replace what " + Thin.ARCHIVE + " holds, and the file is not in the last commit as it is. Nothing was written. Commit it, then run upgrade again.");
    }

    // A file upgrade replaces must hold here what the last commit holds (line ends aside): its text would be lost for good otherwise.
    private static void committed(List<String> files, Map<String, String> here) {
        if (files.isEmpty()) return;
        Proc repo = Proc.run(Ctx.root, "git", "rev-parse", "--is-inside-work-tree");
        if (!repo.ok() || !repo.out().strip().equals("true")) {
            String why = repo.err().isBlank() ? "git did not run" : repo.err().strip().lines().findFirst().orElse("");
            throw new UsageException("Upgrade would replace " + files.size() + " file(s) here, but git cannot read this folder as a repository (" + SafeOut.oneLine(why)
                    + "), so their present text would be lost: " + names(files) + ". Nothing was written. Make it a git repository (git init), commit the files, then run upgrade again.");
        }
        List<String> asked = files.stream().filter(f -> !SafeOut.breaksLine(f)).map(f -> "HEAD:./" + f).toList();
        Git.Blobs batch = Git.blobs(asked);
        if (batch.code() != 0) throw new UsageException("Upgrade could not read the last commit with git (exit " + batch.code() + "). Nothing was written.");
        List<String> lost = new ArrayList<>();
        for (String rel : files) {
            String committed = batch.texts().get("HEAD:./" + rel);
            if (committed == null || !lf(committed).equals(lf(here.get(rel)))) lost.add(rel);
        }
        if (lost.isEmpty()) return;
        throw new UsageException("Upgrade would replace " + lost.size() + " file(s) whose text here is not in the last commit, so it would be lost: "
                + names(lost) + ". Nothing was written. Commit them, then run upgrade again.");
    }

    // The replaced texts that differ from what the last upgrade recorded as the kit's held the team's own edits. Only a label: the kit's text is
    // written either way, and git holds the team's.
    private static String edits(List<String> replaced, Map<String, String> here, Map<String, Object> shipped) {
        if (replaced.isEmpty()) return "";
        if (!(shipped.get("texts") instanceof Map<?, ?> was)) {
            return "Upgrade has no record yet of the texts the kit shipped before, so this time it cannot tell your own edits from the kit's changes in "
                    + replaced.size() + " replaced text(s): " + names(replaced) + ". " + TAKE_BACK;
        }
        List<String> ours = replaced.stream().filter(f -> !hash(f, here.get(f)).equals(was.get(f))).toList();
        if (ours.isEmpty()) return "";
        String at = shipped.get("version") instanceof String v && !v.isBlank() ? SafeOut.oneLine(v) : "the last upgrade";
        return "Your own edits were in " + ours.size() + " of the replaced texts, as they differ from what the kit shipped at " + at + ": " + names(ours) + ". " + TAKE_BACK;
    }

    // Whether the text differs from what the last upgrade recorded as the kit's. Without a record (setup writes none) nobody can tell: false.
    static boolean edited(String rel, String text) {
        return Store.read(Ctx.root.resolve(".agent/kit.version")).get("texts") instanceof Map<?, ?> was && was.get(rel) instanceof String kit && !kit.equals(hash(rel, text));
    }

    // Line ends do not count, nor an agent's model line, which upgrade and config apply write from sdlc.yml.
    static String hash(String rel, String text) {
        String t = lf(text);
        return Digests.sha256(agent(rel) ? Setup.setModel(t, "") : t);
    }

    private static String names(List<String> files) {
        return String.join(", ", files.stream().map(SafeOut::oneLine).toList());
    }

    private static boolean agent(String rel) {
        return rel.startsWith(".github/agents/") && rel.endsWith(".agent.md");
    }

    private static String expected(String rel, String text) {
        if (!agent(rel)) return text;
        String name = rel.substring(".github/agents/".length(), rel.length() - ".agent.md".length());
        return Setup.setModel(text, Setup.model(name));
    }

    static String lf(String s) {
        return s.replace("\r\n", "\n");
    }

    static List<String> owned(Path root) throws IOException {
        List<String> out = new ArrayList<>();
        if (!Files.isDirectory(root)) return out;
        var owned = Glob.matching(OWNED);
        for (Path p : Fs.sortedFiles(root)) {
            String rel = Fs.relative(root, p);
            if (!rel.startsWith(".agent/.build/") && !rel.startsWith(".git/") && owned.test(rel)) out.add(rel);
        }
        return out;
    }

    private static String describe(Path src) {
        Proc r = sdlc.core.Submodules.quiet(src, () -> Proc.run(src, "git", "describe", "--tags", "--always", "--dirty"));
        return r.code() == 0 && !r.out().isBlank() ? r.out().strip() : src.toString();
    }
}
