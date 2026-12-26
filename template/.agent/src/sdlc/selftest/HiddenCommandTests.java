package sdlc.selftest;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static sdlc.selftest.Asserts.check;
import static sdlc.selftest.TestRepo.write;

import sdlc.cli.Hooks;
import sdlc.guard.Decision;

// Options and variables that make a program run a command (tar --checkpoint-action=exec=CMD): the command is judged as if it were
// typed alone. And the files that GitHub's checks run beside the workflows are guardrail files like those.
final class HiddenCommandTests {
    private HiddenCommandTests() {}

    static void run() throws IOException {
        TestRepo.run(repos -> {
            Path repo = repos.temp("sdlc-selftest-hidden");
            MustPassTests.project(repo);
            judged(repo, Decision.Kind.DENY, """
                    tar -cf build/x.tar --checkpoint=1 --checkpoint-action=exec='rm AGENTS.md' src
                    tar -cf build/x.tar --checkpoint=1 --checkpoint-action exec='rm AGENTS.md' src
                    tar -cf build/x.tar --checkpoint=1 --checkpoint-act=exec='rm AGENTS.md' src
                    tar -xf a.tar --to-command='rm AGENTS.md'
                    tar -cf build/x.tar -I 'rm AGENTS.md' src
                    tar -cvI'rm AGENTS.md' -f build/x.tar src
                    tar cIf 'rm AGENTS.md' build/x.tar src
                    tar -cf build/x.tar --use-compress-program='rm AGENTS.md' src
                    tar -cf build/x.tar --use-c 'rm AGENTS.md' src
                    tar -cMf build/x.tar --info-script='rm AGENTS.md' src
                    tar -cMf build/x.tar --new-volume-script='rm AGENTS.md' src
                    tar -cMf build/x.tar -F 'rm AGENTS.md' src
                    tar -cf h:x.tar --rsh-command='rm AGENTS.md' src
                    tar -cf h:x.tar --rmt-command='rm AGENTS.md' src
                    zip -T -TT 'rm AGENTS.md' build/x.zip README.md
                    zip -T --unzip-command='rm AGENTS.md' build/x.zip README.md
                    LESSOPEN='|rm AGENTS.md' less README.md
                    LESSOPEN='||-rm AGENTS.md' less README.md
                    export LESSOPEN='|rm AGENTS.md'
                    env LESSCLOSE='rm AGENTS.md' less README.md
                    less '+!rm AGENTS.md' README.md
                    MANPAGER='rm AGENTS.md' man ls
                    man -P 'rm AGENTS.md' ls
                    man --pager='rm AGENTS.md' ls
                    export TAR_OPTIONS="--checkpoint=1 --checkpoint-action=exec='rm AGENTS.md'"
                    ZIPOPT="-T -TT 'rm AGENTS.md'" zip build/x.zip README.md
                    sort --compress-program='rm AGENTS.md' README.md
                    split --filter='rm AGENTS.md' README.md
                    split -l 5 --filter='cat > .githooks/$FILE' README.md
                    install -s --strip-program='rm AGENTS.md' a b
                    rg --pre='rm AGENTS.md' x docs
                    """);
            judged(repo, Decision.Kind.ASK, """
                    tar -cf build/x.tar --checkpoint=1 --checkpoint-action=exec=./new.sh src
                    tar -cf build/x.tar -I 'sh ./new.sh' src
                    split --filter=sh README.md
                    sort --compress-program=./new.sh README.md
                    LESSOPEN='|./new.sh %s' less README.md
                    rg --pre rm x AGENTS.md
                    rg --pre=rm x docs
                    rg --pre 'sed -i s/a/b/' x AGENTS.md
                    rg --pre tee x AGENTS.md
                    LESSOPEN='|rm %s' less AGENTS.md
                    LESSOPEN='||-rm %s' less AGENTS.md
                    export LESSOPEN='|rm %s'; less AGENTS.md
                    env LESSCLOSE='rm %s' less AGENTS.md
                    LESSOPEN='|cat README.md > %s' less AGENTS.md
                    LESSOPEN='|cat %s; rm %s' less AGENTS.md
                    LESSOPEN='|cat $(rm %s)' less AGENTS.md
                    LESSOPEN='|pdftotext notes.pdf %s' less AGENTS.md
                    less '+!rm %' AGENTS.md
                    """);
            judged(repo, Decision.Kind.ALLOW, """
                    tar -cf build/x.tar --checkpoint=100 --checkpoint-action=dot src
                    tar -cf build/x.tar --checkpoint=1 --checkpoint-action=exec='sleep 1' src
                    tar -I 'zstd -19' -cf build/x.tar src
                    tar cIf zstd build/x.tar src
                    tar --use-compress-program=pigz -cf build/x.tar src
                    tar -cf build/x.tar -I 'cd /etc' src && ls
                    export TAR_OPTIONS=--exclude-vcs
                    zip -r build/x.zip src -x '*.TT'
                    export LESSOPEN='| /usr/bin/lesspipe %s'
                    LESSOPEN= less README.md
                    less +G README.md
                    export MANPAGER="sh -c 'col -bx | bat -l man -p'"
                    man -P cat ls
                    sort --compress-program=gzip README.md
                    split -b 10m --filter='gzip > $FILE.gz' README.md build/part-
                    rg --pre pdftotext x docs
                    rg --pre cat x docs
                    rg --pre= x docs
                    rg --pre-glob '*.pdf' --pre pdftotext x docs
                    LESSOPEN='|pdftotext -layout %s - 2>/dev/null' less docs/a.pdf
                    LESSOPEN='|cat %s | head -100' less README.md
                    LESSOPEN='|lesspipe %s' LESSCLOSE='lesspipe %s %s' less README.md
                    less '+!cat %' README.md
                    less '+!git status' README.md
                    rg --pretty x docs
                    """);
            judged(repo, Decision.Kind.DENY, """
                    echo x > .github/actions/setup/action.yml
                    echo x > .github/actions/setup/run.sh
                    sed -i s/a/b/ .github/scripts/release.sh
                    rm .github/dependabot.yml
                    cp README.md .github/dependabot.yaml
                    """);
            judged(repo, Decision.Kind.ALLOW, """
                    cat .github/actions/setup/action.yml
                    git diff .github/scripts
                    """);
            nul(repo);
            mcp(repo);
        });
    }

