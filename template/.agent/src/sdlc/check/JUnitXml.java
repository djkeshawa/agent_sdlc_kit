package sdlc.check;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import javax.xml.parsers.DocumentBuilder;

import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

public final class JUnitXml {
    private JUnitXml() {}

    // NO_RESULT is never read from a report: it is a test whose run on that side did not end or was not made, with the reason as its message.
    public enum Status { PASSED, FAILED, ERRORED, SKIPPED, NO_RESULT }

    private static final long MAX_BYTES = 50L * 1024 * 1024;

    // frame: where Vitest says the failure was thrown, the first "\u276f" line of its text without the sign; empty for any other report.
    public record Case(String suite, String name, Status status, String type, String message, boolean retried, String frame) {
        public Case(String suite, String name, Status status, String type, String message) {
            this(suite, name, status, type, message, false);
        }

        public Case(String suite, String name, Status status, String type, String message, boolean retried) {
            this(suite, name, status, type, message, retried, "");
        }

        String key() {
            return suite + "#" + name;
        }

        boolean failed() {
            return status == Status.FAILED || status == Status.ERRORED;
        }

        Case named(String name) {
            return new Case(suite, name, status, type, message, retried, frame);
        }
    }

    // Index once per report, retaining the order of interleaved nested classes. A '$' can also be part of a class name.
    static final class Suites {
        final List<Case> cases;
        private final Map<String, List<Case>> byClass;

        Suites(List<Case> cases, boolean multiple) {
            this.cases = cases;
            byClass = multiple ? new java.util.HashMap<>() : null;
            if (multiple) for (Case c : cases) byClass.computeIfAbsent(top(c.suite()), k -> new ArrayList<>()).add(c);
        }

        static String top(String cls) {
            int at = cls.indexOf('$');
            return at < 0 ? cls : cls.substring(0, at);
        }

        java.util.stream.Stream<Case> ofClass(String cls, boolean nestedOnly) {
            String nested = cls + "$";
            List<Case> group = byClass == null ? cases : byClass.getOrDefault(top(cls), List.of());
            return group.stream().filter(c -> !nestedOnly && c.suite().equals(cls) || c.suite().startsWith(nested));
        }
    }

    private static String frame(Element e) {
        for (String line : e.getTextContent().split("\\R")) {
            String l = line.strip();
            if (l.startsWith("\u276f ")) return l.substring(2).strip();
        }
        return "";
    }

    // XML 1.0 attribute-value normalization: character references are read, CR LF and a lone CR become LF, then tab and LF become a space.
    public static final class Attributes {
        private final DocumentBuilder builder;

        public Attributes() {
            try {
                builder = SafeXml.builder();
            } catch (javax.xml.parsers.ParserConfigurationException e) {
                throw new IllegalStateException(e);
            }
        }

        public String read(String text) {
            try {
                builder.reset();
                builder.setErrorHandler(null);
                byte[] doc = ("<?xml version=\"1.0\" encoding=\"UTF-8\" ?><a v=\"" + text + "\"/>").getBytes(java.nio.charset.StandardCharsets.UTF_8);
                return builder.parse(new java.io.ByteArrayInputStream(doc)).getDocumentElement().getAttribute("v");
            } catch (org.xml.sax.SAXException | java.io.IOException | RuntimeException e) {
                return null;
            }
        }
    }

    public static List<Case> read(Path file) throws IOException {
        if (Files.size(file) > MAX_BYTES) throw new IOException("the report " + file.getFileName() + " is larger than " + (MAX_BYTES >> 20) + " MB");
        try (InputStream in = Files.newInputStream(file)) {
            return read(in, String.valueOf(file.getFileName()));
        }
    }

    static List<Case> read(byte[] report, String name) throws IOException {
        return read(new java.io.ByteArrayInputStream(report), name);
    }

    private static List<Case> read(InputStream in, String name) throws IOException {
        try {
            NodeList cases = SafeXml.builder().parse(in).getElementsByTagName("testcase");
            List<Case> out = new ArrayList<>();
            for (int i = 0; i < cases.getLength(); i++) {
                Element c = (Element) cases.item(i);
                Status status = Status.PASSED;
                String type = "", message = "", frame = "";
                boolean retried = false, last = false;
                for (Node n = c.getFirstChild(); n != null; n = n.getNextSibling()) {
                    if (!(n instanceof Element e)) continue;
                    switch (e.getTagName()) {
                        // Surefire rerunFailingTestsCount: a case that passed on a rerun has only flakyFailure or flakyError;
                        // one that failed every time has failure or error, then rerunFailure or rerunError.
                        case "flakyFailure", "flakyError" -> retried = true;
                        case "rerunFailure", "rerunError" -> {
                            retried = true;
                            if (!last) {
                                status = e.getTagName().equals("rerunFailure") ? Status.FAILED : Status.ERRORED;
                                type = e.getAttribute("type");
                                message = e.getAttribute("message");
                                frame = frame(e);
                            }
                        }
                        case "failure", "error", "skipped" -> {
                            status = switch (e.getTagName()) {
                                case "failure" -> Status.FAILED;
                                case "error" -> Status.ERRORED;
                                default -> Status.SKIPPED;
                            };
                            type = e.getAttribute("type");
                            message = e.getAttribute("message");
                            frame = status == Status.SKIPPED ? "" : frame(e);
                            last = true;
                        }
                        default -> {
                        }
                    }
                }
                String suite = c.getAttribute("classname");
                if (suite.isEmpty() && c.getParentNode() instanceof Element p) suite = p.getAttribute("name");
                out.add(new Case(suite, c.getAttribute("name"), status, type, message, retried, frame));
            }
            return out;
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("not a JUnit XML report: " + name + " (" + e.getMessage() + ")");
        }
    }
}
