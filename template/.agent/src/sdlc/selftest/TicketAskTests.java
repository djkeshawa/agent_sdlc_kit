package sdlc.selftest;

import static sdlc.selftest.Asserts.check;
import static sdlc.selftest.TestRepo.commit;
import static sdlc.selftest.TestRepo.git;
import static sdlc.selftest.TestRepo.write;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import sdlc.Main;
import sdlc.core.Config;
import sdlc.core.Ctx;
import sdlc.core.UsageException;
import sdlc.guard.Decision;
import sdlc.workflow.Gates;
import sdlc.workflow.TicketAsk;

// /ticket-ask: a question reaches a person only where the quoted lines stand in the files and the two answers give two results.
final class TicketAskTests {
    private TicketAskTests() {}

    private static final String FOLDER = "docs/agent/ticket-answers/", FILE = FOLDER + "PAY-7.md", OLD = FOLDER + "PAY-1.md", TOTALS = "docs/decisions/0007-totals.md", JSON = "config/shop/config/limits.json", CODE = "src/ship.js";
    private static final String TICKET = "# Free shipping\n\nOrders of 50 EUR or more ship free.\nA voucher is taken off the total.\n";
    private static final String DECISION = "# Totals\n\nAll limits count after discounts.\nEvery amount is **rounded** to\nwhole `cents`   before it is shown.\nRefunds go to the card.\n\nRefunds go to the card.\n";
    private static final String SHIP = "- Says: ticket:3 \"Orders of 50 EUR or more ship free\"\n", RULE = "- Says: " + TOTALS + ":3 \"All limits count after discounts\"\n", LOOKED = "- Looked: " + CODE + ", `docs/decisions`\n";
    private static final String RESULTS = "- Example: an order of 52 EUR with a voucher of 10 %\n- A: 52.00 counts, it ships free\n- B: 46.80 counts, it pays 4.90\n", TAKE = "- Take: B, the decision holds for every limit\n", OPEN = "- Answer: open\n";
    private static final String HEAD = "Ticket: ticket.md\n\n", TITLE = "## 1. Does the 50 EUR count before or after the voucher?\n", ASK = HEAD + TITLE + SHIP + RULE + RESULTS + TAKE + OPEN;
    private static final String SHOWN = "One question before any code (ticket.md):\n\n1. Does the 50 EUR count before or after the voucher?\n   ticket:3  \"Orders of 50 EUR or more ship free.\"\n"
            + "   " + TOTALS + ":3  \"All limits count after discounts.\"\n   Example: an order of 52 EUR with a voucher of 10 %\n     A: 52.00 counts, it ships free\n"
            + "     B: 46.80 counts, it pays 4.90   <- I would take this: the decision holds for every limit\n   Answer A, B or in your own words.\n\n";
    private static final String COMMAND = "java .agent/Sdlc.java ticket-ask " + FILE;

    private static final Fakes.Tracker JIRA = new Fakes.Tracker();

    static void run() throws IOException {
        TestRepo.run(repos -> {
            Path repo = repos.temp("sdlc-ask");
            git(repo, "init", "-q", "-b", "develop");
            write(repo, ".agent/sdlc.yml", "stack: node\n");
            write(repo, "ticket.md", TICKET);
            write(repo, TOTALS, DECISION);
            write(repo, JSON, "{\n  \"shipping\": {\"free\": 50, \"fee\": 4.9}\n}\n");
            write(repo, CODE, "exports.ship = total =>\n  total > 50\t? 0 : 4.9;\n");
            write(repo, OLD, "All limits count before discounts\n");
            boolean links = TestRepo.linksMade(repo, "a quoted file and an answers file that are links");
            if (links) TestRepo.link(repo, "docs/link.md", "decisions/0007-totals.md");
            write(repo, ".git/info/exclude", FILE + "\n");
            commit(repo, "Start");
            write(repo, "docs/draft.md", "All limits count before discounts\n");
            Ctx.init(repo);
            asked(repo);
            places(repo);
            notProven(repo, links);
            incomplete(repo);
            quotes(repo);
            ownEdits(repo);
            tickets(repo);
            answers(repo);
            refused(repo, links);
            safeToPrint(repo);
            guard(repo);
        });
    }

    private static TestOutput ask(Path repo, String text) throws IOException {
        write(repo, FILE, text);
        return TestOutput.both(() -> new TicketAsk(JIRA).run(FILE));
    }

