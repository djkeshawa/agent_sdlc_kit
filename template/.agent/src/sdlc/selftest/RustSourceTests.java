package sdlc.selftest;

import static sdlc.selftest.Asserts.check;

import java.util.List;
import java.util.Random;
import java.util.stream.Collectors;

import sdlc.check.RustSource;
import sdlc.check.RustSource.Fn;
import sdlc.check.RustSource.Part;
import sdlc.check.RustSource.Reading;

// The reader of one Rust file: its test functions with their module path, lines, attributes and assertions, its other functions,
// its test parts, its text without them, and when it is not sure. The texts are small Rust files; the names they give were
// compared once by hand with what cargo test -- --list prints for the same texts.
final class RustSourceTests {
    private RustSourceTests() {}

    static void run() {
        library();
        testsFolder();
        nested();
        attributes();
        qualifiers();
        conditions();
        lostTest();
        traps();
        wholeFile();
        moduleFile();
        proptest();
        assertions();
        unsure();
        noThrow();
    }

    private static final String LIB = """
            //! A small library.

            /// Adds two numbers.
            pub fn add(a: i32, b: i32) -> i32 {
                a + b
            }

            fn brace() -> &'static str { "}" }

            #[cfg(test)]
            mod tests {
                use super::*;

                #[test]
                fn adds() {
                    assert_eq!(add(1, 2), 3);
                    assert!(add(0, 0) == 0);
                }

                #[test]
                #[ignore]
                fn slow() {
                    assert_ne!(add(1, 1), 3);
                }
            }
            """;

    static String names(Reading r) {
        return r.tests().stream().map(Fn::path).collect(Collectors.joining(","));
    }

    static String plain(Reading r) {
        return r.functions().stream().filter(f -> !f.test()).map(Fn::path).collect(Collectors.joining(","));
    }

    static Fn fn(Reading r, String path) {
        return r.functions().stream().filter(f -> f.path().equals(path)).findFirst().orElse(null);
    }

    static String parts(Reading r) {
        return r.testParts().stream().map(p -> p.first() + "-" + p.last()).collect(Collectors.joining(","));
    }

    private static boolean at(Fn f, int first, int last) {
        return f != null && f.first() == first && f.last() == last;
    }

    private static void library() {
        Reading r = RustSource.read(LIB);
        check("rust source: a library's inline tests are named by their module", r.unsure() == null && names(r).equals("tests::adds,tests::slow"));
        Fn adds = fn(r, "tests::adds"), slow = fn(r, "tests::slow");
        check("rust source: a test's lines hold its attributes", at(adds, 14, 18) && at(slow, 20, 24));
        check("rust source: #[ignore] marks a test ignored", adds != null && !adds.ignored() && slow != null && slow.ignored() && slow.condition().isEmpty());
        check("rust source: the assertions of each test are counted", adds != null && adds.assertions() == 2 && slow != null && slow.assertions() == 1);
        check("rust source: the code's functions are not tests", plain(r).equals("add,brace") && at(fn(r, "add"), 3, 6) && at(fn(r, "brace"), 8, 8));
        check("rust source: the test module and each test are test parts", parts(r).equals("10-25,14-18,20-24") && r.holdsTests());
        check("rust source: a line is or is not in a test part", r.inTestPart(10) && r.inTestPart(12) && r.inTestPart(25) && !r.inTestPart(9) && !r.inTestPart(5)
                && !r.inTestPart(26) && !r.inTestPart(0));
        check("rust source: the code without its tests, a line per line of code", ("//! A small library.\n/// Adds two numbers.\npub fn add(a: i32, b: i32) -> i32 {\na + b\n}\n"
                + "fn brace() -> &'static str { \"}\" }").equals(r.code()));
        String more = LIB.replace("    #[test]\n    #[ignore]", "    #[test]\n    fn added() { assert!(false); }\n\n    #[test]\n    #[ignore]");
        check("rust source: another test leaves the code the same", RustSource.read(more).code().equals(r.code()) && names(RustSource.read(more)).equals("tests::adds,tests::added,tests::slow"));
        check("rust source: a changed line of code changes the code", !RustSource.read(LIB.replace("a + b", "a - b")).code().equals(r.code()));
        String commented = LIB.replace("    a + b\n", "        a /* sum */ + b // the sum\n\n\n    // more\n").replace("fn brace", "/* a\n block */\nfn   brace");
        check("rust source: comments, blank lines and indents leave the code the same", RustSource.read(commented).code().equals(r.code()));
        check("rust source: a doc comment is code (it may hold a doctest)", !RustSource.read(LIB.replace("Adds two", "Adds 2")).code().equals(r.code()));
        check("rust source: Windows line ends read the same", RustSource.read(LIB.replace("\n", "\r\n")).code().equals(r.code())
                && names(RustSource.read(LIB.replace("\n", "\r\n"))).equals("tests::adds,tests::slow") && at(fn(RustSource.read(LIB.replace("\n", "\r\n")), "tests::slow"), 20, 24));
    }

