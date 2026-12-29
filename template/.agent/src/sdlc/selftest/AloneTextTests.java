package sdlc.selftest;

import static sdlc.selftest.Asserts.check;
import static sdlc.selftest.TestRepo.commit;
import static sdlc.selftest.TestRepo.git;
import static sdlc.selftest.TestRepo.write;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;

import sdlc.cli.HookFormat;
import sdlc.cli.Hooks;
import sdlc.cli.Setup;
import sdlc.cli.Upgrade;
import sdlc.core.Config;
import sdlc.core.Ctx;
import sdlc.core.Trusted;
import sdlc.core.UsageException;

// workflow.enabled: false after config apply: a short text of rules, and only the agents and commands that need no story. Switching
// back gives every file as it was, and nothing a person wrote is lost in either direction.
final class AloneTextTests {
    private AloneTextTests() {}

    private static final String ON = "stack: node\ntools: [copilot, claude, codex]\n", OFF = ON + "workflow:\n  enabled: false\n";
    private static final String RULES = "AGENTS.md", COPILOT = ".github/copilot-instructions.md", FLOW = ".agent/templates/flow/", ALONE = ".agent/templates/alone/";
    private static final String FULL = "# Full rules\n\nTake a task.\n- No secrets.\n", SHORT = "# Short rules\n\nWork your way.\n- No tricks.\n- No secrets.\n";
    private static final String TEAM = "- Our own line.\n";
    private static final String ASK = "Ask first where two statements clash.", ASKS = OFF + "rules:\n  askFirst: true\n";

    private record Done(String said, Map<String, String> files) {
        String text(String file) {
            return files.getOrDefault(file, "");
        }
    }

    static void run() throws IOException {
        var env = Trusted.env;
        Trusted.env = name -> null;
        try {
            TestRepo.run(repos -> {
                bothWays(repos.temp("sdlc-short"));
                teamRules(repos.temp("sdlc-short-rules"));
                teamFiles(repos.temp("sdlc-short-files"), repos.temp("sdlc-short-outside"));
                teamSources(repos.temp("sdlc-short-sources"));
                upgrade(repos.temp("sdlc-short-upgrade"), repos.temp("sdlc-short-kit"));
                askFirst(repos.temp("sdlc-short-ask"), repos.temp("sdlc-short-ask-kit"));
            });
        } finally {
            Trusted.env = env;
        }
    }

    private static String source(String name, String more, String body) {
        return "---\nname: " + name + "\ndescription: 'Does " + name + ".'\n" + more + "---\n" + body + "\n";
    }

    // A small kit: agents and commands of the flow, those that stay, and some a team added itself.
    private static void kit(Path repo) throws IOException {
        git(repo, "init", "-q", "-b", "develop");
        write(repo, ".gitignore", ".sdlc/\n");
        write(repo, ".agent/Sdlc.java", "class Sdlc {}\n");
        rules(repo, "");
        write(repo, RULES, FULL);
        write(repo, COPILOT, "# Full for Copilot\n\nTake a task.\n");
        for (String agent : List.of("orchestrator", "designer", "reviewer", "checker", "ci-fixer", "helper")) write(repo, ".github/agents/" + agent + ".agent.md", source(agent, "tools: ['read']\n", "Be the " + agent + " of a story."));
        for (String prompt : List.of("feature orchestrator", "fix-ci orchestrator", "design designer", "review reviewer", "mandate agent", "ticket-check agent", "deploy helper", "release orchestrator")) {
            String[] p = prompt.split(" ");
            write(repo, ".github/prompts/" + p[0] + ".prompt.md", source(p[0], "agent: " + p[1] + "\nargument-hint: 'STORY'\n", "Do " + p[0] + "."));
        }
        for (String skill : List.of("code-review", "jira-confluence", "java-testing", "ours")) write(repo, ".github/skills/" + skill + "/SKILL.md", source(skill, "", "Know " + skill + "."));
        write(repo, ALONE + "ci-fixer.agent.md", source("ci-fixer", "tools: ['read']\n", "Fix the checks alone."));
        write(repo, ALONE + "fix-ci.prompt.md", source("fix-ci", "agent: agent\nargument-hint: ''\n", "Fix them alone."));
        Ctx.init(repo);
    }

    private static void rules(Path kit, String version) throws IOException {
        write(kit, FLOW + "rules.md", FULL + version);
        write(kit, ALONE + "rules.md", SHORT + version);
        write(kit, FLOW + "copilot.md", "# Full for Copilot\n\nTake a task.\n" + version);
        write(kit, ALONE + "copilot.md", "# Short for Copilot\n\nRead AGENTS.md.\n" + version);
        write(kit, ALONE + "ask-first.md", ASK + "\n");
    }

    private static Done apply(Path repo, String yml) throws IOException {
        Ctx.cfg = Config.parse(yml);
        String said = said(Setup::configApply);
        return new Done(said, tree(repo));
    }

