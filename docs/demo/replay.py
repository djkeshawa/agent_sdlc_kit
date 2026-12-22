"""Replay the shipping story with the portable pilot (cde126e) and a JDK 21+."""

import argparse
import subprocess
import tempfile
from pathlib import Path
from time import monotonic

SHIPPING = """class Shipping {
    static int fee(int total, boolean express) {
        return %s;
    }
}
"""
TEST = """public class %s {
    public static void main(String[] args) {
        if (Shipping.fee(%s) != %d) throw new AssertionError();
    }
}
"""
BASE = "express ? 12 : total > 50 ? 0 : 5"
PATCH = "total >= 50 ? 0 : express ? 12 : 5"
FIX = "express ? 12 : total >= 50 ? 0 : 5"


def replay(jar, root):
    repo = root / "checkout"
    repo.mkdir()
    review = root / "review-tests"
    review.mkdir()
    (review / "ExpressTest.java").write_text(TEST % ("ExpressTest", "50, true", 12))
    shipping = repo / "Shipping.java"
    shipping.write_text(SHIPPING % BASE)
    for args in (["init", "-q"], ["add", "Shipping.java"],
                 ["-c", "user.name=Demo", "-c", "user.email=demo@example.invalid",
                  "commit", "-qm", "Original shipping rule"]):
        subprocess.run(["git", "-c", f"core.hooksPath={root / 'no-hooks'}",
                        "-c", "commit.gpgsign=false", *args], cwd=repo, check=True)

    # Keep each case on the same base. Only the new test, review input or fix changes.
    for price, patch, reviewer, expected in [
        (60, PATCH, False, "REVIEW"),
        (50, PATCH, False, "EVIDENCE"),
        (50, PATCH, True, "REVIEW"),
        (50, FIX, True, "EVIDENCE"),
    ]:
        shipping.write_text(SHIPPING % patch)
        (repo / "ShippingTest.java").write_text(TEST % ("ShippingTest", f"{price}, false", 0))
        print(f"\nStandard at ${price} · {patch} · reviewer test {reviewer}", flush=True)
        command = ["java", "-jar", str(jar), "check", "HEAD", "--standalone"]
        if reviewer:
            command.extend(["--acceptance", "../review-tests"])
        start = monotonic()
        result = subprocess.run(command, cwd=repo, stdout=subprocess.PIPE, text=True)
        print(result.stdout, f"Elapsed {monotonic() - start:.2f} s", flush=True)
        finding = "Failed before and passed after" if price == 50 else "Passed on both versions"
        acceptance = "PASS" if patch == FIX else "FAIL"
        if (result.returncode != int(expected == "REVIEW")
                or finding not in result.stdout
                or (reviewer and f"ACCEPTANCE | {acceptance} | ExpressTest.java" not in result.stdout)
                or not result.stdout.rstrip().split("\n")[-1].startswith(expected)):
            raise SystemExit(f"Expected {expected}, got exit {result.returncode}")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("jar", type=Path, help="path to sdlc-pilot.jar")
    with tempfile.TemporaryDirectory() as scratch:
        replay(parser.parse_args().jar.resolve(strict=True), Path(scratch))
