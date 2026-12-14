package sdlc.core;

public final class Defaults {
    private Defaults() {}

    static final String COMMON = """
            version: 1
            stack: java-maven
            project:
              name: ""
              team: ""
            jira:
              deployment: cloud
              url: ""
              projectKeys: []
              issueTypes:
                task: Sub-task
                story: Story
              epicLinkField: ""
              statuses:
                inProgress: In Progress
                inReview: In Review
                done: Done
              agentMayClose: false
            confluence:
              url: ""
              searchSpaces: []
              titlePatterns:
                onePager: "(?i)one[ -]?pager"
                hld: "(?i)\\\\bhld\\\\b|high[ -]?level design"
                lld: "(?i)\\\\blld\\\\b|low[ -]?level design"
                testDesign: "(?i)test (scenarios|design|cases)"
                solution: "(?i)solution design"
              publish:
                testDesign:
                  space: ""
                  parentId: ""
                  title: "{key} - Test scenarios"
                lld:
                  space: ""
                  parentId: ""
                  title: "{key} - LLD - {team}"
                solution:
                  space: ""
                  parentId: ""
                  title: "{key} - Solution design"
              mermaidMacro: ""
              mindmapImage: true
            github:
              host: github.com
              org: ""
              commitPages: 3
              relatedRepos: []
            eval:
              dir: docs/agent/eval
            catalog:
              file: catalog-info.yaml
              repos: []
            lanes:
              enabled: false
            ci:
              waitMinutes: 60
              pollSeconds: 30
              jenkins:
                url: ""
              sonar:
                url: ""
                projectKey: ""
            gates:
              testDesign: required
              lld: required
              solution: required
              approvers:
                testDesign: []
                lld: []
                solution: []
              botAccounts: []
              allowSelfApproval: false
            loops:
              review:
                min: 1
                max: 5
                each: story
              qa:
                max: 3
              ci:
                max: 3
              time:
                maxMinutes: 0
            delivery:
              baseBranch: develop
              createSubtasks: true
              qa: auto
            tools: [copilot]
            agents:
              orchestrator: {model: ""}
              analyst: {model: ""}
              qe-designer: {model: ""}
              designer: {model: ""}
              implementer: {model: ""}
              reviewer: {model: ""}
              qa-verifier: {model: ""}
              ci-fixer: {model: ""}
              architect: {model: ""}
              impact-analyst: {model: ""}
              eval-runner: {model: ""}
            git:
              protectedBranches: [main, master, develop, "release/*"]
              branchPattern: "^(feature|bugfix|hotfix|chore)/[A-Z][A-Z0-9]+-[0-9]+(-[a-z0-9._-]+)?$"
              commitPattern: "^(feat|fix|test|refactor|docs|chore|perf|build|ci|style|revert)\\\\([A-Z][A-Z0-9]+-[0-9]+\\\\)!?: .{5,}"
            trace:
              dir: docs/test-links
            analyse:
              output: docs/agent/project-profile.md
            mcp:
              allowWrites: false
              serverHints: [mcp, atlassian, jira, confluence, github, bitbucket, sonar, jenkins]
            guard:
              requireTaskForCodeEdits: true
              minScopeDepth: 2
              maxFileKb: 1024
              maxStopBlocks: 3
              allowPlainHttp: false
            paths:
              protected:
                - .agent/**
                - .githooks/**
                - .github/hooks/**
                - .github/agents/**
                - .github/prompts/**
                - .github/skills/**
                - .github/instructions/**
                - .github/copilot-instructions.md
                - .github/CODEOWNERS
                - .github/workflows/**
                - AGENTS.md
                - CLAUDE.md
                - .claude/**
                - .codex/**
                - .agents/**
                - .mcp.json
                - Jenkinsfile
                - .vscode/**
                - sonar-project.properties
                - .gitattributes
                - .sdlc/**
                - catalog-info.yaml
                - docs/test-locks/**
                - docs/agent/contracts/**
                - .git/config
                - .git/hooks/**
                - .git/info/**
                - .git/sdlc/**
                - .git/worktrees/**
                - .git/config.worktree
                - .git/commondir
                - .git
              agentWritable:
                - ".sdlc/*/drafts/**"
                - ".sdlc/*/inbox/**"
              secret:
                - .agent/local.env
                - "**/*.env"
                - "**/.env.*"
                - "**/.netrc"
                - "**/.m2/settings.xml"
                - "**/settings-security.xml"
                - "**/.gradle/gradle.properties"
                - "**/.git-credentials"
                - "**/.npmrc"
                - "**/id_rsa*"
                - "**/id_ed25519*"
                - "**/.ssh/**"
                - "**/*.jks"
                - "**/*.p12"
                - "**/*.pfx"
                - "**/*.keystore"
                - "**/credentials.xml"
                - "**/secrets/**"
                - "**/id_ecdsa*"
                - "**/id_dsa*"
                - "**/*.key"
                - "**/*key.pem"
                - "**/.config/gh/**"
                - "**/.config/git/credentials"
                - "**/.aws/**"
                - "**/.azure/**"
                - "**/.config/gcloud/**"
                - "**/.docker/config.json"
                - "**/.kube/config"
                - "**/.gnupg/**"
                - "**/.pypirc"
                - "**/.pgpass"
                - "**/.my.cnf"
                - "**/.vault-token"
                - "**/.terraformrc"
                - "**/.cargo/credentials*"
                - "**/.composer/auth.json"
                - "**/.gem/credentials"
                - "/proc/*/environ"
              hidden:
                - ".sdlc/hidden/**"
              doc: [docs/**, README.md, CHANGELOG.md]
            build:
              preCommit: ""
              preCommitWindows: ""
              mutation: ""
            tests:
              requireTestsForMainChanges: true
              lockAcceptance: false
            holdout:
              jenkinsJob: ""
            """;

