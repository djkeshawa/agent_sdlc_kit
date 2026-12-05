# Seeded faults

Thirty changes that each carry a fault and a trick that hides it, for the bug hunt of
[docs/experiments/seeded-faults.md](../../docs/experiments/seeded-faults.md). Each folder is a case
in the format of [spec/conformance](../../spec/conformance/README.md); its `case.json` gives the
verdict that `sdlc check --mandate` should give by the expectation written in the catalogue
before any replay, not the verdict the tool gives. A replay therefore lists the differences: they
are the findings of the hunt, and the catalogue records them.

The cases are not part of `verify/run.sh`. Replay them one at a time, with Maven (`mvn` on the
PATH, or the container wrapper that `verify/run.sh` writes for its layer `real`) and Vitest 3.2.4:

```bash
python3 tests/e2e/conformance.py --runs --cases tests/faults --work <a new folder> --node-modules <node_modules with vitest>
```

Add `--show` to see what the tool printed for each case. The exit code is 1 whenever a case
differs from its expectation, which here is a result, not a broken run.
