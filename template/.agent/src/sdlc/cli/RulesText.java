package sdlc.cli;

import java.io.IOException;
import java.nio.charset.CharacterCodingException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import sdlc.core.Config;
import sdlc.core.Ctx;

// AGENTS.md and Copilot's instructions hold one of two texts of the kit: the full one, or the short one of a project without the
// workflow. Both lie in .agent/templates. The files are the team's: the kit exchanges its own text for the other as one piece, wherever
// it stands word for word, and leaves every other line. A file without it stays as it is.
record RulesText(String flow, String alone) {
    static final List<String> FILES = List.of("AGENTS.md", ".github/copilot-instructions.md");
    // rules.askFirst: one paragraph of the kit below its short text in AGENTS.md, which Claude Code (CLAUDE.md), Codex and Copilot read.
    private static final String ASK = ".agent/templates/alone/ask-first.md";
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
        return text == null ? "" : lf(text).strip();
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

    private static String lf(String text) {
        return text.replace("\r\n", "\n");
    }

    // Each of the kit's texts found gives way to the other one, in the line ends it had. The rest stays byte for byte. The longest goes
    // first: a new version of a text may begin with the old one.
    static String exchange(String text, List<String> found, String to) {
        if (to.isEmpty()) return null;
        Map<String, String> parts = new HashMap<>();
        for (String kit : found) for (String end : List.of("\n", "\r\n")) if (!kit.isEmpty()) parts.putIfAbsent(kit.replace("\n", end), to.replace("\n", end)); // a text of one line: LF
        if (parts.isEmpty()) return null;
        Matcher m = Pattern.compile(parts.keySet().stream().sorted(Comparator.comparing(String::length).reversed()).map(Pattern::quote).collect(Collectors.joining("|"))).matcher(text);
        return m.find() ? m.replaceAll(part -> Matcher.quoteReplacement(parts.get(part.group()))) : null;
    }

    // Off, the paragraph goes wherever it stands as a line of its own, blanks behind it too. On, one that is there stays where it is; it
    // is added where the short text ends its line (blanks behind it stay), and null where it does so nowhere.
    private static String askFirst(String text, String paragraph, String alone, boolean on) {
        if (paragraph.isEmpty() || alone.isEmpty()) return on ? null : text;
        Matcher there = Pattern.compile("(?:\\r?\\n){0,2}^" + Pattern.quote(paragraph) + "[ \\t]*$", Pattern.MULTILINE).matcher(text);
        if (!on) return there.replaceAll("");
        if (there.find()) return text;
        Matcher rules = Pattern.compile("(?:" + Pattern.quote(alone) + "|" + Pattern.quote(alone.replace("\n", "\r\n")) + ")[ \\t]*$", Pattern.MULTILINE).matcher(text);
        if (!rules.find()) return null;
        return rules.replaceAll(found -> {
            String end = found.group().contains("\r\n") ? "\r\n" : "\n";
            return Matcher.quoteReplacement(found.group() + end + end + paragraph);
        });
    }

    // An edited short text, not a file of the team's that shares a line or two with it.
    private boolean mostlyShort(String text) {
        Set<String> lines = new HashSet<>(alone.lines().filter(l -> !l.isBlank()).toList());
        long all = lines.size();
        lines.retainAll(text.lines().toList());
        return lines.size() * 2 > all;
    }

    // Whether the file holds the kit's short text, so that a session needs no word about which parts of the full one hold.
    static boolean isShort(String rel) {
        try {
            String text = text(Ctx.root.resolve(rel)), alone = of(Ctx.root, rel).alone();
            return text != null && !alone.isEmpty() && lf(text).contains(alone);
        } catch (IOException e) {
            return false;
        }
    }

    // With the workflow a file is touched only when it holds the short text, and named only when it holds most of it.
    static void plan(AgentTools.Plan plan) throws IOException {
        boolean workflow = Ctx.cfg.workflow(), ask = Ctx.cfg.askFirst() && !workflow;
        if (workflow && Ctx.cfg.askFirst()) plan.lines().add("- " + Config.ASK_FIRST_ALONE);
        for (String rel : FILES) {
            Path file = Ctx.root.resolve(rel);
            if (!Files.exists(file, LinkOption.NOFOLLOW_LINKS)) {
                if (ask && rel.equals("AGENTS.md")) plan.lines().add("- " + rel + ": rules.askFirst is on, but there is no such file, so its paragraph is nowhere");
                continue;
            }
            RulesText kit = of(Ctx.root, rel);
            String text = text(file), now = text == null ? null : kit.in(text, workflow);
            if (now == null) {
                if (!workflow || text != null && kit.mostlyShort(text)) plan.lines().add("- " + rel + " left as it is: " + why(rel, text, workflow));
            } else if (!now.equals(text)) {
                for (boolean form : new boolean[] {true, false}) Links.none(template(Ctx.root, rel, form));
                plan.text(file, now);
                plan.lines().add("- " + rel + ": " + (workflow ? "the full rules (workflow on)" : "the short rules (workflow.enabled: false)") + "; lines of your own are kept");
            }
            if (!rel.equals("AGENTS.md")) continue;
            String base = now == null ? text : now, with = base == null ? null : askFirst(base, kit(Ctx.root.resolve(ASK)), kit.alone(), ask);
            if (with == null) {
                if (ask) plan.lines().add("- " + rel + ": rules.askFirst is on, but its paragraph was not added: the kit's short text, with nothing behind its last line, was not found in it word for word. To take over by hand: " + ASK);
            } else if (!with.equals(base)) {
                Links.none(Ctx.root.resolve(ASK));
                plan.text(file, with);
                plan.lines().add("- " + rel + ": the paragraph of rules.askFirst " + (ask ? "added" : "taken out"));
            }
        }
    }

    private static String why(String rel, String text, boolean workflow) {
        return text == null ? "it is not a plain text file of this repository (a link, a folder or not UTF-8)" : notFound(rel, workflow);
    }

    // Whether a person edited the kit's text or the file never held it is not known.
    static String notFound(String rel, boolean workflow) {
        return "the kit's own text was not found in it word for word. The " + (workflow ? "full" : "short") + " rules, to take over by hand: " + Ctx.rel(template(Ctx.root, rel, workflow));
    }
}
