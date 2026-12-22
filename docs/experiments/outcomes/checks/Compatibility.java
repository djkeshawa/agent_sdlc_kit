import java.io.BufferedOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Random;

import sdlc.core.Ctx;
import sdlc.core.Store;
import sdlc.core.Work;
import sdlc.util.Json;
import sdlc.util.ShellWords;
import sdlc.workflow.Trace;

/** Run separately against each revision. Compare the two result files on the same JDK. */
public final class Compatibility {
    public static void main(String[] args) throws IOException {
        Path root = Files.createTempDirectory("kit-compatibility");
        try (var out = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(Path.of(args[0]))))) {
            Ctx.initWithoutSettings(root);
            links(root, out);
            arrays(out);
        } finally {
            try (var paths = Files.walk(root)) {
                for (Path file : paths.sorted(Comparator.reverseOrder()).toList()) Files.delete(file);
            }
        }
    }

    private static void links(Path root, DataOutputStream out) throws IOException {
        Path table = Files.createDirectories(root.resolve("docs/test-links")).resolve("ABC-1.md");
        String[] names = {"run", "run1", "run2", "a$B", "check[1]", "mixed#name", "$d", "tÉst", "Ĳ", "漢字",
                "a.b*", "🙂", "show flag", "(weird)", "x", "xx", "foo\\E", "case file"};
        String[] files = {"m.java", "m.java", "m.java", "s.js", "s.js", "file name", "empty", "missing"};
        Random r = new Random(24360);
        for (int sample = 0; sample < 350; sample++) {
            for (String file : files) {
                if (file.equals("missing")) continue;
                StringBuilder body = new StringBuilder();
                for (String name : names) {
                    String use = switch (r.nextInt(9)) {
                        case 0 -> name + "  (";
                        case 1 -> "no" + name + "()";
                        case 2 -> "test('" + name + "', ...);";
                        case 3 -> "test(\"" + name + "\", ...);";
                        case 4 -> "test(`" + name + "`, ...);";
                        case 5 -> "// " + name + "\n()";
                        case 6 -> "prefix" + name + "( ..." + name + "(...)";
                        default -> "";
                    };
                    if (!file.equals("empty")) body.append(use).append("\r\n");
                }
                Files.writeString(root.resolve(file), body);
            }
            var ids = new ArrayList<String>();
            var rows = new StringBuilder();
            for (int j = 0; j < 42; j++) {
                String id = "TS-" + j, file = files[r.nextInt(files.length)], test = names[r.nextInt(names.length)];
                ids.add(id);
                String target = switch (r.nextInt(18)) {
                    case 1 -> "manual: evidence";
                    case 2 -> "n/a: moved";
                    case 3 -> "Other-repo: example";
                    case 4 -> file;
                    case 5 -> " ";
                    case 6 -> file + "#";
                    default -> file + "#" + test;
                };
                if (r.nextInt(8) > 0) rows.append("| " + id + " | " + target + " | ok |\n");
            }
            Files.writeString(table, rows);
            Work.save("ABC-1", Store.map("tasks", Store.map("ABC-2", Store.map("scenarios", ids))));
            out.writeUTF(Json.write(Trace.problems("ABC-1")));
        }
    }

    private static void arrays(DataOutputStream out) throws IOException {
        // Preserve even unpaired UTF-16 code units in the comparison file.
        for (int i = 0; i <= Character.MAX_VALUE; i++) {
            char c = (char) i;
            array(out, " abc  " + c + " z 'q' ");
            array(out, "ab  '" + c + "'   end");
            array(out, "ab  \"" + c + "\"  ");
        }
        var r = new Random(7371);
        String[] parts = {"", "'a'", "b", "*.txt", "\"*\"", "???", "'x y'", "  ", "'q'", "\t", "\n", "\f",
                "'", "\"", "+", "_", "'@=:/+,-'", ".aaa", "%#", "é", "\u2003", "-", "'z'\"z\""};
        for (int i = 0; i < 60000; i++) {
            var body = new StringBuilder();
            for (int j = r.nextInt(7); j >= 0; j--) body.append(parts[r.nextInt(parts.length)]);
            array(out, body.toString());
        }
    }

    private static void array(DataOutputStream out, String body) throws IOException {
        out.writeUTF(Json.write(ShellWords.commands("files=(" + body + ")")));
    }
}
