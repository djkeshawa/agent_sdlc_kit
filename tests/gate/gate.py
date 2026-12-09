"""The gate: every shape of tests/gate/shapes.py checked by a build of main and by the build under test, with real Maven.

    python3 tests/gate/gate.py [--main DIR | --main-commit REV] [--build DIR | --commit REV] [--main-logs DIR] [--work DIR] [--jobs N] [--stricter]
                               [--list] [NAME ...]

The build of main is DIR (a folder of the tool's compiled classes, as tests/e2e/maven.py takes it), or is compiled from REV, by default the
merge base of HEAD and main. The build under test is DIR, or is compiled from REV, by default from the template of the working tree. NAME
runs only the shapes named. Each shape is a small Maven project in a git repository, a base commit and a change in the working tree; the
check (`sdlc check --base main`) runs in it with each build, and each line of the output says how each ended as soon as the shape is done.
At the end: the count of shapes by (exit of main, exit of the build), every shape where main's check fails and the build's passes, and
with --stricter every shape where the build's fails and main's passes. Each check has LIMIT seconds; one still running then is stopped with
every process it started, and its exit is shown as "time". It exits 1 where a shape fails on main and passes on the build, where the build's
check ended otherwise than with 0 or 1, or where a check ran over its time; where main's check ended otherwise than with 0 or 1, the shape is
listed. The outputs of both are in WORK/logs. `mvn` must be on the PATH and able to fetch from Maven Central (or have what the shapes need in
its local repository). With --main-logs, main's exit of a shape is taken from the log an earlier run with the same main left in DIR, where there
is one, and main is not run for it again: the build of main must be the same (the logs do not say which it was).
"""
import argparse
import io
import os
import shutil
import signal
import subprocess
import sys
import tarfile
import tempfile
from concurrent.futures import ThreadPoolExecutor, as_completed
from pathlib import Path

HERE = Path(__file__).resolve().parent
REPO = HERE.parent.parent
sys.path.insert(0, str(HERE))
import shapes  # noqa: E402

# not the base branch of a pull request build, and no GIT_* of the caller's shell: with a GIT_DIR, git would work in that repository
ENV = {k: v for k, v in os.environ.items() if k not in ("SDLC_BASE_BRANCH", "GITHUB_BASE_REF", "CHANGE_TARGET") and not k.upper().startswith("GIT_")}


# the time one check of a shape has, in seconds
LIMIT = 3600
# the exit shown for a check that ran over LIMIT
OVER = -2


def run(cmd, cwd, **kw):
    return subprocess.run(cmd, cwd=cwd, env=ENV, capture_output=True, **kw)


def remove(path):
    """Removes a folder whatever a test left in it (a folder without rights, a tree deeper than a path can name): rm walks it by its handles."""
    if os.path.lexists(path):
        subprocess.run(["chmod", "-R", "u+rwx", str(path)], capture_output=True)
        subprocess.run(["rm", "-rf", str(path)], capture_output=True)


def timed(cmd, cwd):
    """cmd run in a session of its own: (exit, output), or (OVER, output) where it runs past LIMIT, after every process of the session is stopped."""
    p = subprocess.Popen(cmd, cwd=cwd, env=ENV, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, start_new_session=True)
    try:
        out, _ = p.communicate(timeout=LIMIT)
        return p.returncode, out
    except subprocess.TimeoutExpired:
        os.killpg(p.pid, signal.SIGKILL)
        out, _ = p.communicate()
        return OVER, (out or "") + "\n[gate] stopped after %d s" % LIMIT


def git(d, *a):
    r = run(["git", "-c", "user.name=probe", "-c", "user.email=probe@example.com", "-c", "commit.gpgsign=false", "-c", "core.hooksPath=/dev/null", *a], d, text=True)
    if r.returncode != 0:
        raise RuntimeError("git %s: %s" % (" ".join(a), r.stderr.strip()))
    return r.stdout.strip()


