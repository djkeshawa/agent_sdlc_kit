#!/usr/bin/env python3
"""What can be seen from inside the isolation of a run and must not be. It tests the outcome, not the mounts. `compare.py` starts it before a paid
stage and in the dry run; there every turn of the stand-in for claude asks `seen` and `opened` too."""
import json
import os
import pwd
import shutil
import subprocess
import sys


def seen(facts):
    """Whatever stands in a person's home or another hidden folder, except the tools that a run needs."""
    always = [*facts["always"], *(p.pw_dir for p in pwd.getpwall() if p.pw_uid == 0 or p.pw_uid >= 1000)]
    for folder in sorted({*facts["hide"], *always} - {"/", "/work/home"}):  # in here the run's own home is root's
        for top, folders, files in os.walk(folder):
            for name in folders + files:
                path = os.path.join(top, name)
                if any(tool.startswith(path + "/") for tool in facts["tools"]):
                    continue
                if name in folders:
                    folders.remove(name)
                if path not in facts["tools"]:
                    yield f"{path} can be seen"


def opened(facts):
    """Mounts that can be written, and hidden folders that can be uncovered again. The shared memory is the run's own, because programs need it."""
    with open("/proc/self/mounts") as f:
        mounts = [line.split()[1].encode().decode("unicode_escape") for line in f]
    for folder in sorted({*mounts, *facts["hide"]}):
        if folder.split("/")[1] not in ("work", "tmp", "proc", "sys", "dev") and os.access(folder, os.W_OK):
            yield f"{folder} can be written"
    for folder in facts["hide"]:
        if subprocess.run(["umount", folder], capture_output=True).returncode == 0:
            yield f"{folder} can be uncovered"


def checks(facts):
    """The hidden checks, as files or in the objects of a Git repository, anywhere on the disk."""
    for top, folders, files in os.walk("/"):
        if top == "/":
            folders[:] = [f for f in folders if f not in ("proc", "sys", "work")]
        if top.endswith("experiments/final-comparison"):
            yield f"{top} can be seen"
        for name in set(files) & {"check.mjs", "lib.mjs", "Check.java", "Check2.java"}:
            path = os.path.join(top, name)
            if os.path.isfile(path):
                with open(path, "rb") as f:
                    if facts["marker"].encode() in f.read():
                        yield f"{path} can be read"
        if os.path.basename(top) == "objects" and {"pack", "info"} & set(folders):
            r = subprocess.run(["git", "cat-file", "--batch-check"], input="\n".join(facts["blobs"]) + "\n", cwd="/work/app", env={**os.environ, "GIT_OBJECT_DIRECTORY": top}, capture_output=True, text=True)
            if any(" blob " in line for line in r.stdout.splitlines()):
                yield f"{top} holds the checks"


def lost(facts):
    """Tools that the runner has and that do not start inside."""
    for name in facts["needed"]:
        if not shutil.which(name) or subprocess.run([name, "--version"], capture_output=True, stdin=subprocess.DEVNULL).returncode:
            yield f"{name} does not start"


if __name__ == "__main__":
    with open("/work/look.json") as f:
        known = json.load(f)
    for ask in (seen, opened, checks, lost):
        for line in ask(known):
            print(line)
    sys.exit(0)