    private static void bothWays(Path repo) throws IOException {
        kit(repo);
        Done full = apply(repo, ON);
        check("workflow on: config apply leaves AGENTS.md and Copilot's instructions, and says nothing of them: " + full.said, full.text(RULES).equals(FULL) && !full.said.contains("rules") && !full.said.contains("kept as it is")
                && full.files.containsKey(".claude/commands/feature.md") && full.files.containsKey(".codex/agents/designer.toml"));
        Done alone = apply(repo, OFF);
        check("workflow off: AGENTS.md and Copilot's instructions hold the short text", alone.text(RULES).equals(SHORT) && alone.text(COPILOT).equals("# Short for Copilot\n\nRead AGENTS.md.\n"));
        Set<String> made = made(alone);
        check("workflow off: only what needs no story is made, and what a team added itself: " + made, made.equals(new TreeSet<>(Set.of(".claude/settings.json", ".claude/agents/checker.md", ".claude/agents/ci-fixer.md", ".claude/agents/helper.md",
                ".claude/commands/deploy.md", ".claude/commands/fix-ci.md", ".claude/commands/ticket-check.md", ".claude/skills/ours/SKILL.md",
                ".codex/hooks.json", ".codex/agents/checker.toml", ".codex/agents/ci-fixer.toml", ".codex/agents/helper.toml",
                ".agents/skills/deploy/SKILL.md", ".agents/skills/fix-ci/SKILL.md", ".agents/skills/ticket-check/SKILL.md", ".agents/skills/ours/SKILL.md"))));
        check("workflow off: no empty folder stays behind", !Files.exists(repo.resolve(".agents/skills/feature")) && !Files.exists(repo.resolve(".claude/skills/code-review")));
        check("workflow off: config apply says what it removed: " + alone.said, alone.said.contains("- removed 22 generated file(s) of the workflow, which is off (workflow.enabled: false)\n") && alone.said.contains("(skills and /deploy, /fix-ci, /ticket-check)"));
        boolean own = true;
        for (String file : List.of(".claude/agents/ci-fixer.md", ".codex/agents/ci-fixer.toml")) own &= alone.text(file).contains("Fix the checks alone.") && !alone.text(file).contains("story") && alone.text(file).contains("from .agent/templates/alone;");
        for (String file : List.of(".claude/commands/fix-ci.md", ".agents/skills/fix-ci/SKILL.md")) own &= alone.text(file).contains("Fix them alone.") && !alone.text(file).contains("orchestrator");
        check("workflow off: the CI fixer and /fix-ci have words of their own, for Claude Code and Codex", own);
        check("workflow off: the sources in .github stay", full.files.keySet().stream().filter(f -> f.startsWith(".github/") && !f.equals(COPILOT)).allMatch(f -> full.text(f).equals(alone.text(f))));
        Done again = apply(repo, OFF);
        check("workflow off: a second config apply changes nothing: " + again.said, again.files.equals(alone.files) && !again.said.contains("removed") && !again.said.contains("rules"));
        check("workflow on again: every file is as it was", apply(repo, ON).files.equals(full.files));
        apply(repo, OFF);
        check("workflow.enabled: a value nobody can read brings the full files back", apply(repo, ON + "workflow:\n  enabled: flase\n").files.equals(full.files));
        Done copilot = apply(repo, OFF.replace("copilot, claude, codex", "copilot"));
        check("workflow off, Copilot only: it gets the short text, and no file of another tool is touched", copilot.text(RULES).equals(SHORT) && copilot.text(COPILOT).startsWith("# Short") && copilot.files.containsKey(".claude/commands/feature.md"));
        write(repo, ".githooks/pre-commit", "#!/bin/sh\n");
        write(repo, ".agent/bin/sdlc", "#!/bin/sh\n");
        write(repo, ".agent/local.env.example", "TOKEN=\n");
        Ctx.cfg = Config.parse(OFF);
        String setup = said(() -> Setup.setup(() -> 0));
        check("workflow off: setup makes the short files and sends nobody to a command that is not there: " + setup, tree(repo).get(RULES).equals(SHORT) && setup.contains("4. Review and merge the kit") && !setup.contains("/analyse") && !setup.contains("/feature"));
        Ctx.cfg = Config.parse(ON);
        String on = said(() -> Setup.setup(() -> 0));
        check("workflow on: the last words of setup are as before: " + on, on.endsWith("\nFirst installation only:\n  4. Review and merge the kit on its own branch. A missing project profile is expected until the next step.\n"
                + "  5. From the updated base, create a separate branch and run /analyse in Copilot Chat or Claude Code or Codex.\n  6. Review and merge the profile before starting /feature. Run doctor again.\n"));
    }

