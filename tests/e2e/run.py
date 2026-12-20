#!/usr/bin/env python3
"""Runs the kit's end-to-end test with one command:

    python3 tests/e2e/run.py            (from the kit's root; Linux or macOS)

It starts the mock services (mock.py) on a free local port, runs the whole flow (flow.py)
against ../../template in a temporary folder, stops the mock and removes the folder. In parallel it
replays the conformance cases of spec/conformance (conformance.py) against the same template.
Options: --keep leaves the test project in place and prints where it is; --template DIR tests
another copy of the template. Needs a JDK 17+, git and Python 3. Exit code 0 = every check passed."""
import argparse
import os
import shutil
import socket
import subprocess
import sys
import tempfile
import time
import urllib.request
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

# The kit's tool refuses a person's commands when a coding agent runs it (AgentRun.MARKERS); the flow runs them as a person.
for _marker in "SDLC_AGENT CLAUDECODE CLAUDE_CODE_ENTRYPOINT CODEX_THREAD_ID CODEX_SANDBOX CODEX_CLI AI_AGENT COPILOT_AGENT COPILOT_CLI GITHUB_COPILOT_CLI_MODE GEMINI_CLI CURSOR_AGENT AGENT_CLI".split():
    os.environ.pop(_marker, None)

HERE = Path(__file__).resolve().parent
NO_PROXY = urllib.request.build_opener(urllib.request.ProxyHandler({}))


def free_port():
    with socket.socket() as s:
        s.bind(("127.0.0.1", 0))
        return s.getsockname()[1]


def wait_for(port, mock):
    for _ in range(100):
        if mock.poll() is not None:
            sys.exit("the mock server stopped at start (exit code %s)" % mock.returncode)
        try:
            # straight to the mock: urllib would send even 127.0.0.1 through an http_proxy of the shell
            NO_PROXY.open("http://127.0.0.1:%d/__admin/state" % port, timeout=1).read()
            return
        except OSError:
            time.sleep(0.1)
    sys.exit("the mock server did not answer on port %d" % port)


def main():
    ap = argparse.ArgumentParser(description="End-to-end test of the Agentic SDLC kit against mock services.")
    ap.add_argument("--template", default=str(HERE.parent.parent / "template"), help="the template folder to test")
    ap.add_argument("--keep", action="store_true", help="keep the test project for inspection")
    args = ap.parse_args()
    if sys.platform.startswith("win"):
        sys.exit("this test drives the kit through sh; run it on Linux, macOS or WSL")
    template = Path(args.template).resolve()
    if not (template / ".agent" / "Sdlc.java").is_file():
        sys.exit("no template at %s" % template)

    # Independent scratch repositories. Buffer the smaller report to keep the
    # flow visible as it runs and the two summaries in their usual order.
    command = [sys.executable, str(HERE / "conformance.py"), "--template", str(template)]
    if args.keep:
        command.append("--keep")
    with ThreadPoolExecutor(max_workers=1) as pool:
        cases = pool.submit(subprocess.run, command, stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
        code = run_flow(template, args.keep)
        report = cases.result()
    print(flush=True)
    sys.stdout.buffer.write(report.stdout)
    sys.exit(code or report.returncode)


def run_flow(template, keep):
    port = free_port()
    work = Path(tempfile.mkdtemp(prefix="sdlc-e2e-"))
    mock = subprocess.Popen([sys.executable, str(HERE / "mock.py"), str(port)])
    try:
        wait_for(port, mock)
        # flow.py itself takes out of its environment what of this shell must not reach git or the tool
        code = subprocess.run([sys.executable, str(HERE / "flow.py"), str(template), str(work / "run"), str(port)]).returncode
    finally:
        mock.terminate()
        try:
            mock.wait(timeout=10)
        except subprocess.TimeoutExpired:
            mock.kill()
            mock.wait()
    if keep or code != 0:
        print("test project kept at %s" % (work / "run" / "payments"))
    else:
        shutil.rmtree(work, ignore_errors=True)
    return code


if __name__ == "__main__":
    main()