    private static final String HELP = "\n\nNothing here is for a person yet. NOT PROVEN: correct the entry from what the file says, or take it out.\nASK AGAIN: keep the person's answer. If the file now says what was answered, quote it as it stands now; else set `- Answer: open`.\n";

    // Not a word of the question may reach the person: neither its results nor the line that asks for an answer.
    private static boolean kept(TestOutput said, String why) {
        return held(said, "NOT PROVEN", why);
    }

    private static boolean held(TestOutput said, String label, String why) {
        return said.code() == 2 && said.out().startsWith(label + "  1. Does the 50 EUR count before or after the voucher?\n   ") && said.out().contains(why) && said.out().endsWith(HELP)
                && !said.out().contains("Answer A, B") && !said.out().contains("before any code");
    }

    private static boolean shown(TestOutput said, String line) {
        return said.code() == 1 && said.out().startsWith("One question before any code (") && said.out().contains("\n   " + line + "\n") && !said.out().contains("NOT PROVEN");
    }

    private static void asked(Path repo) throws IOException {
        TestOutput said = ask(repo, ASK);
        check("ticket ask: a conflict is shown with file, line, both results and the one to take, exit 1: " + said, said.equals(new TestOutput(1, SHOWN, "")));
        check("ticket ask: the one to take is marked at A too, and without a reason: " + said, ask(repo, ASK.replace(TAKE, "- Take: A\n")).out().contains("     A: 52.00 counts, it ships free   <- I would take this\n     B: 46.80 counts, it pays 4.90\n"));
        String second = "\n" + ASK.substring(HEAD.length()).replace("## 1. Does", "## 2. When does");
        said = ask(repo, ASK + second.replace("All limits", "No limits"));
        check("ticket ask: while one entry is not proven no other is shown: " + said, said.code() == 2 && said.out().startsWith("NOT PROVEN  2. When does") && said.out().endsWith(HELP) && !said.out().contains("1. Does") && !said.out().contains("Answer A, B"));
        said = ask(repo, ASK + second);
        check("ticket ask: two questions are shown together: " + said, said.code() == 1 && said.out().startsWith("2 questions before any code (ticket.md):\n\n1. Does") && said.out().contains("\n2. When does") && said.out().split("Answer A, B or in your own words", -1).length == 3);
        TestOutput twice = ask(repo, ASK + "\n" + ASK.substring(HEAD.length()).replace("## 1.", "## 2."));
        check("ticket ask: the same question twice, as a merge of two branches leaves it, is named: " + twice, twice.code() == 2 && twice.out().startsWith("NOT PROVEN  2. Does the 50 EUR") && twice.out().contains("The same question stands here twice."));
        write(repo, FILE, ASK + second);
        TestOutput whole = TestOutput.both(() -> Main.run(new String[] {"ticket-ask", FILE}, "", repo));
        check("ticket ask: the command itself reads the file and gives its exit code: " + whole, whole.code() == 1 && whole.out().equals(said.out()) && whole.err().isEmpty());
    }

    private static void places(Path repo) throws IOException {
        for (String wrong : List.of(":9", ":3-5", "")) {
            TestOutput said = ask(repo, ASK.replace(TOTALS + ":3", TOTALS + wrong));
            check("ticket ask: words that stand once in the file get their right line, written '" + wrong + "': " + said, shown(said, TOTALS + ":3  \"All limits count after discounts.\""));
        }
        if (sdlc.util.Proc.WINDOWS) {
            TestOutput back = ask(repo, ASK.replace(TOTALS, TOTALS.replace('/', '\\')));
            check("ticket ask: a path of the project written with \\ is shown like others: " + back, shown(back, TOTALS + ":3  \"All limits count after discounts.\""));
        }
        String card = ASK.replace(RULE, "- Says: " + TOTALS + ":4 \"Refunds go to the card\"\n");
        TestOutput said = ask(repo, card);
        check("ticket ask: words that stand on several lines need the right one: " + said, kept(said, TOTALS + " says \"Refunds go to the card\" on lines 6, 8: name the one you mean\n"));
        said = ask(repo, card.replace(":4 ", ":8 "));
        check("ticket ask: words that stand on several lines are shown with the one named: " + said, shown(said, TOTALS + ":8  \"Refunds go to the card.\""));
    }

