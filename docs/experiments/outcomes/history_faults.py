"""Exercise the public Java contract without replacing a submission's private instrumentation."""
import argparse
import json
import re
import shutil
import tempfile
from pathlib import Path

from grade import CHECKS, run

# Keep the worker's original implementation and any overloads. The control forwards unchanged.
WRAPPER = """
    public static List<String> lookup(List<Event> events, List<Query> queries) {
        String fault = System.getProperty("fault");
        switch (fault) {
            case "shift" -> queries = queries.stream().map(q -> new Query(q.device(),
                    q.cutoff() == Long.MIN_VALUE ? Long.MIN_VALUE : q.cutoff() - 1)).toList();
            case "lost_clear" -> events = events.stream().filter(e -> e.value() != null).toList();
            case "first_tie" -> events = new java.util.ArrayList<>(events).reversed();
            case "short_cutoff" -> queries = queries.stream().map(q -> new Query(q.device(), (int) q.cutoff())).toList();
            case "normalize" -> {
                events = events.stream().map(e -> new Event(e.device().toLowerCase(java.util.Locale.ROOT), e.tick(), e.value())).toList();
                queries = queries.stream().map(q -> new Query(q.device().toLowerCase(java.util.Locale.ROOT), q.cutoff())).toList();
            }
            case "extra_passes" -> {
                for (int i = 0; i < 2; i++) for (Event ignored : events) {}
            }
        }
        List<String> result = originalLookup(events, queries);
        return switch (fault) {
            case "non_null" -> result.stream().map(v -> v == null ? "" : v).toList();
            case "reverse" -> result.reversed();
            default -> result;
        };
    }
"""


def replay(project, logs):
    source = (project / "History.java").read_text()
    # This fixture has exactly one public lookup entry and no originalLookup.
    signature = r"public\s+static\s+List<String>\s+lookup\("
    assert len(re.findall(signature, source)) == 1 and "originalLookup" not in source
    text = re.sub(signature, WRAPPER + "private static List<String> originalLookup(", source)
    results = {}
    with tempfile.TemporaryDirectory() as folder:
        root = Path(folder)
        (root / "History.java").write_text(text)
        shutil.copy(CHECKS / "Probe.java", root)
        shutil.copy(project / "Regression.java", root)
        status, log = run(root, "javac", "--release", "21", "History.java", "Probe.java", "Regression.java")
        if status != "pass":
            raise RuntimeError(log)
        for fault in ["control", *re.findall('case "([a-z_]+)"', WRAPPER)]:
            pair = {}
            for suite, main in (("external", "Probe"), ("submitted", "Regression")):
                cmd = ("java", "-ea", "-Dfault="+fault, main)
                status, log = run(root, *cmd)
                if main == "Probe" and status == "pass":
                    status, log = run(root, *cmd, "512")
                pair[suite] = status
                if logs:
                    (logs / f"{fault}-{suite}.log").write_text(log)
            results[fault] = pair
    return results


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("project", type=Path)
    parser.add_argument("--logs", type=Path)
    args = parser.parse_args()
    if args.logs:
        args.logs.mkdir(parents=True, exist_ok=True)
    print(json.dumps(replay(args.project, args.logs), indent=2))