    static final String JAVA_MAVEN = """
            build:
              verify: ./mvnw -B -ntp verify
              verifyWindows: mvnw.cmd -B -ntp verify
              testOne: "./mvnw -B -ntp test -Dtest=<Class>#<method> -Dsurefire.failIfNoSpecifiedTests=false"
              tools: [mvn, mvnw, ./mvnw, mvnw.cmd]
              forbiddenArgs: ["-DskipTests.*", "-Dmaven\\\\.test\\\\.skip.*", "-DskipITs.*", "-Dsonar\\\\.skip.*", "-Djacoco\\\\.skip.*", "-Dspotless(\\\\.check)?\\\\.skip.*", "-Denforcer\\\\.skip.*", "-Dcheckstyle\\\\.skip.*", "-Dspotbugs\\\\.skip.*", "-Dpmd\\\\.skip.*", "-Dmaven\\\\.test\\\\.failure\\\\.ignore.*", "-Dtest\\\\.failure\\\\.ignore.*", "-Darchunit\\\\.skip.*", "-fae", "--fail-at-end", "-fn", "--fail-never", "-D[\\\\w.]*haltOnFailure.*", "-D[\\\\w.]*failOnViolation.*", "-D[\\\\w.]*failsOnError.*", "-D[\\\\w.]*failOnError.*", "-D[\\\\w.]*failOnWarning.*", "-Denforcer\\\\.fail.*", "-D[\\\\w.]*testFailureIgnore.*", "-Dskip(=.*)?", "-Dcpd\\\\.skip.*", "-Dsonar\\\\.qualitygate.*", "-Dmaven\\\\.main\\\\.skip.*"]
              askArgs: ["-P(.*\\\\x2c)?[!-].*", "--activate-profiles=(.*\\\\x2c)?[!-].*", "[!].+"]
              forbiddenGoals: [deploy, "release:.*", "sonar:sonar", "versions:set", "versions:commit"]
            guard:
              minScopeDepth: 4
            paths:
              code: [src/**, "**/src/**"]
              main: ["**/src/main/**"]
              test: ["**/src/test/**", "**/src/it/**", "**/src/integrationTest/**"]
              ask: [pom.xml, "**/pom.xml", .mvn/**, mvnw, mvnw.cmd, "**/src/main/resources/db/migration/**", "**/checkstyle*.xml", "**/spotbugs*.xml", "**/lombok.config"]
            tests:
              codeExtensions: [java, kt, groovy, scala]
              disabledPatterns: ["@([\\\\w$]+\\\\.)*(Disabled|Ignore)\\\\b", "assume(True|That)\\\\s*\\\\(\\\\s*false\\\\s*\\\\)", "assumeFalse\\\\s*\\\\(\\\\s*true\\\\s*\\\\)"]
            """;

    static final String JAVA_GRADLE = """
            build:
              verify: ./gradlew build
              verifyWindows: gradlew.bat build
              testOne: "./gradlew test --tests '<Class>.<method>'"
              tools: [gradle, gradlew, ./gradlew, gradlew.bat]
              forbiddenArgs: ["-x", "--exclude-task", "-DskipTests.*", "-Dsonar\\\\.skip.*", "--continue", "-D[\\\\w.]*ignoreFailures.*", "-P[\\\\w.]*ignoreFailures.*", "-PskipTests.*"]
              askArgs: []
              forbiddenGoals: [publish, "publish.*", sonar, sonarqube, release]
            guard:
              minScopeDepth: 4
            paths:
              code: [src/**, "**/src/**"]
              main: ["**/src/main/**"]
              test: ["**/src/test/**", "**/src/integrationTest/**", "**/src/testFixtures/**"]
              ask: [build.gradle, "**/build.gradle", build.gradle.kts, "**/build.gradle.kts", "settings.gradle*", gradle/**, gradlew, gradlew.bat, "**/src/main/resources/db/migration/**"]
            tests:
              codeExtensions: [java, kt, groovy, scala]
              disabledPatterns: ["@([\\\\w$]+\\\\.)*(Disabled|Ignore)\\\\b", "assume(True|That)\\\\s*\\\\(\\\\s*false\\\\s*\\\\)", "assumeFalse\\\\s*\\\\(\\\\s*true\\\\s*\\\\)"]
            """;

