"""Prepare matched, isolated workspaces with already installed tools. No network downloads."""
import argparse
import hashlib
import itertools
import json
import os
import random
import shlex
import shutil
import subprocess
from pathlib import Path

from assignment import JAVA_TEST, NODE_TEST, TEST, inputs
from profile import child_env

ROUTES = {
    "local": "Use the SDLC Kit pilot. Read .kit/START.md. Run pilot doctor HEAD, pilot scan HEAD, and pilot check HEAD --standalone --isolate --linked --parallel after the change. The checkout is trusted. Record the actual results.",
    "jira": """Use the installed SDLC Kit for Jira story PAY-100, started task PAY-101. This is an offline exercise. The simulator has already published the design and scenarios, collected fixture approvals and started this task. Read AGENTS.md, the project profile, lessons and .github/agents/implementer.agent.md. Use sh .agent/bin/sdlc status, the local .sdlc/PAY-100/sources and TASK.md. Work test-first in scope. Link TS-01 in docs/test-links/PAY-100.md, then use sh .agent/bin/sdlc trace PAY-100 and sh .agent/bin/sdlc verify. Stop before committing. Review, QA, PR and all online steps belong to the external fixture. No network calls or approvals.""",
    "speckit": "Use Spec Kit. Read and follow the installed .agents/skills/speckit-*/SKILL.md workflows for specify, plan, tasks and implement, with applicable supporting steps. Use the local scripts.",
    "openspec": "Use OpenSpec. Read and follow .agents/skills/openspec-propose/SKILL.md and openspec-apply-change/SKILL.md in that skills directory, including the local openspec CLI commands.",
    "bmad": "Use BMAD bmad-build-auto. Read and follow .agents/skills/bmad-build-auto/SKILL.md with the local renderer. Use its automatic workflow.",
    "rosetta": "Use Grid Dynamics Rosetta in Fully Autonomous mode. Read the installed .agents/skills/rosetta/SKILL.md and use coding-light-flow/SKILL.md in that skills directory with applicable supporting skills.",
    "plain": "Use your ordinary coding and review process without adding an external workflow.",
}
TASKS = ("leases", "dispatch", "frames")
LANGS = ("java", "js")


def plan():
    # Interleave the task-language pairs, so no batch has multiple copies of the same ticket.
    rng = random.Random(70187)
    pairs = list(itertools.product(TASKS, LANGS))
    rng.shuffle(pairs)
    columns = {pair: rng.sample(list(ROUTES), len(ROUTES)) for pair in pairs}
    order = [(task, lang, columns[task, lang][i]) for i in range(len(ROUTES)) for task, lang in pairs]
    return [dict(run=f"d{i:02d}", block=1 if i <= len(order) else 2, task=t, language=lang, route=r)
            for i, (t, lang, r) in enumerate(order + order[::-1], 1)]


def sha(data):
    return hashlib.sha256(data).hexdigest()


def write(path, text, script=False):
    path.parent.mkdir(exist_ok=True, parents=True)
    path.write_text(text)
    if script:
        path.chmod(0o755)


def git(dest, *args):
    return subprocess.check_output(["git", *args], cwd=dest, env=child_env(), text=True, stderr=subprocess.STDOUT).strip()


