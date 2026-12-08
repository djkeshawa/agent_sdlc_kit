package sdlc.check;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import sdlc.util.Json;

// The files the CI fetched from the code host and passes as paths, read as data: a regular file of at most 5 MB, not reached through a link
// inside the checkout, strict UTF-8, strict JSON. Each is read whole or not at all: a field the rule uses with a wrong type, an unknown state, or
// an id or commit id that is not one makes the whole file unreadable, as a bad entry could be the one that changes the result. Commit ids are
// checked here, before git sees any. The shapes are assumed from GitHub's documentation, none of them seen from a real host:
// --pull: the object of GET /pulls/{n}, or the event payload that holds it under "pull_request".
// --reviews: GET /pulls/{n}/reviews, and --events: GET /issues/{n}/events, each as gh api --paginate --slurp writes it, an array of pages of 100.
// --commits: an array with one object per commit of the pull request, as GraphQL's Commit gives it:
//   {"oid": "<id>", "authors": {"totalCount": n, "nodes": [actor, ...]}, "committer": actor}, an actor being
//   {"email": "<text>" or null, "user": {"login": "<text>", "databaseId": n} or null}, so the host's own attribution of the author, the co-authors
//   and the committer.
final class HostFiles {
    private HostFiles() {}

    static final long MAX_BYTES = 5L << 20;
    static final int PAGE = 100, MAX_REVIEWS = 1_000;
    private static final Pattern SHA = Pattern.compile("[0-9a-f]{40}|[0-9a-f]{64}");
    private static final Set<String> STATES = Set.of("APPROVED", "CHANGES_REQUESTED", "COMMENTED", "DISMISSED", "PENDING");
    private static final Set<String> DISMISSED = Set.of("approved", "changes_requested", "commented");

    record Account(long id, String login, String type) {}

    record Pull(String url, long number, String head, String base, Account user) {}

    // commit: null where the review names none; user: null where the host names no account.
    record Review(long id, String state, String commit, String pullUrl, Account user) {}

    // state: what the review was, as the event says it in lower case; commit: the push that dismissed it, or null; actor: null where the host names none.
    record Dismissal(long review, String state, String commit, String actor) {}

    // account: the host's account id, or null where the host attributes the identity to no account.
    record Identity(String email, Long account, String login) {}

    record Commit(String oid, List<Identity> identities) {}

    // A file's value, or why it cannot be read, said for the report.
    record Read<T>(T value, String problem) {}

    static boolean sha(String text) {
        return text != null && SHA.matcher(text).matches();
    }

    static Read<Pull> pull(Path file) {
        return read(file, "the pull request file", root -> {
            Map<String, Object> o = object(root, "the file");
            if (o.containsKey("pull_request") && !o.containsKey("head")) o = object(o.get("pull_request"), "pull_request");
            Map<String, Object> head = object(o.get("head"), "head"), base = object(o.get("base"), "base");
            String sha = text(head.get("sha"), "head.sha");
            if (!sha(sha)) throw new IllegalArgumentException("head.sha " + PrReport.code(sha) + " is not a commit id");
            String ref = text(base.get("ref"), "base.ref");
            String url = text(o.get("url"), "url");
            if (ref.isEmpty() || url.isEmpty()) throw new IllegalArgumentException((ref.isEmpty() ? "base.ref" : "url") + " is empty");
            return new Pull(url, whole(o.get("number"), "number"), sha, ref, account(o.get("user"), "user", false));
        });
    }

    static Read<List<Review>> reviews(Path file) {
        return read(file, "the review file", root -> {
            List<Map<String, Object>> entries = pages(root, MAX_REVIEWS, "reviews");
            List<Review> out = new ArrayList<>();
            Set<Long> ids = new HashSet<>();
            for (int i = 0; i < entries.size(); i++) {
                Map<String, Object> o = entries.get(i);
                String at = "review " + (i + 1);
                long id = whole(o.get("id"), at + ": id");
                if (!ids.add(id)) throw new IllegalArgumentException("the review id " + id + " appears twice");
                String state = text(o.get("state"), at + ": state");
                if (!STATES.contains(state)) throw new IllegalArgumentException(at + ": the state " + PrReport.code(state) + " is not one the host gives");
                if (!o.containsKey("commit_id")) throw new IllegalArgumentException(at + ": commit_id is missing");
                String commit = o.get("commit_id") == null ? null : text(o.get("commit_id"), at + ": commit_id");
                if (commit != null && !sha(commit)) throw new IllegalArgumentException(at + ": commit_id " + PrReport.code(commit) + " is not a commit id");
                out.add(new Review(id, state, commit, text(o.get("pull_request_url"), at + ": pull_request_url"), account(o.get("user"), at + ": user", true)));
            }
            return out;
        });
    }

