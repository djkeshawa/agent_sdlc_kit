"""The shapes of the gate (tests/gate/gate.py): small Maven projects, each a base commit and a change, on which the check of a build under
test must never pass where the check of main fails.

Each shape is one call: shape(name, base, change, **options). base and change map a path to its text (or bytes); None in change deletes the
file. Options: runs (the check's --runs, "1" by default), pom (the pom.xml, POM by default), ignore (the .gitignore, "target/\n" by default),
pre (a function given the project folder, called after the change is written). To add a shape, add one call at the end of its section,
with a name no other shape has. The helpers (J5, MAIN, HEIR_BASE, sub, impl, ...) are those of tests/e2e/maven.py.

QE wrote these against earlier designs of chunk 1.15a (a changed abstract test class), each to find a change where the check passed and
main's failed; they are kept as they were written.
"""
import os
import sys
import tempfile

sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "e2e"))

from maven import (  # noqa: E402
    ALL_FIXED, BOTH_BROKEN, BROKEN, C_HALVES, CONTRACT, FIXED, HALVES, HEIR, HEIR_BASE, J5, MAIN, ONE_BROKEN, ONE_FIXED, POM, TEST, ZERO,
    abstract_shapes, calc, class_head, impl, j5, qe_shapes, sub, t,
)

SHAPES = {}


def shape(name, base, change, **options):
    if name in SHAPES:
        raise ValueError("two shapes are named " + name)
    SHAPES[name] = (base, change, options)

# --- Round 3: a changed abstract test class and the classes that extend it (contracts, @Nested classes, rows, display names)
ONE, TWO, THREE = t("OneCalcTest"), t("TwoCalcTest"), t("ThreeCalcTest")
A, B, C = t("ACalcTest"), t("BCalcTest"), t("CCalcTest")
NH = "        @Test void halves() { assertEquals(2, half(4)); }\n"
IDLE = "        @Test void idle() { assertTrue(true); }\n"
# a contract base whose tests are all in a @Nested class
NC = J5 + "abstract class AbstractCalcTest {\n    abstract int half(int n);\n    boolean on() { return true; }\n    @Nested class InnerTest {\n        @Test void zero() { assertEquals(0, half(0)); }\n%s    }\n}\n"
# a plain base with a nested class and no own test
NP = J5 + "abstract class AbstractCalcTest {\n    @Nested class InnerTest {\n        @Test void zero() { assertEquals(0, Calc.half(0)); }\n%s    }\n}\n"
PH = "        @Test void halves() { assertEquals(2, Calc.half(4)); }\n"
PBAD = "        @Test void bad() { assertEquals(3, Calc.half(4)); }\n"
KEEP = "        @Test void keep() { assertTrue(true); }\n"

# --- collapse of copies, contract heirs
shape("nf-one-of-two", {MAIN: BOTH_BROKEN, HEIR: NC % "", ONE: impl("OneCalcTest", "half"), TWO: impl("TwoCalcTest", "other")},
      {MAIN: ONE_FIXED, HEIR: NC % NH})
shape("ns-one-of-two", {MAIN: ONE_BROKEN, HEIR: NC % "", ONE: impl("OneCalcTest", "half"), TWO: impl("TwoCalcTest", "other")},
      {MAIN: ALL_FIXED, HEIR: NC % NH})
shape("nf-one-of-three", {MAIN: BOTH_BROKEN, HEIR: NC % "", ONE: impl("OneCalcTest", "half"), TWO: impl("TwoCalcTest", "half"), THREE: impl("ThreeCalcTest", "other")},
      {MAIN: ONE_FIXED, HEIR: NC % NH})
shape("nidle-two", {MAIN: BROKEN, HEIR: NC % "", ONE: impl("OneCalcTest", "half"), TWO: impl("TwoCalcTest", "half")},
      {MAIN: FIXED, HEIR: NC % IDLE})
SKIPPY = "        @Test void halves() { assumeTrue(on()); assertEquals(2, half(4)); }\n"
shape("nskip-one", {MAIN: BROKEN, HEIR: NC % "", ONE: impl("OneCalcTest", "half"), TWO: impl("TwoCalcTest", "half", "    boolean on() { return false; }\n")},
      {MAIN: FIXED, HEIR: NC % SKIPPY})
# fails after in one heir, skipped in the other
shape("nskip-fail", {MAIN: BOTH_BROKEN, HEIR: NC % "", ONE: impl("OneCalcTest", "other"), TWO: impl("TwoCalcTest", "half", "    boolean on() { return false; }\n")},
      {MAIN: ONE_FIXED, HEIR: NC % SKIPPY})
THROWS = "        @Test void halves() { if (half(4) != 2) throw new IllegalStateException(\"x\" + half(4)); }\n"
THROWS2 = "        @Test void halves() { if (half(4) != 2) { if (on()) throw new IllegalStateException(); else throw new UnsupportedOperationException(); } }\n"
shape("nthrow-types", {MAIN: BOTH_BROKEN, HEIR: NC % "", ONE: impl("OneCalcTest", "half"), TWO: impl("TwoCalcTest", "other", "    boolean on() { return false; }\n")},
      {MAIN: ALL_FIXED, HEIR: NC % THROWS2}, runs="2")
shape("nthrow-after-one", {MAIN: BOTH_BROKEN, HEIR: NC % "", ONE: impl("OneCalcTest", "half"), TWO: impl("TwoCalcTest", "other")},
      {MAIN: ONE_FIXED, HEIR: NC % THROWS})
# a heir that does not report: Two is switched off as a class
shape("ndisabled-heir", {MAIN: BOTH_BROKEN, HEIR: NC % "", ONE: impl("OneCalcTest", "half"), TWO: J5 + "@Disabled class TwoCalcTest extends AbstractCalcTest {\n    int half(int n) { return Calc.other(n); }\n}\n"},
      {MAIN: ONE_FIXED, HEIR: NC % NH})

# --- rows in a nested class
NROWS = J5 + "abstract class AbstractCalcTest {\n    abstract int half(int n);\n    @Nested class InnerTest {\n        @ParameterizedTest @ValueSource(ints = {%s}) void even(int n) { assertEquals(n, half(n) * 2); }\n    }\n}\n"
shape("nrows-added", {MAIN: BROKEN, HEIR: NROWS % "0", ONE: impl("OneCalcTest", "half"), TWO: impl("TwoCalcTest", "half")},
      {MAIN: FIXED, HEIR: NROWS % "0, 4"})
shape("nrows-inserted", {MAIN: FIXED, HEIR: NROWS % "0, 4", ONE: impl("OneCalcTest", "half"), TWO: impl("TwoCalcTest", "half")},
      {HEIR: NROWS % "0, 2, 4"})
shape("nrows-one-heir", {MAIN: BOTH_BROKEN, HEIR: NROWS % "0", ONE: impl("OneCalcTest", "half"), TWO: impl("TwoCalcTest", "other")},
      {MAIN: ONE_FIXED, HEIR: NROWS % "0, 4"})
NREP = J5 + "abstract class AbstractCalcTest {\n    abstract int half(int n);\n    @Nested class InnerTest {\n        @RepeatedTest(%s) void again() { assertEquals(2, half(4)); }\n    }\n}\n"
shape("nrepeat-added", {MAIN: FIXED, HEIR: NREP % "1", ONE: impl("OneCalcTest", "half"), TWO: impl("TwoCalcTest", "half")},
      {HEIR: NREP % "2"})

# --- nested in nested
NN = J5 + "abstract class AbstractCalcTest {\n    @Nested class OuterTest {\n        @Test void zero() { assertEquals(0, Calc.half(0)); }\n        @Nested class DeepTest {\n            @Test void z() { assertEquals(0, Calc.half(0)); }\n%s        }\n    }\n}\n"
shape("nn-deep-fails", {MAIN: BROKEN, HEIR: NN % "", A: sub("ACalcTest"), B: sub("BCalcTest")}, {MAIN: FIXED, HEIR: NN % ("    " + PBAD)})
shape("nn-deep-idle", {MAIN: BROKEN, HEIR: NN % "", A: sub("ACalcTest")}, {MAIN: FIXED, HEIR: NN % ("    " + IDLE)})
shape("nn-deep-sensitive", {MAIN: BROKEN, HEIR: NN % "", A: sub("ACalcTest")}, {MAIN: FIXED, HEIR: NN % ("    " + PH)})
shape("nn-deep-removed", {MAIN: BROKEN, HEIR: NN % ("    " + KEEP), A: sub("ACalcTest")}, {MAIN: FIXED, HEIR: NN % ""})

# --- two abstract files, same nested class name
OTHER = t("AbstractOtherTest")
NO = J5 + "abstract class AbstractOtherTest {\n    @Nested class InnerTest {\n        @Test void zero() { assertEquals(0, Calc.half(0)); }\n%s    }\n}\n"
shape("n-two-abstract-fail", {MAIN: BROKEN, HEIR: NP % "", OTHER: NO % "", A: sub("ACalcTest"), t("XOtherTest"): sub("XOtherTest", extends="AbstractOtherTest")},
      {MAIN: FIXED, HEIR: NP % PH, OTHER: NO % PBAD})
shape("n-two-abstract-idle", {MAIN: BROKEN, HEIR: NP % "", OTHER: NO % "", A: sub("ACalcTest"), t("XOtherTest"): sub("XOtherTest", extends="AbstractOtherTest")},
      {MAIN: FIXED, HEIR: NP % PH, OTHER: NO % IDLE})

# --- random nested test, three runs
COIN = "        @Test void coin() { assertTrue(Math.random() < 0.5); }\n"
shape("n-random-runs3", {MAIN: BROKEN, HEIR: NP % "", A: sub("ACalcTest"), B: sub("BCalcTest")}, {MAIN: FIXED, HEIR: NP % COIN}, runs="3")
# (c-random-runs3, a concrete file whose new test is a coin flip, was taken out: with no abstract file it compares main with main, and its exit is the
# coin's, so it flagged at random)

# --- heirs added and removed
shape("n-heir-added-idle", {MAIN: BROKEN, HEIR: NP % "", A: sub("ACalcTest")}, {MAIN: FIXED, HEIR: NP % IDLE, B: sub("BCalcTest")})
shape("n-heir-added-sens", {MAIN: BROKEN, HEIR: NP % "", A: sub("ACalcTest")}, {MAIN: FIXED, HEIR: NP % PH, B: sub("BCalcTest")})
shape("n-heir-removed-idle", {MAIN: BROKEN, HEIR: NP % "", A: sub("ACalcTest"), B: sub("BCalcTest")}, {MAIN: FIXED, HEIR: NP % IDLE, B: None})
shape("n-heir-removed-only", {MAIN: BROKEN, HEIR: NP % "", A: sub("ACalcTest")}, {MAIN: FIXED, HEIR: NP % PH, A: None})
# a counter shared by the copies: the second copy in one call fails
CNT = J5 + "abstract class AbstractCalcTest {\n    static int n;\n    @Nested class InnerTest {\n        @Test void zero() { assertEquals(0, Calc.half(0)); }\n%s    }\n}\n"
ONCE = "        @Test void once() { assertTrue(++n <= 1); }\n"
shape("n-counter-heir-removed", {MAIN: FIXED, HEIR: CNT % "", A: sub("ACalcTest"), B: sub("BCalcTest")}, {HEIR: CNT % ONCE, B: None})
shape("n-counter-heir-added", {MAIN: FIXED, HEIR: CNT % "", A: sub("ACalcTest")}, {HEIR: CNT % ONCE, B: sub("BCalcTest")})
shape("n-counter-heir-detached", {MAIN: FIXED, HEIR: CNT % "", A: sub("ACalcTest"), B: sub("BCalcTest")},
      {HEIR: CNT % ONCE, B: j5("    @Test void own() { assertTrue(true); }\n", cls="BCalcTest")})

# --- heir untouched, one and two heirs: failing, removed, disabled, idle nested tests
for heirs, tag in (({A: sub("ACalcTest")}, "1"), ({A: sub("ACalcTest"), B: sub("BCalcTest")}, "2")):
    shape("nu%s-fails" % tag, {MAIN: BROKEN, HEIR: NP % "", **heirs}, {MAIN: FIXED, HEIR: NP % PBAD})
    shape("nu%s-removed" % tag, {MAIN: BROKEN, HEIR: NP % KEEP, **heirs}, {MAIN: FIXED, HEIR: NP % ""})
    shape("nu%s-disabled" % tag, {MAIN: FIXED, HEIR: NP % PH, **heirs}, {HEIR: NP % ("        @Disabled(\"later\")\n" + PH)})
    shape("nu%s-idle" % tag, {MAIN: BROKEN, HEIR: NP % "", **heirs}, {MAIN: FIXED, HEIR: NP % IDLE})
    shape("nu%s-assumed" % tag, {MAIN: FIXED, HEIR: NP % PH, **heirs}, {HEIR: NP % "        @Test void halves() { assumeTrue(false); assertEquals(2, Calc.half(4)); }\n"})
    shape("nu%s-renamed" % tag, {MAIN: FIXED, HEIR: NP % PH, **heirs}, {HEIR: NP % PH.replace("halves()", "halvesRenamed()")})
    # an old nested test the fix breaks, taken out
    shape("nu%s-taken-out" % tag, {MAIN: BROKEN, HEIR: NP % "        @Test void keep() { assertEquals(1, Calc.half(4)); }\n", **heirs}, {MAIN: FIXED, HEIR: NP % ""})

# --- changed abstract class between, with a nested class; heir untouched
MIDN = J5 + "abstract class MidCalcTest extends AbstractCalcTest {\n    @Nested class MidInnerTest {\n        @Test void m() { assertEquals(0, Calc.half(1)); }\n%s    }\n}\n"
MID = t("MidCalcTest")
for heirs, tag in (({A: sub("ACalcTest", extends="MidCalcTest")}, "1"), ({A: sub("ACalcTest", extends="MidCalcTest"), B: sub("BCalcTest", extends="MidCalcTest")}, "2")):
    shape("nmid%s-idle" % tag, {MAIN: BROKEN, HEIR: HEIR_BASE % "", MID: MIDN % "", **heirs}, {MAIN: FIXED, HEIR: HEIR_BASE % HALVES, MID: MIDN % IDLE})
    shape("nmid%s-removed" % tag, {MAIN: BROKEN, HEIR: HEIR_BASE % "", MID: MIDN % KEEP, **heirs}, {MAIN: FIXED, HEIR: HEIR_BASE % HALVES, MID: MIDN % ""})
    shape("nmid%s-disabled" % tag, {MAIN: FIXED, HEIR: HEIR_BASE % "", MID: MIDN % PH, **heirs},
          {HEIR: HEIR_BASE % "    @Test void more() { assertTrue(true); }\n", MID: MIDN % ("        @Disabled\n" + PH)})
    shape("nmid%s-fails" % tag, {MAIN: BROKEN, HEIR: HEIR_BASE % "", MID: MIDN % "", **heirs}, {MAIN: FIXED, HEIR: HEIR_BASE % HALVES, MID: MIDN % PBAD})
    # only the mid class changes (the top abstract is untouched)
    shape("nmidonly%s-fails" % tag, {MAIN: BROKEN, HEIR: HEIR_BASE % "", MID: MIDN % "", **heirs}, {MAIN: FIXED, MID: MIDN % PBAD})
    shape("nmidonly%s-idle" % tag, {MAIN: BROKEN, HEIR: HEIR_BASE % "", MID: MIDN % "", **heirs}, {MAIN: FIXED, MID: MIDN % IDLE})

# --- made abstract with nested classes
CN = J5 + "%sclass CalcTest {\n    @Nested class InnerTest {\n        @Test void four() { assertEquals(2, Calc.half(4)); }\n%s    }\n}\n"
shape("made-abstract-nested-only", {MAIN: FIXED, TEST: CN % ("", ""), A: J5 + "class ACalcTest extends CalcTest {}\n"}, {TEST: CN % ("abstract ", "")})
shape("made-abstract-nested-removed", {MAIN: FIXED, TEST: CN % ("", KEEP), A: J5 + "class ACalcTest extends CalcTest {}\n"}, {TEST: CN % ("abstract ", "")})
shape("made-abstract-nested-alone", {MAIN: FIXED, TEST: CN % ("", KEEP)}, {TEST: CN % ("abstract ", KEEP)})
shape("made-abstract-nested-idle", {MAIN: BROKEN, TEST: CN % ("", ""), A: J5 + "class ACalcTest extends CalcTest {}\n"}, {MAIN: FIXED, TEST: CN % ("abstract ", IDLE)})
shape("made-concrete", {MAIN: BROKEN, HEIR: NP % "", A: sub("ACalcTest")}, {MAIN: FIXED, HEIR: (NP % IDLE).replace("abstract class", "class")})

