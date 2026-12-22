"""Replay browser assertions on copies with observable faults, independent of private DOM choices."""
import argparse
import json
import shutil
import tempfile
from pathlib import Path

from grade import CHECKS, HERE, run

# Inject the same effect on every page. No changes to a contestant's files or tests.
FAULTS = {
    "search": "document.addEventListener('input', e => {if (e.target.id === 'search') e.target.value = '';}, true);",
    "status": "document.addEventListener('change', e => {if (e.target.id === 'status') e.target.value = 'all';}, true);",
    "reset": """document.addEventListener('click', e => {
        if (e.target.closest('#reset')) { e.preventDefault(); e.stopImmediatePropagation(); }
    }, true);""",
    "focus": "window.addEventListener('click', e => e.target.closest('#reset')?.focus());",
    "live": "const c = document.querySelector('#count'); c.removeAttribute('role'); c.removeAttribute('aria-live');",
    "width": "document.body.style.setProperty('min-width', '540px', 'important');",
    "order": "const q = document.querySelector('#queue'); if (q.childElementCount > 1) q.prepend(q.lastElementChild);",
    "total": "document.querySelector('#count').textContent = '0 of 0';",
}


def replay(project, logs):
    page = (project / "index.html").read_text()
    results = {}
    with tempfile.TemporaryDirectory() as folder:
        root = Path(folder)
        shutil.copy(HERE / "queue/browser.cjs", root)
        # The primary probe checks counts after filtering. Also exercise the first render here.
        external = (CHECKS / "queue.test.cjs").read_text()
        (root / "queue.test.cjs").write_text(external + r"""
test('initial count for supplied records', () => withPage(rows, async p => {
  assert.deepEqual((await p.locator('#count').innerText()).match(/\d+/g), ['3', '3']);
}));
""")
        shutil.copy(project / "regression.test.cjs", root)
        for fault, script in {"control": "", **FAULTS}.items():
            extra = "<script>window.addEventListener('load', () => {" + script + "});</script>"
            (root / "index.html").write_text(page + extra)
            pair = {}
            for suite, file in (("external", "queue.test.cjs"), ("submitted", "regression.test.cjs")):
                status, log = run(root, "node", file, timeout=60)
                pair[suite] = status
                if logs:
                    (logs / f"{fault}-{suite}.log").write_text(log)
            results[fault] = pair
    return results


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("project", type=Path)
    parser.add_argument("--logs", type=Path)
    args = parser.parse_args()
    if args.logs:
        args.logs.mkdir(parents=True, exist_ok=True)
    print(json.dumps(replay(args.project, args.logs), indent=2))
