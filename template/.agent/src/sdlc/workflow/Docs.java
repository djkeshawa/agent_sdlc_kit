package sdlc.workflow;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import sdlc.core.Ctx;
import sdlc.core.Store;
import sdlc.core.UsageException;
import sdlc.core.Work;
import sdlc.guard.FileRules;
import sdlc.util.Markdown;

public final class Docs {
    record Doc(String type, String key, String id, String title, String space, String version, String url, boolean ours) {}

    static final List<String> TYPES = List.of("testDesign", "lld", "hld", "onePager", "solution");

    private final Workflow w;

    Docs(Workflow w) {
        this.w = w;
    }

    private List<String> parentsOf(String key) {
        try {
            return w.issues.parents(key);
        } catch (RuntimeException e) {
            w.console.err("[sdlc] could not read Jira parents of " + key + ": " + e.getMessage());
            return List.of();
        }
    }

    private List<String> keysFor(String key) {
        List<String> keys = new ArrayList<>(List.of(key));
        keys.addAll(parentsOf(key));
        return keys;
    }

    List<Doc> find(String key) {
        return find(keysFor(key));
    }

    private static List<String> searched() {
        List<String> spaces = Ctx.cfg.list("confluence.searchSpaces");
        for (String type : TYPES) {
            String s = Ctx.cfg.str("confluence.publish." + type + ".space");
            if (!s.isBlank() && !spaces.contains(s)) spaces.add(s);
        }
        return spaces;
    }

    private List<Doc> find(List<String> keys) {
        List<Doc> out = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        List<String> spaces = searched();
        for (String k : keys) {
            Pattern exact = Pattern.compile("(^|[^A-Z0-9-])" + Pattern.quote(k) + "([^0-9]|$)");
            for (Wiki.Ref r : w.wiki.titled(k, spaces)) {
                if (!exact.matcher(r.title()).find() || !seen.add(r.id())) continue;
                String type = classify(r.title());
                out.add(new Doc(type, k, r.id(), r.title(), r.space(), r.version(), r.url(), isOurs(type, k, r.title(), r.space())));
            }
        }
        return out;
    }

    static String classify(String title) {
        for (String type : TYPES) {
            if (Pattern.compile(Ctx.cfg.str("confluence.titlePatterns." + type, "(?!)")).matcher(title).find()) return type;
        }
        return "related";
    }

    static String title(String type, String key) {
        return Ctx.cfg.str("confluence.publish." + type + ".title", "{key} - " + type).replace("{key}", key)
                .replace("{team}", Ctx.cfg.str("project.team", "team")).replace("{project}", Ctx.cfg.str("project.name", ""));
    }

    private static boolean isOurs(String type, String key, String title, String space) {
        if (!type.equals("lld") && !type.equals("testDesign") && !type.equals("solution")) return false;
        return title.equalsIgnoreCase(title(type, key)) && space.equalsIgnoreCase(Ctx.cfg.str("confluence.publish." + type + ".space"));
    }

    // By exact title, not by search: a page published a minute ago is not in the search index yet.
    Doc own(String key, String type) {
        return own(key, type, true);
    }

    // The first of these keys with a page of ours. The caller has read the parents: a failed read must not look like a ticket without any.
    Doc first(List<String> keys, String type) {
        String space = Ctx.cfg.str("confluence.publish." + type + ".space");
        return space.isBlank() ? null : own(keys, type, space);
    }

    // A space that is not there, or that the account may not see, answers a lookup like a space without the page.
    String unseenSpace() {
        for (String space : searched()) if (!w.wiki.visible(space)) return "the Confluence space " + space + " is not found or not visible to this account";
        return null;
    }

    // parents false: the ticket's own page only, as a type of gates.onePage needs.
    Doc own(String key, String type, boolean parents) {
        String space = Ctx.cfg.str("confluence.publish." + type + ".space");
        if (space.isBlank()) return null;
        Doc direct = own(List.of(key), type, space);
        return direct == null && parents ? own(parentsOf(key), type, space) : direct;
    }

