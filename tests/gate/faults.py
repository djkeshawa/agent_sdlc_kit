"""Planted faults: each is a small change to the tool's sources that breaks one rule of pass B (the files that extend an abstract test file of the
change); the self tests must fail for each.

    python3 tests/gate/faults.py [--commit REV] [--jobs N] [--work DIR] [--check] [NAME ...]

For each fault, the template of the working tree (or of commit REV) is copied, each OLD of the fault is replaced by its NEW (OLD must be there
exactly once), and the self tests run in the copy (`java .agent/Sdlc.java selftest`). A fault is caught where the self tests fail. A fault in SAME
is one whose change gives the same behaviour, with the reason; it is listed, not counted as missed. --check only counts each OLD in the sources.

Each fault's self tests have a time limit: five times the time the self tests take in a copy with no fault (measured first, alone), and at
least 600 s. On the limit every process of its run is stopped (its process group). A fault whose self tests failed before the limit is caught,
and its line says that the run was stopped after; one stopped with no failure is "caught (time limit)", counted apart: a hang is a test that
does not say what is wrong. The copy with no fault must pass its self tests in its time, or nothing is run.

Before its self tests run, the copy is compiled as the tool compiles itself (`java .agent/Sdlc.java help`): a fault that does not compile is
"bad", never caught, for the self tests would fail on it whatever they test.

It prints one line per fault and a table at the end, and exits 1 where a fault outside SAME is not caught, is caught only by the time limit, does
not compile, or an OLD is not found once.
"""
import argparse
import io
import os
import shutil
import signal
import subprocess
import sys
import tarfile
import tempfile
import time
from concurrent.futures import ThreadPoolExecutor, as_completed
from pathlib import Path

HERE = Path(__file__).resolve().parent
REPO = HERE.parent.parent
P, W, R, C, CF = "util/Proc.java", "check/Witness.java", "check/Runners.java", "check/Check.java", "check/ClassFile.java"
F, SC, SD, CH, ST = "util/Fs.java", "check/Scratch.java", "check/Sides.java", "check/Change.java", "check/SelfTestRunner.java"
HASH_WALK = ('                    if (budget != null && budget.spent()) return new Hashed(null, "the time ran out while its compiled tests were read");\n'
             '                    Path p = it.next();')
HASH_READ = '                            if (budget != null && budget.spent()) return new Hashed(null, "the time ran out while its compiled tests were read");\n'
OLD_CLOSE = ('''        try (java.util.stream.Stream<Path> s = Files.walk(dir)) {
            for (Path p : s.sorted(java.util.Comparator.reverseOrder()).toList()) {
                if (!Files.isSymbolicLink(p)) p.toFile().setWritable(true);
                Files.deleteIfExists(p);
            }
        } catch (IOException e) {
            System.err.println("[sdlc] could not remove " + dir + ": " + e.getMessage());
        }''')
CLOSE = "        if (!sdlc.util.Fs.removeTree(dir, deadline, clock)) LEFT.add(dir);"

