"""Install the real kit in a disposable repository once per language. No live credentials."""
import argparse
import os
import shutil
import subprocess
from pathlib import Path


def child_env():
    excluded = ("GIT_", "JIRA_", "CONFLUENCE_", "JENKINS_", "SONAR_", "SDLC_", "GH_", "GITHUB_", "CHANGE_TARGET")
    env = {k: v for k, v in os.environ.items()
           if not k.upper().startswith(excluded) and not k.upper().endswith("_PROXY")}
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


def destination(lang):
    folder = Path.cwd() / "arena"
    for parent in (folder, folder / "fixtures"):
        if parent.is_symlink():
            raise ValueError("Use a scratch directory without linked fixture paths")
        parent.mkdir(exist_ok=True)
    dest = {"java": folder / "fixtures/java", "js": folder / "fixtures/js"}[lang]
    dest.mkdir()
    return dest


def install(lang):
    study = Path(__file__).resolve().parent
    repository = study.parent.parent.parent
    template = repository / "template"
    if study != repository / "docs/experiments/hard-flows" or not (template / ".agent/sdlc.yml").is_file():
        raise ValueError("Run profile.py from the study in a trusted kit checkout")
    if template.is_symlink() or any(p.is_symlink() for p in template.rglob("*")):
        raise ValueError("Use a kit template without symbolic links")
    dest = destination(lang)

    def run(*cmd):
        result = subprocess.run(cmd, cwd=dest, env=child_env(), text=True, capture_output=True, timeout=1600)
        if result.returncode:
            raise RuntimeError(str(cmd) + "\n" + (result.stdout + result.stderr)[-2500:])
        print(cmd, result.stdout[-220:].strip(), flush=True)
        return result.stdout

    run("git", "init", "--template=", "-qb", "develop")
    (dest / ".gitignore").write_text("*.class\n")
    (dest / "README.md").write_text("# Offline change exercise\n")
    run("git", "add", ".")
    run("git", "commit", "-qm", "chore(PAY-1): initial service")
    shutil.copytree(template, dest, dirs_exist_ok=True,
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
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("language", choices=("java", "js"))
    install(parser.parse_args().language)
