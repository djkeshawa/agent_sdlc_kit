"""Build a self-contained guided installer from the kit's tracked template."""
import argparse
import hashlib
import shutil
import subprocess
import tempfile
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]


def build(out):
    out.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=out) as folder:
        work = Path(folder)
        classes = work / "classes"
        classes.mkdir()
        template = classes / "template"
        # Never package an installed checkout's credentials, compiled classes or untracked files.
        names = subprocess.check_output(["git", "ls-files", "-z", "--", "template"], cwd=ROOT).decode().split("\0")
        for name in filter(None, names):
            source = ROOT / name
            local = name.startswith(("template/.agent/local.env", "template/.agent/.build/", "template/.sdlc/")) and name != "template/.agent/local.env.example"
            if source.resolve() != source or not source.is_file() or local:
                raise SystemExit(f"Unexpected template entry {name}")
            target = classes / name
            target.parent.mkdir(parents=True, exist_ok=True)
            if name.startswith("template/.githooks/") or name == "template/.agent/bin/sdlc":
                target.write_bytes(source.read_bytes().replace(b"\r\n", b"\n"))
            else:
                shutil.copyfile(source, target)
        if not (template / ".agent/Sdlc.java").is_file():
            raise SystemExit("Build in the kit Git checkout with its tracked template.")
        sources = sorted((template / ".agent/src").rglob("*.java")) + sorted((ROOT / "packaging/init").glob("*.java"))
        args = work / "sources"
        args.write_text("".join(f'"{p.as_posix()}"\n' for p in sources), encoding="utf-8")
        subprocess.run(["java", "-m", "jdk.compiler/com.sun.tools.javac.Main", "--release", "17", "-proc:none", "-encoding", "UTF-8",
                        "-Xlint:all", "-Werror", "-classpath", classes, "-d", classes, "@" + str(args)], check=True)
        shutil.copyfile(ROOT / "LICENSE", classes / "LICENSE")
        jar = work / "sdlc-init.jar"
        subprocess.run(["java", "-m", "jdk.jartool/sun.tools.jar.Main", "--create", "--main-class", "sdlc.cli.GuidedInit",
                        "--file", jar, "-C", classes, "."], check=True)
        subprocess.run(["java", "-jar", jar, "--help"], cwd=work, check=True)
        archive = work / "sdlc-team.zip"
        with zipfile.ZipFile(archive, "w", compression=zipfile.ZIP_DEFLATED) as bundle:
            for file in [jar, ROOT / "LICENSE", *(ROOT / "packaging/init" / name for name in ("sdlc", "sdlc.cmd", "START.md"))]:
                bundle.write(file, "sdlc-team/" + file.name)
            guides = subprocess.check_output(["git", "ls-files", "-z", "--", "docs/[0-9][0-9]-*.md"], cwd=ROOT).decode().split("\0")
            for name in [*filter(None, guides), "packaging/README.md", "packaging/pilot/START.md", "packaging/pilot/feedback.csv",
                         "spec/conformance/README.md", "spec/mandate-v0.md", "tests/e2e/README.md"]:
                if (ROOT / name).resolve() != ROOT / name:
                    raise SystemExit(f"Unexpected link {name}")
                bundle.write(ROOT / name, "sdlc-team/" + name)
        for file in (jar, archive):
            digest = hashlib.sha256(file.read_bytes()).hexdigest()
            file.replace(out / file.name)
            (out / (file.name + ".sha256")).write_text(f"{digest}  {file.name}\n", encoding="ascii", newline="\n")
            print("Built", out / file.name, digest)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--out", type=Path, default=ROOT / "dist")
    build(parser.parse_args().out.resolve())