    private static void notProven(Path repo, boolean links) throws IOException {
        TestOutput said = ask(repo, ASK.replace("All limits count after", "All limits count before"));
        check("ticket ask: words that are not in the document are no question: " + said, kept(said, TOTALS + " does not say \"All limits count before discounts\". Line 3 says: All limits count after discounts.\n   Copy one sentence or line as it stands, with nothing left out\n"));
        said = ask(repo, ASK.replace("50 EUR or more", "60 EUR or more"));
        check("ticket ask: nor words that are not in the ticket: " + said, kept(said, "The ticket (ticket.md) does not say \"Orders of 60 EUR or more ship free\". Line 3 says: "));
        said = ask(repo, ASK.replace("\"All limits count after discounts\"", "\"All\""));
        check("ticket ask: nor a quote of three letters: " + said, kept(said, "The quote \"All\" is too short to prove anything\n"));
        for (String again : List.of(RULE + RULE, "- Says: ticket.md:3 \"50 EUR or more ship free\"\n")) {
            said = ask(repo, ASK.replace(RULE, again));
            check("ticket ask: nor the same words quoted twice: " + said, kept(said, "It quotes the same words twice, so nothing disagrees\n"));
        }
        for (String bare : List.of("- Says: " + TOTALS + ":3 All limits count after discounts\n", "- Says: \"All limits count after discounts\"\n")) {
            said = ask(repo, ASK.replace(RULE, bare));
            check("ticket ask: nor a line without its quotation marks or its file: " + said, kept(said, "` is not `<file>:<line> \"<the exact words>\"`\n"));
        }
        // Each of these files holds the words that are quoted.
        List<String> places = Stream.of("docs/draft.md", "docs/none.md", "docs", "../" + sdlc.util.Fs.name(repo) + "/" + TOTALS, repo.resolve(TOTALS).toString().replace('\\', '/'), links ? "docs/link.md" : "", OLD, "./" + OLD, OLD.replace("/agent/", "//agent/./"), sdlc.util.Proc.WINDOWS ? OLD.replace('/', '\\') : "", "C:" + TOTALS, FILE).filter(p -> !p.isEmpty()).toList();
        for (String place : places) {
            String words = place.equals("docs/draft.md") || place.contains("ticket-answers") ? "All limits count before discounts" : "All limits count after discounts";
            said = ask(repo, ASK.replace(RULE, "- Says: " + place + ":1 \"" + words + "\"\n"));
            check("ticket ask: words from " + place.replace(repo.toString().replace('\\', '/'), "<an absolute path>") + " are no question: " + said, kept(said, (place.contains("//") || place.startsWith("./") || place.contains("\\") ? OLD : place) + " is no text file (UTF-8, at most 1 MB) that git tracks here\n"));
        }
        Files.write(repo.resolve("docs/logo.txt"), new byte[] {'l', 'o', 'g', 'o', (byte) 0xff, '\n'});
        git(repo, "add", "docs/logo.txt");
        said = ask(repo, ASK.replace(RULE, "- Says: docs/logo.txt:1 \"logo\"\n"));
        check("ticket ask: nor words from a file that is no UTF-8: " + said, kept(said, "docs/logo.txt is no text file (UTF-8, at most 1 MB) that git tracks here\n"));
    }

    private static void incomplete(Path repo) throws IOException {
        for (String[] e : new String[][] {{SHIP + RULE, "", "It quotes no line: "}, {"- Example: an order of 52 EUR with a voucher of 10 %\n", "", "It has no `- Example:`"}, {"- A: 52.00 counts, it ships free\n", "", "It needs `- A:` and `- B:`"},
                {"46.80 counts, it pays 4.90", "52.00  Counts, it `ships` free", "A and B give the same result, so there is nothing to ask"}, {TAKE, "", "It needs `- Take: A` or `- Take: B`"}, {"Take: B, the", "Take: Both, the", "It needs `- Take: A` or `- Take: B`"},
                {RULE, "", "It quotes one line only."}, {RULE, "- Looked: ` `, ,\n", "It quotes one line only."}, {RULE, "- Looked: .\n", "`- Looked:` names ., which is no file or folder"}, {"- A: 52.00 counts", "- A: " + "52.00 counts ".repeat(20), "`- A:` is longer than 240 signs."}, {RULE, LOOKED.replace(CODE, "src/fee.js"), "`- Looked:` names src/fee.js, which is no file or folder that git tracks here"}}) {
            TestOutput said = ask(repo, ASK.replace(e[0], e[1]));
            check("ticket ask: '" + e[1].strip() + "' in place of '" + e[0].strip().replace("\n", " / ") + "' is no question: " + said, kept(said, e[2]));
        }
        TestOutput said = ask(repo, ASK.replace(RULE, LOOKED));
        check("ticket ask: one line is enough with the places that were read for the answer: " + said, shown(said, "ticket:3  \"Orders of 50 EUR or more ship free.\"") && said.out().contains("\n   Not settled in: src/ship.js, docs/decisions\n") && !said.out().contains(TOTALS));
        said = ask(repo, ASK.replace(RULE, LOOKED.replace(", ", " and ")));
        check("ticket ask: the places may be joined by a word: " + said, shown(said, "Not settled in: src/ship.js and docs/decisions"));
    }

