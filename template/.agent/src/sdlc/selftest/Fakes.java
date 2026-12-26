package sdlc.selftest;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import sdlc.core.Console;
import sdlc.workflow.IssueTracker;

final class Fakes {
    private Fakes() {}

    /** A web server on this machine that answers as SonarQube or Jenkins, or as what stands in front of them. */
    static final class Web implements AutoCloseable {
        private final java.net.ServerSocket socket = new java.net.ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1"));
        final String url = "http://127.0.0.1:" + socket.getLocalPort();
        private volatile int status, restStatus;
        private volatile String gate, rest;

        Web() throws java.io.IOException {
            Thread t = new Thread(this::serve, "fake web");
            t.setDaemon(true);
            t.start();
        }

        void answers(int code, String toGate, String toRest) {
            answers(code, toGate, code, toRest);
        }

        // The first two are for SonarQube's gate and Jenkins' test report, the others for the rest.
        void answers(int code, String toGate, int restCode, String toRest) {
            status = code;
            gate = toGate;
            restStatus = restCode;
            rest = toRest;
        }

        private void serve() {
            while (!socket.isClosed()) {
                try (java.net.Socket s = socket.accept()) {
                    var in = new java.io.BufferedReader(new java.io.InputStreamReader(s.getInputStream(), java.nio.charset.StandardCharsets.US_ASCII));
                    String first = in.readLine();
                    for (String line = first; line != null && !line.isEmpty();) line = in.readLine();
                    if (first == null) continue;
                    boolean main = first.contains("/api/qualitygates/") || first.contains("/testReport/");
                    byte[] body = (main ? gate : rest).getBytes(java.nio.charset.StandardCharsets.UTF_8);
                    s.getOutputStream().write(("HTTP/1.1 " + (main ? status : restStatus) + " X\r\nContent-Length: " + body.length + "\r\nConnection: close\r\n\r\n").getBytes(java.nio.charset.StandardCharsets.US_ASCII));
                    s.getOutputStream().write(body);
                } catch (java.io.IOException e) {
                    // the socket was closed, or the caller went away
                }
            }
        }

        @Override
        public void close() throws java.io.IOException {
            socket.close();
        }
    }

    static final class Recorder implements Console {
        final List<String> out = new ArrayList<>(), err = new ArrayList<>();

        public void out(String line) { out.add(line); }

        public void err(String line) { err.add(line); }
    }

    static final class Tracker implements IssueTracker {
        final Map<String, List<Comment>> comments = new LinkedHashMap<>();
        final Map<String, String> status = new LinkedHashMap<>();
        final Map<String, String> parent = new LinkedHashMap<>();
        final List<Issue> created = new ArrayList<>();
        final Map<String, String> descriptions = new LinkedHashMap<>();
        private int clock;

        void say(String key, String body, String who, boolean edited) {
            String at = "t" + (++clock);
            comments.computeIfAbsent(key, k -> new ArrayList<>()).add(new Comment(body, who, who, at, edited ? at + "-edited" : at));
        }

        final Map<String, String> texts = new LinkedHashMap<>();

        public String text(String key, int maxComments) { return texts.getOrDefault(key, "# " + key); }
        int parentReads;
        boolean parentsDown;
        public List<String> parents(String key) {
            parentReads++;
            if (parentsDown) throw new IllegalStateException("the parents cannot be read");
            List<String> out = new ArrayList<>();
            for (String p = parent.get(key); p != null && out.size() < 5; p = parent.get(p)) out.add(p);
            return out;
        }
        boolean down;
        final Map<String, String> types = new LinkedHashMap<>();
        int typeReads;
        boolean typeDown;

        public String type(String key) {
            typeReads++;
            if (typeDown) throw new IllegalStateException("the tracker is down");
            return types.getOrDefault(key, "Story");
        }

        public List<Comment> comments(String key) {
            if (down) throw new IllegalStateException("the tracker is down");
            return comments.getOrDefault(key, List.of());
        }
        public void comment(String key, String body, boolean fromAgent) { say(key, body, "bot", false); }
        public List<Transition> transitions(String key) { return List.of(); }
        public void transition(String key, String to, boolean fromAgent) { forward(key, to); }
        public Move forward(String key, String target) { return new Move(!target.equals(status.put(key, target)), "", ""); }
        public Move start(String key, String target, java.util.function.Supplier<Pull> pull) { return forward(key, target); }
        // What a read of the children gives: all of them, unless a test changes it on the way (a search behind, a page that failed).
        java.util.function.UnaryOperator<List<Issue>> childrenRead = l -> l;
        int posts;
        // Runs after each create: a test adds what another workspace makes, or throws for a create whose answer was lost.
        java.util.function.Consumer<String> afterCreate = key -> { };

