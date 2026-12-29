"""Check doctor in disposable checkouts with the JAR extracted from the pilot ZIP."""
import os
import shutil
import subprocess
import sys
import tempfile
from pathlib import Path


def test(jar, work):
    env = {k: v for k, v in os.environ.items() if not k.upper().startswith("GIT_") and k not in ("SDLC_BASE_BRANCH", "GITHUB_BASE_REF", "CHANGE_TARGET")}
    env.update(GIT_CONFIG_GLOBAL=os.devnull, GIT_CONFIG_NOSYSTEM="1")
    pilot = [shutil.which("java"), "-jar", jar.resolve()]
    repo = work / "doctor checkout"
    repo.mkdir(parents=True)
    tools = work / "tools"
    tools.mkdir()
    count = 0

    def git(*args):
        return subprocess.check_output(["git", "-c", "user.name=test", "-c", "user.email=test@example.invalid", "-c", "maintenance.auto=false", *args],
                                       cwd=repo, env=env, text=True).strip()

    def snapshot():
        return {p: (p.lstat().st_mtime_ns, p.read_bytes() if not p.is_symlink() and p.is_file() else None) for p in repo.rglob("*")}

    def check(code, fragment, *args, cwd=repo, **extra):
        nonlocal count
        before = snapshot()
        p = subprocess.run([*pilot, "doctor", *args], cwd=cwd, env={**env, **extra}, capture_output=True, text=True, timeout=20)
        out = p.stdout + p.stderr
        if p.returncode != code or fragment not in out or "DO_NOT_PRINT" in out or snapshot() != before:
            raise RuntimeError(f"doctor {args} expected {code}, {fragment} and unchanged checkout, got {p.returncode}\n{out}")
        count += 1

    check(3, "doctor [base]", "--parallel")
    check(3, "doctor [base]", "HEAD", "extra")
    check(3, "outside a pull request job", GITHUB_BASE_REF="main")
    check(3, "without Git directory", GIT_INDEX_FILE="index")
    check(3, "Install Git", PATH=str(tools))
    check(3, "Git working tree")
    git("init", "-q", "-b", "main", "--template=")
    check(3, "first commit")
    (repo / "local.js").write_text("original")
    git("add", "local.js")
    git("commit", "-qm", "base")
    git("branch", "target")
    git("commit", "--allow-empty", "-qm", "feature")
    git("branch", "other", git("commit-tree", "HEAD^{tree}", "-m", "unrelated"))
    check(3, "No shared history", "other")
    check(3, "Base not found", "missing")

    # A status/diff, wrapper, tool probe or reading checkout settings would trigger these traps.
    trap = "#!/bin/sh\necho ran > WAS_RUN\nexit 1\n"
    (repo / ".agent").mkdir()
    (repo / ".agent/sdlc.yml").write_text("broken: [DO_NOT_PRINT")
    (repo / ".agent/local.env").write_text("SECRET=DO_NOT_PRINT")
    (repo / ".gitattributes").write_text("*.js filter=trap\n")
    (repo / "local.js").write_text("DO_NOT_PRINT")
    git("config", "filter.trap.clean", "echo ran > WAS_RUN")
    git("config", "core.fsmonitor", "./trap")
    for name in ("trap", "mvnw", "gradlew"):
        (repo / name).write_text(trap)
        (repo / name).chmod(0o755)
    check(2, "No supported build", GIT_TRACE=str(repo / "trace"))
    check(2, "check <base> --standalone from the root. It runs project code.")
    (repo / "pom.xml").touch()
    check(2, "javac", JAVA_HOME=str(tools))
    check(0, "Only uncommitted edits", "main")
    check(0, "Includes committed changes", "target")
    check(0, "Found mvnw")
    git_only = work / "git-only"
    git_only.mkdir()
    (git_only / "git").symlink_to(shutil.which("git"))
    (repo / "mvnw").unlink()
    check(2, "Maven needs mvn", PATH=str(git_only))
    (repo / "pom.xml").unlink()
    (repo / "build.gradle.kts").touch()
    check(0, "Found gradlew")
    (repo / "gradlew").unlink()
    check(2, "Gradle needs gradle", PATH=str(git_only))
    (repo / "build.gradle.kts").unlink()

    module = repo / "web"
    module.mkdir()
    pkg = module / "package.json"
    pkg.symlink_to(repo / ".agent/local.env")
    check(2, "regular package.json", cwd=module)
    pkg.unlink()
    pkg.write_text("DO_NOT_PRINT")
    check(2, "valid JSON", cwd=module)
    pkg.write_text("{}")
    check(2, "No Jest, Vitest, Mocha or node --test found", cwd=module)
    pkg.write_text('{"devDependencies":{"jest":"*"}}')
    check(2, "needs node_modules", cwd=module)
    modules = repo / "node_modules"
    modules.mkdir()
    check(2, "Jest runner missing", cwd=module)
    for entry in ("jest/bin/jest.js", "vitest/vitest.mjs"):
        path = modules / entry
        path.parent.mkdir(parents=True)
        path.write_text("throw Error('DO_NOT_PRINT')")
    for name in ("node", "mvn", "gradle"):
        (tools / name).write_text(trap)
        (tools / name).chmod(0o755)
    path = str(tools) + os.pathsep + env["PATH"]
    check(2, "Node.js", cwd=module, PATH=str(git_only))
    check(0, "Jest | Local runner found", cwd=module, PATH=path)
    pkg.write_text('{"devDependencies":{"jest":"*","vitest":"*"}}')
    check(2, "Both Jest and Vitest", cwd=module)
    pkg.write_text('{"devDependencies":{"jest":"*","vitest":"*"},"scripts":{"test":"vitest run"}}')
    check(0, "Vitest | Local runner found", cwd=module, PATH=path)

    # Runner ownership starts at its declaring package, even for a nested workspace.
    (repo / "package.json").write_text('{"devDependencies":{"vitest":"*"}}')
    pkg.write_text('{"name":"ui"}')
    check(0, "Vitest | Local runner found", cwd=module, PATH=path)
    local = module / "node_modules/vitest/vitest.mjs"
    local.parent.mkdir(parents=True)
    (modules / "vitest/vitest.mjs").rename(local)
    check(2, "Vitest runner missing", cwd=module, PATH=path)
    local.rename(modules / "vitest/vitest.mjs")
    pkg.write_text('{"devDependencies":{"jest":"*"}}')
    check(0, "Jest | Local runner found", cwd=module, PATH=path)
    (modules / "jest/bin/jest.js").unlink()
    check(2, "Jest runner missing", cwd=module, PATH=path)
    pkg.write_text('{"devDependencies":{"jest":"*","vitest":"*"}}')
    check(2, "Both Jest and Vitest", cwd=module, PATH=path)
    pkg.write_text("DO_NOT_PRINT")
    check(2, "valid JSON", cwd=module, PATH=path)
    pkg.unlink()
    pkg.symlink_to(repo / ".agent/local.env")
    check(2, "regular package.json", cwd=module, PATH=path)
    print(f"{count}/{count} pilot doctor checks passed")


if __name__ == "__main__":
    with tempfile.TemporaryDirectory(prefix="pilot doctor ") as folder:
        test(Path(sys.argv[1]).resolve(), Path(folder))