    private Doc own(List<String> keys, String type, String space) {
        for (String k : keys) {
            Wiki.Ref r = w.wiki.byTitle(space, title(type, k));
            if (r != null) return new Doc(type, k, r.id(), r.title(), space, r.version(), r.url(), true);
        }
        return null;
    }

    public int printFind(String key) {
        List<Doc> docs = find(key);
        if (docs.isEmpty()) {
            w.console.out("No pages with " + key + " (or its parents) in their titles in spaces " + Ctx.cfg.list("confluence.searchSpaces"));
            return 1;
        }
        for (Doc d : docs) w.console.out(String.format("%-10s %-4s %-10s v%-4s %s  %s", d.type(), d.ours() ? "ours" : "", d.key(), d.version(), d.title(), d.url()));
        return 0;
    }

    String testDesign(String story, String purpose) {
        try {
            Doc td = own(story, "testDesign");
            if (td != null) return Markdown.toMarkdown(w.wiki.page(td.id()).storage());
        } catch (RuntimeException e) {
            w.console.err("[sdlc] could not read the test design for " + purpose + ": " + e.getMessage());
        }
        return "";
    }

    // A direct lookup can find newly published pages before the search index does.
    private static void include(List<Doc> docs, Doc direct) {
        if (direct != null && docs.stream().noneMatch(d -> d.id().equals(direct.id()))) docs.add(direct);
    }

    public int pull(String key) throws IOException {
        Path dir = Work.storyDir(key).resolve("sources");
        Files.createDirectories(dir);
        StringBuilder index = new StringBuilder("# Sources for " + key + "\n\nPulled by `sdlc docs pull " + key + "`. Read-only copies; the originals are in Confluence and Jira.\n\n");
        List<String> keys = keysFor(key);
        for (String k : keys) {
            try {
                Path f = dir.resolve("jira-" + k + ".md");
                Store.writeText(f, w.issues.text(k, 20));
                index.append("- Jira ").append(k).append(": `").append(Ctx.rel(f)).append("`\n");
            } catch (RuntimeException e) {
                index.append("- Jira ").append(k).append(": could not read (").append(e.getMessage()).append(")\n");
            }
        }
        List<Doc> docs = find(keys);
        for (String type : List.of("testDesign", "lld")) {
            if (Files.isRegularFile(Work.storyDir(key).resolve("published-" + type + ".json"))
                    && docs.stream().noneMatch(d -> d.ours() && d.type().equals(type) && d.key().equals(key))) {
                include(docs, own(key, type, false));
            }
        }
        Doc solution = null;
        String slice = "";
        try {
            solution = solution(keys, docs);
            include(docs, solution);
        } catch (RuntimeException e) {
            slice = "- Solution design: could not look it up (" + e.getMessage() + ")\n";
        }
        Set<String> seen = new LinkedHashSet<>();
        for (Doc d : docs) {
            Wiki.Page p = w.wiki.page(d.id());
            boolean otherTeam = !d.ours() && (d.type().equals("lld") || d.type().equals("testDesign"));
            String name = d.type() + (otherTeam ? "-other" : "") + "-" + d.id() + ".md";
            Path f = dir.resolve(name);
            String approval = d.ours() ? w.approvals.statusLine(d, p) : "";
            if (solution != null && d.id().equals(solution.id())) {
                slice = solutionSlice(key, dir, p, approval.isEmpty() ? w.approvals.statusLine(solution, p) : approval);
            }
            // Agents read this copy, the implementer too: the scenarios QE holds out keep their id and title only,
            // on every page, since a test design under another title is pulled as a related page.
            var visible = Holdout.visible(Markdown.toMarkdown(p.storage()));
            if (visible.hidden() > 0 && Ctx.cfg.str("holdout.jenkinsJob").isBlank()) index.append("- NOTE: ").append(visible.hidden()).append(" hold-out scenario(s) of ").append(p.title())
                    .append(" are hidden here, and holdout.jenkinsJob is not set, so no job runs them: ask QE who does.\n");
            Store.writeText(f, "<!-- " + d.type() + " | " + p.title() + " | space " + p.space() + " | version " + p.version() + " | " + p.url() + " -->\n"
                    + (approval.isEmpty() ? "" : "<!-- " + approval + " -->\n") + "# " + p.title() + "\n\n" + visible.text());
            seen.add(d.type());
            index.append("- ").append(label(d.type())).append(d.ours() ? " (ours)" : "").append(": ").append(p.title()).append(" v").append(p.version())
                    .append(approval.isEmpty() ? "" : " - " + approval).append(" -> `").append(Ctx.rel(f)).append("`\n");
        }
        for (String type : List.of("onePager", "hld")) if (!seen.contains(type)) index.append("- ").append(label(type)).append(": NOT FOUND\n");
        index.append(slice);
        if (!Ctx.cfg.maps("github.relatedRepos").isEmpty()) {
            index.append("\nRelated repositories (read with the GitHub MCP tools, or `sdlc repos sync` for local copies in .sdlc/repos/):\n");
            for (Map<String, Object> r : Ctx.cfg.maps("github.relatedRepos")) index.append("- ").append(r.get("name")).append(" (").append(r.getOrDefault("repo", r.get("url"))).append(") team ").append(r.getOrDefault("team", "?")).append(": ").append(r.getOrDefault("purpose", "")).append('\n');
        }
        Store.writeText(dir.resolve("index.md"), index.toString());
        return w.console.done(index.toString());
    }

