package sdlc.check;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import sdlc.core.UsageException;
import sdlc.mandate.Mandate;
import sdlc.util.Json;

// The record of one judged tree, one JSON object: what the report on a pull request will write, and what check --landed reads. A draft: its
// "record" field says so, it is not in spec/, and a reader takes no other value there. Every value is checked when a record is made, so a record
// that json() writes is one that read() takes.
record TreeRecord(String tree, String head, String base, String baseTip, String mergeBase, String mandate, String mandateBlob, String scope, Approval approval,
        List<Obligation> obligations, Map<String, String> rules, String tool, String image) {

    static final String DRAFT = "draft";
    static final Set<String> SCOPES = Set.of("INSIDE", "AMENDED", "OUTSIDE", "UNKNOWN");
    static final Set<String> STATES = Set.of("satisfied", "violated", "unknown", "not run");
    static final List<String> RULES = List.of(".agent/sdlc.yml", ".agent/org.yml");
    private static final List<String> KEYS = List.of("record", "tree", "head", "base", "baseTip", "mergeBase", "mandate", "mandateBlob", "scope", "approval", "obligations",
            "rules", "tool", "image");
    private static final List<String> APPROVAL = List.of("result", "review", "login", "commit");
    private static final List<String> OBLIGATION = List.of("what", "state");
    private static final Pattern ID = Pattern.compile("[0-9a-f]{40}|[0-9a-f]{64}");
    private static final long MAX_REVIEW = 1L << 53;

    // result: satisfied, violated, unknown or not run; the review that decided it, where one did.
    record Approval(String result, Long review, String login, String commit) {
        Approval {
            word("approval.result", result, STATES);
            if (review != null && (review < 1 || review > MAX_REVIEW)) throw new IllegalArgumentException("approval.review is not a review id: " + review);
            id("approval.commit", commit, true);
        }
    }

    record Obligation(String what, String state) {
        Obligation {
            if (what == null) throw new IllegalArgumentException("an obligation has no what");
            word("an obligation's state", state, STATES);
        }
    }

    TreeRecord {
        id("tree", tree, false);
        id("head", head, false);
        if (base == null || base.isBlank()) throw new IllegalArgumentException("base names no branch");
        id("baseTip", baseTip, false);
        id("mergeBase", mergeBase, false);
        if ((mandate == null) != (mandateBlob == null) || (mandate == null) != (scope == null)) {
            throw new IllegalArgumentException("mandate, mandateBlob and scope are all set, or all null");
        }
        if (mandate != null) {
            try {
                Mandate.requireId(mandate);
            } catch (UsageException e) {
                throw new IllegalArgumentException(e.getMessage());
            }
            id("mandateBlob", mandateBlob, false);
            word("scope", scope, SCOPES);
        }
        if (approval == null || obligations == null || obligations.stream().anyMatch(java.util.Objects::isNull)) throw new IllegalArgumentException("approval or an obligation is missing");
        obligations = List.copyOf(obligations);
        if (rules == null || !rules.keySet().equals(Set.copyOf(RULES))) throw new IllegalArgumentException("rules holds the blob of " + String.join(" and ", RULES) + ", and nothing else");
        for (String r : RULES) id("rules." + r, rules.get(r), true);
        rules = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(rules));
    }

    // The tool's version as the packaged jar names it; null where the tool runs from its sources, which carry none.
    static String toolVersion() {
        Package p = TreeRecord.class.getPackage();
        return p == null ? null : p.getImplementationVersion();
    }

    // The record as the file holds it: one JSON object, the keys always in this order, every key present.
    String json() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("record", DRAFT);
        m.put("tree", tree);
        m.put("head", head);
        m.put("base", base);
        m.put("baseTip", baseTip);
        m.put("mergeBase", mergeBase);
        m.put("mandate", mandate);
        m.put("mandateBlob", mandateBlob);
        m.put("scope", scope);
        Map<String, Object> a = new LinkedHashMap<>();
        a.put("result", approval.result());
        a.put("review", approval.review());
        a.put("login", approval.login());
        a.put("commit", approval.commit());
        m.put("approval", a);
        List<Object> o = new ArrayList<>();
        for (Obligation ob : obligations) {
            Map<String, Object> one = new LinkedHashMap<>();
            one.put("what", ob.what());
            one.put("state", ob.state());
            o.add(one);
        }
        m.put("obligations", o);
        m.put("rules", new LinkedHashMap<String, Object>(rules));
        m.put("tool", tool);
        m.put("image", image);
        return Json.pretty(m) + "\n";
    }

    // A record from its text, strict: duplicate keys, a missing or unknown key, a value of the wrong type, an id that is not 40 or 64 lowercase
    // hexadecimal digits, and any value of "record" but "draft" are refused with why.
    static TreeRecord read(String text) {
        Map<String, Object> m = object("the record", Json.parseStrict(text), KEYS);
        if (!DRAFT.equals(m.get("record"))) throw new IllegalArgumentException("\"record\" is " + Json.write(m.get("record")) + ", and this version reads only \"draft\"");
        Map<String, Object> a = object("approval", m.get("approval"), APPROVAL);
        Approval approval = new Approval(text(a, "result", false), review(a.get("review")), text(a, "login", true), text(a, "commit", true));
        if (!(m.get("obligations") instanceof List<?> list)) throw new IllegalArgumentException("obligations is not a list");
        List<Obligation> obligations = new ArrayList<>();
        for (Object item : list) {
            Map<String, Object> one = object("an obligation", item, OBLIGATION);
            obligations.add(new Obligation(text(one, "what", false), text(one, "state", false)));
        }
        Map<String, Object> r = object("rules", m.get("rules"), RULES);
        Map<String, String> rules = new LinkedHashMap<>();
        for (String k : RULES) rules.put(k, text(r, k, true));
        return new TreeRecord(text(m, "tree", false), text(m, "head", false), text(m, "base", false), text(m, "baseTip", false), text(m, "mergeBase", false),
                text(m, "mandate", true), text(m, "mandateBlob", true), text(m, "scope", true), approval, obligations, rules, text(m, "tool", true), text(m, "image", true));
    }

    private static Map<String, Object> object(String what, Object value, List<String> keys) {
        if (!(value instanceof Map<?, ?>)) throw new IllegalArgumentException(what + " is not a JSON object");
        Map<String, Object> m = Json.obj(value);
        for (String k : m.keySet()) if (!keys.contains(k)) throw new IllegalArgumentException(what + " has a key this version does not read: " + Json.quote(k));
        for (String k : keys) if (!m.containsKey(k)) throw new IllegalArgumentException(what + " has no " + Json.quote(k));
        return m;
    }

    private static String text(Map<String, Object> m, String key, boolean orNull) {
        Object v = m.get(key);
        if (v == null && orNull) return null;
        if (!(v instanceof String s)) throw new IllegalArgumentException(key + " is not " + (orNull ? "text or null" : "text"));
        return s;
    }

    private static Long review(Object v) {
        if (v == null) return null;
        if (!(v instanceof Double d) || d != Math.rint(d) || d < 1 || d > MAX_REVIEW) throw new IllegalArgumentException("approval.review is not a whole number from 1 to 2^53, or null");
        return d.longValue();
    }

    private static void id(String what, String value, boolean orNull) {
        if (value == null && orNull) return;
        if (value == null || !ID.matcher(value).matches()) throw new IllegalArgumentException(what + " is not a git object id (40 or 64 lowercase hexadecimal digits)");
    }

    private static void word(String what, String value, Set<String> words) {
        if (value == null || !words.contains(value)) throw new IllegalArgumentException(what + " is not one of " + new java.util.TreeSet<>(words));
    }
}