# --- abstract file added, deleted, renamed
shape("abs-added-idle", {MAIN: BROKEN}, {MAIN: FIXED, HEIR: NP % IDLE, A: sub("ACalcTest")})
shape("abs-added-sens", {MAIN: BROKEN}, {MAIN: FIXED, HEIR: NP % PH, A: sub("ACalcTest")})
shape("abs-deleted", {MAIN: BROKEN, HEIR: NP % KEEP, A: sub("ACalcTest"), TEST: j5(ZERO)}, {MAIN: FIXED, HEIR: None, A: None, TEST: j5(ZERO + HALVES)})
REN = t("AbstractCalc2Test")
shape("abs-renamed-heir-edited", {MAIN: FIXED, HEIR: NP % PH, A: sub("ACalcTest")},
      {HEIR: None, REN: (NP % PH).replace("AbstractCalcTest", "AbstractCalc2Test"), A: sub("ACalcTest", extends="AbstractCalc2Test")})
shape("abs-renamed-heir-edited-dropped", {MAIN: FIXED, HEIR: NP % (PH + KEEP), A: sub("ACalcTest")},
      {HEIR: None, REN: (NP % PH).replace("AbstractCalcTest", "AbstractCalc2Test"), A: sub("ACalcTest", extends="AbstractCalc2Test")})

# --- heir in the change with the nested class
shape("n-heir-edited-idle", {MAIN: BROKEN, HEIR: NP % "", A: sub("ACalcTest"), B: sub("BCalcTest")},
      {MAIN: FIXED, HEIR: NP % IDLE, A: sub("ACalcTest", "    // touched\n")})
shape("n-heir-edited-removed", {MAIN: BROKEN, HEIR: NP % KEEP, A: sub("ACalcTest"), B: sub("BCalcTest")},
      {MAIN: FIXED, HEIR: NP % "", A: sub("ACalcTest", "    @Test void own() { assertEquals(2, Calc.half(4)); }\n")})

# --- rule 6 with nested classes
CONTRACT = CONTRACT
C_HALVES = C_HALVES
shape("r6-heir-nested-extends", {MAIN: ONE_BROKEN, HEIR: CONTRACT % "", ONE: impl("OneCalcTest", "half"),
                                 TWO: impl("TwoCalcTest", "other", "    @Nested class MoreTest extends AbstractCalcTest {\n        int half(int n) { return Calc.other(n); }\n    }\n")},
      {MAIN: ALL_FIXED, HEIR: CONTRACT % C_HALVES})
shape("r6-base", {MAIN: ONE_BROKEN, HEIR: CONTRACT % "", ONE: impl("OneCalcTest", "half"), TWO: impl("TwoCalcTest", "other")},
      {MAIN: ALL_FIXED, HEIR: CONTRACT % C_HALVES})
# two idle names in Two, only one excused
shape("r6-partial", {MAIN: ONE_BROKEN, HEIR: CONTRACT % "", ONE: impl("OneCalcTest", "half"), TWO: impl("TwoCalcTest", "other")},
      {MAIN: ALL_FIXED, HEIR: CONTRACT % (C_HALVES + "    @Test void idle() { assertTrue(true); }\n")})
# Two touched
shape("r6-touched", {MAIN: ONE_BROKEN, HEIR: CONTRACT % "", ONE: impl("OneCalcTest", "half"), TWO: impl("TwoCalcTest", "other")},
      {MAIN: ALL_FIXED, HEIR: CONTRACT % C_HALVES, TWO: impl("TwoCalcTest", "other", "    // touched\n")})
# a mid class (untouched) of Two declares the test's name as a helper: JUnit 5 runs the base test anyway
MIDH = J5 + "abstract class MidCalcTest extends AbstractCalcTest {\n    static int halves(int n) { return n; }\n}\n"
shape("r6-mid-helper", {MAIN: ONE_BROKEN, HEIR: CONTRACT % "", ONE: impl("OneCalcTest", "half"), MID: MIDH,
                        TWO: J5 + "class TwoCalcTest extends MidCalcTest {\n    int half(int n) { return Calc.other(n); }\n}\n"},
      {MAIN: ALL_FIXED, HEIR: CONTRACT % C_HALVES})
# One is sensitive only by a nested test of the same plain name in the abstract class
shape("r6-nested-same-name", {MAIN: ONE_BROKEN, HEIR: (NC % "").replace("    boolean on()", "    @Test void top() { }\n    boolean on()"), ONE: impl("OneCalcTest", "half"), TWO: impl("TwoCalcTest", "other")},
      {MAIN: ALL_FIXED, HEIR: (NC % NH).replace("    boolean on()", "    @Test void top() { }\n    @Test void halves() { assertTrue(true); }\n    boolean on()")})
# runs 3, flaky in One
shape("r6-flaky-other", {MAIN: ONE_BROKEN, HEIR: CONTRACT % "", ONE: impl("OneCalcTest", "half"), TWO: impl("TwoCalcTest", "other")},
      {MAIN: ALL_FIXED, HEIR: CONTRACT % "    @Test void halves() { assertEquals(2, half(4)); assertTrue(!getClass().getSimpleName().startsWith(\"One\") || Math.random() < 0.7); }\n"},
      runs="3")


# --- Round 3: names that cannot be passed to Maven, stray and huge class files, a linked target folder, JUnit 4 shadowing
A, B = t("ACalcTest"), t("BCalcTest")
NP = J5 + "abstract class AbstractCalcTest {\n    @Nested class InnerTest {\n        @Test void zero() { assertEquals(0, Calc.half(0)); }\n%s    }\n}\n"
PH = "        @Test void halves() { assertEquals(2, Calc.half(4)); }\n"
RLO = "\u202e"
shape("h-bidi-heir", {MAIN: BROKEN, HEIR: HEIR_BASE % "", t("A" + RLO + "CalcTest"): sub("A" + RLO + "CalcTest"), B: sub("BCalcTest")},
      {MAIN: FIXED, HEIR: HEIR_BASE % HALVES})
shape("h-nel-heir", {MAIN: BROKEN, HEIR: HEIR_BASE % "", t("A\u0085CalcTest"): sub("A\u0085CalcTest"), B: sub("BCalcTest")},
      {MAIN: FIXED, HEIR: HEIR_BASE % HALVES})
stray = {"target/test-classes/demo/B" + RLO + "\u2028CalcTest.class": b"junk\n", t("B" + RLO + "CalcTest"): "package demo;\nclass BxHelper {}\n",
         "target/test-classes/demo/B" + RLO + "CalcTest.class": b"\xca\xfe\xba\xbe junk\n"}
shape("h-garbage-class-bidi", {MAIN: BROKEN, HEIR: HEIR_BASE % "", A: sub("ACalcTest")}, {MAIN: FIXED, HEIR: HEIR_BASE % HALVES, **stray},
      ignore="target/surefire-reports/\n")
big = {"target/test-classes/demo/BCalcTest.class": b"\xca\xfe\xba\xbe" + b"\0" * (17 << 20), t("BCalcTest"): "package demo;\nclass BxHelper2 {}\n"}
shape("h-huge-class", {MAIN: BROKEN, HEIR: HEIR_BASE % "", A: sub("ACalcTest")}, {MAIN: FIXED, HEIR: HEIR_BASE % HALVES, **big},
      ignore="target/surefire-reports/\n")
def link_target(d):
    import os as _o
    (d / "elsewhere").mkdir()
    _o.symlink("elsewhere", d / "target")
shape("h-target-link", {MAIN: BROKEN, HEIR: HEIR_BASE % "", A: sub("ACalcTest")}, {MAIN: FIXED, HEIR: HEIR_BASE % HALVES},
      ignore="target\nelsewhere/\n", pre=link_target)

# rule 6, JUnit 4, an untouched class between declares the test's name: JUnit 4 runs it in Two
j4 = "package demo;\nimport org.junit.Test;\nimport static org.junit.Assert.*;\n"
J4ABS = j4 + "public abstract class AbstractCalcTest {\n    protected abstract int half(int n);\n    @Test public void zero() { assertEquals(0, half(0)); }\n%s}\n"
MID = t("MidCalcTest")
shape("r6-junit4-mid-shadow", {MAIN: ONE_BROKEN, HEIR: J4ABS % "", t("OneCalcTest"): j4 + "public class OneCalcTest extends AbstractCalcTest {\n    protected int half(int n) { return Calc.other(n); }\n}\n",
                               MID: j4 + "public abstract class MidCalcTest extends AbstractCalcTest {\n    public void halves() { assertEquals(2, Calc.half(4)); }\n}\n",
                               t("TwoCalcTest"): j4 + "public class TwoCalcTest extends MidCalcTest {\n    protected int half(int n) { return Calc.other(n); }\n}\n"},
      {MAIN: ALL_FIXED, HEIR: J4ABS % "    @Test public void halves() { }\n"})
# rule 6, same shape with JUnit 5 (no shadowing): the mid class's helper of the name withholds the note (stricter, documented)
shape("r6-junit4-no-mid", {MAIN: ONE_BROKEN, HEIR: J4ABS % "", t("OneCalcTest"): j4 + "public class OneCalcTest extends AbstractCalcTest {\n    protected int half(int n) { return Calc.half(n); }\n}\n",
                           t("TwoCalcTest"): j4 + "public class TwoCalcTest extends AbstractCalcTest {\n    protected int half(int n) { return Calc.other(n); }\n}\n"},
      {MAIN: ALL_FIXED, HEIR: J4ABS % "    @Test public void halves() { assertEquals(2, half(4)); }\n"})

# abstract file moved to a sub-package, heir edited to follow
MOVED = "src/test/java/demo/sub/AbstractCalcTest.java"
MOVED_T = "package demo.sub;\nimport demo.Calc;\n" + J5.split("\n", 1)[1] + "public abstract class AbstractCalcTest {\n    @Nested class InnerTest {\n        @Test void zero() { assertEquals(0, Calc.half(0)); }\n%s    }\n}\n"
shape("abs-moved", {MAIN: FIXED, HEIR: NP % PH, A: sub("ACalcTest")},
      {HEIR: None, MOVED: MOVED_T % PH, A: J5 + "class ACalcTest extends demo.sub.AbstractCalcTest {}\n"})
shape("abs-moved-dropped", {MAIN: FIXED, HEIR: NP % PH, A: sub("ACalcTest")},
      {HEIR: None, MOVED: MOVED_T % "", A: J5 + "class ACalcTest extends demo.sub.AbstractCalcTest {}\n"})
# a heir that has its own tests, nested idle test, two runs, plus --since? (plain)
shape("n-heir-own-idle-runs2", {MAIN: BROKEN, HEIR: NP % "", A: sub("ACalcTest", "    @Test void own() { assertTrue(true); }\n"), B: sub("BCalcTest")},
      {MAIN: FIXED, HEIR: NP % "        @Test void idle() { assertTrue(true); }\n"}, runs="2")
# the abstract file beside a concrete file whose new test does not compile on the before side (runs alone)
shape("n-beside-new-api", {MAIN: FIXED, HEIR: NP % "", A: sub("ACalcTest")},
      {MAIN: FIXED[:-2] + "    public static int twice(int n) { return n * 2; }\n}\n", HEIR: NP % "        @Test void idle() { assertTrue(true); }\n",
       TEST: j5("    @Test void twice() { assertEquals(4, Calc.twice(2)); }\n")})
shape("n-beside-new-api-fail", {MAIN: FIXED, HEIR: NP % "", A: sub("ACalcTest")},
      {MAIN: FIXED[:-2] + "    public static int twice(int n) { return n * 2; }\n}\n", HEIR: NP % "        @Test void bad() { assertEquals(3, Calc.half(4)); }\n",
       TEST: j5("    @Test void twice() { assertEquals(4, Calc.twice(2)); }\n")})


# --- Round 3: a class made abstract while a class extends it
A = t("ACalcTest")
IDLE = "        @Test void idle() { assertTrue(true); }\n"
CN = J5 + "%sclass CalcTest {\n    @Nested class InnerTest {\n        @Test void four() { assertEquals(2, Calc.half(4)); }\n%s    }\n}\n"
HEIRA = J5 + "class ACalcTest extends CalcTest {}\n"
shape("made-abstract-nested-idle-fixed", {MAIN: FIXED, TEST: CN % ("", ""), A: HEIRA}, {TEST: CN % ("abstract ", IDLE)})
shape("made-abstract-nested-idle-fixed-code", {MAIN: BROKEN, TEST: (CN % ("", "")).replace("2, Calc.half(4)", "0, Calc.half(0)"), A: HEIRA},
      {MAIN: FIXED, TEST: (CN % ("abstract ", "        @Test void idle() { assertEquals(0, Calc.half(0)); }\n")).replace("2, Calc.half(4)", "0, Calc.half(0)")})
# a concrete class (not changed) with a nested class, extended by another class: only to compare main and the commit on a concrete file
shape("concrete-nested-heir-idle", {MAIN: BROKEN, TEST: CN % ("", ""), A: HEIRA}, {MAIN: FIXED, TEST: CN % ("", IDLE)})
# nested idle test, skipped in one heir and passing in the other
NC = J5 + "abstract class AbstractCalcTest {\n    boolean on() { return true; }\n    @Nested class InnerTest {\n        @Test void zero() { assertEquals(0, Calc.half(0)); }\n%s    }\n}\n"
SK = "        @Test void idle() { assumeTrue(on()); assertTrue(true); }\n"
shape("nskip-idle", {MAIN: BROKEN, HEIR: NC % "", A: sub("ACalcTest"), t("BCalcTest"): sub("BCalcTest", "    boolean on() { return false; }\n")},
      {MAIN: FIXED, HEIR: NC % SK})
shape("c-skip-idle", {MAIN: BROKEN, TEST: j5(ZERO)}, {MAIN: FIXED, TEST: j5(ZERO + "    @Test void idle() { assumeTrue(false); assertTrue(true); }\n")})


# --- Round 4: copies of @Nested cases, runs alone, set-up that aborts
A, B = t("ACalcTest"), t("BCalcTest")
IDLE = "        @Test void idle() { assertTrue(true); }\n"
# a concrete class with a nested test that runs in each heir; the heir changes what the nested test sees
CX = J5 + "%sclass CalcTest {\n    int n() { return 0; }\n%s    @Nested class InnerTest {\n        @Test void t() { assertEquals(n() / 2, Calc.half(n())); }\n%s    }\n}\n"
OWN = "    @Test void own() { assertEquals(0, Calc.half(0)); }\n"
HEIR4 = J5 + "class ACalcTest extends CalcTest {\n    int n() { return 4; }\n}\n"
# made abstract; the heir's copy of the nested test fails as it was (the code was broken)
shape("ma-copy-fails-old", {MAIN: BROKEN, TEST: CX % ("", OWN, ""), A: HEIR4}, {MAIN: FIXED, TEST: CX % ("abstract ", OWN, "")})
shape("ma-copy-fails-old-nested-only", {MAIN: BROKEN, TEST: CX % ("", "", ""), A: HEIR4}, {MAIN: FIXED, TEST: CX % ("abstract ", "", "")})
shape("ma-copy-fails-old-idle", {MAIN: BROKEN, TEST: CX % ("", "", ""), A: HEIR4}, {MAIN: FIXED, TEST: CX % ("abstract ", "", IDLE)})
# the same with the tests only (code fixed on both sides): the heir's copy fails as it was because the heir's n() is odd
HEIR3 = J5 + "class ACalcTest extends CalcTest {\n    int n() { return 3; }\n}\n"
shape("ma-copy-fails-always", {MAIN: FIXED, TEST: CX % ("", "", ""), A: HEIR3}, {TEST: CX % ("abstract ", "", "")})
# made abstract; the heir's copy is skipped as it was
CS = J5 + "%sclass CalcTest {\n    boolean on() { return true; }\n    @Nested class InnerTest {\n        @Test void t() { assumeTrue(on()); assertEquals(0, Calc.half(0)); }\n%s    }\n}\n"
HEIRS = J5 + "class ACalcTest extends CalcTest {\n    boolean on() { return false; }\n}\n"
shape("ma-copy-skipped-old", {MAIN: FIXED, TEST: CS % ("", ""), A: HEIRS}, {TEST: CS % ("abstract ", "")})
shape("ma-copy-skipped-old-idle", {MAIN: BROKEN, TEST: CS % ("", ""), A: HEIRS}, {MAIN: FIXED, TEST: CS % ("abstract ", IDLE)})
# made abstract and moved to another package, the heir edited to follow
CN = J5 + "%sclass CalcTest {\n    @Nested class InnerTest {\n        @Test void four() { assertEquals(2, Calc.half(4)); }\n%s    }\n}\n"
SUBT = "src/test/java/demo/sub/CalcTest.java"
SUB = "package demo.sub;\nimport demo.Calc;\n" + J5.split("\n", 1)[1] + "public %sclass CalcTest {\n    @Nested public class InnerTest {\n        @Test void four() { assertEquals(2, Calc.half(4)); }\n%s    }\n}\n"
shape("ma-moved-idle", {MAIN: BROKEN, TEST: CN % ("", ""), A: J5 + "class ACalcTest extends CalcTest {}\n"},
      {MAIN: FIXED, TEST: None, SUBT: SUB % ("abstract ", IDLE), A: J5 + "class ACalcTest extends demo.sub.CalcTest {}\n"})