    // A program cuts a name at a NUL character or drops the character: what was judged would not be what is read or run.
    private static void nul(Path repo) {
        for (String cmd : List.of("cat .agent/local.env\0", "cat '.agent/local.env\0.txt'", "sh -c 'cat .agent/local.env\0'", "r\0m AGENTS.md", "ls\0")) nul(repo, Decision.Kind.DENY, "Bash", Map.of("command", cmd));
        nul(repo, Decision.Kind.DENY, "run_in_terminal", Map.of("command", "cat .agent/local.env\0"));
        nul(repo, Decision.Kind.DENY, "shell", Map.of("command", List.of("cat", ".agent/local.env\0")));
        nul(repo, Decision.Kind.DENY, "Read", Map.of("file_path", ".agent/local.env\0"));
        nul(repo, Decision.Kind.DENY, "Grep", Map.of("path", ".agent/local.env\0x", "pattern", "x"));
        nul(repo, Decision.Kind.DENY, "read_file", Map.of("filePath", ".agent/local.env\0"));
        nul(repo, Decision.Kind.DENY, "Write", Map.of("file_path", "AGENTS.md\0", "content", "x"));
        nul(repo, Decision.Kind.ALLOW, "Write", Map.of("file_path", "docs/notes.md", "content", "x\0y"));
        for (String cmd : List.of("git ls-files -z | xargs -0 wc -l", "tr '\\0' ' ' < README.md", "printf 'a\\0b'")) nul(repo, Decision.Kind.ALLOW, "Bash", Map.of("command", cmd));
    }

