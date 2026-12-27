"""Build the small start: dist/sdlc.jar, the whole tool in one file. Python 3.10+ and a JDK 21 or newer, nothing is downloaded."""
import argparse
import hashlib
import shutil
import subprocess
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
START = ROOT / "packaging/start"
# Files that the kit's template holds already. One source, two ways to install it.
SHARED = {"guard/files/.github/hooks/guardrails.json": "template/.github/hooks/guardrails.json"}


def tracked(folder):
    names = subprocess.check_output(["git", "ls-files", "-z", "--cached", "--others", "--exclude-standard", "--", folder], cwd=ROOT).decode().split("\0")
    for name in filter(None, names):
        source = ROOT / name
        if source.resolve() != source or not source.is_file():
            raise SystemExit(f"Unexpected file or link {name}")
        yield name, source


def build(out, url):
    out.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=out) as folder:
        work = Path(folder)
        classes = work / "classes"
        # The template makes `add workflow` work from this one file.
        for name, source in tracked("template"):
            if name.startswith(("template/.agent/local.env", "template/.agent/.build/", "template/.sdlc/")) and name != "template/.agent/local.env.example":
                raise SystemExit(f"Local file in the template: {name}")
            copy(source, classes / name)
        for name, source in tracked("packaging/start/features"):
            copy(source, classes / name.removeprefix("packaging/start/"))
        for name, source in SHARED.items():
            copy(ROOT / source, classes / "features" / name)
        sources = sorted((classes / "template/.agent/src").rglob("*.java")) + sorted((ROOT / "packaging/init").glob("*.java")) + sorted(START.glob("*.java"))
        args = work / "sources"
        args.write_text("".join(f'"{p.as_posix()}"\n' for p in sources), encoding="utf-8")
        subprocess.run(["java", "-m", "jdk.compiler/com.sun.tools.javac.Main", "--release", "17", "-proc:none", "-encoding", "UTF-8",
                        "-Xlint:all", "-Werror", "-classpath", classes, "-d", classes, "@" + str(args)], check=True)
        shutil.copyfile(ROOT / "LICENSE", classes / "LICENSE")
        manifest = work / "manifest"
        manifest.write_text("Implementation-Title: sdlc\n" + (f"Sdlc-Url: {url}\n" if url else ""), encoding="utf-8")
        jar = work / "sdlc.jar"
        subprocess.run(["java", "-m", "jdk.jartool/sun.tools.jar.Main", "--create", "--file", jar, "--date=2026-01-01T00:00:00Z",
                        "--manifest", manifest, "--main-class", "sdlc.cli.Start", "-C", classes, "."], check=True)
        subprocess.run(["java", "-jar", jar, "help"], cwd=work, check=True, stdout=subprocess.DEVNULL)
        digest = hashlib.sha256(jar.read_bytes()).hexdigest()
        jar.replace(out / jar.name)
        (out / (jar.name + ".sha256")).write_text(f"{digest}  {jar.name}\n", encoding="ascii", newline="\n")
        print("Built", out / jar.name, digest)


def copy(source, target):
    target.parent.mkdir(parents=True, exist_ok=True)
    data = source.read_bytes()
    target.write_bytes(data if source.suffix in (".cmd", ".png") else data.replace(b"\r\n", b"\n"))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--out", type=Path, default=ROOT / "dist")
    parser.add_argument("--url", default="", help="where this very file will be published, such as .../releases/download/v2/sdlc.jar. "
                        "A teammate's launcher downloads it from there and checks its checksum. Without it a teammate needs the file itself")
    a = parser.parse_args()
    if a.url and not a.url.startswith("https://"):
        parser.error("--url takes an https address")
    build(a.out.resolve(), a.url)