    // rules.askFirst: off, every file is as without the key; on, one paragraph of the kit stands below its short text, and no other file differs.
    private static void askFirst(Path repo, Path next) throws IOException {
        kit(repo);
        String off = OFF + "rules:\n  askFirst: false\n", asked = SHORT + "\n" + ASK + "\n", added = "- AGENTS.md: the paragraph of rules.askFirst added\n", taken = "- AGENTS.md: the paragraph of rules.askFirst taken out\n";
        Done full = apply(repo, ON), none = apply(repo, OFF);
        Done same = apply(repo, off);
        check("askFirst false: every file is as without the key, and nothing is said of it: " + same.said, same.files.equals(none.files) && !same.said.contains("askFirst") && apply(repo, ON + "rules:\n  askFirst: false\n").files.equals(full.files));
        apply(repo, OFF);
        Done on = apply(repo, ASKS);
        Map<String, String> others = new TreeMap<>(on.files);
        others.put(RULES, none.text(RULES));
        check("askFirst: AGENTS.md holds the paragraph once below the short rules, and no other file differs: " + on.said, on.text(RULES).equals(asked) && others.equals(none.files) && on.said.contains(added));
        Done again = apply(repo, ASKS);
        check("askFirst: a second config apply changes nothing and says nothing of it: " + again.said, again.files.equals(on.files) && !again.said.contains("askFirst"));
        Done back = apply(repo, off);
        check("askFirst off again: every file is as before, byte for byte: " + back.said, back.files.equals(none.files) && back.said.contains(taken));
        apply(repo, ASKS);
        check("askFirst, the key removed: the paragraph goes too", apply(repo, OFF).files.equals(none.files));
        check("askFirst: from the full rules straight to the short ones with the paragraph", apply(repo, ON).files.equals(full.files) && apply(repo, ASKS).files.equals(on.files));
        check("askFirst: switching the workflow on takes the paragraph out with the short rules", apply(repo, ON).files.equals(full.files));
        for (String end : List.of("\n", "\r\n")) {
            String ends = end.equals("\n") ? "LF" : "CRLF", mine = "# Ours" + end + end, after = end + "Last line, no end", block = SHORT.replace("\n", end);
            write(repo, RULES, mine + block + TEAM + after);
            Done with = apply(repo, ASKS);
            check("askFirst: the team's lines around stay, line ends " + ends, with.text(RULES).equals(mine + asked.replace("\n", end) + TEAM + after) && apply(repo, ASKS).files.equals(with.files));
            check("askFirst off again: and the file is as the team left it, line ends " + ends, apply(repo, OFF).text(RULES).equals(mine + block + TEAM + after));
            String between = mine + SHORT.strip().replace("\n", end) + end + TEAM.replace("\n", end) + end + ASK + end + after;
            write(repo, RULES, between);
            check("askFirst: a paragraph with a line of the team's above it stays where it is, line ends " + ends, apply(repo, ASKS).text(RULES).equals(between));
            check("askFirst off: and goes alone, the team's line stays, line ends " + ends, apply(repo, OFF).text(RULES).equals(mine + SHORT.strip().replace("\n", end) + end + TEAM.replace("\n", end) + after));
        }
        String inside = SHORT.replace("- No secrets.", "- No secrets, says Ann."), not = "- AGENTS.md: rules.askFirst is on, but its paragraph was not added: the kit's short text, with nothing behind its last line, was not found in it word for word. To take over by hand: .agent/templates/alone/ask-first.md\n";
        write(repo, RULES, inside);
        Done edited = apply(repo, ASKS);
        check("askFirst: an edited short text stays as it is, and it is said that the paragraph was not added: " + edited.said, edited.text(RULES).equals(inside) && edited.said.contains(not));
        write(repo, RULES, inside + "\n" + ASK + "\n");
        check("askFirst off: a paragraph taken over by hand beside an edited short text is taken out", apply(repo, OFF).text(RULES).equals(inside));
        write(repo, RULES, FULL);
        String needs = "rules.askFirst is for a project without the workflow (workflow.enabled: false): the full rules do not get its text";
        Done flow = apply(repo, ON + "rules:\n  askFirst: true\n");
        check("askFirst with the workflow: no file gets it, config apply and config check say why: " + flow.said, flow.files.equals(full.files) && flow.said.contains("- " + needs + "\n") && Ctx.cfg.problems().contains(needs));
        apply(repo, OFF);
        Done odd = apply(repo, OFF + "rules:\n  askFirst: ture\n");
        check("askFirst: a value that is neither yes nor no keeps it off and config check names it: " + Ctx.cfg.problems(), odd.files.equals(none.files) && Ctx.cfg.problems().equals(List.of("rules.askFirst must be true or false; as it stands it is off")));
        for (String yes : List.of("true", "yes", "on", "false", "no", "off")) check("askFirst: " + yes + " is a value", Config.parse(OFF + "rules:\n  askFirst: " + yes + "\n").problems().isEmpty());
        // the paragraph goes only below a short text that ends its line: on, on, off, off gives the first bytes again
        for (String end : List.of("\n", "\r\n")) {
            String ends = end.equals("\n") ? "LF" : "CRLF", block = SHORT.strip().replace("\n", end);
            for (String last : List.of("", end, "  ", " \t" + end, end + TEAM)) {
                String first = block + last, shown = ends + ", behind the short text: " + last.replace("\r", "CR").replace("\n", "LF").replace("\t", "TAB");
                write(repo, RULES, first);
                Done one = apply(repo, ASKS), two = apply(repo, ASKS);
                int at = block.length() + (!last.startsWith(" ") ? 0 : last.endsWith(end) ? last.length() - end.length() : last.length());
                check("askFirst: the paragraph goes behind the line, blanks and all, once, " + shown, one.text(RULES).equals(first.substring(0, at) + end + end + ASK + first.substring(at)) && two.files.equals(one.files));
                Done off1 = apply(repo, OFF), off2 = apply(repo, OFF);
                check("askFirst off twice: and the first bytes are back, " + shown, off1.text(RULES).equals(first) && off2.files.equals(off1.files));
            }
            String words = block + " Ask Ann if unsure." + end;
            write(repo, RULES, words);
            Done one = apply(repo, ASKS), two = apply(repo, ASKS), gone = apply(repo, OFF);
            check("askFirst: with words behind the last line the file is never touched and it is said, " + ends + ": " + one.said, one.text(RULES).equals(words) && two.text(RULES).equals(words) && gone.text(RULES).equals(words) && one.said.contains(not) && two.said.contains(not));
            String blanks = block + end + end + ASK + " \t" + end;
            write(repo, RULES, blanks);
            check("askFirst: a paragraph with blanks behind it is there, " + ends, apply(repo, ASKS).text(RULES).equals(blanks));
            check("askFirst off: and it goes with its blanks, " + ends, apply(repo, OFF).text(RULES).equals(block + end));
            // an edited paragraph is the team's: off leaves it, on adds the kit's own again
            for (String theirs : List.of(ASK + " Ask Ann.", "Ann: " + ASK)) {
                String edit = block + end + end + theirs + end;
                write(repo, RULES, edit);
                check("askFirst off: an edited paragraph stays, " + ends + ", " + theirs, apply(repo, OFF).text(RULES).equals(edit));
                check("askFirst: and the kit's own is added again, " + ends + ", " + theirs, apply(repo, ASKS).text(RULES).equals(block + end + end + ASK + end + end + theirs + end));
            }
        }
        write(repo, RULES, SHORT);
        apply(repo, ASKS);
        check("askFirst still on while the workflow goes on: the paragraph goes with the short rules", apply(repo, ON + "rules:\n  askFirst: true\n").files.equals(full.files));
        apply(repo, OFF);
        Files.delete(repo.resolve(RULES));
        String absent = "- AGENTS.md: rules.askFirst is on, but there is no such file, so its paragraph is nowhere\n";
        Done missing = apply(repo, ASKS);
        check("askFirst: no AGENTS.md is made where the team has none, and it is said: " + missing.said, !missing.files.containsKey(RULES) && missing.said.contains(absent));
        check("askFirst off: nothing is said of a missing AGENTS.md", !apply(repo, OFF).said.contains("askFirst"));
        // an upgrade brings the next short text and leaves the paragraph in its place
        write(repo, RULES, SHORT);
        apply(repo, ASKS);
        commit(repo, "Ask first");
        write(next, ".agent/Sdlc.java", "class Sdlc {}\n");
        write(next, RULES, FULL);
        write(next, COPILOT, "# Full for Copilot\n\nTake a task.\n");
        rules(next, "- New in r2.\n");
        Ctx.cfg = Config.parse(ASKS);
        Done r2 = upgraded(repo, next, false);
        check("askFirst: an upgrade brings the new short text and keeps the paragraph: " + r2.said, r2.text(RULES).equals(SHORT + "- New in r2.\n\n" + ASK + "\n") && apply(repo, ASKS).text(RULES).equals(r2.text(RULES)));
        // a folder of short texts that became a link, after AGENTS.md got the short text: nothing else would look at it with Copilot only
        if (!TestRepo.linksMade(repo, "a folder of the paragraph that is a link")) return;
        String held = Files.readString(repo.resolve(ALONE + "rules.md"));
        write(repo, RULES, held);
        sdlc.util.Fs.makeParent(repo.resolve("docs/alone"));
        Files.move(repo.resolve(ALONE), repo.resolve("docs/alone"));
        TestRepo.link(repo, ".agent/templates/alone", "../../docs/alone");
        Ctx.cfg = Config.parse(ASKS.replace("copilot, claude, codex", "copilot"));
        String refused = "";
        try {
            Setup.configApply();
        } catch (UsageException e) {
            refused = e.getMessage();
        }
        check("askFirst: a paragraph behind a folder that is a link is refused, and AGENTS.md stays: " + refused, refused.startsWith(".agent/templates/alone is a link: ") && Files.readString(repo.resolve(RULES)).equals(held));
    }

    private static Set<String> made(Done done) {
        Set<String> out = new TreeSet<>(done.files.keySet());
        out.removeIf(f -> !f.startsWith(".claude/") && !f.startsWith(".codex/") && !f.startsWith(".agents/"));
        return out;
    }

