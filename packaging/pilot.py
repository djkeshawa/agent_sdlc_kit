"""Build the local trial from source without installing the template or downloading tools."""
import argparse
import hashlib
import subprocess
import tempfile
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
SOURCES = ROOT / "template/.agent/src"
PILOT = ROOT / "packaging/pilot"


def build(output):
    output.mkdir(parents=True, exist_ok=True)
    archive = output / "sdlc-pilot.zip"
    with tempfile.TemporaryDirectory(dir=output) as folder:
        work = Path(folder)
        classes = work / "classes"
        classes.mkdir()
        # Only the pilot and classes reachable through its imports. Never include checkout build output.
        compiler = ["java", "-m", "jdk.compiler/com.sun.tools.javac.Main"]
        version = subprocess.check_output(compiler + ["-version"], text=True).strip().split()[1]
        feature = int(version.split(".")[0])
        if feature < 21:
            raise SystemExit("Build the pilot with JDK 21 or newer.")
        target = [] if feature == 21 else ["--release", "21"]
        subprocess.run(compiler + target + ["-proc:none", "-Xlint:all", "-Werror", "-encoding", "UTF-8", "-classpath", str(classes),
                                           "-sourcepath", str(SOURCES), "-d", str(classes), *sorted(PILOT.glob("*.java"))], check=True)
        # Keep the trial independent of workflow, agent and service code. A new dependency
        # changes the distribution and should be reviewed before anything ships.
        for file in sorted(classes.rglob("*.class")):
            path = file.relative_to(classes)
            if path.parts[:2] not in {("sdlc", name) for name in ("check", "core", "mandate", "util")}:
                raise SystemExit(f"Unexpected pilot dependency: {path}")
        jar = work / "sdlc-pilot.jar"
        subprocess.run(["java", "-m", "jdk.jartool/sun.tools.jar.Main", "--create", "--file", jar, "--date=2026-01-01T00:00:00Z",
                        "--main-class", "sdlc.check.Pilot", "-C", classes, "."], check=True)
        subprocess.run(["java", "-jar", jar, "demo"], cwd=work, check=True, timeout=90)
        with zipfile.ZipFile(work / archive.name, "w") as bundle:
            for file in [jar, ROOT / "LICENSE", PILOT / "START.md", PILOT / "feedback.csv"]:
                bundle.writestr(zipfile.ZipInfo(file.name), file.read_bytes(), compress_type=zipfile.ZIP_DEFLATED)
        (work / archive.name).replace(archive)
    print("Built", archive)
    print("SHA-256", hashlib.sha256(archive.read_bytes()).hexdigest())


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--out", type=Path, default=ROOT / "dist")
    build(parser.parse_args().out.resolve())
