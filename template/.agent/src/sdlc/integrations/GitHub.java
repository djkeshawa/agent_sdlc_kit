package sdlc.integrations;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import sdlc.core.Ctx;
import sdlc.core.UsageException;
import sdlc.util.Json;
import sdlc.util.Proc;

public final class GitHub {
    private GitHub() {}

    public record Commit(String repo, String sha, String subject) {}

    public static List<Commit> commitsFor(String key) {
        return commitsFor(key, List.of(), true);
    }

    private static List<Commit> commitsFor(String key, List<String> knownRepos, boolean requireSearch) {
        String org = Ctx.cfg.str("github.org");
        String q = "\"" + key + "\"" + (org.isBlank() ? "" : " org:" + org);
        Proc r = Proc.run(Ctx.root, "gh", "api", "-X", "GET", "search/commits", "-f", "q=" + q, "-f", "per_page=100");
        if (requireSearch && r.code() != 0) throw new UsageException("gh api search/commits failed for " + key + ": " + (r.out() + r.err()).strip());
        List<Commit> out = new ArrayList<>();
        var exact = Pattern.compile("(^|[^A-Z0-9-])" + Pattern.quote(key) + "([^0-9]|$)").matcher("");
        if (r.code() == 0) for (Object item : Json.list(Json.at(Json.parse(r.out()), "items"))) {
            String message = Json.str(item, "commit.message");
            if (!exact.reset(message).find()) continue;
            out.add(new Commit(Json.str(item, "repository.full_name"), Json.str(item, "sha"), message.lines().findFirst().orElse("")));
        }
        for (String repo : knownRepos) for (Commit c : LISTED.computeIfAbsent(repo, GitHub::commitsIn)) {
            if (c.subject().contains(key) && exact.reset(c.subject()).find()) out.add(c);
        }
        return out;
    }

    public static Map<String, Integer> reposFor(List<String> keys, List<String> knownRepos) {
        Map<String, Integer> repos = new LinkedHashMap<>();
        Set<String> seen = new LinkedHashSet<>();
        for (String key : keys) for (Commit c : commitsFor(key, knownRepos, false)) {
            if (seen.add(c.repo() + "@" + c.sha())) repos.merge(c.repo(), 1, Integer::sum);
        }
        return repos;
    }

    private static final Map<String, List<Commit>> LISTED = new LinkedHashMap<>();

    private static List<Commit> commitsIn(String repo) {
        List<Commit> out = new ArrayList<>();
        Set<String> shas = new LinkedHashSet<>();
        Proc b = Proc.run(Ctx.root, "gh", "api", "repos/" + repo + "/branches?per_page=100");
        if (b.code() != 0) return out;
        int pages = Math.max(1, Ctx.cfg.num("github.commitPages", 3));
        int branches = 0;
        for (Object br : Json.list(Json.parse(b.out()))) {
            if (++branches > 50) break;
            String name = Json.str(br, "name");
            for (int page = 1; page <= pages; page++) {
                Proc r = Proc.run(Ctx.root, "gh", "api", "repos/" + repo + "/commits?sha=" + sdlc.util.Http.enc(name) + "&per_page=100&page=" + page);
                if (r.code() != 0) break;
                List<Object> items = Json.list(Json.parse(r.out()));
                for (Object item : items) {
                    String sha = Json.str(item, "sha");
                    if (shas.add(sha)) out.add(new Commit(repo, sha, Json.str(item, "commit.message").lines().findFirst().orElse("")));
                }
                if (items.size() < 100) break;
            }
        }
        return out;
    }

    public static String originRepo() {
        Proc r = Proc.run(Ctx.root, "git", "remote", "get-url", "origin");
        if (r.code() != 0) return "";
        String url = r.out().strip();
        var m = Pattern.compile("[:/]([^/:]+/[^/]+?)(\\.git)?/?$").matcher(url);
        return m.find() && !url.startsWith("/") && !url.startsWith("file:") ? m.group(1) : "";
    }

    // The bytes of a file of another repository on GitHub, as they are, or null when it cannot be read.
    public static byte[] file(String repo, String path) {
        Proc.Raw r = Proc.raw(Ctx.root, null, 120, "gh", "api", "-H", "Accept: application/vnd.github.raw", "repos/" + repo + "/contents/" + path);
        return r.code() == 0 ? r.out() : null;
    }
}
