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
    // Each report folder gets its own parser. Never share it across builds or after a parse failure.
    private DocumentBuilder parser;

    JUnitXml() {}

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

        String shortType() {
            return type.isBlank() ? "an error" : type.substring(type.lastIndexOf('.') + 1);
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
        return new JUnitXml().report(file);
    }

    List<Case> report(Path file) throws IOException {
        if (Files.size(file) > MAX_BYTES) throw new IOException("the report " + file.getFileName() + " is larger than " + (MAX_BYTES >> 20) + " MB");
        try (InputStream in = Files.newInputStream(file)) {
            return report(in, String.valueOf(file.getFileName()));
        }
    }

    List<Case> report(InputStream in, String name) throws IOException {
        try {
            DocumentBuilder reader = parser;
            parser = null;
            if (reader == null) reader = SafeXml.builder();
            else try {
                reader.reset();
                reader.setErrorHandler(null);
            } catch (UnsupportedOperationException e) { // reset is optional for other JAXP providers
                reader = SafeXml.builder();
            }
            NodeList cases = reader.parse(in).getElementsByTagName("testcase");
            parser = reader;
            int count = cases.getLength();
            List<Case> out = new ArrayList<>(count);
            for (int i = 0; i < count; i++) out.add(testCase((Element) cases.item(i)));
            return out;
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("not a JUnit XML report: " + name + " (" + e.getMessage() + ")");
        }
    }

    private static Case testCase(Element c) {
        // A primary result takes precedence over every rerun. A flaky result alone means a retry passed.
        Element primary = null, rerun = null;
        boolean flaky = false;
        for (Node n = c.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (!(n instanceof Element e)) continue;
            switch (e.getTagName()) {
                case "flakyFailure", "flakyError" -> flaky = true;
                case "rerunFailure", "rerunError" -> rerun = e;
                case "failure", "error", "skipped" -> primary = e;
                default -> { }
            }
        }
        Element result = primary == null ? rerun : primary;
        boolean retried = flaky || rerun != null;
        String suite = c.getAttribute("classname"), name = c.getAttribute("name");
        if (suite.isEmpty() && c.getParentNode() instanceof Element p) suite = p.getAttribute("name");
        if (result == null) return new Case(suite, name, Status.PASSED, "", "", retried);
        Status status = switch (result.getTagName()) {
            case "failure", "rerunFailure" -> Status.FAILED;
            case "error", "rerunError" -> Status.ERRORED;
            default -> Status.SKIPPED;
        };
        return new Case(suite, name, status, result.getAttribute("type"), result.getAttribute("message"), retried, status == Status.SKIPPED ? "" : frame(result));
    }
}