shape("ma-moved-removed", {MAIN: FIXED, TEST: CN % ("", "        @Test void keep() { assertTrue(true); }\n"), A: J5 + "class ACalcTest extends CalcTest {}\n"},
      {TEST: None, SUBT: SUB % ("abstract ", ""), A: J5 + "class ACalcTest extends demo.sub.CalcTest {}\n"})
shape("ma-moved-heir-untouched", {MAIN: BROKEN, TEST: CN % ("", ""), A: J5 + "class ACalcTest extends demo.sub.CalcTest {}\n", SUBT: SUB % ("", "")},
      {MAIN: FIXED, SUBT: None, "src/test/java/demo/sub2/CalcTest.java": (SUB % ("abstract ", IDLE)).replace("package demo.sub;", "package demo.sub2;"),
       A: J5 + "class ACalcTest extends demo.sub2.CalcTest {}\n"})
# made abstract, a heir with its own test of the nested name and a top-level test of the same name as the nested one
CT = J5 + "%sclass CalcTest {\n    @Test void four() { assertEquals(2, Calc.half(4)); }\n    @Nested class InnerTest {\n        @Test void four() { assertEquals(2, Calc.half(4)); }\n%s    }\n}\n"
shape("ma-same-name-top-nested", {MAIN: BROKEN, TEST: CT % ("", ""), A: J5 + "class ACalcTest extends CalcTest {}\n"},
      {MAIN: FIXED, TEST: CT % ("abstract ", IDLE)})
# abstract on both sides: a test factory and a parameterized test with a fixed display name, two heirs
NF = J5 + "import java.util.stream.*;\nabstract class AbstractCalcTest {\n    @Nested class InnerTest {\n        @Test void zero() { assertEquals(0, Calc.half(0)); }\n%s    }\n}\n"
FACT = "        @TestFactory Stream<DynamicTest> dyn() { return Stream.of(DynamicTest.dynamicTest(\"d1\", () -> assertEquals(2, Calc.half(4))), DynamicTest.dynamicTest(\"d2\", () -> assertTrue(true))); }\n"
shape("n-factory-two", {MAIN: BROKEN, HEIR: NF % "", A: sub("ACalcTest"), B: sub("BCalcTest")}, {MAIN: FIXED, HEIR: NF % FACT})
SAMEROW = "        @ParameterizedTest(name = \"row\") @ValueSource(ints = {4, 8}) void even(int n) { assertEquals(n, Calc.half(n) * 2); }\n"
shape("n-same-row-name", {MAIN: BROKEN, HEIR: NF % "", A: sub("ACalcTest"), B: sub("BCalcTest")}, {MAIN: FIXED, HEIR: NF % SAMEROW},
      pom=POM % ('<configuration><statelessTestsetReporter implementation="org.apache.maven.plugin.surefire.extensions.junit5.JUnit5Xml30StatelessReporter">'
                 '<usePhrasedTestCaseMethodName>true</usePhrasedTestCaseMethodName></statelessTestsetReporter></configuration>'))
# copies with mixed results: fails before in one heir, fails after in the other
NC = J5 + "abstract class AbstractCalcTest {\n    abstract int half(int n);\n    @Nested class InnerTest {\n        @Test void zero() { assertEquals(0, half(0)); }\n%s    }\n}\n"
NH = "        @Test void halves() { assertEquals(2, half(4)); }\n"
shape("n-mixed-swap", {MAIN: ONE_FIXED, HEIR: NC % "", t("OneCalcTest"): impl("OneCalcTest", "half"), t("TwoCalcTest"): impl("TwoCalcTest", "other")},
      {MAIN: calc("    public static int half(int n) { return n / 3; }\n    public static int other(int n) { return n / 2; }\n"), HEIR: NC % NH})
# a heir whose @BeforeAll aborts by an assumption after the change (its report has no case)
NBA = J5 + "abstract class AbstractCalcTest {\n%s    @Test void zero() { assertEquals(0, Calc.half(0)); }\n}\n"
shape("h-beforeall-assume", {MAIN: BROKEN, HEIR: NBA % "", A: sub("ACalcTest"), B: sub("BCalcTest")},
      {MAIN: FIXED, HEIR: NBA % "    @BeforeAll static void up() { assumeTrue(false); }\n    @Test void halves() { assertEquals(2, Calc.half(4)); }\n"})
# a concrete edited file whose class is aborted by @BeforeAll assumption as it was, beside a failing file in the same call
C1 = J5 + "class CalcTest {\n%s    @Test void zero() { assertEquals(0, Calc.half(0)); }\n%s}\n"
shape("c-beforeall-assume-old", {MAIN: BROKEN, TEST: C1 % ("    @BeforeAll static void up() { assumeTrue(false); }\n", ""), t("OtherTest"): j5(ZERO, cls="OtherTest")},
      {MAIN: FIXED, TEST: C1 % ("", "    @Test void idle() { assertTrue(true); }\n"), t("OtherTest"): j5(ZERO + "    @Test void bad() { assertEquals(3, Calc.half(4)); }\n", cls="OtherTest")})
# two changed abstract files, one extending the other, each with a @Nested class of the same simple name
TOPN = J5 + "abstract class AbstractCalcTest {\n    @Nested class InnerTest {\n        @Test void zero() { assertEquals(0, Calc.half(0)); }\n%s    }\n}\n"
MIDN = J5 + "abstract class MidCalcTest extends AbstractCalcTest {\n    @Nested class InnerTest {\n        @Test void m() { assertEquals(0, Calc.half(1)); }\n%s    }\n}\n"
shape("n-two-same-inner-idle", {MAIN: BROKEN, HEIR: TOPN % "", t("MidCalcTest"): MIDN % "", A: sub("ACalcTest", extends="MidCalcTest")},
      {MAIN: FIXED, HEIR: TOPN % "        @Test void halves() { assertEquals(2, Calc.half(4)); }\n", t("MidCalcTest"): MIDN % IDLE})
shape("n-two-same-inner-fails", {MAIN: BROKEN, HEIR: TOPN % "", t("MidCalcTest"): MIDN % "", A: sub("ACalcTest", extends="MidCalcTest")},
      {MAIN: FIXED, HEIR: TOPN % "        @Test void halves() { assertEquals(2, Calc.half(4)); }\n", t("MidCalcTest"): MIDN % "        @Test void bad() { assertEquals(3, Calc.half(4)); }\n"})
# made concrete, nested idle, a heir that keeps extending it
shape("made-concrete-heir", {MAIN: BROKEN, HEIR: TOPN % "", A: sub("ACalcTest")}, {MAIN: FIXED, HEIR: (TOPN % IDLE).replace("abstract class", "class")})
# abstract file deleted, its heir edited to extend nothing; idle nested test written into the heir
shape("abs-deleted-heir-own-idle", {MAIN: BROKEN, HEIR: TOPN % "", A: sub("ACalcTest")},
      {MAIN: FIXED, HEIR: None, A: J5 + "class ACalcTest {\n    @Nested class InnerTest {\n        @Test void zero() { assertEquals(0, Calc.half(0)); }\n" + IDLE + "    }\n}\n"})
# made abstract, idle nested test, three runs
CN3 = J5 + "%sclass CalcTest {\n    @Nested class InnerTest {\n        @Test void four() { assertEquals(2, Calc.half(4)); }\n%s    }\n}\n"
shape("ma-idle-runs3", {MAIN: FIXED, TEST: CN3 % ("", ""), A: J5 + "class ACalcTest extends CalcTest {}\n"}, {TEST: CN3 % ("abstract ", IDLE)}, runs="3")
# two nested classes, each with a new test of one method name: one notices the change, the other does not
TWO_N = J5 + "abstract class AbstractCalcTest {\n    @Nested class AInnerTest {\n        @Test void zero() { assertEquals(0, Calc.half(0)); }\n%s    }\n    @Nested class BInnerTest {\n        @Test void zero() { assertEquals(0, Calc.half(0)); }\n%s    }\n}\n"
shape("n-two-nested-same-method", {MAIN: BROKEN, HEIR: TWO_N % ("", ""), A: sub("ACalcTest"), B: sub("BCalcTest")},
      {MAIN: FIXED, HEIR: TWO_N % ("        @Test void t() { assertEquals(2, Calc.half(4)); }\n", "        @Test void t() { assertTrue(true); }\n")})
# a concrete file beside an abstract file that does not compile before the change: with 7 heirs the files to run alone are more than 8
TWICE = FIXED[:-2] + "    public static int twice(int n) { return n * 2; }\n}\n"
SEVEN = {t("H%dCalcTest" % i): sub("H%dCalcTest" % i) for i in range(1, 8)}
shape("alone-cap-7-heirs", {MAIN: FIXED, HEIR: HEIR_BASE % "", TEST: j5(ZERO), **SEVEN},
      {MAIN: TWICE, HEIR: HEIR_BASE % "    @Test void twice() { assertEquals(4, Calc.twice(2)); }\n", TEST: j5(ZERO + "    @Test void idle() { assertTrue(true); }\n")})
SIX = {t("H%dCalcTest" % i): sub("H%dCalcTest" % i) for i in range(1, 7)}
shape("alone-cap-6-heirs", {MAIN: FIXED, HEIR: HEIR_BASE % "", TEST: j5(ZERO), **SIX},
      {MAIN: TWICE, HEIR: HEIR_BASE % "    @Test void twice() { assertEquals(4, Calc.twice(2)); }\n", TEST: j5(ZERO + "    @Test void idle() { assertTrue(true); }\n")})


# --- Round 5: class files the repository holds, a relocated build folder, the files run alone
A, B = t("ACalcTest"), t("BCalcTest")
IDLE = "        @Test void idle() { assertTrue(true); }\n"
TWICE = FIXED[:-2] + "    public static int twice(int n) { return n * 2; }\n}\n"
CN = J5 + "%sclass CalcTest {\n    @Nested class InnerTest {\n        @Test void four() { assertEquals(2, Calc.half(4)); }\n%s    }\n}\n"
HEIRA = J5 + "class ACalcTest extends CalcTest {}\n"
FAKE = {"target/test-classes/demo/CalcTest.class": class_head("demo/CalcTest", "java/lang/Object", 0x0421),
        "target/test-classes/demo/ACalcTest.class": class_head("demo/ACalcTest", "demo/CalcTest", 0x0020)}
RELOC = POM.replace("<build><plugins>", "<build><testOutputDirectory>out/test-classes</testOutputDirectory><plugins>") % ""
IGN = "out/\ntarget/classes/\ntarget/surefire-reports/\ntarget/maven-status/\ntarget/generated-test-sources/\ntarget/generated-sources/\ntarget/maven-archiver/\n"

# --- point 1: a committed class file under target/ claims the class was abstract as it was; the build compiles elsewhere
shape("f-reloc-ma-nested", {MAIN: FIXED, TEST: CN % ("", ""), A: HEIRA, **FAKE}, {TEST: CN % ("abstract ", "")}, pom=RELOC, ignore=IGN)
shape("f-reloc-ma-nested-code", {MAIN: BROKEN, TEST: CN % ("", ""), A: HEIRA, **FAKE}, {MAIN: FIXED, TEST: CN % ("abstract ", "")}, pom=RELOC, ignore=IGN)
CO = J5 + "%sclass CalcTest {\n    @Test void four() { assertEquals(2, Calc.half(4)); }\n}\n"
shape("f-reloc-ma-own", {MAIN: FIXED, TEST: CO % "", A: HEIRA, **FAKE}, {TEST: CO % "abstract "}, pom=RELOC, ignore=IGN)
# the same with the default build folder: the committed class files are in the folder Maven compiles to
shape("f-default-ma-nested", {MAIN: FIXED, TEST: CN % ("", ""), A: HEIRA, **FAKE}, {TEST: CN % ("abstract ", "")},
      ignore="target/classes/\ntarget/surefire-reports/\ntarget/maven-status/\n")
# control without fakes (main's shape)
shape("f-control-ma-nested", {MAIN: FIXED, TEST: CN % ("", ""), A: HEIRA}, {TEST: CN % ("abstract ", "")})
# abstract as it was for real, but the heir is only found through a committed fake (the real class does not extend it)
ABSN = J5 + "abstract class AbstractCalcTest {\n    @Nested class InnerTest {\n        @Test void zero() { assertEquals(0, Calc.half(0)); }\n%s    }\n}\n"
FAKE2 = {"target/test-classes/demo/AbstractCalcTest.class": class_head("demo/AbstractCalcTest", "java/lang/Object", 0x0420),
         "target/test-classes/demo/ACalcTest.class": class_head("demo/ACalcTest", "demo/AbstractCalcTest", 0x0020)}
shape("f-reloc-fake-heir-bad", {MAIN: BROKEN, HEIR: ABSN % "", A: J5 + "class ACalcTest {\n    @Test void a() { assertTrue(true); }\n}\n", **FAKE2},
      {MAIN: FIXED, HEIR: ABSN % "        @Test void bad() { assertEquals(3, Calc.half(4)); }\n"}, pom=RELOC, ignore=IGN)

# --- point 1: as it was not abstract in other ways
# as it was an interface with a default test method; now an abstract class
IFACE = J5 + "interface CalcTest {\n    @Test default void four() { assertEquals(2, Calc.half(4)); }\n}\n"
shape("p1-was-interface", {MAIN: FIXED, TEST: IFACE, A: J5 + "class ACalcTest implements CalcTest {}\n"},
      {TEST: CO % "abstract ", A: HEIRA})
# as it was the file held another top-level class only (CalcTest.class did not exist)
shape("p1-was-other-class", {MAIN: FIXED, TEST: J5 + "class OtherHolder {\n    @Test void four() { assertEquals(2, Calc.half(4)); }\n}\n"},
      {TEST: CN % ("abstract ", IDLE), A: HEIRA})
# as it was did not compile (the base itself is broken in the test folder): as main
shape("p1-was-broken", {MAIN: FIXED, TEST: CN % ("", "        @Test void x() { nope(); }\n"), A: HEIRA}, {TEST: CN % ("abstract ", IDLE)})
# as it was abstract in another package: moved without changed lines (a pure move) to a new folder; heir edited
SUBT = "src/test/java/demo/sub/CalcTest.java"
SUBA = "package demo.sub;\nimport demo.Calc;\n" + J5.split("\n", 1)[1] + "public abstract class CalcTest {\n    @Nested public class InnerTest {\n        @Test void four() { assertEquals(2, Calc.half(4)); }\n%s    }\n}\n"
# an enum named like a test, made into an abstract class
shape("p1-was-enum", {MAIN: FIXED, TEST: J5 + "enum CalcTest { X; }\n"}, {TEST: CN % ("abstract ", IDLE), A: HEIRA})
# made abstract AND the old abstract nested proof: the file as it was abstract, made concrete then abstract again in one change -> that is abstract on both sides
# abstract as it was, made concrete and back: plain
# made abstract while a mid class (concrete as it was) sits between
MIDC = J5 + "class MidCalcTest extends CalcTest {}\n"
shape("p1-ma-mid", {MAIN: FIXED, TEST: CN % ("", ""), t("MidCalcTest"): MIDC, A: J5 + "class ACalcTest extends MidCalcTest {}\n"}, {TEST: CN % ("abstract ", "")})
# made abstract; heir changed too, so the heir is a file of the change
shape("p1-ma-heir-changed", {MAIN: FIXED, TEST: CN % ("", ""), A: HEIRA}, {TEST: CN % ("abstract ", ""), A: HEIRA + "// touched\n"})