    // The review_dismissed events, by the id of the review each dismissed; the other events are only checked to be events.
    static Read<Map<Long, Dismissal>> events(Path file) {
        return read(file, "the events file", root -> {
            Map<Long, Dismissal> out = new LinkedHashMap<>();
            List<Map<String, Object>> entries = pages(root, Integer.MAX_VALUE, "events");
            for (int i = 0; i < entries.size(); i++) {
                Map<String, Object> o = entries.get(i);
                String at = "event " + (i + 1);
                if (!text(o.get("event"), at + ": event").equals("review_dismissed")) continue;
                Map<String, Object> d = object(o.get("dismissed_review"), at + ": dismissed_review");
                String state = text(d.get("state"), at + ": dismissed_review.state");
                if (!DISMISSED.contains(state)) throw new IllegalArgumentException(at + ": the dismissed review's state " + PrReport.code(state) + " is not one the host gives");
                Object rid = d.get("review_id");
                long review = rid instanceof String s && s.matches("[1-9][0-9]{0,15}") ? Long.parseLong(s) : whole(rid, at + ": dismissed_review.review_id");
                String commit = d.get("dismissal_commit_id") == null ? null : text(d.get("dismissal_commit_id"), at + ": dismissed_review.dismissal_commit_id");
                if (commit != null && !sha(commit)) throw new IllegalArgumentException(at + ": dismissal_commit_id " + PrReport.code(commit) + " is not a commit id");
                Account actor = account(o.get("actor"), at + ": actor", true);
                if (out.put(review, new Dismissal(review, state, commit, actor == null ? null : actor.login())) != null) {
                    throw new IllegalArgumentException("the review " + review + " is dismissed twice");
                }
            }
            return out;
        });
    }

    static Read<Map<String, Commit>> commits(Path file) {
        return read(file, "the commits file", root -> {
            if (!(root instanceof List<?> list)) throw new IllegalArgumentException("the file is not an array of commits");
            Map<String, Commit> out = new LinkedHashMap<>();
            for (int i = 0; i < list.size(); i++) {
                String at = "commit " + (i + 1);
                Map<String, Object> o = object(list.get(i), at);
                String oid = text(o.get("oid"), at + ": oid");
                if (!sha(oid)) throw new IllegalArgumentException(at + ": oid " + PrReport.code(oid) + " is not a commit id");
                Map<String, Object> authors = object(o.get("authors"), at + ": authors");
                if (!(authors.get("nodes") instanceof List<?> nodes)) throw new IllegalArgumentException(at + ": authors.nodes is not an array");
                long count = whole0(authors.get("totalCount"), at + ": authors.totalCount");
                if (count != nodes.size()) throw new IllegalArgumentException(at + ": the file lists " + nodes.size() + " of its " + count + " authors");
                List<Identity> who = new ArrayList<>();
                for (Object n : nodes) who.add(actor(n, at + ": an author"));
                who.add(actor(o.get("committer"), at + ": committer"));
                if (out.put(oid, new Commit(oid, who)) != null) throw new IllegalArgumentException("the commit " + oid + " appears twice");
            }
            return out;
        });
    }

    private interface Parse<T> {
        T of(Object root);
    }

    private static <T> Read<T> read(Path file, String what, Parse<T> parse) {
        String why = "";
        try {
            return new Read<>(parse.of(json(file)), null);
        } catch (java.nio.file.AccessDeniedException e) {
            why = "this run may not open it";
        } catch (IOException e) {
            why = PrReport.code(String.valueOf(e.getMessage()));
        } catch (IllegalArgumentException e) {
            why = e.getMessage();
        }
        return new Read<>(null, what + " cannot be read: " + PrReport.code(file.toString()) + ": " + why);
    }