FAULTS = {
    # the one place of the time (refactor A)
    "P01-start-no-budget": [(P, "        if (b != null) {\n            left = b.left();", "        if (false) {\n            left = b.left();")],
    "P02-start-least-1": [(P, "given = left < b.least ? 0 :", "given = left < 1 ? 0 :")],
    "P03-start-no-min": [(P, "(int) Math.min(timeoutSeconds, left);", "timeoutSeconds;")],
    "P04-start-no-cut": [(P, "            if (given < 1) b.cut = true;\n", "")],
    "P05-ranout-empty": [(P, "        if (b != null && given < asked) b.cut = true;\n", "")],
    "P06-exec-no-ranout": [(P, "                ranOut(timeoutSeconds, asked);\n", "")],
    "P07-exec-bypass-start": [(P, "        int timeoutSeconds = start(asked);", "        int timeoutSeconds = asked;")],
    "P08-spent-never": [(P, "            if (clock.getAsLong() < deadline) return false;", "            if (true) return false;")],
    "P09-spent-no-cut": [(P, "            cut = true;\n            return true;", "            return true;")],
    "P10-left-ceil": [(P, "return (deadline - clock.getAsLong()) / 1_000_000_000L;", "return (deadline - clock.getAsLong() + 999_999_999L) / 1_000_000_000L;")],
    "P11-within-no-restore": [(P, "            budget = was;\n", "")],
    "P12-witness-no-budget": [(W, "return Proc.within(limit, () -> passB(", "return Proc.within(null, () -> passB(")],
    "P13-hash-no-spent-walk": [(R, HASH_WALK, "                    Path p = it.next();")],
    "P14-hash-no-spent-read": [(R, HASH_READ, "")],
    "P15-sources-no-spent": [(R, '                    if (budget != null && budget.spent()) throw new IOException("the time ran out while they were read");\n', "")],
    "P16-no-cut-after-discovery": [(W, "        Map<String, Runner.Heirs> found = new LinkedHashMap<>(runner.abstracts(head.dir, maybe, apart, timeout));\n"
                                       "        if (cut()) return late(runner, head, maybe, verdicts, late, notJudged);",
                                    "        Map<String, Runner.Heirs> found = new LinkedHashMap<>(runner.abstracts(head.dir, maybe, apart, timeout));")],
    "P17-no-cut-after-old-discovery": [(W, "Set.of(), timeout);\n            if (cut()) return late(runner, head, maybe, verdicts, late, notJudged);", "Set.of(), timeout);")],
    "P18-cut-false": [(W, "            cut = cut();\n", "            cut = false;\n")],
    "P19-judge-swallow": [(W, "                if (!cut()) throw e; // a copy", "                if (false) throw e; // a copy")],
    "P20-hook-margin-0": [(C, "static final int STOP_HOOK_MARGIN = 60;", "static final int STOP_HOOK_MARGIN = 0;")],
    "P21-min-call-1": [(W, "static final int MIN_CALL_SECONDS = 10;", "static final int MIN_CALL_SECONDS = 1;")],
    "P22-discovery-outside-budget": [(W, "new LinkedHashMap<>(runner.abstracts(head.dir, maybe, apart, timeout));",
                                      "new LinkedHashMap<>(Proc.within(null, () -> runner.abstracts(head.dir, maybe, apart, timeout)));")],
    # the reasons (refactor B)
    "D01-none-any-concrete": [(R, "                if (!any) return Heirs.none(which", "                if (!any) return Heirs.CONCRETE; if (false) return Heirs.none(which")],
    "D02-max-heirs-concrete": [(R, "                if (found.size() > MAX_HEIRS) return Heirs.none(", "                if (found.size() > MAX_HEIRS) return Heirs.CONCRETE; if (false) return Heirs.none(")],
    "D03-unsafe-concrete": [(R, "                if (unsafe) return Heirs.none(", "                if (unsafe) return Heirs.CONCRETE; if (false) return Heirs.none(")],
    "D04-doubtful-concrete": [(R, "                if (found.isEmpty() && doubtful != null) return new Heirs(", "                if (found.isEmpty() && doubtful != null) return Heirs.CONCRETE; if (false) return new Heirs(")],
    "D05-elsewhere-concrete": [(R, "                if (found.isEmpty() && !elsewhere.isEmpty()) return new Heirs(", "                if (found.isEmpty() && !elsewhere.isEmpty()) return Heirs.CONCRETE; if (false) return new Heirs(")],
    "D06-build-why-dropped": [(R, "                    for (String f : m.getValue()) out.put(f, Heirs.unknown(LOOK + why));\n", "")],
    "D07-no-pom-dropped": [(R, "                else out.put(f, Heirs.unknown(LOOK + \"it is not under \" + JVM_ROOT + \" of a module with a pom.xml\"));\n", "")],
    "D08-no-own-class-concrete": [(R, "            if (Files.notExists(compiled.resolve(own + \".class\"), NOFOLLOW)) return Heirs.unknown(",
                                   "            if (Files.notExists(compiled.resolve(own + \".class\"), NOFOLLOW)) return Heirs.CONCRETE; if (false) return Heirs.unknown(")],
    "D09-no-compiled-concrete": [(R, "            if (compiled == null) return Heirs.unknown(LOOK + \"there are no compiled",
                                  "            if (compiled == null) return Heirs.CONCRETE; if (false) return Heirs.unknown(LOOK + \"there are no compiled")],
    "D10-own-unreadable-concrete": [(R, "                return Heirs.unknown(LOOK + \"its class file cannot be read (\"", "                if (true) return Heirs.CONCRETE; return Heirs.unknown(LOOK + \"its class file cannot be read (\"")],
    "D11-chain-unreadable-concrete": [(R, "                return Heirs.none(\"a compiled class or a test source of its module cannot be read (\"",
                                       "                if (true) return Heirs.CONCRETE; return Heirs.none(\"a compiled class or a test source of its module cannot be read (\"")],
    "D12-old-concrete-kept": [(W, "                if (old == null) found.put(e.getKey(), Runner.Heirs.none(", "                if (old == null) {} else if (false) found.put(e.getKey(), Runner.Heirs.none(")],
    "D13-old-unknown-kept": [(W, "                else if (!old.known() || old.bySettings()) found.put(", "                else if (old.bySettings()) found.put(")],
    "D14-line-reason-dropped": [(W, "            } else if (only && h.why() != null) out.add(", "            } else if (false) out.add(")],
    "D15-notchecked-reason-dropped": [(W, "            if (e.getValue().why() != null && !only) notJudged.add(", "            if (false) notJudged.add(")],
    "D16-late-no-line": [(W, "        if (!known.isEmpty()) notJudged.add(\"the test files that extend the abstract class of \"", "        if (false) notJudged.add(\"the test files that extend the abstract class of \"")],
    "D17-notes-dropped": [(W, "        for (Runner.Heirs h : found.values()) notJudged.addAll(h.notes());\n", "")],
    "D18-hash-caps-off": [(R, "                    if (out.size() >= maxFiles) return", "                    if (false) return")],
    "D19-late-line-only-known": [(W, "            boolean only = maybe.contains(v.file()) && v.runner().equals(runner.name()) && v.kind() == Kind.UNKNOWN",
                                  "            boolean only = known.contains(v.file()) && v.runner().equals(runner.name()) && v.kind() == Kind.UNKNOWN")],
    # what the compiler wrote
    "S01-sourcefile-off": [(R, "                    if (!sdlc.util.Fs.name(Path.of(path)).equals(c.sourceFile())) {", "                    if (false) {")],
    "S02-early-off": [(R, "                    if (early.contains(name + \".class\")) {", "                    if (false) {")],
    "S03-classfile-sourcefile-any": [(CF, "\"SourceFile\".equals(texts[name]) && length == 2;", "length == 2;")],
    "S04-nameless-as-elsewhere": [(R, "                    if (c.sourceFile() == null) {\n                        nameless.add(", "                    if (false) {\n                        nameless.add(")],
    # the Stop hook and --since
    "H01-hook-no-via": [(C, "String shown = v.file() + (w.via().containsKey(v.file()) ? \" (\" + w.via().get(v.file()) + \")\" : \"\");", "String shown = v.file();")],
    "H02-hook-no-notjudged": [(C, "        for (String n : w.notJudged()) msg.append(\"Not judged: \").append(n).append('\\n');\n", "")],
    "H03-since-no-via": [(C, "String which = v.file() + (w.via().containsKey(v.file()) ? \" (\" + w.via().get(v.file()) + \")\" : \"\") + \"  \"", "String which = v.file() + \"  \"")],
    "G01-guard-runtime-only": [(W, "        } catch (RuntimeException | Error e) {\n            return new Result(passA,", "        } catch (RuntimeException e) {\n            return new Result(passA,")],
    "T01-since-heirs-as-own": [(C, "                part(parts, count(w, Kind.SENSITIVE, false), \"fail before and pass after\");", "                part(parts, w.count(Kind.SENSITIVE), \"fail before and pass after\");")],
    # the removal of a tree (refactor C)
    "C01-close-walks-and-throws": [(SC, CLOSE, OLD_CLOSE)],
    "C02-remove-never-opens": [(F, "    private static boolean open(Path dir) {\n        try {", "    private static boolean open(Path dir) {\n        if (true) return false;\n        try {")],
    "C03-remove-follows-links": [(F, "            a = Files.readAttributes(p, java.nio.file.attribute.BasicFileAttributes.class, NOFOLLOW);",
                                  "            a = Files.readAttributes(p, java.nio.file.attribute.BasicFileAttributes.class);")],
    "C04-remove-says-gone": [(F, "            return Files.notExists(root, NOFOLLOW);", "            return true;")],
    # the time held back for the removal (refactor D)
    "D20-hold-zero": [(W, "        return (long) Math.ceil(REMOVAL * (Math.max(0, madeNanos) + Math.max(0, largestNanos)));", "        return 0;")],
    "D21-hold-not-applied": [(W, ": new Proc.Budget(limits.deadline() - holdBack(sides.madeNanos(), sides.largestNanos()), MIN_CALL_SECONDS, clock);",
                              ": new Proc.Budget(limits.deadline(), MIN_CALL_SECONDS, clock);")],
    "D22-hold-without-next-copy": [(W, "        return (long) Math.ceil(REMOVAL * (Math.max(0, madeNanos) + Math.max(0, largestNanos)));",
                                    "        return (long) Math.ceil(REMOVAL * Math.max(0, madeNanos));")],
    # QE round 5, on the code of round 6 (the removal is one walk now: the second pass of round 5 is the rights given before a folder is listed)
    "Q5-C01-no-second-pass": [(F, "        if (shut(p)) open(p);\n", "")],
    "Q5-C02-parent-of-root-opened": [(F, "        return up != null && !p.equals(root) && up.startsWith(root) && open(up) && delete(p);",
                                      "        return up != null && open(up) && delete(p);")],
    "Q5-C03-no-line-on-stderr": [(SC, CLOSE, "        sdlc.util.Fs.removeTree(dir, deadline, clock);")],
    "Q5-C04-makeroom-ignores": [(SC, "&& !sdlc.util.Fs.removeTree(target)) throw new IOException(\"cannot remove \" + path);", ") sdlc.util.Fs.removeTree(target);")],
    "Q5-C05-objects-kept": [(CH, "            removal = new Thread(() -> sdlc.util.Fs.removeTree(dir));\n            Runtime.getRuntime().addShutdownHook(removal);\n",
                             "            removal = new Thread(() -> sdlc.util.Fs.removeTree(dir));\n")],
    "Q5-C06-catch-runtime-only": [(F, "        } catch (RuntimeException | Error e) {\n            return false;\n        }\n    }\n\n    private static final class Folder",
                                   "        } catch (RuntimeException e) {\n            return false;\n        }\n    }\n\n    private static final class Folder")],
    "Q5-C07-open-no-dir-check": [(F, "                if (!now.isDirectory()) return false;\n", "")],
    "Q5-D01-oldtests-not-counted": [(SD, "        all.addAll(oldTests.values());\n", "")],
    "Q5-D02-close-no-join": [(SD, "        for (Thread t : removing) {\n            while (t.isAlive()) {", "        for (Thread t : List.<Thread>of()) {\n            while (t.isAlive()) {")],
    "Q5-D03-hold-largest-only": [(W, "        return (long) Math.ceil(REMOVAL * (Math.max(0, madeNanos) + Math.max(0, largestNanos)));",
                                  "        return (long) Math.ceil(REMOVAL * 2 * Math.max(0, largestNanos));")],
    "Q5-D04-hold-quarter": [(W, "    static final double REMOVAL = 0.5;", "    static final double REMOVAL = 0.25;")],
    "Q5-D05-made-not-measured": [(SC, "            s.made = System.nanoTime() - start;\n", "")],
    "Q5-L01-late-no-maybe-line": [(W, "        for (String f : maybe) if (!said.contains(f)) notJudged.add(", "        for (String f : maybe) if (false) notJudged.add(")],
    # the removal has a bound (refactor E)
    "E01-second-pass-down-again": [(F, "                    down.pop();\n                    gone(f.path, true, root);",
                                    "                    down.pop();\n                    if (!gone(f.path, true, root)) enter(f.path, root, down);")],
    "E02-removal-no-deadline": [(F, "                if (clock.getAsLong() >= deadline) return false;\n", "")],
    "E03-hook-removal-no-deadline": [(W, "            if (limits.deadline() != Long.MAX_VALUE) sides.removeBy(", "            if (false) sides.removeBy(")],
    "E04-no-line-after-report": [(C, "            if (left != null) System.err.println(left);\n", "")],
    # an incomplete set gives no "does not test the change" (rule F)
    "F01-incomplete-ignored": [(W, "            if (v.kind() != Kind.PASSES_ON_BOTH || open.isEmpty()) {", "            if (true) {")],
    "F02-nested-silent": [(R, "                    if (name.contains(\"$\")) {\n                        nested.add(oneLine(name + \".class\"));\n                        continue;\n                    }",
                           "                    if (name.contains(\"$\")) continue;")],
    "F03-astray-silent": [(R, "                    if (!source) {\n                        List<String> there", "                    if (!source) continue;\n                    if (false) {\n                        List<String> there")],
    "F04-unjudged-not-said": [(R, "return new Heirs(found, null, List.copyOf(notes), true, unjudged.isEmpty() ? null :", "return new Heirs(found, null, List.copyOf(notes), true, true ? null :")],
    "F05-link-source-silent": [(R, "                    if (!source && Files.isSymbolicLink(checkout.resolve(path))) {\n                        linked.add(oneLine(name + \".class\"));\n                        continue;\n                    }",
                                "                    if (!source && Files.isSymbolicLink(checkout.resolve(path))) continue;")],
    "F06-hidden-judged": [(R, "                    if (sourceless) {\n                        hidden.add(", "                    if (false) {\n                        hidden.add(")],
    "F07-stand-in-unjudged-off": [(ST, "                        if (own.contains(\"unjudged\")) {", "                        if (false) {")],
    # round 7: the build's own settings choose the test classes (R6-H1, R6-M1), and the lows of round 6
    "R01-no-chooses": [(R, "if (!asked) chosen = chooses(checkout,", "if (!asked) chosen = null; if (false) chosen = chooses(checkout,")],
    "R02-unnamed-skipped": [(R, "                    if (!named) {\n                        unnamed.add(", "                    if (!named) {\n                        if (true) continue;\n                        unnamed.add(")],
    "R03-unnamed-not-unjudged": [(R, "closed, unnamed, foreign, second, deep))", "closed, foreign, second, deep))")],
    "R04-config-includes": [(R, "Set<String> choosing = Set.of(\"includes\", \"excludes\",", "Set<String> choosing = Set.of(\"excludes\",")],
    "R05-config-excludes": [(R, "Set<String> choosing = Set.of(\"includes\", \"excludes\",", "Set<String> choosing = Set.of(\"includes\",")],
    "R06-props-ignored": [(R, "            if (props != null) for", "            if (false) for")],
    "R07-mvn-config-ignored": [(R, "                        if (key != null) return CHOOSES + at", "                        if (false) return CHOOSES + at")],
    "R08-env-ignored": [(R, "                if (key != null) return CHOOSES + \"the environment variable \"", "                if (false) return CHOOSES + \"the environment variable \"")],
    "R09-version-ignored": [(R, "            if (!atLeast(version, 2, 22))", "            if (false)")],
    "R10-second-execution": [(R, "            if (runs.size() != 1 || !text(", "            if (false && !text(")],
    "R11-execution-config": [(R, "            set = setting(child(run, \"configuration\"));", "            set = null;")],
    "R13-foreign-astray": [(R, "                    if (c.sourceFile() != null && !c.sourceFile().endsWith(\".java\")) {", "                    if (false) {")],
    "R14-second-astray": [(R, "                    if (!source && host != null && !host.equals(path) && Files.isRegularFile(checkout.resolve(host), NOFOLLOW)) {",
                              "                    if (false) {")],
    "R15-deep-silent": [(R, "                        else if (capped) deep.add(", "                        else if (false) deep.add(")],
    "R16-testjar-ignored": [(R, "                if (a.equals(\"maven-jar-plugin\")) {", "                if (false) {")],
    "R17-extensions-ignored": [(R, "                if (Files.exists(mvn.resolve(\"extensions.xml\"), NOFOLLOW))", "                if (false)")],
    "R18-version-key-chooses": [(R, "            if (key.endsWith(\".version\") || key.endsWith(\"Version\")) return false;\n", "")],
    "R19-sources-no-clock": [(R, "                    if (budget != null && budget.spent()) throw new IOException(\"the time ran out while its test sources were read\");\n", "")],
    "R20-filterarg-define": [(R, "(?:-D|--define)", "(?:-D)")],
    # removal details (L6)
    "L601-no-relist-after-open": [(F, "        if (kids == null && open(p)) kids = list(p);\n", "")],
    "L602-open-drops-other-rights": [(F, "new java.util.HashSet<>(now.permissions());", "new java.util.HashSet<>();")],
    "L603-delete-throw-escapes": [(F, "            Files.deleteIfExists(p);\n            return true;\n        } catch (IOException | RuntimeException e) {",
                                   "            Files.deleteIfExists(p);\n            return true;\n        } catch (IOException e) {")],
    "L604-left-line-unsorted": [(SC, "        java.util.Collections.sort(left);\n", "")],
    "L605-left-line-says-twice": [(SC, "            SAID.add(p);\n", "            SAID.add(p);\n            LEFT.add(p);\n")],
    "L606-remove-left-skips-said": [(SC, "List.of(LEFT, SAID)", "List.of(LEFT)")],
    "L607-holdback-no-largest": [(W, "(Math.max(0, madeNanos) + Math.max(0, largestNanos))", "(Math.max(0, madeNanos))")],
    "L608-removal-past-deadline-0": [(W, "REMOVAL_PAST_DEADLINE = 30_000_000_000L;", "REMOVAL_PAST_DEADLINE = 0L;")],
    "L609-gone-no-parent-open": [(F, "        return up != null && !p.equals(root) && up.startsWith(root) && open(up) && delete(p);", "        return false;")],
    "L610-folder-file-retry": [(F, "        if (!folder) {\n            writable(p);\n            if (delete(p)) return true;\n        }\n", "")],
    # round 6, the fresh tester's first round: what the effective model alone does not show
    "Q101-old-settings-ignored": [(W, "                else if (!old.known() || old.bySettings()) found.put(", "                else if (!old.known()) found.put(")],
    "Q102-no-second-model": [(R, "            if (!asked.equals(plain)) {", "            if (false) {")],
    "Q103-steps-ignored": [(R, "                if (step != null) return CHOOSES + step", "                if (false) return CHOOSES + step")],
    "Q104-unknown-step-allowed": [(R, "                    if (named == null) return why;", "                    if (named == null) continue;")],
    "Q105-step-property-names-ignored": [(R, "for (String n : named) if (filterKey(text(child(config, n)))) return why;", "for (String n : named) if (false) return why;")],
    "Q106-plugin-extensions-ignored": [(R, "                if (text(child(pl, \"extensions\")).equals(\"true\")) return", "                if (false) return")],
    "Q107-shared-tests-ignored": [(R, "                if (!sources.add(dir.normalize()) || !text(child(build, \"directory\"))", "                if (false && !text(child(build, \"directory\"))")],
    "Q108-other-test-folder": [(R, "                if (tests.isEmpty() || !dir.isAbsolute() || !dir.endsWith(Path.of(\"src\", \"test\", \"java\")))",
                                "                if (tests.isEmpty() || !dir.isAbsolute())")],
    "Q109-maven-config-variable": [(R, "\"MAVEN_OPTS\", \"MAVEN_ARGS\", \"MAVEN_CONFIG\", \"MAVEN_DEBUG_OPTS\",", "\"MAVEN_OPTS\", \"MAVEN_ARGS\", \"MAVEN_DEBUG_OPTS\",")],
    "Q110-debug-opts-variable": [(R, "\"MAVEN_OPTS\", \"MAVEN_ARGS\", \"MAVEN_CONFIG\", \"MAVEN_DEBUG_OPTS\",", "\"MAVEN_OPTS\", \"MAVEN_ARGS\", \"MAVEN_CONFIG\",")],
    "Q111-argfile-config-ignored": [(R, "                        if (argFile(text)) return UNREAD + at", "                        if (false) return UNREAD + at")],
    "Q112-argfile-variable-ignored": [(R, "                if (argFile(text)) return UNREAD + \"the environment variable \"", "                if (false) return UNREAD + \"the environment variable \"")],
    "Q113-mavenrc-ignored": [(R, "                if (Files.exists(rc)) return UNREAD", "                if (false) return UNREAD")],
    "Q114-home-mavenrc-not-listed": [(R, "            if (home != null) out.add(Path.of(home, \".mavenrc\"));\n", "")],
    "Q115-nested-skipped": [(R, "                    if (name.contains(\"$\")) {\n                        nested.add(", "                    if (name.contains(\"$\")) {\n                        if (true) continue;\n                        nested.add(")],
    # the fresh tester's second round of round 6
    "Q116-maven4-properties-ignored": [(R, "                    if (Files.exists(mvn.resolve(f), NOFOLLOW)) return UNREAD", "                    if (false) return UNREAD")],
    "Q117-home-maven4-files-ignored": [(R, "                if (Files.exists(f)) return UNREAD + \"Maven 4 reads", "                if (false) return UNREAD + \"Maven 4 reads")],
    "Q118-vm-options-file-not-read": [(R, "(?:@\\\\S|-XX:VMOptionsFile=)", "(?:@\\\\S)")],
    "Q119-clock-lines-any-change": [(R, "digitless(a[i]).equals(digitless(p[i]))) continue;", "true) continue;")],
    "Q120-clock-unstable-compared": [(R, "                if (!p[i].equals(g[i]) && !digitless(p[i]).equals(digitless(g[i]))) return UNREAD",
                                      "                if (false) return UNREAD")],
    "Q121-clock-line-count": [(R, "            if (a.length != p.length) return profile;", "            if (false) return profile;")],
    "Q122-own-passed-before": [(W, "            boolean before = !olds.isEmpty() && olds.stream().allMatch(r -> status(r, k) != null && failed(status(r, k)));",
                                "            boolean before = !olds.isEmpty();")],
    "Q123-own-of-the-change": [(W, " || !below.getOrDefault(v.file(), Set.of()).contains(TestNames.plain(\".java\", name(k)))) {", ") {")],
    "Q124-own-not-said": [(W, "            notJudged.add(v.file() + \": \" + v.name() + \" fails after the change, and it failed", "            if (false) notJudged.add(v.file() + \": \" + v.name() + \" fails after the change, and it failed")],
    "R21-chooses-unknown-kept": [(R, "                    if (h.known()) {\n                        if (!asked)", "                    if (h.known() && h.why() != null) {\n                        if (!asked)")],
}