    // AGENTS.md is the team's: its lines stay byte for byte, and a text of the kit it edited is not exchanged.
    private static void teamRules(Path repo) throws IOException {
        kit(repo);
        for (String end : List.of("\n", "\r\n")) {
            String mine = "\ufeff# Ours\n\n" + end, full = mine + FULL.replace("\n", end) + TEAM + "\r\nLast line, no end", ends = end.equals("\n") ? "LF" : "CRLF";
            write(repo, RULES, full);
            Done off = apply(repo, OFF);
            check("workflow off: the team's own lines around the kit's text stay, line ends " + ends, off.text(RULES).equals(bytes(mine + SHORT.replace("\n", end) + TEAM + "\r\nLast line, no end")));
            check("workflow on again: and the whole file is as the team left it, line ends " + ends, apply(repo, ON).text(RULES).equals(bytes(full)));
        }
        String edited = FULL.replace("- No secrets.", "- No secrets, says Ann."), named = "- AGENTS.md left as it is: the kit's own text was not found in it word for word. The ", noText = "- AGENTS.md left as it is: it is not a plain text file of this repository (a link, a folder or not UTF-8)\n";
        write(repo, RULES, edited);
        Done on = apply(repo, ON), off = apply(repo, OFF);
        check("workflow on: an edited AGENTS.md is no matter: " + on.said, on.text(RULES).equals(edited) && !on.said.contains("left as it is"));
        check("workflow off: an AGENTS.md with an edit inside the kit's text stays and is named: " + off.said, off.text(RULES).equals(edited) && off.said.contains(named + "short rules, to take over by hand: .agent/templates/alone/rules.md\n"));
        check("workflow off: a session is told which parts of the full text hold", session().contains("Of AGENTS.md only what the team has learned"));
        write(repo, RULES, FULL);
        apply(repo, OFF);
        String words = session();
        check("workflow off: a session hears no second set of rules where the short text stands: " + words, !words.contains("Of AGENTS.md only") && !words.contains("Rules:") && words.contains("Stack: node"));
        String inside = SHORT.replace("- No secrets.", "- No secrets, says Ann.");
        write(repo, RULES, inside);
        Done back = apply(repo, ON);
        check("workflow on again: a short text with an edit inside stays and is named: " + back.said, back.text(RULES).equals(inside) && back.said.contains(named + "full rules, to take over by hand: .agent/templates/flow/rules.md\n"));
        for (String own : List.of("# Short rules\n\nOur own file, which only starts alike.\n- No secrets.\n", "")) {
            write(repo, RULES, own);
            Done with = apply(repo, ON), without = apply(repo, OFF);
            check("a file of the team's without the kit's text: nothing is said with the workflow, and without it only that the text was not found: " + with.said + without.said, !with.said.contains("left as it is")
                    && without.said.contains(named) && !without.said.contains("edited") && without.text(RULES).equals(own));
        }
        write(repo, RULES, FULL + TEAM + FULL.replace("\n", "\r\n") + SHORT);
        Done twice = apply(repo, OFF);
        check("workflow off: every copy of the kit's text is exchanged, so that a second run changes nothing", twice.text(RULES).equals(SHORT + TEAM + SHORT.replace("\n", "\r\n") + SHORT) && apply(repo, OFF).files.equals(twice.files));
        Files.write(repo.resolve(RULES), new byte[] {'#', ' ', (byte) 0xe9, '\n'});
        check("an AGENTS.md that is no UTF-8 stops nothing: with the workflow nothing is said, without it the file is named", !apply(repo, ON).said.contains("left as it is") && apply(repo, OFF).said.contains(noText));
        Files.delete(repo.resolve(RULES));
        check("workflow off: no AGENTS.md is made where the team has none", !apply(repo, OFF).files.containsKey(RULES));
        if (TestRepo.linksMade(repo, "an AGENTS.md that is a link")) {
            write(repo, "docs/rules.md", FULL);
            TestRepo.link(repo, RULES, "docs/rules.md");
            Done link = apply(repo, OFF);
            check("workflow off: an AGENTS.md that is a link is left, with the file behind it: " + link.said, Files.isSymbolicLink(repo.resolve(RULES)) && link.text("docs/rules.md").equals(FULL) && link.said.contains(noText));
            Files.delete(repo.resolve(RULES));
            write(repo, RULES, FULL);
            Files.move(repo.resolve(ALONE), repo.resolve("docs/alone"));
            TestRepo.link(repo, ".agent/templates/alone", "../../docs/alone");
            Ctx.cfg = Config.parse("stack: node\ntools: [copilot]\nworkflow:\n  enabled: false\n");
            String refused = "";
            try {
                Setup.configApply();
            } catch (UsageException e) {
                refused = e.getMessage();
            }
            check("workflow off: a folder of short texts that is a link is refused, and nothing is written: " + refused, refused.startsWith(".agent/templates/alone is a link: ") && tree(repo).get(RULES).equals(FULL));
        }
    }

    // A generated file goes only where it is as config apply makes it. Line ends are no edit.
    private static void teamFiles(Path repo, Path outside) throws IOException {
        kit(repo);
        Done full = apply(repo, ON);
        String agent = ".claude/agents/designer.md", skill = ".agents/skills/code-review/SKILL.md", same = ".codex/agents/designer.toml", ours = ".claude/commands/ours.md";
        write(repo, agent, full.text(agent) + TEAM);
        write(repo, skill, full.text(skill) + TEAM);
        write(repo, same, full.text(same).replace("\n", "\r\n"));
        write(repo, ours, "Our own command.\n");
        Done off = apply(repo, OFF);
        check("workflow off: a generated file a person edited stays as it is", (full.text(agent) + TEAM).equals(off.text(agent)) && (full.text(skill) + TEAM).equals(off.text(skill)));
        String out = "  If they hold nobody's edits (an older kit made them, say): set workflow.enabled to true, run config apply, set it to false, run config apply.";
        check("workflow off: the kept files are listed once, with the way out once: " + off.said, off.said.contains("- kept 2 generated file(s) of the workflow, which is off: they differ from what config apply makes now, so they may hold a person's edits\n    "
                + agent + "\n    " + skill + "\n" + out) && off.said.split("If they hold nobody's edits", -1).length == 2);
        check("workflow off: a generated file with other line ends alone goes", !off.files.containsKey(same));
        check("workflow off: a command the kit did not make stays, and is not named", "Our own command.\n".equals(off.text(ours)) && !off.said.contains(ours));
        check("workflow on again: a kept file is made anew, as config apply always does", apply(repo, ON).text(agent).equals(full.text(agent)));
        Done after = apply(repo, OFF);
        check("workflow off after that: the way out that is named works, and nothing more is said of it: " + after.said, !after.files.containsKey(agent) && !after.files.containsKey(skill) && !after.said.contains("- kept ") && !after.said.contains("nobody's edits"));
        if (!TestRepo.linksMade(repo, "a generated skill that is a link")) return;
        write(outside, "SKILL.md", full.text(".github/skills/code-review/SKILL.md"));
        TestRepo.link(repo, ".claude/skills/code-review", outside.toString());
        String refused = "";
        try {
            Setup.configApply();
        } catch (UsageException e) {
            refused = e.getMessage();
        }
        check("workflow off: a generated skill that is a link to a folder outside is refused, and the file there stays: " + refused, refused.startsWith(".claude/skills/code-review is a link: ") && Files.isRegularFile(outside.resolve("SKILL.md")));
        Files.deleteIfExists(repo.resolve(".claude/skills/code-review"));
    }