    private static void testsFolder() {
        Reading r = RustSource.read("""
                use mylib::add;

                fn setup() -> i32 {
                    1
                }

                #[test]
                fn it_adds() {
                    assert_eq!(add(setup(), 1), 2);
                }

                #[test]
                fn it_adds_again() { assert!(true) }
                """);
        check("rust source: tests at the top of a file have no module path", names(r).equals("it_adds,it_adds_again") && at(fn(r, "it_adds"), 7, 10));
        check("rust source: a helper beside top-level tests is not a test", plain(r).equals("setup") && parts(r).equals("7-10,12-13") && !r.inTestPart(3));
    }

    private static void nested() {
        Reading r = RustSource.read("""
                mod a {
                    pub mod b {
                        #[cfg(test)]
                        mod tests {
                            #[test]
                            fn deep() {}
                        }
                    }

                    #[test]
                    fn mid() {}

                    fn plain() {}
                }

                impl Thing {
                    #[test]
                    fn method() {}
                    #[cfg(test)]
                    fn only_in_tests() {}
                }

                fn outer() {
                    #[test]
                    fn inner() {}
                }
                """);
        check("rust source: nested inline modules make the path", names(r).equals("a::b::tests::deep,a::mid"));
        check("rust source: methods and functions in a body are not module functions", plain(r).equals("a::plain,outer"));
        check("rust source: a #[cfg(test)] item in an impl is a test part", r.inTestPart(19) && r.inTestPart(20) && !r.inTestPart(17) && !r.inTestPart(24));
    }

    private static void attributes() {
        Reading r = RustSource.read("""
                #[cfg(test)]
                mod tests {
                    #[tokio::test]
                    async fn plain_tokio() {}

                    #[tokio::test(flavor = "multi_thread", worker_threads = 2)]
                    async fn threaded() {}

                    #[rstest]
                    fn with_rstest() {}

                    #[test_case(1, 2)]
                    #[test_case(3, 4)]
                    fn with_cases(a: i32, b: i32) { assert!(a < b); }

                    #[test]
                    #[should_panic(expected = "x")]
                    fn panics() { panic!("x"); }

                    #[test_log::test]
                    fn logged() {}

                    #[wasm_bindgen_test]
                    fn wasm() {}

                    #[quickcheck]
                    fn qc(x: u8) -> bool { x == x }

                    #[test] pub(crate) fn visible() {}

                    #[cfg(test)]
                    fn not_a_test() {}

                    #[inline]
                    fn helper() {}
                }
                """);
        check("rust source: test attributes of other crates make tests", names(r).equals(
                "tests::plain_tokio,tests::threaded,tests::with_rstest,tests::with_cases,tests::panics,tests::logged,tests::wasm,tests::qc,tests::visible"));
        check("rust source: other attributes do not", plain(r).equals("tests::not_a_test,tests::helper"));
        Fn panics = fn(r, "tests::panics"), cases = fn(r, "tests::with_cases");
        check("rust source: #[should_panic(expected = ...)] is seen", panics != null && panics.shouldPanic() && cases != null && !cases.shouldPanic());
        check("rust source: #[test_case] lines start at the first case", at(cases, 12, 14) && cases.assertions() == 1 && at(fn(r, "tests::visible"), 29, 29));
    }

