# Can a test notice one missing fix?

This is a controlled regression experiment for [the local isolation check](../09-check.md#which-edits-can-disappear).
It measures the information a developer gets from the same patch under two test designs.
The project, implementation, test inputs and expected outcomes are fixed. No model or
external service participates.

## Prediction

Standard shipping should become free at 50. Express should still cost 10 at 60.
The original code gets both wrong. The candidate fixes both rules in one file.
The Java edits have an unchanged line between them. The Node edits sit on adjacent
lines in the same Git hunk. The test drivers use one file each.

| Changed assertions | Ordinary check | Undo standard only | Undo express only |
| --- | --- | --- | --- |
| Standard at 50 | Catches the patch | Detected | Survives |
| Standard at 50 and express at 60 | Catches the patch | Detected | Detected |

The reviewer supplies only the express assertion. With the first driver, the
reviewer should catch the surviving edit in a separate copy. With the second,
there should be no extra reviewer replay. A failed acceptance check must stay
failed. A missing API and a deliberately inconsistent replay must yield
inconclusive evidence.

## Run it

From the kit root, with Bash, Git, Python 3.10+, JDK 21 and Node 22 on PATH.
Use a temporary folder outside the checkout. The baseline is the main commit
before this feature. No project dependencies are installed.

```bash
set -eu
work=$(mktemp -d)
mkdir "$work/base"
git archive cde126e553578db99ba94a8fb92fbf0da3fb9233 template/.agent/src | tar -x -C "$work/base"
for side in base current; do
  src=template/.agent/src
  if [ "$side" = base ]; then src="$work/base/$src"; fi
  find "$src" -name '*.java' -print0 | xargs -0 javac -proc:none -encoding UTF-8 -d "$work/$side-classes"
done
python3 packaging/pilot.py --out "$work"
python3 -m zipfile -e "$work/sdlc-pilot.zip" "$work/pilot"
python3 tests/e2e/isolate.py "$work/current-classes" "$work/pilot/sdlc-pilot.jar" --baseline "$work/base-classes"
```

The [driver](../../tests/e2e/isolate.py) creates temporary repositories, checks
the exit codes, names, line numbers and decisions, compares sequential and
parallel output, and verifies that HEAD, staged changes and project files
remain unchanged. It reports wall seconds per invocation including JVM startup.
Omit `--baseline` to exercise the current full CLI and pilot only. With
`--control-only` the driver accepts builds from before the feature.

## Interpretation

The ordinary check asks a patch-level question. A passing result with the weaker
test is expected. The extra signal is the location of a fix the tests let
disappear. A surviving edit is a prompt to check the requirement. A refactor that preserves
behavior can also survive. A detected edit can reflect an assertion
about the wrong thing. Neither observation measures overall correctness, model
quality or how competing frameworks perform. There is no performance threshold.
