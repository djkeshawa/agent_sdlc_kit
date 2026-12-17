"""Install the real kit in a disposable repository once per language. No live credentials."""
import os
import re
import shutil
import subprocess
import sys
from pathlib import Path


def child_env():
    env = {k: v for k, v in os.environ.items()
           if not re.search(r"(?i)^(GIT_|JIRA_|CONFLUENCE_|JENKINS_|SONAR_|SDLC_|GH_|GITHUB_|CHANGE_TARGET|\w*_PROXY$)", k)}
    env.update(GIT_CONFIG_GLOBAL=os.devnull, GIT_CONFIG_NOSYSTEM="1", GIT_AUTHOR_NAME="Dev",
               GIT_AUTHOR_EMAIL="dev@acme.test", GIT_COMMITTER_NAME="Dev", GIT_COMMITTER_EMAIL="dev@acme.test")
    return env


def settings(lang, text):
    substitutions = [
        ("stack: java-maven", "stack: " + ("node" if lang == "js" else "java-maven")),
        ("https://yourcompany.atlassian.net", "http://127.0.0.1:1"),
        ("https://jenkins.yourcompany.com", "http://127.0.0.1:1"),
        ("https://sonar.yourcompany.com", "http://127.0.0.1:1"),
        ("    testDesign: []\n    lld: []\n    solution: []\n  botAccounts: []",
         "    testDesign: [qe-lead-1]\n    lld: [tech-lead-1]\n    solution: [architect-1]\n  botAccounts: [bot-1]"),
        ("tools: [copilot] ", "tools: [copilot, codex] "),
    ]
    for old, new in substitutions:
        if old not in text:
            raise ValueError(old)
        text = text.replace(old, new)
    return text + "\nbuild:\n  verify: sh test\n"


def install(repository, dest, lang):
    def run(*cmd):
        result = subprocess.run(cmd, cwd=dest, env=child_env(), text=True, capture_output=True, timeout=1600)
        if result.returncode:
            raise RuntimeError(str(cmd) + "\n" + (result.stdout + result.stderr)[-2500:])
        print(cmd, result.stdout[-220:].strip(), flush=True)
        return result.stdout

    dest.mkdir(parents=True)
    run("git", "init", "--template=", "-qb", "develop")
    (dest / ".gitignore").write_text("*.class\n")
    (dest / "README.md").write_text("# Offline change exercise\n")
    run("git", "add", ".")
    run("git", "commit", "-qm", "chore(PAY-1): initial service")
    shutil.copytree(repository / "template", dest, dirs_exist_ok=True,
                    ignore=shutil.ignore_patterns(".build", "local.env", "__pycache__"))
    yml = dest / ".agent/sdlc.yml"
    yml.write_text(settings(lang, yml.read_text()))
    if "SELFTEST PASSED" not in run("java", ".agent/Sdlc.java", "setup"):
        raise ValueError("setup did not pass")
    run("sh", ".agent/bin/sdlc", "config", "check")
    run("sh", ".agent/bin/sdlc", "config", "apply")
    run("git", "switch", "-qc", "chore/PAY-1-kit")
    run("git", "add", "-A")
    run("git", "commit", "-qm", "chore(PAY-1): install the kit")
    run("git", "switch", "-q", "develop")
    run("git", "merge", "--ff-only", "chore/PAY-1-kit")


if __name__ == "__main__":
    install(Path(sys.argv[1]), Path(sys.argv[2]), sys.argv[3])