    private static void qualifiers() {
        Reading r = RustSource.read("""
                pub(crate) const unsafe extern "C" fn qualified<T: Clone>(t: T) -> T where T: Copy { t }
                extern "C" { fn foreign(x: i32); }
                extern crate core;
                unsafe impl Send for X {}
                const _: () = { fn hidden() {} };
                static S: &str = "{";
                struct P { a: u8 }
                struct Q(u8);
                enum E { A { x: u8 }, B }
                union U { a: u8 }
                trait T { fn required(&self); fn provided(&self) {} }
                type Alias = Vec<u8>;
                use std::{fmt, io};
                macro_rules! make { ($n:ident) => { #[test] fn $n() {} }; () => { #[test] fn fixed() {} } }
                make!(generated);
                pub async fn later() {}
                #[test]
                fn last() {}
                """);
        check("rust source: qualifiers before fn and other items around it", r.unsure() == null && plain(r).equals("qualified,later") && names(r).equals("last"));
        check("rust source: a macro_rules! body is not read", fn(r, "fixed") == null && parts(r).equals("17-18"));
    }

    private static final String CONDITIONS = """
            #[cfg(test)]
            mod tests {
                #[test]
                #[ignore = "too slow"]
                fn why() {}

                #[test]
                #[cfg_attr(windows, ignore)]
                fn not_on_windows() {}

                #[test]
                #[cfg(any())]
                fn never() {}
            }

            #[cfg(feature = "slow")]
            mod slow {
                #[test]
                fn heavy() {}
            }

            #[cfg(all(test, feature = "slow"))]
            mod slow_tests {
                #[test]
                #[cfg_attr(
                    target_os = "macos",
                    ignore = "flaky"
                )]
                fn heavier() {}
            }
            """;

    private static void conditions() {
        Reading r = RustSource.read(CONDITIONS);
        check("rust source: tests under conditions are listed", names(r).equals("tests::why,tests::not_on_windows,tests::never,slow::heavy,slow_tests::heavier"));
        Fn why = fn(r, "tests::why"), windows = fn(r, "tests::not_on_windows"), never = fn(r, "tests::never");
        check("rust source: #[ignore = \"why\"] is ignored", why != null && why.ignored() && why.condition().isEmpty());
        check("rust source: an ignore under cfg_attr is a condition, not ignored", windows != null && !windows.ignored() && windows.condition().equals("#[cfg_attr(windows, ignore)]"));
        check("rust source: #[cfg(any())] on a test is its condition", never != null && never.condition().equals("#[cfg(any())]"));
        Fn heavy = fn(r, "slow::heavy"), heavier = fn(r, "slow_tests::heavier");
        check("rust source: a module's cfg is the condition of its tests", heavy != null && heavy.condition().equals("#[cfg(feature = \"slow\")]"));
        check("rust source: conditions of the module and the test, on one line", heavier != null && !heavier.ignored()
                && heavier.condition().equals("#[cfg(all(test, feature = \"slow\"))] #[cfg_attr( target_os = \"macos\", ignore = \"flaky\" )]"));
        check("rust source: a module under another cfg is not a test part, cfg(all(test, ...)) is", !r.inTestPart(17) && r.inTestPart(19) && r.inTestPart(23)
                && parts(r).equals("1-14,3-5,7-9,11-13,18-19,22-30,24-29"));
    }

    private static void lostTest() {
        Reading before = RustSource.read("mod tests {\n    #[test]\n    fn adds() {}\n}\n");
        Reading after = RustSource.read("mod tests {\n    fn adds() {}\n}\n");
        Fn was = fn(before, "tests::adds"), now = fn(after, "tests::adds");
        check("rust source: a function that lost #[test] keeps its path and name", was != null && was.test() && now != null && !now.test() && after.tests().isEmpty());
        check("rust source: losing #[test] changes the code", !before.code().equals(after.code()) && before.code().equals("mod tests {\n}") && !after.holdsTests());
    }

    private static final String TRAPS = """
            // #[test] fn in_line_comment() {}
            /* outer /* #[test] fn nested() { */ still a comment } */
            /// doc #[test] {
            fn strings() {
                let a = "#[test] fn in_string() { \\" }";
                let b = r#"#[test] fn in_raw() " { "#;
                let c = r##"a "# still raw { "##;
                let d = r"C:\\{dir}\\";
                let e = b"{"; let f = br"}"; let g = c"{"; let h = cr#"}"#;
                let i = '{'; let j = '}'; let k = '\\''; let l = '\\u{1F600}'; let m = b'{'; let n = '"'; let o = '\\\\';
                let p = "line
            break }";
            }

            fn lifetimes<'a>(x: &'a str) -> &'a str {
                'outer: loop {
                    break 'outer;
                }
                x
            }

            #[test]
            fn real() {}
            """;

