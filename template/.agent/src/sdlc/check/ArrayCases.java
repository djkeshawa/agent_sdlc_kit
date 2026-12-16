package sdlc.check;

import java.io.PrintStream;
import java.util.ArrayList;
import java.util.LinkedHashSet;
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
        // Validate every row before emitting source. An example with eight
        // large arrays can be too big to inline sixteen times in a JVM method.
        StringBuilder examples = new StringBuilder(), start = new StringBuilder();
        Set<String> helpers = new LinkedHashSet<>();
        for (int i = 4; i < args.length; i += 2) {
            if (!(parse(args[i]) instanceof List<?> inputs) || inputs.isEmpty() || inputs.size() > 8) {
                throw new UsageException("Give one to eight arguments per example.");
            }
            List<String> values = new ArrayList<>();
            List<Boolean> arrays = new ArrayList<>();
            for (Object input : inputs) {
                boolean array = input instanceof List<?> || input instanceof Map<?, ?>;
                arrays.add(array);
                values.add(array ? vector(input, java) : integer(input));
            }
            if (!arrays.contains(true)) throw new UsageException("Supply at least one input array.");
            String expected = args[i + 1];
            boolean reject = java ? expected.equals("IllegalArgumentException") : List.of("TypeError", "RangeError").contains(expected);
            if (!reject) expected = vector(parse(expected), java);
            int number = i / 2 - 1;
            String invoke = "checked(" + String.join(", ", values) + ")";
            if (java) {
                helpers.add(javaHelper(args[3], arrays));
                start.append("        example").append(number).append("();\n");
                examples.append("    static void example").append(number).append("() {\n");
                if (reject) examples.append(JAVA_REJECT.formatted(invoke));
                else examples.append("        if (!java.util.Arrays.equals(").append(invoke).append(", ").append(expected)
                        .append(")) throw new AssertionError(\"example ").append(number).append("\");\n");
                examples.append("    }\n");
            } else {
                examples.append(reject ? "assert.throws(() => " : "assert.deepEqual(")
                        .append(invoke).append(", ").append(expected).append(");\n");
            }
        }
        out.println("// Caller-supplied examples. Check the expected values and array preservation rule before use.");
        out.println("// Call checked for every test so a later call cannot hide a change to an input.");
        if (java) {
            out.println("class ArrayExamplesTest {");
            helpers.forEach(out::print);
            out.println("    public static void main(String[] args) {");
            out.print(start);
            out.println("    }");
            out.print(examples);
            out.println("}");
        } else {
            out.print(JS_HELPER.formatted(target.group(1), target.group(2)));
            out.print(examples);
        }
        return 0;
    }

    // Overloads keep ordinary, statically typed calls when examples have different signatures.
    private static String javaHelper(String target, List<Boolean> arrays) {
        List<String> parameters = new ArrayList<>(), arguments = new ArrayList<>();
        StringBuilder copy = new StringBuilder(), checks = new StringBuilder();
        for (int i = 0; i < arrays.size(); i++) {
            String name = "input" + i;
            arguments.add(name);
            parameters.add((arrays.get(i) ? "int[] " : "int ") + name);
            if (!arrays.get(i)) continue;
            copy.append("        int[] before").append(i).append(" = ").append(name).append(" == null ? null : ").append(name).append(".clone();\n");
            checks.append("            if (!java.util.Arrays.equals(").append(name).append(", before").append(i)
                    .append(")) throw new AssertionError(\"").append(name).append(" modified\");\n");
        }
        return "    static int[] checked(" + String.join(", ", parameters) + ") {\n" + copy
                + "        try {\n            return " + target + "(" + String.join(", ", arguments) + ");\n"
                + "        } finally {\n" + checks + "        }\n    }\n";
    }

    private static final String JAVA_REJECT = """
                    try {
                        %s;
                        throw new AssertionError("expected IllegalArgumentException");
                    } catch (IllegalArgumentException expected) {
                        // The contract rejects this input.
                    }
            """;

    private static final String JS_HELPER = """
            const assert = require('node:assert/strict');
            const run = require('./%s').%s;
            assert.equal(typeof run, 'function', 'missing export');
            function checked(...args) {
                const before = args.map(x => Array.isArray(x) ? x.slice() : x);
                try {
                    return run(...args);
                } finally {
                    args.forEach((x, i) => {
                        if (Array.isArray(x)) assert.deepEqual(x, before[i], 'input' + i + ' modified');
                    });
                }
            }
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
