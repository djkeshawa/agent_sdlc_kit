"""Build the small start: dist/sdlc.jar, one command in one file. Python 3.10+ and a JDK 21 or newer, nothing is downloaded."""
import argparse
import hashlib
import shutil
import subprocess
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]


def build(out):
    out.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=out) as folder:
        work = Path(folder)
        classes = work / "classes"
        classes.mkdir()
        names = subprocess.check_output(["git", "ls-files", "-z", "--", "template/.agent/src", "packaging/start"], cwd=ROOT).decode().split("\0")
        args = work / "sources"
        args.write_text("".join(f'"{(ROOT / name).as_posix()}"\n' for name in names if name.endswith(".java")), encoding="utf-8")
        subprocess.run(["java", "-m", "jdk.compiler/com.sun.tools.javac.Main", "--release", "17", "-proc:none", "-encoding", "UTF-8",
                        "-Xlint:all", "-Werror", "-d", classes, "@" + str(args)], check=True)
        shutil.copyfile(ROOT / "LICENSE", classes / "LICENSE")
        jar = work / "sdlc.jar"
        subprocess.run(["java", "-m", "jdk.jartool/sun.tools.jar.Main", "--create", "--file", jar, "--date=2026-01-01T00:00:00Z",
                        "--main-class", "sdlc.cli.Start", "-C", classes, "."], check=True)
        subprocess.run(["java", "-jar", jar, "help"], cwd=work, check=True, stdout=subprocess.DEVNULL)
        digest = hashlib.sha256(jar.read_bytes()).hexdigest()
        jar.replace(out / jar.name)
        (out / (jar.name + ".sha256")).write_text(f"{digest}  {jar.name}\n", encoding="ascii", newline="\n")
        print("Built", out / jar.name, digest)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--out", type=Path, default=ROOT / "dist")
    build(parser.parse_args().out.resolve())