    private static void traps() {
        Reading r = RustSource.read(TRAPS);
        check("rust source: #[test] and braces in comments, strings and chars do not count", r.unsure() == null && names(r).equals("real")
                && plain(r).equals("strings,lifetimes"));
        check("rust source: a doc comment starts its function, a string may span lines", at(fn(r, "strings"), 3, 13) && at(fn(r, "lifetimes"), 15, 20) && at(fn(r, "real"), 22, 23));
        check("rust source: a /* */ comment nested in another hides what follows its */", RustSource.read("/* a /* b */ { */\nfn f() {}\n").unsure() == null
                && plain(RustSource.read("/* a /* b */ { */\nfn f() {}\n")).equals("f"));
        check("rust source: /**/ and /*** are plain comments, /** is a doc comment", RustSource.read("/**/ /*** x */ fn a() {}").code().equals("fn a() {}")
                && RustSource.read("/** x */ fn a() {}").code().equals("/** x */ fn a() {}") && RustSource.read("//// x\nfn a() {}").code().equals("fn a() {}"));
        check("rust source: a raw identifier is a name", plain(RustSource.read("fn r#match() {}\n")).equals("r#match"));
        check("rust source: a shebang line and a byte order mark are passed", names(RustSource.read("\uFEFF#!/usr/bin/env cargo-script\n#[test]\nfn a() {}\n")).equals("a")
                && at(fn(RustSource.read("#!/usr/bin/env x\n#[test]\nfn a() {}\n"), "a"), 2, 3));
    }

    private static void wholeFile() {
        Reading r = RustSource.read("""
                //! Integration helpers, built only for tests.
                #![cfg(test)]

                use super::*;

                #[test]
                fn a() {}
                """);
        check("rust source: #![cfg(test)] makes the whole file a test part", r.holdsTests() && parts(r).startsWith("1-7") && r.inTestPart(1) && r.inTestPart(4)
                && r.code().isEmpty() && names(r).equals("a"));
        Reading feature = RustSource.read("#![cfg(feature = \"x\")]\n#[test]\nfn b() {}\n");
        Fn b = fn(feature, "b");
        check("rust source: an inner cfg other than test is the condition of the file's tests", b != null && b.condition().equals("#![cfg(feature = \"x\")]")
                && parts(feature).equals("2-3") && feature.code().equals("#![cfg(feature = \"x\")]"));
    }

    private static void moduleFile() {
        Reading r = RustSource.read("pub fn f() {}\n\n#[cfg(test)] mod tests;\n");
        check("rust source: #[cfg(test)] mod tests; is a test part of one line", r.holdsTests() && parts(r).equals("3-3") && r.tests().isEmpty() && plain(r).equals("f")
                && r.code().equals("pub fn f() {}"));
        Reading other = RustSource.read("mod other;\nmod inner { #![cfg(test)] fn helper() {} }\n");
        check("rust source: mod name; alone holds no tests, an inner #![cfg(test)] makes its module a test part", parts(other).equals("2-2") && other.code().equals("mod other;"));
    }

    private static void proptest() {
        Reading r = RustSource.read("""
                use proptest::prelude::*;

                proptest! {
                    #![proptest_config(ProptestConfig::with_cases(10))]

                    #[test]
                    fn roundtrip(x in 0..10u32) {
                        prop_assert!(x < 10);
                        prop_assert_eq!(x, x);
                    }
                }
                """);
        Fn f = fn(r, "roundtrip");
        check("rust source: a #[test] in a macro call's braces is a test of the module", names(r).equals("roundtrip") && at(f, 6, 10) && f.assertions() == 2);
        Reading cfgIf = RustSource.read("cfg_if::cfg_if! {\n    if #[cfg(unix)] {\n        mod tests {\n            #[test]\n            fn u() {}\n        }\n    }\n}\n");
        check("rust source: braces inside a macro call are read for tests", names(cfgIf).equals("tests::u"));
    }

    private static void assertions() {
        Reading r = RustSource.read("""
                #[test]
                fn counts() {
                    assert!(true);
                    assert_eq!(1, 1); assert_ne!(1, 2);
                    debug_assert!(true); debug_assert_eq!(1, 1);
                    assert_matches!(Some(1), Some(_));
                    pretty_assertions::assert_eq!(1, 1);
                    // assert!(false);
                    /* assert!(false); */
                    let s = "assert!(x)";
                    let assert = 1;
                    my_assert(1);
                    assert_ok!(Ok::<(), ()>(()));
                    prop_assert!(true);
                }
                """);
        Fn f = fn(r, "counts");
        check("rust source: assertion macros are counted, not those in comments or strings", f != null && f.assertions() == 9);
    }

