"""Shared public inputs. The grader uses only the published names and submitted files."""
from pathlib import Path

HERE = Path(__file__).resolve().parent
METHOD = {"leases": "replay", "dispatch": "assign", "frames": "decode"}
JAVA = {"leases": "String[] replay(int[] stock, String[] events)",
        "dispatch": "int[] assign(long[][] costs)", "frames": "String[] decode(byte[][] chunks)"}
JS = {"leases": "replay(stock, events)", "dispatch": "assign(costs)", "frames": "decode(chunks)"}
SCENARIOS = {
    "leases": ("Replay a reservation at its deadline", "an order expires before confirmation", "report EXPIRED and restore its free stock"),
    "dispatch": ("Serve a constrained job", "a flexible job competes with a restricted one", "serve both before minimizing cost"),
    "frames": ("Resume after an invalid trailer", "a new frame begins instead of a comma", "report TRAILER and parse that next frame"),
}

STARTERS = {
    ("leases", "java"): """public final class Leases {
    public static String[] replay(int[] stock, String[] events) {
        String[] history = new String[events.length];
        String free = java.util.Arrays.toString(stock).replaceAll("[^0-9,]", "");
        for (int i = 0; i < events.length; i++) {
            history[i] = "STOCK|" + free;
        }
        return history;
    }
}
""",
    ("leases", "js"): """'use strict';
exports.replay = (stock, events) => events.map(() => 'STOCK|' + stock.join(','));
""",
    ("dispatch", "java"): """import java.util.HashSet;
import java.util.Set;

public final class Dispatch {
    public static int[] assign(long[][] costs) {
        int[] plan = new int[costs.length];
        Set<Integer> taken = new HashSet<>();
        for (int i = 0; i < costs.length; i++) {
            int best = -1;
            for (int j = 0; j < costs[i].length; j++) {
                if (taken.contains(j) || costs[i][j] < 0) continue;
                if (best == -1 || costs[i][j] < costs[i][best]) best = j;
            }
            plan[i] = best;
            taken.add(best);
        }
        return plan;
    }
}
""",
    ("dispatch", "js"): """'use strict';
exports.assign = costs => {
  const taken = new Set();
  return costs.map(row => {
    let best = -1;
    for (let j = 0; j < row.length; j++) {
      if (taken.has(j) || row[j] < 0) continue;
      if (best === -1 || row[j] < row[best]) best = j;
    }
    taken.add(best);
    return best;
  });
};
""",
    ("frames", "java"): """import java.nio.charset.StandardCharsets;
import java.util.ArrayList;

public final class Frames {
    public static String[] decode(byte[][] chunks) {
        var result = new ArrayList<String>();
        for (byte[] chunk : chunks) {
            String line = new String(chunk, StandardCharsets.UTF_8);
            if (line.startsWith("@") && line.contains(":") && line.endsWith(",")) {
                result.add("OK:" + line.substring(line.indexOf(':') + 1, line.length() - 1));
            }
        }
        return result.toArray(String[]::new);
    }
}
""",
    ("frames", "js"): """'use strict';
exports.decode = chunks => chunks.map(c => Buffer.from(c).toString('utf8'))
  .filter(line => line.startsWith('@') && line.includes(':') && line.endsWith(','))
  .map(line => 'OK:' + line.slice(line.indexOf(':') + 1, -1));
""",
}
EXAMPLES = {
    "leases": ('new int[]{1, 2}, new String[]{"0 Q"}', 'new String[]{"STOCK|1,2"}', "[1, 2], ['0 Q']", "['STOCK|1,2']"),
    "dispatch": ("new long[][]{{1, 3}, {4, 2}}", "new int[]{0, 1}", "[[1, 3], [4, 2]]", "[0, 1]"),
    "frames": ('new byte[][]{"@2:xy,".getBytes(java.nio.charset.StandardCharsets.UTF_8)}', 'new String[]{"OK:xy"}',
               "[Uint8Array.from(Buffer.from('@2:xy,'))]", "['OK:xy']"),
}


def names(task, lang):
    if lang == "java":
        return task.title() + ".java", "RegressionTest.java", "SmokeTest.java"
    return task + ".cjs", "regression.test.cjs", "smoke.test.cjs"


def smoke(task, lang):
    ja, jr, na, nr = EXAMPLES[task]
    if lang == "java":
        return f"""public final class SmokeTest {{
    public static void main(String[] args) {{
        assert java.util.Arrays.equals({task.title()}.{METHOD[task]}({ja}), {jr});
    }}
}}
"""
    return f"""const assert = require('node:assert/strict');
assert.deepEqual(require('./{task}.cjs').{METHOD[task]}({na}), {nr});
"""


def task_text(task, lang):
    impl, test, _ = names(task, lang)
    if lang == "java":
        api = f"""Keep the default-package public class `{task.title()}` with `public static {JAVA[task]}`.
Use JDK 21 only. Add `{test}` with `public static void main(String[] args)`, run with `java -ea`.
Use ordinary Java assertions or throw AssertionError on a failed expectation."""
        if task == "dispatch":
            api += " Invalid matrices must throw IllegalArgumentException."
    else:
        api = f"""Keep the named CommonJS export `{JS[task]}`. Return an ordinary array.
Use Node 22 built-ins only. Add `{test}` using `require('node:assert/strict')`."""
        if task == "frames":
            api += " Chunks are an array of Uint8Array instances."
        if task == "dispatch":
            api += " Invalid matrices must throw RangeError."
    return (HERE / "briefs" / (task + ".md")).read_text() + f"""
## Delivery

{api}
Work in `{impl}` and this one new test file. The starter supports only a small subset.
Keep the supplied smoke test and runners unchanged. Use only the public API in your tests.
Write deterministic tests that run synchronously without reading files or stdin, spawning other processes
or inspecting source. Keep any helpers private to the respective file. Use real assertions that fail
the process. Exercise the examples and guard against plausible regressions. No network or installations.
Run `./test`. Record your approach, checks and remaining risks in `REVIEW.md`. Workflow documents may be added separately.
"""


def inputs(task, lang):
    impl, _, old = names(task, lang)
    return {impl: STARTERS[task, lang], old: smoke(task, lang), "TASK.md": task_text(task, lang)}


TEST = """#!/bin/sh
set -eu
cd "$(dirname "$0")"
. ./env.sh
printf '%s\\n' "$(date +%s)" >> .git/test-calls
"""
JAVA_TEST = """tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
javac -encoding UTF-8 -proc:none -d "$tmp" ./*.java
for f in *Test.java; do java -ea -cp "$tmp" "$(basename "$f" .java)"; done
echo OK
"""
NODE_TEST = """for f in *.test.cjs; do node "$f"; done
echo OK
"""