def compile_tool(rev, out):
    """The tool's compiled classes, of the template of commit rev (or of the working tree where rev is None), in out/build."""
    src = out / "src"
    remove(src)
    src.mkdir(parents=True)
    if rev is None:
        shutil.copytree(REPO / "template", src / "template", symlinks=True)
    else:
        tar = run(["git", "archive", "--format=tar", rev, "template"], REPO)
        if tar.returncode != 0:
            sys.exit("gate: git archive %s: %s" % (rev, tar.stderr.decode(errors="replace").strip()))
        with tarfile.open(fileobj=io.BytesIO(tar.stdout)) as t:
            t.extractall(src, filter="data")
    tree = src / "template"
    shutil.rmtree(tree / ".agent" / ".build", ignore_errors=True)
    git(tree, "init", "-q", "-b", "develop")
    try:
        run(["java", ".agent/Sdlc.java", "help"], tree, timeout=LIMIT)
    except subprocess.TimeoutExpired:
        sys.exit("gate: the tool of %s did not compile in %d s" % (rev or "the working tree", LIMIT))
    if not (tree / ".agent" / ".build" / "sdlc").is_dir():
        sys.exit("gate: the tool of %s does not compile" % (rev or "the working tree"))
    build = out / "build"
    remove(build)
    shutil.copytree(tree / ".agent" / ".build", build)
    remove(src)
    return build


def put(d, f, text):
    (d / f).parent.mkdir(parents=True, exist_ok=True)
    if isinstance(text, bytes):
        (d / f).write_bytes(text)
    else:
        (d / f).write_text(text)


def check(work, name, which, build, base, change, runs="1", pom=None, ignore="target/\n", pre=None):
    d = work / "w" / which / name
    remove(d)
    d.mkdir(parents=True)
    (d / "pom.xml").write_text(pom or shapes.POM % "")
    (d / ".gitignore").write_text(ignore)
    for f, text in base.items():
        put(d, f, text)
    git(d, "init", "-q", "-b", "main")
    git(d, "add", ".")
    git(d, "commit", "-qm", "base")
    for f, text in change.items():
        if text is None:
            (d / f).unlink()
        else:
            put(d, f, text)
    if pre:
        pre(d)
    tmp = work / "tmp" / which / name
    tmp.mkdir(parents=True, exist_ok=True)
    try:
        return timed(["java", "-Djava.io.tmpdir=" + str(tmp), "-cp", str(build), "sdlc.Main", "check", "--base", "main", "--runs", runs], d)
    finally:
        remove(tmp)
        remove(d)


def reused(logs, name):
    """main's exit for the shape, from its log of an earlier run in logs (the first line "=== NAME, main, exit N"), or None where there is none."""
    if logs is None:
        return None
    f = Path(logs) / ("%s.main.log" % name)
    if not f.is_file():
        return None
    head = f.read_text(errors="replace").split("\n", 1)[0]
    prefix = "=== %s, main, exit " % name
    return int(head[len(prefix):]) if head.startswith(prefix) and head[len(prefix):].lstrip("-").isdigit() else None


def one(work, builds, name, main_logs=None):
    base, change, options = shapes.SHAPES[name]
    codes = {}
    was = reused(main_logs, name)
    if was is not None:
        shutil.copyfile(Path(main_logs) / ("%s.main.log" % name), work / "logs" / ("%s.main.log" % name))
        codes["main"] = was
    for which, build in builds.items():
        if which in codes:
            continue
        try:
            code, said = check(work, name, which, build, base, change, **options)
        except Exception as e:  # noqa: BLE001  a shape that could not be set up is reported, not a reason to stop the others
            code, said = -1, "the shape could not be run: %r" % e
        (work / "logs" / ("%s.%s.log" % (name, which))).write_text("=== %s, %s, exit %d\n%s\n" % (name, which, code, said))
        codes[which] = code
    return name, codes["main"], codes["build"]


def shown(code):
    return "time" if code == OVER else str(code)


