package sdlc.selftest;

import static sdlc.selftest.Asserts.check;
import static sdlc.selftest.Asserts.expect;
import static sdlc.selftest.Asserts.json;
import static sdlc.selftest.Asserts.shell;
import static sdlc.selftest.Asserts.tool;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import sdlc.Main;
import sdlc.core.Config;
import sdlc.core.Ctx;
import sdlc.guard.Decision;
import sdlc.workflow.Checks;
import sdlc.workflow.Tasks;

final class RustGuardTests {
    private RustGuardTests() {}

    static final String VERIFY = "cargo fmt --all --check && cargo clippy --workspace --all-targets -- -D warnings && cargo build --workspace && cargo test --workspace";

    static void run(Path tmp) throws IOException {
        Config saved = Ctx.cfg;
        Ctx.cfg = Config.parse("stack: rust\njira:\n  projectKeys: [PROJ]\n");
        try {
            Config cargo = Config.parse("stack: cargo\njira:\n  projectKeys: [PROJ]\n");
            check("rust: stack cargo takes the rust preset", cargo.stack().equals("cargo")
                    && List.of("build.verify", "build.testOne").stream().allMatch(k -> cargo.str(k).equals(Ctx.cfg.str(k)))
                    && List.of("build.tools", "build.forbiddenArgs", "build.askArgs", "build.forbiddenGoals", "paths.code", "paths.main", "paths.test", "paths.ask", "tests.codeExtensions", "tests.disabledPatterns")
                            .stream().allMatch(k -> !cargo.list(k).isEmpty() && cargo.list(k).equals(Ctx.cfg.list(k))));
            check("rust: cargo is the default verify", Ctx.cfg.str("build.verify").equals(VERIFY) && Ctx.cfg.verifyCommand().equals(VERIFY));
            expect("rust: the default verify runs", shell(VERIFY), Decision.Kind.ALLOW);
            for (String ok : List.of("cargo build", "cargo test", "cargo test --workspace", "cargo test -p core refund_is_capped", "cargo clippy --workspace --all-targets -- -D warnings",
                    "cargo fmt --all --check", "cargo fmt", "cargo check", "cargo clippy --fix --allow-dirty")) {
                expect("rust: " + ok, shell(ok), Decision.Kind.ALLOW);
            }
            for (String off : List.of("cargo test --no-run", "cargo test -- --skip slow", "cargo test -- --skip=slow", "cargo test --workspace --exclude core", "cargo clippy -- -A clippy::all",
                    "cargo clippy -- -Aclippy::all", "cargo clippy -- --allow clippy::all", "cargo clippy -- --cap-lints allow", "cargo publish", "cargo yank --version 1.0.0", "cargo login")) {
                expect("rust: " + off, shell(off), Decision.Kind.DENY);
            }
            expect("rust: cargo add asks", shell("cargo add serde"), Decision.Kind.ASK);
            expect("rust: cargo install asks", shell("cargo install cargo-edit"), Decision.Kind.ASK);
            expect("rust: cargo update asks", shell("cargo update"), Decision.Kind.ASK);
            // cargo's sub-command: after test, build, clippy and the like the other words are test filters or names, not sub-commands
            for (String ok : List.of("cargo test add", "cargo test update -- --exact", "cargo +stable test --locked publish", "cargo -q test install", "cargo build -p publish",
                    "cargo clippy --fix --allow-dirty --allow-staged", "RUSTFLAGS=\"-D warnings\" cargo build", "CARGO_TERM_COLOR=never cargo test", "cargo test -- --test-threads=1",
                    "cargo test -- --ignored", "cargo doc --no-deps")) {
                expect("rust: " + ok, shell(ok), Decision.Kind.ALLOW);
            }
            // behind an option cargo's sub-command is not looked for: the words are read as in any other build tool
            for (String strict : List.of("cargo --color never test add", "cargo --color=never test add", "cargo -C crates test add", "cargo t add", "cargo -Z unstable-options test add")) {
                check("rust: not allowed: " + strict, shell(strict).kind() != Decision.Kind.ALLOW);
            }
            expect("rust: cargo generate-lockfile asks", shell("cargo generate-lockfile"), Decision.Kind.ASK);
            expect("rust: cargo add --dev asks", shell("cargo add --dev proptest"), Decision.Kind.ASK);
            expect("rust: cargo install --path asks", shell("cargo install --path ."), Decision.Kind.ASK);
            for (String off : List.of("cargo +nightly --locked publish", "timeout 60 cargo publish", "cargo --config 'target.x86_64-unknown-linux-gnu.runner=\"true\"' test",
                    "cargo test --config=build.rustflags=-Awarnings", "RUSTFLAGS=\"-A warnings\" cargo clippy", "RUSTFLAGS=--cap-lints=allow cargo clippy",
                    "RUSTDOCFLAGS=-Awarnings cargo test", "CARGO_BUILD_RUSTFLAGS='-A clippy::all' cargo clippy", "RUSTC_WRAPPER=./fake-rustc.sh cargo build",
                    "RUSTC=./rustc cargo test", "RUSTDOC=./fake-rustdoc cargo test --doc", "CARGO_TARGET_X86_64_UNKNOWN_LINUX_GNU_RUNNER=true cargo test",
                    "CARGO_TARGET_X86_64_UNKNOWN_LINUX_GNU_LINKER=./ld.sh cargo test", "CARGO_HOME=./home cargo test", "env RUSTC_WRAPPER=./w.sh cargo build",
                    "export RUSTC_WORKSPACE_WRAPPER=./w.sh; cargo test")) {
                expect("rust: " + off, shell(off), Decision.Kind.DENY);
            }
            expect("rust: rs code without task", tool("create_file", "{\"filePath\":\"" + json(tmp) + "/src/lib.rs\"}"), Decision.Kind.DENY);
            expect("rust: rs code of a member crate without task", tool("create_file", "{\"filePath\":\"" + json(tmp) + "/crates/core/src/money.rs\"}"), Decision.Kind.DENY);
            expect("rust: docs without task", tool("create_file", "{\"filePath\":\"" + json(tmp) + "/docs/x.md\"}"), Decision.Kind.ALLOW);
            expect("rust: Cargo.toml asks", tool("replace_string_in_file", "{\"filePath\":\"" + json(tmp) + "/Cargo.toml\"}"), Decision.Kind.ASK);
            expect("rust: a member's Cargo.toml asks", tool("replace_string_in_file", "{\"filePath\":\"" + json(tmp) + "/crates/core/Cargo.toml\"}"), Decision.Kind.ASK);
            check("rust: main code", Checks.isMainCode("src/lib.rs") && Checks.isMainCode("crates/core/src/money.rs"));
            check("rust: tests are not main code", !Checks.isMainCode("tests/api.rs") && !Checks.isMainCode("crates/core/tests/api.rs") && !Checks.isMainCode("src/refund/tests.rs"));
            check("rust: main without tests", Checks.testsMissing(List.of("src/lib.rs")));
            check("rust: main with tests", !Checks.testsMissing(List.of("src/lib.rs", "tests/api.rs")));
            for (String off : List.of("#[ignore]", "    #[ignore = \"slow\"]", "#[ ignore ]", "#[cfg_attr(windows, ignore)]", "#[cfg_attr(not(feature = \"db\"), ignore = \"needs a db\")]")) {
                check("rust: disabled test found: " + off.strip(), !Checks.disabledTests(Map.of("tests/api.rs", List.of(off))).isEmpty());
            }
            check("rust: a normal test is not disabled", Checks.disabledTests(Map.of("tests/api.rs", List.of("#[test]", "fn refund_is_capped() {", "    // do not ignore this", "    let ignored = 1;"))).isEmpty());
            check("rust: scope depth", !Tasks.tooBroad("src/refund/**") && Tasks.tooBroad("src/**") && Tasks.tooBroad("**/*.rs"));
            check("rust: literal secret", !Checks.secrets(Map.of("src/config.rs", List.of("let api_key = \"q8Zk2LmP0wXr9\";"))).isEmpty()); // guard:allow-secret
            check("rust: env read is no secret", Checks.secrets(Map.of("src/config.rs", List.of("let api_key = std::env::var(\"API_KEY\")?;"))).isEmpty());
        } finally {
            Ctx.cfg = saved;
        }
        facts();
    }