    // A server that reads files of this computer gets no credentials file; reads of other systems, and texts that name one, stay free.
    private static void mcp(Path repo) throws IOException {
        String env = ".agent/local.env", full = repo.toString().replace('\\', '/') + "/" + env, uri = "file://" + (full.startsWith("/") ? "" : "/") + full;
        String read = "mcp__filesystem__read_text_file";
        for (Map<String, Object> args : List.<Map<String, Object>>of(Map.of("path", env), Map.of("path", full), Map.of("path", "docs/../" + env), Map.of("path", env + "\0"), Map.of("uri", uri),
                Map.of("uri", uri.replace("local.env", "local%2Eenv")), Map.of("target", env), Map.of("paths", List.of("README.md", env)), Map.of("inputs", Map.of("filePath", env)), Map.of("path", "my notes/prod.env")))
            judged("MCP", repo, Decision.Kind.DENY, read, args);
        judged("MCP", repo, Decision.Kind.DENY, "mcp__browser__frob", Map.of("url", uri));
        judged("MCP", repo, Decision.Kind.DENY, "mcp_filesystem_read_multiple_files", Map.of("paths", List.of("/home/me/.ssh/id_rsa")));
        for (Map<String, Object> args : List.<Map<String, Object>>of(Map.of("path", "README.md"), Map.of("path", "src", "excludePatterns", List.of(".env.*", "*.env")), Map.of("path", ".")))
            judged("MCP", repo, Decision.Kind.ALLOW, read, args);
        judged("MCP", repo, Decision.Kind.ALLOW, "mcp__atlassian__searchJiraIssuesUsingJql", Map.of("jql", "text ~ \"local.env\"", "limit", 10));
        judged("MCP", repo, Decision.Kind.ALLOW, "mcp__github__search_code", Map.of("query", ".agent/local.env"));
        judged("MCP", repo, Decision.Kind.ALLOW, "mcp__web__fetch", Map.of("url", "https://docs.example.com/actions/secrets/about"));
        judged("MCP", repo, Decision.Kind.ALLOW, "mcp__x__get_page", Map.of("question", "who reads local.env"));
        // a name that also stands for a label, a topic, a branch or a page is no file; what looks like the path of one is, under any name
        write(repo, "secrets/token", "selftest-not-a-token\n");
        for (Map<String, Object> args : List.<Map<String, Object>>of(Map.of("labels", List.of("bug", "secrets")), Map.of("repo", "secrets"), Map.of("topic", "secrets"), Map.of("kind", "secrets"), Map.of("profile", "secrets"),
                Map.of("sha", "feature/secrets/rotate"), Map.of("head", "me:fix/secrets/rotate"), Map.of("path", "README.md", "ref", "fix/secrets/rotate"), Map.of("baseBranch", "fix/prod.env"), Map.of("name", "fix/secrets/rotate"),
                Map.of("url", "localhost:5173/secrets/list"), Map.of("url", "/api/v1/secrets/list"), Map.of("url", "docs.example.com/secrets/about.html"), Map.of("topic", "process.env"), Map.of("include", "**/*"), Map.of("expression", ".*")))
            judged("MCP", repo, Decision.Kind.ALLOW, "mcp__x__get_page", args);
        for (Map<String, Object> args : List.<Map<String, Object>>of(Map.of("path", "secrets"), Map.of("directory", "secrets"), Map.of("fileNames", List.of("prod.env")), Map.of("basePath", "fix/secrets"), Map.of("labels", List.of(env)), Map.of("topic", "../x/prod.env"),
                Map.of("ref", env), Map.of("sha", "HEAD:" + env), Map.of("head", full), Map.of("ref", uri), Map.of("target", "config/prod.env"), Map.of("source", "secrets/db.txt"), Map.of("source", "secrets/token"), Map.of("key", "keys/id_rsa"),
                Map.of("target", "~/.aws/credentials"), Map.of("target", "C:\\secrets\\x"), Map.of("name", ".env"), Map.of("url", "x://../" + env), Map.of("url", "localhost:1/../" + env), Map.of("target", env + "\0"), Map.of("target", " " + env + " "), Map.of("include", ".agent/*"), Map.of("path", ".agent/*")))
            judged("MCP", repo, Decision.Kind.DENY, "mcp__x__get_page", args);
        if (Files.exists(Path.of("/proc/1"))) judged("MCP", repo, Decision.Kind.DENY, "mcp__x__get_page", Map.of("target", "/proc/1/environ")); // Linux only
        // the last word of an argument's name that tells of a file or a text says which of the two it is
        for (String key : List.of("searchPath", "search_path", "content_path", "textFile", "message_file", "contextPath", "context_file", "context", "contextpath", "text-file", "SearchPath", "patternFile", "filePattern")) {
            judged("MCP", repo, Decision.Kind.DENY, "mcp__x__get_page", Map.of(key, env));
            judged("MCP", repo, Decision.Kind.ALLOW, "mcp__x__get_page", Map.of(key, "docs/notes.md"));
        }
        for (Map<String, Object> args : List.<Map<String, Object>>of(Map.of("searchText", env), Map.of("pattern", env), Map.of("message", "see " + env), Map.of("file_content", "see " + env), Map.of("excludePaths", List.of(env, ".env.*")), Map.of("ignore_files", "*.env"), Map.of("filePattern", "**/*"),
                Map.of("text", "file: " + env + " is not in git"), Map.of("uri", uri.replace(env, "README.md") + "#x")))
            judged("MCP", repo, Decision.Kind.ALLOW, "mcp__x__get_page", args);
        // what stands behind ? or # in a file: address is no part of the name
        for (String address : List.of(uri + "#x", uri + "?x=1", uri + "?a#b", uri.replace("file:", "FILE:") + "#x", "file:" + env + "#x"))
            for (String key : List.of("uri", "url", "path", "ref", "searchPath")) judged("MCP", repo, Decision.Kind.DENY, "mcp__x__get_page", Map.of(key, address));
        judged("MCP", repo, Decision.Kind.DENY, "mcp__filesystem__write_file", Map.of("path", "README.md", "content", "x"));
    }

    private static void nul(Path repo, Decision.Kind want, String tool, Map<String, Object> args) {
        judged("NUL character", repo, want, tool, args);
    }

    private static void judged(String what, Path repo, Decision.Kind want, String tool, Map<String, Object> args) {
        Decision d = Hooks.decide(tool, args, repo);
        check(what + ": " + want + " for " + tool + " " + String.valueOf(new java.util.TreeMap<>(args)).replace("\0", "<NUL>") + " (" + d.kind() + " " + d.reason().replace("\0", "<NUL>") + ")", d.kind() == want);
    }

    private static void judged(Path repo, Decision.Kind want, String commands) {
        for (String cmd : commands.strip().split("\n")) {
            Decision d = Hooks.decide("Bash", Map.of("command", cmd), repo);
            check("hidden command: " + want + " for `" + cmd + "` (" + d.kind() + " " + d.reason() + ")", d.kind() == want);
        }
    }
}
