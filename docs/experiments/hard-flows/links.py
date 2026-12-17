"""Recheck the actual links from the twelve team submissions, then test stale references.

Trace checks for a link. The controls ask how much that says about what the suite executes.
"""
import json
import os
import re
import shutil
import tempfile
from pathlib import Path
from types import SimpleNamespace

from assignment import names
from prepare import plan, sha, write
from ticket import STORY, Session


def assess(base, row, location):
    uid, task, lang = (row[k] for k in ("run", "task", "language"))
    arena = Path(os.environ["ARENA"])
    dest = location / "project"
    source = base / "archive" / uid
    receipt = json.loads((source / "receipt.json").read_text())
    impl, driver, smoke = names(task, lang)
    rel = "docs/test-links/" + STORY + ".md"
    shutil.copytree(arena / "staged" / (task+"-"+lang), dest)
    for file in (impl, driver, rel):
        (dest / file).parent.mkdir(exist_ok=True, parents=True)
        shutil.copyfile(source / file, dest / file)
    s = Session(Path(os.environ["CODEROOT"]), dest, SimpleNamespace(PORT=1))
    results = {"run": uid, "files": {k: sha((dest / k).read_bytes()) for k in (impl, driver, rel)},
               "original_verify": json.loads(receipt["verify_log"][-1])["exit"]}

    def trace(key, target=""):
        if target:
            write(dest / rel, f"| TS-01 | {target} |\n")
        s.sdlc("trace", STORY, tag=key, expect=None)
        results[key] = s.rows[-1]["rc"]

    trace("original")
    results["specific"] = bool(re.search(re.escape(driver) + r"#[A-Za-z0-9_$]+", (dest / rel).read_text()))
    s.sdlc("verify", tag="replay", expect=None)
    results["replay"] = s.rows[-1]["rc"]
    # The public smoke test passes on both the limited starter and the delivery.
    trace("unrelated", smoke)
    trace("gone", driver+"#formerExample")
    assert results["gone"] == 1
    with (dest / driver).open("a") as f:
        f.write("\n// formerExample() was retired when the API changed.\n")
    trace("comment")
    trace("missing", "AbsentTest.java" if lang == "java" else "absent.test.cjs")
    return dict(**results, rows=s.rows)


if __name__ == "__main__":
    for entry in plan():
        session = entry["run"]
        output = Path("links") / (session+".json")
        if entry["route"] != "jira" or output.exists() or not (Path("archive") / session / "receipt.json").is_file():
            continue
        with tempfile.TemporaryDirectory() as folder:
            info = assess(Path.cwd(), entry, Path(folder))
        write(output, json.dumps(info, indent=2)+"\n")
        print(session, {k: v for k, v in info.items() if k not in ("run", "files", "rows")}, flush=True)
