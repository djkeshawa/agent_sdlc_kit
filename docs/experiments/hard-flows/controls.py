"""Witness every injected fault in both runtimes. These drivers are never given to a contestant."""
import json
import tempfile
from pathlib import Path

from assignment import METHOD, inputs, names
from grade import b64, behavior, build, compact, evaluate_driver, expand, panel, submitted, tests_on_variants
from reference import FAULTS, answer


def vector(task, args, value, lang):
    if lang == "js":
        name = METHOD[task]
        code = compact(args)
        if task == "frames":
            code = "[" + compact(args[0]) + ".map(x=>Uint8Array.from(x))]"
        assertion = (f"assert.throws(() => {name}(...a), RangeError);" if value is None else
                     f"assert.deepEqual({name}(...a), {compact(value)});")
        return "{ const a = " + code + "; const before = structuredClone(a);\n" + assertion + "\nassert.deepEqual(a, before); }\n"
    if task == "frames":
        data = "new byte[][]{" + ",".join('Base64.getDecoder().decode("' + b64(bytes(chunk)) + '")' for chunk in args[0]) + "}"
        declare = f"byte[][] a = {data};"
        unchanged = f"Arrays.deepEquals(a, {data})"
        call = "Frames.decode(a)"
    elif task == "leases":
        stock = "new int[]{" + ",".join(map(str, args[0])) + "}"
        commands = "new String[]{" + ",".join(map(json.dumps, args[1])) + "}"
        declare = f"int[] a = {stock}; String[] b = {commands};"
        unchanged = f"Arrays.equals(a,{stock}) && Arrays.equals(b,{commands})"
        call = "Leases.replay(a,b)"
    else:
        data = ("new long[][]{" + ",".join("null" if row is None else "{" + ",".join(str(v) + "L" for v in row) + "}" for row in args[0]) + "}"
                if args[0] is not None else "(long[][])null")
        declare = f"long[][] a = {data};"
        unchanged = f"Arrays.deepEquals(a,{data})"
        call = "Dispatch.assign(a)"
    if value is None:
        assertion = f"try {{ {call}; throw new AssertionError(); }} catch (IllegalArgumentException expected) {{}}"
    else:
        values = "new " + ("int" if task == "dispatch" else "String") + "[]{" + ",".join(map(json.dumps, value)) + "}"
        assertion = f"assert Arrays.equals({call}, {values});"
    return "{ " + declare + "\n" + assertion + "\nassert " + unchanged + "; }\n"


def vectors(task, lang, examples, name="RegressionTest"):
    lines = "".join(vector(task, args, value, lang) for args, value in examples)
    if lang == "js":
        return "const assert = require('node:assert/strict');\nconst {" + METHOD[task] + "} = require('./" + task + ".cjs');\n" + lines
    return "import java.util.*;\npublic class " + name + " {\npublic static void main(String[] argv) {\n" + lines + "}}\n"


def witnesses(task, lang):
    pending = set(FAULTS[task]) - {"write"}
    for _, args, expected in panel(task, lang):
        hits = {f for f in pending if answer(task, args, f) != expected}
        if hits:
            pending -= hits
            yield args, expected
        if not pending:
            break
    assert not pending


def check(task, lang, work):
    impl, tests, smoke = names(task, lang)
    for name, data in inputs(task, lang).items():
        (work / name).write_text(data)
    driver = vectors(task, lang, list(witnesses(task, lang)))
    (work / tests).write_text(driver)
    control = tests_on_variants(work, task, lang, True)
    assert control["score"] == 10, control
    assert "exit" in submitted(work, task, lang)
    baseline = behavior(work, task, lang)
    assert not baseline["fatal"] and 0 < baseline["passed"] < baseline["total"], baseline["fatal"]
    (work / impl).write_text(expand("Reference.java" if lang == "java" else "reference.cjs", task))
    assert not build(work, lang)
    assert evaluate_driver(work, lang, task, smoke, "")[0] == "pass"
    # A crash cannot count as an assertion and an invalid control cannot earn a hit.
    crash = ("throw new RuntimeException();" if lang == "java" else "throw new Error();")
    (work / tests).write_text(driver.removesuffix("}}\n") + crash + ("}}\n" if lang == "java" else "\n"))
    assert not build(work, lang)
    assert evaluate_driver(work, lang, task, tests, "")[0] == "error"
    print(task, lang, "witnessed 10/10, rejected crash, starter correct", baseline["passed"], "/", baseline["total"], flush=True)


if __name__ == "__main__":
    for family in FAULTS:
        for language in ("java", "js"):
            with tempfile.TemporaryDirectory() as d:
                check(family, language, Path(d))