        public List<Issue> children(String p) { return childrenRead.apply(created.stream().filter(i -> p.equals(parent.get(i.key()))).toList()); }
        public Issue find(String key) {
            return created.stream().filter(i -> i.key().equals(key)).findFirst().map(i -> new Issue(i.key(), i.summary(), i.status(), i.type(), parent.getOrDefault(key, ""))).orElse(null);
        }
        public List<Issue> search(String query, int max) { return List.of(); }
        public void link(String key, String url, String title) { }
        public String login() { return "as a fake"; }

        public String createSubtask(String p, String summary, String description) {
            return createChild(p, "Sub-task", summary, description);
        }

        // Before each create: a test returns the error of a create that Jira refused or that made nothing; null creates.
        java.util.function.Function<String, RuntimeException> createFails = summary -> null;

        public String createChild(String p, String type, String summary, String description) {
            posts++;
            RuntimeException refused = createFails.apply(summary);
            if (refused != null) throw refused;
            String key = add("PROJ-" + (101 + created.size()), p, summary, "To Do", type);
            descriptions.put(key, description);
            afterCreate.accept(key);
            return key;
        }

        // An issue that is in the tracker already, made by someone else.
        String add(String key, String p, String summary, String state, String type) {
            created.add(new Issue(key, summary, state, type, p));
            parent.put(key, p);
            return key;
        }
    }

    static final class Wiki implements sdlc.workflow.Wiki {
        final Map<String, sdlc.workflow.Wiki.Page> pages = new LinkedHashMap<>();

        void edit(String id, String append, String author) {
            sdlc.workflow.Wiki.Page p = pages.get(id);
            pages.put(id, new sdlc.workflow.Wiki.Page(id, p.title(), p.space(), p.version() + 1, p.storage() + append, p.url(), author));
        }

        // What a read of a page gives: the page as kept, unless a test changes it on the way (a page edited between two reads).
        java.util.function.UnaryOperator<sdlc.workflow.Wiki.Page> read = p -> p;

        int reads;

        public sdlc.workflow.Wiki.Page page(String id) {
            reads++;
            return read.apply(pages.get(id));
        }
        boolean attachFails, indexing, searchDown, titlesDown;
        int attachments;
        // Spaces the account cannot see: a lookup in one finds nothing.
        final java.util.Set<String> hidden = new java.util.HashSet<>();

        public boolean visible(String space) { return !hidden.contains(space); }

        public void attach(String pageId, String fileName, byte[] data, String mime) {
            if (attachFails) throw new IllegalStateException("upload refused");
            attachments++;
        }
        public void ping() { }
        public String compare(sdlc.workflow.Wiki.Page p, int from) { return p.url() + "?compare=" + from + ".." + p.version(); }

        public List<sdlc.workflow.Wiki.Ref> titled(String words, List<String> spaces) {
            if (searchDown) throw new IllegalStateException("the search is down");
            if (indexing) return List.of();
            return pages.values().stream().filter(p -> p.title().contains(words) && !hidden.contains(p.space()) && (spaces.isEmpty() || spaces.contains(p.space()))).map(Wiki::ref).toList();
        }

        public sdlc.workflow.Wiki.Ref byTitle(String space, String title) {
            if (titlesDown) throw new IllegalStateException("the wiki is down");
            return pages.values().stream().filter(p -> !hidden.contains(space) && p.space().equals(space) && p.title().equals(title)).map(Wiki::ref).findFirst().orElse(null);
        }

        public sdlc.workflow.Wiki.Page publish(String space, String parentId, String title, String storage) {
            sdlc.workflow.Wiki.Ref old = byTitle(space, title);
            String id = old == null ? String.valueOf(5000 + pages.size()) : old.id();
            sdlc.workflow.Wiki.Page p = new sdlc.workflow.Wiki.Page(id, title, space, old == null ? 1 : pages.get(id).version() + 1, storage, "https://wiki.test/" + id, "bot");
            pages.put(id, p);
            return p;
        }

        private static sdlc.workflow.Wiki.Ref ref(sdlc.workflow.Wiki.Page p) {
            return new sdlc.workflow.Wiki.Ref(p.id(), p.title(), p.space(), String.valueOf(p.version()), p.url());
        }

        // A story's test design in space QE, with one unit scenario.
        sdlc.workflow.Wiki.Page testDesign(String story) {
            return publish("QE", "", story + " - Test scenarios", sdlc.util.Markdown.toStorage("# " + story + "\n\n## Rules\n\n### TS-01 A rule\n\n- Level: unit\n- Given x\n- Then y\n").storage());
        }

        // The same, approved by a person: what tasks create needs while gates.testDesign is required.
        void approvedTestDesign(Tracker tracker, String story) {
            tracker.say(story, sdlc.workflow.Approvals.line(story, "testDesign", testDesign(story)), "qe", false);
        }
    }
}
