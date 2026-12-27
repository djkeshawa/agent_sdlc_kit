package sdlc.workflow;

import java.io.IOException;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import sdlc.core.Ctx;
import sdlc.core.Git;
import sdlc.core.UsageException;
import sdlc.util.Fs;
import sdlc.util.Proc;
import sdlc.util.SafeOut;

/**
 * What a ticket leaves open, asked before any code is written (/ticket-ask). The agent writes one entry for each place where two
 * lines cannot both hold. This command shows an entry to a person only when it is proven: it reads every quoted line itself, and the
 * two answers must give two results. So a rule that an agent made up or remembers wrongly never becomes a question. The answers stay
 * in the repository, where the agent and the later ticket check read them; one whose lines have changed since is out of date.
 */
public final class TicketAsk {
    static final String FOLDER = "docs/agent/ticket-answers/";
    private static final int LIMIT = 1 << 20, LENGTH = 240;
    private static final Pattern KEY = Pattern.compile("[A-Z][A-Z0-9_]*-\\d+");
    private static final Pattern FIELD = Pattern.compile("- ([A-Z][a-z]*):\\s*(.*)");
    private static final Pattern SAYS = Pattern.compile("`?([^\"`]+?)`?(?::(\\d{1,7})(?:-\\d{1,7})?)?`?\\s+\"(.+)\"[.,;]?");
    private static final Pattern CHOICE = Pattern.compile("([AB])\\b[\\s,.:;-]*(.*)");
    private static final Pattern WHO = Pattern.compile("\\([^()]+,\\s*\\d{4}-\\d{2}-\\d{2}\\)");
    private static final Pattern NOBODY = Pattern.compile("nobody to ask:\\s*[AB]\\b.*");
    private static final Pattern DOCUMENT = Pattern.compile(".*\\.(md|markdown|adoc|asciidoc|rst|txt)", Pattern.CASE_INSENSITIVE);

    private record Entry(String question, Map<String, List<String>> fields) {
        String one(String name) {
            return String.join(" ", fields.getOrDefault(name, List.of()));
        }
    }

    // from: where the words stand in the text of the place; new: they are not in the base, only on this branch.
    private record Quote(String place, int line, int from, int to, String sentence, boolean added) {
        String shown() {
            return place + (line > 0 ? ":" + line : "") + (added ? " (new on this branch)" : "") + "  \"" + sentence + "\"";
        }

        boolean overlaps(Quote o) {
            return line > 0 && place.equals(o.place) && added == o.added && from < o.to && o.from < to;
        }
    }

    private final IssueTracker issues;
    private final Map<String, Quotes> texts = new HashMap<>();
    private String ticket = "", base = "";

    public TicketAsk(IssueTracker issues) {
        this.issues = issues;
    }