    private static boolean unsure(String text, String why) {
        Reading r = RustSource.read(text);
        return r.unsure() != null && r.unsure().contains(why) && r.functions().isEmpty() && r.testParts().isEmpty() && r.code() == null;
    }

    private static void unsure() {
        check("rust source: an unclosed brace is unsure", unsure("fn a() {\n    let x = 1;\n", "line 1: a { that is never closed"));
        check("rust source: a brace that closes nothing is unsure", unsure("fn a() {}\n}\n", "line 2: a } that closes nothing"));
        check("rust source: a ) that closes a { is unsure", unsure("fn a() {\n)\n", "line 2: a ) that closes the { of line 1"));
        check("rust source: an unclosed string is unsure", unsure("fn a() {\n    let s = \"abc; }\n", "line 2: a string that is never closed"));
        check("rust source: an unclosed raw string is unsure", unsure("fn a() { let s = r#\"abc\"; }\n", "line 1: a string that is never closed"));
        check("rust source: an unclosed block comment is unsure", unsure("fn a() {}\n/* a /* b */\n", "line 2: a block comment that is never closed"));
        check("rust source: a quote that is neither char nor lifetime is unsure", unsure("fn a() { let c = ' ; }\n", "line 1: a quote")
                && unsure("fn a() { let c = '\\n; }\n", "line 1: a quote") && unsure("'", "line 1: a quote"));
        check("rust source: an over-long line is unsure", unsure("fn a() {}\n// " + "x".repeat(RustSource.MAX_LINE) + "\n", "line 2 is longer than"));
        check("rust source: an over-size text is unsure", unsure("x\n".repeat(RustSource.MAX_CHARS / 2 + 1), "larger than 2 MB"));
        check("rust source: modules nested too deep are unsure", unsure("mod a {\n".repeat(10_000) + "}\n".repeat(10_000), "nested deeper than"));
        check("rust source: no text is unsure", unsure(null, "no text"));
    }

    private static void noThrow() {
        Reading empty = RustSource.read("");
        check("rust source: an empty text is read", empty.unsure() == null && empty.functions().isEmpty() && empty.code().isEmpty() && !empty.holdsTests());
        check("rust source: a text of only } is unsure", unsure("}}}}}}", "closes nothing"));
        check("rust source: 10 000 nested { are unsure, not a crash", unsure("{\n".repeat(10_000), "never closed")
                && RustSource.read("{\n".repeat(10_000) + "}\n".repeat(10_000)).unsure() == null);
        String[] bits = {"{", "}", "(", ")", "[", "]", "#", "!", "'", "\"", "r", "b", "c", "/", "*", "\\", "\n", " ", "fn ", "mod ", "a", "::", ";", "r#\"", "\"#", "'a'",
            "#[test]", "#[cfg(test)]", "#![cfg(test)]", "assert!", "/*", "*/", "//", "'\\u{1}'", "x!{", "impl ", "\r", "\uD83D\uDE00", "\uD83D", "0.5", "1..2", "'a"};
        Random random = new Random(7);
        int failed = 0;
        for (int round = 0; round < 3000; round++) {
            StringBuilder b = new StringBuilder();
            for (int k = random.nextInt(60); k > 0; k--) b.append(bits[random.nextInt(bits.length)]);
            try {
                Reading r = RustSource.read(b.toString());
                if (r.unsure() == null == (r.code() == null)) failed++;
            } catch (RuntimeException | StackOverflowError e) {
                failed++;
            }
        }
        check("rust source: random texts never throw, each read or unsure", failed == 0);
        String big = "#[test] fn t() { assert!(x); let s = r#\"{\"#; }\n".repeat(RustSource.MAX_CHARS / 50);
        long start = System.nanoTime();
        Reading r = RustSource.read(big);
        check("rust source: a text near the size bound is read in one pass", r.unsure() == null && r.tests().size() == RustSource.MAX_CHARS / 50
                && System.nanoTime() - start < 20_000_000_000L);
        List<Part> parts = r.testParts();
        check("rust source: its parts are in order", parts.get(0).first() == 1 && parts.get(parts.size() - 1).first() == RustSource.MAX_CHARS / 50);
    }
}