# A fault whose change gives the same behaviour, with why: listed, not counted as missed.
SAME = {
    "Q5-C07-open-no-dir-check": "open is called only on a path just read as a folder, not a link: the check differs only in a race (QE)",
}


def copy_template(rev, dst):
    if rev is None:
        shutil.copytree(REPO / "template", dst, symlinks=True)
        return
    tar = subprocess.run(["git", "archive", "--format=tar", rev, "template"], cwd=REPO, capture_output=True)
    if tar.returncode != 0:
        sys.exit("faults: git archive %s: %s" % (rev, tar.stderr.decode(errors="replace").strip()))
    with tarfile.open(fileobj=io.BytesIO(tar.stdout)) as t:
        t.extractall(dst.parent, filter="data")


TIMED = "caught (time limit)"


def remove(path):
    """Removes a folder whatever a test left in it (no rights, a tree deeper than a path can name): rm walks it by its handles."""
    if os.path.lexists(path):
        subprocess.run(["chmod", "-R", "u+rwx", str(path)], capture_output=True)
        subprocess.run(["rm", "-rf", str(path)], capture_output=True)


def selftest(work, rev, name, faults, limit):
    """The self tests of a copy with faults planted: (exit or None where stopped at the limit, output, seconds), or a string where an OLD is not
    found once."""
    d = work / name
    remove(d)
    d.mkdir(parents=True)
    copy_template(rev, d / "template")
    tree = d / "template"
    remove(tree / ".agent" / ".build")
    for f, old, new in faults:
        p = tree / ".agent" / "src" / "sdlc" / f
        text = p.read_text()
        if text.count(old) != 1:
            remove(d)
            return "OLD found %d times in %s" % (text.count(old), f)
        p.write_text(text.replace(old, new))
    env = {k: v for k, v in os.environ.items() if not k.upper().startswith("GIT_")}
    subprocess.run(["git", "init", "-q", "-b", "develop"], cwd=tree, env=env, check=True)
    tmp = d / "tmp"
    tmp.mkdir()
    # a fault that does not compile is not a fault the self tests caught: the tool is compiled first, as it compiles itself, and must be there
    try:
        built = subprocess.run(["java", "-Djava.io.tmpdir=" + str(tmp), ".agent/Sdlc.java", "help"], cwd=tree, env=env, capture_output=True, text=True, timeout=limit)
    except subprocess.TimeoutExpired:
        remove(d)
        return "the tool did not compile in %d s" % limit
    if built.returncode != 0 or not (tree / ".agent" / ".build" / "sdlc").is_dir():
        said = [x for x in (built.stdout + built.stderr).splitlines() if "error" in x.lower()]
        remove(d)
        return "does not compile: " + (said[0][:160] if said else "exit %d" % built.returncode)
    t0 = time.time()
    r = subprocess.Popen(["java", "-Djava.io.tmpdir=" + str(tmp), ".agent/Sdlc.java", "selftest"], cwd=tree, env=env, stdout=subprocess.PIPE,
                         stderr=subprocess.STDOUT, text=True, start_new_session=True)
    try:
        out, _ = r.communicate(timeout=limit)
        code = r.returncode
    except subprocess.TimeoutExpired:
        os.killpg(r.pid, signal.SIGKILL)
        out, _ = r.communicate()
        code = None
    took = time.time() - t0
    remove(d)
    return code, out or "", took