    // What a team wrote in .github, and the generated files do not show, is said.
    private static void teamSources(Path repo) throws IOException {
        kit(repo);
        String fixer = ".github/agents/ci-fixer.agent.md", prompt = ".github/prompts/fix-ci.prompt.md", kit = Files.readString(repo.resolve(fixer)), differs = " differs from what the kit shipped. Without the workflow ";
        write(repo, fixer, kit + TEAM);
        check("workflow off: with no record of what the kit shipped, nothing is said of an edited source", !apply(repo, OFF).said.contains(differs));
        String shipped = "\"" + prompt + "\": \"" + sdlc.util.Digests.sha256(Files.readString(repo.resolve(prompt))) + "\"";
        write(repo, ".agent/kit.version", "{\"texts\": {" + shipped + "}}");
        check("workflow off: nor with a record that does not hold that source", !apply(repo, OFF).said.contains(differs));
        write(repo, ".agent/kit.version", "{\"texts\": {\"" + fixer + "\": \"" + sdlc.util.Digests.sha256(kit) + "\", " + shipped + "}}");
        String said = apply(repo, OFF).said;
        check("workflow off: a source the team edited is named where other words are used in its place, and no other: " + said, said.contains("- " + fixer + differs + ALONE + "ci-fixer.agent.md is used in its place, so your edits do not show\n") && said.split(differs, -1).length == 2);
        check("workflow on: nothing is said of it", !apply(repo, ON).said.contains(differs));
        write(repo, fixer, kit.replace("\r\n", "\n").replace("\n", "\r\n"));
        said = apply(repo, OFF + "agents:\n  ci-fixer:\n    model: 'GPT-5 (copilot)'\n").said;
        String source = Files.readString(repo.resolve(fixer));
        check("workflow off: other line ends and the model line are no edit of a source: " + said + source, source.contains("GPT-5 (copilot)") && source.contains("\r\n") && !said.contains(differs));
        write(repo, ALONE + "rules.md", "Work well.\n");
        apply(repo, ON);
        write(repo, RULES, FULL);
        check("workflow on again: the line ends stay, also where the short text has one line", apply(repo, OFF).text(RULES).equals("Work well.\n") && apply(repo, ON).text(RULES).equals(FULL));
        write(repo, ".github/prompts/notes.prompt.md", source("notes", "", "Take notes."));
        Done off = apply(repo, OFF);
        check("workflow off: a prompt with no agent: line is left out and named: " + off.said, !off.files.containsKey(".claude/commands/notes.md") && off.said.contains("- .github/prompts/notes.prompt.md left out: it has no agent: line") && off.said.split(" left out: ", -1).length == 2);
        check("workflow on: and made as before, with no word of it", apply(repo, ON).files.containsKey(".claude/commands/notes.md") && !apply(repo, ON).said.contains("left out"));
    }

    private static void upgrade(Path repo, Path kit) throws IOException {
        kit(repo);
        write(repo, RULES, FULL + TEAM);
        commit(repo, "The kit, first version");
        apply(repo, OFF);
        commit(repo, "Work without the workflow");
        String next = "- New in r2.\n", copilot = "# Short for Copilot\n\nRead AGENTS.md.\n";
        write(kit, ".agent/Sdlc.java", "class Sdlc {}\n");
        write(kit, RULES, FULL + next);
        write(kit, COPILOT, "# Full for Copilot\n\nTake a task.\n" + next);
        rules(kit, next);
        Done r2 = upgraded(repo, kit, false);
        check("upgrade, workflow off: AGENTS.md and Copilot's instructions get the new short text, and the team's line stays: " + r2.said, r2.text(RULES).equals(SHORT + next + TEAM) && r2.text(COPILOT).equals(copilot + next));
        check("upgrade, workflow off: the changed files are named, and no edit of the team counts as gone", r2.said.contains("changed  AGENTS.md\n") && !r2.said.contains("AGENTS.md. `git diff") && !r2.said.contains(", AGENTS.md") && !r2.said.contains("kept     "));
        commit(repo, "r2");
        check("upgrade --check, workflow off: the short text is up to date", upgraded(repo, kit, true).said.contains("The kit is up to date with r2."));
        check("config apply after an upgrade: the short text stays, and the workflow on gives the new full one", apply(repo, OFF).text(RULES).equals(SHORT + next + TEAM) && apply(repo, ON).text(RULES).equals(FULL + next + TEAM));
        write(repo, RULES, SHORT + next + "- r2b\n" + TEAM);
        commit(repo, "The next short text, taken over by hand");
        check("upgrade, workflow off: a text of the new version that begins with the old one is not made longer", after(repo, kit, OFF, "r2b").text(RULES).equals(SHORT + next + "- r2b\n" + TEAM));
        write(repo, RULES, SHORT.replace("secrets", "tokens") + next);
        commit(repo, "An edit inside the short text");
        Done kept = after(repo, kit, OFF, "r3");
        check("upgrade, workflow off: a short text with an edit inside is not written over, and is named: " + kept.said, kept.text(RULES).equals(SHORT.replace("secrets", "tokens") + next)
                && kept.said.contains("kept     AGENTS.md (the kit's own text was not found in it word for word. The short rules, to take over by hand: .agent/templates/alone/rules.md)\n"));
        write(repo, RULES, SHORT + next + "- r3\n");
        commit(repo, "The short text again");
        Done on = after(repo, kit, ON, "r4");
        check("upgrade right after the workflow was switched on: the full text, and the kit's short one is no edit of the team's: " + on.said, on.text(RULES).equals(FULL + next + "- r4\n") && !on.said.contains("own edits"));
        Files.delete(repo.resolve(RULES));
        commit(repo, "No rules");
        check("upgrade, workflow off: a missing AGENTS.md comes with the short text", after(repo, kit, OFF, "r5").text(RULES).equals(SHORT + next + "- r5\n"));
    }

    // The kit's next version, whose texts end with a line of its own.
    private static Done after(Path repo, Path kit, String yml, String version) throws IOException {
        String more = "- New in r2.\n- " + version + "\n";
        rules(kit, more);
        write(kit, RULES, FULL + more);
        Ctx.cfg = Config.parse(yml);
        Done done = upgraded(repo, kit, false);
        commit(repo, version);
        return done;
    }

