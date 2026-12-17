"""Rebuild reviewer selection or regrade an archive of trusted original submissions.

The default runs the public reference controls and example selection. Supplying
--archive executes the submitted Java and JavaScript. Use on inspected inputs only.
"""
import argparse
import json
import tempfile
from pathlib import Path
from unittest.mock import patch

import adapter
import deeper
import grade
import integrity
import transfer
from assignment import names
from prepare import write
from tabulate import reviewer_rows, score


def selection(work, runs, records, expected):
    # Restore *only* the first panel for block one. The selection function reads
    # eligibility and the names of surviving faults, never the candidate files.
    for uid, row in runs.items():
        if row["block"] != "1":
            continue
        info = records[uid, "primary"]
        statuses = {"survived": "pass", "caught": "assertion", "errors": "error", "timeouts": "timeout"}
        variants = {f: [v] for col, v in statuses.items() for f in info[col].split()}
        result = dict(eligible=info["eligible"] == "1", faults=variants)
        write(work / "results" / (uid+".json"), json.dumps({"testing": result}))
    transfer.run(work)
    assert (work / "choices.json").read_bytes() == (integrity.HERE / "choices.json").read_bytes()
    # Run only the chosen review drivers against the supplementary panel.
    deeper.run(work)
    actual = [{k: str(v) for k, v in r.items()} for r in reviewer_rows(work)]
    assert actual == list(expected.values())
    print("Reviewer selection and both sets of reviewer assertions reproduced.", flush=True)


def verify(source, row, records, updated):
    uid, task, lang = (row[k] for k in ("run", "task", "language"))
    driver = names(task, lang)[1]
    output = grade.grade(source, task, lang)
    assert output["suite"] == "pass" and not output["behavior"]["fatal"]
    for k in ("passed", "total"):
        assert output["behavior"][k] == int(row[k]), (uid, k)
    tests = (source / driver).read_text()
    extra = deeper.trial(task, lang, tests)
    for target in [records, updated]:
        if (uid, "primary") not in target:
            continue
        if target is updated:
            with patch.object(grade, "expand", adapter.adapted):
                primary = adapter.original_panel(source)
                extra = deeper.trial(task, lang, tests)
        else:
            primary = output["testing"]
        for panel, data in [("primary", primary), ("additional", extra)]:
            actual = {k: str(v) for k, v in score(uid, panel, data, True).items()}
            assert actual == target[uid, panel], (uid, panel, actual)
    print(uid, output["behavior"]["passed"], "all recorded classifications match", flush=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--archive", choices=["archive"], help="Execute inspected solutions and tests under ./archive")
    parser.add_argument("--ids", nargs="+", help="Regrade only these session IDs in the archive.")
    args = parser.parse_args()
    rows = integrity.inputs(integrity.HERE)
    original, changed = integrity.faults(integrity.HERE, rows)
    packs = integrity.reviewers(integrity.HERE, rows, original)
    if not args.archive:
        if args.ids:
            parser.error("--ids requires --archive")
        with tempfile.TemporaryDirectory() as tmp:
            selection(Path(tmp), rows, original, packs)
        return
    ids = args.ids or list(rows)
    if len(set(ids)) != len(ids) or not set(ids) <= rows.keys():
        parser.error("Repeated or unknown session ID")
    for uid in ids:
        with integrity.submission(rows[uid]) as source:
            verify(source, rows[uid], original, changed)


if __name__ == "__main__":
    main()