    private static Object json(Path file) throws IOException {
        String link = PrReport.throughLink(file);
        if (Files.isSymbolicLink(file)) throw new IllegalArgumentException("it is a link");
        if (link != null) throw new IllegalArgumentException("it " + link);
        if (!Files.exists(file, LinkOption.NOFOLLOW_LINKS)) throw new IllegalArgumentException("there is no such file");
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) throw new IllegalArgumentException("it is not a regular file");
        byte[] bytes;
        try (InputStream in = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            bytes = in.readNBytes((int) MAX_BYTES + 1);
        }
        if (bytes.length > MAX_BYTES) throw new IllegalArgumentException("it is larger than " + (MAX_BYTES >> 20) + " MB");
        String text;
        try {
            text = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException e) {
            throw new IllegalArgumentException("it is not UTF-8 text");
        }
        try {
            return Json.parseStrict(text);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("it is not strict JSON: " + PrReport.code(String.valueOf(e.getMessage())));
        }
    }

    // The pages gh api --paginate --slurp writes: an array of arrays, every page but the last of 100 entries and the last of fewer, so that no page
    // is missing at the end. Anything else may be a list cut short, which could hide the review that changes the result.
    private static List<Map<String, Object>> pages(Object root, int max, String what) {
        String form = "the file is not the paged form, an array of pages of " + PAGE + " " + what + " each and a last page of fewer (gh api --paginate --slurp with per_page=" + PAGE + ")";
        if (!(root instanceof List<?> pages) || pages.isEmpty() || pages.stream().anyMatch(p -> !(p instanceof List<?>))) throw new IllegalArgumentException(form);
        List<Map<String, Object>> out = new ArrayList<>();
        for (int i = 0; i < pages.size(); i++) {
            List<?> page = (List<?>) pages.get(i);
            boolean last = i == pages.size() - 1;
            if (!last && page.size() != PAGE) throw new IllegalArgumentException(form + ": page " + (i + 1) + " of " + pages.size() + " holds " + page.size());
            if (last && page.size() >= PAGE) throw new IllegalArgumentException(form + ": the last page holds " + page.size() + ", so a page after it may be missing");
            for (Object e : page) out.add(object(e, what.substring(0, what.length() - 1) + " " + (out.size() + 1)));
            if (out.size() > max) throw new IllegalArgumentException("it holds more than " + max + " " + what);
        }
        return out;
    }

    // An account as the host names it: id, login and type. null where the host gives null, if that may be.
    private static Account account(Object v, String what, boolean nullable) {
        if (v == null && nullable) return null;
        Map<String, Object> o = object(v, what);
        return new Account(whole(o.get("id"), what + ".id"), text(o.get("login"), what + ".login"), text(o.get("type"), what + ".type"));
    }

    private static Identity actor(Object v, String what) {
        Map<String, Object> o = object(v, what);
        if (!o.containsKey("user")) throw new IllegalArgumentException(what + ": user is missing");
        String email = o.get("email") == null ? null : text(o.get("email"), what + ".email");
        if (o.get("user") == null) return new Identity(email, null, null);
        Map<String, Object> user = object(o.get("user"), what + ".user");
        return new Identity(email, whole(user.get("databaseId"), what + ".user.databaseId"), text(user.get("login"), what + ".user.login"));
    }

    private static Map<String, Object> object(Object v, String what) {
        if (v instanceof Map<?, ?>) return Json.obj(v);
        throw new IllegalArgumentException(what + " is not an object");
    }

    private static String text(Object v, String what) {
        if (v instanceof String s) return s;
        throw new IllegalArgumentException(what + " is not a text");
    }

    // An id: a whole number from 1 to 2^53 - 1, the largest a JSON number holds exactly.
    private static long whole(Object v, String what) {
        long n = whole0(v, what);
        if (n < 1) throw new IllegalArgumentException(what + " is not an id");
        return n;
    }

    private static long whole0(Object v, String what) {
        if (v instanceof Double d && d == Math.rint(d) && d >= 0 && d <= 9_007_199_254_740_991d) return d.longValue();
        throw new IllegalArgumentException(what + " is not a whole number");
    }
}
