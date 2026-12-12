"""Exercise the extracted pilot in real projects. Supply a launcher or JAR and a prepared node_modules."""
import json
import os
import subprocess
import sys
import tempfile
from pathlib import Path


def test(launcher, modules, work, full=None):
    env = {k: v for k, v in os.environ.items() if not k.upper().startswith("GIT_") and k not in ("SDLC_BASE_BRANCH", "GITHUB_BASE_REF", "CHANGE_TARGET")}
    env.update(GIT_CONFIG_NOSYSTEM="1", GIT_CONFIG_GLOBAL=os.devnull, NEXT_TELEMETRY_DISABLED="1")
    command = ["java", "-jar", launcher] if launcher.suffix == ".jar" else [launcher]

    def run(repo, args, code=0, *expected):
        p = subprocess.run(args, cwd=repo, env=env, text=True, capture_output=True, timeout=180)
        out = p.stdout + p.stderr
        if p.returncode != code or any(fragment not in out for fragment in expected) or (code and "EVIDENCE |" in out):
            raise RuntimeError(f"{repo.name}: expected exit {code} and {expected}, got {p.returncode}\n{out}")
        return out

    def project(name, packages, source, body, filename="price.js", spec="price.test.js", prefix="", config=None):
        repo = work / name
        repo.mkdir()
        run(repo, ["git", "init", "-q", "--template=", "-b", "main"])
        (repo / ".gitignore").write_text("node_modules\n")
        (repo / "node_modules").symlink_to(modules, target_is_directory=True)
        directory = repo / prefix
        directory.mkdir(parents=True, exist_ok=True)
        (directory / "package.json").write_text(json.dumps({"devDependencies": dict.fromkeys(packages, "*")}))
        if config:
            (directory / "jest.config.js").write_text(config + "\n")
        path = directory / filename
        path.write_text(source + "\n")
        run(repo, ["git", "add", "."])
        run(repo, ["git", "-c", "user.name=pilot", "-c", "user.email=test@example.invalid", "commit", "-qm", "base"])
        path.write_text(source.replace("> 50", ">= 50") + "\n")
        test_file = directory / spec
        test_file.parent.mkdir(exist_ok=True)
        test_file.write_text(body + "\n")
        return repo

    def check(repo, code, *expected):
        status = ["git", "status", "--porcelain", "-uall"]
        before = run(repo, status)
        run(repo, command + ["check", "HEAD"], code, *expected)
        if before != run(repo, status):
            raise RuntimeError(f"Checkout changed in {repo}")
        print("PASS", repo.name, *expected, flush=True)

    node = "const {URL} = require('node:url'); module.exports = n => Number(new URL('https://example.invalid/?n=' + n).searchParams.get('n')) > 50;"
    caught = "test('boundary', () => expect(free(50)).toBe(true));"
    load = "const free = require('./price');\n"
    repo = project("Node backend", ["jest"], node, load + caught + "\ntest('below', () => expect(free(49)).toBe(false));")
    check(repo, 0, "CAUGHT | price.test.js > boundary", "NOTE | price.test.js > below", "EVIDENCE |")
    spec = repo / "price.test.js"
    if full:
        tool = ["java", "-cp", full, "sdlc.Main"]
        check_full = tool + ["check", "--base", "HEAD", "--no-lines", "--runs", "2"]
        run(repo, check_full, 1, "[Jest]", "below", "does not test the change")
        spec.write_text(load + caught)
        plan = repo / "docs/mandates/shipping.json"
        plan.parent.mkdir(parents=True)
        plan.write_text(json.dumps({"intent": "Free shipping begins at 50", "scope": {"paths": ["price.js", spec.name]},
                                    "oracle": {"scenarios": [spec.name + "#boundary"]}}))
        run(repo, tool + ["mandate", "draft", "shipping"])
        mandate = check_full + ["--mandate", "shipping"]
        run(repo, mandate + ["--require-approval"], 1, "AMENDED", "Project tests were not started")
        suite = work / "independent"
        suite.mkdir()
        external = suite / "review.test.js"
        external.write_text(load + "test('above', () => expect(free(51)).toBe(true));\n")
        policy = mandate + ["--require-evidence", "--parallel", "--acceptance", suite]
        run(repo, policy, 0, "AMENDED", "satisfied scenarios found, ran and passed: 1 of 1", "1 fails before", "ACCEPTANCE | PASS")
        (repo / "price.js").write_text(node.replace("> 50", "=== 50"))
        run(repo, policy, 1, "1 fails before", "ACCEPTANCE | FAIL", "above")
        run(repo, command + ["check", "HEAD", "--parallel", "--acceptance", suite], 1, "CAUGHT |", "ACCEPTANCE | FAIL", "REVIEW |")
        (repo / "price.js").write_text(node.replace("> 50", ">= 50") + "\n")
        spec.write_text(load + "test('different', () => expect(free(50)).toBe(true));\n")
        run(repo, mandate + ["--require-evidence"], 1, "unknown", "BLOCKED")
        spec.write_text(load + "test('boundary', () => { if (!free(50)) throw new Error('unavailable'); });\n")
        run(repo, mandate + ["--require-evidence"], 1, "unknown", "BLOCKED")
        plan.unlink()
        spec.write_text(load + caught + "\ntest('below', () => expect(free(49)).toBe(false));\n")
        if (repo / external.name).exists():
            raise RuntimeError("reviewer test leaked into the checkout")
        print("PASS full Jest check, mandate, required approval and independent acceptance", flush=True)
    (repo / "second.spec.js").write_text(load + "test('below', () => expect(free(49)).toBe(false));\n")
    check(repo, 1, "REVIEW | second.spec.js > below", "CAUGHT | price.test.js > boundary")
    (repo / "second.spec.js").unlink()
    spec.write_text(load + "test('wrong', () => expect(free(49)).toBe(true));\n")
    check(repo, 1, "Failed after the change")
    spec.write_text(load + "test('error', () => { if (!free(50)) throw new Error('unavailable'); });\n")
    check(repo, 2, "Threw before")
    spec.write_text(load + "jest.retryTimes(1); let first=true; test('retry', () => { const again=!first; first=false; expect(again && free(50)).toBe(true); });\n")
    check(repo, 2, "UNKNOWN |")
    spec.write_text(load + caught + "\ntest.skip('off', () => {});\n")
    check(repo, 1, "test switched off")
    spec.write_text("require('./missing');\n" + load + caught)
    check(repo, 2, "UNKNOWN |")
    spec.write_text(load + caught)
    (repo / "package.json").write_text('{"devDependencies":{"jest":"*","vitest":"*"}}')
    check(repo, 2, "both Jest and Vitest")

    (repo / "package.json").write_text('{"devDependencies":{"jest":"*","vitest":"*"},"scripts":{"test":"jest --ci"}}')
    check(repo, 0, "CAUGHT | price.test.js > boundary", "EVIDENCE |")

    repo = project("Next.js", ["next", "jest"], "import {NextResponse} from 'next/server'; export const GET = (n:number) => NextResponse.json({free:n > 50});",
                   "import {GET} from '../route'; test('route', async () => expect((await GET(50).json()).free).toBe(true));",
                   "route.ts", "__tests__/route.ts", prefix="apps/store", config="module.exports = require('next/jest')()({testEnvironment:'node'});")
    check(repo, 0, "CAUGHT | apps/store/__tests__/route.ts > route", "EVIDENCE |")

    vitest = "import {test,expect} from 'vitest';\n"
    repo = project("React", ["vitest", "react", "react-dom"],
                   "import React from 'react'; export const Price = ({n}) => <span>{n > 50 ? 'free' : 'paid'}</span>;",
                   vitest + "import React from 'react'; import {renderToStaticMarkup} from 'react-dom/server'; import {Price} from './Price';\n"
                   "test('markup', () => expect(renderToStaticMarkup(<Price n={50} />)).toBe('<span>free</span>'));",
                   "Price.jsx", "Price.test.jsx")
    check(repo, 0, "CAUGHT | Price.test.jsx > markup", "EVIDENCE |")
    repo = project("Vue", ["vitest", "vue"],
                   "import {computed,ref} from 'vue'; export const total = ref(0); export const free = computed(() => total.value > 50);",
                   vitest + "import {total,free} from './price'; test('computed', () => {total.value=50; expect(free.value).toBe(true)});",
                   "price.ts", "price.spec.ts")
    check(repo, 0, "CAUGHT | price.spec.ts > computed", "EVIDENCE |")
    (repo / "package.json").write_text('{"devDependencies":{"jest":"*","vitest":"*","vue":"*"},"scripts":{"test":"vitest run"}}')
    check(repo, 0, "CAUGHT | price.spec.ts > computed", "EVIDENCE |")
    repo = project("Angular", ["vitest", "@angular/core"],
                   "import {computed,signal} from '@angular/core'; export const total = signal<number>(0); export const free = computed(() => total() > 50);",
                   vitest + "import {total,free} from './price'; test('signal', () => {total.set(50); expect(free()).toBe(true)});",
                   "price.ts", "price.spec.ts")
    check(repo, 0, "CAUGHT | price.spec.ts > signal", "EVIDENCE |")


if __name__ == "__main__":
    with tempfile.TemporaryDirectory(prefix="pilot js ") as tmp:
        test(Path(sys.argv[1]).resolve(), Path(sys.argv[2]).resolve(), Path(tmp), Path(sys.argv[3]).resolve() if len(sys.argv) > 3 else None)
