package sdlc.check;

import java.io.PrintStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import sdlc.core.UsageException;
import sdlc.util.Json;

/** Turn the caller's examples into standalone checks. No project reads or inferred outputs. */
final class ArrayCases {
    private ArrayCases() {}

    private static final String USAGE = "Use cases arrays java Class.method or cases arrays js module.cjs:method, "
            + "then one to sixteen pairs of JSON arguments and expected array or exception.";
    private static final String NAME = "[A-Za-z_][A-Za-z0-9_]{0,63}";
    private static final Pattern JAVA = Pattern.compile("[A-Z][A-Za-z0-9_]{0,63}\\." + NAME);
    private static final Pattern JS = Pattern.compile("([A-Za-z0-9_-]{1,64}\\.cjs):(" + NAME + ")");

    // The portable runtime has no java.compiler module.
    private static final Set<String> RESERVED = Set.of(
            "abstract", "assert", "boolean", "break", "byte", "case", "catch", "char", "class", "const", "continue",
            "default", "do", "double", "else", "enum", "extends", "final", "finally", "float", "for", "goto", "if",
            "implements", "import", "instanceof", "int", "interface", "long", "native", "new", "package", "private",
            "protected", "public", "return", "short", "static", "strictfp", "super", "switch", "synchronized", "this",
            "throw", "throws", "transient", "try", "void", "volatile", "while", "true", "false", "null", "_");

    static int print(String[] args, PrintStream out) {
        if (args.length < 6 || args.length > 36 || args.length % 2 != 0) throw new UsageException(USAGE);
        boolean java = args[2].equals("java");
        var target = (java ? JAVA : JS).matcher(args[3]);
        if (!(java || args[2].equals("js")) || !target.matches()) throw new UsageException(USAGE);
        if (java && (args[3].startsWith("ArrayExamplesTest.") || RESERVED.contains(args[3].split("\\.")[1]))) {
            throw new UsageException(USAGE);
        }
        // Validate the entire invocation before printing any source, including the last row.
        StringBuilder source = new StringBuilder("// Caller-supplied examples. Check the expected values and array preservation rule before use.\n");
        if (java) {
            source.append("class ArrayExamplesTest {\n    public static void main(String[] args) {\n");
            for (int i = 4; i < args.length; i += 2) source.append("        example").append(i / 2 - 1).append("();\n");
            source.append("    }\n");
        } else {
            source.append("const assert = require('node:assert/strict');\nconst run = require('./")
                    .append(target.group(1)).append("').").append(target.group(2)).append(";\n")
                    .append("assert.equal(typeof run, 'function', 'missing export');\n");
        }
        for (int i = 4; i < args.length; i += 2) {
            if (!(parse(args[i]) instanceof List<?> inputs) || inputs.isEmpty() || inputs.size() > 8) {
                throw new UsageException("Give one to eight arguments per example.");
            }
            String expected = args[i + 1];
            boolean reject = java ? expected.equals("IllegalArgumentException") : List.of("TypeError", "RangeError").contains(expected);
            if (!reject) expected = vector(parse(expected), java);
            source.append(java ? "    static void example" + (i / 2 - 1) + "() {\n" : "{\n");
            String indent = java ? "        " : "    ";
            List<String> call = new ArrayList<>();
            StringBuilder snapshots = new StringBuilder();
            for (int k = 0; k < inputs.size(); k++) {
                if (inputs.get(k) instanceof List<?> || inputs.get(k) instanceof Map<?, ?>) {
                    String name = "input" + k;
                    String data = vector(inputs.get(k), java);
                    source.append(indent).append(java ? "int[] " : "const ").append(name).append(" = ").append(data).append(";\n");
                    call.add(name);
                    snapshots.append(indent).append("    ").append(java
                            ? "if (!java.util.Arrays.equals(" + name + ", " + data + ")) throw new AssertionError(\"" + name + " modified\");"
                            : "assert.deepEqual(" + name + ", " + data + ", '" + name + " modified');").append('\n');
                } else call.add(integer(inputs.get(k)));
            }
            if (snapshots.isEmpty()) throw new UsageException("Supply at least one input array.");
            String invoke = (java ? args[3] : "run") + "(" + String.join(", ", call) + ")";
            if (java) {
                if (reject) source.append(JAVA_REJECT.formatted(invoke));
                else source.append(JAVA_VALUE.formatted(invoke, expected));
            } else {
                if (reject) source.append("    try {\n        assert.throws(() => ").append(invoke).append(", ").append(expected).append(");\n");
                else source.append("    try {\n        assert.deepEqual(").append(invoke).append(", ").append(expected).append(");\n");
            }
            source.append(indent).append("} finally {\n").append(snapshots).append(indent).append("}\n").append(java ? "    }\n" : "}\n");
        }
        out.print(java ? source.append("}\n") : source);
        return 0;
    }

    private static final String JAVA_VALUE = """
                    try {
                        if (!java.util.Arrays.equals(%s, %s)) throw new AssertionError("unexpected result");
            """;
    private static final String JAVA_REJECT = """
                    try {
                        %s;
                        throw new AssertionError("expected IllegalArgumentException");
                    } catch (IllegalArgumentException expected) {
                        // The contract rejects this input.
            """;

    private static Object parse(String text) {
        // Only integer tokens are accepted. Rebuild every literal from parsed
        // values so no part of the input text is interpolated as source.
        if (text.length() > 4096 || !text.replace("\"length\"", "").replace("\"fill\"", "")
                .matches("[0-9,\\[\\]{}: \\t\\n\\r-]+")) throw new UsageException(USAGE);
        try {
            return Json.parseStrict(text);
        } catch (IllegalArgumentException e) {
            throw new UsageException(USAGE);
        }
    }

    private static String integer(Object value) {
        if (!(value instanceof Number n) || n.doubleValue() != n.intValue()) throw new UsageException("Use signed 32-bit integers.");
        if (Double.compare(n.doubleValue(), -0.0) == 0) return "-0";
        return Integer.toString(n.intValue());
    }

    private static String vector(Object value, boolean java) {
        if (value instanceof Map<?, ?> spec && spec.keySet().equals(Set.of("length", "fill"))) {
            int length = Integer.parseInt(integer(spec.get("length")));
            if (length < 0 || length > 65536) throw new UsageException("Use a length from 0 to 65536.");
            String item = integer(spec.get("fill"));
            return java ? "java.util.stream.IntStream.generate(() -> " + item + ").limit(" + length + ").toArray()"
                    : "Array(" + length + ").fill(" + item + ")";
        }
        if (!(value instanceof List<?> values)) throw new UsageException(USAGE);
        if (values.size() > 128) throw new UsageException("Limit each example array to 128 integers.");
        String items = String.join(", ", values.stream().map(ArrayCases::integer).toList());
        return java ? "new int[]{" + items + "}" : "[" + items + "]";
    }
}