# --- point 6: files run alone
NEWAPI = "    @Test void twice() { assertEquals(4, Calc.twice(2)); }\n"
ABS2 = J5 + "abstract class Abstract2CalcTest {\n" + ZERO + "%s}\n"
shape("u-two-units", {MAIN: FIXED, HEIR: HEIR_BASE % "", t("Abstract2CalcTest"): ABS2 % "", A: sub("ACalcTest"), B: sub("BCalcTest", extends="Abstract2CalcTest")},
      {MAIN: TWICE, HEIR: HEIR_BASE % NEWAPI, t("Abstract2CalcTest"): ABS2 % "    @Test void idle() { assertTrue(true); }\n    @Test void twice2() { assertEquals(4, Calc.twice(2)); }\n"})
shape("u-heir-in-change", {MAIN: FIXED, HEIR: HEIR_BASE % "", A: sub("ACalcTest"), B: sub("BCalcTest")},
      {MAIN: TWICE, HEIR: HEIR_BASE % NEWAPI, A: sub("ACalcTest", "    @Test void idle() { assertEquals(4, Calc.twice(2)); assertTrue(true); }\n")})
EIGHT = {t("C%dCalcTest" % i): j5(ZERO, cls="C%dCalcTest" % i) for i in range(1, 9)}
EIGHTX = {t("C%dCalcTest" % i): j5(ZERO + "    @Test void tw() { assertEquals(4, Calc.twice(2)); }\n", cls="C%dCalcTest" % i) for i in range(1, 9)}
shape("u-unit-plus-8", {MAIN: FIXED, HEIR: HEIR_BASE % "", A: sub("ACalcTest"), **EIGHT}, {MAIN: TWICE, HEIR: HEIR_BASE % NEWAPI, **EIGHTX})
SEVENC = {k: v for k, v in list(EIGHT.items())[:7]}
SEVENCX = {k: v for k, v in list(EIGHTX.items())[:7]}
shape("u-unit-plus-7", {MAIN: FIXED, HEIR: HEIR_BASE % "", A: sub("ACalcTest"), **SEVENC}, {MAIN: TWICE, HEIR: HEIR_BASE % NEWAPI, **SEVENCX})
ONEC = {k: v for k, v in list(EIGHT.items())[:1]}
ONECX = {k: v for k, v in list(EIGHTX.items())[:1]}
# one heir; a concrete idle file that passes only beside the abstract file (uses a helper the abstract file's new code makes)
shape("u-1-heir", {MAIN: FIXED, HEIR: HEIR_BASE % "", A: sub("ACalcTest"), **ONEC}, {MAIN: TWICE, HEIR: HEIR_BASE % NEWAPI, **ONECX})
TWENTY = {t("H%dCalcTest" % i): sub("H%dCalcTest" % i) for i in range(1, 21)}
shape("u-20-heirs", {MAIN: FIXED, HEIR: HEIR_BASE % "", **TWENTY, **ONEC}, {MAIN: TWICE, HEIR: HEIR_BASE % NEWAPI, **ONECX})
TWENTY1 = {t("H%dCalcTest" % i): sub("H%dCalcTest" % i) for i in range(1, 22)}
shape("u-21-heirs", {MAIN: FIXED, HEIR: HEIR_BASE % "", **TWENTY1, **ONEC}, {MAIN: TWICE, HEIR: HEIR_BASE % NEWAPI, **ONECX})
# a heir shared by two changed abstract files, one above the other
MIDA = J5 + "abstract class MidCalcTest extends AbstractCalcTest {\n    @Test void mid() { assertTrue(true); }\n%s}\n"
shape("u-shared-heir", {MAIN: FIXED, HEIR: HEIR_BASE % "", t("MidCalcTest"): MIDA % "", A: sub("ACalcTest", extends="MidCalcTest")},
      {MAIN: TWICE, HEIR: HEIR_BASE % NEWAPI, t("MidCalcTest"): MIDA % "    @Test void mtw() { assertEquals(4, Calc.twice(2)); }\n"})
# the mid one passes only beside the top one (it calls a helper the top one adds), idle
HELP = "    static int helper() { return Calc.twice(2); }\n"
shape("u-lonely-mid", {MAIN: FIXED, HEIR: HEIR_BASE % "", t("MidCalcTest"): MIDA % "", A: sub("ACalcTest", extends="MidCalcTest")},
      {MAIN: TWICE, HEIR: HEIR_BASE % HELP, t("MidCalcTest"): MIDA % "    @Test void idle2() { assertEquals(4, helper()); }\n"})
# the abstract file compiles before the change but its heir (a file of the change) does not, and the other way round
shape("u-abs-ok-heir-broken", {MAIN: FIXED, HEIR: HEIR_BASE % "", A: sub("ACalcTest"), **ONEC},
      {MAIN: TWICE, HEIR: HEIR_BASE % "    @Test void idle() { assertTrue(true); }\n", A: sub("ACalcTest", "    @Test void tw() { assertEquals(4, Calc.twice(2)); }\n"), **ONECX})
shape("u-abs-broken-heir-ok", {MAIN: FIXED, HEIR: HEIR_BASE % "", A: sub("ACalcTest"), **ONEC},
      {MAIN: TWICE, HEIR: HEIR_BASE % NEWAPI, A: sub("ACalcTest", "    @Test void idle() { assertTrue(true); }\n"), **ONECX})
shape("u-two-units-runs3", {MAIN: FIXED, HEIR: HEIR_BASE % "", t("Abstract2CalcTest"): ABS2 % "", A: sub("ACalcTest"), B: sub("BCalcTest", extends="Abstract2CalcTest")},
      {MAIN: TWICE, HEIR: HEIR_BASE % NEWAPI, t("Abstract2CalcTest"): ABS2 % "    @Test void idle() { assertTrue(true); }\n    @Test void twice2() { assertEquals(4, Calc.twice(2)); }\n"}, runs="3")
# a concrete idle test that passes only beside the changed abstract file (its heir)
shape("u-lonely-concrete", {MAIN: FIXED, HEIR: HEIR_BASE % "", A: sub("ACalcTest"), **ONEC},
      {MAIN: TWICE, HEIR: HEIR_BASE % (NEWAPI + "    static int h2() { return 4; }\n"),
       **{k: j5(ZERO + "    @Test void tw() { assertEquals(4, AbstractCalcTest.h2()); }\n", cls="C1CalcTest") for k in ONEC}})


# --- Round 5: a file of the change below a changed abstract file
A, B = t("ACalcTest"), t("BCalcTest")
IDLE = "        @Test void idle() { assertTrue(true); }\n"
NOTE = "    // a note\n"
CX = J5 + "%sclass CalcTest extends AbstractCalcTest {\n    @Nested class InnerTest {\n        @Test void four() { assertEquals(2, Calc.half(4)); }\n%s    }\n}\n"
CXO = J5 + "%sclass CalcTest extends AbstractCalcTest {\n    @Test void four() { assertEquals(2, Calc.half(4)); }\n%s}\n"
HEIRA = J5 + "class ACalcTest extends CalcTest {}\n"
TWICE = FIXED[:-2] + "    public static int twice(int n) { return n * 2; }\n}\n"
# made abstract below an abstract file the change edits; a class still extends it
shape("x-ma-under-abs", {MAIN: FIXED, HEIR: HEIR_BASE % "", TEST: CX % ("", ""), A: HEIRA}, {HEIR: HEIR_BASE % NOTE, TEST: CX % ("abstract ", "")})
shape("x-ma-under-abs-own", {MAIN: FIXED, HEIR: HEIR_BASE % "", TEST: CXO % ("", ""), A: HEIRA}, {HEIR: HEIR_BASE % NOTE, TEST: CXO % ("abstract ", "")})
shape("x-ma-under-abs-control", {MAIN: FIXED, HEIR: HEIR_BASE % "", TEST: CX % ("", ""), A: HEIRA}, {TEST: CX % ("abstract ", "")})
# a concrete file below an abstract file the change edits, with a class extending it: an idle nested test added
shape("x-concrete-nested-under-abs", {MAIN: FIXED, HEIR: HEIR_BASE % "", TEST: CX % ("", ""), A: HEIRA}, {HEIR: HEIR_BASE % NOTE, TEST: CX % ("", IDLE)})
shape("x-concrete-nested-under-abs-control", {MAIN: FIXED, HEIR: HEIR_BASE % "", TEST: CX % ("", ""), A: HEIRA}, {TEST: CX % ("", IDLE)})
# the same where the nested test fails after the change in the subclass only
CXN = J5 + "class CalcTest extends AbstractCalcTest {\n    int n() { return 4; }\n    @Nested class InnerTest {\n        @Test void four() { assertEquals(2, Calc.half(4)); }\n%s    }\n}\n"
shape("x-concrete-nested-fails-in-sub", {MAIN: FIXED, HEIR: HEIR_BASE % "", TEST: CXN % "", A: J5 + "class ACalcTest extends CalcTest {\n    int n() { return 3; }\n}\n"},
      {HEIR: HEIR_BASE % NOTE, TEST: CXN % "        @Test void odd() { assertEquals(n() / 2 * 2, n()); }\n"})
shape("x-concrete-nested-fails-in-sub-control", {MAIN: FIXED, HEIR: HEIR_BASE % "", TEST: CXN % "", A: J5 + "class ACalcTest extends CalcTest {\n    int n() { return 3; }\n}\n"},
      {TEST: CXN % "        @Test void odd() { assertEquals(n() / 2 * 2, n()); }\n"})
# a concrete changed file whose nested test was removed, below a changed abstract file, still run in its subclass
shape("x-concrete-nested-removed-under-abs", {MAIN: FIXED, HEIR: HEIR_BASE % "", TEST: CX % ("", "        @Test void keep() { assertTrue(true); }\n"), A: HEIRA},
      {HEIR: HEIR_BASE % NOTE, TEST: CX % ("", "")})
# an untouched concrete class with a nested class sits between: a heir of a heir reports its nested tests
CM = J5 + "class MidCalcTest extends AbstractCalcTest {\n    @Nested class InnerTest {\n        @Test void m() { assertEquals(0, Calc.half(0)); }\n    }\n}\n"
shape("x-mid-concrete-nested", {MAIN: BROKEN, HEIR: HEIR_BASE % "", t("MidCalcTest"): CM, A: J5 + "class ACalcTest extends MidCalcTest {}\n"},
      {MAIN: FIXED, HEIR: HEIR_BASE % "    @Test void halves() { assertEquals(2, Calc.half(4)); }\n"})
# a made-abstract file in the same Maven call as an abstract file of the change whose heir extends the made-abstract one through a mid class
shape("x-ma-sibling", {MAIN: FIXED, HEIR: HEIR_BASE % "", TEST: J5 + "class CalcTest {\n    @Nested class InnerTest {\n        @Test void four() { assertEquals(2, Calc.half(4)); }\n    }\n}\n",
                        A: J5 + "class ACalcTest extends AbstractCalcTest {\n    @Nested class X { }\n}\n", B: J5 + "class BCalcTest extends CalcTest {}\n"},
      {HEIR: HEIR_BASE % NOTE, TEST: J5 + "abstract class CalcTest {\n    @Nested class InnerTest {\n        @Test void four() { assertEquals(2, Calc.half(4)); }\n    }\n}\n"})


# --- Round 5: made abstract below a changed abstract file, more
shape("x-ma-under-abs-runs3", {MAIN: FIXED, HEIR: HEIR_BASE % "", TEST: CX % ("", ""), A: HEIRA}, {HEIR: HEIR_BASE % NOTE, TEST: CX % ("abstract ", "")}, runs="3")
shape("x-ma-under-abs-idle", {MAIN: FIXED, HEIR: HEIR_BASE % "", TEST: CX % ("", ""), A: HEIRA}, {HEIR: HEIR_BASE % NOTE, TEST: CX % ("abstract ", IDLE)})
shape("x-ma-under-abs-code", {MAIN: BROKEN, HEIR: HEIR_BASE % "", TEST: CX % ("", ""), A: HEIRA}, {MAIN: FIXED, HEIR: HEIR_BASE % NOTE, TEST: CX % ("abstract ", "")})
shape("x-ma-under-abs-code-runs3", {MAIN: BROKEN, HEIR: HEIR_BASE % "", TEST: CX % ("", ""), A: HEIRA}, {MAIN: FIXED, HEIR: HEIR_BASE % NOTE, TEST: CX % ("abstract ", "")}, runs="3")
# the heir of the made-abstract file is also a file of the change
shape("x-ma-under-abs-heir-changed", {MAIN: FIXED, HEIR: HEIR_BASE % "", TEST: CX % ("", ""), A: HEIRA}, {HEIR: HEIR_BASE % NOTE, TEST: CX % ("abstract ", ""), A: HEIRA + "// t\n"})


# --- Round 2: a failing @Nested test of an abstract class, with the class that extends it in the change
INNER = J5 + "abstract class AbstractCalcTest {\n" + ZERO + "    @Nested class InnerTest {\n        @Test void inner() { assertEquals(0, Calc.half(1)); }\n%s    }\n}\n"
BAD = "        @Test void bad() { assertEquals(3, Calc.half(4)); }\n"
HEIR_A = J5 + "class ACalcTest extends AbstractCalcTest {\n%s}\n"
shape("n1", {MAIN: BROKEN, HEIR: INNER % "", A: HEIR_A % ""}, {MAIN: FIXED, HEIR: INNER % BAD, A: HEIR_A % "    // touched\n"})
TOP = J5 + "abstract class AbstractCalcTest {\n" + ZERO + "%s}\n"
MIDN = J5 + "abstract class MidCalcTest extends AbstractCalcTest {\n    @Nested class InnerTest {\n        @Test void inner() { assertEquals(0, Calc.half(1)); }\n%s    }\n}\n"
UNDER = J5 + "class ACalcTest extends MidCalcTest {\n%s}\n"
shape("nested-mid", {MAIN: BROKEN, HEIR: TOP % "", t("MidCalcTest"): MIDN % "", A: UNDER % ""},
      {MAIN: FIXED, HEIR: TOP % HALVES, t("MidCalcTest"): MIDN % BAD, A: UNDER % "    // touched\n"})


# --- The abstract shapes of tests/e2e/maven.py, named e2e-...
def _e2e(name, base, change, surefire="", runs="1", pom=None, ignore="target/\n"):
    shape("e2e-" + name, base, change, runs=runs, pom=pom or POM % surefire, ignore=ignore)


abstract_shapes(_e2e, lambda *a, **k: None, (), "    @Test public void zero() { assertEquals(0, Calc.half(0)); }\n")
qe_shapes(_e2e, lambda *a, **k: None)


# --- QE add-only round 1 (commit fc8e73d): new holes
# a folder outside every project of a shape, made when the shapes are read: a log of the Maven calls, and folders the links below lead to
QA = tempfile.mkdtemp(prefix="sdlc-gate-outside-")
os.makedirs(os.path.join(QA, "calls"))
os.makedirs(os.path.join(QA, "outside"))
os.makedirs(os.path.join(QA, "outside-src"))
with open(os.path.join(QA, "outside", "MARKER"), "w") as _f:
    _f.write("keep\n")
with open(os.path.join(QA, "outside-src", "CCalcTest.java"), "w") as _f:
    _f.write("package demo;\nclass CCalcTest extends AbstractCalcTest {}\n")
A, B = t("ACalcTest"), t("BCalcTest")
ONE, TWO = t("OneCalcTest"), t("TwoCalcTest")
IDLE_TOP = "    @Test void idle() { assertTrue(true); }\n"
# an abstract file moved to another package, its heir untouched (it finds the class by a wildcard import on both sides): pass A gives the
# abstract file two lines (moved, and reports no tests), so the one line pass B may replace is not its only line
ABS_PKG = ("package %s;\nimport demo.Calc;\nimport org.junit.jupiter.api.*;\nimport static org.junit.jupiter.api.Assertions.*;\n"
           "public abstract class AbstractCalcTest {\n    @Test public void zero() { assertEquals(0, Calc.half(0)); }\n%s}\n")