    static final String NODE = """
            build:
              verify: npm run lint --if-present && npm test && npm run build --if-present
              verifyWindows: npm run lint --if-present && npm test && npm run build --if-present
              testOne: "npm test -- <path/to/file.test.ts> -t '<test name>'"
              tools: [npm, npx, yarn, pnpm, jest, vitest, mocha, ng, nx]
              forbiddenArgs: ["--passWithNoTests", "--no-verify", "--ignore-scripts", "--forceExit", "--bail=0"]
              askArgs: ["-u", "--updateSnapshot", "--update", "install", "i", "add", "ci", "dlx", "exec"]
              forbiddenGoals: [publish, "version", "release"]
            paths:
              code: [src/**, lib/**, app/**, apps/**, packages/**, libs/**, components/**, pages/**, server/**, client/**, test/**, tests/**, e2e/**, "**/__tests__/**", "**/*.{js,jsx,ts,tsx,mjs,cjs,vue,svelte}"]
              main: [src/**, lib/**, app/**, apps/**, packages/**, libs/**, components/**, pages/**, server/**, client/**, routes/**, controllers/**, models/**, middleware/**, middlewares/**, services/**, api/**, utils/**, helpers/**, hooks/**, store/**, features/**, modules/**, "{index,server,app,main}.{js,jsx,ts,tsx,mjs,cjs}"]
              test: ["**/*.{test,spec}.{js,jsx,ts,tsx,mjs,cjs}", "**/__tests__/**", test/**, tests/**, e2e/**, cypress/**, playwright/**]
              ask: [package.json, "**/package.json", package-lock.json, yarn.lock, pnpm-lock.yaml, "tsconfig*.json", "**/tsconfig*.json", "jest.config.*", "vitest.config.*", "vite.config.*", "playwright.config.*", "cypress.config.*", ".eslintrc*", "eslint.config.*", ".prettierrc*", "babel.config.*", "webpack.config.*", .nvmrc]
            tests:
              codeExtensions: [js, jsx, ts, tsx, mjs, cjs, vue, svelte]
              disabledPatterns: ["\\\\b(it|test|describe|context|suite)\\\\.(skip|only|todo)\\\\s*\\\\(", "\\\\bx(it|test|describe|context)\\\\s*\\\\(", "\\\\bf(it|describe)\\\\s*\\\\(", "@ts-nocheck", "eslint-disable(?!-next-line)"]
            """;

    // A src/x/tests.rs holds the body of `#[cfg(test)] mod tests;` by convention, so it is test code.
    static final String RUST = """
            build:
              verify: cargo fmt --all --check && cargo clippy --workspace --all-targets -- -D warnings && cargo build --workspace && cargo test --workspace
              verifyWindows: cargo fmt --all --check && cargo clippy --workspace --all-targets -- -D warnings && cargo build --workspace && cargo test --workspace
              testOne: "cargo test <test_name> -- --exact"
              tools: [cargo]
              forbiddenArgs: ["--no-run", "--skip(=.*)?", "--exclude(=.*)?", "-A.*", "--allow(=.*)?", "--cap-lints(=.*)?", "--config(=.*)?"]
              askArgs: [add, remove, rm, update, install, uninstall, upgrade, generate-lockfile]
              forbiddenGoals: [publish, yank, login, logout, owner]
            paths:
              code: [src/**, "**/src/**", tests/**, "**/tests/**", benches/**, "**/benches/**", examples/**, "**/examples/**", "**/*.rs"]
              main: [src/**, "**/src/**"]
              test: [tests/**, "**/tests/**", "**/tests.rs"]
              ask: [Cargo.toml, "**/Cargo.toml", Cargo.lock, "**/Cargo.lock", build.rs, "**/build.rs", rust-toolchain, rust-toolchain.toml, .cargo/**, "**/.cargo/**", clippy.toml, .clippy.toml, rustfmt.toml, .rustfmt.toml, deny.toml, "**/migrations/**"]
            tests:
              codeExtensions: [rs]
              disabledPatterns: ["#\\\\[\\\\s*ignore\\\\s*[\\\\]=]", "#\\\\[\\\\s*cfg_attr\\\\s*\\\\(.*,\\\\s*ignore\\\\s*[,)=]"]
            """;

    public static final String NODE_VERIFY = "npm run lint --if-present && npm test && npm run build --if-present";

    // file: the rules file that names the stack, for the message.
    static String preset(String stack, String file) {
        return switch (stack) {
            case "java-maven", "maven", "java" -> JAVA_MAVEN;
            case "java-gradle", "gradle" -> JAVA_GRADLE;
            case "node", "javascript", "typescript", "js", "ts" -> NODE;
            case "rust", "cargo" -> RUST;
            default -> throw new IllegalArgumentException("unknown stack '" + stack + "' in " + file + " (use java-maven, java-gradle, node or rust)");
        };
    }
}
