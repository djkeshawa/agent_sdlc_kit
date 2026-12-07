package sdlc.check;

import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import sdlc.check.MandateVerdict.Line;
import sdlc.check.MandateVerdict.State;
import sdlc.core.Config;
import sdlc.core.Ctx;
import sdlc.core.Git;
import sdlc.core.Trusted;
import sdlc.core.UsageException;
import sdlc.mandate.Mandate;
import sdlc.util.Proc;
import sdlc.util.SafeOut;

// sdlc check --landed, the reconciler of the base branch: each commit that landed on it, first parent only, is mapped to the record of a verdict on
// its tree, or listed as an exception with why. Like --pr-report it runs nothing of the checkout: it reads git objects, and the records folder as
// data. What git shows (the tree, the change against the first parent, the mandate it brings, the scope, obligations 1 and 2) is worked out again
// and held against the record; the approval and the test results are the record's.
final class Landed {
    private Landed() {}

    private static final Set<String> OPTIONS = Set.of("landed", "records", "since", "max", "out");
    static final long MAX_RECORD_BYTES = 5L << 20;
    static final int MAX_COMMITS = 200;
    private static final int MAX_NAMES = 5;
    private static final String NO_REPLACE = "GIT_NO_REPLACE_OBJECTS";

    // One landed commit: whether a record file of its tree is there; why it is not covered; and what the record says, where it covers it.
    private record Walked(String commit, String tree, String subject, boolean hasRecord, List<String> exceptions, String covered) {}

    static int run(Map<String, String> opt) {
        for (String k : opt.keySet()) {
            if (!OPTIONS.contains(k)) throw new UsageException("--" + k + " does not go with --landed: the base comes from " + Trusted.BASE_VARIABLES.get(0) + ", and nothing is run");
        }
        if (!opt.get("landed").equals("true")) throw new UsageException("--landed takes no value, not '" + opt.get("landed") + "'");
        String records = value(opt, "records", "--records takes the folder that holds the records of verdicts, one <tree>.json each");
        String out = value(opt, "out", "--out takes the file to write the report to");
        String since = value(opt, "since", "--since takes the last commit of the base branch that an earlier run walked");
        if (since != null && since.startsWith("-")) throw new UsageException("--since takes a commit, not '" + since + "'");
        int max = max(opt);
        String event = Trusted.eventBase();
        if (event.isEmpty()) {
            throw new UsageException("--landed takes the base branch from the environment only, and none is set: set " + String.join(", ", Trusted.BASE_VARIABLES)
                    + " (the first that is set counts)");
        }
        String ref = Trusted.baseRef(), name = Trusted.shortName(ref);
        if (!Git.refExists(ref + "^{commit}")) throw new UsageException("the base branch " + name + " is not in this checkout: fetch it first (git fetch origin " + event + ")");
        if (out != null) {
            String link = PrReport.throughLink(Path.of(out));
            if (link != null) throw new UsageException("--out " + out + " " + link + ": the report is not written there");
        }
        String replace = Proc.ENV.get(NO_REPLACE);
        // a replace ref of the checkout would show another commit or tree in the place of the one that landed
        Proc.ENV.put(NO_REPLACE, "1");
        try {
            String tip = rev(ref + "^{commit}");
            Config rules = rules(ref, name);
            Ctx.cfg = rules != null ? rules : Config.parse("stack: java-maven\n");
            write(out, report(name, tip, rules != null, records, since, max));
        } finally {
            if (replace == null) Proc.ENV.remove(NO_REPLACE);
            else Proc.ENV.put(NO_REPLACE, replace);
        }
        return 0;
    }