def one(work, rev, name, limit):
    ran = selftest(work, rev, name, FAULTS[name], limit)
    if isinstance(ran, str):
        return name, "bad", ran
    code, out, took = ran
    (work / (name + ".log")).write_text(out)
    fails = [x for x in out.splitlines() if x.startswith("FAIL ")]
    result = [x for x in out.splitlines() if "SELFTEST" in x]
    if code is None:
        if fails:
            return name, "caught", "(stopped at the time limit of %d s after it failed) %s" % (limit, fails[0][5:110])
        return name, TIMED, "no self test failed in %d s" % limit
    if code != 0:
        return name, "caught", "%3.0f s  %s" % (took, fails[0][5:110] if fails else (result[-1] if result else "exit %d" % code))
    return name, "same" if name in SAME else "missed", SAME.get(name, result[-1] if result else "the self tests passed")


def main():
    p = argparse.ArgumentParser(description="Plant each fault and run the self tests in a copy.")
    p.add_argument("--commit", help="the commit whose template is copied (default: the working tree)")
    p.add_argument("--jobs", type=int, default=4, help="faults run at once (default 4)")
    p.add_argument("--work", help="the work folder (default: a new temporary folder)")
    p.add_argument("--check", action="store_true", help="only count each OLD in the sources")
    p.add_argument("names", nargs="*", help="run only these faults")
    a = p.parse_args()
    names = a.names or list(FAULTS)
    if a.check:
        base = REPO / "template" / ".agent" / "src" / "sdlc"
        bad = 0
        for n in names:
            counts = [(base / f).read_text().count(old) for f, old, new in FAULTS[n]]
            bad += any(c != 1 for c in counts)
            print(n, counts)
        sys.exit(1 if bad else 0)
    work = Path(a.work) if a.work else Path(tempfile.mkdtemp(prefix="sdlc-faults-"))
    work.mkdir(parents=True, exist_ok=True)
    clean = selftest(work, a.commit, "no-fault", [], 3600)
    if isinstance(clean, str) or clean[0] != 0:
        sys.exit("faults: the self tests of the copy with no fault do not pass in 3600 s, so no fault can be told caught")
    limit = max(600, int(5 * clean[2]))
    print("faults: %d faults, %d at once, work folder %s; the self tests with no fault took %.0f s, so each fault has %d s" % (len(names), a.jobs, work,
          clean[2], limit), flush=True)
    rows = []
    with ThreadPoolExecutor(a.jobs) as ex:
        futures = {ex.submit(one, work, a.commit, n, limit): n for n in names}
        for f in as_completed(futures):
            name, how, why = f.result()
            rows.append((name, how, why))
            print("%-36s %-19s %s" % (name, how, why), flush=True)
    rows.sort(key=lambda r: names.index(r[0]))
    print()
    for how in ("caught", TIMED, "same", "missed", "bad"):
        print("%s: %d" % (how, sum(1 for r in rows if r[1] == how)))
    for name, how, why in rows:
        if how in ("missed", "bad", TIMED):
            print("  %s %s: %s" % (how, name, why))
    sys.exit(1 if any(r[1] in ("missed", "bad", TIMED) for r in rows) else 0)


if __name__ == "__main__":
    main()