    Doc solution(String key) {
        return solution(keysFor(key), null);
    }

    Doc solution(List<String> keys, List<Doc> found) {
        String space = Ctx.cfg.str("confluence.publish.solution.space");
        Doc direct = space.isBlank() ? null : own(keys, "solution", space);
        if (direct != null) return direct;
        for (Doc d : found == null ? find(keys) : found) if (d.type().equals("solution")) return d;
        return null;
    }

    private String solutionSlice(String key, Path dir, Wiki.Page p, String approval) {
        Solution s;
        try {
            s = Solution.parseStorage(p.storage());
        } catch (UsageException e) {
            return "- Solution design " + p.title() + ": " + e.getMessage() + "\n";
        }
        String self = Catalog.selfName();
        if (!s.components.containsKey(self)) {
            return "- Solution design " + p.title() + " v" + p.version() + " (" + approval + "): this repository's component '" + self
                    + "' is NOT in it. Its components: " + s.components.keySet() + ". Ask the architect before designing anything here.\n";
        }
        String slice = s.slice(self), hash = Solution.hashSlice(slice);
        Path f = dir.resolve("solution-slice.md");
        Store.writeText(f, "<!-- solution-slice " + hash + " | " + p.title() + " v" + p.version() + " | " + p.url() + " | " + approval + " -->\n"
                + "# Solution slice for " + self + "\n\nYour component's part of the approved solution design. Design only this. "
                + "Your LLD's `# sdlc-tasks` block must carry:\n\n```yaml\nlane: cross-component\nsolutionSlice: " + hash + "\n```\n\n"
                + "Contracts: add or remove only what `provides` lists. Anything else needs a solution change request "
                + "(.sdlc/" + key + "/inbox/scr-1.md) and a new solution version.\n\n```yaml\n" + slice + "```\n");
        return "- Solution slice for " + self + " (from " + p.title() + " v" + p.version() + ", " + approval + "), hash " + hash + " -> `" + Ctx.rel(f) + "`\n";
    }

    static String label(String type) {
        return switch (type) {
            case "onePager" -> "One pager";
            case "hld" -> "HLD";
            case "lld" -> "LLD";
            case "testDesign" -> "Test design";
            case "solution" -> "Solution design";
            default -> "Related page";
        };
    }

    private static final Pattern IMAGE_FILE = Pattern.compile("(?i).+\\.(png|jpe?g|gif|svg)$");