    public int run(String file) throws IOException {
        Path at = Ctx.root.resolve(file).normalize();
        String rel = at.startsWith(Ctx.root) ? Fs.relative(Ctx.root, at) : "";
        if (!rel.startsWith(FOLDER) || !rel.endsWith(".md")) throw new UsageException("the questions and answers of a ticket lie in " + FOLDER + "<KEY or short name>.md, where the ticket check reads them too");
        if (!Files.isRegularFile(at, LinkOption.NOFOLLOW_LINKS) || !at.toRealPath().startsWith(Ctx.root.toRealPath())) throw new UsageException("no such file: " + rel);
        String text;
        try {
            text = Fs.utf8(at, LIMIT);
        } catch (CharacterCodingException e) {
            text = null;
        }
        if (text == null) throw new UsageException(rel + " is no UTF-8 text of at most 1 MB");
        if (text.lines().anyMatch(l -> l.startsWith("<<<<<<< ") || l.startsWith(">>>>>>> "))) throw new UsageException(rel + " holds a merge that is not finished. Keep the answers of both sides, and ask again where they differ");
        List<Entry> entries = entries(rel, text.replace("\ufeff", ""));
        base = base();

        List<String> open = new ArrayList<>(), bad = new ArrayList<>(), settled = new ArrayList<>();
        Set<String> questions = new HashSet<>();
        for (Entry e : entries) {
            String answer = e.one("Answer");
            boolean asks = answer.isEmpty() || answer.equals("open"), nobody = NOBODY.matcher(answer).matches();
            List<Quote> quotes = new ArrayList<>();
            String problem = !asks && !nobody && !(WHO.matcher(answer).find() && !WHO.matcher(answer).replaceAll("").isBlank())
                    ? "The answer has no name and day. Keep the person's words and add them: `B (Ann, 2026-01-31)`. Where nobody could be asked: `nobody to ask: B`"
                    : !questions.add(e.question.replaceFirst("^\\d+[.)]\\s*", "").toLowerCase(java.util.Locale.ROOT)) ? "The same question stands here twice. Keep one entry, and ask again if the answers differ" : problem(e, quotes, asks);
            if (!problem.isEmpty()) bad.add((asks ? "NOT PROVEN  " : "ASK AGAIN  ") + e.question + "\n   " + problem + "\n");
            else if (asks) open.add(shown(e, quotes));
            else settled.add(e.question + "\n   Answer: " + answer + (nobody ? "   <- the agent's own choice: name it in the pull request" : "") + "\n");
        }
        if (!bad.isEmpty()) {
            for (String b : bad) print(b);
            print("Nothing here is for a person yet. NOT PROVEN: correct the entry from what the file says, or take it out."
                    + "\nASK AGAIN: keep the person's answer. If the file now says what was answered, quote it as it stands now; else set `- Answer: open`.");
            return 2;
        }
        for (String o : open) print((o.equals(open.get(0)) ? (open.size() == 1 ? "One question" : open.size() + " questions") + " before any code (" + ticket + "):\n\n" : "") + o);
        if (open.isEmpty()) print("Nothing open (" + ticket + ").\n\n" + String.join("\n", settled));
        return open.isEmpty() ? 0 : 1;
    }

    private static void print(String text) {
        System.out.println(SafeOut.printable(text, "\n"));
    }

    // Fields may run over several lines; a blank line or the next field ends them.
    private List<Entry> entries(String rel, String text) {
        List<Entry> out = new ArrayList<>();
        List<String> last = null;
        for (String raw : text.split("\\R")) {
            String line = raw.strip();
            Matcher field = FIELD.matcher(line);
            if (line.startsWith("Ticket:")) {
                if (!ticket.isEmpty()) throw new UsageException(rel + " names two tickets. Each ticket has a file of its own");
                ticket = line.substring(7).replace("`", "").strip();
            } else if (line.startsWith("## ")) {
                out.add(new Entry(line.substring(3).strip(), new HashMap<>()));
                last = null;
            } else if (field.matches() && !out.isEmpty()) {
                last = out.get(out.size() - 1).fields.computeIfAbsent(field.group(1), k -> new ArrayList<>());
                last.add(field.group(2).strip());
            } else if (line.isEmpty()) last = null;
            else if (last != null) last.set(last.size() - 1, (last.get(last.size() - 1) + " " + line).strip());
        }
        if (ticket.isEmpty()) throw new UsageException(rel + " names no ticket. Its first line is `Ticket: <KEY>`, `Ticket: <file>` or `Ticket: typed` (the words of this chat)");
        if (plainName(ticket).contains(FOLDER)) throw new UsageException(rel + ": the ticket is " + ticket + ", a file of answers");
        if (out.isEmpty()) throw new UsageException(rel + " holds no question (`## 1. ...?`). A ticket that leaves nothing open needs no file: remove it");
        return out;
    }