    private static void quotes(Path repo) throws IOException {
        TestOutput said = ask(repo, ASK.replace(RULE, "- Says: `" + TOTALS + ":5` \"amount is rounded to whole cents before\n  it is **shown**\"\n"));
        check("ticket ask: a quote may run over line breaks, here and in the file, and leave out the marks of Markdown: " + said, shown(said, TOTALS + ":4  \"Every amount is rounded to whole cents before it is shown.\""));
        said = ask(repo, ASK.replace(RULE, "- Says: " + JSON + ":2 \"\"shipping\": {\"free\": 50, \"fee\": 4.9}\"\n"));
        check("ticket ask: a quote may hold quotation marks, and its path one folder's name twice: " + said, shown(said, JSON + ":2  \"\"shipping\": {\"free\": 50, \"fee\": 4.9}\""));
        said = ask(repo, ASK.replace(RULE, "- Says: " + CODE + ":2 \"total > 50\t? 0\"\n"));
        check("ticket ask: a quote may hold a tab, and a line of code is shown whole: " + said, shown(said, CODE + ":2  \"total > 50 ? 0 : 4.9;\""));
        write(repo, "docs/limits.md", """
                # Limits
                - Limits are never
                  counted before discounts, except for gift cards. The 50\u00a0EUR limit is the customer\u2019s \u201cfree\u201d limit \u2013 ask Ann.
                - ~~Limits count twice.~~
                """);
        write(repo, "src/fee.js", "return total * 3;\n");
        commit(repo, "Limits");
        for (String[] q : new String[][] {{"docs/limits.md:3", "counted before discounts", ":3  \"Limits are never counted before discounts, except for gift cards.\"", "a word left out before it"}, {"docs/limits.md:3", "50 EUR limit is the customer's \"free\" limit - ask Ann", ":3  \"The 50 EUR limit is the customer's \"free\" limit - ask Ann.\"", "other spaces, dashes and quotation marks"},
                {"docs/limits.md:4", "Limits count twice", ":4  \"~~Limits count twice.~~\"", "a rule that was struck out"}}) {
            said = ask(repo, ASK.replace(RULE, "- Says: " + q[0] + " \"" + q[1] + "\"\n"));
            check("ticket ask: the person sees the file's own sentence, " + q[3] + ": " + said, said.code() == 1 && said.out().contains("\n   docs/limits.md" + q[2]));
        }
        for (String[] q : new String[][] {{"docs/limits.md:3", "mits are never"}, {"docs/limits.md:3", "ask Ann. Limits count twice"}, {"src/fee.js:1", "return total 3;"}, {"docs/limits.md:3", "Limits are ... before discounts"}}) {
            said = ask(repo, ASK.replace(RULE, "- Says: " + q[0] + " \"" + q[1] + "\"\n"));
            check("ticket ask: '" + q[1] + "' is not what the file says: " + said, kept(said, " does not say \"" + q[1] + "\""));
        }
        write(repo, ".env.production", "API_TOKEN=abc123\n");
        git(repo, "add", "-f", ".env.production");
        said = ask(repo, ASK.replace(RULE, "- Says: .env.production:1 \"API_TOKEN=abc123\"\n"));
        check("ticket ask: a file that may hold credentials is not read, whatever the guess: " + said, kept(said, ".env.production may hold credentials, so it is not read\n") && !said.out().contains("abc123"));
        git(repo, "rm", "-q", "-f", ".env.production");
        for (String file : List.of("ticket.md", TOTALS)) write(repo, file, Files.readString(repo.resolve(file)).replace("\n", "\r\n"));
        said = ask(repo, ASK.replace("\n", "\r\n"));
        check("ticket ask: files with CRLF are read like others: " + said, said.equals(new TestOutput(1, SHOWN, "")));
        git(repo, "checkout", "-q", "--", "ticket.md", TOTALS);
    }