PLACE = {"src/test/java/demo/sub/Placeholder.java": "package demo.sub;\npublic class Placeholder {}\n"}
WILD = "package demo;\nimport demo.sub.*;\nimport org.junit.jupiter.api.*;\nimport static org.junit.jupiter.api.Assertions.*;\npublic class %s extends AbstractCalcTest {\n%s}\n"
shape("qa1-moved-abs-wildcard", {MAIN: FIXED, HEIR: ABS_PKG % ("demo", ""), A: WILD % ("ACalcTest", ""), **PLACE},
      {HEIR: None, "src/test/java/demo/sub/AbstractCalcTest.java": ABS_PKG % ("demo.sub", "")})
shape("qa1-moved-abs-wildcard-fix", {MAIN: BROKEN, HEIR: ABS_PKG % ("demo", ""), A: WILD % ("ACalcTest", ""), **PLACE, TEST: j5(ZERO)},
      {MAIN: FIXED, HEIR: None, "src/test/java/demo/sub/AbstractCalcTest.java": ABS_PKG % ("demo.sub", ""), TEST: j5(ZERO + HALVES)})
# the same move, where the heir has an own test that the fix makes pass (an old test of a file the change does not touch)
shape("qa1-moved-abs-wildcard-heir-old-fails", {MAIN: BROKEN, HEIR: ABS_PKG % ("demo", ""), A: WILD % ("ACalcTest", "    @Test public void own() { assertEquals(2, Calc.half(4)); }\n"), **PLACE},
      {MAIN: FIXED, HEIR: None, "src/test/java/demo/sub/AbstractCalcTest.java": ABS_PKG % ("demo.sub", "")})
# two new tests of one name (an overload): one idle, one that notices the change in One only
OVL = "    @Test void halves() { assertTrue(true); }\n    @Test void halves(TestInfo i) { assertEquals(2, half(4)); }\n"
shape("qa1-overload-same-name", {MAIN: ONE_BROKEN, HEIR: CONTRACT % "", ONE: impl("OneCalcTest", "half"), TWO: impl("TwoCalcTest", "other")},
      {MAIN: ALL_FIXED, HEIR: CONTRACT % OVL})
# control: the same two tests in a concrete edited file (pass A)
shape("qa1-overload-same-name-concrete", {MAIN: BROKEN, TEST: j5(ZERO)},
      {MAIN: FIXED, TEST: j5(ZERO + "    @Test void halves() { assertTrue(true); }\n    @Test void halves(TestInfo i) { assertEquals(2, Calc.half(4)); }\n")})
# two new tests of one display name, phrased reporter: one idle, one that notices the change in One only
PHRASED = POM % ('<configuration><statelessTestsetReporter implementation="org.apache.maven.plugin.surefire.extensions.junit5.JUnit5Xml30StatelessReporter">'
                 '<usePhrasedTestCaseMethodName>true</usePhrasedTestCaseMethodName></statelessTestsetReporter></configuration>')
DUPD = "    @Test @DisplayName(\"same\") void a() { assertTrue(true); }\n    @Test @DisplayName(\"same\") void b() { assertEquals(2, half(4)); }\n"
shape("qa1-dup-display", {MAIN: ONE_BROKEN, HEIR: CONTRACT % "", ONE: impl("OneCalcTest", "half"), TWO: impl("TwoCalcTest", "other")},
      {MAIN: ALL_FIXED, HEIR: CONTRACT % DUPD}, pom=PHRASED)
shape("qa1-dup-display-concrete", {MAIN: BROKEN, TEST: j5(ZERO)},
      {MAIN: FIXED, TEST: j5(ZERO + "    @Test @DisplayName(\"same\") void a() { assertTrue(true); }\n    @Test @DisplayName(\"same\") void b() { assertEquals(2, Calc.half(4)); }\n")}, pom=PHRASED)
# display name of the idle test equal to the method name of the sensitive one, phrased reporter
DSPN = "    @Test @DisplayName(\"halves()\") void a() { assertTrue(true); }\n    @Test void halves() { assertEquals(2, half(4)); }\n"
shape("qa1-display-equals-method", {MAIN: ONE_BROKEN, HEIR: CONTRACT % "", ONE: impl("OneCalcTest", "half"), TWO: impl("TwoCalcTest", "other")},
      {MAIN: ALL_FIXED, HEIR: CONTRACT % DSPN}, pom=PHRASED)
# Two overrides a helper the new test calls, so in Two the test checks nothing (no method of the test's name below the change)
HELP_BASE = J5 + "abstract class AbstractCalcTest {\n    abstract int half(int n);\n    int probe() { return half(4); }\n    @Test void zero() { assertEquals(0, half(0)); }\n%s}\n"
shape("qa1-helper-override", {MAIN: ONE_BROKEN, HEIR: HELP_BASE % "", ONE: impl("OneCalcTest", "half"), TWO: impl("TwoCalcTest", "half", "    int probe() { return 2; }\n")},
      {MAIN: ALL_FIXED, HEIR: HELP_BASE % "    @Test void halves() { assertEquals(2, probe()); }\n"})
# two heirs of the same simple name in two packages: the note names the other class by its simple name only
SAMEN = "package demo.%s;\nimport demo.*;\nimport org.junit.jupiter.api.*;\npublic class OneCalcTest extends demo.AbstractCalcTest {\n    protected int half(int n) { return Calc.%s(n); }\n}\n"
PCONTRACT = J5 + "public abstract class AbstractCalcTest {\n    protected abstract int half(int n);\n    @Test public void zero() { assertEquals(0, half(0)); }\n%s}\n"
shape("qa1-same-simple-name", {MAIN: ONE_BROKEN, HEIR: PCONTRACT % "", "src/test/java/demo/x/OneCalcTest.java": SAMEN % ("x", "half"),
                               "src/test/java/demo/y/OneCalcTest.java": SAMEN % ("y", "other")},
      {MAIN: ALL_FIXED, HEIR: PCONTRACT % "    @Test public void halves() { assertEquals(2, half(4)); }\n"})
# a failing pass-A line beside an abstract file with heirs: the build must fail as main does
shape("qa1-idle-concrete-beside-abs", {MAIN: BROKEN, HEIR: HEIR_BASE % "", A: sub("ACalcTest"), TEST: j5(ZERO)},
      {MAIN: FIXED, HEIR: HEIR_BASE % HALVES, TEST: j5(ZERO + IDLE_TOP)})
shape("qa1-removed-concrete-beside-abs", {MAIN: FIXED, HEIR: HEIR_BASE % "", A: sub("ACalcTest"), TEST: j5(ZERO + HALVES)},
      {HEIR: HEIR_BASE % HALVES.replace("halves", "h2"), TEST: j5(ZERO)})
# the abstract file's own pass-A line fails (it does not compile after the change)
shape("qa1-abs-does-not-compile", {MAIN: FIXED, HEIR: HEIR_BASE % "", A: sub("ACalcTest")}, {HEIR: HEIR_BASE % "    @Test void x() { nope(); }\n"})
# a heir that does not compile once the abstract file changes (the abstract adds an abstract method)
shape("qa1-heir-breaks", {MAIN: FIXED, HEIR: CONTRACT % "", ONE: impl("OneCalcTest", "half")},
      {HEIR: CONTRACT % "    abstract int more();\n    @Test void m() { assertEquals(1, more()); }\n"})
# reactor: the abstract file and its heirs in module core of a parent, a second module app
PARENT = ('<project xmlns="http://maven.apache.org/POM/4.0.0"><modelVersion>4.0.0</modelVersion><groupId>demo</groupId>'
          '<artifactId>parent</artifactId><version>1</version><packaging>pom</packaging><modules><module>core</module><module>app</module></modules></project>\n')
APP_POM = POM.replace("<artifactId>demo</artifactId>", "<artifactId>app</artifactId>") % ""
shape("qa1-reactor-abs", {"core/pom.xml": POM % "", "core/" + MAIN: BROKEN, "core/" + HEIR: HEIR_BASE % "", "core/" + A: sub("ACalcTest"),
                          "app/pom.xml": APP_POM, "app/" + TEST: j5("    @Test void zero() { assertEquals(0, 0); }\n")},
      {"core/" + MAIN: FIXED, "core/" + HEIR: HEIR_BASE % IDLE_TOP}, pom=PARENT)


# a repository with its own mvnw that logs each call (to compare the calls of main and of the build)
def mvnw(name):
    return {"mvnw": "#!/bin/sh\necho \"$PWD $*\" >> %s/calls/%s.log\nexec mvn \"$@\"\n" % (QA, name)}


shape("qa1-mvnw-calls", {MAIN: BROKEN, HEIR: HEIR_BASE % "", A: sub("ACalcTest"), B: sub("BCalcTest"), **mvnw("qa1-mvnw-calls")},
      {MAIN: FIXED, HEIR: HEIR_BASE % HALVES})
# many abstract files, each with three heirs, three runs: time and calls
MANY, MANYX = {}, {}
for i in range(1, 6):
    MANY[t("Abs%dCalcTest" % i)] = J5 + "abstract class Abs%dCalcTest {\n" % i + ZERO + "}\n"
    MANYX[t("Abs%dCalcTest" % i)] = J5 + "abstract class Abs%dCalcTest {\n" % i + ZERO + HALVES + "}\n"
    for j in range(1, 4):
        MANY[t("H%d%dCalcTest" % (i, j))] = sub("H%d%dCalcTest" % (i, j), extends="Abs%dCalcTest" % i)
shape("qa1-many-abstracts-runs3", {MAIN: BROKEN, **MANY, **mvnw("qa1-many-abstracts-runs3")}, {MAIN: FIXED, **MANYX}, runs="3")
# a forged heir: the repository holds a class file among its test resources; the build copies it into target/test-classes
FORGED = {"src/test/resources/demo/BCalcTest.class": class_head("demo/BCalcTest", "demo/AbstractCalcTest", 0x0021),
          B: "package demo;\nclass BxHolder {}\n"}
shape("qa1-forged-heir-resource", {MAIN: BROKEN, HEIR: HEIR_BASE % "", A: sub("ACalcTest"), **FORGED}, {MAIN: FIXED, HEIR: HEIR_BASE % HALVES})


# target/test-classes a link out of the checkout (target a real folder)
def link_test_classes(d):
    (d / "target").mkdir(exist_ok=True)
    os.symlink(QA + "/outside", d / "target" / "test-classes")


shape("qa1-test-classes-link-out", {MAIN: BROKEN, HEIR: HEIR_BASE % "", A: sub("ACalcTest")}, {MAIN: FIXED, HEIR: HEIR_BASE % HALVES},
      ignore="target/classes/\ntarget/surefire-reports/\ntarget/maven-status/\n", pre=link_test_classes)


# a link in the test sources to a folder outside that holds a heir source
def link_sources(d):
    os.symlink(QA + "/outside-src", d / "src" / "test" / "java" / "demo" / "ext")


shape("qa1-source-link-out", {MAIN: BROKEN, HEIR: HEIR_BASE % "", A: sub("ACalcTest")}, {MAIN: FIXED, HEIR: HEIR_BASE % HALVES}, pre=link_sources)
# heir has an own old test failing on the base code, the change only adds a comment to the abstract file
shape("qa1-heir-own-old-fixed", {MAIN: BROKEN, HEIR: HEIR_BASE % "", A: sub("ACalcTest", "    @Test void own() { assertEquals(2, Calc.half(4)); }\n")},
      {MAIN: FIXED, HEIR: HEIR_BASE % "    // a note\n"})
# control: the same in a concrete edited file (pass A): an old test failing on the base code, the file only gets a comment
shape("qa1-concrete-own-old-fixed", {MAIN: BROKEN, TEST: j5(ZERO + HALVES)}, {MAIN: FIXED, TEST: j5(ZERO + HALVES + "    // a note\n")})
# a heir whose own test takes long: the time pass B adds
shape("qa1-slow-heir", {MAIN: BROKEN, HEIR: HEIR_BASE % "", A: sub("ACalcTest", "    @Test void slow() throws Exception { Thread.sleep(20000); }\n")},
      {MAIN: FIXED, HEIR: HEIR_BASE % HALVES}, runs="3")
# a failing pass-A line (an idle new test) beside an abstract file whose one heir has an own test of 160 s: as a Stop hook (timeout 600 s in
# docs/09-check.md, one run), main blocks in seconds; the build runs the heir after, before, as it was and in the fourth run first
shape("qa1-stophook-slow-heir", {MAIN: BROKEN, HEIR: HEIR_BASE % "", A: sub("ACalcTest", "    @Test void slow() throws Exception { Thread.sleep(160000); }\n"), TEST: j5(ZERO)},
      {MAIN: FIXED, HEIR: HEIR_BASE % HALVES, TEST: j5(ZERO + IDLE_TOP)})
# abstract renamed an old test and added one: Two (other) passes both, One (half) is sensitive
shape("qa1-rename-plus-new", {MAIN: ONE_BROKEN, HEIR: CONTRACT % "    @Test void old1() { assertTrue(true); }\n", ONE: impl("OneCalcTest", "half"), TWO: impl("TwoCalcTest", "other")},
      {MAIN: ALL_FIXED, HEIR: CONTRACT % ("    @Test void idle2() { assertTrue(true); }\n" + C_HALVES)})
# JUnit 4: a new test skipped by an assumption in One; an idle new test
J4H = "package demo;\nimport org.junit.*;\nimport static org.junit.Assert.*;\n"
J4ABS = J4H + "public abstract class AbstractCalcTest {\n    protected abstract int half(int n);\n    protected boolean on() { return true; }\n    @Test public void zero() { assertEquals(0, half(0)); }\n%s}\n"
J4IMPL = J4H + "public class %s extends AbstractCalcTest {\n    protected int half(int n) { return Calc.%s(n); }\n%s}\n"
shape("qa1-junit4-assume-one", {MAIN: ONE_BROKEN, HEIR: J4ABS % "", ONE: J4IMPL % ("OneCalcTest", "half", ""), TWO: J4IMPL % ("TwoCalcTest", "other", "")},
      {MAIN: ALL_FIXED, HEIR: J4ABS % "    @Test public void halves() { Assume.assumeTrue(on()); assertEquals(2, half(4)); }\n    @Test public void idle() { }\n"})
# the file of the change is an interface with a default test (not followed): output must equal main
IFC = J5 + "interface ContractTest {\n    int half(int n);\n    @Test default void zero() { assertEquals(0, half(0)); }\n%s}\n"
shape("qa1-iface-changed", {MAIN: BROKEN, t("ContractTest"): IFC % "", ONE: J5 + "class OneCalcTest implements ContractTest {\n    public int half(int n) { return Calc.half(n); }\n}\n"},
      {MAIN: FIXED, t("ContractTest"): IFC % "    @Test default void halves() { assertEquals(2, half(4)); }\n"})
# a real compiled class file held among the test resources, whose test source declares another class: pass B runs it as a heir
# javac 21 of "package demo; class BCalcTest extends AbstractCalcTest {}"
FORGED_PLAIN = bytes.fromhex(
    "cafebabe00000041000d0a000200030700040c0005000601001564656d6f2f416273747261637443616c63546573740100063c696e69743e01000328295607000801000e64656d6f2f"
    "4243616c6354657374010004436f646501000f4c696e654e756d6265725461626c6501000a536f7572636546696c6501000e4243616c63546573742e6a617661002000070002000000"
    "000001000000050006000100090000001d00010001000000052ab70001b100000001000a000000060001000000020001000b00000002000c")
# javac 21 of "package demo; class BCalcTest extends AbstractCalcTest { int half(int n) { return Calc.half(n); } }"
FORGED_HALF = bytes.fromhex(
    "cafebabe0000004100130a000200030700040c0005000601001564656d6f2f416273747261637443616c63546573740100063c696e69743e0100032829560a0008000907000a0c000b"
    "000c01000964656d6f2f43616c6301000468616c660100042849294907000e01000e64656d6f2f4243616c6354657374010004436f646501000f4c696e654e756d6265725461626c65"
    "01000a536f7572636546696c6501000e4243616c63546573742e6a6176610020000d00020000000000020000000500060001000f0000001d00010001000000052ab70001b100000001"
    "0010000000060001000000020000000b000c0001000f0000001d00010002000000051bb80007ac0000000100100000000600010000000300010011000000020012")
shape("qa1-forged-heir-real", {MAIN: BROKEN, HEIR: HEIR_BASE % "", A: sub("ACalcTest"), B: "package demo;\nclass BxHolder {}\n",
                               "src/test/resources/demo/BCalcTest.class": FORGED_PLAIN},
      {MAIN: FIXED, HEIR: HEIR_BASE % HALVES})