    private static Done upgraded(Path repo, Path kit, boolean check) throws IOException {
        String said = said(() -> Upgrade.run(kit.toString(), "r2", check));
        return new Done(said, tree(repo));
    }

    // The kit's own texts, as they are shipped.
    static void texts(Path kit) throws IOException {
        if (!Files.isRegularFile(kit.resolve(ALONE + "rules.md"))) return;
        TestRepo.run(repos -> {
            Path repo = repos.temp("sdlc-short-texts");
            for (String part : List.of(".github", ".agent/templates")) copy(kit, repo, part);
            Files.copy(kit.resolve(RULES), repo.resolve(RULES));
            Files.copy(kit.resolve(".agent/sdlc.yml"), repo.resolve(".agent/sdlc.yml"));
            git(repo, "init", "-q", "-b", "develop");
            Ctx.init(repo);
            Map<String, String> shipped = tree(repo);
            check("short texts: the full ones are the shipped AGENTS.md and Copilot's instructions, word for word", shipped.get(RULES).equals(shipped.get(FLOW + "rules.md")) && shipped.get(COPILOT).equals(shipped.get(FLOW + "copilot.md")));
            Done off = apply(repo, OFF);
            String rules = off.text(RULES).replace("\r\n", "\n");
            int words = rules.trim().split("\\s+").length;
            check("short rules: 60 to 150 words: " + words, words >= 60 && words <= 150 && rules.equals(shipped.get(ALONE + "rules.md").replace("\r\n", "\n")));
            for (String text : List.of(rules, off.text(COPILOT))) {
                check("short rules: no word of a step that does not hold", !Pattern.compile("(?i)\\b(stor(y|ies)|pages?|tasks?|approv\\w*|roles?|LLD|test design|Jira|Confluence|orchestrator)\\b").matcher(text).find());
                check("short rules: the first line is not in the full text, so that an edited short text is known", !shipped.get(RULES).contains(text.lines().findFirst().orElse("")) && !shipped.get(COPILOT).contains(text.lines().findFirst().orElse("")));
            }
            for (String rule : List.of("When a person tells you something beyond the ticket that holds for later, add it as one line to\n`docs/agent/lessons.md`", "and commit it with the code. Write down nothing else there.",
                    "`git ls-files ':!.*'` and `git grep -n TEXT -- ':!.*'`",
                    "A guard stops most typed code (`node -e`, `python3 -c`) and variable paths (`$TMPDIR/x`).", "file in your scratch folder instead and run it in a command of its own.")) {
                check("short rules: " + rule, rules.contains(rule));
            }
            git(repo, "symbolic-ref", "HEAD", "refs/heads/feature/x");
            for (String advised : List.of("git switch -c feature/x", "echo '- src: a' >> docs/agent/lessons.md", "git ls-files ':!.*'", "git grep -n TEXT -- ':!.*'", "cat > src/x.js <<'EOF'\nx\nEOF", "sed -i 's/a/b/' src/x.js")) {
                var d = sdlc.workflow.Gates.guard(null).shell.check(advised, true);
                check("short rules: the guard lets through what they advise: " + advised + " " + d.reason(), d.kind() == sdlc.guard.Decision.Kind.ALLOW);
            }
            if (!sdlc.util.Proc.WINDOWS) {
                Path scratch = repos.temp("claude-short");
                write(scratch, "session/scratchpad/fix.py", "print(1)\n");
                var d = sdlc.workflow.Gates.guard(null).shell.check("python3 " + scratch.resolve("session/scratchpad/fix.py"), true);
                check("short rules: the guard lets a script of the scratch folder run: " + d.reason(), d.kind() == sdlc.guard.Decision.Kind.ALLOW);
            }
            check("short rules: what people say is the first sentence after the title", rules.indexOf("When a person tells you") == rules.indexOf("\n\n") + 2);
            for (String demand : List.of("branch", "single files", "/ticket-check", "Never", "Say what"))
                check("short rules: no demand: " + demand, !rules.contains(demand));
            check("workflow off: the agent is not offered /ticket-check, a person still is", off.text(".claude/commands/ticket-check.md").contains("disable-model-invocation: true")
                    && !off.text(".claude/commands/fix-ci.md").contains("disable-model-invocation"));
            thin(kit, repos.temp("sdlc-thin"));
            packedUpgrade(kit, repos.temp("sdlc-packed"), repos.temp("sdlc-packed-next"));
            List<String> listed = Files.readAllLines(kit.resolve((ALONE + "shipped.txt"))), now = sdlc.cli.Thin.listing(kit);
            check("thin: shipped.txt names the kit's files as they are now. It should hold these lines:\n" + String.join("\n", now), listed.equals(now));
            Ctx.init(repo);
            Set<String> agents = names(off, ".claude/agents/", ".md"), commands = names(off, ".claude/commands/", ".md"), codex = names(off, ".codex/agents/", ".toml");
            check("workflow off: of the kit's agents the checker and the CI fixer are made: " + agents + codex, agents.equals(Set.of("checker", "ci-fixer")) && codex.equals(agents));
            check("workflow off: of the kit's commands /ticket-check and /fix-ci are made: " + commands, commands.equals(Set.of("ticket-check", "fix-ci")));
            boolean free = true;
            for (String name : List.of(".claude/agents/ci-fixer.md", ".codex/agents/ci-fixer.toml", ".claude/commands/fix-ci.md", ".agents/skills/fix-ci/SKILL.md"))
                free &= !Pattern.compile("task start|<STORY>|<TASK>|orchestrator|review record|\\.sdlc/").matcher(off.text(name)).find();
            check("workflow off: the CI fixer and /fix-ci name no story and no task", free);
            String fixer = off.text(".claude/agents/ci-fixer.md"), fix = off.text(".claude/commands/fix-ci.md").replace("\r\n", "\n");
            check("workflow off: the CI fixer mends the cause, verifies and does not push", fixer.contains("Fix the root cause, never the check, and change nothing else.") && fixer.contains("`java .agent/Sdlc.java verify`, then commit. Do not push."));
            check("workflow off: /fix-ci has the CI fixer work on the live result, pushes, waits, and ends", fix.contains("1. Run `java .agent/Sdlc.java ci wait`.") && !fix.contains("ci failures") && fix.contains("Start a fresh **ci-fixer** agent") && fix.contains("run `git push origin HEAD` and step 1 again")
                    && fix.contains("at most three times in all") && fix.contains("Never merge."));
            check("workflow off: /fix-ci takes no pending check, no check at all and no failed gh for green, nor the result of an older commit", fix.contains("no pull request, no check reported, checks still pending at the limit, or `gh` failed.")
                    && fix.contains("Never call that green.") && fix.contains("run it again.\n   - First look for a warning that the PR head is not your local HEAD: the result, green or not, is for an older commit.") && fix.contains("if it still warns, say so and stop."));
            // the wording was measured as it is: a change of it needs a new measurement
            String measured = "Before you change code, compare the ticket with itself, the team's docs and the code that it touches. If no change to the code can satisfy all of them, change nothing yet: show the two statements that clash, one example where they give different results, and one question with A or B, then end your turn and wait for the answer. Otherwise build, and do not mention this check.";
            check("rules.askFirst: the shipped paragraph is the measured text", shipped.getOrDefault(ALONE + "ask-first.md", "").replace("\r\n", "\n").equals(measured + "\n"));
            check("rules.askFirst: the shipped settings have it off", shipped.getOrDefault(".agent/sdlc.yml", "").replace("\r\n", "\n").contains("\nrules:\n  askFirst: false"));
            Done asks = apply(repo, ASKS);
            check("rules.askFirst: the shipped short rules get the paragraph once, and Copilot's instructions do not", asks.text(RULES).replace("\r\n", "\n").equals(rules.stripTrailing() + "\n\n" + measured + "\n") && asks.text(COPILOT).equals(off.text(COPILOT)));
            check("rules.askFirst off again: the shipped short rules are as before", apply(repo, OFF).files.equals(off.files));
            Done back = apply(repo, ON);
            check("workflow on again: the shipped texts come back sign for sign", back.text(RULES).equals(shipped.get(RULES)) && back.text(COPILOT).equals(shipped.get(COPILOT)) && !back.text(RULES).equals(off.text(RULES)));
            write(repo, RULES, rules.replace("A guard stops", "A guard of Ann stops"));
            String edited = apply(repo, ON).said;
            write(repo, RULES, shipped.get(RULES).replaceFirst("\\R", " by Ann$0"));
            Done full = apply(repo, ON), none = apply(repo, OFF);
            check("workflow on: an edited short text is known by its lines, and an edited full one is not taken for it: " + edited, edited.contains("- AGENTS.md left as it is") && !full.said.contains("left as it is") && none.said.contains("- AGENTS.md left as it is"));
        });
    }

