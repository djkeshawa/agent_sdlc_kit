"""Exercise the distributed installer and installed source launcher in disposable Git checkouts."""
import hashlib
import os
import shutil
import subprocess
import sys
import tempfile
import zipfile
from pathlib import Path


def exercise(jar, work):
    env = {k: v for k, v in os.environ.items() if not k.upper().startswith("GIT_") and k not in ("SDLC_BASE_BRANCH", "GITHUB_BASE_REF", "CHANGE_TARGET")}
    env.update(GIT_CONFIG_NOSYSTEM="1", GIT_CONFIG_GLOBAL=os.devnull)
    cli = ["java", "-jar", jar]

    def run(repo, command, *expected, answers=(), code=0):
        p = subprocess.run(command, input="".join(item + "\n" for item in answers), cwd=repo, text=True, env=env, capture_output=True, timeout=180)
        out = p.stdout + p.stderr
        if p.returncode != code or any(item not in out for item in expected):
            raise RuntimeError(f"{repo.name}: expected {code} and {expected}, got {p.returncode}\n{out[-2500:]}")
        return out

    def repo(name, marker):
        root = work / name
        root.mkdir()
        run(root, ["git", "init", "-q", "-b", "chore/PAY-1-kit", "--template="])
        (root / marker).write_text("{}\n")
        (root / ".gitignore").write_text("node_modules/")
        run(root, ["git", "add", "."])
        run(root, ["git", "-c", "user.name=example", "-c", "user.email=test@example.invalid", "commit", "-qm", "base"])
        return root

    def files(root):
        return {p.relative_to(root): (p.read_bytes(), p.stat().st_mode) for p in root.rglob("*") if p.is_file() and not p.is_symlink()}

    def same(root, before):
        if files(root) != before:
            raise RuntimeError("Unexpected checkout change in " + str(root))

    def interview(stack="", deploy="cloud", ci=False):
        return ["2", stack, "Payments: one # team", "North", "main", "", "@example/devs", "copilot, claude, codex",
                deploy, "https://issues.example.invalid", "PAY, OPS", "", "", "", "",
                "" if deploy == "cloud" else "https://wiki.example.invalid", "QE, DEV", "QE", "901", "DEV", "902",
                "q1", "d1", "bot"] + (["https://build.example.invalid", "https://quality.example.invalid", "org:example"] if ci else ["", ""])

    team = jar.with_name("sdlc-team.zip")
    for file in (jar, team):
        digest = hashlib.sha256(file.read_bytes()).hexdigest()
        if file.with_name(file.name + ".sha256").read_text() != f"{digest}  {file.name}\n":
            raise RuntimeError("Invalid checksum")
    with zipfile.ZipFile(team) as bundle:
        if bundle.read("sdlc-team/sdlc-init.jar") != jar.read_bytes():
            raise RuntimeError("Unexpected JAR in the handoff")
        bundle.extractall(work)
        launcher = work / "sdlc-team/sdlc"
        if os.name != "nt":
            launcher.chmod(bundle.getinfo("sdlc-team/sdlc").external_attr >> 16 & 0o777)
            run(work, [launcher, "init", "--help"], "--plan")
    with zipfile.ZipFile(jar) as archive:
        if "template/.agent/local.env" in archive.namelist() or any("/.build/" in s for s in archive.namelist()):
            raise RuntimeError("Local files bundled")
    run(work, cli + ["--help"], "--plan")
    run(work, cli, "root of a Git checkout", code=3)
    node = repo("Node project", "package.json")
    (node / "tsconfig.json").write_text("{}\n")
    before = files(node)
    run(node, cli, "Cancelled", answers=["2", ":quit"], code=2)
    run(node, cli, "Cancelled", answers=interview() + ["cancel"], code=2)
    run(node, cli + ["--plan"], "TypeScript", "Preview only", ".codex/hooks.json", "Test design", answers=interview())
    same(node, before)
    print("PASS cancellation, preview, no credentials or build cache packaged", flush=True)

    gradle = repo("Gradle", "build.gradle.kts")
    run(gradle, cli + ["--plan"], "java-gradle", "datacenter", 'projectKey: "org:example"', answers=interview(deploy="datacenter", ci=True))
    (gradle / "package.json").write_text("{}\n")
    run(gradle, cli + ["--plan"], "Invalid value", "stack: node", answers=["2", "bogus"] + interview("node")[1:])
    cargo = repo("Cargo", "Cargo.toml")
    run(cargo, cli + ["--plan"], "Detected builds [rust]", "stack: rust", answers=interview())
    maven = repo("Maven", "pom.xml")
    run(maven, cli + ["--plan"], "stack: java-maven", answers=interview())
    run(maven, ["git", "switch", "-q", "-c", "main"])
    run(maven, cli, "installation branch", answers=["2"], code=3)
    run(maven, cli + ["--plan"], "Preview only", answers=interview())
    run(maven, ["git", "switch", "-q", "chore/PAY-1-kit"])
    (maven / "AGENTS.md").write_text("User rules\n")
    before = files(maven)
    run(maven, cli, "CONFLICT  AGENTS.md", answers=interview() + ["APPLY"], code=3)
    same(maven, before)
    run(maven, ["git", "config", "core.hooksPath", ".custom"])
    before = files(maven)
    run(maven, cli, "Custom core.hooksPath", answers=["2"], code=3)
    same(maven, before)
    print("PASS Maven, Gradle, Cargo, mixed builds, private CI, conflicts and custom hooks", flush=True)

    if os.name != "nt":
        other = work / "outside"
        other.mkdir()
        (gradle / ".vscode").symlink_to(other, target_is_directory=True)
        run(gradle, cli, "is a link", code=3, answers=interview("node") + ["APPLY"])
        if list(other.iterdir()):
            raise RuntimeError("Wrote through a link")
    (maven / "ShippingTest.java").write_text("class ShippingTest { @Disabled @Test void disabled() {} }\n")
    run(maven, cli, "test switched off", answers=["1", "HEAD", "no"], code=1)
    if (maven / ".agent").exists():
        raise RuntimeError("Local scan installed the kit")
    print("PASS local scan and path conflict protection", flush=True)

    run(node, cli, "Configuration OK", "SELFTEST PASSED", "Service access remains unchecked", "/analyse", answers=interview() + ["files", "APPLY", "no"])
    cfg = (node / ".agent/sdlc.yml").read_text()
    if 'name: "Payments: one # team"' not in cfg or "yourcompany" in cfg or 'projectKeys: ["PAY","OPS"]' not in cfg:
        raise RuntimeError("Wrong configuration")
    if not (node / ".codex/hooks.json").exists() or not (node / ".claude/settings.json").exists() or not (node / ".github/hooks/guardrails.json").exists():
        raise RuntimeError("Missing agent hooks")
    run(node, ["git", "check-ignore", ".agent/local.env"], ".agent/local.env")
    run(node, ["git", "config", "--get", "core.hooksPath"], ".githooks")
    if not (node / ".gitignore").read_text().startswith("node_modules/\n") or "@example/devs" not in (node / ".github/CODEOWNERS").read_text():
        raise RuntimeError("Missing ignore entries or reviewers")
    if os.name != "nt" and (node / ".agent/local.env").stat().st_mode & 0o077:
        raise RuntimeError("Credentials not private")
    run(node, ["java", ".agent/Sdlc.java", "config", "check"], "Configuration OK", "Stack: node", "test design required, LLD required")
    print("PASS first installation with three agents and installed CLI validation", flush=True)

    clone = work / "teammate"
    shutil.copytree(node, clone, ignore=shutil.ignore_patterns(".git", ".sdlc", ".build", "local.env"))
    run(clone, ["git", "init", "--template=", "-q", "-b", "main"])
    run(clone, cli, "join", "SELFTEST PASSED", answers=["2", "APPLY"])
    local = clone / ".agent/local.env"
    local.write_text("JIRA_TOKEN=example-fixture-value\n")
    before = files(clone)
    output = run(clone, cli + ["--plan"], "by location {}", answers=["2"])
    same(clone, before)
    if "example-fixture-value" in output:
        raise RuntimeError("Credential echoed")
    run(clone, ["git", "add", "-f", ".agent/local.env"])
    run(clone, cli, "must be untracked", answers=["2"], code=3)
    print("PASS developer join on main, repeat preview and credential preservation", flush=True)

    pending = node / ".sdlc/init.pending"
    pending.write_text("@example/devs\n" + cfg)
    missing = node / ".codex/hooks.json"
    missing.unlink()
    run(node, cli, "resume", "SELFTEST PASSED", answers=["2", "APPLY"])
    if pending.exists() or not missing.is_file():
        raise RuntimeError("Incomplete recovery")
    print("PASS resumed partial installation", flush=True)


if __name__ == "__main__":
    with tempfile.TemporaryDirectory(prefix="guided install ") as folder:
        exercise(Path(sys.argv[1]).resolve(), Path(folder))
