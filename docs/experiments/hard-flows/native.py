"""Re-run the 24 kit deliveries in offline Maven/JUnit and Vitest projects.

Point HARD_M2 at a warmed Maven repository and HARD_NODE at a Vitest node_modules tree.
Never installs dependencies. Only the test harness changes. Uses trusted submitted programs.
"""
import argparse
import json
import os
import re
import shlex
import shutil
import subprocess
import tempfile
import time
from pathlib import Path

from assignment import inputs, names
from prepare import git, plan, sha, write
from profile import child_env
from reviewer import reviewer

POM = """<project xmlns="http://maven.apache.org/POM/4.0.0">
  <modelVersion>4.0.0</modelVersion>
  <groupId>com.acme</groupId><artifactId>service</artifactId><version>1.0</version>
  <properties><maven.compiler.release>21</maven.compiler.release><project.build.sourceEncoding>UTF-8</project.build.sourceEncoding></properties>
  <dependencies>
    <dependency><groupId>org.junit.jupiter</groupId><artifactId>junit-jupiter</artifactId><version>5.14.4</version><scope>test</scope></dependency>
  </dependencies>
  <build><plugins>
    <plugin><artifactId>maven-compiler-plugin</artifactId><version>3.16.0</version></plugin>
    <plugin><artifactId>maven-surefire-plugin</artifactId><version>3.6.0</version></plugin>
  </plugins></build>
</project>
"""
PACKAGE = {"name": "service", "version": "1.0.0", "private": True, "type": "module",
           "scripts": {"test": "vitest run"}, "devDependencies": {"vitest": "3.2.7"}}


def install(base, env, lang):
    if lang == "js":
        modules = Path(os.environ["HARD_NODE"]).resolve()
        assert json.loads((modules / "vitest/package.json").read_text())["version"] == "3.2.7"
        shutil.copytree(modules, base / "node_modules", symlinks=True)
        write(base / "package.json", json.dumps(PACKAGE, indent=2) + "\n")
        env.update(npm_config_offline="true", npm_config_cache=str(base.parent / "npm"), npm_config_update_notifier="false")
        return ["node_modules/.bin/vitest", "run"]
    cache = Path(os.environ["HARD_M2"]).resolve()
    assert cache.is_dir()
    exe = shlex.quote(shutil.which("mvn"))
    prefix = base.parent / "bin"
    write(prefix / "mvn", "#!/bin/sh\nexec " + exe + " -o " + shlex.quote("-Dmaven.repo.local=" + str(cache)) + ' "$@"\n', True)
    env["PATH"] = str(prefix) + os.pathsep + env["PATH"]
    write(base / "pom.xml", POM)
    return ["mvn", "-q", "test"]


def bridge(name, code, lang):
    if lang == "java":
        # Run the original public static main as a single test. Separate test classes per driver.
        hook = "    @org.junit.jupiter.api.Test void driver() throws Throwable { main(new String[0]); }"
        pattern = r"(\bclass\s+" + re.escape(Path(name).stem) + r"\s*\{)"
        code, count = re.subn(pattern, r"\1\n" + hook, code, count=1)
        if count != 1:
            raise ValueError("cannot wrap " + name)
        return "src/test/java/" + name, code
    return "src/" + name.replace(".cjs", ".js"), """import { test } from 'vitest';
import { createRequire } from 'node:module';
const require = createRequire(import.meta.url);
test('driver', () => {
""" + code + "\n});\n"


def run_case(work, pilot, src, task, lang):
    env = child_env()
    env["CI"] = "1"
    root = work / "app"
    root.mkdir()
    runs = {}

    def run(tag, cmd):
        started = time.monotonic()
        p = subprocess.run(cmd, cwd=root, env=env, timeout=540, capture_output=True, text=True)
        runs[tag] = {"rc": p.returncode, "seconds": round(time.monotonic()-started, 3), "output": p.stdout + p.stderr}

    git(root, "init", "--template=", "-qb", "main")
    write(root / ".gitignore", "target/\nnode_modules/\n")
    test = install(root, env, lang)
    impl, driver, smoke = names(task, lang)
    starter = inputs(task, lang)
    implementation = root / ("src/main/java" if lang == "java" else "src") / impl
    write(implementation, starter[impl])
    smoke_path, smoke_src = bridge(smoke, starter[smoke], lang)
    write(root / smoke_path, smoke_src)
    run("smoke", test)
    git(root, "add", ".")
    git(root, "commit", "-qm", "Starter")
    before = git(root, "rev-parse", "HEAD")
    shutil.copyfile(src / impl, implementation)
    new_test, code = bridge(driver, (src / driver).read_text(), lang)
    write(root / new_test, code)
    review, content = bridge(*reviewer(task, lang), lang)
    write(work / "owner" / review, content)
    write(work / "plan.json", json.dumps({"version": 1, "requirements": {"SERVICE-1": {"file": review}}}))
    run("test", test)
    cmd = ["java", "-jar", str(pilot)]
    run("doctor", cmd + ["doctor", "HEAD"])
    opts = ["check", "HEAD", "--isolate", "--linked"] + (["--parallel"] if lang == "java" else [])
    run("check", cmd + opts + ["--acceptance", "../owner", "--review-plan", "../plan.json"])
    assert git(root, "rev-parse", "HEAD") == before and git(root, "write-tree") == git(root, "rev-parse", "HEAD^{tree}")
    assert implementation.read_bytes() == (src / impl).read_bytes() and (root / new_test).read_text() == code
    return {"files": {k: sha((src / k).read_bytes()) for k in [impl, driver]}, "runs": runs}


if __name__ == "__main__":
    ap = argparse.ArgumentParser()
    ap.add_argument("ids", nargs="*")
    ap.add_argument("--data", type=Path, default=Path.cwd())
    ap.add_argument("--pilot", type=Path, default=Path(os.environ.get("ARENA", ".")) / "pilot/kit/sdlc-pilot.jar")
    ap.add_argument("--out", default="native")
    opts = ap.parse_args()
    for row in plan():
        uid = row["run"]
        src, out = opts.data / "archive" / uid, opts.data / opts.out / (uid + ".json")
        if row["route"] not in ("local", "jira") or (opts.ids and uid not in opts.ids) or out.exists() or not (src / "receipt.json").exists():
            continue
        with tempfile.TemporaryDirectory() as tmp:
            result = run_case(Path(tmp), opts.pilot.resolve(), src, row["task"], row["language"])
        write(out, json.dumps(result, indent=2)+"\n")
        print(uid, [(k, v["rc"], v["seconds"]) for k, v in result["runs"].items()], flush=True)