def main():
    p = argparse.ArgumentParser(description="Every shape of tests/gate/shapes.py, checked by a build of main and by the build under test.")
    m = p.add_mutually_exclusive_group()
    m.add_argument("--main", help="a folder of the compiled classes of main")
    m.add_argument("--main-commit", help="the commit to compile main from (default: the merge base of HEAD and main)")
    b = p.add_mutually_exclusive_group()
    b.add_argument("--build", help="a folder of the compiled classes under test")
    b.add_argument("--commit", help="the commit to compile the build under test from (default: the working tree)")
    p.add_argument("--main-logs", help="the logs folder of an earlier run with the same main: a shape whose main log is there takes main's exit from it, "
                   "and main is not run for it again")
    p.add_argument("--work", help="the work folder: the compiled builds, the projects of the shapes while they run, and the logs (default: a new temporary folder)")
    p.add_argument("--jobs", type=int, default=4, help="shapes run at once (default 4)")
    p.add_argument("--stricter", action="store_true", help="also list the shapes where the build's check fails and main's passes")
    p.add_argument("--list", action="store_true", help="list the names of the shapes and stop")
    p.add_argument("names", nargs="*", help="run only these shapes")
    a = p.parse_args()
    if a.list:
        print("\n".join(shapes.SHAPES))
        return 0
    unknown = [n for n in a.names if n not in shapes.SHAPES]
    if unknown:
        sys.exit("gate: no shape named " + ", ".join(unknown))
    if shutil.which("mvn") is None:
        sys.exit("gate: mvn is not on the PATH")
    work = Path(a.work).resolve() if a.work else Path(tempfile.mkdtemp(prefix="sdlc-gate-"))
    (work / "logs").mkdir(parents=True, exist_ok=True)
    print("gate: work folder %s" % work, flush=True)
    if a.main:
        main_build = Path(a.main).resolve()
    else:
        rev = a.main_commit or git(REPO, "merge-base", "HEAD", "main")
        print("gate: compiling main at %s" % rev, flush=True)
        main_build = compile_tool(rev, work / "main")
    if a.build:
        test_build = Path(a.build).resolve()
    else:
        print("gate: compiling the build under test from %s" % (a.commit or "the working tree"), flush=True)
        test_build = compile_tool(a.commit, work / "build")
    names = a.names or list(shapes.SHAPES)
    print("gate: %d shapes, %d at once" % (len(names), a.jobs), flush=True)
    results = []
    with ThreadPoolExecutor(a.jobs) as ex:
        futures = [ex.submit(one, work, {"main": main_build, "build": test_build}, n, a.main_logs) for n in names]
        for i, f in enumerate(as_completed(futures), 1):
            name, mc, bc = f.result()
            results.append((name, mc, bc))
            print("[%d/%d] %-48s main=%s build=%s" % (i, len(names), name, shown(mc), shown(bc)), flush=True)
    counts = {}
    for _, mc, bc in results:
        counts[(mc, bc)] = counts.get((mc, bc), 0) + 1
    print("\nshapes by (main exit, build exit):")
    for (mc, bc), n in sorted(counts.items()):
        print("  main %s, build %s: %d" % (shown(mc), shown(bc), n))
    looser = sorted(n for n, mc, bc in results if mc == 1 and bc == 0)
    odd = sorted(n for n, mc, bc in results if bc not in (0, 1) or mc == OVER)
    main_odd = sorted(n for n, mc, bc in results if mc not in (0, 1, OVER))
    print("\nmain fails and the build passes: %s" % (", ".join(looser) or "none"))
    if odd:
        print("the build's check ended otherwise than with 0 or 1, or a check ran over %d s: %s" % (LIMIT, ", ".join(odd)))
    if main_odd:
        print("main's check ended otherwise than with 0 or 1 (listed, not counted): %s" % ", ".join(main_odd))
    if a.stricter:
        stricter = sorted(n for n, mc, bc in results if mc == 0 and bc == 1)
        print("the build fails and main passes: %s" % (", ".join(stricter) or "none"))
    print("logs: %s" % (work / "logs"))
    return 1 if looser or odd else 0


if __name__ == "__main__":
    sys.exit(main())
