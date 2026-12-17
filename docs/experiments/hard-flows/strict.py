"""Exercise strict review on the same semantic controls as weak.py, through both CLIs."""
import json
import os
import re
import shutil
import subprocess
import tempfile
from pathlib import Path

from assignment import METHOD, inputs, names
from controls import vectors
from grade import compact
from local import snapshot
from prepare import git, plan, write
from profile import child_env
from reviewer import reviewer
from weak import BASIC, FAULT, targeted


def command(root, argv):
    result = subprocess.run(argv, cwd=root, timeout=240, text=True, capture_output=True, env=child_env())
    return result.returncode, result.stdout + result.stderr


def run(row, cli, base, arena, folder):
    uid, task, lang = (row[k] for k in ("run", "task", "language"))
    impl, test, _ = names(task, lang)
    repo = folder / "repo"
    repo.mkdir()
    git(repo, "init", "--template=", "-qb", "main")
    for key, value in inputs(task, lang).items():
        write(repo / key, value)
    git(repo, "add", ".")
    git(repo, "commit", "-qm", "Public starter")
    point = git(repo, "rev-parse", "HEAD")
    shutil.copyfile(base / "archive" / uid / impl, repo / impl)
    write(repo / test, vectors(task, lang, [BASIC[task]]))
    before = snapshot(repo)
    # A launcher under another project's .agent/ selects that project. Use the
    # standalone e2e arrangement with the exact compiled classes outside .agent.
    if cli == "full":
        classes = folder / "classes"
        shutil.copytree(arena / "staged" / (task + "-" + lang) / ".agent/.build", classes)
        tool = ["java", "-cp", str(classes), "sdlc.Main"]
    else:
        tool = ["java", "-jar", str(arena / "pilot/kit/sdlc-pilot.jar")]
    target = task.title() + "." + METHOD[task] if lang == "java" else task + ".cjs:" + METHOD[task]
    examples = ["cases", "arrays", lang, target]
    supported = "Numbers.sorted" if lang == "java" else "numbers.cjs:sorted"
    rc, out = command(repo, tool + ["cases", "arrays", lang, supported, "[[4,1]]", "[1,4]"])
    assert rc == 0 and "checked" in out
    rc, out = command(repo, tool + examples + [compact(value) for value in BASIC[task]])
    data = dict(run=uid, cli=cli, basic_rc=rc, basic_output=out)
    for tier, pack in [("independent", reviewer), ("targeted", targeted)]:
        name, content = pack(task, lang)
        write(folder / "independent" / name, content)
        original, replacement = FAULT[uid]
        fault = dict(file=impl, find=original, replace=replacement)
        rules = {"SERVICE-1": dict(file=name, knownFault=fault)}
        write(folder / "plan.json", json.dumps(dict(version=1, requirements=rules)))
        args = ["check", *(["--base"] if cli == "full" else []), "HEAD", "--standalone",
                "--acceptance", "../independent", "--review-plan", "../plan.json", "--strict-review"]
        rc, out = command(repo, tool + args)
        status = re.findall(r"known fault (DETECTED|SURVIVED|INCONCLUSIVE)", out)
        data[tier] = dict(rc=rc, report=out, fault=status[0] if len(status) == 1 else "unknown")
        assert git(repo, "rev-parse", "HEAD") == point and snapshot(repo) == before
    return data


if __name__ == "__main__":
    for case in plan()[:6]:
        for kind in ("pilot", "full"):
            dest = Path("strict") / (case["run"] + "-" + kind + ".json")
            if not dest.exists():
                with tempfile.TemporaryDirectory() as here:
                    result = run(case, kind, Path.cwd(), Path(os.environ["ARENA"]), Path(here))
                write(dest, json.dumps(result, indent=2)+"\n")
                print(case["run"], kind, result["basic_rc"], [(result[t]["rc"], result[t]["fault"])
                                                            for t in ("independent", "targeted")], flush=True)
