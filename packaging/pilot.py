"""Build the local trial from source without installing the template or downloading tools."""
import argparse
import hashlib
import platform
import shutil
import subprocess
import tempfile
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
SOURCES = ROOT / "template/.agent/src"
PILOT = ROOT / "packaging/pilot"


def runtime(work, files, jmods):
    system = {"Darwin": "macos", "Linux": "linux", "Windows": "windows"}.get(platform.system())
    if not system:
        raise SystemExit("Build the runtime on Linux, macOS or Windows.")
    # Python and the JDK may run under different emulation.
    settings = subprocess.check_output(["java", "-XshowSettings:properties", "-version"], stderr=subprocess.STDOUT, text=True)
    machine = next(line.split("=", 1)[1].strip().lower() for line in settings.splitlines() if line.strip().startswith("os.arch ="))
    arch = {"amd64": "x64", "x86_64": "x64", "aarch64": "arm64"}.get(machine, machine)
    name = f"sdlc-pilot-{system}-{arch}"
    folder = work / name
    folder.mkdir()
    for file in files:
        shutil.copyfile(file, folder / file.name)
    launcher = folder / ("sdlc-pilot.cmd" if system == "windows" else "sdlc-pilot")
    shutil.copyfile(PILOT / launcher.name, launcher)
    launcher.chmod(0o755)
    modules = ("java.base", "java.net.http", "java.xml")
    module_path = []
    if jmods:
        # Only pass the private staging directory to jlink. A caller's path
        # is used exclusively for file operations, even if it looks like an option.
        staged = work / "jmods"
        staged.mkdir()
        for module in modules:
            source = jmods / (module + ".jmod")
            if not source.is_file():
                raise SystemExit(f"Missing JDK module: {source}")
            shutil.copyfile(source, staged / source.name)
        module_path = ["--module-path", staged]
    subprocess.run(["java", "-m", "jdk.jlink/jdk.tools.jlink.internal.Main", *module_path, "--add-modules", ",".join(modules),
                    "--strip-debug", "--no-header-files", "--no-man-pages", "--compress=zip-6", "--output", folder / "runtime"], check=True)
    subprocess.run([launcher, "demo"], cwd=work, check=True, timeout=90)
    archive = work / (name + ".zip")
    with zipfile.ZipFile(archive, "w", compression=zipfile.ZIP_DEFLATED) as bundle:
        for file in sorted(folder.rglob("*")):
            # Store the contents of relative license links so ordinary ZIP extractors work.
            if not file.resolve(strict=True).is_relative_to(folder.resolve()):
                raise SystemExit(f"Runtime path points outside the bundle: {file}")
            if file.is_file():
                bundle.write(file, file.relative_to(work))
    return archive


def build(output, bundled=False, jmods=None):
    output.mkdir(parents=True, exist_ok=True)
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
        files = [jar, ROOT / "LICENSE", PILOT / "START.md", PILOT / "feedback.csv"]
        if bundled:
            archive = runtime(work, files, jmods)
        else:
            archive = work / "sdlc-pilot.zip"
            with zipfile.ZipFile(archive, "w") as bundle:
                for file in files:
                    bundle.writestr(zipfile.ZipInfo(file.name), file.read_bytes(), compress_type=zipfile.ZIP_DEFLATED)
        digest = hashlib.sha256(archive.read_bytes()).hexdigest()
        checksum = work / (archive.name + ".sha256")
        checksum.write_text(f"{digest}  {archive.name}\n", encoding="ascii", newline="\n")
        archive.replace(output / archive.name)
        checksum.replace(output / checksum.name)
    print("Built", output / archive.name)
    print("SHA-256", digest)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--out", type=Path, default=ROOT / "dist")
    parser.add_argument("--bundle", action="store_true", help="Include a runtime for this OS and CPU")
    parser.add_argument("--jmods", type=Path, help="Path to matching JDK modules if installed separately")
    args = parser.parse_args()
    if args.jmods and not args.bundle:
        parser.error("--jmods requires --bundle")
    build(args.out.resolve(), args.bundle, args.jmods)
