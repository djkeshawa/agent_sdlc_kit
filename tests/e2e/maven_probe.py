"""Count Maven discovery calls without a Maven install. Run against the packaged pilot JAR."""
import os
import subprocess
import sys
import tempfile
from collections import Counter
from pathlib import Path


MAVEN = r'''#!/bin/sh
set -eu
if [ "$1" = -v ]; then
    echo "probe $PWD" >> "$CALLS"
    exit 0
fi
echo "test $PWD" >> "$CALLS"
mkdir -p target/surefire-reports
mkdir -p target/probe-src/org/junit/jupiter/api target/probe-src/demo
printf 'package org.junit.jupiter.api; public @interface Test {}\n' > target/probe-src/org/junit/jupiter/api/Test.java
printf 'package demo; public class ProbeTest { @org.junit.jupiter.api.Test public void value() {} }\n' > target/probe-src/demo/ProbeTest.java
javac -d target/test-classes target/probe-src/org/junit/jupiter/api/Test.java target/probe-src/demo/ProbeTest.java
failure=''
if grep -q old Value.java; then
    failure='<failure type="java.lang.AssertionError">expected new</failure>'
fi
echo "<testsuite name=\"demo.ProbeTest\"><testcase classname=\"demo.ProbeTest\" name=\"value\">$failure</testcase></testsuite>" > target/surefire-reports/TEST-demo.ProbeTest.xml
test -z "$failure"
'''


def test(work: Path, jar: Path) -> None:
    repo = work / "project"
    repo.mkdir()
    log = work / "calls"
    shim = work / "mvn"
    shim.write_text(MAVEN)
    shim.chmod(0o755)
    env = {k: v for k, v in os.environ.items()
           if not k.startswith("GIT_") and k not in {"SDLC_BASE_BRANCH", "GITHUB_BASE_REF", "CHANGE_TARGET"}}
    env.update(PATH=str(work) + os.pathsep + env["PATH"], CALLS=str(log),
               GIT_CONFIG_GLOBAL=os.devnull, GIT_CONFIG_NOSYSTEM="1")

    def run(*args: str) -> str:
        return subprocess.check_output(args, cwd=repo, env=env, text=True, timeout=90)

    run("git", "init", "-q", "-b", "main")
    (repo / "pom.xml").write_text("<project/>\n")
    (repo / "Value.java").write_text("class Value {} // old\n")
    run("git", "add", ".")
    run("git", "-c", "user.name=Probe", "-c", "user.email=probe@example.invalid", "commit", "-qm", "base")
    (repo / "Value.java").write_text("class Value {} // new\n")
    test_file = repo / "src/test/java/demo/ProbeTest.java"
    test_file.parent.mkdir(parents=True)
    test_file.write_text("package demo; class ProbeTest { @org.junit.jupiter.api.Test void value() {} }\n")
    run("git", "add", ".")

    for flags in ([], ["--parallel"]):
        log.write_text("")
        out = run("java", "-jar", str(jar), "check", "HEAD", *flags)
        assert "EVIDENCE |" in out, out
        actions = Counter()
        for entry in log.read_text().splitlines():
            action, cwd = entry.split(" ", 1)
            actions[(action, cwd)] += 1
        probes = {cwd: count for (action, cwd), count in actions.items() if action == "probe"}
        launches = {cwd: count for (action, cwd), count in actions.items() if action == "test"}
        assert len(probes) == 2 and all(value == 1 for value in probes.values()), actions
        assert launches == {cwd: 3 for cwd in probes}, actions
    print("PASS Maven discovery once per checkout, all three replay rounds retained")


if __name__ == "__main__":
    if len(sys.argv) != 2:
        raise SystemExit("usage: maven_probe.py PILOT_JAR")
    with tempfile.TemporaryDirectory(prefix="probe ") as directory:
        test(Path(directory), Path(sys.argv[1]).resolve())