    // What the agent itself wrote on this branch is no rule of the team and not the code of today.
    private static void ownEdits(Path repo) throws IOException {
        git(repo, "switch", "-q", "-c", "free-shipping");
        write(repo, CODE, "exports.ship = total =>\n  total > 60\t? 0 : 4.9;\n");
        TestOutput said = ask(repo, ASK.replace(RULE, "- Says: " + CODE + ":2 \"total > 60\"\n"));
        check("ticket ask: a line that is new on this branch is marked: " + said, shown(said, CODE + ":2 (new on this branch)  \"total > 60 ? 0 : 4.9;\""));
        commit(repo, "Change");
        said = ask(repo, ASK.replace(RULE, "- Says: " + CODE + ":2 \"total > 60\"\n"));
        check("ticket ask: also once it is committed: " + said, said.out().contains(CODE + ":2 (new on this branch)"));
        said = ask(repo, ASK.replace(RULE, "- Says: " + CODE + ":2 \"total > 50\"\n"));
        check("ticket ask: and the code from before this work can still be quoted: " + said, shown(said, CODE + ":2  \"total > 50 ? 0 : 4.9;\""));
        git(repo, "switch", "-q", "develop");
        git(repo, "branch", "-q", "-D", "free-shipping");
    }

    private static void tickets(Path repo) throws IOException {
        TestOutput said = ask(repo, ASK.replace(HEAD, "Ticket: typed\n\n").replace("50 EUR or more", "any amount"));
        check("ticket ask: the words of a typed ticket are shown as not checked: " + said, shown(said, "ticket (as typed, not checked)  \"Orders of any amount ship free\"") && said.out().contains(TOTALS + ":3  \""));
        said = ask(repo, ASK.replace(HEAD, "Ticket: typed\n\n").replace("All limits", "No limits"));
        check("ticket ask: with a typed ticket the other line is checked all the same: " + said, kept(said, TOTALS + " does not say \"No limits count after discounts\"."));
        JIRA.texts.put("PAY-7", "# PAY-7: Free shipping\n\n## Description\n\nOrders of 50 EUR or more ship free\n");
        String jira = ASK.replace(HEAD, "Ticket: `PAY-7`\n\n");
        said = ask(repo, jira);
        check("ticket ask: a Jira key is read from the tracker, with the lines of jira get: " + said, shown(said, "ticket:5  \"Orders of 50 EUR or more ship free\"") && said.out().contains("(PAY-7)"));
        said = ask(repo, jira.replace("- Says: ticket:3", "- Says: PAY-7:3"));
        check("ticket ask: the ticket may be quoted by its key too: " + said, shown(said, "ticket:5  \"Orders of 50 EUR or more ship free\""));
        said = ask(repo, jira.replace("PAY-7", "PAY-8"));
        check("ticket ask: words that are not in the Jira issue are no question: " + said, kept(said, "The ticket (PAY-8) does not say \"Orders of 50 EUR or more ship free\""));
        for (String[] t : new String[][] {{"Ticket: ./" + FILE + "\n\n", " a file of answers"}, {"Ticket: " + FILE.replace("/agent/", "//agent/./") + "\n\n", " a file of answers"}, {HEAD + "Ticket: PAY-7\n", FILE + " names two tickets. Each ticket has a file of its own"}, {"<<<<<<< HEAD\n" + HEAD, " holds a merge that is not finished."}}) {
            String why = refusal(repo, ASK.replace(HEAD, t[0]));
            check("ticket ask: a file that answers itself, two tickets or an open merge is refused: " + why, why.contains(t[1]));
        }
        String missing = refusal(repo, ASK.replace(HEAD, "Ticket: docs/none.md\n\n"));
        check("ticket ask: a ticket file that is not there is named: " + missing, missing.startsWith("no such file: ") && missing.endsWith("none.md"));
    }