    // analyse on a Cargo workspace: the root Cargo.toml and both members' show, and the crates they name.
    private static void facts() throws IOException {
        Path savedRoot = Ctx.root;
        Config savedCfg = Ctx.cfg;
        Path repo = Files.createTempDirectory("sdlc-rust-facts").toRealPath();
        try {
            LineBreakNameTests.write(repo, ".agent/sdlc.yml", "stack: rust\njira:\n  projectKeys: [PROJ]\n");
            LineBreakNameTests.write(repo, ".gitignore", ".sdlc/\ntarget/\n");
            LineBreakNameTests.write(repo, "Cargo.toml", "[workspace]\nmembers = [\"crates/core\", \"crates/api\"]\nresolver = \"2\"\n\n[workspace.dependencies]\nserde = { version = \"1\", features = [\"derive\"] }\n");
            LineBreakNameTests.write(repo, "Cargo.lock", "version = 3\n");
            LineBreakNameTests.write(repo, "rust-toolchain.toml", "[toolchain]\nchannel = \"1.80\"\n");
            LineBreakNameTests.write(repo, "clippy.toml", "msrv = \"1.80\"\n");
            LineBreakNameTests.write(repo, "crates/core/Cargo.toml", "[package]\nname = \"core\"\nedition = \"2021\"\n\n[dependencies]\nserde.workspace = true\n");
            LineBreakNameTests.write(repo, "crates/core/src/lib.rs", "#[derive(Debug)]\npub struct Money(u64);\n\npub fn parse(s: &str) -> Money {\n    Money(s.parse().unwrap())\n}\n");
            LineBreakNameTests.write(repo, "crates/core/tests/money.rs", "#[test]\nfn parses() {}\n");
            LineBreakNameTests.write(repo, "crates/api/Cargo.toml", "[package]\nname = \"api\"\nedition = \"2021\"\n\n[dependencies.tokio]\nversion = \"1\"\n");
            LineBreakNameTests.write(repo, "crates/api/src/main.rs", "#[tokio::main]\nasync fn main() {}\n");
            LineBreakNameTests.git(repo, "init", "-q", "-b", "develop");
            LineBreakNameTests.commit(repo, "chore(PROJ-1): the base");
            PrintStream so = System.out;
            System.setOut(new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8));
            int code;
            try {
                code = Main.run(new String[] {"analyse"}, "", repo);
            } finally {
                System.setOut(so);
            }
            String facts = code == 0 ? Files.readString(Ctx.work("analysis", "facts.md")) : "";
            check("rust facts: the stack and the Cargo files", facts.contains("- Configured stack: rust\n") && facts.contains("- Has `Cargo.toml`\n") && facts.contains("- Has `Cargo.lock`\n")
                    && facts.contains("- Has `rust-toolchain.toml`\n"));
            check("rust facts: each crate of the workspace is a module", facts.contains("- `Cargo.toml`\n- `crates/api/Cargo.toml`\n- `crates/core/Cargo.toml`\n"));
            check("rust facts: crates named in Cargo.toml", facts.contains("- Serde\n") && facts.contains("- Tokio (async runtime)\n") && facts.contains("- Rust edition: 2021\n"));
            check("rust facts: main and test files", facts.contains("- Main code files: 2, test files: 1\n") && facts.contains("- Test files: {tests/*.rs=1}\n"));
            check("rust facts: idioms and quality tooling", facts.contains("- unwrap() / expect(): 1 (e.g. `crates/core/src/lib.rs`)\n") && facts.contains("- async fn: 1 (e.g. `crates/api/src/main.rs`)\n")
                    && facts.contains("- `clippy.toml`\n") && facts.contains("- `rust-toolchain.toml`\n"));
        } finally {
            Ctx.root = savedRoot;
            Ctx.cfg = savedCfg;
            LineBreakNameTests.delete(repo);
        }
    }
}