    // What keeps the entry from being asked, or empty. An answered one is only read again: do its lines still stand?
    private String problem(Entry e, List<Quote> quotes, boolean asks) throws IOException {
        List<String> says = e.fields.getOrDefault("Says", List.of());
        if (says.isEmpty()) return "It quotes no line: `- Says: <file>:<line> \"<the exact words>\"`, with `ticket` for the ticket";
        for (String s : says) {
            Matcher m = SAYS.matcher(s.replaceAll("[\\u201c\\u201d\\u201e]", "\""));
            if (!m.matches()) return "`- Says: " + s + "` is not `<file>:<line> \"<the exact words>\"`";
            String place = m.group(1).strip();
            boolean ofTicket = place.equals("ticket") || place.equals(ticket);
            if (!asks && !ofTicket && base.isEmpty() && !document(place)) continue; // no base to read: the change itself may have altered the code that was quoted
            String wrong = find(ofTicket ? "ticket" : plainName(place), m.group(2) == null ? 0 : Integer.parseInt(m.group(2)), m.group(3), quotes);
            if (!wrong.isEmpty()) return wrong;
        }
        if (!asks) return "";
        for (int i = 0; i < quotes.size(); i++) for (int j = 0; j < i; j++) if (quotes.get(i).overlaps(quotes.get(j))) return "It quotes the same words twice, so nothing disagrees";
        if (e.one("Example").isBlank()) return "It has no `- Example:`, one input for which the two answers give another result";
        if (e.one("A").isBlank() || e.one("B").isBlank()) return "It needs `- A:` and `- B:`, each with what comes out for the example";
        for (String part : List.of("Example", "A", "B", "Take")) if (e.one(part).length() > LENGTH) return "`- " + part + ":` is longer than " + LENGTH + " signs. Say it in one sentence that a person reads at a glance";
        if (same(e.one("A"), e.one("B"))) return "A and B give the same result, so there is nothing to ask";
        if (!CHOICE.matcher(e.one("Take")).matches()) return "It needs `- Take: A` or `- Take: B` with the reason: the one you would choose";
        return quotes.size() > 1 && e.one("Looked").isBlank() ? "" : looked(e.one("Looked"));
    }

    private static boolean same(String a, String b) {
        return a.replaceAll("[*`\\s.]+", " ").strip().equalsIgnoreCase(b.replaceAll("[*`\\s.]+", " ").strip());
    }

    // One line alone says that something is missing. Then the entry names where the answer was looked for.
    private static String looked(String places) {
        List<String> named = Pattern.compile("[,;`]|\\sand\\s").splitAsStream(places).map(String::strip).filter(p -> !p.isEmpty()).toList();
        if (named.isEmpty()) return "It quotes one line only. Add the line that disagrees with it. If the ticket leaves something out: `- Looked:` with the files where the answer could stand";
        for (String p : named) if (p.matches("[./]+") || !tracked(plainName(p))) return "`- Looked:` names " + p + ", which is no file or folder that git tracks here";
        return "";
    }

    private String find(String place, int line, String words, List<Quote> quotes) throws IOException {
        // A file that may hold a credential is not read: the answer to a guess would give it away.
        if (place.equals("ticket") && ticket.equals("typed")) {
            quotes.add(new Quote("ticket (as typed, not checked)", 0, 0, 0, words, false));
            return "";
        }
        String name = place.equals("ticket") ? "The ticket (" + ticket + ")" : place;
        if (words.replaceAll("[^\\p{L}\\p{N}]", "").length() < 4) return "The quote \"" + words + "\" is too short to prove anything";
        if (!place.equals("ticket") && inside(place) && Gates.guard(null).files.isSecret(place)) return place + " may hold credentials, so it is not read";
        Quotes before = text(place, true), now = text(place, false);
        if (before == null && now == null) return name + " is no text file (UTF-8, at most 1 MB) that git tracks here";
        List<Quotes.Found> at = before == null ? List.of() : before.find(words);
        boolean added = at.isEmpty();
        if (added && now != null) at = now.find(words);
        if (at.isEmpty()) {
            String there = (now == null ? before : now).line(line);
            return name + " does not say \"" + words + "\"" + (there.isEmpty() ? "" : ". Line " + line + " says: " + SafeOut.abbreviate(there, 300)) + "\n   Copy one sentence or line as it stands, with nothing left out";
        }
        List<Integer> lines = at.stream().map(Quotes.Found::line).distinct().toList();
        if (lines.size() > 1 && !lines.contains(line)) return name + " says \"" + words + "\" on lines " + lines.stream().limit(5).map(String::valueOf).collect(Collectors.joining(", ")) + (lines.size() > 5 ? " and more" : "") + ": name the one you mean";
        Quotes.Found f = at.stream().filter(x -> x.line() == line).findFirst().orElse(at.get(0));
        quotes.add(new Quote(place, f.line(), f.from(), f.to(), f.sentence(), added && !place.equals("ticket")));
        return "";
    }