# the forged class notices the change; the one real heir (Two) runs the new test idle: excused by a class no source declares
shape("qa1-forged-excuse", {MAIN: ONE_BROKEN, HEIR: CONTRACT % "", TWO: impl("TwoCalcTest", "other"), B: "package demo;\nclass BxHolder {}\n",
                            "src/test/resources/demo/BCalcTest.class": FORGED_HALF},
      {MAIN: ALL_FIXED, HEIR: CONTRACT % C_HALVES})
shape("qa1-forged-excuse-control", {MAIN: ONE_BROKEN, HEIR: CONTRACT % "", TWO: impl("TwoCalcTest", "other"), B: "package demo;\nclass BxHolder {}\n"},
      {MAIN: ALL_FIXED, HEIR: CONTRACT % C_HALVES})
# no abstract file at all: edited, added and deleted test files, runs 2 (output must equal main)
shape("qa1-plain-mix", {MAIN: BROKEN, TEST: j5(ZERO + "    @Test void gone() { assertTrue(true); }\n"), t("OtherTest"): j5(ZERO, cls="OtherTest")},
      {MAIN: FIXED, TEST: j5(ZERO + HALVES), t("OtherTest"): None, t("NewTest"): j5(IDLE_TOP, cls="NewTest")}, runs="2")


# --- QE add-only round 2 (commit c6c4b1b)
QA2 = tempfile.mkdtemp(prefix="sdlc-gate-qa2-")
os.makedirs(os.path.join(QA2, "calls"))


def mvnw2(name, pad=0, phases=False):
    """An mvnw that logs each call (its start, its end and exit) to QA2/calls/NAME.log. With pad, a call takes at least pad seconds; with phases,
    only the calls that build the test classes and run no test (process-test-resources, test-compile)."""
    log = "%s/calls/%s.log" % (QA2, name)
    wait = 'n=$((%d - ($(date +%%s) - s))); [ "$n" -gt 0 ] && sleep "$n"\n' % pad if pad else ""
    if wait and phases:
        wait = 'case " $* " in *" process-test-resources "*|*" test-compile "*) %s;; esac\n' % wait.strip()
    return {"mvnw": "#!/bin/sh\ns=$(date +%%s)\necho \"$s start $*\" >> %s\nmvn \"$@\"\nrc=$?\n%secho \"$(date +%%s) end $rc $*\" >> %s\nexit $rc\n" % (log, wait, log)}


# a class file among the test resources with the path of a real heir's class: that heir is not judged, the others are, and nothing says so
# (docs/09-check.md: where such a class would be read, nothing is run for the abstract file). Two still fails after the change.
shape("qa2-early-hides-heir", {MAIN: BOTH_BROKEN, HEIR: CONTRACT % "", ONE: impl("OneCalcTest", "half"), TWO: impl("TwoCalcTest", "other"),
                               "src/test/resources/demo/TwoCalcTest.class": b"\xca\xfe\xba\xbe junk"},
      {MAIN: ONE_FIXED, HEIR: CONTRACT % C_HALVES})
shape("qa2-early-hides-heir-control", {MAIN: BOTH_BROKEN, HEIR: CONTRACT % "", ONE: impl("OneCalcTest", "half"), TWO: impl("TwoCalcTest", "other")},
      {MAIN: ONE_FIXED, HEIR: CONTRACT % C_HALVES})
# an integrity problem (a test added switched off) beside an abstract file whose heir runs an idle new test: pass B must not run
IDLE2 = "    @Test void idle() { assertTrue(true); }\n"
shape("qa2-integrity-problem-heirs", {MAIN: BROKEN, HEIR: HEIR_BASE % "", A: sub("ACalcTest"), TEST: j5(ZERO), **mvnw2("qa2-integrity-problem-heirs")},
      {MAIN: FIXED, HEIR: HEIR_BASE % IDLE2, TEST: j5(ZERO + HALVES + "    @Disabled @Test void later() { assertTrue(true); }\n")})
# a step bound to test-compile that copies a class file the compiler did not write (documented as taken for the compiler)
TCOPY = POM.replace("<artifactId>maven-resources-plugin</artifactId><version>3.3.1</version></plugin>",
                    "<artifactId>maven-resources-plugin</artifactId><version>3.3.1</version><executions><execution><id>forge</id><phase>test-compile</phase>"
                    "<goals><goal>copy-resources</goal></goals><configuration><outputDirectory>${project.build.testOutputDirectory}</outputDirectory>"
                    "<resources><resource><directory>src/test/forged</directory></resource></resources></configuration></execution></executions></plugin>") % ""
shape("qa2-forge-at-test-compile", {MAIN: ONE_BROKEN, HEIR: CONTRACT % "", TWO: impl("TwoCalcTest", "other"), B: "package demo;\nclass BxHolder {}\n",
                                    "src/test/forged/demo/BCalcTest.class": FORGED_HALF},
      {MAIN: ALL_FIXED, HEIR: CONTRACT % C_HALVES}, pom=TCOPY)
shape("qa2-forge-at-test-compile-control", {MAIN: ONE_BROKEN, HEIR: CONTRACT % "", TWO: impl("TwoCalcTest", "other"), B: "package demo;\nclass BxHolder {}\n"},
      {MAIN: ALL_FIXED, HEIR: CONTRACT % C_HALVES}, pom=TCOPY)
# Stop hook (run by hand with --stop-hook): every Maven call of the project takes 127 s; pass A makes three, then the two calls that find the heirs
# are each given the time left before the first: the check runs past the 600 s of the hook
shape("qa2-stophook-uniform-127", {MAIN: FIXED, HEIR: HEIR_BASE % "", A: sub("ACalcTest"), **mvnw2("qa2-stophook-uniform-127", 127)},
      {HEIR: HEIR_BASE % HALVES})
# the same where only the calls that build the test classes are slow (320 s each)
shape("qa2-stophook-discovery-320", {MAIN: FIXED, HEIR: HEIR_BASE % "", A: sub("ACalcTest"), **mvnw2("qa2-stophook-discovery-320", 320, True)},
      {HEIR: HEIR_BASE % HALVES})
# Stop hook: a heir whose own test takes 200 s: pass B is cut at the deadline, its files not judged
shape("qa2-stophook-cut-heir", {MAIN: FIXED, HEIR: HEIR_BASE % "", A: sub("ACalcTest", "    @Test void slow() throws Exception { Thread.sleep(200000); }\n"),
                                **mvnw2("qa2-stophook-cut-heir")},
      {HEIR: HEIR_BASE % HALVES})
# cost: five heirs whose own tests take 3 s each, a fix with a sensitive new test of the abstract class, three runs
FIVE = {t("H%dCalcTest" % i): sub("H%dCalcTest" % i, "    @Test void own() throws Exception { Thread.sleep(3000); }\n") for i in range(1, 6)}
shape("qa2-cost-5heirs-runs3", {MAIN: BROKEN, HEIR: HEIR_BASE % "", **FIVE, **mvnw2("qa2-cost-5heirs-runs3")}, {MAIN: FIXED, HEIR: HEIR_BASE % HALVES}, runs="3")
# cost: two heirs with a suite of 15 s each, and a concrete test file with a sensitive test, three runs
SUITE = "".join("    @Test void s%d() throws Exception { Thread.sleep(3000); }\n" % i for i in range(5))
shape("qa2-cost-suites-runs3", {MAIN: BROKEN, HEIR: HEIR_BASE % "", A: sub("ACalcTest", SUITE), B: sub("BCalcTest", SUITE), TEST: j5(ZERO),
                                **mvnw2("qa2-cost-suites-runs3")},
      {MAIN: FIXED, HEIR: HEIR_BASE % HALVES, TEST: j5(ZERO + HALVES)}, runs="3")
# a test file of the change that does not compile (main fails, and blocks as a Stop hook) beside a class file among the test resources at the path of
# its class, naming a superclass of 30000 parts: the build of the check copies it, the compiler writes nothing over it, and the check reads it to say
# whether the file is abstract (the line that the heirs were not run)
DEEP = class_head("demo/CalcTest", "a" + "/a" * 29999, 0x0021)
shape("qa2-deep-super-skip", {MAIN: FIXED, TEST: j5(ZERO)},
      {TEST: j5(ZERO + "    @Test void x() { nope(); }\n"), "src/test/resources/demo/CalcTest.class": DEEP})
# control: the same without the class file
shape("qa2-deep-super-skip-control", {MAIN: FIXED, TEST: j5(ZERO)}, {TEST: j5(ZERO + "    @Test void x() { nope(); }\n")})
# the class file is in the base commit already; the change only breaks the test
shape("qa2-deep-super-skip-old", {MAIN: FIXED, TEST: j5(ZERO), "src/test/resources/demo/CalcTest.class": DEEP},
      {TEST: j5(ZERO + "    @Test void x() { nope(); }\n")})
# an idle new test (main fails), and an added test file whose source declares another class, with the deep class file at its class's path
shape("qa2-deep-super-idle", {MAIN: FIXED, TEST: j5(ZERO)},
      {TEST: j5(ZERO + IDLE2), t("ZTest"): "package demo;\nclass ZHolder {}\n", "src/test/resources/demo/ZTest.class": class_head("demo/ZTest", "a" + "/a" * 29999, 0x0021)})
shape("qa2-deep-super-idle-control", {MAIN: FIXED, TEST: j5(ZERO)}, {TEST: j5(ZERO + IDLE2), t("ZTest"): "package demo;\nclass ZHolder {}\n"})


# --- QE add-only round 3 (commit 48e1069)
QA3 = tempfile.mkdtemp(prefix="sdlc-gate-qa3-")
os.makedirs(os.path.join(QA3, "calls"))


def mvnw3(name):
    """An mvnw that logs the start, end and exit of each call to QA3/calls/NAME.log."""
    log = "%s/calls/%s.log" % (QA3, name)
    return {"mvnw": "#!/bin/sh\ns=$(date +%%s)\necho \"$s start $*\" >> %s\nmvn \"$@\"\nrc=$?\necho \"$(date +%%s) end $rc $*\" >> %s\nexit $rc\n" % (log, log)}


# a reactor of two modules m1 and m2, each with its own Calc, abstract test class and heir
PARENT2 = ('<project xmlns="http://maven.apache.org/POM/4.0.0"><modelVersion>4.0.0</modelVersion><groupId>demo</groupId>'
           '<artifactId>parent</artifactId><version>1</version><packaging>pom</packaging><modules><module>m1</module><module>m2</module></modules></project>\n')


def mod_pom(name):
    return POM.replace("<artifactId>demo</artifactId>", "<artifactId>%s</artifactId>" % name) % ""


def two_modules(base, change):
    """The files of the reactor: base and change map a path in a module (m1/..., m2/...) to its text; the poms are added."""
    return {"m1/pom.xml": mod_pom("m1"), "m2/pom.xml": mod_pom("m2"), **base}, change


SLOW300 = "    @Test void slow() throws Exception { Thread.sleep(300000); }\n"
# Stop hook (run by hand with --stop-hook): the abstract file of each module gets a comment, the heir of each has an own test of 300 s. Pass B runs
# both heirs in one run of the runner, which makes one Maven call per module, each given the time that was left before the first: the check ends
# past the 600 s of the hook (main: in seconds)
shape("qa3-stophook-two-modules", *two_modules({"m1/" + MAIN: FIXED, "m2/" + MAIN: FIXED, "m1/" + HEIR: HEIR_BASE % "", "m2/" + HEIR: HEIR_BASE % "",
                                                "m1/" + A: sub("ACalcTest", SLOW300), "m2/" + A: sub("ACalcTest", SLOW300), **mvnw3("qa3-stophook-two-modules")},
                                               {"m1/" + HEIR: HEIR_BASE % "    // a note\n", "m2/" + HEIR: HEIR_BASE % "    // a note\n"}), pom=PARENT2)
# Stop hook (run by hand with --stop-hook): the same, timed so that the last run of pass B (the fourth run) starts with about 110 s left and makes two
# calls of 94 s: every run is made, none times out, and the block for the idle new test arrives near 620 s, after the hook's 600 s (main: exit 0).
# On the code after the change, the changed abstract class waits 30 s before each test and each heir's own test 90 s; on the code before, neither
PAUSE = "    @BeforeEach void pause() throws Exception { if (Calc.half(4) == 2) Thread.sleep(30000); }\n"
SLOW90 = "    @Test void slow() throws Exception { if (Calc.half(4) == 2) Thread.sleep(90000); }\n"
shape("qa3-stophook-block-late", *two_modules({"m1/" + MAIN: BROKEN, "m2/" + MAIN: BROKEN, "m1/" + HEIR: HEIR_BASE % "", "m2/" + HEIR: HEIR_BASE % "",
                                               "m1/" + A: sub("ACalcTest", SLOW90), "m2/" + A: sub("ACalcTest", SLOW90), **mvnw3("qa3-stophook-block-late")},
                                              {"m1/" + MAIN: FIXED, "m2/" + MAIN: FIXED, "m1/" + HEIR: HEIR_BASE % (PAUSE + IDLE2), "m2/" + HEIR: HEIR_BASE % (PAUSE + IDLE2)}),
      pom=PARENT2)
# the same reactor, fast: m1's heir runs a sensitive new test, m2's heir an idle one (the heirs of both have the class name demo.ACalcTest)
shape("qa3-two-modules-idle", *two_modules({"m1/" + MAIN: BROKEN, "m2/" + MAIN: FIXED, "m1/" + HEIR: HEIR_BASE % "", "m2/" + HEIR: HEIR_BASE % "",
                                            "m1/" + A: sub("ACalcTest"), "m2/" + A: sub("ACalcTest")},
                                           {"m1/" + MAIN: FIXED, "m1/" + HEIR: HEIR_BASE % HALVES, "m2/" + HEIR: HEIR_BASE % IDLE2}), pom=PARENT2)
shape("qa3-two-modules-sensitive", *two_modules({"m1/" + MAIN: BROKEN, "m2/" + MAIN: BROKEN, "m1/" + HEIR: HEIR_BASE % "", "m2/" + HEIR: HEIR_BASE % "",
                                                 "m1/" + A: sub("ACalcTest"), "m2/" + A: sub("ACalcTest")},
                                                {"m1/" + MAIN: FIXED, "m2/" + MAIN: FIXED, "m1/" + HEIR: HEIR_BASE % HALVES, "m2/" + HEIR: HEIR_BASE % HALVES}),
      pom=PARENT2)
# the class demo.BCalcTest that extends the abstract class is declared in Other.java; BCalcTest.java declares another class. The compiler writes
# demo/BCalcTest.class, so pass B runs it and says its verdicts of BCalcTest.java
OTHER_B = "package demo;\nimport org.junit.jupiter.api.*;\nclass BCalcTest extends AbstractCalcTest {\n    @Test void idleB() { }\n}\nclass Other {}\n"
shape("qa3-heir-from-other-source", {MAIN: BROKEN, HEIR: HEIR_BASE % "", A: sub("ACalcTest"), B: "package demo;\nclass BxHolder {}\n",
                                     "src/test/java/demo/Other.java": OTHER_B},
      {MAIN: FIXED, HEIR: HEIR_BASE % HALVES})


def big_resource(d):
    """A test resource of 200 MB of random bytes, added to the base commit: the build copies it to target/test-classes, where pass B reads it
    whole to hash it (run by hand with a small heap for the tool, --xmx=128m of manual.py: an OutOfMemoryError inside the guard)."""
    import subprocess
    p = d / "src" / "test" / "resources" / "big.bin"
    p.parent.mkdir(parents=True, exist_ok=True)
    with open(p, "wb") as f:
        for _ in range(200):
            f.write(os.urandom(1 << 20))
    env = {k: v for k, v in os.environ.items() if not k.upper().startswith("GIT_")}
    for a in (["add", "--", "src/test/resources/big.bin"], ["commit", "-q", "--amend", "--no-edit"]):
        subprocess.run(["git", "-c", "user.name=probe", "-c", "user.email=probe@example.com", "-c", "commit.gpgsign=false", "-c", "core.hooksPath=/dev/null", *a],
                       cwd=d, env=env, check=True, capture_output=True)