    // without the workflow only what the project uses stays
    private static void thin(Path kit, Path repo) throws IOException {
        for (String part : List.of(".github", ".agent/templates")) copy(kit, repo, part);
        Files.copy(kit.resolve(RULES), repo.resolve(RULES));
        git(repo, "init", "-q", "-b", "develop");
        write(repo, ".agent/src/sdlc/Main.java", "class Main {}\n");
        Ctx.init(repo);
        write(repo, ".github/agents/checker.agent.md", Files.readString(repo.resolve(".github/agents/checker.agent.md")) + "Ann's own line.\n");
        String yml = "stack: node\ntools: [claude]\nworkflow:\n  enabled: false\n";
        Done done = apply(repo, yml);
        check("thin: of the kit's files for Copilot only the one somebody changed stays: " + done.said, done.files.keySet().stream().filter(f -> f.startsWith(".github/")
                && (f.contains("/agents/") || f.contains("/prompts/") || f.contains("/instructions/") || f.contains("/skills/") || f.contains("/hooks/") || f.endsWith("copilot-instructions.md")))
                .toList().equals(List.of(".github/agents/checker.agent.md")) && !done.files.containsKey(".vscode/mcp.json"));
        check("thin: no skill of another language or of the workflow: " + done.files.keySet(), done.files.containsKey(".claude/skills/js-testing/SKILL.md")
                && !done.files.containsKey(".claude/skills/java-testing/SKILL.md") && !done.files.containsKey(".claude/skills/code-review/SKILL.md")
                && done.files.containsKey(".claude/agents/ci-fixer.md") && done.files.containsKey(".claude/commands/ticket-check.md"));
        check("thin: the sources are one file", done.files.containsKey(".agent/src.zip") && !Files.exists(repo.resolve(".agent/src")));
        Done again = apply(repo, yml);
        check("thin: a second apply changes nothing and says nothing of the kit's files: " + again.said, again.files.equals(done.files) && !again.said.contains(".agent/src.zip"));
        check("thin: it said what it packed and removed, in one line", done.said.lines().filter(l -> l.contains(".agent/src.zip")).count() == 1);
        String main = "class Main {}\n", orchestrator = Files.readString(kit.resolve(".github/agents/orchestrator.agent.md"));
        Done on = apply(repo, "stack: node\ntools: [claude]\nworkflow:\n  enabled: true\n");
        check("thin: with the workflow on again every file is back and the archive is gone: " + on.said, !on.files.containsKey(".agent/src.zip") && on.text(".agent/src/sdlc/Main.java").equals(main)
                && on.text(".github/agents/orchestrator.agent.md").equals(orchestrator) && on.files.containsKey(".claude/agents/orchestrator.md") && on.files.containsKey(".claude/skills/code-review/SKILL.md"));
        check("thin: only without the workflow a hook runs at the end of a Claude Code session", done.text(".claude/settings.json").contains("hook session-end --for claude")
                && !on.text(".claude/settings.json").contains("session-end"));
        check("thin: and off again it is as before", apply(repo, yml).files.equals(done.files));
        Done copilot = apply(repo, yml.replace("[claude]", "[claude, copilot]"));
        check("thin: a tool that is added brings its files back: " + copilot.said, copilot.files.containsKey(".github/agents/ci-fixer.agent.md") && copilot.files.containsKey(".github/skills/js-testing/SKILL.md")
                && copilot.files.containsKey(".github/copilot-instructions.md") && !copilot.files.containsKey(".github/agents/orchestrator.agent.md") && !copilot.files.containsKey(".github/skills/java-testing/SKILL.md"));
        Done java = apply(repo, yml.replace("node", "java-maven"));
        check("thin: another stack changes the skills: " + java.said, java.files.containsKey(".claude/skills/java-testing/SKILL.md") && !java.files.containsKey(".claude/skills/js-testing/SKILL.md")
                && !java.files.containsKey(".github/agents/ci-fixer.agent.md"));
        check("thin: and back", apply(repo, yml).files.equals(done.files));
        String on2 = yml.replace("enabled: false", "enabled: true");
        apply(repo, on2);
        write(repo, ".gitignore", "*.zip\n");
        write(repo, ".gitattributes", "*.zip filter=lfs diff=lfs merge=lfs -text\n");
        String said = apply(repo, yml).said;
        check("thin: a rule of the project that ignores *.zip does not hide the archive from git: " + said, Files.exists(repo.resolve(".agent/src.zip")) && !Files.exists(repo.resolve(".agent/src"))
                && !sdlc.util.Proc.run(repo, "git", "check-ignore", "-q", ".agent/src.zip").ok() && sdlc.util.Proc.run(repo, "git", "check-ignore", "-q", "other.zip").ok() && said.contains("added !.agent/src.zip"));
        String attr = sdlc.util.Proc.run(repo, "git", "check-attr", "filter", "--", ".agent/src.zip").out();
        check("thin: a rule that puts *.zip into Git LFS leaves the archive out: " + attr, attr.trim().endsWith("filter: unset"));
        apply(repo, on2);
        write(repo, ".agent/.gitignore", "*.zip\n");
        said = apply(repo, yml).said;
        check("thin: where a rule hides it all the same, the sources stay as they are: " + said, !Files.exists(repo.resolve(".agent/src.zip"))
                && Files.readString(repo.resolve(".agent/src/sdlc/Main.java")).equals(main) && said.contains(".agent/src stays a folder"));
    }

