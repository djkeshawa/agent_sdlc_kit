package sdlc.cli;

import java.io.IOException;
import java.nio.charset.CharacterCodingException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import sdlc.core.Ctx;

// AGENTS.md and Copilot's instructions hold one of two texts of the kit: the full one, or the short one of a project without the
// workflow. Both lie in .agent/templates. The files are the team's: the kit exchanges its own text for the other as one piece, where it
// stands word for word, and leaves every other line. A file whose kit text was edited stays as it is and is named.
record RulesText(String flow, String alone) {
    static final List<String> FILES = List.of("AGENTS.md", ".github/copilot-instructions.md");
    private static final Map<String, String> NAMES = Map.of("AGENTS.md", "rules.md", ".github/copilot-instructions.md", "copilot.md");

    static Path template(Path root, String rel, boolean workflow) {
        return root.resolve(".agent/templates").resolve(workflow ? "flow" : "alone").resolve(NAMES.get(rel));
    }

    // The two texts as the kit at root holds them; one it does not hold is empty.
    static RulesText of(Path root, String rel) throws IOException {
        return new RulesText(kit(template(root, rel, true)), kit(template(root, rel, false)));
    }

    private static String kit(Path file) throws IOException {
        String text = text(file);
        return text == null ? "" : Upgrade.lf(text).strip();
    }

    // null for what is no plain file of UTF-8: a link, a folder, nothing.
    private static String text(Path file) throws IOException {
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) return null;
        try {
            return Files.readString(file);
        } catch (CharacterCodingException e) {
            return null;
        }
    }

    // The text with the kit's part in the form asked for; null when it holds the kit's part in neither form.
    String in(String text, boolean workflow) {
        return exchange(text, List.of(flow, alone), workflow ? flow : alone);
    }

    // The first of the kit's texts found gives way to the other one, in the line ends it had. The rest stays byte for byte.
    static String exchange(String text, List<String> found, String to) {
        if (to.isEmpty()) return null;
        for (String kit : found) {
            for (String end : kit.isEmpty() ? List.<String>of() : List.of("\n", "\r\n")) {
                String part = kit.replace("\n", end);
                int at = text.indexOf(part);
                if (at >= 0) return text.substring(0, at) + to.replace("\n", end) + text.substring(at + part.length());
            }
        }
        return null;
    }

    // Whether the file holds the kit's short text, so that a session needs no word about which parts of the full one hold.
    static boolean isShort(String rel) {
        try {
            String text = text(Ctx.root.resolve(rel)), alone = of(Ctx.root, rel).alone();
            return text != null && !alone.isEmpty() && Upgrade.lf(text).contains(alone);
        } catch (IOException e) {
            return false;
        }
    }

    // With the workflow a file is touched, or named, only when it holds the short text.
    static void plan(AgentTools.Plan plan) throws IOException {
        boolean workflow = Ctx.cfg.workflow();
        for (String rel : FILES) {
            Path file = Ctx.root.resolve(rel);
            if (!Files.exists(file, LinkOption.NOFOLLOW_LINKS)) continue;
            RulesText kit = of(Ctx.root, rel);
            String text = text(file), now = text == null ? null : kit.in(text, workflow);
            if (now == null) {
                if (!workflow || text != null && !kit.alone().isEmpty() && text.contains(kit.alone().lines().findFirst().orElse(""))) plan.lines().add(kept(rel, workflow));
            } else if (!now.equals(text)) {
                for (boolean form : new boolean[] {true, false}) Links.none(template(Ctx.root, rel, form));
                plan.text(file, now);
                plan.lines().add("- " + rel + ": " + (workflow ? "the full rules (workflow on)" : "the short rules (workflow.enabled: false)") + "; lines of your own are kept");
            }
        }
    }

    static String kept(String rel, boolean workflow) {
        return "- " + rel + " kept as it is: the kit's own text in it was edited, so it was not exchanged for the " + (workflow ? "full" : "short") + " one. Take that over by hand from "
                + Ctx.rel(template(Ctx.root, rel, workflow));
    }
}