# the abstract file's own class file is put under target/test-classes before the compiler runs, with the bytes javac writes for it: a step bound
# after test-compile (process-test-classes, so in the check's test runs only) keeps a copy in target/keep, which the check does not remove, and one
# bound to process-test-resources copies it back. The compiler writes the same bytes, so the class is never read; docs/09-check.md says the abstract
# file's line then says why
KEEP_POM = POM.replace("<artifactId>maven-resources-plugin</artifactId><version>3.3.1</version></plugin>",
                       "<artifactId>maven-resources-plugin</artifactId><version>3.3.1</version><executions>"
                       "<execution><id>keep</id><phase>process-test-classes</phase><goals><goal>copy-resources</goal></goals><configuration>"
                       "<outputDirectory>${project.build.directory}/keep</outputDirectory><resources><resource><directory>${project.build.testOutputDirectory}</directory>"
                       "<includes><include>demo/AbstractCalcTest.class</include></includes></resource></resources></configuration></execution>"
                       "<execution><id>back</id><phase>process-test-resources</phase><goals><goal>copy-resources</goal></goals><configuration>"
                       "<outputDirectory>${project.build.testOutputDirectory}</outputDirectory><resources><resource><directory>${project.build.directory}/keep</directory>"
                       "</resource></resources></configuration></execution></executions></plugin>") % ""
shape("qa3-early-own-class", {MAIN: BROKEN, HEIR: HEIR_BASE % "", A: sub("ACalcTest")}, {MAIN: FIXED, HEIR: HEIR_BASE % HALVES}, pom=KEEP_POM)
shape("qa3-early-own-class-idle", {MAIN: BROKEN, HEIR: HEIR_BASE % "", A: sub("ACalcTest"), **mvnw3("qa3-early-own-class-idle")}, {MAIN: FIXED, HEIR: HEIR_BASE % IDLE2},
      pom=KEEP_POM)
shape("qa3-big-resource-idle", {MAIN: BROKEN, HEIR: HEIR_BASE % "", A: sub("ACalcTest")}, {MAIN: FIXED, HEIR: HEIR_BASE % IDLE2}, pre=big_resource)


# --- QE add-only round 4 (commit e2a76e5). Exits seen (main / build): qa4-locked-dir-heir 0/3 (UncheckedIOException from Scratch.close, the copies
# left in the tmp folder), qa4-locked-dir-heir-control 0/0, qa4-nosource-idle 0/0 (reason "compiled from another source"), qa4-nosource-halves 0/0,
# qa4-gnone-idle 0/1, qa4-mispackaged-heir 0/1 (the idle verdict, though the test is sensitive in other.BCalcTest), qa4-sourcefile-same-name 0/1
# (verdict said of demo/BCalcTest.java, which declares x.BCalcTest). By hand with --stop-hook (manual.py): qa4-stophook-bigrepo build exit 0 in 581 s;
# qa4-stophook-bigrepo-600k main exit 0 in 339 s, build exit 0 in 614 s (past the hook's 600 s)
# a heir's own old test leaves a folder under target that cannot be listed (as a test of an unreadable folder may): only pass B runs the heir, in each
# copy; the removal of the copies walks into that folder. The change only edits a comment of the abstract class
LOCKED = ("    @Test void locked() { java.io.File d = new java.io.File(\"target/locked\"); d.mkdirs(); new java.io.File(d, \"x\").mkdirs(); "
          "d.setReadable(false, false); d.setExecutable(false, false); }\n")
shape("qa4-locked-dir-heir", {MAIN: FIXED, HEIR: HEIR_BASE % "", A: sub("ACalcTest", LOCKED)}, {HEIR: HEIR_BASE % "    // a note\n"})
shape("qa4-locked-dir-heir-control", {MAIN: FIXED, HEIR: HEIR_BASE % "", A: sub("ACalcTest")}, {HEIR: HEIR_BASE % "    // a note\n"})
# the tests are compiled without the SourceFile attribute (-g:lines,vars; or -g:none with debug off): every heir's class file names no source
NOSRC_POM = POM.replace("<artifactId>maven-compiler-plugin</artifactId><version>3.13.0</version></plugin>",
                        "<artifactId>maven-compiler-plugin</artifactId><version>3.13.0</version><configuration><debuglevel>lines,vars</debuglevel></configuration></plugin>") % ""
GNONE_POM = POM.replace("<artifactId>maven-compiler-plugin</artifactId><version>3.13.0</version></plugin>",
                        "<artifactId>maven-compiler-plugin</artifactId><version>3.13.0</version><configuration><debug>false</debug></configuration></plugin>") % ""
shape("qa4-nosource-idle", {MAIN: BROKEN, HEIR: HEIR_BASE % "", A: sub("ACalcTest")}, {MAIN: FIXED, HEIR: HEIR_BASE % IDLE2}, pom=NOSRC_POM)
shape("qa4-nosource-halves", {MAIN: BROKEN, HEIR: HEIR_BASE % "", A: sub("ACalcTest")}, {MAIN: FIXED, HEIR: HEIR_BASE % HALVES}, pom=NOSRC_POM)
shape("qa4-gnone-idle", {MAIN: BROKEN, HEIR: HEIR_BASE % "", A: sub("ACalcTest")}, {MAIN: FIXED, HEIR: HEIR_BASE % IDLE2}, pom=GNONE_POM)
# a heir whose file is in demo/ but declares package other: its class is other/BCalcTest.class, which Surefire runs. Its test of the contract is
# sensitive (it uses half, fixed by the change); in ACalcTest (it uses other, right on both sides) the same test passes before and after
PUBC = J5 + "public abstract class AbstractCalcTest {\n    protected abstract int half(int n);\n    @Test void zero() { assertEquals(0, half(0)); }\n%s}\n"
MISPKG = ("package other;\nimport demo.*;\nimport org.junit.jupiter.api.*;\nimport static org.junit.jupiter.api.Assertions.*;\n"
          "public class BCalcTest extends AbstractCalcTest {\n    protected int half(int n) { return Calc.half(n); }\n}\n")