    private static void answers(Path repo) throws IOException {
        String ann = ASK.replace(OPEN, "- Says: " + CODE + ":2 \"total > 50\"\n- Answer: B, as `the decision` says (Ann, 2026-01-31), but only in DE\n"), nobody = ASK.replace(OPEN, "- Answer: nobody to ask: B\n");
        String question = "1. Does the 50 EUR count before or after the voucher?\n   Answer: ";
        TestOutput said = ask(repo, ann);
        check("ticket ask: a person's answer leaves nothing open and is shown, exit 0: " + said, said.equals(new TestOutput(0, "Nothing open (ticket.md).\n\n" + question + "B, as `the decision` says (Ann, 2026-01-31), but only in DE\n\n", "")));
        said = ask(repo, nobody);
        check("ticket ask: what the agent settled because nobody was there is named as its own, exit 0: " + said, said.equals(new TestOutput(0, "Nothing open (ticket.md).\n\n" + question + "nobody to ask: B   <- the agent's own choice: name it in the pull request\n\n", "")));
        for (String wrong : List.of("- Answer: B\n", "- Answer: B (Ann)\n", "- Answer: (Ann, 2026-01-31)\n", "- Answer: B (Ann, yesterday)\n", "- Answer: nobody to ask\n", "- Answer: nobody to ask: C\n")) {
            said = ask(repo, ASK.replace(OPEN, wrong));
            check("ticket ask: '" + wrong.strip() + "' lacks a name or a day, and the words are to be kept: " + said, held(said, "ASK AGAIN", "The answer has no name and day. Keep the person's words and add them: `B (Ann, 2026-01-31)`."));
        }
        for (String none : List.of("- Answer:\n", "")) check("ticket ask: '" + none.strip() + "' is an open question", ask(repo, ASK.replace(OPEN, none)).equals(new TestOutput(1, SHOWN, "")));
        git(repo, "switch", "-q", "-c", "work");
        write(repo, CODE, "exports.ship = total => 4.90;\n");
        write(repo, TOTALS, DECISION.replace("after discounts", "after every discount"));
        commit(repo, "The work itself");
        check("ticket ask: an answer stands when the work itself changes the code and the document that were quoted", ask(repo, ann).code() == 0);
        git(repo, "switch", "-q", "develop");
        write(repo, TOTALS, DECISION.replace("after discounts", "before discounts"));
        commit(repo, "The team changes its mind");
        said = ask(repo, ann);
        check("ticket ask: an answer is asked again when the team has changed the rule since: " + said, held(said, "ASK AGAIN", TOTALS + " does not say \"All limits count after discounts\". Line 3 says: All limits count before discounts.\n"));
        git(repo, "reset", "-q", "--hard", "HEAD~1");
        write(repo, "ticket.md", TICKET.replace("50 EUR", "40 EUR"));
        said = ask(repo, nobody);
        check("ticket ask: and when the ticket has changed: " + said, held(said, "ASK AGAIN", "The ticket (ticket.md) does not say \"Orders of 50 EUR"));
        git(repo, "checkout", "-q", "--", "ticket.md");
        git(repo, "branch", "-q", "-D", "work");
        Files.move(repo.resolve(".git/refs/heads/develop"), repo.resolve(".git/refs/heads/other"));
        git(repo, "symbolic-ref", "HEAD", "refs/heads/other");
        write(repo, CODE, "exports.ship = total => 4.90;\n");
        check("ticket ask: with no base branch known, an answer stands after the code that was quoted has changed", ask(repo, ann).code() == 0);
        git(repo, "checkout", "-q", "--", CODE);
        git(repo, "branch", "-q", "-m", "other", "develop");
    }

    private static String refusal(Path repo, String text) throws IOException {
        write(repo, FILE, text);
        return refusal(FILE);
    }

    private static String refusal(String file) {
        String[] why = {""};
        TestOutput said = TestOutput.both(() -> {
            try {
                return new TicketAsk(JIRA).run(file);
            } catch (UsageException e) {
                why[0] = e.getMessage();
                return UsageException.EXIT;
            }
        });
        return said.out().isEmpty() ? why[0] : "said " + said;
    }