    private static String report(String name, String tip, boolean rules, String recordsOption, String since, int max) {
        List<String> md = new ArrayList<>();
        md.add("## sdlc check --landed: what landed on " + PrReport.code(name));
        md.add("");
        md.add("- base: " + PrReport.code(name) + " at " + tip + ", named by " + variable());
        md.add("- rules: .agent/sdlc.yml and .agent/org.yml as they are at " + brief(tip) + (rules ? "" : " (there is no .agent/sdlc.yml there, so the defaults)"));
        md.add("- run: nothing of the checkout; git objects and the records folder are read as data");

        String from = null, sinceProblem = null;
        if (since != null) {
            Proc p = Proc.run(Ctx.root, "git", "rev-parse", "--verify", "-q", since + "^{commit}");
            if (!p.ok() || p.out().isBlank()) {
                sinceProblem = "--since " + PrReport.code(since) + " is not a commit of this checkout: the base branch was rewritten and it is gone, or it was never fetched. "
                        + "The newest commits of " + PrReport.code(name) + " are walked";
            } else {
                from = p.out().strip();
                if (!Proc.run(Ctx.root, "git", "merge-base", "--is-ancestor", from, tip).ok()) {
                    sinceProblem = "--since " + from + " is no longer in the history of " + PrReport.code(name) + ": the branch was rewritten after it. The commits after the point "
                            + "where the two histories part are walked";
                }
            }
        }
        String range = from == null ? tip : from + ".." + tip;
        Proc count = Proc.run(Ctx.root, "git", "rev-list", "--first-parent", "--count", range);
        Proc list = Proc.run(Ctx.root, "git", "rev-list", "--first-parent", "--max-count=" + max, range);
        if (!count.ok() || !list.ok()) throw new UsageException("git rev-list failed: " + (count.ok() ? list : count).err().strip());
        long total = Long.parseLong(count.out().strip());
        List<String> commits = list.out().isBlank() ? List.of() : List.of(list.out().strip().split("\\R"));

        Path records = null;
        String recordsLine;
        if (recordsOption == null) {
            recordsLine = "none given (--records), so no commit has a record";
        } else {
            Path dir = Path.of(recordsOption);
            String link = PrReport.throughLink(dir);
            if (Files.isSymbolicLink(dir)) recordsLine = PrReport.code(recordsOption) + ": the folder is a link, so no record was read";
            else if (link != null) recordsLine = PrReport.code(recordsOption) + " " + link + ", so no record was read";
            else if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) recordsLine = PrReport.code(recordsOption) + ": there is no such folder, so no record was read";
            else {
                records = dir;
                recordsLine = PrReport.code(recordsOption) + ", one <tree>.json for each judged tree, read only";
            }
        }