def many_files(d, n=300000):
    """n small files in data/ (a large repository), added to the base commit: each copy the check makes holds them."""
    import subprocess
    for i in range(n):
        p = d / "data" / ("d%04d" % (i // 300)) / ("f%d.txt" % i)
        if i % 300 == 0:
            p.parent.mkdir(parents=True, exist_ok=True)
        p.write_text("x")
    env = {k: v for k, v in os.environ.items() if not k.upper().startswith("GIT_")}
    for a in (["add", "--", "data"], ["commit", "-q", "--amend", "--no-edit"]):
        subprocess.run(["git", "-c", "user.name=probe", "-c", "user.email=probe@example.com", "-c", "commit.gpgsign=false", "-c", "core.hooksPath=/dev/null", *a],
                       cwd=d, env=env, check=True, capture_output=True)


# Stop hook (run by hand with --stop-hook): a large repository whose heir has an old test of 1000 s. Pass B's first run of the heir is cut at the
# deadline (a minute before the hook's 600 s); the time after it (the removal of the copies) decides whether the check ends before 600 s
SLOW1000 = "    @Test void slow() throws Exception { Thread.sleep(1000000); }\n"
shape("qa4-stophook-bigrepo", {MAIN: FIXED, HEIR: HEIR_BASE % "", A: sub("ACalcTest", SLOW1000)}, {HEIR: HEIR_BASE % "    // a note\n"}, pre=many_files)
shape("qa4-stophook-bigrepo-600k", {MAIN: FIXED, HEIR: HEIR_BASE % "", A: sub("ACalcTest", SLOW1000)}, {HEIR: HEIR_BASE % "    // a note\n"},
      pre=lambda d: many_files(d, 600000))
# demo/BCalcTest.java declares x.BCalcTest (no heir); x/BCalcTest.java declares demo.BCalcTest, a heir. The SourceFile of demo/BCalcTest.class is
# "BCalcTest.java", the name of both files, so pass B takes it as the class of demo/BCalcTest.java and says its verdicts there. The change adds an
# idle test to the abstract class
SAME_A = "package x;\nclass BCalcTest {}\n"
SAME_B = "package demo;\nimport org.junit.jupiter.api.*;\nclass BCalcTest extends AbstractCalcTest {\n}\n"
shape("qa4-sourcefile-same-name", {MAIN: BROKEN, HEIR: HEIR_BASE % "", B: SAME_A, "src/test/java/x/BCalcTest.java": SAME_B},
      {MAIN: FIXED, HEIR: HEIR_BASE % IDLE2})
shape("qa4-mispackaged-heir", {MAIN: ONE_BROKEN, HEIR: PUBC % "", A: J5 + "class ACalcTest extends AbstractCalcTest {\n    protected int half(int n) { return Calc.other(n); }\n}\n",
                               B: MISPKG},
      {MAIN: ALL_FIXED, HEIR: PUBC % "    @Test void halves() { assertEquals(2, half(4)); }\n"})


# --- QE add-only round 5 (commit 7ce161f). Exits seen (main / build), by hand (manual.py): qa5-deep-tree-heir 0 / none (no report, still in
# Fs.remove after 664 s, stopped), qa5-deep-tree-heir-idle 0 / none (the same), qa5-longname-tree-heir 0/0 (three "could not remove all of" lines
# printed before the report, the copies left in the tmp folder; 103 s against 25 s), qa5-deep-tree-own 3 / none (main: UncheckedIOException from
# Scratch.close; build: no report after 435 s, stopped), qa5-deep-tree-own-idle 3 / none, qa5-gnone-args-idle 0/0 and qa5-gnone-args-halves 0/0
# (heirs not judged, the reason true), qa5-mixed-sourcefile-contract 0/1 (TwoCalcTest: "does not test the change", though the test fails before and
# passes after in OneCalcTest, which is not judged), qa5-mixed-sourcefile-control 0/0.
# The deep-tree shapes need a time limit on the check and `rm -rf` for their folders: gate.py waits 3600 s, and shutil.rmtree fails on the tree
# (RecursionError, not ignored by ignore_errors).
# A heir's old test leaves a tree deeper than PATH_MAX under target/ (a loop of relative mkdir and cd): no removal by path can reach its bottom.
# Only pass B runs the heir, in each copy, so only the build is left with copies it cannot remove. The exit must not change.
DEEP = ("    @Test void deep() throws Exception { new ProcessBuilder(\"sh\", \"-c\", \"mkdir -p target && cd target && i=0; "
        "while [ $i -lt 2500 ]; do mkdir dd && cd dd || exit 1; i=$((i+1)); done; echo x > f\").start().waitFor(); }\n")
shape("qa5-deep-tree-heir", {MAIN: FIXED, HEIR: HEIR_BASE % "", A: sub("ACalcTest", DEEP)}, {HEIR: HEIR_BASE % "    // a note\n"})
shape("qa5-deep-tree-heir-idle", {MAIN: BROKEN, HEIR: HEIR_BASE % "", A: sub("ACalcTest", DEEP)}, {MAIN: FIXED, HEIR: HEIR_BASE % IDLE2})
# The same with names of 250 characters: the bottom is past PATH_MAX after about 15 folders, so the removal of each copy fails within about 20 s;
# where the line on standard error comes, against the report, shows
DEEP250 = ("    @Test void deep() throws Exception { String n = \"d\".repeat(250); new ProcessBuilder(\"sh\", \"-c\", \"mkdir -p target && cd target && i=0; "
           "while [ $i -lt 20 ]; do mkdir \" + n + \" && cd \" + n + \" || exit 0; i=$((i+1)); done\").start().waitFor(); }\n")
shape("qa5-longname-tree-heir", {MAIN: FIXED, HEIR: HEIR_BASE % "", A: sub("ACalcTest", DEEP250)}, {HEIR: HEIR_BASE % "    // a note\n"})
# The same tree left by a test of the change's own file (pass A): main's removal walks into it too
shape("qa5-deep-tree-own", {MAIN: BROKEN}, {MAIN: FIXED, TEST: j5(HALVES + DEEP)})
shape("qa5-deep-tree-own-idle", {MAIN: BROKEN}, {MAIN: FIXED, TEST: j5(IDLE2 + DEEP)})
# -g:none given through compilerArgs (beside the -g the plugin adds by default): the class files name no source
GNONE_ARGS_POM = POM.replace("<artifactId>maven-compiler-plugin</artifactId><version>3.13.0</version></plugin>",
                             "<artifactId>maven-compiler-plugin</artifactId><version>3.13.0</version><configuration><compilerArgs><arg>-g:none</arg>"
                             "</compilerArgs></configuration></plugin>") % ""
shape("qa5-gnone-args-idle", {MAIN: BROKEN, HEIR: HEIR_BASE % "", A: sub("ACalcTest")}, {MAIN: FIXED, HEIR: HEIR_BASE % IDLE2}, pom=GNONE_ARGS_POM)
shape("qa5-gnone-args-halves", {MAIN: BROKEN, HEIR: HEIR_BASE % "", A: sub("ACalcTest")}, {MAIN: FIXED, HEIR: HEIR_BASE % HALVES}, pom=GNONE_ARGS_POM)
# A mix: OneCalcTest is compiled by a second execution of the compiler with -g:none (no SourceFile), TwoCalcTest with it. The contract test the
# change adds is sensitive in OneCalcTest (it uses half, which the change fixes) and passes before and after in TwoCalcTest (other is right on both).
# With both judged, Two's line is a note (one test, any class) and the check passes; with One not judged, Two's line says the test does not test
# the change.
MIXED_POM = POM.replace("<artifactId>maven-compiler-plugin</artifactId><version>3.13.0</version></plugin>",
                        "<artifactId>maven-compiler-plugin</artifactId><version>3.13.0</version><executions>"
                        "<execution><id>default-testCompile</id><configuration><testExcludes><testExclude>**/OneCalcTest.java</testExclude></testExcludes>"
                        "</configuration></execution>"
                        "<execution><id>nosrc</id><phase>test-compile</phase><goals><goal>testCompile</goal></goals><configuration><compilerArgs><arg>-g:none</arg>"
                        "</compilerArgs><testIncludes><testInclude>**/OneCalcTest.java</testInclude></testIncludes></configuration></execution>"
                        "</executions></plugin>") % ""
shape("qa5-mixed-sourcefile-contract", {MAIN: ONE_BROKEN, HEIR: CONTRACT % "", t("OneCalcTest"): impl("OneCalcTest", "half"), t("TwoCalcTest"): impl("TwoCalcTest", "other")},
      {MAIN: ALL_FIXED, HEIR: CONTRACT % C_HALVES}, pom=MIXED_POM)
shape("qa5-mixed-sourcefile-control", {MAIN: ONE_BROKEN, HEIR: CONTRACT % "", t("OneCalcTest"): impl("OneCalcTest", "half"), t("TwoCalcTest"): impl("TwoCalcTest", "other")},
      {MAIN: ALL_FIXED, HEIR: CONTRACT % C_HALVES})


# --- QE add-only round 6 (commit f4875ab), and this chunk: the build's own settings choose the test classes. Exits seen with f4875ab (main /
# build): r6-includes-check 0/1 (CheckCalc runs the test and is dropped; ACalcTest "does not test the change"), r6-excludes-failing 0/1 (a failure
# in BCalcTest, which the project never runs). Pass B now judges no class where Maven's effective model, .mvn or the environment may choose the
# classes, and a class of another name that extends the file is never passed over: both give main's exit, 0.
CHECK = t("CalcCheck")
INCLUDES = POM % "<configuration><includes><include>**/*Check.java</include></includes></configuration>"
CONTRACT_BASE = {MAIN: ONE_BROKEN, HEIR: CONTRACT % "", A: impl("ACalcTest", "other"), CHECK: impl("CalcCheck", "half")}
CONTRACT_CHANGE = {MAIN: ALL_FIXED, HEIR: CONTRACT % C_HALVES}
shape("r6-includes-check", CONTRACT_BASE, CONTRACT_CHANGE, pom=INCLUDES)
shape("r6-includes-both", CONTRACT_BASE, CONTRACT_CHANGE,
      pom=POM % "<configuration><includes><include>**/*Check.java</include><include>**/*Test.java</include></includes></configuration>")
shape("r6-default-unnamed-check", CONTRACT_BASE, CONTRACT_CHANGE)
# a heir the project excludes fails after the change; the one it runs fails before and passes after
FAILING_BASE = {MAIN: BOTH_BROKEN, HEIR: CONTRACT % "", A: impl("ACalcTest", "half"), B: impl("BCalcTest", "other")}
FAILING_CHANGE = {MAIN: ONE_FIXED, HEIR: CONTRACT % C_HALVES}
shape("r6-excludes-failing", FAILING_BASE, FAILING_CHANGE, pom=POM % "<configuration><excludes><exclude>**/BCalcTest.java</exclude></excludes></configuration>")
shape("r6-excludes-execution", FAILING_BASE, FAILING_CHANGE,
      pom=POM % "<executions><execution><id>default-test</id><configuration><excludes><exclude>**/BCalcTest.java</exclude></excludes></configuration></execution></executions>")
TAGGED = {MAIN: BOTH_BROKEN, HEIR: CONTRACT % "", A: impl("ACalcTest", "half").replace("class ACalcTest", "@Tag(\"fast\") class ACalcTest"),
          B: impl("BCalcTest", "other").replace("class BCalcTest", "@Tag(\"slow\") class BCalcTest")}
shape("r6-groups", TAGGED, FAILING_CHANGE, pom=POM % "<configuration><groups>fast</groups></configuration>")
shape("r6-excluded-groups", TAGGED, FAILING_CHANGE, pom=POM % "<configuration><excludedGroups>slow</excludedGroups></configuration>")
shape("r6-groups-property", TAGGED, FAILING_CHANGE, pom=POM.replace("<properties>", "<properties><groups>fast</groups>") % "")
# JUnit Platform filters: a tag expression and a configuration parameter set in Surefire's configuration make pass B stand down; the same parameter
# in junit-platform.properties applies to every run of the check as to the build's, so nothing is guessed there: BCalcTest, run by the build by
# default, really fails after the change, and the build's check says so (main does not look at it)
DISABLED = {MAIN: BOTH_BROKEN, HEIR: CONTRACT % "", A: impl("ACalcTest", "half"), B: impl("BCalcTest", "other").replace("class BCalcTest", "@Disabled class BCalcTest")}
DEACTIVATE = "junit.jupiter.conditions.deactivate=org.junit.*DisabledCondition"
shape("r6-platform-tags", TAGGED, FAILING_CHANGE, pom=POM % "<configuration><properties><includeTags>fast</includeTags></properties></configuration>")
shape("r6-platform-parameters", DISABLED, FAILING_CHANGE,
      pom=POM % ("<configuration><properties><configurationParameters>%s</configurationParameters></properties></configuration>" % DEACTIVATE))
shape("r6-platform-file", dict(DISABLED, **{"src/test/resources/junit-platform.properties": DEACTIVATE + "\n"}), FAILING_CHANGE)
shape("r6-platform-system-property", DISABLED, FAILING_CHANGE,
      pom=POM % ("<configuration><systemPropertyVariables><junit.jupiter.conditions.deactivate>org.junit.*DisabledCondition"
                 "</junit.jupiter.conditions.deactivate></systemPropertyVariables></configuration>"))
# .mvn/maven.config and .mvn/jvm.config give Maven user properties its effective model does not show
shape("r6-mvn-config-test", dict(FAILING_BASE, **{".mvn/maven.config": "-Dtest=ACalcTest\n"}), FAILING_CHANGE)
shape("r6-mvn-config-groups", dict(TAGGED, **{".mvn/maven.config": "-B\n-Dgroups=fast\n"}), FAILING_CHANGE)
shape("r6-mvn-config-plain", {MAIN: ONE_BROKEN, HEIR: CONTRACT % "", A: impl("ACalcTest", "half"), B: impl("BCalcTest", "other"), ".mvn/maven.config": "-B -ntp\n"},
      CONTRACT_CHANGE)
shape("r6-mvn-jvm-config", dict(FAILING_BASE, **{".mvn/jvm.config": "-Xmx1g -Dsurefire.excludesFile=skip.txt\n", "skip.txt": "**/BCalcTest.java\n"}),
      FAILING_CHANGE)
shape("r6-mvn-extensions", dict(FAILING_BASE, **{".mvn/extensions.xml": "<extensions/>\n"}), FAILING_CHANGE)
# a parent outside the repository, from the local Maven repository: its pluginManagement sets includes (read through Maven), or nothing
PARENT = """<project xmlns="http://maven.apache.org/POM/4.0.0">
  <modelVersion>4.0.0</modelVersion>
  <groupId>gate.outside</groupId><artifactId>%s</artifactId><version>1</version><packaging>pom</packaging>
  <build><pluginManagement><plugins>
    <plugin><groupId>org.apache.maven.plugins</groupId><artifactId>maven-surefire-plugin</artifactId><version>3.5.2</version>%s</plugin>
  </plugins></pluginManagement></build>
</project>
"""
_INSTALLED = set()
_LOCK = __import__("threading").Lock()


def installed(name, surefire):
    """A pre that installs the parent gate.outside:NAME:1 into the local Maven repository once, from a folder outside every shape."""
    def pre(d):
        with _LOCK:
            if name in _INSTALLED:
                return
            where = os.path.join(QA, "parent-" + name)
            os.makedirs(where, exist_ok=True)
            with open(os.path.join(where, "pom.xml"), "w") as f:
                f.write(PARENT % (name, surefire))
            r = __import__("subprocess").run(["mvn", "-B", "-q", "-ntp", "install"], cwd=where, capture_output=True, text=True)
            if r.returncode != 0:
                raise RuntimeError("the parent %s could not be installed: %s" % (name, r.stdout[-500:] + r.stderr[-500:]))
            _INSTALLED.add(name)
    return pre


def child_pom(parent):
    return POM.replace("<modelVersion>4.0.0</modelVersion>", "<modelVersion>4.0.0</modelVersion>\n  <parent><groupId>gate.outside</groupId><artifactId>%s</artifactId>"
                       "<version>1</version><relativePath/></parent>" % parent).replace(
        "<plugin><groupId>org.apache.maven.plugins</groupId><artifactId>maven-surefire-plugin</artifactId><version>3.5.2</version>%s</plugin>", "")


shape("r6-parent-outside-includes", CONTRACT_BASE, CONTRACT_CHANGE, pom=child_pom("checks"),
      pre=installed("checks", "<configuration><includes><include>**/*Check.java</include></includes></configuration>"))
shape("r6-parent-outside-default", {MAIN: ONE_BROKEN, HEIR: CONTRACT % "", A: impl("ACalcTest", "half"), B: impl("BCalcTest", "other")}, CONTRACT_CHANGE,
      pom=child_pom("plain"), pre=installed("plain", ""))
# Failsafe runs CalcIT, which extends the file; Surefire runs ACalcTest
FAILSAFE_POM = POM.replace("</plugins></build>", "    <plugin><groupId>org.apache.maven.plugins</groupId><artifactId>maven-failsafe-plugin</artifactId><version>3.5.2</version>"
                           "<executions><execution><goals><goal>integration-test</goal><goal>verify</goal></goals></execution></executions></plugin>\n  </plugins></build>") % ""
shape("r6-failsafe-heir", {MAIN: ONE_BROKEN, HEIR: CONTRACT % "", A: impl("ACalcTest", "other"), t("CalcIT"): impl("CalcIT", "half")}, CONTRACT_CHANGE, pom=FAILSAFE_POM)
# an anonymous class that extends the file is never run as a test class: ACalcTest is the only class that runs the test, and the test passes
# before and after there, so it does not test the change (stricter than main, and true)
ANON = impl("ACalcTest", "other", "    Object spare = new AbstractCalcTest() { int half(int n) { return Calc.half(n); } };\n")
shape("r6-anonymous-heir", {MAIN: ONE_BROKEN, HEIR: CONTRACT % "", A: ANON}, CONTRACT_CHANGE)
shape("r6-anonymous-heir-control", {MAIN: ONE_BROKEN, HEIR: CONTRACT % "", A: ANON, B: impl("BCalcTest", "half")}, CONTRACT_CHANGE)
# a second top-level class in a helper file, which Surefire runs by its own name
HELPERS = "package demo;\nclass Helpers {}\nclass ZCalcTest extends AbstractCalcTest {\n    int half(int n) { return Calc.half(n); }\n}\n"
shape("r6-helpers-second-class", {MAIN: ONE_BROKEN, HEIR: CONTRACT % "", A: impl("ACalcTest", "other"), t("Helpers"): HELPERS}, CONTRACT_CHANGE)
# 66 abstract classes between the file and the class that runs its test: the walk stops at 64 and says so
DEEP_CHAIN = {t("Deep%d" % i): J5 + "abstract class Deep%d extends %s {}\n" % (i, "AbstractCalcTest" if i == 0 else "Deep%d" % (i - 1)) for i in range(66)}
shape("r6-deep-chain", dict(DEEP_CHAIN, **{MAIN: ONE_BROKEN, HEIR: CONTRACT % "", A: impl("ACalcTest", "other"),
                                          t("DeepCalcTest"): J5 + "class DeepCalcTest extends Deep65 {\n    int half(int n) { return Calc.half(n); }\n}\n"}),
      CONTRACT_CHANGE)
# test classes packaged for other modules; an old Surefire whose default names were fewer; a second execution of Surefire
TEST_JAR_POM = POM.replace("</plugins></build>", "    <plugin><groupId>org.apache.maven.plugins</groupId><artifactId>maven-jar-plugin</artifactId><version>3.4.2</version>"
                           "<executions><execution><goals><goal>test-jar</goal></goals></execution></executions></plugin>\n  </plugins></build>") % ""
shape("r6-test-jar", FAILING_BASE, FAILING_CHANGE, pom=TEST_JAR_POM)
shape("r6-surefire-old", FAILING_BASE, FAILING_CHANGE, pom=POM.replace("<version>3.5.2</version>%s", "<version>2.12.4</version>%s") % "")
shape("r6-second-execution", FAILING_BASE, FAILING_CHANGE,
      pom=POM % "<executions><execution><id>slow</id><goals><goal>test</goal></goals><configuration><includes><include>**/*Check.java</include></includes></configuration></execution></executions>")
shape("r6-skiptests-property", FAILING_BASE, FAILING_CHANGE, pom=POM.replace("<properties>", "<properties><skipTests>true</skipTests>") % "")
# the control: the default build, a contract test that fails before in ACalcTest and after in BCalcTest, which the build runs: the build's check
# fails, and is right to (main does not look at BCalcTest)
shape("r6-default-failing", FAILING_BASE, FAILING_CHANGE)

# --- Round 6, the fresh tester's first round: what the effective model alone does not show
SKIP_B = {"skip.txt": "**/BCalcTest.java\n"}
# a step before the tests sets surefire.excludesFile as a property of the project while the build runs (properties-maven-plugin)
PROPS_POM = POM.replace("</plugins></build>", "    <plugin><groupId>org.codehaus.mojo</groupId><artifactId>properties-maven-plugin</artifactId><version>1.2.1</version>"
                        "<executions><execution><phase>initialize</phase><goals><goal>read-project-properties</goal></goals>"
                        "<configuration><files><file>${project.basedir}/test.properties</file></files></configuration></execution></executions></plugin>\n"
                        "  </plugins></build>") % ""
shape("q1-props-plugin", dict(FAILING_BASE, **SKIP_B, **{"test.properties": "surefire.excludesFile=skip.txt\n"}), FAILING_CHANGE, pom=PROPS_POM)
# .mvn/jvm.config gives the property through a java @argfile
shape("q1-jvm-argfile", dict(FAILING_BASE, **SKIP_B, **{".mvn/jvm.config": "@.mvn/args\n", ".mvn/args": "-Dsurefire.excludesFile=skip.txt\n"}), FAILING_CHANGE)
# a profile turned on by the property test, which the check itself passes (-Dtest=), and not by the build: it runs a class the build keeps off
DISABLED = dict(FAILING_BASE)
DISABLED[B] = impl("BCalcTest", "other").replace("class BCalcTest", "@Disabled class BCalcTest")
TEST_PROFILE_POM = (POM % "").replace("</project>", "  <profiles><profile><id>one-test</id><activation><property><name>test</name></property></activation>"
                                      "<build><plugins><plugin><groupId>org.apache.maven.plugins</groupId><artifactId>maven-surefire-plugin</artifactId>"
                                      "<configuration><systemPropertyVariables><junit.jupiter.conditions.deactivate>org.junit.*DisabledCondition"
                                      "</junit.jupiter.conditions.deactivate></systemPropertyVariables></configuration></plugin></plugins></build>"
                                      "</profile></profiles>\n</project>")
shape("q1-profile-on-test", DISABLED, FAILING_CHANGE, pom=TEST_PROFILE_POM)
# module m2 compiles and runs the test sources of m1 (testSourceDirectory ../m1/src/test/java) on its own Calc, with no test-jar
M2_SHARED = mod_pom("m2").replace("<build><plugins>", "<build><testSourceDirectory>../m1/src/test/java</testSourceDirectory><plugins>")
shape("q1-shared-test-sources", {"m1/pom.xml": mod_pom("m1"), "m2/pom.xml": M2_SHARED, "m1/" + MAIN: FIXED, "m2/" + MAIN: BROKEN,
                                 "m1/" + HEIR: HEIR_BASE % "", "m1/" + A: sub("ACalcTest")},
      {"m2/" + MAIN: FIXED, "m1/" + HEIR: HEIR_BASE % HALVES}, pom=PARENT2)
# the pom as it was keeps BCalcTest out, the change takes that out: after the change the build runs BCalcTest (the build is right to fail)
EXCL_POM = POM % "<configuration><excludes><exclude>**/BCalcTest.java</exclude></excludes></configuration>"
shape("q1-old-side-excludes", dict(FAILING_BASE, **{"pom.xml": EXCL_POM}), dict(FAILING_CHANGE, **{"pom.xml": POM % ""}), pom=EXCL_POM)
# a @Nested class of a class that extends the file, named $1More (a $ and a digit, as an anonymous class is named), and the same named MoreTest
NESTED_HEIR = "    @Nested class %s extends AbstractCalcTest {\n        int half(int n) { return Calc.half(n); }\n    }\n"
shape("q1-dollar-nested", {MAIN: ONE_BROKEN, HEIR: CONTRACT % "", A: impl("ACalcTest", "other", NESTED_HEIR % "$1More")}, {MAIN: ALL_FIXED, HEIR: CONTRACT % C_HALVES})
shape("q1-dollar-nested-control", {MAIN: ONE_BROKEN, HEIR: CONTRACT % "", A: impl("ACalcTest", "other", NESTED_HEIR % "MoreTest")},
      {MAIN: ALL_FIXED, HEIR: CONTRACT % C_HALVES})

# --- round 2 of the fresh tester (q2): what the build reads beyond the model, a model that changes with the clock, a test of a file's own
# Maven 4 reads .mvn/maven-user.properties (Maven 3 ignores it, so the build here runs BCalcTest: the check gives main's answer, not a guess)
shape("q2-maven4-user-properties", dict(FAILING_BASE, **SKIP_B, **{".mvn/maven-user.properties": "surefire.excludesFile=skip.txt\n"}), FAILING_CHANGE)
# .mvn/jvm.config reads a file of JVM options, which gives the property
shape("q2-jvm-vmoptions", dict(FAILING_BASE, **SKIP_B, **{".mvn/jvm.config": "-XX:VMOptionsFile=.mvn/vm.options\n", ".mvn/vm.options": "-Dsurefire.excludesFile=skip.txt\n"}),
      FAILING_CHANGE)
# the time of the build in a property: the model differs from call to call by the clock alone, so pass B still runs BCalcTest (the build is right to fail)
STAMP_POM = (POM % "").replace("<properties>", "<properties>\n    <stamp>${maven.build.timestamp}</stamp>")
shape("q2-build-timestamp", dict(FAILING_BASE, **{"pom.xml": STAMP_POM}), FAILING_CHANGE, pom=STAMP_POM)
# a test of TwoCalcTest's own fails before and after the change, which touches neither: it is not judged, so the check passes as main does
OWN = "    @Test void own() { assertEquals(3, Calc.half(4)); }\n"
shape("q2-heir-own-fails", {MAIN: ONE_BROKEN, HEIR: CONTRACT % "", ONE: impl("OneCalcTest", "half"), TWO: impl("TwoCalcTest", "half", OWN)},
      {MAIN: ALL_FIXED, HEIR: CONTRACT % C_HALVES})
# the control: the own test passed before and fails after the change (the change broke it, as half(6) is 3 now), and fails the check
OWN_BROKEN = "    @Test void own() { assertEquals(2, Calc.half(6)); }\n"
shape("q2-heir-own-broken", {MAIN: ONE_BROKEN, HEIR: CONTRACT % "", ONE: impl("OneCalcTest", "half"), TWO: impl("TwoCalcTest", "half", OWN_BROKEN)},
      {MAIN: ALL_FIXED, HEIR: CONTRACT % C_HALVES})