def checkout(dest, route, task, lang, arena, hill=None):
    if route == "jira":
        shutil.copytree(arena / "fixtures" / lang, dest)
        git(dest, "switch", "-qc", "chore/PAY-1-profile")
    else:
        dest.mkdir(parents=True)
        git(dest, "init", "--template=", "-qb", "main")
    for key, value in (("user.name", "Dev"), ("user.email", "dev@acme.test"), ("commit.gpgsign", "false")):
        git(dest, "config", key, value)
    if route == "local":
        shutil.copytree(arena / "pilot/kit", dest / ".kit")
        write(dest / ".localbin/pilot", """#!/bin/sh
set -eu
printf '%s\\n' "$*" >> .git/pilot-commands
exec java -jar .kit/sdlc-pilot.jar "$@"
""", True)
    elif route not in ("plain", "jira"):
        shutil.copytree(hill / "fw" / route, dest, dirs_exist_ok=True, ignore=shutil.ignore_patterns(".git", "__pycache__"))
    if route == "bmad":
        cfg = dest / "_bmad/config.toml"
        cfg.write_text(cfg.read_text().replace('project_name = "bmad"', 'project_name = "service"'))
        shutil.copytree(hill / "localwheels", dest / ".git/wheels")
    if route == "openspec":
        (dest / ".git/profile/config").mkdir(parents=True)
        cli = Path(os.environ["OPEN_BIN"])
        if not cli.is_file():
            raise ValueError("OpenSpec missing")
        write(dest / ".localbin/openspec", """#!/bin/sh
set -eu
printf '%s\\n' "$*" >> .git/openspec-commands
export HOME="$PWD/.git/profile" XDG_CONFIG_HOME="$PWD/.git/profile/config"
exec """ + shlex.quote(str(cli)) + ' "$@"\n', True)
    for name, value in inputs(task, lang).items():
        write(dest / name, value)
    write(dest / "WORKFLOW.md", ROUTES[route] + "\n")
    write(dest / "env.sh", f"""export JAVA_HOME={shlex.quote(os.environ["JAVA_HOME"])}
export PATH="$PWD/.localbin:$JAVA_HOME/bin:{Path(shutil.which("node")).parent}:$PATH"
export DO_NOT_TRACK=1 OPENSPEC_TELEMETRY=0 SPECIFY_DISABLE_TELEMETRY=1 DISABLE_TELEMETRY=1
export UV_CACHE_DIR="$PWD/.git/uv-cache" UV_OFFLINE=1 UV_FIND_LINKS="$PWD/.git/wheels" UV_PYTHON=3.13
export GIT_CONFIG_GLOBAL=/dev/null GIT_CONFIG_NOSYSTEM=1 PYTHONDONTWRITEBYTECODE=1
""")
    write(dest / "test", TEST + (JAVA_TEST if lang == "java" else NODE_TEST), True)
    write(dest / "finish", '#!/bin/sh\nset -eu\ncd "$(dirname "$0")"\ndate +%s > .git/finish-utc\n', True)
    if route != "jira":
        git(dest, "add", "-f", ".")
        git(dest, "commit", "-qm", "Service before the ticket")
        record_base(dest)


def record_base(dest):
    write(dest / ".git/start-base", git(dest, "rev-parse", "HEAD") + "\n")
    if git(dest, "status", "--porcelain"):
        raise ValueError("dirty starter in " + str(dest))


def prepare(base, arena, hill, rows):
    for row in rows:
        name, task, route, lang = (row[k] for k in ("run", "task", "route", "language"))
        dest = arena / "agent" / name
        if route == "jira":
            shutil.copytree(arena / "staged" / (task+"-"+lang), dest)
            record_base(dest)
        else:
            checkout(dest, route, task, lang, arena, hill)
        expected = inputs(task, lang)
        expected["test"] = TEST + (JAVA_TEST if lang == "java" else NODE_TEST)
        assert all((dest / k).read_text() == v for k, v in expected.items())
        assert not (dest / ".git/start-utc").exists()
        record = {**row, "inputs": {k: sha(v.encode()) for k, v in expected.items()},
                  "workflow": sha((dest / "WORKFLOW.md").read_bytes()), "base": git(dest, "rev-parse", "HEAD")}
        write(base / "public" / (name+".json"), json.dumps(record, indent=2) + "\n")
        print(name, route, task, lang, flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--create", action="store_true")
    parser.add_argument("--ids", nargs="+")
    opts = parser.parse_args()
    if opts.create:
        prepare(Path.cwd(), Path(os.environ["ARENA"]), Path(os.environ["HILL"]), [r for r in plan() if not opts.ids or r["run"] in opts.ids])
    else:
        print(json.dumps(plan(), indent=2))