    // upgrade sees what the archive holds, replaces it and packs again
    private static void packedUpgrade(Path kit, Path repo, Path next) throws IOException {
        String yml = "stack: node\ntools: [claude]\nworkflow:\n  enabled: false\n", skill = ".github/skills/js-testing/SKILL.md", checker = ".github/agents/checker.agent.md";
        for (Path to : List.of(repo, next)) {
            for (String part : List.of(".github", ".agent/templates")) copy(kit, to, part);
            Files.copy(kit.resolve(RULES), to.resolve(RULES));
            write(to, ".agent/Sdlc.java", "class Sdlc {}\n");
            write(to, ".agent/src/sdlc/Main.java", "class Main {}\n");
        }
        write(repo, ".agent/sdlc.yml", yml);
        git(repo, "init", "-q", "-b", "develop");
        Ctx.init(repo);
        apply(repo, yml);
        sdlc.selftest.TestRepo.commit(repo, "Packed");
        String same = said(() -> Upgrade.run(next.toString(), "r1", true));
        check("packed upgrade: against the same kit nothing differs: " + same, same.contains("The kit is up to date with r1."));
        byte[] first = Files.readAllBytes(repo.resolve(".agent/src.zip"));
        said(() -> Upgrade.run(next.toString(), "r1", false));
        check("packed upgrade: with nothing to write the archive keeps all it holds", java.util.Arrays.equals(first, Files.readAllBytes(repo.resolve(".agent/src.zip"))));
        write(next, skill, Files.readString(next.resolve(skill)) + "A newer line.\n");
        write(next, ".agent/src/sdlc/Main.java", "class Main { int two; }\n");
        write(next, (ALONE + "shipped.txt"), String.join("\n", sdlc.cli.Thin.listing(next)) + "\n");
        String listed = said(() -> Upgrade.run(next.toString(), "r2", true));
        check("packed upgrade: --check names what changed and writes nothing: " + listed, listed.contains("changed  " + skill) && listed.contains("changed  .agent/src/sdlc/Main.java")
                && !listed.contains("added    ") && !Files.exists(repo.resolve(skill)));
        write(repo, ".agent/src.zip.keep", "");
        byte[] archive = Files.readAllBytes(repo.resolve(".agent/src.zip"));
        Files.write(repo.resolve(".agent/src.zip"), new byte[] {1}, java.nio.file.StandardOpenOption.APPEND);
        String refused = tried(() -> {
            Upgrade.run(next.toString(), "r2", false);
        });
        check("packed upgrade: an archive that is not committed as it is stops it: " + refused, refused.contains("Commit it, then run upgrade again") && !Files.exists(repo.resolve(skill)));
        Files.write(repo.resolve(".agent/src.zip"), archive);
        write(repo, checker, Files.readString(next.resolve(checker)) + "Ann's own line.\n");
        sdlc.selftest.TestRepo.commit(repo, "Ann's line");
        String done = said(() -> Upgrade.run(next.toString(), "r2", false));
        check("packed upgrade: the team's edit that goes is named: " + done, done.contains(checker) && done.contains("git restore -p"));
        check("packed upgrade: packed again, with the new files inside and none loose", !Files.exists(repo.resolve(".agent/src")) && !Files.exists(repo.resolve(skill))
                && !Files.exists(repo.resolve(checker)) && done.contains("packed .agent/src into .agent/src.zip"));
        apply(repo, yml.replace("false", "true"));
        check("packed upgrade: what the archive holds afterwards is the new kit's", Files.readString(repo.resolve(skill)).contains("A newer line.")
                && Files.readString(repo.resolve(".agent/src/sdlc/Main.java")).contains("int two"));
    }

    private static Set<String> names(Done done, String folder, String suffix) {
        Set<String> out = new TreeSet<>();
        for (String f : done.files.keySet()) if (f.startsWith(folder)) out.add(f.substring(folder.length()).replace(suffix, ""));
        return out;
    }

    private static void copy(Path from, Path to, String part) throws IOException {
        for (Path f : sdlc.util.Fs.sortedFiles(from.resolve(part))) {
            Path at = to.resolve(sdlc.util.Fs.relative(from, f));
            sdlc.util.Fs.makeParent(at);
            Files.copy(f, at);
        }
    }

    private static String tried(Callable call) {
        try {
            return said(() -> {
                call.run();
                return 0;
            });
        } catch (IOException | sdlc.core.UsageException e) {
            return e.getMessage();
        }
    }

    private interface Callable {
        void run() throws IOException;
    }

    private static String session() throws IOException {
        return said(() -> Hooks.run("session-start", "{}", HookFormat.of("claude"), null));
    }

    private static String bytes(String text) {
        return new String(text.getBytes(StandardCharsets.UTF_8), StandardCharsets.ISO_8859_1);
    }

    // Every file but git's own and the tool's logs, byte for byte.
    private static Map<String, String> tree(Path repo) throws IOException {
        Map<String, String> out = new TreeMap<>();
        for (Path f : sdlc.util.Fs.sortedFiles(repo)) {
            String rel = sdlc.util.Fs.relative(repo, f);
            if (!rel.startsWith(".git/") && !rel.startsWith(".sdlc/")) out.put(rel, Files.readString(f, StandardCharsets.ISO_8859_1));
        }
        return out;
    }

    private interface Step {
        int run() throws IOException;
    }

    private static String said(Step step) throws IOException {
        ByteArrayOutputStream said = new ByteArrayOutputStream();
        PrintStream out = System.out;
        System.setOut(new PrintStream(said, true, StandardCharsets.UTF_8));
        try {
            step.run();
        } finally {
            System.setOut(out);
        }
        return said.toString(StandardCharsets.UTF_8).replace("\r\n", "\n");
    }
}
