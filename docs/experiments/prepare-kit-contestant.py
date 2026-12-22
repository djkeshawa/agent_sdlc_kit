#!/usr/bin/env python3
"""Install the kit into one contestant repository of experiment E-F, ready to use.

A person runs this, never an agent: it copies the bot's tokens, and after the install the kit's
own hooks stop an agent from editing .agent/sdlc.yml or reading .agent/local.env.

    python3 -I docs/experiments/prepare-kit-contestant.py APP_DIR LIVE_CONF [--stack node|java-maven]

LIVE_CONF is the file of the live layer (tests/e2e/README.md, "The live run"): SDLC_LIVE_SITE,
SDLC_LIVE_PROJECT, SDLC_LIVE_SPACE, SDLC_LIVE_PARENT and SDLC_LIVE_ENV (the bot's local.env).
The site is read from there, so no site name is written in this repository.

It ends with `doctor`. The one failure it accepts is the project profile, which the agent writes
with /analyse. Tokens are never printed.
"""
import argparse
import base64
import json
import os
import shutil
import subprocess
import sys
import urllib.error
import urllib.request

KIT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
HOME = os.path.realpath(os.path.expanduser("~"))


def in_home(path):
    """The real path, links followed. This script copies tokens, so it works only inside the home folder of the person who runs it."""
    real = os.path.realpath(path)
    if real.startswith(HOME + os.sep):
        return real
    raise SystemExit(f"{path} is outside your home folder ({HOME}). Use a project and a configuration file inside it.")


def read_env(path):
    values = {}
    with open(path, encoding="utf-8") as lines:
        for line in lines:
            line = line.strip()
            if "=" in line and not line.startswith("#"):
                key, value = line.split("=", 1)
                values[key.strip()] = value.strip().strip('"').strip("'")
    return values


def jira_get(site, env, path):
    token = base64.b64encode((env["JIRA_USER"] + ":" + env["JIRA_TOKEN"]).encode()).decode()
    request = urllib.request.Request(site + path, headers={"Authorization": "Basic " + token, "Accept": "application/json"})
    try:
        with urllib.request.urlopen(request, timeout=30) as answer:
            return json.load(answer)
    except urllib.error.HTTPError as error:
        sys.exit(f"Jira answered {error.code} for {path}. Check the bot's token and the project key.")


def run(app, *command, quiet=False):
    done = subprocess.run(command, cwd=app, text=True, capture_output=True)
    text = done.stdout + done.stderr
    if not quiet:
        print(text.rstrip())
    return done.returncode, text


def replace_once(text, old, new):
    if text.count(old) != 1:
        sys.exit(f"sdlc.yml no longer holds exactly one {old!r}: the template changed, update this script.")
    return text.replace(old, new)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("app")
    parser.add_argument("conf")
    parser.add_argument("--stack", default="node", choices=["node", "java-maven"])
    args = parser.parse_args()
    app = in_home(args.app)
    conf = read_env(in_home(args.conf))
    site, project = conf["SDLC_LIVE_SITE"].rstrip("/"), conf["SDLC_LIVE_PROJECT"]
    space, parent = conf["SDLC_LIVE_SPACE"], conf["SDLC_LIVE_PARENT"]
    env = read_env(conf["SDLC_LIVE_ENV"])

    code, status = run(app, "git", "status", "--porcelain", quiet=True)
    if code != 0 or status.strip():
        sys.exit(f"{app} must be a git repository with nothing uncommitted.")
    code, _ = run(app, "git", "remote", "get-url", "origin", quiet=True)
    if code != 0:
        sys.exit(f"{app} has no remote named origin. The kit branches from origin/<base> and opens pull requests with gh:\n"
                 "  gh repo create <name> --private --source . --push")
    if os.path.exists(os.path.join(app, ".agent")):
        sys.exit(f"{app} already holds a kit (.agent). Start from a fresh copy of the starter.")

    bot = jira_get(site, env, "/rest/api/3/myself")["accountId"]
    types = jira_get(site, env, f"/rest/api/3/project/{project}")["issueTypes"]
    subtasks = [t["name"] for t in types if t.get("subtask")]
    if not subtasks:
        sys.exit(f"Project {project} has no sub-task issue type.")

    shutil.copytree(os.path.join(KIT, "template"), app, dirs_exist_ok=True)
    code, _ = run(app, "java", ".agent/Sdlc.java", "setup")
    if code != 0:
        sys.exit("setup failed.")

    path = os.path.join(app, ".agent", "sdlc.yml")
    with open(path, encoding="utf-8") as source:
        yml = source.read()
    for old, new in [
        ("stack: java-maven", f"stack: {args.stack}"),
        ("name: payments-service", "name: eval-contestant"),
        ("url: https://yourcompany.atlassian.net\n", f"url: {site}\n"),
        ("projectKeys: [PAY]", f"projectKeys: [{project}]"),
        ("task: Sub-task", f"task: {subtasks[0]}"),
        ("url: https://yourcompany.atlassian.net/wiki", f"url: {site}/wiki"),
        ("searchSpaces: [PROD, ARCH, QE, PAYDEV, ORDERSDEV]", f"searchSpaces: [{space}]"),
        ('space: QE\n      parentId: ""', f'space: {space}\n      parentId: "{parent}"'),
        ('space: PAYDEV\n      parentId: ""', f'space: {space}\n      parentId: "{parent}"'),
        ("url: https://jenkins.yourcompany.com", 'url: ""'),
        ("url: https://sonar.yourcompany.com", 'url: ""'),
        ("projectKey: com.yourcompany:payments-service", 'projectKey: ""'),
        ("botAccounts: []", f'botAccounts: ["{bot}"]'),
        ("tools: [copilot]", "tools: [claude]"),
    ]:
        yml = replace_once(yml, old, new)
    with open(path, "w", encoding="utf-8") as target:
        target.write(yml)

    secrets = os.path.join(app, ".agent", "local.env")
    shutil.copyfile(conf["SDLC_LIVE_ENV"], secrets)
    os.chmod(secrets, 0o600)

    code, _ = run(app, "java", ".agent/Sdlc.java", "config", "apply")
    if code != 0:
        sys.exit("config apply failed.")

    # The kit refuses commits and pushes on the base branch: in a team it arrives through a pull
    # request that a person merges. This commit and push stand for that merged pull request, so the
    # hooks are left out.
    run(app, "git", "add", "-A", quiet=True)
    code, text = run(app, "git", "-c", "core.hooksPath=/dev/null", "commit", "-q", "-m", f"chore({project}-0): add agent kit", quiet=True)
    if code != 0:
        sys.exit("The commit of the kit failed:\n" + text)
    code, text = run(app, "git", "-c", "core.hooksPath=/dev/null", "push", "-q", "origin", "HEAD", quiet=True)
    if code != 0:
        sys.exit("The push of the kit to origin failed:\n" + text)

    _, report = run(app, "java", ".agent/Sdlc.java", "doctor")
    failed = [line for line in report.splitlines() if line.startswith("FAIL")]
    other = [line for line in failed if "project profile" not in line]
    if other:
        sys.exit("\nNot ready: doctor reports more than the missing project profile.")
    print(f"\nReady: the kit is installed in {app} (stack {args.stack}, sub-task type '{subtasks[0]}').")
    print("Left for the agent: /analyse, which writes the project profile.")


if __name__ == "__main__":
    main()
