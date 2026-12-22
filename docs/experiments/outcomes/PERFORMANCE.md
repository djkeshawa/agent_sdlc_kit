# What became faster

On Java 21 the median time to check 256 links pointing to a single file fell from **163.4 to 8.0 ms** for quoted JavaScript titles and **121.3 to 7.5 ms** for Java method names. Those are improvements to one operation on grouped input. For a single link the measured difference was only a few microseconds. [Delivery times](README.md) include work outside this operation.

## Link verification

[TraceCost.java](checks/TraceCost.java) creates synthetic suites and checks every required link. Each process performs five warm-up samples and seven measured samples, each averaging `max(1, 128 / links)` calls. Each cell below is the median of four fresh-process medians. We alternated the order of baseline and revision. Speedup is the baseline median divided by the revised median, using unrounded figures. [All 112 observations](trace.csv) include the order, case, runtime and sample. Test correctness is independent of timing.

| Links | Suites | Names and order | Java 17 before → after, ms | Ratio | Java 21 before → after, ms | Ratio |
| ---: | ---: | --- | ---: | ---: | ---: | ---: |
| 1 | 1 | Java | 0.053 → 0.056 | 0.94× | 0.063 → 0.059 | 1.07× |
| 16 | 16 | Java | 0.475 → 0.367 | 1.29× | 0.881 → 0.417 | 2.11× |
| 64 | 1 | Java | 7.099 → 1.058 | 6.71× | 8.407 → 1.131 | 7.43× |
| 128 | 4 | JS grouped | 10.715 → 1.777 | 6.03× | 19.113 → 2.710 | 7.05× |
| 128 | 4 | JS interleaved | 11.659 → 3.299 | 3.53× | 19.334 → 5.106 | 3.79× |
| 256 | 1 | Java | 82.823 → 6.556 | 12.63× | 121.305 → 7.484 | 16.21× |
| 256 | 1 | JS | 131.901 → 6.277 | 21.01× | 163.405 → 8.046 | 20.31× |

The earlier code reloaded every file and compiled a regex for each name. The revised code retains one file for adjacent links, scans for the literal name and verifies matching quotes or a call boundary at the offsets found. Interleaving gives no adjacent file reuse. The measurements include reading the links and task state. They exclude Java process startup. They were collected on a shared Linux machine with concurrent jobs, so the absolute times vary. The single-link Java 17 sample was slightly slower and the paired ratios straddled 1. These numbers do not establish a general performance floor.

**Repeat on the final revision.** When most other jobs had finished, we rebuilt both revisions from Git and ran [eight more pairs per case](trace-confirmation.csv). Each pair used two fresh JVMs. We alternated which revision ran first and which JDK ran first. The same 256-link operation on Java 21 measured 122.4 → 8.3 ms for method names (14.67×) and 211.4 → 7.6 ms for quoted titles (27.64×). All eight pairs for each of those two cases exceeded 10×. Interleaved links improved 3.94×. Keep this repeat separate because machine load changed.

For one Java link the repeat medians were 0.059 → 0.053 ms on JDK 17 and 0.066 → 0.056 ms on JDK 21. The revised version won six of eight pairs on 17 and seven on 21. These differences are small and variable. The reliable benefit here is checking many links in one file.

**Replay.** Run from the kit root with JDK 17 or 21 first on PATH. The timings used `ba7d2d9d`. The code for both operations stayed identical through `13dcc72c`, which the replay compares with the original. The extra argument selects interleaving. Repeat the timing commands in reverse order on alternate runs.

```sh
set -eu
work=$(mktemp -d)
checks=docs/experiments/outcomes/checks
for rev in 3d837e3e 13dcc72c
do
  mkdir -p "$work/$rev"
  git archive "$rev" template/.agent/src | tar -x -C "$work/$rev"
  find "$work/$rev/template/.agent/src" -name '*.java' > "$work/$rev/files"
  javac -encoding UTF-8 -d "$work/$rev/classes" @"$work/$rev/files" "$checks/TraceCost.java" "$checks/Compatibility.java"
  java -Xmx256m -cp "$work/$rev/classes" Compatibility "$work/$rev/results"
  java -Xmx256m -cp "$work/$rev/classes" TraceCost 256 1 js
  java -Xmx256m -cp "$work/$rev/classes" TraceCost 256 1 java
  java -Xmx256m -cp "$work/$rev/classes" TraceCost 128 4 js interleaved
done
cmp "$work/3d837e3e/results" "$work/13dcc72c/results"
```

The [compatibility check](checks/Compatibility.java) compares 350 seeded tables with 14,700 required scenarios per JDK, including absent rows, missing paths, token boundaries, quotes, Unicode and punctuation. The old and new problem lists agreed. This check measures the behavior of a reference lookup. A matching name can still appear in a comment.

The same driver compares how the two shell parsers split 256,608 array assignments per JDK. It places every UTF-16 code unit in three positions and adds 60,000 seeded mixtures of words, whitespace, quotes and globs. It only parses the strings. The comparison is separate from the long-list regression in [QuotedNameTests](../../../template/.agent/src/sdlc/selftest/QuotedNameTests.java).

## Existing launcher

After initial compilation we ran the two documented forms in the same prepared checkout, alternating order and checking exit code, stdout and stderr for equality in each pair. The table shows medians over eight pairs per command after warm-up. [Per-pair timings](launcher.csv) cover both JDKs. This comparison measures a choice of entry point already present in the baseline. It does not compare two implementations of the engine.

| Command | Java 17 source → script, ms | Java 21 source → script, ms |
| --- | ---: | ---: |
| `help` | 729 → 34 | 883 → 50 |
| `status` | 1026 → 445 | 1267 → 502 |
| `trace PAY-100` | 832 → 182 | 1173 → 237 |
| `tasks list PAY-100` | 854 → 219 | 845 → 222 |
| `trace` with current story | 812 → 191 | 778 → 185 |

Run `java .agent/Sdlc.java status` and `sh .agent/bin/sdlc status` from the same installed project. The launcher reuses compiled classes. The CLI checks the source fingerprint and reboots on stale code. The first compile still costs time. No Windows timing was measured.

## Size and trade-offs

Both versions contain 134 production Java files under `template/.agent/src` outside `selftest`. From `3d837e3e` to `13dcc72c` they grew from 35,519 to 35,616 lines, a 0.27% increase. The 204 additions and 107 deletions cover the report, snapshot and matching changes. Nine net lines follow the timed revision `ba7d2d9d` and affect document discovery and approval only. The trace implementation is identical. No new production class or permanent cache was added. The seven delivery roles, review guide and `template/AGENTS.md` together went from 37,948 to 36,597 bytes. The experiment scripts and reports stay outside the shipped template.