    // The place as it was before this work (at the base), or as it is now; null where there is none. The ticket has only a now.
    private Quotes text(String place, boolean before) throws IOException {
        String id = before + " " + place;
        if (texts.containsKey(id)) return texts.get(id);
        String text = null;
        boolean ofTicket = place.equals("ticket");
        if (ofTicket && before) text = null;
        else if (ofTicket && KEY.matcher(ticket).matches()) text = issues.text(ticket, 50);
        else if (ofTicket && (!possible(ticket) || !Files.isRegularFile(Ctx.root.resolve(ticket)))) throw new UsageException("no such file: " + SafeOut.oneLine(ticket));
        else if (ofTicket) text = plain(Gates.guard(null).files.safeInput(Ctx.root.resolve(ticket).toString()));
        else if (inside(place) && !place.contains(FOLDER) && !Files.isSymbolicLink(Ctx.root.resolve(place))) {
            if (!before) text = tracked(place) ? plain(Ctx.root.resolve(place)) : null;
            else if (!base.isEmpty()) {
                Proc.Raw r = Proc.raw(Ctx.root, null, 60, LIMIT + 1, "git", "show", base + ":" + place);
                String was = r.code() == 0 && r.out().length <= LIMIT ? new String(r.out(), StandardCharsets.UTF_8) : "tree ";
                text = was.startsWith("tree " + base + ":") || was.equals("tree ") ? null : was; // git shows a folder as a tree
            }
        }
        Quotes q = text == null ? null : new Quotes(text, ofTicket || document(place));
        texts.put(id, q);
        return q;
    }

    private static String plain(Path file) throws IOException {
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) return null;
        try {
            return Fs.utf8(file, LIMIT);
        } catch (CharacterCodingException e) {
            return null;
        }
    }

    // Where this work left the base branch, or empty when no base branch is known.
    private static String base() {
        for (String ref : List.of(Git.base(), "origin/main", "origin/master", "develop", "main", "master")) {
            if (!Git.refExists(ref)) continue;
            Proc p = Proc.run(Ctx.root, "git", "merge-base", "HEAD", ref);
            if (p.ok()) return p.out().strip();
        }
        return "";
    }

    private static boolean document(String place) {
        return DOCUMENT.matcher(place).matches();
    }

    // docs/./a.md and docs//a.md are docs/a.md, and on Windows docs\a.md is too.
    private static String plainName(String name) {
        String place = Proc.WINDOWS ? name.replace('\\', '/') : name;
        return (place.startsWith("/") ? "/" : "") + Stream.of(place.split("/")).filter(p -> !p.isEmpty() && !p.equals(".")).collect(Collectors.joining("/"));
    }

    // Some signs no file name here can hold.
    private static boolean possible(String name) {
        try {
            return !Path.of(name).toString().isEmpty();
        } catch (java.nio.file.InvalidPathException e) {
            return false;
        }
    }

    // A name from the project's root on: no full path, and on Windows none with a drive (C:/a.md, C:a.md).
    private static boolean inside(String place) {
        return possible(place) && Path.of(place).getRoot() == null && !place.startsWith("/") && !place.startsWith(":") && !List.of(place.split("/")).contains("..");
    }

    private static boolean tracked(String place) {
        return inside(place) && Proc.run(Ctx.root, "git", "ls-files", "--error-unmatch", "--", ":(literal)" + place).ok();
    }

    private static String shown(Entry e, List<Quote> quotes) {
        StringBuilder s = new StringBuilder(e.question).append('\n');
        for (Quote q : quotes) s.append("   ").append(q.shown()).append('\n');
        if (!e.one("Looked").isBlank()) s.append("   Not settled in: ").append(e.one("Looked").replace("`", "")).append('\n');
        s.append("   Example: ").append(e.one("Example")).append('\n');
        Matcher take = CHOICE.matcher(e.one("Take"));
        boolean chosen = take.matches();
        for (String c : List.of("A", "B")) {
            s.append("     ").append(c).append(": ").append(e.one(c));
            if (chosen && take.group(1).equals(c)) s.append("   <- I would take this").append(take.group(2).isBlank() ? "" : ": " + take.group(2));
            s.append('\n');
        }
        return s.append("   Answer A, B or in your own words.\n").toString();
    }
}