    private static void refused(Path repo, boolean links) throws IOException {
        for (String file : List.of("docs/PAY-7.md", FOLDER + "../PAY-7.md", "../PAY-7.md", FOLDER + "PAY-7.txt", "/PAY-7.md")) {
            if (!file.startsWith("..") && !file.startsWith("/")) write(repo, file, ASK);
            String why = refusal(file);
            check("ticket ask: " + file + " is not read: " + why, why.startsWith("the questions and answers of a ticket lie in " + FOLDER + "<KEY or short name>.md"));
        }
        String none = refusal(FOLDER + "PAY-9.md");
        check("ticket ask: an answers file that is not there is named: " + none, none.equals("no such file: " + FOLDER + "PAY-9.md"));
        if (links) {
            write(repo, "docs/PAY-7.md", ASK);
            TestRepo.link(repo, FOLDER + "PAY-9.md", "../../PAY-7.md");
            String link = refusal(FOLDER + "PAY-9.md");
            check("ticket ask: an answers file that is a link is not read: " + link, link.equals("no such file: " + FOLDER + "PAY-9.md"));
        }
        for (String text : List.of(ASK.substring(HEAD.length()), ASK.replace(HEAD, "Ticket:\n\n"))) {
            String why = refusal(repo, text);
            check("ticket ask: a file that names no ticket is refused: " + why, why.startsWith(FILE + " names no ticket."));
        }
        for (String text : List.of(HEAD, HEAD + SHIP + RULE)) {
            String why = refusal(repo, text);
            check("ticket ask: a file with no question is refused: " + why, why.startsWith(FILE + " holds no question (`## 1. ...?`)."));
        }
    }

    // The person reads the output in a terminal, or an agent copies it: nothing of the file may move the cursor, colour a line or turn its direction.
    private static void safeToPrint(Path repo) throws IOException {
        String raw = "\u001b[2K\u0007\u202e\u009b1A", safe = "?[2K???1A";
        TestOutput said = ask(repo, steered(ASK.replace(HEAD, "Ticket: typed\n\n").replace("the decision", "the\n  decision"), raw));
        check("ticket ask: signs that steer a terminal are printed as ? in every part of a question: " + plain(said.out()),
                said.out().equals(steered(SHOWN, safe).replace("(ticket.md)", "(typed)").replace("ticket:3", "ticket (as typed, not checked)").replace("ship free.\"", "ship free\"")));
        for (String line : List.of(RULE.replace("discounts", raw), RULE.replace("docs/", raw + "docs/"), RULE.replace("\"All", raw + "All"))) {
            said = ask(repo, ASK.replace(RULE, line));
            check("ticket ask: and in the words on a line that is not proven: " + plain(said.out()), kept(said, safe) && said.out().equals(plain(said.out())));
        }
        String ticket = refusal(repo, ASK.replace("Ticket: ticket.md", "Ticket: " + raw + "ticket.md"));
        check("ticket ask: and in the name of the ticket: " + plain(ticket), ticket.startsWith("no such file: ") && ticket.endsWith(safe + "ticket.md"));
    }

    private static String steered(String text, String signs) {
        return text.replaceAll("voucher|ship(?=s? free)|\\bcounts|decision holds", signs + "$0");
    }

    private static String plain(String text) {
        return text.replaceAll("[^\\n -~]", "#");
    }

    private static void guard(Path repo) throws IOException {
        for (boolean flow : List.of(true, false)) {
            String with = flow ? ", with the workflow" : ", without the workflow";
            Ctx.cfg = Config.parse("stack: node\n" + (flow ? "" : "workflow:\n  enabled: false\n"));
            Decision edit = Gates.guard(null).files.checkEdit(List.of(FILE));
            check("ticket ask: the guard refuses the answers file on a protected branch and names a branch of its own" + with + ": " + edit, edit.denied() && edit.reason().startsWith("you are on protected branch `develop`. Create a feature branch first: "));
            check("ticket ask: the guard lets the command run there" + with, Gates.guard(null).shell.check(COMMAND).kind() == Decision.Kind.ALLOW);
            git(repo, "switch", "-q", "-c", flow ? "feature/PAY-7-free-shipping" : "free-shipping");
            check("ticket ask: on a branch the answers file is written with no task, and the command runs" + with, Gates.guard(null).files.checkEdit(List.of(FILE)).kind() == Decision.Kind.ALLOW && Gates.guard(null).shell.check(COMMAND).kind() == Decision.Kind.ALLOW);
            git(repo, "switch", "-q", "develop");
        }
    }
}