        List<Walked> walked = new ArrayList<>();
        for (String c : commits) walked.add(walk(c, records));
        long withRecord = walked.stream().filter(Walked::hasRecord).count(), covered = walked.stream().filter(w -> w.covered() != null).count();
        md.add("- walked: " + walked.size() + " commit" + (walked.size() == 1 ? "" : "s") + " of " + PrReport.code(name) + ", first parent only, newest first, "
                + (from == null ? "from its tip down" : "after " + from) + (total > walked.size() ? "; " + (total - walked.size()) + " older " + (total - walked.size() == 1 ? "one was" : "ones were")
                + " not walked (--max " + max + ")" : ""));
        md.add("- records: " + recordsLine);
        md.add("- with a record: " + withRecord + " of " + walked.size());
        md.add("- fully covered: " + covered + " of " + walked.size());
        md.add("");
        md.add("### Exceptions");
        md.add("");
        boolean none = sinceProblem == null;
        if (sinceProblem != null) md.add("- " + sinceProblem);
        for (Walked w : walked) {
            if (w.covered() != null) continue;
            none = false;
            md.add("- " + brief(w.commit()) + " " + PrReport.code(w.subject()) + ", tree " + brief(w.tree()) + ":");
            for (String e : w.exceptions()) md.add("  - " + e);
        }
        if (none) md.add("None.");
        md.add("");
        md.add("### Covered");
        md.add("");
        if (covered == 0) md.add("None.");
        for (Walked w : walked) if (w.covered() != null) md.add("- " + brief(w.commit()) + " " + PrReport.code(w.subject()) + ", tree " + brief(w.tree()) + ": " + w.covered());
        md.add("");
        md.add("### What this report does not say");
        md.add("");
        md.add("- that the approval and the test results of a covered commit are true: they are taken from its record, not worked out again. Git gives the tree, "
                + "the change against the first parent, the mandate, the scope and obligations 1 and 2, and those are checked against the record");
        md.add("- that a record is true: a record is only as trustworthy as the workflow that wrote it");
        md.add("- who merged or pushed a commit, or whether a rule of the code host was bypassed: git does not know");
        md.add("- anything of a commit that was not walked, or that a second parent brought in");
        return String.join("\n", md) + "\n";
    }

    private static Walked walk(String commit, Path records) {
        Change change = Change.ofCommit(commit);
        String tree = change.head;
        List<String> why = new ArrayList<>();
        List<String> brought = new ArrayList<>(), edited = new ArrayList<>();
        String dir = Mandate.DIR + "/";
        for (Change.File f : change.files) {
            String p = f.path();
            if (!p.startsWith(dir) || !p.endsWith(".json") || p.indexOf('/', dir.length()) >= 0) continue;
            String id = p.substring(dir.length(), p.length() - ".json".length());
            if (f.status().equals("A")) brought.add(id);
            else if (!f.status().equals("D")) edited.add(id);
        }

        boolean has = false;
        TreeRecord record = null;
        Path file = records == null ? null : records.resolve(tree + ".json");
        if (file != null && (Files.exists(file, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(file))) {
            has = true;
            try {
                record = read(file);
            } catch (IllegalArgumentException e) {
                why.add("the record " + PrReport.code(tree + ".json") + " cannot be read: " + PrReport.code(String.valueOf(e.getMessage())));
            }
        } else {
            why.add("no record for this tree");
        }
        if (record != null && !record.tree().equals(tree)) {
            why.add("the record does not describe this tree: it names the tree " + record.tree());
            record = null;
        }

        if (!edited.isEmpty()) why.add("the commit edits a mandate that was there before it (" + codes(edited) + "): an amendment needs a verdict with the change in view");
        if (brought.size() > 1) why.add("the commit brings " + brought.size() + " mandates (" + codes(brought) + "): one change has one mandate");
        String id = brought.size() == 1 ? brought.get(0) : brought.isEmpty() && record != null ? record.mandate() : null;
        if (brought.isEmpty() && id == null) why.add("the commit brings no mandate");

        Mandate.Loaded mandate = null;
        List<String> outside = List.of();
        if (id != null) {
            String rel = dir + id + ".json";
            try {
                mandate = PrReport.atTree(tree, id, rel);
                if (mandate == null) why.add("the record's mandate " + PrReport.code(rel) + " is not in this tree");
            } catch (UsageException e) {
                why.add("the mandate " + PrReport.code(rel) + " cannot be read: " + PrReport.code(e.getMessage()));
            }
        }
        if (mandate != null) {
            Mandate m = mandate.mandate();
            outside = MandateVerdict.outside(m, change);
            if (!outside.isEmpty()) {
                why.add("git shows " + outside.size() + (outside.size() == 1 ? " changed file" : " changed files") + " outside the scope of the mandate " + PrReport.code(id) + ": "
                        + codes(outside));
            }
            for (Line l : MandateVerdict.fromGit(m, change).lines()) {
                if (l.state() == State.VIOLATED) why.add("git shows that this obligation is violated: " + l.what() + (l.details().isEmpty() ? "" : " (" + codes(l.details()) + ")"));
            }
        }

        if (record != null) {
            if (record.mandate() == null) {
                why.add("the record names no mandate");
            } else {
                String rel = dir + record.mandate() + ".json";
                MandateVerdict.Entry at = MandateVerdict.entryAt(tree, rel);
                if (brought.size() == 1 && !record.mandate().equals(id)) {
                    why.add("the record names the mandate " + PrReport.code(record.mandate()) + ", and the commit brings " + PrReport.code(id));
                } else if (at == null || !at.file()) {
                    why.add("the record names the mandate " + PrReport.code(record.mandate()) + ", which is not a file of this tree");
                } else if (!at.id().equals(record.mandateBlob())) {
                    why.add("the record's mandate is blob " + record.mandateBlob() + ", and this tree has blob " + at.id() + " at " + PrReport.code(rel));
                } else if (mandate != null) {
                    if (!outside.isEmpty() && !record.scope().equals("OUTSIDE")) why.add("the record says the scope is " + record.scope() + ", and git shows changed files outside it");
                    if (outside.isEmpty() && record.scope().equals("OUTSIDE")) why.add("the record says OUTSIDE, and git shows every changed file inside the scope");
                }
                if (record.scope().equals("OUTSIDE")) why.add("the record says OUTSIDE");
                else if (!record.scope().equals("INSIDE")) why.add("the record says the scope is " + record.scope() + ", not INSIDE an approved mandate");
            }
            for (TreeRecord.Obligation o : record.obligations()) if (o.state().equals("violated")) why.add("the record says that this obligation is violated: " + PrReport.code(o.what()));
            if (!record.approval().result().equals("satisfied")) why.add("the record says the approval is " + record.approval().result() + approval(record.approval()));
        }
        String covered = record != null && why.isEmpty() ? "mandate " + PrReport.code(record.mandate()) + ", blob " + brief(record.mandateBlob()) + ", scope " + record.scope()
                + ", approval satisfied" + approval(record.approval()) + (brought.isEmpty() ? "; the mandate came with an earlier commit of the base branch" : "") : null;
        return new Walked(commit, tree, subject(commit), has, why, covered);
    }

    private static String approval(TreeRecord.Approval a) {
        return (a.review() == null ? "" : " in review " + a.review()) + (a.login() == null ? "" : " by " + PrReport.code(a.login())) + (a.commit() == null ? "" : " on " + brief(a.commit()));
    }

    // A record file, read as data: never through a link, at most MAX_RECORD_BYTES, strict UTF-8 and strict JSON.
    static TreeRecord read(Path file) {
        if (Files.isSymbolicLink(file)) throw new IllegalArgumentException("it is a link, so it was not read");
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) throw new IllegalArgumentException("it is not a file");
        byte[] bytes;
        try (InputStream in = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            bytes = in.readNBytes((int) MAX_RECORD_BYTES + 1);
        } catch (IOException e) {
            throw new IllegalArgumentException("it could not be read (" + e.getMessage() + ")");
        }
        if (bytes.length > MAX_RECORD_BYTES) throw new IllegalArgumentException("it is larger than " + (MAX_RECORD_BYTES >> 20) + " MB, so it was not read");
        String text;
        try {
            text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException e) {
            throw new IllegalArgumentException("it is not UTF-8 text");
        }
        return TreeRecord.read(text);
    }

    // The first line of the commit's message, as git keeps it.
    private static String subject(String commit) {
        Proc p = Proc.run(Ctx.root, "git", "cat-file", "commit", commit);
        if (!p.ok()) return "";
        int body = p.out().indexOf("\n\n");
        if (body < 0) return "";
        String message = p.out().substring(body + 2);
        int end = message.indexOf('\n');
        return end < 0 ? message : message.substring(0, end);
    }

    private static String codes(List<String> names) {
        List<String> shown = new ArrayList<>();
        for (String n : names.subList(0, Math.min(names.size(), MAX_NAMES))) shown.add(PrReport.code(n));
        return String.join(", ", shown) + (names.size() > MAX_NAMES ? " and " + (names.size() - MAX_NAMES) + " more" : "");
    }

    private static int max(Map<String, String> opt) {
        String v = opt.get("max");
        if (v == null) return MAX_COMMITS;
        try {
            int n = Integer.parseInt(v);
            if (n > 0) return n;
        } catch (NumberFormatException e) {
            // said below
        }
        throw new UsageException("--max takes how many commits to walk, a whole number from 1, not '" + v + "'");
    }

    // The same as the report on a pull request does: the rules at the tip of the base branch, and text there that is not valid is a usage error.
    private static Config rules(String ref, String name) {
        try {
            return Trusted.config(ref);
        } catch (IllegalArgumentException e) {
            String file = ".agent/org.yml";
            try {
                String repo = Trusted.read(ref, ".agent/sdlc.yml");
                if (repo != null) Config.parse(repo);
            } catch (IllegalArgumentException again) {
                file = ".agent/sdlc.yml";
            }
            throw new UsageException(file + " at the tip of the base branch " + name + " is not valid: " + e.getMessage());
        }
    }

    private static String value(Map<String, String> opt, String key, String what) {
        String v = opt.get(key);
        if (v == null) return null;
        if (v.equals("true") || v.isBlank()) throw new UsageException(what);
        return v;
    }

    private static String variable() {
        for (String v : Trusted.BASE_VARIABLES) {
            String s = Trusted.env.apply(v);
            if (s != null && !s.isBlank()) return v;
        }
        return "";
    }

    private static String rev(String ref) {
        Proc p = Proc.run(Ctx.root, "git", "rev-parse", "--verify", "-q", ref);
        if (!p.ok() || p.out().isBlank()) throw new UsageException("git rev-parse " + ref + " failed: " + p.err().strip());
        return p.out().strip();
    }

    private static String brief(String sha) {
        return sha.length() > 12 ? sha.substring(0, 12) : sha;
    }

    private static void write(String file, String text) {
        String clean = SafeOut.clean(text);
        if (file == null) {
            PrintStream out = SafeOut.stream(System.out);
            out.print(clean);
            out.flush();
            return;
        }
        Path f = Path.of(file);
        try {
            Files.writeString(f, clean, StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
        } catch (IOException e) {
            throw new UsageException("cannot write the report to " + file + (Files.isSymbolicLink(f) ? ": it is a link, and a report is not written through one" : ": " + e.getMessage()));
        }
        SafeOut.stream(System.out).println("sdlc check --landed: the report is in " + file);
    }
}