    // An agent writes the draft: a reference like ../../.agent/local.env must never be read and uploaded.
    public static Path attachable(Path draftDir, String img) {
        if (!IMAGE_FILE.matcher(img).matches()) return null;
        try {
            Path dir = draftDir.toRealPath();
            Path p = draftDir.resolve(img).normalize();
            if (!p.startsWith(draftDir) || !Files.isRegularFile(p)) return null;
            Path real = p.toRealPath();
            FileRules files = Gates.guard(null).files;
            if (!real.startsWith(dir) || files.isSecret(p.toString()) || files.isSecret(real.toString())) return null;
            return p;
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    private static String mime(String img) {
        String l = img.toLowerCase(java.util.Locale.ROOT);
        if (l.endsWith(".png")) return "image/png";
        if (l.endsWith(".svg")) return "image/svg+xml";
        if (l.endsWith(".gif")) return "image/gif";
        return "image/jpeg";
    }

    /** A page as `confluence get` prints it. The text of a scenario QE holds out is shown by no command: agents run these too. */
    public static String shown(Wiki.Page p, boolean storage) {
        String md = Markdown.toMarkdown(p.storage());
        if (!storage) return "# " + p.title() + "  (v" + p.version() + ", " + p.url() + ")\n\n" + Holdout.withoutHeldOut(md);
        if (Holdout.count(md) > 0) throw new UsageException("page " + p.id() + " marks hold-out scenarios: --storage would show the text that is kept from the implementer");
        return p.storage();
    }

    public int publish(String key, String type, Path file) throws IOException {
        if (!type.equals("testDesign") && !type.equals("lld") && !type.equals("solution")) throw new UsageException("type must be test-design, lld or solution");
        String space = Ctx.cfg.str("confluence.publish." + type + ".space");
        if (space.isBlank()) throw new UsageException("confluence.publish." + type + ".space is not set in .agent/sdlc.yml");
        String drafted = Files.readString(file);
        // A comment of the draft (a hint of the template) is a note to the writer, never page text.
        String md = Markdown.withoutComments(drafted);
        List<Map<String, Object>> tasks = type.equals("lld") ? Tasks.parse(md) : List.of();
        List<String> badIds = type.equals("testDesign") ? Holdout.badIds(md) : List.of();
        if (!badIds.isEmpty()) throw new UsageException("scenario id(s) the trace and the gates cannot read: " + String.join(", ", badIds)
                + ". A scenario id is TS- and digits only (TS-08, never TS-08b or TS-8.1): give the scenario the next free number.");
        if (type.equals("solution")) {
            List<String> problems = Solution.parse(md).problems(Catalog.load());
            if (!problems.isEmpty()) throw new UsageException("the solution design is not ready to publish:\n- " + String.join("\n- ", problems));
        }
        // A scenario held out is hidden from every agent here, so somebody else has to run it: without QE's job nobody would.
        int held = type.equals("testDesign") ? Holdout.count(md) : 0;
        if (held > 0 && Ctx.cfg.str("holdout.jenkinsJob").isBlank()) throw new UsageException(held + " scenario(s) are marked \"Hold-out: yes\", but holdout.jenkinsJob"
                + " is not set in .agent/sdlc.yml: nobody would run them, and the implementer could not read them. Remove the marks, or set the job QE runs them in.");
        boolean mindMap = type.equals("testDesign") && Ctx.cfg.bool("confluence.mindmapImage", true);
        String macro = Ctx.cfg.str("confluence.mermaidMacro");
        // A page sent while comments still went onto it stays as it was approved: the draft with its comments may be what was sent.
        String before = md.equals(drafted) ? null : Approvals.hash(Markdown.toStorage(mindMap ? MindMap.withImage(drafted) : drafted, macro).storage());
        if (mindMap) md = MindMap.addImage(md, file);
        Markdown.Converted c = Markdown.toStorage(md, macro);
        String title = title(type, key);
        // The same text again makes no new version: a new version would void the approval of text nobody changed.
        // A picture that could not be uploaded counts as a change, so that a picture never reaches a version already approved.
        String sent = Approvals.hash(c.storage());
        Path record = Work.storyDir(key).resolve("published-" + type + ".json");
        Map<String, Object> last = Store.read(record);
        String gate = Ctx.cfg.str("gates." + type, "required");
        Wiki.Ref now = w.wiki.byTitle(space, title);
        if (now != null && (sent.equals(last.get("sent")) || before != null && before.equals(last.get("sent"))) && now.id().equals(String.valueOf(last.get("id"))) && sameVersion(now.version(), last.get("version"))
                && !"false".equals(String.valueOf(last.get("attached")))) {
            w.console.out(label(type) + " v" + now.version() + " is unchanged, so nothing was published and an approval of this version still counts: " + now.url());
            if (!gate.equals("off")) w.console.out("Its approval line:\n\n    " + Approvals.line(key, type, w.wiki.page(now.id())) + "\n");
            return 0;
        }
        Wiki.Page page = w.wiki.publish(space, Ctx.cfg.str("confluence.publish." + type + ".parentId"), title, c.storage());
        boolean attached = attach(page.id(), file, c.images());
        Wiki.Page live = w.wiki.page(page.id());
        String line = Approvals.line(key, type, live);
        w.console.out("Published " + label(type) + " v" + page.version() + ": " + page.url());
        if (!gate.equals("off")) {
            Approvals.Route route = type.equals("lld") ? w.approvals.route(key, tasks) : Approvals.Route.FULL;
            boolean byPage = route.listed() || route.small();
            String only = route.onePage() ? "This is the only approval for " + key + ": a " + (route.small() ? "small " : "") + route.type()
                    + " takes the one-page route, so no test design and no QE approval follow."
                    + (route.small() ? " The tool knows an " + SmallStory.LIMITS + " by its name only: check that the page changes none under another name." : "") : byPage ? route.note() : "";
            if (!byPage && !route.note().isEmpty()) w.console.err(route.note());
            Approvals.Earlier was = w.approvals.earlier(key, type, live);
            String link = was == null ? "" : w.wiki.compare(live, was.version());
            String since = was == null ? "" : "A comment by " + was.by() + " approved v" + was.version() + "; the page history shows what changed since then"
                    + (link.isEmpty() ? "" : ": " + link) + ".";
            w.issues.comment(key, Approvals.BOT_MARK + " " + label(type) + " v" + page.version() + " published: [" + title + "|" + page.url() + "]\n"
                    + (gate.equals("required") ? "Waiting for approval since " + Stops.time(w.clock.instant()) + " by " + Stops.approvers(type) + ".\n" : "")
                    + (since.isEmpty() ? "" : since + "\n") + (only.isEmpty() ? "" : only + "\n")
                    + "Approver: review the page (edit it in Confluence if needed, then ask for a new approval line), and approve this exact version by posting this line as a NEW comment:\n{noformat}" + line + "{noformat}", false);
            if (!since.isEmpty()) w.console.out(since);
            if (!only.isEmpty()) w.console.out(only);
            w.console.out("\nApproval (" + gate + "): the approver posts this line as a NEW Jira comment on " + key + ":\n\n    " + line + "\n");
            w.console.out("A comment with the line was added to " + key + " for the approver. Any later page edit needs a new approval.");
            if (byPage) w.console.out(w.approvals.afterPublish(key, new Doc(type, key, live.id(), title, space, String.valueOf(live.version()), live.url(), true), live, route));
        }
        // Written last: if asking the approver failed, the next publish of the same draft asks again.
        Store.write(record, Store.map("id", page.id(), "version", page.version(), "url", page.url(), "title", title, "sent", sent, "attached", attached));
        return 0;
    }

    /** Uploads the draft's pictures to the page. False when an upload failed, so that a later publish of the same draft publishes again. */
    private boolean attach(String pageId, Path file, List<String> images) throws IOException {
        Path draftDir = file.toAbsolutePath().normalize().getParent();
        boolean all = true;
        for (String img : images) {
            Path p = attachable(draftDir, img);
            if (p == null) {
                w.console.err("[sdlc] not uploading " + img + ": only image files (png, jpg, gif, svg) inside the draft's folder are attached.");
                continue;
            }
            try {
                w.wiki.attach(pageId, sdlc.util.Fs.name(p), Files.readAllBytes(p), mime(img));
            } catch (RuntimeException e) {
                w.console.err("[sdlc] could not attach " + img + " (" + e.getMessage() + "); the page has the list version.");
                all = false;
            }
        }
        return all;
    }

    private static boolean sameVersion(String now, Object recorded) {
        try {
            return recorded != null && Double.parseDouble(now) == Double.parseDouble(String.valueOf(recorded));
        } catch (NumberFormatException e) {
            return false;
        }
    }
}
