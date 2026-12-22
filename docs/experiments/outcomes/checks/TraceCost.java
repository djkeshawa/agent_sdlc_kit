import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

import sdlc.core.Ctx;
import sdlc.core.Store;
import sdlc.core.Work;
import sdlc.workflow.Trace;

/** Synthetic cost of checking links in a warm JVM. Timing never determines test success. */
public final class TraceCost {
    private static final String STORY = "PROJ-1";

    public static void main(String[] args) throws Exception {
        int count = Integer.parseInt(args[0]), files = Integer.parseInt(args[1]);
        boolean js = args[2].equals("js"), interleaved = args.length > 3;
        Path root = Files.createTempDirectory("trace-cost");
        try {
            Ctx.initWithoutSettings(root);
            Path links = Files.createDirectories(root.resolve("docs/test-links")).resolve(STORY + ".md");
            List<String> ids = new ArrayList<>();
            StringBuilder table = new StringBuilder();
            for (int group = 0; group < files; group++) {
                String path = "suite" + group + (js ? ".test.js" : ".java");
                StringBuilder body = new StringBuilder();
                for (int i = group; i < count; i += files) {
                    String ts = "TS-" + i, name = "processTicket" + i;
                    ids.add(ts);
                    table.append("| ").append(ts).append(" | ").append(path).append('#').append(name).append(" |\n");
                    body.append(js ? "test('" + name + "', () => {\n" : "@Test void " + name + "() {\n");
                    for (int n = 0; n < 7; n++) body.append("    assertEquals(copy.get(" + n + "), original.get(" + n + "));\n");
                    body.append(js ? "});\n" : "}\n");
                }
                Files.writeString(root.resolve(path), body);
            }
            Files.writeString(links, table);
            if (interleaved) ids.sort(Comparator.comparingInt(id -> Integer.parseInt(id.substring(3))));
            Work.save(STORY, Store.map("tasks", Store.map("PROJ-2", Store.map("scenarios", ids))));
            int repeats = Math.max(1, 128 / count);
            double[] samples = new double[7];
            for (int sample = -5; sample < samples.length; sample++) {
                long start = System.nanoTime();
                for (int j = 0; j < repeats; j++) {
                    if (!Trace.problems(STORY).isEmpty()) throw new AssertionError("invalid fixture");
                }
                if (sample >= 0) samples[sample] = (System.nanoTime() - start) * 1e-6 / repeats;
            }
            Arrays.sort(samples);
            System.out.println(samples[samples.length / 2]);
        } finally {
            try (var all = Files.walk(root)) {
                for (Path file : all.sorted(Comparator.reverseOrder()).toList()) Files.delete(file);
            }
        }
    }
}
